package io.researchfellow.server

import io.researchfellow.domain.curation.ResearchFellowApp
import io.researchfellow.domain.model.{CandidateCard, CardDecision, CardTombstone}
import io.researchfellow.engine.dsl.ExecutionMode
import io.researchfellow.engine.ledger.LedgerStore
import upickle.default.*

import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths}

object Main extends cask.MainRoutes:
  override def host: String = sys.env.getOrElse("HOST", "127.0.0.1")
  override def port: Int    = sys.env.get("PORT").flatMap(_.toIntOption).getOrElse(8080)

  private def resolveProjectRoot(): Path =
    sys.env.get("RESEARCH_FELLOW_ROOT").map(Paths.get(_).toAbsolutePath.normalize()) match
      case Some(explicit) => explicit
      case None =>
        val cwd = Paths.get(".").toAbsolutePath.normalize()
        Iterator
          .iterate(cwd)(_.getParent)
          .takeWhile(_ != null)
          .find(dir => Files.isRegularFile(dir.resolve("specs/llm_execution_policy.yaml")))
          .getOrElse(cwd)

  private val projectRoot = resolveProjectRoot()
  private val specsDir    = projectRoot.resolve("specs")
  private val dataDir     = projectRoot.resolve("data")

  private lazy val app: ResearchFellowApp = ResearchFellowApp
    .bootstrap(projectRoot, specsDir, dataDir)
    .fold(err => throw new RuntimeException(s"Failed to bootstrap ResearchFellowApp: $err"), identity)

  // --- Primary Research Question & Literature Discovery Routes ---

  @cask.get("/")
  def questionsHome(): cask.Response[String] =
    val rqs     = app.stateStore.listResearchQuestions(50)
    val intents = app.stateStore.listCurationIntents(100)
    val runs    = app.ledger.listRuns(20)
    htmlResponse(Views.questionsPage(rqs, intents, runs))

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

  // --- Paper Shelf Routes ---

  @cask.get("/papers")
  def papers(): cask.Response[String] =
    htmlResponse(Views.papersPage(app.stateStore.listPreservedPapers(100)))

  @cask.post("/papers/:paperId/curate")
  def curatePreservedPaper(paperId: String): cask.Response[String] =
    app.stateStore.getPreservedPaper(paperId) match
      case None => cask.Response(s"Preserved paper '$paperId' not found", statusCode = 404)
      case Some(paper) =>
        val textBody = List(
          Some(s"Title: ${paper.title}"),
          Option.when(paper.authors.nonEmpty)(s"Authors: ${paper.authors.mkString(", ")}"),
          Option.when(paper.sourceId.nonEmpty)(s"Source ID: ${paper.sourceId}"),
          Option.when(paper.abstractOrSummary.nonEmpty)(s"\nAbstract / Summary:\n${paper.abstractOrSummary}"),
          Option.when(paper.quickTake.nonEmpty)(s"\nQuick Take:\n${paper.quickTake}"),
          Option.when(paper.caution.nonEmpty)(s"\nCaution:\n${paper.caution}")
        ).flatten.mkString("\n")

        val inputs = Map[String, ujson.Value](
          "document_title" -> ujson.Str(paper.title),
          "source_kind"    -> ujson.Str("paper"),
          "source_text"    -> ujson.Str(textBody),
          "max_cards"      -> ujson.Num(3)
        )
        app.engine.start("m1_document_curation", inputs, modeOverride = Some(ExecutionMode.ExternalManual)) match
          case Right(run) => cask.Redirect(s"/runs/${run.runId}")
          case Left(err)  => cask.Response(s"Failed to start curation: $err", statusCode = 400)

  // --- Direct M1 Curation Routes ---

  @cask.get("/curation")
  def curationHome(): cask.Response[String] =
    val runs   = app.ledger.listRuns(20)
    val health = app.llmClient.checkHealth()
    htmlResponse(Views.curationHomePage(app, runs, health))

  @cask.post("/runs/start")
  def startRun(req: cask.Request): cask.Response[String] =
    val form         = parseFormMulti(req.text())
    val title        = firstParam(form, "document_title").trim
    val sourceKind   = firstParam(form, "source_kind", "paper").trim
    val sourceText   = firstParam(form, "source_text").trim
    val maxCards     = firstParam(form, "max_cards", "3").toIntOption.getOrElse(3)
    val modeOverride = ExecutionMode.fromString(firstParam(form, "execution_mode"))

    val inputs = Map[String, ujson.Value](
      "document_title" -> ujson.Str(title),
      "source_kind"    -> ujson.Str(sourceKind),
      "source_text"    -> ujson.Str(sourceText),
      "max_cards"      -> ujson.Num(maxCards)
    )

    app.engine.start("m1_document_curation", inputs, modeOverride) match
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
  def knowledge(): cask.Response[String] =
    val cards     = app.cardStore.listActive()
    val phenomena = app.ledger.listPhenomena(100)
    htmlResponse(Views.knowledgeAndLedgerPage(cards, phenomena))

  @cask.post("/cards/:cardId/delete")
  def deleteCard(cardId: String): cask.Response[String] =
    app.cardStore.appendTombstone(
      CardTombstone(cardId = cardId, reason = "researcher_logical_delete", deletedAt = LedgerStore.nowIso())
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
    super.main(args)
    println(s"[Research Fellow Scala 3] Server running at http://$host:$port (root=$projectRoot)")
    println("[Research Fellow Scala 3] Press Ctrl+C to stop.")
    val latch = new java.util.concurrent.CountDownLatch(1)
    Runtime.getRuntime.addShutdownHook(new Thread(() => latch.countDown()))
    latch.await()
