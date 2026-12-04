package io.researchfellow.server

import io.researchfellow.domain.curation.ResearchFellowApp
import io.researchfellow.domain.literature.CitationDate
import io.researchfellow.domain.model.{CandidateCard, CardDecision, CardTombstone, LabelNormalizer}
import io.researchfellow.engine.dsl.ExecutionMode
import io.researchfellow.engine.ledger.LedgerStore
import upickle.default.*

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

object Main extends cask.MainRoutes:
  private var cliHost: Option[String] = None
  private var cliPort: Option[Int]    = None
  private var cliRoot: Option[String] = None
  private var cliData: Option[String] = None

  override def host: String = cliHost.orElse(sys.env.get("HOST")).getOrElse("127.0.0.1")
  override def port: Int    = cliPort.orElse(sys.env.get("PORT").flatMap(_.toIntOption)).getOrElse(8080)

  private def resolveProjectRoot(): Path =
    cliRoot.orElse(sys.env.get("RESEARCH_FELLOW_ROOT")).map(Paths.get(_).toAbsolutePath.normalize()) match
      case Some(explicit) => explicit
      case None =>
        val cwd = Paths.get(".").toAbsolutePath.normalize()
        Iterator
          .iterate(cwd)(_.getParent)
          .takeWhile(_ != null)
          .find(dir => Files.isRegularFile(dir.resolve("specs/llm_execution_policy.yaml")))
          .getOrElse(cwd)

  private lazy val projectRoot: Path = resolveProjectRoot()
  private lazy val specsDir: Path    = projectRoot.resolve("specs")
  private lazy val dataDir: Path =
    cliData
      .orElse(sys.env.get("RESEARCH_FELLOW_DATA"))
      .map(Paths.get(_).toAbsolutePath.normalize())
      .getOrElse(projectRoot.resolve("data"))

  private lazy val app: ResearchFellowApp = ResearchFellowApp
    .bootstrap(projectRoot, specsDir, dataDir)
    .fold(err => throw new RuntimeException(s"Failed to bootstrap ResearchFellowApp: $err"), identity)

  // --- Primary Research Question & Literature Discovery Routes ---

  @cask.get("/")
  def questionsHome(): cask.Response[String] =
    val rqs     = app.stateStore.listResearchQuestions(50)
    val intents = app.stateStore.listCurationIntents(100)
    val papers  = app.stateStore.listPreservedPapers(200)
    val runs    = app.ledger.listRuns(30)
    htmlResponse(Views.questionsPage(rqs, intents, papers, runs))

  @cask.post("/questions/start")
  def startResearchQuestion(req: cask.Request): cask.Response[String] =
    val form     = parseFormMulti(req.text())
    val title    = firstParam(form, "question_title").trim
    val question = firstParam(form, "research_question").trim
    val context  = firstParam(form, "exploration_context").trim

    val inputs = Map[String, ujson.Value](
      "question_title"      -> ujson.Str(if title.nonEmpty then title else question.take(60)),
      "research_question"   -> ujson.Str(question),
      "exploration_context" -> ujson.Str(context)
    )
    app.engine.start("m2_research_question_intake", inputs) match
      case Right(run) => cask.Redirect(s"/runs/${run.runId}")
      case Left(err)  => cask.Response(s"Failed to start research question intake: $err", statusCode = 400)

  @cask.post("/intents/:intentId/discover")
  def startLiteratureDiscovery(intentId: String, req: cask.Request): cask.Response[String] =
    val form        = parseFormMulti(req.text())
    val targetCount = firstParam(form, "target_paper_count", "8").toIntOption.getOrElse(8)
    app.startLiteratureDiscoveryForIntent(intentId, targetCount, modeOverride = Some(ExecutionMode.ExternalManual)) match
      case Right(run) => cask.Redirect(s"/runs/${run.runId}")
      case Left(err)  => cask.Response(s"Failed to start literature discovery: $err", statusCode = 400)

  // --- Paper Shelf Routes (Paper-first PDF Intake + Citation Lookup + Card Binding) ---

  @cask.get("/papers")
  def papers(notice: String = "", focusPaper: String = ""): cask.Response[String] =
    val shelfPapers  = app.stateStore.listPreservedPapers(200)
    val rqs          = app.stateStore.listResearchQuestions(200)
    val cardsByPaper = app.cardStore.listActive().filter(_.paperId.nonEmpty).groupBy(_.paperId)
    htmlResponse(
      Views.papersPage(
        shelfPapers,
        rqs,
        cardsByPaper,
        Option(notice).filter(_.trim.nonEmpty),
        Option(focusPaper).filter(_.trim.nonEmpty)
      )
    )

  @cask.postForm("/papers/intake-pdf")
  def intakePdfToShelf(
      file: cask.FormFile,
      title_override: String = "",
      asset_type: String = "paper",
      shelf_status: String = "reference",
      rq_id: String = "",
      auto_summarize: String = "",
      auto_summarize_present: String = ""
  ): cask.Response[String] =
    val shouldSummarize =
      if auto_summarize_present == "1" then auto_summarize == "true"
      else auto_summarize != "false"
    file.filePath.map(Files.readAllBytes) match
      case None => cask.Response("업로드된 파일 데이터를 읽지 못했습니다.", statusCode = 400)
      case Some(bytes) =>
        app.intakeDocumentToPaperShelf(
          fileName = file.fileName,
          content = bytes,
          titleOverride = title_override,
          assetType = asset_type,
          shelfStatus = shelf_status,
          rqIdOpt = Option(rq_id).map(_.trim).filter(_.nonEmpty)
        ) match
          case Left(err) => cask.Response(s"문서 등록 실패: $err", statusCode = 400)
          case Right(res) =>
            if shouldSummarize then
              app.startPaperResummary(res.paper.paperId, modeOverride = Some(ExecutionMode.ExternalManual)) match
                case Right(run) => cask.Redirect(s"/runs/${run.runId}")
                case Left(_) =>
                  val msg = java.net.URLEncoder.encode(
                    s"서재함에 등록 완료: ${res.paper.title} (엔진: ${res.document.extractionEngine}, 서지조회: ${res.citation.lookupSource})",
                    StandardCharsets.UTF_8
                  )
                  cask.Redirect(s"/papers?notice=$msg&focusPaper=${res.paper.paperId}#${res.paper.paperId}")
            else
              val msg = java.net.URLEncoder.encode(
                s"서재함에 등록 완료: ${res.paper.title} (엔진: ${res.document.extractionEngine}, 서지조회: ${res.citation.lookupSource})",
                StandardCharsets.UTF_8
              )
              cask.Redirect(s"/papers?notice=$msg&focusPaper=${res.paper.paperId}#${res.paper.paperId}")

  @cask.post("/papers/intake-html")
  def intakeHtmlToShelf(req: cask.Request): cask.Response[String] =
    val form            = parseFormMulti(req.text())
    val htmlUrl         = firstParam(form, "html_url").trim
    val titleOverride   = firstParam(form, "title_override").trim
    val shelfStatus     = firstParam(form, "shelf_status", "reference").trim
    val rqIdOpt         = Option(firstParam(form, "rq_id").trim).filter(_.nonEmpty)
    val shouldSummarize =
      if firstParam(form, "auto_summarize_present") == "1" then firstParam(form, "auto_summarize") == "true"
      else firstParam(form, "auto_summarize", "true") != "false"

    app.intakeHtmlUrlToPaperShelf(
      rawUrl = htmlUrl,
      titleOverride = titleOverride,
      shelfStatus = shelfStatus,
      rqIdOpt = rqIdOpt
    ) match
      case Left(err) =>
        val msg = java.net.URLEncoder.encode(s"HTML 링크 등록 실패: $err", StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg")
      case Right(res) =>
        if shouldSummarize then
          app.startPaperResummary(res.paper.paperId, modeOverride = Some(ExecutionMode.ExternalManual)) match
            case Right(run) => cask.Redirect(s"/runs/${run.runId}")
            case Left(_) =>
              val msg = java.net.URLEncoder.encode(
                s"HTML 논문 서재함 등록 완료: ${res.paper.title} (${res.document.pages.size}구간 추출, 서지: ${res.paper.citationLookupSource})",
                StandardCharsets.UTF_8
              )
              cask.Redirect(s"/papers?notice=$msg&focusPaper=${res.paper.paperId}#${res.paper.paperId}")
        else
          val msg = java.net.URLEncoder.encode(
            s"HTML 논문 서재함 등록 완료: ${res.paper.title} (${res.document.pages.size}구간 추출, 서지: ${res.paper.citationLookupSource})",
            StandardCharsets.UTF_8
          )
          cask.Redirect(s"/papers?notice=$msg&focusPaper=${res.paper.paperId}#${res.paper.paperId}")

  @cask.post("/papers/:paperId/update-citation")
  def updatePaperCitation(paperId: String, req: cask.Request): cask.Response[String] =
    val form        = parseFormMulti(req.text())
    val title       = firstParam(form, "title")
    val authorsRaw  = firstParam(form, "authors")
    val authors     = authorsRaw.split("""[,;]""").map(_.trim).filter(_.nonEmpty).toList
    val year        = firstParam(form, "publication_year")
    val venue       = firstParam(form, "venue")
    val doi         = firstParam(form, "doi")
    val sourceId      = firstParam(form, "source_id")
    val abstractUrl   = firstParam(form, "abstract_url")
    val fullTextUrl   = firstParam(form, "full_text_url")
    val shelfStatus   = firstParam(form, "shelf_status", "reference")
    val citationCount = firstParam(form, "citation_count").trim.toIntOption
    val checkedAt     = if citationCount.isDefined then CitationDate.currentYearMonth() else ""
    val labelsOpt =
      if form.contains("labels") then
        Some(firstParam(form, "labels").split("""[,;]""").map(_.trim).filter(_.nonEmpty).toList)
      else None

    app.stateStore.updatePaperCitation(
      paperId, title, authors, year, venue, doi, sourceId, abstractUrl, fullTextUrl, shelfStatus, citationCount, checkedAt, labelsOpt
    ) match
      case None => cask.Response(s"Paper '$paperId' not found", statusCode = 404)
      case Some(_) =>
        app.syncBibFile()
        cask.Redirect(s"/papers?focusPaper=$paperId#$paperId")

  @cask.post("/papers/:paperId/resolve-html")
  def resolvePaperHtml(paperId: String): cask.Response[String] =
    app.resolveHtmlUrlForPaper(paperId) match
      case Left(err) => cask.Response(s"HTML URL 탐색 실패: $err", statusCode = 400)
      case Right((_, note)) =>
        val msg = java.net.URLEncoder.encode(note, StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg&focusPaper=$paperId#$paperId")

  @cask.post("/papers/:paperId/fetch-html")
  def fetchPaperHtml(paperId: String): cask.Response[String] =
    app.fetchHtmlFullTextForPaper(paperId) match
      case Left(err) => cask.Response(s"HTML 원문 수집 실패: $err", statusCode = 400)
      case Right(doc) =>
        val msg = java.net.URLEncoder.encode(
          s"HTML 원문 수집 완료: ${doc.fileName} (${doc.pages.size}구간 캐시됨)",
          StandardCharsets.UTF_8
        )
        cask.Redirect(s"/papers?notice=$msg&focusPaper=$paperId#$paperId")

  @cask.post("/papers/:paperId/refresh-citation")
  def refreshPaperCitation(paperId: String): cask.Response[String] =
    app.refreshPaperCitationCountWithNote(paperId) match
      case Left(err) => cask.Response(s"인용수 조회 실패: $err", statusCode = 400)
      case Right((_, note)) =>
        val msg = java.net.URLEncoder.encode(note, StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg&focusPaper=$paperId#$paperId")

  @cask.post("/papers/:paperId/download-pdf")
  def downloadPaperPdf(paperId: String): cask.Response[String] =
    app.downloadAndAttachPdf(paperId) match
      case Left(err) =>
        val msg = java.net.URLEncoder.encode(s"PDF 다운로드 실패: $err", StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg&focusPaper=$paperId#$paperId")
      case Right(updated) =>
        val msg = java.net.URLEncoder.encode(s"로컬 PDF 저장 및 텍스트 추출 완료: ${updated.paperId}.pdf", StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg&focusPaper=$paperId#$paperId")

  @cask.get("/papers/:paperId/local-pdf")
  def serveLocalPdf(paperId: String): cask.Response[Array[Byte]] =
    app.stateStore.getPreservedPaper(paperId).map(_.localPdfPath).filter(_.nonEmpty).map(Paths.get(_)) match
      case Some(path) if Files.isRegularFile(path) =>
        cask.Response(
          Files.readAllBytes(path),
          headers = Seq(
            "Content-Type"        -> "application/pdf",
            "Content-Disposition" -> s"""inline; filename="$paperId.pdf""""
          )
        )
      case _ =>
        cask.Response("Local PDF not found".getBytes(StandardCharsets.UTF_8), statusCode = 404)

  @cask.get("/papers/export.bib")
  def exportBib(rqId: String = "", paperId: String = ""): cask.Response[String] =
    val rqOpt    = Option(rqId).map(_.trim).filter(_.nonEmpty)
    val paperOpt = Option(paperId).map(_.trim).filter(_.nonEmpty)
    val content  = app.exportBibTeX(rqIdOpt = rqOpt, paperIdOpt = paperOpt)
    val filename = paperOpt.map(p => s"$p.bib").orElse(rqOpt.map(r => s"$r.bib")).getOrElse("research_fellow.bib")
    cask.Response(
      content,
      headers = Seq(
        "Content-Type"        -> "application/x-bibtex; charset=utf-8",
        "Content-Disposition" -> s"""attachment; filename="$filename""""
      )
    )

  @cask.post("/papers/send-bibdesk")
  def sendBatchToBibDesk(req: cask.Request): cask.Response[String] =
    val form  = parseFormMulti(req.text())
    val rqOpt = Option(firstParam(form, "rq_id").trim).filter(_.nonEmpty)
    app.sendToBibDesk(rqIdOpt = rqOpt) match
      case Right(res) =>
        val msg = java.net.URLEncoder.encode(res.message, StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg")
      case Left(err) =>
        val msg = java.net.URLEncoder.encode(s"BibDesk 전송 실패: $err", StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg")

  @cask.post("/papers/:paperId/send-bibdesk")
  def sendSingleToBibDesk(paperId: String): cask.Response[String] =
    app.sendToBibDesk(paperIdOpt = Some(paperId)) match
      case Right(res) =>
        val msg = java.net.URLEncoder.encode(res.message, StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg&focusPaper=$paperId#$paperId")
      case Left(err) =>
        val msg = java.net.URLEncoder.encode(s"BibDesk 전송 실패: $err", StandardCharsets.UTF_8)
        cask.Redirect(s"/papers?notice=$msg&focusPaper=$paperId#$paperId")

  @cask.post("/papers/:paperId/resummarize")
  def resummarizePaper(paperId: String): cask.Response[String] =
    app.startPaperResummary(paperId, modeOverride = Some(ExecutionMode.ExternalManual)) match
      case Right(run) => cask.Redirect(s"/runs/${run.runId}")
      case Left(err)  => cask.Response(s"논문 요약 재생성 시작 실패: $err", statusCode = 400)

  @cask.post("/papers/:paperId/link-rq")
  def linkPaperToRq(paperId: String, req: cask.Request): cask.Response[String] =
    val form        = parseFormMulti(req.text())
    val rqId        = firstParam(form, "rq_id").trim
    val whyRelevant = firstParam(form, "why_relevant").trim
    val score       = firstParam(form, "relevance_score", "85").toIntOption.getOrElse(85)
    if rqId.isEmpty then cask.Response("연결할 연구질문을 선택하세요.", statusCode = 400)
    else
      app.linkPaperToResearchQuestion(paperId, rqId, whyRelevant, score) match
        case Left(err) => cask.Response(err, statusCode = 404)
        case Right(_) =>
          val msg = java.net.URLEncoder.encode("연구질문 연결을 추가했습니다.", StandardCharsets.UTF_8)
          cask.Redirect(s"/papers?notice=$msg&focusPaper=$paperId#$paperId")

  @cask.postForm("/papers/:paperId/upload-pdf")
  def uploadPaperPdf(paperId: String, file: cask.FormFile): cask.Response[String] =
    val bytesOpt = file.filePath.map(Files.readAllBytes)
    bytesOpt match
      case None => cask.Response("업로드된 파일 데이터를 읽지 못했습니다.", statusCode = 400)
      case Some(bytes) =>
        app.documentExtractor.extract(file.fileName, bytes) match
          case Left(err) => cask.Response(s"문서 추출 실패: $err", statusCode = 400)
          case Right(doc) =>
            app.stateStore.attachExtractedDocument(paperId, doc.documentId, doc.fileName) match
              case None    => cask.Response(s"Preserved paper '$paperId' not found", statusCode = 404)
              case Some(_) => cask.Redirect(s"/papers#$paperId")

  @cask.post("/papers/:paperId/curate")
  def curatePreservedPaper(paperId: String, req: cask.Request): cask.Response[String] =
    val form     = parseFormMulti(req.text())
    val maxCards = firstParam(form, "max_cards", "5").toIntOption.getOrElse(5)
    val mode     = ExecutionMode.fromString(firstParam(form, "execution_mode")).orElse(Some(ExecutionMode.ExternalManual))
    app.startCurationForPaper(paperId, maxCards = maxCards, modeOverride = mode) match
      case Right(run) => cask.Redirect(s"/runs/${run.runId}")
      case Left(err)  => cask.Response(s"Failed to start curation: $err", statusCode = 400)

  // --- Direct M1 Curation & PDF Upload Routes (Always Bound to a Paper Shelf Entry) ---

  @cask.get("/curation")
  def curationHome(): cask.Response[String] =
    val runs         = app.ledger.listRuns(20)
    val health       = app.llmClient.checkHealth()
    val docs         = app.documentExtractor.listCachedDocuments(20)
    val shelf        = app.stateStore.listPreservedPapers(100)
    val cardsByPaper = app.cardStore.listActive().filter(_.paperId.nonEmpty).groupBy(_.paperId)
    htmlResponse(Views.curationHomePage(app, runs, docs, shelf, cardsByPaper, health))

  @cask.postForm("/curation/upload")
  def uploadAndCurate(
      file: cask.FormFile,
      document_title: String = "",
      source_kind: String = "paper",
      max_cards: String = "5",
      execution_mode: String = "external_manual"
  ): cask.Response[String] =
    file.filePath.map(Files.readAllBytes) match
      case None => cask.Response("업로드된 파일 데이터를 읽지 못했습니다.", statusCode = 400)
      case Some(bytes) =>
        val assetType = if source_kind.trim == "paper" || source_kind.trim == "preprint" then "paper" else "research_note"
        app.intakeDocumentToPaperShelf(file.fileName, bytes, titleOverride = document_title, assetType = assetType) match
          case Left(err) => cask.Response(s"문서 추출/서지등록 실패: $err", statusCode = 400)
          case Right(intake) =>
            val maxC = max_cards.toIntOption.getOrElse(5)
            val mode = ExecutionMode.fromString(execution_mode)
            app.startCurationForPaper(intake.paper.paperId, maxCards = maxC, modeOverride = mode) match
              case Right(run) => cask.Redirect(s"/runs/${run.runId}")
              case Left(err)  => cask.Response(s"Failed to start curation: $err", statusCode = 400)

  @cask.post("/documents/:documentId/curate")
  def curateCachedDocument(documentId: String): cask.Response[String] =
    val boundPaperOpt = app.stateStore.listPreservedPapers(200).find(_.extractedDocumentId.contains(documentId))
    boundPaperOpt match
      case Some(paper) =>
        app.startCurationForPaper(paper.paperId, maxCards = 5, modeOverride = Some(ExecutionMode.ExternalManual)) match
          case Right(run) => cask.Redirect(s"/runs/${run.runId}")
          case Left(err)  => cask.Response(s"Failed to start curation: $err", statusCode = 400)
      case None =>
        app.documentExtractor.loadCachedById(documentId) match
          case None => cask.Response(s"Cached document '$documentId' not found", statusCode = 404)
          case Some(doc) =>
            val paper = app.registerManualTextToPaperShelf(doc.title, "paper", doc.pages.headOption.map(_.text).getOrElse(""))
            app.stateStore.attachExtractedDocument(paper.paperId, doc.documentId, doc.fileName)
            app.startCurationForPaper(paper.paperId, maxCards = 5, modeOverride = Some(ExecutionMode.ExternalManual)) match
              case Right(run) => cask.Redirect(s"/runs/${run.runId}")
              case Left(err)  => cask.Response(s"Failed to start curation: $err", statusCode = 400)

  @cask.post("/runs/start")
  def startRun(req: cask.Request): cask.Response[String] =
    val form         = parseFormMulti(req.text())
    val title        = firstParam(form, "document_title").trim
    val sourceKind   = firstParam(form, "source_kind", "paper").trim
    val sourceText   = firstParam(form, "source_text").trim
    val maxCards     = firstParam(form, "max_cards", "5").toIntOption.getOrElse(5)
    val modeOverride = ExecutionMode.fromString(firstParam(form, "execution_mode"))

    val paper = app.registerManualTextToPaperShelf(title, sourceKind, sourceText)
    app.startCurationForPaper(paper.paperId, maxCards = maxCards, modeOverride = modeOverride, sourceTextOverride = Some(sourceText)) match
      case Right(run) => cask.Redirect(s"/runs/${run.runId}")
      case Left(err)  => cask.Response(s"Failed to start workflow: $err", statusCode = 400)

  // --- Inbox & Run Checkpoint Resume Routes ---

  @cask.get("/inbox")
  def inbox(): cask.Response[String] =
    htmlResponse(Views.inboxPage(app.ledger.listRuns(50)))

  @cask.get("/runs/:runId")
  def runDetail(runId: String): cask.Response[String] =
    app.ledger.getRun(runId) match
      case Some(run) => htmlResponse(Views.runDetailPage(run))
      case None      => cask.Response(s"Run '$runId' not found", statusCode = 404)

  @cask.post("/runs/:runId/external-llm")
  def submitExternalLlm(runId: String, req: cask.Request): cask.Response[String] =
    val form        = parseFormMulti(req.text())
    val rawResponse = firstParam(form, "raw_response")
    app.engine.resumeWithExternalLlm(runId, rawResponse) match
      case Right(_)  => cask.Redirect(s"/runs/$runId")
      case Left(err) => cask.Response(err, statusCode = 400)

  @cask.post("/runs/:runId/interaction")
  def submitInteraction(runId: String, req: cask.Request): cask.Response[String] =
    app.ledger.getRun(runId) match
      case None => cask.Response(s"Run '$runId' not found", statusCode = 404)
      case Some(run) =>
        val form = parseFormMulti(req.text())
        val resolutionMap: Map[String, ujson.Value] =
          if run.currentStepId == "review_literature_candidates" then
            val selectedIds = form.getOrElse("selected_candidate_id", Nil).distinct
            Map("selected_candidate_ids" -> writeJs(selectedIds))
          else
            val candidates = run.context.get("candidates").map(v => read[List[CandidateCard]](v)).getOrElse(Nil)
            val decisions = candidates.map { c =>
              CardDecision(
                candidateId = c.candidateId,
                action = firstParam(form, s"action_${c.candidateId}", "reject"),
                editedTitle = form.get(s"title_${c.candidateId}").flatMap(_.headOption),
                editedClaim = form.get(s"claim_${c.candidateId}").flatMap(_.headOption)
              )
            }
            Map("card_decisions" -> writeJs(decisions))

        app.engine.resumeWithInteraction(runId, resolutionMap) match
          case Right(_)  => cask.Redirect(s"/runs/$runId")
          case Left(err) => cask.Response(err, statusCode = 400)

  // --- Knowledge, Ledger & Specs Routes ---

  @cask.get("/knowledge")
  def knowledge(
      paperId: String = "",
      label: String = "",
      labels: String = "",
      `match`: String = "and",
      notice: String = ""
  ): cask.Response[String] =
    val filterPaper = Option(paperId).map(_.trim).filter(_.nonEmpty)
    val selectedLabels =
      (labels.split(",").toList ++ List(label))
        .map(LabelNormalizer.normalize)
        .filter(_.nonEmpty)
        .distinct
    val matchMode = if `match`.equalsIgnoreCase("or") then "or" else "and"

    val allCards = app.cardStore.listActive()
    val labelCounts = allCards
      .flatMap(_.labels)
      .groupBy(_.toLowerCase)
      .values
      .map(group => group.head -> group.size)
      .toList
      .sortBy { case (lbl, cnt) => (-cnt, lbl.toLowerCase) }

    val filtered = allCards
      .filter(c => filterPaper.forall(pid => c.paperId == pid))
      .filter { c =>
        if selectedLabels.isEmpty then true
        else if matchMode == "or" then selectedLabels.exists(sel => c.labels.exists(_.equalsIgnoreCase(sel)))
        else selectedLabels.forall(sel => c.labels.exists(_.equalsIgnoreCase(sel)))
      }

    htmlResponse(
      Views.knowledgePage(
        filtered,
        allCards.size,
        labelCounts,
        filterPaper,
        selectedLabels,
        matchMode,
        Option(notice).filter(_.trim.nonEmpty)
      )
    )

  @cask.post("/knowledge/merge-labels")
  def mergeLabels(req: cask.Request): cask.Response[String] =
    val form        = parseFormMulti(req.text())
    val fromLabels  = form.getOrElse("from_label", Nil)
    val targetLabel = firstParam(form, "target_label")
    app.mergeLabels(fromLabels, targetLabel) match
      case Left(err) => cask.Response(err, statusCode = 400)
      case Right(msg) =>
        val enc = java.net.URLEncoder.encode(msg, StandardCharsets.UTF_8)
        cask.Redirect(s"/knowledge?notice=$enc")

  @cask.get("/ledger")
  def ledgerPage(): cask.Response[String] =
    val phenomena = app.ledger.listPhenomena(150)
    htmlResponse(Views.ledgerPage(phenomena))

  @cask.post("/cards/:cardId/delete")
  def deleteCard(cardId: String): cask.Response[String] =
    app.cardStore.appendTombstone(
      CardTombstone.create(cardId = cardId, reason = "researcher_logical_delete", deletedAt = LedgerStore.nowIso())
    )
    cask.Redirect("/knowledge")

  @cask.get("/specs")
  def specs(): cask.Response[String] =
    htmlResponse(Views.specsPage(app))

  // --- JSON API Routes ---

  @cask.get("/api/health")
  def apiHealth(): cask.Response[String] =
    jsonResponse(
      ujson.Obj(
        "status"             -> "ok",
        "workflows"          -> app.engine.workflows.size,
        "llm_tasks"          -> app.engine.llmTasks.size,
        "research_questions" -> app.stateStore.listResearchQuestions(100).size,
        "preserved_papers"   -> app.stateStore.listPreservedPapers(100).size,
        "cards"              -> app.cardStore.listActive().size
      )
    )

  @cask.get("/api/questions")
  def apiQuestions(): cask.Response[String] =
    jsonResponse(writeJs(app.stateStore.listResearchQuestions(100)))

  @cask.get("/api/papers")
  def apiPapers(): cask.Response[String] =
    jsonResponse(writeJs(app.stateStore.listPreservedPapers(100)))

  @cask.get("/api/documents")
  def apiDocuments(): cask.Response[String] =
    jsonResponse(writeJs(app.documentExtractor.listCachedDocuments(50)))

  @cask.get("/api/cards")
  def apiCards(): cask.Response[String] =
    jsonResponse(writeJs(app.cardStore.listActive()))

  @cask.get("/api/ledger")
  def apiLedger(): cask.Response[String] =
    val items = app.ledger.listPhenomena(100).map { ph =>
      ujson.Obj(
        "id"              -> ph.id,
        "phenomenon_type" -> ph.phenomenonType,
        "source_actor"    -> ph.sourceActor,
        "target_actors"   -> ujson.Arr.from(ph.targetActors.map(ujson.Str(_))),
        "workflow_run_id" -> ph.workflowRunId,
        "payload"         -> ph.payload,
        "created_at"      -> ph.createdAt
      )
    }
    jsonResponse(ujson.Arr.from(items))

  private def htmlResponse(body: String): cask.Response[String] =
    cask.Response(body, headers = Seq("Content-Type" -> "text/html; charset=utf-8"))

  private def jsonResponse(js: ujson.Value): cask.Response[String] =
    cask.Response(ujson.write(js, indent = 2), headers = Seq("Content-Type" -> "application/json; charset=utf-8"))

  private def parseFormMulti(body: String): Map[String, List[String]] =
    if body.trim.isEmpty then Map.empty
    else
      val acc = scala.collection.mutable.Map.empty[String, scala.collection.mutable.ListBuffer[String]]
      for pair <- body.split("&") do
        val parts = pair.split("=", 2)
        if parts.nonEmpty && parts(0).nonEmpty then
          val k = URLDecoder.decode(parts(0), StandardCharsets.UTF_8)
          val v = if parts.length > 1 then URLDecoder.decode(parts(1), StandardCharsets.UTF_8) else ""
          acc.getOrElseUpdate(k, scala.collection.mutable.ListBuffer.empty) += v
      acc.view.mapValues(_.toList).toMap

  private def firstParam(form: Map[String, List[String]], key: String, default: String = ""): String =
    form.get(key).flatMap(_.headOption).getOrElse(default)

  initialize()

  override def main(args: Array[String]): Unit =
    parseCliArgs(args)
    super.main(args)
    println(s"[Research Fellow Scala 3] Server running at http://$host:$port")
    println(s"[Research Fellow Scala 3] root=$projectRoot | data=$dataDir")
    println("[Research Fellow Scala 3] Press Ctrl+C to stop.")
    val latch = new java.util.concurrent.CountDownLatch(1)
    Runtime.getRuntime.addShutdownHook(new Thread(() => latch.countDown()))
    latch.await()

  private def parseCliArgs(args: Array[String]): Unit =
    var i = 0
    while i < args.length do
      args(i) match
        case "--host" if i + 1 < args.length => cliHost = Some(args(i + 1)); i += 2
        case "--port" if i + 1 < args.length => cliPort = args(i + 1).toIntOption; i += 2
        case "--root" if i + 1 < args.length => cliRoot = Some(args(i + 1)); i += 2
        case "--data" if i + 1 < args.length => cliData = Some(args(i + 1)); i += 2
        case _                               => i += 1
