package io.researchfellow.domain.curation

import io.researchfellow.domain.documents.{ArxivHtmlResolver, CachedCompositeDocumentExtractor, DisabledArxivHtmlResolver, DocumentTextNormalizer, ExtractedDocument, LiveArxivHtmlResolver, PdfDownloader}
import io.researchfellow.domain.literature.*
import io.researchfellow.domain.memory.{KnowledgeCardStore, ResearchStateStore}
import io.researchfellow.domain.model.*
import io.researchfellow.domain.retrieval.{EmbeddingClient, LexicalCardRetriever, OllamaEmbeddingClient, SemanticCardRetriever}
import io.researchfellow.engine.dsl.{ExecutionMode, LlmExecutionPolicy, LlmExecutionPolicyLoader, LlmTaskLoader, WorkflowLoader}
import io.researchfellow.engine.ledger.{LedgerStore, WorkflowRunRecord}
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
    arxivHtmlResolver: ArxivHtmlResolver,
    citationLookup: CitationLookupService,
    cardRetriever: SemanticCardRetriever,
    policy: LlmExecutionPolicy,
    llmClient: LlmClient,
    literatureProviders: Map[String, LiteratureSearchProvider]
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
      shelfStatus: String = "reference"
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

      val storedPdfPath =
        if fileName.toLowerCase.endsWith(".pdf") then
          val target = pdfArchiveDir.resolve(s"$paperId.pdf")
          try
            Files.createDirectories(pdfArchiveDir)
            Files.write(target, content)
            target.toAbsolutePath.toString
          catch case _: Exception => existing.map(_.localPdfPath).getOrElse("")
        else existing.map(_.localPdfPath).getOrElse("")

      val resolvedHtmlUrl = arxivHtmlResolver
        .resolveHtmlUrl(
          sourceId = if resolved.sourceId.nonEmpty then resolved.sourceId else doc.documentId,
          abstractUrl = resolved.abstractUrl,
          pdfUrl = resolved.pdfUrl,
          currentFullTextUrl = existing.map(_.fullTextUrl).getOrElse("")
        )
        .getOrElse(existing.map(_.fullTextUrl).getOrElse(""))

      val paper = PreservedPaper(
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
        abstractOrSummary = existing.map(_.abstractOrSummary).filter(_.nonEmpty).getOrElse(doc.pages.headOption.map(_.text.take(600)).getOrElse("")),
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
        localPdfPath = storedPdfPath
      )

      stateStore.savePreservedPapers(List(paper))
      PaperIntakeResult(paper, doc, resolved)
    }

  /** Download the paper's `pdfUrl` into `data/pdfs/<paperId>.pdf` and extract/cache text immediately. */
  def downloadAndAttachPdf(paperId: String): Either[String, PreservedPaper] =
    for
      paper <- stateStore.getPreservedPaper(paperId).toRight(s"Paper '$paperId' not found on Paper Shelf")
      url   <- Option(paper.pdfUrl).map(_.trim).filter(_.nonEmpty).toRight("이 논문에 등록된 pdf_url이 없습니다.")
      targetPath = pdfArchiveDir.resolve(s"$paperId.pdf")
      bytes <- PdfDownloader.downloadToFile(url, targetPath)
      extractedOpt = documentExtractor.extract(s"$paperId.pdf", bytes).toOption
    yield
      val updated = paper.copy(
        localPdfPath = targetPath.toAbsolutePath.toString,
        extractedDocumentId = extractedOpt.map(_.documentId).orElse(paper.extractedDocumentId),
        extractedFileName = extractedOpt.map(_.fileName).orElse(paper.extractedFileName)
      )
      stateStore.savePreservedPapers(List(updated))
      updated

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
      extractTask      <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/extract_knowledge_candidates.yaml"))
      discoveryTask    <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/discover_literature_candidates.yaml"))
      paperSummaryTask <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/summarize_paper.yaml"))
    yield
      val dbPath            = dataDir.resolve("research_fellow.db")
      val ledger            = new LedgerStore(dbPath)
      val stateStore        = new ResearchStateStore(dbPath)
      val cardStore         = new KnowledgeCardStore(dataDir.resolve("knowledge_cards.jsonl"))
      val documentExtractor = new CachedCompositeDocumentExtractor(dataDir.resolve("extracted_documents"))
      val pdfArchiveDir     = dataDir.resolve("pdfs")
      Files.createDirectories(pdfArchiveDir)
      val arxivHtmlResolver = arxivHtmlResolverOverride.getOrElse(
        if autoDownloadPdfs then new LiveArxivHtmlResolver() else DisabledArxivHtmlResolver
      )
      val citationLookup    = citationLookupOverride.getOrElse(new ScholarlyCitationLookupService())
      val embeddingClient   = embeddingClientOverride.getOrElse(new OllamaEmbeddingClient(policy.ollama))
      val cardRetriever     = new SemanticCardRetriever(dataDir.resolve("card_embeddings_cache.json"), embeddingClient)
      val renderer          = new PromptRenderer(projectRoot)
      val llmClient         = llmClientOverride.getOrElse(new OllamaLlmClient(policy.ollama))

      val m1CardParser    = new M1CandidateParser()
      val m1LitParser     = new M1LiteratureJsonParser()
      val m1SummaryParser = new M1PaperSummaryJsonParser()

      val llmExecutor = new LlmTaskExecutor(
        renderer = renderer,
        policy = policy,
        client = llmClient,
        parsers = Map(
          extractTask.parserId      -> m1CardParser,
          discoveryTask.parserId    -> m1LitParser,
          paperSummaryTask.parserId -> m1SummaryParser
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
          val paperId    = ctx.state.get("paper_id").map(_.str).getOrElse("")
          val title      = ctx.state.get("document_title").map(_.str).getOrElse("Untitled")
          val candidates = ctx.state.get("candidates").map(v => read[List[CandidateCard]](v)).getOrElse(Nil)
          val drId       = s"dr-${ctx.runId.stripPrefix("run-")}"
          val emitPayload = ujson.Obj(
            "decision_request_id" -> drId,
            "paper_id"            -> paperId,
            "document_title"      -> title,
            "candidate_count"     -> candidates.size,
            "candidate_ids"       -> ujson.Arr.from(candidates.map(c => ujson.Str(c.candidateId)))
          )
          CapabilityResult.Produced(
            values = Map("decision_request_id" -> ujson.Str(drId)),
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

          val decisionById = decisions.map(d => d.candidateId -> d).toMap
          val now          = LedgerStore.nowIso()

          val approved = scala.collection.mutable.ListBuffer.empty[KnowledgeCard]
          var rejected = 0

          for cand <- candidates do
            decisionById.get(cand.candidateId) match
              case Some(dec) if dec.action.equalsIgnoreCase("approve") =>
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
                  sourceExcerpt = cand.sourceExcerpt
                )
              case _ =>
                rejected += 1

          val approvedList = approved.toList
          cardStore.appendApproved(approvedList)

          val statusSummary = s"approved=${approvedList.size}, rejected=$rejected"
          val decisionPayload = ujson.Obj(
            "decision_request_id" -> drId,
            "paper_id"            -> paperId,
            "approved_card_ids"   -> ujson.Arr.from(approvedList.map(c => ujson.Str(c.cardId))),
            "rejected_count"      -> rejected
          )
          val knowledgeUpdatePayload = ujson.Obj(
            "paper_id"          -> paperId,
            "document_title"    -> boundPaperOpt.map(_.title).getOrElse(title),
            "approved_count"    -> approvedList.size,
            "approved_card_ids" -> ujson.Arr.from(approvedList.map(c => ujson.Str(c.cardId)))
          )

          CapabilityResult.Produced(
            values = Map(
              "approved_cards" -> writeJs(approvedList),
              "rejected_count" -> ujson.Num(rejected),
              "summary_status" -> ujson.Str(statusSummary)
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
                    citationCheckedAt = if c.citationCount.isDefined then nowYm else existing.citationCheckedAt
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
                  questionLinks = List(newLink)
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

            if autoDownloadPdfs && withCitations.pdfUrl.nonEmpty && withCitations.localPdfPath.isEmpty then
              val targetPdf = pdfArchiveDir.resolve(s"$paperId.pdf")
              PdfDownloader.downloadToFile(withCitations.pdfUrl, targetPdf) match
                case Right(bytes) =>
                  val extractedOpt = documentExtractor.extract(s"$paperId.pdf", bytes).toOption
                  withCitations.copy(
                    localPdfPath = targetPdf.toAbsolutePath.toString,
                    extractedDocumentId = extractedOpt.map(_.documentId).orElse(withCitations.extractedDocumentId),
                    extractedFileName = extractedOpt.map(_.fileName).orElse(withCitations.extractedFileName)
                  )
                case Left(_) => withCitations
            else withCitations
          }

          stateStore.savePreservedPapers(preserved)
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
          stateStore.updatePaperSummary(paperId, parsed.formattedSummary, parsed.quickTake, parsed.caution) match
            case None => CapabilityResult.Failed(s"Paper '$paperId' not found on Paper Shelf")
            case Some(updated) =>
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

      val engine = new WorkflowEngine(
        workflows = Map(
          curationWorkflow.id     -> curationWorkflow,
          rqIntakeWorkflow.id     -> rqIntakeWorkflow,
          litDiscoveryWorkflow.id -> litDiscoveryWorkflow,
          paperSummaryWorkflow.id -> paperSummaryWorkflow
        ),
        llmTasks = Map(
          extractTask.id      -> extractTask,
          discoveryTask.id    -> discoveryTask,
          paperSummaryTask.id -> paperSummaryTask
        ),
        llmExecutor = llmExecutor,
        capabilities = Map(
          "submit_curation_decision_request"    -> submitDecisionHandler,
          "commit_approved_knowledge"           -> commitKnowledgeHandler,
          "inspect_research_question_context"   -> inspectRqContextHandler,
          "start_research_question_exploration" -> startRqExplorationHandler,
          "preserve_selected_papers"            -> preservePapersHandler,
          "apply_paper_summary"                 -> applyPaperSummaryHandler
        ),
        ledger = ledger
      )

      ResearchFellowApp(engine, ledger, cardStore, stateStore, documentExtractor, pdfArchiveDir, arxivHtmlResolver, citationLookup, cardRetriever, policy, llmClient, providers)

  def deterministicId(prefix: String, seed: String): String =
    val digest = MessageDigest
      .getInstance("SHA-256")
      .digest(seed.getBytes(StandardCharsets.UTF_8))
    val hex = digest.take(6).map(b => f"${b & 0xff}%02x").mkString
    s"$prefix-$hex"
