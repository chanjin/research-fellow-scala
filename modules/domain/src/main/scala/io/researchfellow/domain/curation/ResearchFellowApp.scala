package io.researchfellow.domain.curation

import io.researchfellow.domain.literature.{DisabledApiLiteratureProvider, LiteratureSearchProvider, M1LiteratureJsonParser}
import io.researchfellow.domain.memory.{KnowledgeCardStore, ResearchStateStore}
import io.researchfellow.domain.model.*
import io.researchfellow.domain.retrieval.LexicalCardRetriever
import io.researchfellow.engine.dsl.{ExecutionMode, LlmExecutionPolicy, LlmExecutionPolicyLoader, LlmTaskLoader, WorkflowLoader}
import io.researchfellow.engine.ledger.{LedgerStore, WorkflowRunRecord}
import io.researchfellow.engine.llm.{LlmClient, LlmTaskExecutor, OllamaLlmClient}
import io.researchfellow.engine.prompt.PromptRenderer
import io.researchfellow.engine.runtime.{CapabilityHandler, CapabilityResult, StepExecutionContext, WorkflowEngine}
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.Path
import java.security.MessageDigest

final case class ResearchFellowApp(
    engine: WorkflowEngine,
    ledger: LedgerStore,
    cardStore: KnowledgeCardStore,
    stateStore: ResearchStateStore,
    policy: LlmExecutionPolicy,
    llmClient: LlmClient,
    literatureProviders: Map[String, LiteratureSearchProvider]
):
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
          "target_paper_count"         -> ujson.Num(targetPaperCount.max(1).min(20))
        )
        engine.start("m1_literature_discovery", inputs, modeOverride)

object ResearchFellowApp:
  def bootstrap(
      projectRoot: Path,
      specsDir: Path,
      dataDir: Path,
      llmClientOverride: Option[LlmClient] = None,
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
      extractTask   <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/extract_knowledge_candidates.yaml"))
      discoveryTask <- LlmTaskLoader.loadFile(specsDir.resolve("llm_tasks/discover_literature_candidates.yaml"))
    yield
      val dbPath     = dataDir.resolve("research_fellow.db")
      val ledger     = new LedgerStore(dbPath)
      val stateStore = new ResearchStateStore(dbPath)
      val cardStore  = new KnowledgeCardStore(dataDir.resolve("knowledge_cards.jsonl"))
      val renderer   = new PromptRenderer(projectRoot)
      val llmClient  = llmClientOverride.getOrElse(new OllamaLlmClient(policy.ollama))

      val m1CardParser = new M1CandidateParser()
      val m1LitParser  = new M1LiteratureJsonParser()

      val llmExecutor = new LlmTaskExecutor(
        renderer = renderer,
        policy = policy,
        client = llmClient,
        parsers = Map(
          extractTask.parserId   -> m1CardParser,
          discoveryTask.parserId -> m1LitParser
        )
      )

      val providers: Map[String, LiteratureSearchProvider] =
        Map(
          "arxiv_api"            -> new DisabledApiLiteratureProvider("arxiv_api"),
          "semantic_scholar_api" -> new DisabledApiLiteratureProvider("semantic_scholar_api"),
          "openalex_api"         -> new DisabledApiLiteratureProvider("openalex_api")
        ) ++ extraLiteratureProviders

      // --- M1 Document Curation Capabilities ---

      val submitDecisionHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val title      = ctx.state.get("document_title").map(_.str).getOrElse("Untitled")
          val candidates = ctx.state.get("candidates").map(v => read[List[CandidateCard]](v)).getOrElse(Nil)
          val drId       = s"dr-${ctx.runId.stripPrefix("run-")}"
          val emitPayload = ujson.Obj(
            "decision_request_id" -> drId,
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
          val title      = ctx.state.get("document_title").map(_.str).getOrElse("Untitled")
          val sourceKind = ctx.state.get("source_kind").map(_.str).getOrElse("paper")
          val drId       = ctx.state.get("decision_request_id").map(_.str).getOrElse("")
          val candidates = ctx.state.get("candidates").map(v => read[List[CandidateCard]](v)).getOrElse(Nil)
          val decisions  = ctx.state.get("card_decisions").map(v => read[List[CardDecision]](v)).getOrElse(Nil)

          val decisionById = decisions.map(d => d.candidateId -> d).toMap
          val now          = LedgerStore.nowIso()

          val approved = scala.collection.mutable.ListBuffer.empty[KnowledgeCard]
          var rejected = 0

          for cand <- candidates do
            decisionById.get(cand.candidateId) match
              case Some(dec) if dec.action.equalsIgnoreCase("approve") =>
                val finalTitle = dec.editedTitle.map(_.trim).filter(_.nonEmpty).getOrElse(cand.title)
                val finalClaim = dec.editedClaim.map(_.trim).filter(_.nonEmpty).getOrElse(cand.claim)
                val cardId     = deterministicId("kc", s"$title|$finalTitle|$finalClaim")
                approved += KnowledgeCard(
                  cardId = cardId,
                  title = finalTitle,
                  claim = finalClaim,
                  evidence = cand.evidence,
                  labels = cand.labels,
                  conditions = cand.conditions,
                  limits = cand.limits,
                  sourceTitle = title,
                  sourceKind = sourceKind,
                  workflowRunId = ctx.runId,
                  decisionRequestId = drId,
                  approvedAt = now
                )
              case _ =>
                rejected += 1

          val approvedList = approved.toList
          cardStore.appendApproved(approvedList)

          val statusSummary = s"approved=${approvedList.size}, rejected=$rejected"
          val decisionPayload = ujson.Obj(
            "decision_request_id" -> drId,
            "approved_card_ids"   -> ujson.Arr.from(approvedList.map(c => ujson.Str(c.cardId))),
            "rejected_count"      -> rejected
          )
          val knowledgeUpdatePayload = ujson.Obj(
            "document_title"    -> title,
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

      // --- M2 Research Question Intake Capabilities ---

      val inspectRqContextHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val title    = ctx.state.get("question_title").map(_.str).getOrElse("").trim
          val question = ctx.state.get("research_question").map(_.str).getOrElse("").trim
          val context  = ctx.state.get("exploration_context").map(_.str).getOrElse("").trim

          val activeCards = cardStore.listActive()
          val hits        = LexicalCardRetriever.search(s"$title $question $context", activeCards, topK = 5)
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

      // --- M1 Literature Discovery Capabilities ---

      val preservePapersHandler = new CapabilityHandler:
        override def execute(ctx: StepExecutionContext): CapabilityResult =
          val rqId       = ctx.state.get("rq_id").map(_.str).getOrElse("")
          val intentId   = ctx.state.get("intent_id").map(_.str).getOrElse("")
          val discovery  = read[LiteratureDiscoveryResult](ctx.state("discovery_result"))
          val selectedId = read[List[String]](ctx.state("selected_candidate_ids")).toSet
          val now        = LedgerStore.nowIso()

          val selected = discovery.papers.filter(p => selectedId.contains(p.candidateId))
          val preserved = selected.map { c =>
            val paperId = deterministicId("paper", s"$rqId|${if c.sourceId.nonEmpty then c.sourceId else c.title}")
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
              preservedAt = now
            )
          }

          stateStore.savePreservedPapers(preserved)

          val statusStr = s"preserved=${preserved.size}/${discovery.papers.size}"
          val advicePayload = ujson.Obj(
            "rq_id"             -> rqId,
            "intent_id"         -> intentId,
            "discovered_count"  -> discovery.papers.size,
            "preserved_count"   -> preserved.size,
            "preserved_ids"     -> ujson.Arr.from(preserved.map(p => ujson.Str(p.paperId))),
            "search_summary"    -> discovery.searchSummary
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

      val engine = new WorkflowEngine(
        workflows = Map(
          curationWorkflow.id     -> curationWorkflow,
          rqIntakeWorkflow.id     -> rqIntakeWorkflow,
          litDiscoveryWorkflow.id -> litDiscoveryWorkflow
        ),
        llmTasks = Map(
          extractTask.id   -> extractTask,
          discoveryTask.id -> discoveryTask
        ),
        llmExecutor = llmExecutor,
        capabilities = Map(
          "submit_curation_decision_request"  -> submitDecisionHandler,
          "commit_approved_knowledge"         -> commitKnowledgeHandler,
          "inspect_research_question_context" -> inspectRqContextHandler,
          "start_research_question_exploration" -> startRqExplorationHandler,
          "preserve_selected_papers"          -> preservePapersHandler
        ),
        ledger = ledger
      )

      ResearchFellowApp(engine, ledger, cardStore, stateStore, policy, llmClient, providers)

  private def deterministicId(prefix: String, seed: String): String =
    val digest = MessageDigest
      .getInstance("SHA-256")
      .digest(seed.getBytes(StandardCharsets.UTF_8))
    val hex = digest.take(6).map(b => f"${b & 0xff}%02x").mkString
    s"$prefix-$hex"
