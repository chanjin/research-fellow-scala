package io.researchfellow.domain.curation

import io.researchfellow.domain.documents.{ArxivHtmlResolver, CachedCompositeDocumentExtractor, DisabledArxivHtmlResolver, DocumentTextNormalizer, ExtractedDocument, LiveArxivHtmlResolver, PdfDownloader, PdfFileNamer}
import io.researchfellow.domain.literature.*
import io.researchfellow.domain.memory.{KnowledgeCardStore, ResearchStateStore}
import io.researchfellow.domain.model.*
import io.researchfellow.domain.retrieval.{EmbeddingClient, LexicalCardRetriever, OllamaEmbeddingClient, SemanticCardRetriever}
import io.researchfellow.engine.dsl.{ExecutionMode, LlmExecutionPolicy, LlmExecutionPolicyLoader, LlmTaskLoader, WorkflowLoader}
import io.researchfellow.engine.ledger.{LedgerStore, RunStatus, WorkflowRunRecord}
import io.researchfellow.engine.llm.{LlmClient, LlmTaskExecutor, OllamaLlmClient}
import io.researchfellow.engine.prompt.PromptRenderer
import io.researchfellow.engine.runtime.{CapabilityHandler, CapabilityResult, StepExecutionContext, WorkflowEngine}
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.security.MessageDigest

final case class PaperIntakeResult(
    paper: PreservedPaper,
    document: ExtractedDocument,
    citation: ResolvedCitation
)

final case class ResearchFellowApp(
    engine: WorkflowEngine,
    ledger: LedgerStore,
    cardStore: KnowledgeCardStore,
    stateStore: ResearchStateStore,
    documentExtractor: CachedCompositeDocumentExtractor,
    pdfArchiveDir: Path,
    bibFilePath: Path,
    arxivHtmlResolver: ArxivHtmlResolver,
    citationLookup: CitationLookupService,
    cardRetriever: SemanticCardRetriever,
    policy: LlmExecutionPolicy,
    llmClient: LlmClient,
    literatureProviders: Map[String, LiteratureSearchProvider],
    autoDownloadPdfs: Boolean = true,
    promptRenderer: PromptRenderer,
    consolidationCache: SemanticConsolidationCache
):
  /**
   * Paper-first intake:
   * 1) Extract text & cache derived JSON (`pdftotext` + PDFBox 3)
   * 2) Infer bibliographic clues & look up verified Citation (Crossref DOI / arXiv ID / Crossref title)
   * 3) Upsert paper on Paper Shelf (`paper_shelf`) BEFORE any knowledge card creation
   */
  def intakeDocumentToPaperShelf(
      fileName: String,
      content: Array[Byte],
      titleOverride: String = "",
      assetType: String = "paper",
      shelfStatus: String = "reference",
      rqIdOpt: Option[String] = None
  ): Either[String, PaperIntakeResult] =
    documentExtractor.extract(fileName, content).map { doc =>
      val inferred = DocumentTextNormalizer.inferBibliographicMetadata(doc)
      val resolved = citationLookup.resolve(doc, inferred)
      val finalTitle =
        if titleOverride.trim.nonEmpty then titleOverride.trim
        else if resolved.title.nonEmpty then resolved.title
        else inferred.title

      val stableSeed =
        if resolved.doi.nonEmpty then s"doi:${resolved.doi.toLowerCase}"
        else if resolved.arxivId.nonEmpty then s"arxiv:${resolved.arxivId.toLowerCase}"
        else s"doc:${doc.documentId}"

      val paperId = ResearchFellowApp.deterministicId("paper", stableSeed)
      val existing = stateStore.getPreservedPaper(paperId)
      val now      = LedgerStore.nowIso()

      val resolvedHtmlUrl = arxivHtmlResolver
        .resolveHtmlUrl(
          sourceId = if resolved.sourceId.nonEmpty then resolved.sourceId else doc.documentId,
          abstractUrl = resolved.abstractUrl,
          pdfUrl = resolved.pdfUrl,
          currentFullTextUrl = existing.map(_.fullTextUrl).getOrElse("")
        )
        .getOrElse(existing.map(_.fullTextUrl).getOrElse(""))

      val extractedAbstract = DocumentTextNormalizer
        .extractAbstractFromDocument(doc)
        .orElse(Option(resolved.originalAbstract).filter(_.nonEmpty))
        .orElse(existing.map(_.originalAbstract).filter(_.nonEmpty))
        .getOrElse("")

      val draftPaper = PreservedPaper(
        paperId = paperId,
        rqId = existing.map(_.rqId).getOrElse(""),
        intentId = existing.map(_.intentId).getOrElse(""),
        title = finalTitle,
        authors = if resolved.authors.nonEmpty then resolved.authors else existing.map(_.authors).getOrElse(Nil),
        publicationYear = if resolved.publicationYear.nonEmpty then resolved.publicationYear else existing.map(_.publicationYear).getOrElse(""),
        sourceId = if resolved.sourceId.nonEmpty then resolved.sourceId else doc.documentId,
        abstractUrl = if resolved.abstractUrl.nonEmpty then resolved.abstractUrl else existing.map(_.abstractUrl).getOrElse(""),
        fullTextUrl = resolvedHtmlUrl,
        pdfUrl = if resolved.pdfUrl.nonEmpty then resolved.pdfUrl else existing.map(_.pdfUrl).getOrElse(""),
        landingUrl = existing.map(_.landingUrl).getOrElse(""),
        abstractOrSummary = existing.map(_.abstractOrSummary).filter(_.nonEmpty).getOrElse(""),
        citationCount = resolved.citationCount.orElse(existing.flatMap(_.citationCount)),
        citationSource = if resolved.citationSource.nonEmpty then resolved.citationSource else existing.map(_.citationSource).getOrElse(""),
        relevanceScore = existing.map(_.relevanceScore).getOrElse(100),
        quickTake = existing.map(_.quickTake).getOrElse(""),
        whyRelevant = existing.map(_.whyRelevant).getOrElse(""),
        caution = existing.map(_.caution).getOrElse(resolved.notes.mkString(" ")),
        preservedAt = existing.map(_.preservedAt).getOrElse(now),
        extractedDocumentId = Some(doc.documentId),
        extractedFileName = Some(doc.fileName),
        venue = if resolved.venue.nonEmpty then resolved.venue else existing.map(_.venue).getOrElse(""),
        doi = if resolved.doi.nonEmpty then resolved.doi else existing.map(_.doi).getOrElse(""),
        citationLookupSource = resolved.lookupSource,
        assetType = assetType,
        intakeSource = "pdf_upload",
        shelfStatus = shelfStatus,
        citationCheckedAt = if resolved.citationCount.isDefined then CitationDate.currentYearMonth() else "",
        questionLinks = existing.map(_.effectiveQuestionLinks).getOrElse(Nil),
        localPdfPath = existing.map(_.localPdfPath).getOrElse(""),
        originalAbstract = extractedAbstract,
        labels = existing.map(_.labels).getOrElse(Nil)
      )

      val storedPdfPath =
        if fileName.toLowerCase.endsWith(".pdf") then
          try PdfFileNamer.archiveUniquePdf(pdfArchiveDir, draftPaper, content).toAbsolutePath.toString
          catch case _: Exception => draftPaper.localPdfPath
        else draftPaper.localPdfPath

      val basePaper = draftPaper.copy(localPdfPath = storedPdfPath)

      val paper = rqIdOpt.map(_.trim).filter(_.nonEmpty) match
        case Some(rid) =>
          val rqTitle = stateStore.listResearchQuestions(500).find(_.rqId == rid).map(_.title).getOrElse("")
          basePaper.withMergedQuestionLink(PaperQuestionLink(rid, rqTitle, "", "", 90, now))
        case None => basePaper

      stateStore.savePreservedPapers(List(paper))
      syncBibFile()
      PaperIntakeResult(paper, doc, resolved)
    }

  /**
   * Register a paper directly from an HTML link (e.g. `https://arxiv.org/html/...`, `https://arxiv.org/abs/...`, or public article HTML):
   * 1) Fetch & clean readable HTML text (caching in `data/extracted_documents/`)
   * 2) Resolve citation metadata (URL arXiv/DOI + Crossref/arXiv/OpenAlex) & original Abstract
   * 3) Upsert onto Paper Shelf and sync `data/research_fellow.bib`
   */
  def intakeHtmlUrlToPaperShelf(
      rawUrl: String,
      titleOverride: String = "",
      assetType: String = "paper",
      shelfStatus: String = "reference",
      rqIdOpt: Option[String] = None
  ): Either[String, PaperIntakeResult] =
    val trimmedUrl = rawUrl.trim
    if !(trimmedUrl.startsWith("http://") || trimmedUrl.startsWith("https://")) then
      Left("유효한 http:// 또는 https:// HTML 링크를 입력하세요.")
    else
      // If user pasted an arXiv /abs/ URL, automatically upgrade to /html/ if available for full text
      val urlArxivOpt = CitationIdentifiers.extractArxivId(trimmedUrl)
      val targetUrl =
        if trimmedUrl.toLowerCase.contains("arxiv.org/abs/") then
          arxivHtmlResolver.resolveHtmlUrl("", trimmedUrl, "", "").getOrElse(trimmedUrl)
        else trimmedUrl

      io.researchfellow.domain.documents.HtmlDocumentFetcher
        .fetchReadableMarkdown(targetUrl)
        .flatMap { case (htmlTitle, readableText) =>
          intakeHtmlContentToPaperShelf(
            sourceUrl = targetUrl,
            htmlTitle = htmlTitle,
            readableText = readableText,
            urlArxivOpt = urlArxivOpt,
            titleOverride = titleOverride,
            assetType = assetType,
            shelfStatus = shelfStatus,
            rqIdOpt = rqIdOpt
          )
        }

  def intakeHtmlContentToPaperShelf(
      sourceUrl: String,
      htmlTitle: String,
      readableText: String,
      urlArxivOpt: Option[String] = None,
      titleOverride: String = "",
      assetType: String = "paper",
      shelfStatus: String = "reference",
      rqIdOpt: Option[String] = None
  ): Either[String, PaperIntakeResult] =
    val arxivOpt   = urlArxivOpt.orElse(CitationIdentifiers.extractArxivId(sourceUrl))
    val cleanArxiv = arxivOpt.map(_.replaceAll("""v\d+$""", ""))
    val headerLines = List(
      Option.when(htmlTitle.nonEmpty)(s"# $htmlTitle"),
      Some(s"Source URL: $sourceUrl"),
      arxivOpt.map(id => s"arXiv:$id")
    ).flatten.mkString("\n")
    val docPayload = (headerLines + "\n\n" + readableText).getBytes(StandardCharsets.UTF_8)
    val safeName   = cleanArxiv.map(id => s"arxiv-$id-html.md").getOrElse("web-paper-html.md")

    documentExtractor.extract(safeName, docPayload).map { doc =>
      val inferred = DocumentTextNormalizer.inferBibliographicMetadata(doc)
      val inferredWithHtmlTitle =
        if htmlTitle.trim.nonEmpty then inferred.copy(title = htmlTitle.trim) else inferred
      val resolved = citationLookup.resolve(doc, inferredWithHtmlTitle)

      val finalTitle =
        if titleOverride.trim.nonEmpty then titleOverride.trim
        else if resolved.title.nonEmpty && resolved.title != doc.documentId then resolved.title
        else if htmlTitle.trim.nonEmpty then htmlTitle.trim
        else inferred.title

      val effectiveArxiv = Option(resolved.arxivId).filter(_.nonEmpty).orElse(cleanArxiv).getOrElse("")
      val effectiveSourceId =
        if resolved.sourceId.nonEmpty && !resolved.sourceId.startsWith("note-") then resolved.sourceId
        else if effectiveArxiv.nonEmpty then s"arXiv:$effectiveArxiv"
        else doc.documentId

      val stableSeed =
        if resolved.doi.nonEmpty then s"doi:${resolved.doi.toLowerCase}"
        else if effectiveArxiv.nonEmpty then s"arxiv:${effectiveArxiv.toLowerCase}"
        else s"url:${sourceUrl.toLowerCase}"

      val paperId  = ResearchFellowApp.deterministicId("paper", stableSeed)
      val existing = stateStore.getPreservedPaper(paperId)
      val now      = LedgerStore.nowIso()

      val resolvedAbstractUrl =
        if resolved.abstractUrl.nonEmpty then resolved.abstractUrl
        else if effectiveArxiv.nonEmpty then s"https://arxiv.org/abs/$effectiveArxiv"
        else sourceUrl

      val resolvedPdfUrl =
        if resolved.pdfUrl.nonEmpty then resolved.pdfUrl
        else if effectiveArxiv.nonEmpty then s"https://arxiv.org/pdf/$effectiveArxiv"
        else existing.map(_.pdfUrl).getOrElse("")

      val extractedAbstract = DocumentTextNormalizer
        .extractAbstractFromDocument(doc)
        .orElse(Option(resolved.originalAbstract).filter(_.nonEmpty))
        .orElse(existing.map(_.originalAbstract).filter(_.nonEmpty))
        .getOrElse("")

      val lookupSourceLabel =
        if resolved.lookupSource == "inferred_from_pdf" then "html_url" else resolved.lookupSource

      val basePaper = PreservedPaper(
        paperId = paperId,
        rqId = existing.map(_.rqId).getOrElse(""),
        intentId = existing.map(_.intentId).getOrElse(""),
        title = finalTitle,
        authors = if resolved.authors.nonEmpty then resolved.authors else existing.map(_.authors).getOrElse(Nil),
        publicationYear = if resolved.publicationYear.nonEmpty then resolved.publicationYear else existing.map(_.publicationYear).getOrElse(""),
        sourceId = effectiveSourceId,
        abstractUrl = resolvedAbstractUrl,
        fullTextUrl = sourceUrl,
        pdfUrl = resolvedPdfUrl,
        landingUrl = sourceUrl,
        abstractOrSummary = existing.map(_.abstractOrSummary).filter(_.nonEmpty).getOrElse(""),
        citationCount = resolved.citationCount.orElse(existing.flatMap(_.citationCount)),
        citationSource = if resolved.citationSource.nonEmpty then resolved.citationSource else existing.map(_.citationSource).getOrElse(""),
        relevanceScore = existing.map(_.relevanceScore).getOrElse(100),
        quickTake = existing.map(_.quickTake).getOrElse(""),
        whyRelevant = existing.map(_.whyRelevant).getOrElse(""),
        caution = existing.map(_.caution).getOrElse(resolved.notes.mkString(" ")),
        preservedAt = existing.map(_.preservedAt).getOrElse(now),
        extractedDocumentId = Some(doc.documentId),
        extractedFileName = Some(doc.fileName),
        venue = if resolved.venue.nonEmpty then resolved.venue else existing.map(_.venue).getOrElse(""),
        doi = if resolved.doi.nonEmpty then resolved.doi else existing.map(_.doi).getOrElse(""),
        citationLookupSource = lookupSourceLabel,
        assetType = assetType,
        intakeSource = "html_url",
        shelfStatus = shelfStatus,
        citationCheckedAt = if resolved.citationCount.isDefined then CitationDate.currentYearMonth() else "",
        questionLinks = existing.map(_.effectiveQuestionLinks).getOrElse(Nil),
        localPdfPath = existing.map(_.localPdfPath).getOrElse(""),
        originalAbstract = extractedAbstract,
        labels = existing.map(_.labels).getOrElse(Nil)
      )

      val withRq = rqIdOpt.map(_.trim).filter(_.nonEmpty) match
        case Some(rid) =>
          val rqTitle = stateStore.listResearchQuestions(500).find(_.rqId == rid).map(_.title).getOrElse("")
          basePaper.withMergedQuestionLink(PaperQuestionLink(rid, rqTitle, "", "", 90, now))
        case None => basePaper

      val withCitations =
        if withRq.citationCount.isEmpty then citationLookup.enrichCitationCount(withRq)
        else withRq

      val finalPaper =
        if autoDownloadPdfs && withCitations.pdfUrl.nonEmpty && withCitations.localPdfPath.isEmpty then
          PdfDownloader.downloadBytes(withCitations.pdfUrl) match
            case Right(bytes) =>
              val savedPath = PdfFileNamer.archiveUniquePdf(pdfArchiveDir, withCitations, bytes)
              withCitations.copy(localPdfPath = savedPath.toAbsolutePath.toString)
            case Left(_) => withCitations
        else withCitations

      stateStore.savePreservedPapers(List(finalPaper))
      syncBibFile()
      PaperIntakeResult(finalPaper, doc, resolved)
    }

  /** Deterministically extract original Abstract from cached PDF/HTML text or arXiv/Crossref if missing. */
  def ensureOriginalAbstract(paper: PreservedPaper): PreservedPaper =
    if paper.originalAbstract.trim.nonEmpty then paper
    else
      val fromDoc = paper.extractedDocumentId
        .flatMap(documentExtractor.loadCachedById)
        .flatMap(DocumentTextNormalizer.extractAbstractFromDocument)
      val resolved = fromDoc.orElse(citationLookup.fetchOriginalAbstract(paper))
      resolved match
        case Some(absText) =>
          val updated = paper.copy(originalAbstract = absText)
          stateStore.savePreservedPapers(List(updated))
          updated
        case None => paper

  /** Regenerate `data/research_fellow.bib` from all Paper Shelf papers for BibDesk. */
  def syncBibFile(): Path =
    val allPapers   = stateStore.listPreservedPapers(500)
    val rqTitleById = stateStore.listResearchQuestions(500).map(r => r.rqId -> r.title).toMap
    BibDeskExporter.writeBibFile(allPapers, rqTitleById, bibFilePath)
    bibFilePath

  private def selectPapersForBibExport(
      rqIdOpt: Option[String],
      paperIdOpt: Option[String]
  ): (List[PreservedPaper], Map[String, String]) =
    val rqTitleById = stateStore.listResearchQuestions(500).map(r => r.rqId -> r.title).toMap
    val rawSelected = paperIdOpt.filter(_.nonEmpty) match
      case Some(pid) => stateStore.getPreservedPaper(pid).toList
      case None =>
        val all = stateStore.listPreservedPapers(500)
        rqIdOpt.filter(_.nonEmpty) match
          case Some(rid) => all.filter(_.effectiveQuestionLinks.exists(_.rqId == rid))
          case None      => all
    val enriched = rawSelected.map(ensureOriginalAbstract)
    syncBibFile()
    (enriched, rqTitleById)

  def exportBibTeX(rqIdOpt: Option[String] = None, paperIdOpt: Option[String] = None): String =
    val (papers, rqTitleById) = selectPapersForBibExport(rqIdOpt, paperIdOpt)
    BibDeskExporter.renderBibFileContent(papers, rqTitleById)

  def sendToBibDesk(
      rqIdOpt: Option[String] = None,
      paperIdOpt: Option[String] = None
  ): Either[String, BibDeskSendResult] =
    val (papers, rqTitleById) = selectPapersForBibExport(rqIdOpt, paperIdOpt)
    val entries               = BibDeskExporter.renderAll(papers, rqTitleById)
    BibDeskBridge.sendEntries(entries)

  /** Download the paper's `pdfUrl` into `data/pdfs/연도_제1저자_핵심제목요약.pdf` (deduplicated) and extract/cache text immediately. */
  def downloadAndAttachPdf(paperId: String): Either[String, PreservedPaper] =
    for
      paper <- stateStore.getPreservedPaper(paperId).toRight(s"Paper '$paperId' not found on Paper Shelf")
      url   <- Option(paper.pdfUrl).map(_.trim).filter(_.nonEmpty).toRight("이 논문에 등록된 pdf_url이 없습니다.")
      bytes <- PdfDownloader.downloadBytes(url)
      savedPath = PdfFileNamer.archiveUniquePdf(pdfArchiveDir, paper, bytes)
      extractedOpt = documentExtractor.extract(savedPath.getFileName.toString, bytes).toOption
    yield
      val updated = paper.copy(
        localPdfPath = savedPath.toAbsolutePath.toString,
        extractedDocumentId = extractedOpt.map(_.documentId).orElse(paper.extractedDocumentId),
        extractedFileName = extractedOpt.map(_.fileName).orElse(paper.extractedFileName),
        originalAbstract =
          if paper.originalAbstract.nonEmpty then paper.originalAbstract
          else extractedOpt.flatMap(DocumentTextNormalizer.extractAbstractFromDocument).getOrElse("")
      )
      stateStore.savePreservedPapers(List(updated))
      syncBibFile()
      updated

  /** Attach an uploaded PDF/document to an existing shelf paper, archiving PDF under `연도_제1저자_핵심제목요약.pdf` without duplicates. */
  def attachUploadedDocumentToPaper(paperId: String, fileName: String, bytes: Array[Byte]): Either[String, PreservedPaper] =
    for
      paper <- stateStore.getPreservedPaper(paperId).toRight(s"Preserved paper '$paperId' not found")
      doc   <- documentExtractor.extract(fileName, bytes)
    yield
      val archivedPath =
        if fileName.toLowerCase.endsWith(".pdf") then
          PdfFileNamer.archiveUniquePdf(pdfArchiveDir, paper, bytes).toAbsolutePath.toString
        else paper.localPdfPath
      val updated = paper.copy(
        localPdfPath = archivedPath,
        extractedDocumentId = Some(doc.documentId),
        extractedFileName = Some(doc.fileName),
        originalAbstract =
          if paper.originalAbstract.nonEmpty then paper.originalAbstract
          else DocumentTextNormalizer.extractAbstractFromDocument(doc).getOrElse("")
      )
      stateStore.savePreservedPapers(List(updated))
      syncBibFile()
      updated

  /** Rename a paper's archived PDF in place if metadata changed (no duplicates). */
  def normalizePdfNameForPaper(paperId: String): Option[PreservedPaper] =
    stateStore.getPreservedPaper(paperId).map { paper =>
      PdfFileNamer.normalizeExistingPdfPath(pdfArchiveDir, paper) match
        case Some(newPath) if newPath.toAbsolutePath.toString != paper.localPdfPath =>
          val updated = paper.copy(localPdfPath = newPath.toAbsolutePath.toString)
          stateStore.savePreservedPapers(List(updated))
          syncBibFile()
          updated
        case _ => paper
    }

  /** Migrate all archived PDFs on Paper Shelf to `연도_제1저자_핵심제목요약.pdf` (<= 50 chars) without duplicates. */
  def normalizeAllArchivedPdfNames(): (Int, Int) =
    val papers = stateStore.listPreservedPapers(500)
    var renamedCount = 0
    var totalArchived = 0
    val updatedPapers = scala.collection.mutable.ListBuffer.empty[PreservedPaper]
    for p <- papers do
      PdfFileNamer.normalizeExistingPdfPath(pdfArchiveDir, p).foreach { newPath =>
        totalArchived += 1
        val absPath = newPath.toAbsolutePath.toString
        if absPath != p.localPdfPath then
          renamedCount += 1
          updatedPapers += p.copy(localPdfPath = absPath)
      }
    if updatedPapers.nonEmpty then
      stateStore.savePreservedPapers(updatedPapers.toList)
      syncBibFile()
    (renamedCount, totalArchived)

  /** Best-effort live citation count refresh via OpenAlex / Crossref / Semantic Scholar, recording YY.MM timestamp. */
  def refreshPaperCitationCountWithNote(paperId: String): Either[String, (PreservedPaper, String)] =
    stateStore.getPreservedPaper(paperId).toRight(s"Paper '$paperId' not found").map { paper =>
      val (updated, note) = citationLookup.enrichCitationCountWithNote(paper)
      stateStore.savePreservedPapers(List(updated))
      (updated, note)
    }

  def refreshPaperCitationCount(paperId: String): Either[String, PreservedPaper] =
    refreshPaperCitationCountWithNote(paperId).map(_._1)

  /** Start declarative M1 paper summary regeneration workflow for a shelf paper. */
  def startPaperResummary(
      paperId: String,
      modeOverride: Option[ExecutionMode] = None
  ): Either[String, WorkflowRunRecord] =
    stateStore.getPreservedPaper(paperId) match
      case None => Left(s"Paper '$paperId' not found on Paper Shelf")
      case Some(paper) =>
        val extractedDocOpt = paper.extractedDocumentId.flatMap(documentExtractor.loadCachedById)
        val sourceText = extractedDocOpt match
          case Some(doc) => DocumentTextNormalizer.renderPlainText(doc).take(32000)
          case None =>
            List(
              Option.when(paper.abstractOrSummary.nonEmpty)(s"Existing summary/abstract:\n${paper.abstractOrSummary}"),
              Option.when(paper.quickTake.nonEmpty)(s"Existing quick take:\n${paper.quickTake}"),
              Option.when(paper.abstractUrl.nonEmpty)(s"Abstract URL: ${paper.abstractUrl}"),
              Option.when(paper.fullTextUrl.nonEmpty)(s"Full text URL: ${paper.fullTextUrl}")
            ).flatten.mkString("\n\n")

        val inputs = Map[String, ujson.Value](
          "paper_id"         -> ujson.Str(paper.paperId),
          "paper_title"      -> ujson.Str(paper.title),
          "paper_authors"    -> ujson.Str(if paper.authors.nonEmpty then paper.authors.mkString(", ") else "Unknown"),
          "publication_year" -> ujson.Str(if paper.publicationYear.nonEmpty then paper.publicationYear else "Unknown"),
          "venue"            -> ujson.Str(if paper.venue.nonEmpty then paper.venue else "Unknown"),
          "source_id"        -> ujson.Str(paper.sourceId),
          "source_text"      -> ujson.Str(if sourceText.nonEmpty then sourceText else paper.title)
        )
        engine.start("m1_paper_summary", inputs, modeOverride)

  def linkPaperToResearchQuestion(
      paperId: String,
      rqId: String,
      whyRelevant: String,
      relevanceScore: Int = 85
  ): Either[String, PreservedPaper] =
    val rqTitle = stateStore.listResearchQuestions(500).find(_.rqId == rqId).map(_.title).getOrElse("")
    val link = PaperQuestionLink(
      rqId = rqId,
      rqTitle = rqTitle,
      intentId = "",
      whyRelevant = whyRelevant.trim,
      relevanceScore = relevanceScore.max(0).min(100),
      linkedAt = LedgerStore.nowIso()
    )
    stateStore.linkPaperToResearchQuestion(paperId, link).toRight(s"Paper '$paperId' not found")

  def mergeLabels(fromLabels: List[String], targetLabel: String): Either[String, String] =
    val target  = LabelNormalizer.normalize(targetLabel)
    val sources = fromLabels.map(LabelNormalizer.normalize).filter(s => s.nonEmpty && s != target).distinct
    if target.isEmpty then Left("병합 대상(Target) 레이블 이름이 비어 있습니다.")
    else if sources.isEmpty then Left("병합할 원본 레이블을 1개 이상 선택하세요(대상과 다른 이름이어야 합니다).")
    else
      cardStore.appendLabelAlias(sources, target, LedgerStore.nowIso())
      Right(s"${sources.mkString(", ")} → '$target' 으로 병합했습니다.")

  /** Probe arXiv HTML (arxiv.org/html/<id> or ar5iv fallback) and attach it as fullTextUrl on the shelf paper. */
  def resolveHtmlUrlForPaper(paperId: String): Either[String, (PreservedPaper, String)] =
    stateStore.getPreservedPaper(paperId).toRight(s"Paper '$paperId' not found on Paper Shelf").map { paper =>
      arxivHtmlResolver.resolveHtmlUrl(paper.sourceId, paper.abstractUrl, paper.pdfUrl, paper.fullTextUrl) match
        case Some(htmlUrl) =>
          val updated = paper.copy(fullTextUrl = htmlUrl)
          stateStore.savePreservedPapers(List(updated))
          (updated, s"HTML 원문 URL을 확인해 연결했습니다: $htmlUrl")
        case None =>
          (paper, "arXiv HTML 원문 페이지를 찾지 못했습니다. PDF 다운로드 또는 업로드를 이용해 주세요.")
    }

  /** Fetch public HTML full text from a shelf paper's `fullTextUrl` (auto-probing arXiv HTML first) and cache it. */
  def fetchHtmlFullTextForPaper(paperId: String): Either[String, ExtractedDocument] =
    for
      paper <- stateStore.getPreservedPaper(paperId).toRight(s"Paper '$paperId' not found on Paper Shelf")
      url <- (
        if ArxivHtmlResolver.isHtmlUrl(paper.fullTextUrl) then Some(paper.fullTextUrl.trim)
        else arxivHtmlResolver.resolveHtmlUrl(paper.sourceId, paper.abstractUrl, paper.pdfUrl, paper.fullTextUrl)
      ).toRight("이 논문에 사용 가능한 HTML full_text_url을 찾지 못했습니다.")
      (htmlTitle, readableText) <- io.researchfellow.domain.documents.HtmlDocumentFetcher.fetchReadableMarkdown(url)
      safeName = s"${paper.paperId}-html.md"
      header   = s"# ${if htmlTitle.nonEmpty then htmlTitle else paper.title}\nSource URL: $url\n\n"
      doc <- documentExtractor.extract(safeName, (header + readableText).getBytes(StandardCharsets.UTF_8))
    yield
      val withHtml = paper.copy(
        fullTextUrl = url,
        extractedDocumentId = Some(doc.documentId),
        extractedFileName = Some(safeName)
      )
      stateStore.savePreservedPapers(List(withHtml))
      doc

  /** Register pasted text into Paper Shelf first so every curated card stays bound to a shelf paper. */
  def registerManualTextToPaperShelf(
      title: String,
      sourceKind: String,
      sourceText: String
  ): PreservedPaper =
    val cleanTitle = if title.trim.nonEmpty then title.trim else "Untitled Document"
    val paperId    = ResearchFellowApp.deterministicId("paper", s"manual|$cleanTitle|${sourceText.take(200)}")
    val existing   = stateStore.getPreservedPaper(paperId)
    val paper = existing.getOrElse(
      PreservedPaper(
        paperId = paperId,
        rqId = "",
        intentId = "",
        title = cleanTitle,
        authors = Nil,
        publicationYear = "",
        sourceId = paperId,
        abstractUrl = "",
        fullTextUrl = "",
        pdfUrl = "",
        landingUrl = "",
        abstractOrSummary = sourceText.take(600),
        citationCount = None,
        citationSource = "",
        relevanceScore = 100,
        quickTake = "",
        whyRelevant = "",
        caution = "직접 입력한 텍스트에서 등록된 서재함 항목입니다.",
        preservedAt = LedgerStore.nowIso(),
        citationLookupSource = "manual_text",
        assetType = if sourceKind == "paper" || sourceKind == "preprint" then "paper" else "research_note",
        intakeSource = "manual_text",
        shelfStatus = "reference"
      )
    )
    stateStore.savePreservedPapers(List(paper))
    paper

  def startCurationForPaper(
      paperId: String,
      maxCards: Int = 5,
      modeOverride: Option[ExecutionMode] = None,
      sourceTextOverride: Option[String] = None
  ): Either[String, WorkflowRunRecord] =
    stateStore.getPreservedPaper(paperId) match
      case None => Left(s"Paper '$paperId' not found on Paper Shelf")
      case Some(paper) =>
        val extractedDocOpt = paper.extractedDocumentId.flatMap(documentExtractor.loadCachedById)
        val textBody = sourceTextOverride.filter(_.trim.nonEmpty).getOrElse {
          extractedDocOpt match
            case Some(doc) => DocumentTextNormalizer.renderPlainText(doc)
            case None =>
              List(
                Some(s"Title: ${paper.title}"),
                Option.when(paper.authors.nonEmpty)(s"Authors: ${paper.authors.mkString(", ")}"),
                Option.when(paper.sourceId.nonEmpty)(s"Source ID: ${paper.sourceId}"),
                Option.when(paper.abstractOrSummary.nonEmpty)(s"\nAbstract / Summary:\n${paper.abstractOrSummary}"),
                Option.when(paper.quickTake.nonEmpty)(s"\nQuick Take:\n${paper.quickTake}"),
                Option.when(paper.caution.nonEmpty)(s"\nCaution:\n${paper.caution}")
              ).flatten.mkString("\n")
        }

        val inputs = Map[String, ujson.Value](
          "paper_id"       -> ujson.Str(paper.paperId),
          "document_title" -> ujson.Str(paper.title),
          "source_kind"    -> ujson.Str(if paper.assetType == "paper" then "paper" else "technical_note"),
          "source_text"    -> ujson.Str(textBody),
          "max_cards"      -> ujson.Num(maxCards.max(1).min(5))
        )
        engine.start("m1_document_curation", inputs, modeOverride)

  def startLiteratureDiscoveryForIntent(
      intentId: String,
      targetPaperCount: Int = 8,
      modeOverride: Option[ExecutionMode] = None
  ): Either[String, WorkflowRunRecord] =
    stateStore.getCurationIntent(intentId) match
      case None => Left(s"Curation Intent '$intentId' not found")
      case Some(intent) =>
        val inputs = Map[String, ujson.Value](
          "rq_id"                      -> ujson.Str(intent.rqId),
          "intent_id"                  -> ujson.Str(intent.intentId),
          "intent_title"               -> ujson.Str(intent.title),
          "research_question"          -> ujson.Str(intent.question),
          "exploration_context"        -> ujson.Str(intent.context),
          "approved_knowledge_summary" -> ujson.Str(intent.approvedKnowledgeSummary),
          "target_paper_count"         -> ujson.Num(targetPaperCount.max(1).min(25))
        )
        engine.start("m1_literature_discovery", inputs, modeOverride)

  /**
   * Merge an additional external LLM JSON response into an active `m1_literature_discovery` run
   * currently paused at `review_literature_candidates`.
   */
  def mergeExternalLiteratureResponse(
      runId: String,
      rawJson: String,
      sourceLabel: String = ""
  ): Either[String, (WorkflowRunRecord, LiteratureMergeStats)] =
    val parser = new M1LiteratureJsonParser()
    for
      run <- ledger.getRun(runId).toRight(s"Workflow run '$runId' not found")
      _ <- Either.cond(
        run.workflowId == "m1_literature_discovery" && run.status == RunStatus.AwaitingInteraction && run.currentStepId == "review_literature_candidates",
        (),
        s"현재 워크플로우 상태(${run.status.value}/${run.currentStepId})에서는 문헌 후보 병합을 수행할 수 없습니다."
      )
      existing <- run.context
        .get("discovery_result")
        .map(v => read[LiteratureDiscoveryResult](v))
        .toRight("기존 문헌 탐색 결과(discovery_result)를 찾지 못했습니다.")
      incoming <- parser.parseDiscoveryJson(rawJson, provider = if sourceLabel.trim.nonEmpty then sourceLabel.trim else "external_llm_json")
    yield
      val (merged, stats) = LiteratureCandidateMerger.merge(existing, incoming, sourceLabel)
      val updatedRun = run.copy(
        context = run.context + ("discovery_result" -> writeJs(merged)),
        errorMessage = None,
        updatedAt = LedgerStore.nowIso()
      )
      ledger.saveRun(updatedRun)
      (updatedRun, stats)

  /**
   * Paste another external LLM JSON response directly for a Research Question's CurationIntent,
   * creating a discovery run and jumping straight to `review_literature_candidates` (where more LLMs can also be merged).
   */
  def mergeAdditionalLiteratureResponseForIntent(
      intentId: String,
      rawJson: String,
      sourceLabel: String = "",
      targetPaperCount: Int = 12
  ): Either[String, WorkflowRunRecord] =
    for
      started <- startLiteratureDiscoveryForIntent(intentId, targetPaperCount, Some(ExecutionMode.ExternalManual))
      resumed <- engine.resumeWithExternalLlm(started.runId, rawJson)
    yield
      if sourceLabel.trim.nonEmpty && resumed.status == RunStatus.AwaitingInteraction then
        resumed.context.get("discovery_result").map(v => read[LiteratureDiscoveryResult](v)) match
          case Some(disc) =>
            val tagged = disc.copy(
              provider = sourceLabel.trim,
              mergedSources = List(sourceLabel.trim),
              papers = disc.papers.map(_.copy(recommendedBy = List(sourceLabel.trim)))
            )
            val saved = resumed.copy(context = resumed.context + ("discovery_result" -> writeJs(tagged)), updatedAt = LedgerStore.nowIso())
            ledger.saveRun(saved)
            saved
          case None => resumed
      else resumed

  /** Re-render the `m1_literature_discovery` prompt for a run so the user can copy it into another external LLM. */
  def renderDiscoveryPromptForRun(run: WorkflowRunRecord): Option[String] =
    engine.llmTasks.get("discover_literature_candidates").flatMap { task =>
      val promptInputs = task.inputMappings.flatMap { case (templateVar, stateKey) =>
        run.context.get(stateKey).map(templateVar -> _)
      }
      if promptInputs.size == task.inputMappings.size then
        promptRenderer.renderFile(task.promptPath, promptInputs).toOption
      else None
    }

  /** Compute canonical paperId for a LiteratureCandidate to check whether it is already on the Paper Shelf. */
  def canonicalPaperIdForCandidate(c: LiteratureCandidate): String =
    val doiOpt   = CitationIdentifiers.extractDoi(s"${c.sourceId} ${c.abstractUrl} ${c.landingUrl}")
    val arxivOpt = CitationIdentifiers.extractArxivId(s"${c.sourceId} ${c.abstractUrl} ${c.fullTextUrl} ${c.pdfUrl}")
    val canonicalKey =
      if doiOpt.isDefined then s"doi:${doiOpt.get.toLowerCase}"
      else if arxivOpt.isDefined then s"arxiv:${arxivOpt.get.toLowerCase.replaceAll("v\\d+$", "")}"
      else if c.sourceId.nonEmpty then c.sourceId.toLowerCase
      else c.title.toLowerCase.replaceAll("""\s+""", " ").trim
    ResearchFellowApp.deterministicId("paper", canonicalKey)

  // --- Phase 1: 2-Pass Paper Reading & Evidence Investigation ---

  private def loadPaperFullTextOrSummary(paper: PreservedPaper, maxChars: Int = 36000): String =
    paper.extractedDocumentId
      .flatMap(documentExtractor.loadCachedById)
      .map(doc => DocumentTextNormalizer.renderPlainText(doc).take(maxChars))
      .getOrElse {
        List(
          Some(s"Title: ${paper.title}"),
          Option.when(paper.authors.nonEmpty)(s"Authors: ${paper.authors.mkString(", ")}"),
          Option.when(paper.originalAbstract.nonEmpty)(s"\nAbstract:\n${paper.originalAbstract}"),
          Option.when(paper.abstractOrSummary.nonEmpty)(s"\nSummary:\n${paper.abstractOrSummary}"),
          Option.when(paper.quickTake.nonEmpty)(s"\nQuick Take:\n${paper.quickTake}")
        ).flatten.mkString("\n")
      }

  /** Pass 1: Extract source-grounded reading questions & tentative answers for a shelf paper. */
  def startPaperReadingPass1(
      paperId: String,
      rqIdOpt: Option[String] = None,
      maxQuestions: Int = 6,
      modeOverride: Option[ExecutionMode] = None
  ): Either[String, WorkflowRunRecord] =
    stateStore.getPreservedPaper(paperId) match
      case None => Left(s"Paper '$paperId' not found on Paper Shelf")
      case Some(paper) =>
        val rqById = stateStore.listResearchQuestions(500).map(r => r.rqId -> r).toMap
        val contextText = rqIdOpt.flatMap(rqById.get) match
          case Some(rq) => s"${rq.title} — ${rq.question} (${rq.context})"
          case None =>
            val linked = paper.effectiveQuestionLinks.flatMap(l => rqById.get(l.rqId))
            if linked.nonEmpty then linked.map(r => s"${r.title}: ${r.question}").mkString(" / ")
            else "특정 연구질문 미지정 (논문 자체의 핵심 주장·방법·한계 중심 정독)"

        val inputs = Map[String, ujson.Value](
          "paper_id"         -> ujson.Str(paper.paperId),
          "paper_title"      -> ujson.Str(paper.title),
          "research_context" -> ujson.Str(contextText),
          "source_text"      -> ujson.Str(loadPaperFullTextOrSummary(paper)),
          "max_questions"    -> ujson.Num(maxQuestions.max(1).min(8))
        )
        engine.start("m1_paper_reading_summary", inputs, modeOverride)

  /** Pass 2: Re-verify researcher-selected reading questions against full paper text without overwriting Pass 1. */
  def startEvidenceInvestigationPass2(
      paperId: String,
      questionIds: List[String],
      modeOverride: Option[ExecutionMode] = None
  ): Either[String, WorkflowRunRecord] =
    val cleanIds = questionIds.map(_.trim).filter(_.nonEmpty).distinct
    if cleanIds.isEmpty then Left("2차 근거 검증을 수행할 정독 질문을 1개 이상 선택하세요.")
    else
      stateStore.getPreservedPaper(paperId) match
        case None => Left(s"Paper '$paperId' not found on Paper Shelf")
        case Some(paper) =>
          val selected = stateStore.listReadingQuestionsForPaper(paperId).filter(q => cleanIds.contains(q.questionId))
          if selected.isEmpty then Left("선택한 정독 질문을 찾지 못했습니다.")
          else
            val formattedQuestions = selected.map { q =>
              val ev = if q.evidence.nonEmpty then q.evidence.mkString(" | ") else "없음"
              s"""- question_id: ${q.questionId}
                 |  question: ${q.question}
                 |  tentative_answer: ${q.tentativeAnswer}
                 |  pass1_evidence: $ev
                 |  pass1_uncertainty: ${q.uncertainty}""".stripMargin
            }.mkString("\n\n")

            val inputs = Map[String, ujson.Value](
              "paper_id"                -> ujson.Str(paper.paperId),
              "paper_title"             -> ujson.Str(paper.title),
              "selected_questions_text" -> ujson.Str(formattedQuestions),
              "source_text"             -> ujson.Str(loadPaperFullTextOrSummary(paper))
            )
            engine.start("m1_evidence_investigation", inputs, modeOverride)

  /** Promote selected Pass 1 / Pass 2 reading questions directly into lightweight curation approval. */
  def startCurationFromReadingQuestions(
      paperId: String,
      questionIds: List[String]
  ): Either[String, WorkflowRunRecord] =
    val cleanIds = questionIds.map(_.trim).filter(_.nonEmpty).distinct
    if cleanIds.isEmpty then Left("지식카드로 승격할 정독 질문을 1개 이상 선택하세요.")
    else
      stateStore.getPreservedPaper(paperId) match
        case None => Left(s"Paper '$paperId' not found on Paper Shelf")
        case Some(paper) =>
          val questions    = stateStore.listReadingQuestionsForPaper(paperId).filter(q => cleanIds.contains(q.questionId))
          val latestReview = stateStore.listEvidenceReviewsForPaper(paperId).groupBy(_.questionId).view.mapValues(_.head).toMap
          if questions.isEmpty then Left("선택한 정독 질문을 찾지 못했습니다.")
          else
            val candidates = questions.take(5).zipWithIndex.map { case (q, idx) =>
              val revOpt = latestReview.get(q.questionId)
              val claim = revOpt.map(_.refinedAnswer).filter(_.nonEmpty).getOrElse(q.tentativeAnswer)
              val combinedEvidence = (q.evidence ++ revOpt.map(_.additionalEvidence).getOrElse(Nil)).map(_.trim).filter(_.nonEmpty).distinct.take(5)
              val limits = revOpt
                .map(_.remainingUncertainty)
                .filter(_.nonEmpty)
                .orElse(Option(q.suggestedLimits).filter(_.nonEmpty))
                .orElse(Option(q.uncertainty).filter(_.nonEmpty))
                .getOrElse("원문에서 명시적 한계 미확인")
              val warnings = scala.collection.mutable.ListBuffer.empty[String]
              revOpt.foreach { r =>
                if r.verdict == "contradicted" then warnings += "2차 원문 검증 결과 1차 잠정 답변이 반박됨(contradicted) — 수정 내용 확인 필수"
                else if r.verdict == "insufficient" then warnings += "2차 원문 검증 결과 근거 불충분(insufficient) — 보류(hold) 권장"
              }
              val grounded = combinedEvidence.nonEmpty && !revOpt.exists(_.verdict == "insufficient")
              CandidateCard(
                candidateId = ResearchFellowApp.deterministicId("cand", s"$paperId|${q.questionId}|$idx"),
                title = q.question.take(80),
                claim = claim,
                evidence = combinedEvidence,
                labels = LabelNormalizer.normalizeList(q.suggestedLabels, maxCount = 5),
                conditions = if q.suggestedConditions.nonEmpty then q.suggestedConditions else "논문 실험 조건 기준",
                limits = limits,
                groundedInSource = grounded,
                warnings = warnings.toList,
                sourceExcerpt = combinedEvidence.mkString("\n"),
                sourceQuestionId = q.questionId
              )
            }

            val inputs = Map[String, ujson.Value](
              "paper_id"       -> ujson.Str(paper.paperId),
              "document_title" -> ujson.Str(paper.title),
              "source_kind"    -> ujson.Str(if paper.assetType == "paper" then "paper" else "technical_note"),
              "candidates"     -> writeJs(candidates)
            )
            engine.start("m1_reading_knowledge_curation", inputs)

  // --- Post-Hoc Knowledge Consolidation (Bottom-Up Max-5 Merging & Conflict Resolution) ---

  def analyzeKnowledgeConsolidation(): ConsolidationReport =
    KnowledgeConsolidator.analyze(
      activeCards = cardStore.listActive(),
      dismissedPairs = cardStore.listDismissedPairs(),
      retriever = cardRetriever,
      cacheEnvelope = consolidationCache.loadEnvelope()
    )

  /** Run bounded local LLM (Ollama) pairwise + bottom-up group semantic review and cache rationales. */
  def runLocalSemanticConsolidation(forceRefresh: Boolean = false): Either[String, String] =
    KnowledgeConsolidator
      .runLocalSemanticReview(
        activeCards = cardStore.listActive(),
        dismissedPairs = cardStore.listDismissedPairs(),
        retriever = cardRetriever,
        cache = consolidationCache,
        promptRenderer = promptRenderer,
        llmClient = llmClient,
        modelName = policy.ollama.model,
        forceRefresh = forceRefresh
      )
      .map { case (newlyPairs, newlyGroups, totalPairs) =>
        if totalPairs == 0 then "현재 의미 분석이 필요한 유사/충돌 후보 쌍이 없습니다."
        else if newlyPairs == 0 && newlyGroups == 0 then
          s"모든 후보 쌍(${totalPairs}건)과 통합 후보 그룹의 로컬 LLM(${policy.ollama.model}) 의미 분석이 이미 최신 캐시에 반영되어 있습니다."
        else
          s"로컬 LLM(${policy.ollama.model}) 분석 완료: 쌍 ${newlyPairs}건 · Bottom-Up 통합 그룹 ${newlyGroups}개 의미/대표 선정 이유를 반영했습니다."
      }

  /** Analyze one specific Bottom-Up group immediately via local LLM and cache the result. */
  def analyzeSpecificConsolidationGroup(cardIds: List[String]): Either[String, String] =
    val activeById = cardStore.listActive().map(c => c.cardId -> c).toMap
    val cards      = cardIds.map(_.trim).distinct.flatMap(activeById.get)
    KnowledgeConsolidator
      .analyzeSpecificGroup(
        cards = cards,
        cache = consolidationCache,
        promptRenderer = promptRenderer,
        llmClient = llmClient,
        modelName = policy.ollama.model
      )
      .map(cj => s"그룹(${cards.size}장) 로컬 LLM 분석 완료: '${cj.clusterTheme}'")

  /**
   * Fold secondary similar cards into one primary canonical card as append-only complementary sub-knowledge,
   * optionally re-synthesizing the primary card's title/claim/conditions/limits + researcher note,
   * then logically tombstone the folded cards (`merged_into:<primaryCardId>`).
   */
  def mergeSimilarCardsIntoPrimary(
      primaryCardId: String,
      mergedCardIds: List[String],
      synthesizedTitle: String = "",
      synthesizedClaim: String = "",
      synthesizedConditions: String = "",
      synthesizedLimits: String = "",
      researcherNote: String = "",
      memberRelations: Map[String, (String, String)] = Map.empty
  ): Either[String, String] =
    val activeById = cardStore.listActive().map(c => c.cardId -> c).toMap
    val primaryOpt = activeById.get(primaryCardId.trim)
    val others     = mergedCardIds.map(_.trim).filter(id => id.nonEmpty && id != primaryCardId.trim).distinct.flatMap(activeById.get)

    primaryOpt match
      case None => Left(s"대표 카드 '$primaryCardId'를 찾을 수 없습니다.")
      case Some(primary) =>
        if others.isEmpty then Left("대표 카드에 통합할 다른 카드를 1개 이상 선택하세요.")
        else
          val now = LedgerStore.nowIso()
          for other <- others do
            val (role, detail) = memberRelations.getOrElse(other.cardId, ("보강 근거", ""))
            val reinf = CardReinforcement(
              reinforcementId = ResearchFellowApp.deterministicId("reinf", s"${primary.cardId}|${other.cardId}|$now"),
              paperId = other.paperId,
              citation = other.citation,
              claimNote = other.claim,
              evidence = other.evidence,
              sourceExcerpt = other.sourceExcerpt,
              conditions = other.conditions,
              limits = other.limits,
              approvedAt = now,
              relationRole = role.trim,
              complementaryDetail = detail.trim,
              embeddedCard = Some(EmbeddedSubCard.fromKnowledgeCard(other))
            )
            cardStore.appendReinforcement(primary.cardId, reinf)
            // Preserve any prior reinforcements already attached to the folded card
            for prior <- other.reinforcements do
              cardStore.appendReinforcement(primary.cardId, prior)
            cardStore.appendTombstone(CardTombstone.create(other.cardId, s"merged_into:${primary.cardId}", now))

          val hasSynthesisEdit =
            synthesizedTitle.trim.nonEmpty ||
              synthesizedClaim.trim.nonEmpty ||
              synthesizedConditions.trim.nonEmpty ||
              synthesizedLimits.trim.nonEmpty ||
              researcherNote.trim.nonEmpty

          if hasSynthesisEdit then
            cardStore.appendSynthesisUpdate(
              targetCardId = primary.cardId,
              title = if synthesizedTitle.trim.nonEmpty then synthesizedTitle.trim else primary.title,
              claim = if synthesizedClaim.trim.nonEmpty then synthesizedClaim.trim else primary.claim,
              conditions = if synthesizedConditions.trim.nonEmpty then synthesizedConditions.trim else primary.conditions,
              limits = if synthesizedLimits.trim.nonEmpty then synthesizedLimits.trim else primary.limits,
              researcherNote =
                if researcherNote.trim.nonEmpty then researcherNote.trim
                else primary.researcherNote,
              updatedAt = now
            )

          ledger.recordPhenomenon(
            io.researchfellow.engine.ledger.PhenomenonRecord(
              id = ResearchFellowApp.deterministicId("ph", s"merge|${primary.cardId}|${others.map(_.cardId).mkString(",")}|$now"),
              phenomenonType = "knowledge_update",
              sourceActor = "researcher",
              targetActors = List("m1", "m2"),
              workflowRunId = "consolidation",
              payload = ujson.Obj(
                "action"          -> "consolidate_merge",
                "primary_card_id" -> primary.cardId,
                "final_title"     -> (if synthesizedTitle.trim.nonEmpty then synthesizedTitle.trim else primary.title),
                "merged_card_ids" -> ujson.Arr.from(others.map(o => ujson.Str(o.cardId))),
                "has_note"        -> researcherNote.trim.nonEmpty
              ),
              createdAt = now
            )
          )
          Right(s"${others.size}장의 카드를 대표 카드 [${primary.cardId}]의 하부 보완 지식으로 통합했습니다.")

  /** Append or update a researcher's conceptual memo on an approved knowledge card. */
  def saveCardResearcherNote(cardId: String, note: String): Either[String, String] =
    val active = cardStore.listActive()
    if !active.exists(_.cardId == cardId.trim) then Left(s"승인 카드 '$cardId'를 찾을 수 없습니다.")
    else
      cardStore.appendResearcherNote(cardId.trim, note, LedgerStore.nowIso())
      Right(s"[$cardId] 카드의 연구자 메모를 저장했습니다.")

  /** Mark two approved cards as a documented conflict without overwriting or deleting either card. */
  def markConflictBetweenCards(cardIdA: String, cardIdB: String, note: String = ""): Either[String, String] =
    val activeById = cardStore.listActive().map(c => c.cardId -> c).toMap
    if !activeById.contains(cardIdA) || !activeById.contains(cardIdB) || cardIdA == cardIdB then
      Left("유효한 서로 다른 두 개의 승인 카드를 선택하세요.")
    else
      val now = LedgerStore.nowIso()
      cardStore.appendConflictLink(cardIdA, cardIdB, note, now)
      ledger.recordPhenomenon(
        io.researchfellow.engine.ledger.PhenomenonRecord(
          id = ResearchFellowApp.deterministicId("ph", s"conflict|$cardIdA|$cardIdB|$now"),
          phenomenonType = "knowledge_update",
          sourceActor = "researcher",
          targetActors = List("m1", "m2"),
          workflowRunId = "consolidation",
          payload = ujson.Obj(
            "action"    -> "mark_conflict",
            "card_id_a" -> cardIdA,
            "card_id_b" -> cardIdB,
            "note"      -> note.trim
          ),
          createdAt = now
        )
      )
      Right(s"[$cardIdA] ↔ [$cardIdB] 카드를 충돌(contested) 관계로 연결했습니다. (양쪽 카드 모두 보존됨)")

  /** Dismiss a candidate pair from consolidation review (different contexts / not a duplicate or conflict). */
  def dismissConsolidationPair(cardIdA: String, cardIdB: String, reason: String = ""): Either[String, String] =
    if cardIdA.trim.isEmpty || cardIdB.trim.isEmpty || cardIdA == cardIdB then
      Left("유효한 카드 쌍이 아닙니다.")
    else
      cardStore.appendPairDismissal(cardIdA.trim, cardIdB.trim, reason, LedgerStore.nowIso())
      Right(s"[$cardIdA] ↔ [$cardIdB] 쌍을 정리 대상에서 제외했습니다.")

object ResearchFellowApp:
  def bootstrap(
      projectRoot: Path,
      specsDir: Path,
      dataDir: Path,
      llmClientOverride: Option[LlmClient] = None,
      citationLookupOverride: Option[CitationLookupService] = None,
      embeddingClientOverride: Option[EmbeddingClient] = None,
      arxivHtmlResolverOverride: Option[ArxivHtmlResolver] = None,
      autoDownloadPdfs: Boolean = true,
      extraLiteratureProviders: Map[String, LiteratureSearchProvider] = Map.empty
  ): Either[String, ResearchFellowApp] =
    for
      policy <- LlmExecutionPolicyLoader.loadFile(specsDir.resolve("llm_execution_policy.yaml"))
      curationWorkflow <- WorkflowLoader
        .loadFile(specsDir.resolve("workflows/m1/document_curation.yaml"))
        .left
        .map(errs => s"m1_document_curation validation failed: ${errs.mkString("; ")}")
      rqIntakeWorkflow <- WorkflowLoader
        .loadFile(specsDir.resolve("workflows/m2/research_question_intake.yaml"))
        .left
        .map(errs => s"m2_research_question_intake validation failed: ${errs.mkString("; ")}")
      litDiscoveryWorkflow <- WorkflowLoader
        .loadFile(specsDir.resolve("workflows/m1/literature_discovery.yaml"))
        .left
        .map(errs => s"m1_literature_discovery validation failed: ${errs.mkString("; ")}")
      paperSummaryWorkflow <- WorkflowLoader
        .loadFile(specsDir.resolve("workflows/m1/paper_summary.yaml"))
        .left
        .map(errs => s"m1_paper_summary validation failed: ${errs.mkString("; ")}")
      paperReadingWorkflow <- WorkflowLoader
        .loadFile(specsDir.resolve("workflows/m1/paper_reading.yaml"))
        .left
        .map(errs => s"m1_paper_reading_summary validation failed: ${errs.mkString("; ")}")
      evidenceInvWorkflow <- WorkflowLoader
        .loadFile(specsDir.resolve("workflows/m1/evidence_investigation.yaml"))
        .left
        .map(errs => s"m1_evidence_investigation validation failed: ${errs.mkString("; ")}")
      readingCurationWorkflow <- WorkflowLoader
        .loadFile(specsDir.resolve("workflows/m1/reading_curation.yaml"))
        .left
        .map(errs => s"m1_reading_knowledge_curation validation failed: ${errs.mkString("; ")}")
      extractTask         <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/extract_knowledge_candidates.yaml"))
      discoveryTask       <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/discover_literature_candidates.yaml"))
      paperSummaryTask    <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/summarize_paper.yaml"))
      readingQuestionsTask <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/extract_reading_questions.yaml"))
      evidenceInvTask     <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/investigate_reading_evidence.yaml"))
    yield
      val dbPath            = dataDir.resolve("research_fellow.db")
      val ledger            = new LedgerStore(dbPath)
      val stateStore        = new ResearchStateStore(dbPath)
      val cardStore         = new KnowledgeCardStore(dataDir.resolve("knowledge_cards.jsonl"))
      val documentExtractor = new CachedCompositeDocumentExtractor(dataDir.resolve("extracted_documents"))
      val pdfArchiveDir     = dataDir.resolve("pdfs")
      val bibFilePath       = dataDir.resolve("research_fellow.bib")
      Files.createDirectories(pdfArchiveDir)
      val arxivHtmlResolver = arxivHtmlResolverOverride.getOrElse(
        if autoDownloadPdfs then new LiveArxivHtmlResolver() else DisabledArxivHtmlResolver
      )
      val citationLookup    = citationLookupOverride.getOrElse(new ScholarlyCitationLookupService())
      val embeddingClient   = embeddingClientOverride.getOrElse(new OllamaEmbeddingClient(policy.ollama))
      val cardRetriever      = new SemanticCardRetriever(dataDir.resolve("card_embeddings_cache.json"), embeddingClient)
      val consolidationCache = new SemanticConsolidationCache(dataDir.resolve("consolidation_semantic_cache.json"))
      val renderer           = new PromptRenderer(projectRoot)
      val llmClient         = llmClientOverride.getOrElse(new OllamaLlmClient(policy.ollama))

      val m1CardParser         = new M1CandidateParser()
      val m1LitParser          = new M1LiteratureJsonParser()
      val m1SummaryParser      = new M1PaperSummaryJsonParser()
      val m1ReadingQParser     = new M1ReadingQuestionsJsonParser()
      val m1EvidenceInvParser  = new M1EvidenceInvestigationJsonParser()

      val llmExecutor = new LlmTaskExecutor(
        renderer = renderer,
        policy = policy,
        client = llmClient,
        parsers = Map(
          extractTask.parserId          -> m1CardParser,
          discoveryTask.parserId        -> m1LitParser,
          paperSummaryTask.parserId     -> m1SummaryParser,
          readingQuestionsTask.parserId -> m1ReadingQParser,
          evidenceInvTask.parserId      -> m1EvidenceInvParser
        )
      )

      val providers: Map[String, LiteratureSearchProvider] =
        Map(
          "arxiv_api"            -> new DisabledApiLiteratureProvider("arxiv_api"),
          "semantic_scholar_api" -> new DisabledApiLiteratureProvider("semantic_scholar_api"),
          "openalex_api"         -> new DisabledApiLiteratureProvider("openalex_api")
        ) ++ extraLiteratureProviders

      // --- M1 Document Curation Capabilities (Bound to Paper Shelf) ---

      val submitDecisionHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val paperId       = ctx.state.get("paper_id").map(_.str).getOrElse("")
          val title         = ctx.state.get("document_title").map(_.str).getOrElse("Untitled")
          val rawCandidates = ctx.state.get("candidates").map(v => read[List[CandidateCard]](v)).getOrElse(Nil)
          val prepared = rawCandidates.map { c =>
            if !c.groundedInSource then
              c.copy(suggestedAction = "hold", assessmentReason = "원문 발췌 근거 미확인 — 보류 또는 원문 확인 권장")
            else
              c.copy(suggestedAction = "new", assessmentReason = "")
          }
          val drId = s"dr-${ctx.runId.stripPrefix("run-")}"
          val emitPayload = ujson.Obj(
            "decision_request_id" -> drId,
            "paper_id"            -> paperId,
            "document_title"      -> title,
            "candidate_count"     -> prepared.size,
            "candidate_ids"       -> ujson.Arr.from(prepared.map(c => ujson.Str(c.candidateId)))
          )
          CapabilityResult.Produced(
            values = Map(
              "decision_request_id" -> ujson.Str(drId),
              "candidates"          -> writeJs(prepared)
            ),
            emittedPayloads = Map("decision_request" -> emitPayload)
          )

      val commitKnowledgeHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val paperId    = ctx.state.get("paper_id").map(_.str).getOrElse("")
          val title      = ctx.state.get("document_title").map(_.str).getOrElse("Untitled")
          val sourceKind = ctx.state.get("source_kind").map(_.str).getOrElse("paper")
          val drId       = ctx.state.get("decision_request_id").map(_.str).getOrElse("")
          val candidates = ctx.state.get("candidates").map(v => read[List[CandidateCard]](v)).getOrElse(Nil)
          val decisions  = ctx.state.get("card_decisions").map(v => read[List[CardDecision]](v)).getOrElse(Nil)

          val boundPaperOpt = Option(paperId).filter(_.nonEmpty).flatMap(stateStore.getPreservedPaper)
          val paperCitation = boundPaperOpt match
            case Some(p) =>
              PaperCitation(
                paperId = p.paperId,
                title = p.title,
                authors = p.authors,
                publicationYear = p.publicationYear,
                venue = p.venue,
                doi = p.doi,
                sourceId = p.sourceId,
                abstractUrl = p.abstractUrl,
                documentId = p.extractedDocumentId.getOrElse("")
              )
            case None =>
              PaperCitation(paperId = paperId, title = title)

          val activeById   = cardStore.listActive().map(c => c.cardId -> c).toMap
          val decisionById = decisions.map(d => d.candidateId -> d).toMap
          val now          = LedgerStore.nowIso()

          val approved       = scala.collection.mutable.ListBuffer.empty[KnowledgeCard]
          val reinforcedIds  = scala.collection.mutable.ListBuffer.empty[String]
          val conflictIds    = scala.collection.mutable.ListBuffer.empty[String]
          val curatedQIds    = scala.collection.mutable.ListBuffer.empty[String]
          var heldCount      = 0
          var rejected       = 0

          for cand <- candidates do
            decisionById.get(cand.candidateId) match
              case Some(dec) if dec.action.equalsIgnoreCase("approve") || dec.action.equalsIgnoreCase("new") =>
                val finalTitle = dec.editedTitle.map(_.trim).filter(_.nonEmpty).getOrElse(cand.title)
                val finalClaim = dec.editedClaim.map(_.trim).filter(_.nonEmpty).getOrElse(cand.claim)
                val cardId     = deterministicId("kc", s"$paperId|$title|$finalTitle|$finalClaim")
                approved += KnowledgeCard(
                  cardId = cardId,
                  title = finalTitle,
                  claim = finalClaim,
                  evidence = cand.evidence,
                  labels = cand.labels,
                  conditions = cand.conditions,
                  limits = cand.limits,
                  sourceTitle = boundPaperOpt.map(_.title).getOrElse(title),
                  sourceKind = sourceKind,
                  workflowRunId = ctx.runId,
                  decisionRequestId = drId,
                  approvedAt = now,
                  paperId = boundPaperOpt.map(_.paperId).getOrElse(paperId),
                  citation = paperCitation,
                  sourceExcerpt = cand.sourceExcerpt,
                  status = "approved"
                )
                if cand.sourceQuestionId.nonEmpty then curatedQIds += cand.sourceQuestionId

              case Some(dec) if dec.action.equalsIgnoreCase("reinforce") =>
                val targetId = Option(dec.targetCardId).map(_.trim).filter(_.nonEmpty).getOrElse(cand.targetCardId)
                if targetId.nonEmpty && activeById.contains(targetId) then
                  val finalClaim = dec.editedClaim.map(_.trim).filter(_.nonEmpty).getOrElse(cand.claim)
                  val reinf = CardReinforcement(
                    reinforcementId = deterministicId("reinf", s"$targetId|$paperId|$finalClaim|$now"),
                    paperId = boundPaperOpt.map(_.paperId).getOrElse(paperId),
                    citation = paperCitation,
                    claimNote = finalClaim,
                    evidence = cand.evidence,
                    sourceExcerpt = cand.sourceExcerpt,
                    conditions = cand.conditions,
                    limits = cand.limits,
                    approvedAt = now
                  )
                  cardStore.appendReinforcement(targetId, reinf)
                  reinforcedIds += targetId
                  if cand.sourceQuestionId.nonEmpty then curatedQIds += cand.sourceQuestionId
                else
                  heldCount += 1

              case Some(dec) if dec.action.equalsIgnoreCase("conflict") =>
                val targetId   = Option(dec.targetCardId).map(_.trim).filter(_.nonEmpty).getOrElse(cand.targetCardId)
                val finalTitle = dec.editedTitle.map(_.trim).filter(_.nonEmpty).getOrElse(cand.title)
                val finalClaim = dec.editedClaim.map(_.trim).filter(_.nonEmpty).getOrElse(cand.claim)
                val cardId     = deterministicId("kc", s"conflict|$paperId|$title|$finalTitle|$finalClaim")
                approved += KnowledgeCard(
                  cardId = cardId,
                  title = finalTitle,
                  claim = finalClaim,
                  evidence = cand.evidence,
                  labels = cand.labels,
                  conditions = cand.conditions,
                  limits = cand.limits,
                  sourceTitle = boundPaperOpt.map(_.title).getOrElse(title),
                  sourceKind = sourceKind,
                  workflowRunId = ctx.runId,
                  decisionRequestId = drId,
                  approvedAt = now,
                  paperId = boundPaperOpt.map(_.paperId).getOrElse(paperId),
                  citation = paperCitation,
                  sourceExcerpt = cand.sourceExcerpt,
                  status = "contested",
                  conflictsWithCardIds = Option(targetId).filter(_.nonEmpty).toList
                )
                conflictIds += cardId
                if cand.sourceQuestionId.nonEmpty then curatedQIds += cand.sourceQuestionId

              case Some(dec) if dec.action.equalsIgnoreCase("hold") =>
                heldCount += 1

              case _ =>
                rejected += 1

          val approvedList = approved.toList
          cardStore.appendApproved(approvedList)
          if curatedQIds.nonEmpty then stateStore.markReadingQuestionsStatus(curatedQIds.toList, "curated")

          val statusSummary = s"approved=${approvedList.size}, reinforced=${reinforcedIds.size}, conflict=${conflictIds.size}, held=$heldCount, rejected=$rejected"
          val decisionPayload = ujson.Obj(
            "decision_request_id" -> drId,
            "paper_id"            -> paperId,
            "approved_card_ids"   -> ujson.Arr.from(approvedList.map(c => ujson.Str(c.cardId))),
            "reinforced_card_ids" -> ujson.Arr.from(reinforcedIds.map(ujson.Str(_))),
            "conflict_card_ids"   -> ujson.Arr.from(conflictIds.map(ujson.Str(_))),
            "held_count"          -> heldCount,
            "rejected_count"      -> rejected
          )
          val knowledgeUpdatePayload = ujson.Obj(
            "paper_id"            -> paperId,
            "document_title"      -> boundPaperOpt.map(_.title).getOrElse(title),
            "approved_count"      -> approvedList.size,
            "approved_card_ids"   -> ujson.Arr.from(approvedList.map(c => ujson.Str(c.cardId))),
            "reinforced_count"    -> reinforcedIds.size,
            "reinforced_card_ids" -> ujson.Arr.from(reinforcedIds.map(ujson.Str(_))),
            "conflict_count"      -> conflictIds.size,
            "held_count"          -> heldCount
          )

          CapabilityResult.Produced(
            values = Map(
              "approved_cards"   -> writeJs(approvedList),
              "rejected_count"   -> ujson.Num(rejected),
              "reinforced_count" -> ujson.Num(reinforcedIds.size),
              "conflict_count"   -> ujson.Num(conflictIds.size),
              "held_count"       -> ujson.Num(heldCount),
              "summary_status"   -> ujson.Str(statusSummary)
            ),
            emittedPayloads = Map(
              "decision"         -> decisionPayload,
              "knowledge_update" -> knowledgeUpdatePayload
            )
          )

      // --- M2 Research Question Intake Capabilities (Embedding + Lexical Top-K Retrieval) ---

      val inspectRqContextHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val title    = ctx.state.get("question_title").map(_.str).getOrElse("").trim
          val question = ctx.state.get("research_question").map(_.str).getOrElse("").trim
          val context  = ctx.state.get("exploration_context").map(_.str).getOrElse("").trim

          val activeCards = cardStore.listActive()
          val hits        = cardRetriever.search(s"$title $question $context", activeCards, topK = 10)
          val summary     = LexicalCardRetriever.formatSummaryForPrompt(hits)
          val rqId        = deterministicId("rq", s"$title|$question")
          val now         = LedgerStore.nowIso()

          val rqRecord = ResearchQuestionRecord(
            rqId = rqId,
            title = if title.nonEmpty then title else question.take(60),
            question = question,
            context = context,
            status = "exploring",
            matchedCardIds = hits.map(_.cardId),
            inspectionSummary = summary,
            createdAt = now
          )
          stateStore.saveResearchQuestion(rqRecord)

          CapabilityResult.Produced(
            values = Map(
              "rq_id"              -> ujson.Str(rqId),
              "matched_cards"      -> writeJs(hits),
              "matched_card_count" -> ujson.Num(hits.size),
              "inspection_summary" -> ujson.Str(summary)
            )
          )

      val startRqExplorationHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val rqId     = ctx.state.get("rq_id").map(_.str).getOrElse("")
          val title    = ctx.state.get("question_title").map(_.str).getOrElse("")
          val question = ctx.state.get("research_question").map(_.str).getOrElse("")
          val context  = ctx.state.get("exploration_context").map(_.str).getOrElse("")
          val count    = ctx.state.get("matched_card_count").flatMap(_.numOpt).map(_.toInt).getOrElse(0)
          val summary  = ctx.state.get("inspection_summary").map(_.str).getOrElse("")
          val intentId = deterministicId("ci", s"$rqId|${ctx.runId}")
          val now      = LedgerStore.nowIso()

          val intent = CurationIntentRecord(
            intentId = intentId,
            rqId = rqId,
            title = title,
            question = question,
            context = context,
            approvedKnowledgeSummary = summary,
            status = "ready",
            createdAt = now
          )
          stateStore.saveCurationIntent(intent)

          val intentPayload = ujson.Obj(
            "intent_id"          -> intentId,
            "rq_id"              -> rqId,
            "title"              -> title,
            "question"           -> question,
            "matched_card_count" -> count,
            "status"             -> "ready"
          )
          val advicePayload = ujson.Obj(
            "rq_id"              -> rqId,
            "intent_id"          -> intentId,
            "matched_card_count" -> count,
            "next_action"        -> "M1 외부 LLM 문헌 탐색을 실행해 관련 논문을 발견하세요."
          )

          CapabilityResult.Produced(
            values = Map(
              "intent_id"       -> ujson.Str(intentId),
              "curation_intent" -> writeJs(intent),
              "status"          -> ujson.Str("curation_intent_dispatched")
            ),
            emittedPayloads = Map(
              "curation_intent" -> intentPayload,
              "advice_report"   -> advicePayload
            )
          )

      // --- M1 Literature Discovery Capabilities (Canonical Paper ID + M:N RQ Links) ---

      val preservePapersHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val rqId       = ctx.state.get("rq_id").map(_.str).getOrElse("")
          val intentId   = ctx.state.get("intent_id").map(_.str).getOrElse("")
          val rqTitle    = stateStore.listResearchQuestions(500).find(_.rqId == rqId).map(_.title)
            .orElse(ctx.state.get("intent_title").map(_.str))
            .getOrElse("")
          val discovery  = read[LiteratureDiscoveryResult](ctx.state("discovery_result"))
          val selectedId = read[List[String]](ctx.state("selected_candidate_ids")).toSet
          val now        = LedgerStore.nowIso()

          val selected = discovery.papers.filter(p => selectedId.contains(p.candidateId))
          val nowYm    = CitationDate.currentYearMonth()
          val preserved = selected.map { c =>
            // Canonical Paper ID is independent of rqId so the same paper can link M:N to multiple RQs!
            val canonicalKey =
              if c.sourceId.nonEmpty then c.sourceId.toLowerCase.replaceAll("""v\d+$""", "")
              else c.title.toLowerCase.replaceAll("""\s+""", " ").trim
            val paperId = deterministicId("paper", canonicalKey)

            val newLink = PaperQuestionLink(
              rqId = rqId,
              rqTitle = rqTitle,
              intentId = intentId,
              whyRelevant = c.whyRelevant,
              relevanceScore = c.relevanceScore,
              linkedAt = now
            )

            val mergedPaper = stateStore.getPreservedPaper(paperId) match
              case Some(existing) =>
                existing
                  .copy(
                    abstractUrl = if existing.abstractUrl.nonEmpty then existing.abstractUrl else c.abstractUrl,
                    fullTextUrl = if existing.fullTextUrl.nonEmpty then existing.fullTextUrl else c.fullTextUrl,
                    pdfUrl = if existing.pdfUrl.nonEmpty then existing.pdfUrl else c.pdfUrl,
                    landingUrl = if existing.landingUrl.nonEmpty then existing.landingUrl else c.landingUrl,
                    abstractOrSummary =
                      if c.abstractOrSummary.length > existing.abstractOrSummary.length then c.abstractOrSummary
                      else existing.abstractOrSummary,
                    quickTake = if existing.quickTake.nonEmpty then existing.quickTake else c.quickTake,
                    citationCount = c.citationCount.orElse(existing.citationCount),
                    citationSource = if c.citationCount.isDefined then c.citationSource else existing.citationSource,
                    citationCheckedAt = if c.citationCount.isDefined then nowYm else existing.citationCheckedAt,
                    originalAbstract = if existing.originalAbstract.nonEmpty then existing.originalAbstract else c.originalAbstract,
                    labels = LabelNormalizer.normalizeList(existing.labels ++ c.labels, maxCount = 7)
                  )
                  .withMergedQuestionLink(newLink)
              case None =>
                PreservedPaper(
                  paperId = paperId,
                  rqId = rqId,
                  intentId = intentId,
                  title = c.title,
                  authors = c.authors,
                  publicationYear = c.publicationYear,
                  sourceId = c.sourceId,
                  abstractUrl = c.abstractUrl,
                  fullTextUrl = c.fullTextUrl,
                  pdfUrl = c.pdfUrl,
                  landingUrl = c.landingUrl,
                  abstractOrSummary = c.abstractOrSummary,
                  citationCount = c.citationCount,
                  citationSource = c.citationSource,
                  relevanceScore = c.relevanceScore,
                  quickTake = c.quickTake,
                  whyRelevant = c.whyRelevant,
                  caution = c.caution,
                  preservedAt = now,
                  citationLookupSource = "external_llm_json",
                  assetType = "paper",
                  intakeSource = "literature_discovery",
                  shelfStatus = "reference",
                  citationCheckedAt = if c.citationCount.isDefined then nowYm else "",
                  questionLinks = List(newLink),
                  originalAbstract = c.originalAbstract,
                  labels = LabelNormalizer.normalizeList(c.labels, maxCount = 7)
                )

            val withHtmlUrl =
              if ArxivHtmlResolver.isHtmlUrl(mergedPaper.fullTextUrl) then mergedPaper
              else
                arxivHtmlResolver
                  .resolveHtmlUrl(mergedPaper.sourceId, mergedPaper.abstractUrl, mergedPaper.pdfUrl, mergedPaper.fullTextUrl)
                  .map(htmlUrl => mergedPaper.copy(fullTextUrl = htmlUrl))
                  .getOrElse(mergedPaper)

            val withCitations =
              if withHtmlUrl.citationCount.isEmpty then citationLookup.enrichCitationCount(withHtmlUrl)
              else withHtmlUrl

            val withLocalPdf =
              if autoDownloadPdfs && withCitations.pdfUrl.nonEmpty && withCitations.localPdfPath.isEmpty then
                PdfDownloader.downloadBytes(withCitations.pdfUrl) match
                  case Right(bytes) =>
                    val savedPath    = PdfFileNamer.archiveUniquePdf(pdfArchiveDir, withCitations, bytes)
                    val extractedOpt = documentExtractor.extract(savedPath.getFileName.toString, bytes).toOption
                    val absFromPdf   = extractedOpt.flatMap(DocumentTextNormalizer.extractAbstractFromDocument)
                    withCitations.copy(
                      localPdfPath = savedPath.toAbsolutePath.toString,
                      extractedDocumentId = extractedOpt.map(_.documentId).orElse(withCitations.extractedDocumentId),
                      extractedFileName = extractedOpt.map(_.fileName).orElse(withCitations.extractedFileName),
                      originalAbstract =
                        if withCitations.originalAbstract.nonEmpty then withCitations.originalAbstract
                        else absFromPdf.getOrElse("")
                    )
                  case Left(_) => withCitations
              else withCitations

            if withLocalPdf.originalAbstract.nonEmpty then withLocalPdf
            else
              citationLookup
                .fetchOriginalAbstract(withLocalPdf)
                .map(abs => withLocalPdf.copy(originalAbstract = abs))
                .getOrElse(withLocalPdf)
          }

          stateStore.savePreservedPapers(preserved)
          BibDeskExporter.writeBibFile(
            stateStore.listPreservedPapers(500),
            stateStore.listResearchQuestions(500).map(r => r.rqId -> r.title).toMap,
            bibFilePath
          )
          if intentId.nonEmpty then stateStore.markCurationIntentCompleted(intentId)
          if rqId.nonEmpty then stateStore.markResearchQuestionExplored(rqId)

          val statusStr = s"preserved=${preserved.size}/${discovery.papers.size}"
          val advicePayload = ujson.Obj(
            "rq_id"            -> rqId,
            "intent_id"        -> intentId,
            "discovered_count" -> discovery.papers.size,
            "preserved_count"  -> preserved.size,
            "preserved_ids"    -> ujson.Arr.from(preserved.map(p => ujson.Str(p.paperId))),
            "search_summary"   -> discovery.searchSummary
          )

          CapabilityResult.Produced(
            values = Map(
              "preserved_papers" -> writeJs(preserved),
              "preserved_count"  -> ujson.Num(preserved.size),
              "summary_status"   -> ujson.Str(statusStr)
            ),
            emittedPayloads = Map(
              "advice_report" -> advicePayload
            )
          )

      // --- M1 Paper Summary Regeneration Capability ---

      val applyPaperSummaryHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val paperId = ctx.state.get("paper_id").map(_.str).getOrElse("")
          val parsed  = read[StructuredPaperSummary](ctx.state("summary_payload"))
          stateStore.updatePaperSummary(
            paperId,
            parsed.formattedSummary,
            parsed.quickTake,
            parsed.caution,
            parsed.originalAbstract,
            parsed.labels
          ) match
            case None => CapabilityResult.Failed(s"Paper '$paperId' not found on Paper Shelf")
            case Some(updated) =>
              BibDeskExporter.writeBibFile(
                stateStore.listPreservedPapers(500),
                stateStore.listResearchQuestions(500).map(r => r.rqId -> r.title).toMap,
                bibFilePath
              )
              CapabilityResult.Produced(
                values = Map(
                  "updated_paper"  -> writeJs(updated),
                  "summary_status" -> ujson.Str("paper_summary_updated")
                ),
                emittedPayloads = Map(
                  "advice_report" -> ujson.Obj(
                    "paper_id" -> paperId,
                    "title"    -> updated.title,
                    "status"   -> "paper_summary_updated"
                  )
                )
              )

      // --- Phase 1: 2-Pass Paper Reading & Evidence Investigation Capabilities ---

      val commitReadingQuestionsHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val paperId = ctx.state.get("paper_id").map(_.str).getOrElse("")
          val parsed  = read[List[ParsedReadingQuestion]](ctx.state("reading_questions_payload"))
          val now     = LedgerStore.nowIso()
          val records = parsed.zipWithIndex.map { case (q, idx) =>
            ReadingQuestionRecord(
              questionId = deterministicId("rqst", s"$paperId|${q.question}|$idx"),
              paperId = paperId,
              question = q.question,
              tentativeAnswer = q.tentativeAnswer,
              evidence = q.evidence,
              uncertainty = q.uncertainty,
              researchRelevance = q.researchRelevance,
              suggestedLabels = q.suggestedLabels,
              suggestedConditions = q.suggestedConditions,
              suggestedLimits = q.suggestedLimits,
              status = "open",
              createdAt = now
            )
          }
          stateStore.saveReadingQuestions(records)
          CapabilityResult.Produced(
            values = Map(
              "saved_questions"      -> writeJs(records),
              "saved_question_count" -> ujson.Num(records.size),
              "summary_status"       -> ujson.Str(s"reading_questions_saved=${records.size}")
            ),
            emittedPayloads = Map(
              "advice_report" -> ujson.Obj(
                "paper_id"             -> paperId,
                "saved_question_count" -> records.size,
                "question_ids"         -> ujson.Arr.from(records.map(r => ujson.Str(r.questionId)))
              )
            )
          )

      val commitEvidenceReviewsHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val paperId = ctx.state.get("paper_id").map(_.str).getOrElse("")
          val parsed  = read[List[ParsedEvidenceReview]](ctx.state("evidence_reviews_payload"))
          val now     = LedgerStore.nowIso()
          val records = parsed.zipWithIndex.map { case (r, idx) =>
            EvidenceReviewRecord(
              reviewId = deterministicId("evrev", s"$paperId|${r.questionId}|$now|$idx"),
              questionId = r.questionId,
              paperId = paperId,
              verdict = r.verdict,
              refinedAnswer = r.refinedAnswer,
              additionalEvidence = r.additionalEvidence,
              remainingUncertainty = r.remainingUncertainty,
              createdAt = now
            )
          }
          stateStore.saveEvidenceReviews(records)
          // Mark reviewed questions as investigated WITHOUT overwriting first-pass text!
          stateStore.markReadingQuestionsStatus(records.map(_.questionId), "investigated")
          CapabilityResult.Produced(
            values = Map(
              "saved_reviews"      -> writeJs(records),
              "saved_review_count" -> ujson.Num(records.size),
              "summary_status"     -> ujson.Str(s"evidence_reviews_saved=${records.size}")
            ),
            emittedPayloads = Map(
              "advice_report" -> ujson.Obj(
                "paper_id"           -> paperId,
                "saved_review_count" -> records.size,
                "verdicts"           -> ujson.Obj.from(records.groupBy(_.verdict).view.mapValues(xs => ujson.Num(xs.size)))
              )
            )
          )

      val engine = new WorkflowEngine(
        workflows = Map(
          curationWorkflow.id        -> curationWorkflow,
          rqIntakeWorkflow.id        -> rqIntakeWorkflow,
          litDiscoveryWorkflow.id    -> litDiscoveryWorkflow,
          paperSummaryWorkflow.id    -> paperSummaryWorkflow,
          paperReadingWorkflow.id    -> paperReadingWorkflow,
          evidenceInvWorkflow.id     -> evidenceInvWorkflow,
          readingCurationWorkflow.id -> readingCurationWorkflow
        ),
        llmTasks = Map(
          extractTask.id          -> extractTask,
          discoveryTask.id        -> discoveryTask,
          paperSummaryTask.id     -> paperSummaryTask,
          readingQuestionsTask.id -> readingQuestionsTask,
          evidenceInvTask.id      -> evidenceInvTask
        ),
        llmExecutor = llmExecutor,
        capabilities = Map(
          "submit_curation_decision_request"    -> submitDecisionHandler,
          "commit_approved_knowledge"           -> commitKnowledgeHandler,
          "inspect_research_question_context"   -> inspectRqContextHandler,
          "start_research_question_exploration" -> startRqExplorationHandler,
          "preserve_selected_papers"            -> preservePapersHandler,
          "apply_paper_summary"                 -> applyPaperSummaryHandler,
          "commit_reading_questions"            -> commitReadingQuestionsHandler,
          "commit_evidence_reviews"             -> commitEvidenceReviewsHandler
        ),
        ledger = ledger
      )

      ResearchFellowApp(engine, ledger, cardStore, stateStore, documentExtractor, pdfArchiveDir, bibFilePath, arxivHtmlResolver, citationLookup, cardRetriever, policy, llmClient, providers, autoDownloadPdfs, renderer, consolidationCache)

  def deterministicId(prefix: String, seed: String): String =
    val digest = MessageDigest
      .getInstance("SHA-256")
      .digest(seed.getBytes(StandardCharsets.UTF_8))
    val hex = digest.take(6).map(b => f"${b & 0xff}%02x").mkString
    s"$prefix-$hex"
