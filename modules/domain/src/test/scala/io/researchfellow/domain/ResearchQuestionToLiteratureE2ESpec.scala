package io.researchfellow.domain

import io.researchfellow.domain.curation.ResearchFellowApp
import io.researchfellow.domain.documents.{ExtractedDocument, InferredBibliographicMetadata}
import io.researchfellow.domain.literature.{CitationLookupService, M1LiteratureJsonParser, ResolvedCitation}
import io.researchfellow.domain.model.{KnowledgeCard, LiteratureDiscoveryResult}
import io.researchfellow.engine.dsl.ExecutionMode
import io.researchfellow.engine.ledger.RunStatus
import io.researchfellow.engine.llm.LlmClient
import upickle.default.*

import java.nio.file.{Files, Paths}

class ResearchQuestionToLiteratureE2ESpec extends munit.FunSuite:
  private val projectRoot = Paths.get(".").toAbsolutePath.normalize()
  private val specsDir    = projectRoot.resolve("specs")

  private val fencedJsonReply =
    """Here are the verified papers:
      |```json
      |{
      |  "search_summary": "결정론 워크플로우와 근거 검증 논문 2편을 찾았습니다.",
      |  "papers": [
      |    {
      |      "title": "StateFlow: Enhancing LLM Task-Solving through State-Driven Workflows",
      |      "authors": ["Yiran Wu", "Qingyun Wu"],
      |      "publication_year": "2024",
      |      "abstract_url": "https://arxiv.org/abs/2403.11322",
      |      "full_text_url": "https://arxiv.org/pdf/2403.11322",
      |      "pdf_url": "https://arxiv.org/pdf/2403.11322",
      |      "landing_url": "https://arxiv.org/abs/2403.11322",
      |      "source_id": "arXiv:2403.11322",
      |      "original_abstract": "We propose StateFlow, modeling complex LLM tasks as explicit finite state machines.",
      |      "abstract_or_summary": "유한 상태 머신 기반 워크플로우로 LLM 태스크를 제어하는 논문입니다.",
      |      "citation_count": 64,
      |      "citation_source": "Semantic Scholar",
      |      "relevance_score": 95,
      |      "quick_take": "상태 머신 기반 LLM 워크플로우 제어",
      |      "why_relevant": "결정론 엔진 분리의 직접 근거",
      |      "caution": "코딩/SQL 벤치마크 중심"
      |    },
      |    {
      |      "title": "StateFlow Duplicate Entry",
      |      "authors": ["Yiran Wu"],
      |      "publication_year": "2024",
      |      "abstract_url": "https://arxiv.org/abs/2403.11322",
      |      "source_id": "arXiv:2403.11322",
      |      "abstract_or_summary": "중복 source_id는 결정론적으로 제거되어야 합니다.",
      |      "relevance_score": 70
      |    },
      |    {
      |      "title": "PaperQA: Retrieval-Augmented Generative Agent for Scientific Research",
      |      "authors": "Jakub Lála, Andrew D. White",
      |      "publication_year": 2023,
      |      "abstract_url": "not-a-valid-url",
      |      "pdf_url": "https://arxiv.org/pdf/2312.07559",
      |      "source_id": "arXiv:2312.07559",
      |      "abstract_or_summary": "과학 문헌 근거 기반 RAG 에이전트 연구입니다.",
      |      "citation_count": null,
      |      "relevance_score": 88,
      |      "quick_take": "근거 인용 강제 RAG 파이프라인",
      |      "why_relevant": "원문 근거 검증 비교 대상",
      |      "caution": "승인 경계 미포함"
      |    }
      |  ]
      |}
      |```""".stripMargin

  test("M1LiteratureJsonParser extracts fenced JSON, deduplicates by source_id, and sanitizes invalid URLs"):
    val parser = new M1LiteratureJsonParser()
    val parsed = parser.parseDiscoveryJson(fencedJsonReply)
    assert(parsed.isRight, s"Expected valid JSON parse, got: $parsed")
    val result = parsed.toOption.get
    assertEquals(result.papers.size, 2) // duplicate source_id removed!
    assertEquals(result.papers.head.title, "StateFlow: Enhancing LLM Task-Solving through State-Driven Workflows")
    assertEquals(result.papers(1).authors, List("Jakub Lála", "Andrew D. White"))
    assertEquals(result.papers(1).abstractUrl, "") // invalid URL cleared deterministically
    assert(result.papers(1).warnings.exists(_.contains("abstract_url")))

  test("M1LiteratureJsonParser unwraps Markdown-linkified URLs copied from web LLM UIs"):
    val mdLinkJson =
      """{
        |  "search_summary": "마크다운 링크 테스트",
        |  "papers": [
        |    {
        |      "title": "Markdown Link Paper",
        |      "authors": ["Test Author"],
        |      "publication_year": "2025",
        |      "abstract_url": "[https://arxiv.org/abs/2505.06120](https://arxiv.org/abs/2505.06120)",
        |      "pdf_url": "<https://arxiv.org/pdf/2505.06120>",
        |      "landing_url": "[arXiv](https://arxiv.org/abs/2505.06120)",
        |      "abstract_or_summary": "요약 텍스트입니다.",
        |      "relevance_score": 91
        |    }
        |  ]
        |}""".stripMargin
    val parser = new M1LiteratureJsonParser()
    val res    = parser.parseDiscoveryJson(mdLinkJson).fold(err => fail(err), identity)
    val p      = res.papers.head
    assertEquals(p.abstractUrl, "https://arxiv.org/abs/2505.06120")
    assertEquals(p.pdfUrl, "https://arxiv.org/pdf/2505.06120")
    assertEquals(p.landingUrl, "https://arxiv.org/abs/2505.06120")
    assertEquals(p.warnings, Nil)

  test("Full closed-loop E2E: Seed card -> M2 RQ intake -> M1 JSON literature discovery -> Paper Shelf"):
    val tempData = Files.createTempDirectory("rf-scala-rq-lit-")
    val stubLlm = new LlmClient:
      override def generate(prompt: String, modelOverride: Option[String]): Either[String, String] = Left("unused")
      override def checkHealth(): Either[String, String]                                         = Right("stub")

    val stubCitation = new CitationLookupService:
      override def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation =
        ResolvedCitation(inferred.title, inferred.authors, inferred.publicationYear, "", "", "", doc.documentId, "", "", None, "", "inferred_from_pdf")

    val app = ResearchFellowApp
      .bootstrap(projectRoot, specsDir, tempData, llmClientOverride = Some(stubLlm), citationLookupOverride = Some(stubCitation), autoDownloadPdfs = false)
      .fold(err => fail(s"Bootstrap failed: $err"), identity)

    // 0. Seed one approved knowledge card so M2 lexical lookup finds it
    app.cardStore.appendApproved(
      List(
        KnowledgeCard(
          cardId = "kc-seed01",
          title = "결정론 워크플로우 엔진 분리 효과",
          claim = "결정론적 Scala 엔진과 선언적 YAML을 분리하면 상태 전이 감사 가능성이 향상된다.",
          evidence = List("separating workflows into a declarative YAML layer and deterministic engine"),
          labels = List("deterministic engine", "workflow", "provenance"),
          conditions = "연구 보조 에이전트",
          limits = "단일 사용자 기준",
          sourceTitle = "Seed Paper",
          sourceKind = "paper",
          workflowRunId = "run-seed",
          decisionRequestId = "dr-seed",
          approvedAt = "2026-12-01T00:00:00Z"
        )
      )
    )

    // 1. M2 Research Question Intake
    val rqRun = app.engine
      .start(
        "m2_research_question_intake",
        Map(
          "question_title"      -> ujson.Str("결정론 워크플로우 신뢰성"),
          "research_question"   -> ujson.Str("결정론적 엔진 분리가 LLM 에이전트 신뢰성에 미치는 영향은?"),
          "exploration_context" -> ujson.Str("학술 문헌 조사 워크플로우 기준")
        )
      )
      .fold(err => fail(err), identity)

    assertEquals(rqRun.status, RunStatus.Completed)
    assertEquals(rqRun.context("matched_card_count").num.toInt, 1)
    val intentId = rqRun.context("intent_id").str

    // 2. Start M1 Literature Discovery from the emitted curation_intent -> pauses awaiting external JSON LLM
    val litRun = app
      .startLiteratureDiscoveryForIntent(intentId, targetPaperCount = 8, modeOverride = Some(ExecutionMode.ExternalManual))
      .fold(err => fail(err), identity)

    assertEquals(litRun.status, RunStatus.AwaitingExternalLlm)
    val renderedPrompt = litRun.pending.get.obj("prompt").str
    assert(renderedPrompt.contains("Return ONLY valid JSON"))
    assert(renderedPrompt.contains("kc-seed01")) // matched approved knowledge passed into discovery prompt!

    // 3. Bad non-JSON paste stays paused with helpful error
    val badPaste = app.engine.resumeWithExternalLlm(litRun.runId, "Not json at all").fold(err => fail(err), identity)
    assertEquals(badPaste.status, RunStatus.AwaitingExternalLlm)
    assert(badPaste.errorMessage.exists(_.contains("JSON")))

    // 4. Valid fenced JSON paste -> parses deterministically -> pauses at researcher interaction
    val afterJson = app.engine.resumeWithExternalLlm(litRun.runId, fencedJsonReply).fold(err => fail(err), identity)
    assertEquals(afterJson.status, RunStatus.AwaitingInteraction)
    assertEquals(afterJson.currentStepId, "review_literature_candidates")
    val discovery = read[LiteratureDiscoveryResult](afterJson.context("discovery_result"))
    assertEquals(discovery.papers.size, 2)
    assertEquals(app.stateStore.listPreservedPapers(), Nil) // nothing saved before selection!

    // 5. Researcher selects only paper #1 -> preserved in paper_shelf & advice_report emitted
    val selectedId = discovery.papers.head.candidateId
    val completed = app.engine
      .resumeWithInteraction(litRun.runId, Map("selected_candidate_ids" -> writeJs(List(selectedId))))
      .fold(err => fail(err), identity)

    assertEquals(completed.status, RunStatus.Completed)
    val preserved = app.stateStore.listPreservedPapers()
    assertEquals(preserved.size, 1)
    assertEquals(preserved.head.title, "StateFlow: Enhancing LLM Task-Solving through State-Driven Workflows")
    assertEquals(preserved.head.originalAbstract, "We propose StateFlow, modeling complex LLM tasks as explicit finite state machines.")
    assert(app.exportBibTeX(paperIdOpt = Some(preserved.head.paperId)).contains("abstract = {We propose StateFlow"))
    assert(preserved.head.citationCheckedAt.matches("""\d{2}\.\d{2}"""), s"Expected YY.MM date, got ${preserved.head.citationCheckedAt}")
    assertEquals(app.stateStore.listResearchQuestions().head.status, "explored")

    val ledgerTypes = app.ledger.listPhenomena().map(_.phenomenonType).toSet
    assert(ledgerTypes.contains("curation_intent"))
    assert(ledgerTypes.contains("advice_report"))
