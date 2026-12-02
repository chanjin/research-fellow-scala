package io.researchfellow.domain

import io.researchfellow.domain.curation.ResearchFellowApp
import io.researchfellow.domain.documents.{ExtractedDocument, InferredBibliographicMetadata}
import io.researchfellow.domain.literature.{CitationLookupService, ResolvedCitation}
import io.researchfellow.domain.model.{KnowledgeCard, LabelNormalizer, LiteratureDiscoveryResult}
import io.researchfellow.domain.retrieval.{EmbeddingClient, SemanticCardRetriever}
import io.researchfellow.engine.dsl.ExecutionMode
import io.researchfellow.engine.ledger.RunStatus
import io.researchfellow.engine.llm.LlmClient
import upickle.default.*

import java.nio.file.{Files, Paths}

class AdvancedFeaturesSpec extends munit.FunSuite:
  private val projectRoot = Paths.get(".").toAbsolutePath.normalize()
  private val specsDir    = projectRoot.resolve("specs")

  private val stubLlm = new LlmClient:
    override def generate(prompt: String, modelOverride: Option[String]): Either[String, String] = Left("unused")
    override def checkHealth(): Either[String, String]                                         = Right("stub")

  private val stubCitation = new CitationLookupService:
    override def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation =
      ResolvedCitation(inferred.title, inferred.authors, inferred.publicationYear, "", "", "", doc.documentId, "", "", None, "", "inferred_from_pdf")

  test("SemanticCardRetriever ranks relevant cards via embeddings, caches vectors, and falls back gracefully"):
    val tempDir = Files.createTempDirectory("rf-embed-test-")
    var embedCalls = 0
    val stubEmbedder = new EmbeddingClient:
      override val modelName: String = "test-embed-v1"
      override def embed(text: String): Either[String, Array[Double]] =
        embedCalls += 1
        val lower = text.toLowerCase
        if lower.contains("harness") || lower.contains("scaffold") then Right(Array(1.0, 0.0, 0.0))
        else if lower.contains("quantum") then Right(Array(0.0, 1.0, 0.0))
        else Right(Array(0.0, 0.0, 1.0))

    val retriever = new SemanticCardRetriever(tempDir.resolve("card_embeddings_cache.json"), stubEmbedder)
    val c1 = KnowledgeCard("kc-1", "Scaffold Effect", "Agent harness choice dominates token cost", Nil, List("agent harness"), "", "", "P1", "paper", "r1", "d1", "2026-12-01T00:00:00Z")
    val c2 = KnowledgeCard("kc-2", "Quantum Error", "Surface code reduces qubit error", Nil, List("quantum"), "", "", "P2", "paper", "r1", "d1", "2026-12-01T00:00:00Z")

    val hits1 = retriever.search("How does agent harness design affect cost?", List(c1, c2), topK = 1)
    assertEquals(hits1.map(_.cardId), List("kc-1"))
    assert(hits1.head.method.startsWith("embedding(test-embed-v1)"))
    val callsAfterFirst = embedCalls

    // Second search must reuse cached card vectors (only 1 embed call for the query)
    val hits2 = retriever.search("scaffold evaluation", List(c1, c2), topK = 1)
    assertEquals(hits2.map(_.cardId), List("kc-1"))
    assertEquals(embedCalls, callsAfterFirst + 1)

  test("Label normalization and append-only label merge unify mixed-case and synonym labels"):
    assertEquals(LabelNormalizer.normalize("  Agent_Harness "), "agent harness")
    val tempData = Files.createTempDirectory("rf-label-merge-")
    val app = ResearchFellowApp
      .bootstrap(projectRoot, specsDir, tempData, Some(stubLlm), Some(stubCitation))
      .fold(err => fail(err), identity)

    val c1 = KnowledgeCard("kc-1", "T1", "Claim one text", Nil, List("Agent Harness", "Scaffolding"), "", "", "P1", "paper", "r1", "d1", "2026-12-01T00:00:00Z")
    val c2 = KnowledgeCard("kc-2", "T2", "Claim two text", Nil, List("harness engineering"), "", "", "P2", "paper", "r1", "d1", "2026-12-01T00:00:00Z")
    app.cardStore.appendApproved(List(c1, c2))

    // Automatic lowercase normalization on read
    assertEquals(app.cardStore.listActive().find(_.cardId == "kc-1").get.labels, List("agent harness", "scaffolding"))

    // Merge "harness engineering" and "scaffolding" into "agent harness"
    val merged = app.mergeLabels(List("harness engineering", "scaffolding"), "Agent Harness")
    assert(merged.isRight, s"Merge failed: $merged")
    val after = app.cardStore.listActive()
    assertEquals(after.find(_.cardId == "kc-1").get.labels, List("agent harness"))
    assertEquals(after.find(_.cardId == "kc-2").get.labels, List("agent harness"))

  test("M:N ResearchQuestion-Paper linking keeps one canonical Paper with per-RQ sections and supports resummarize"):
    val tempData = Files.createTempDirectory("rf-mn-resum-")
    val offlineEmbedder = new EmbeddingClient:
      override val modelName: String = "offline"
      override def embed(text: String): Either[String, Array[Double]] = Left("offline")

    val app = ResearchFellowApp
      .bootstrap(projectRoot, specsDir, tempData, Some(stubLlm), Some(stubCitation), Some(offlineEmbedder), autoDownloadPdfs = false)
      .fold(err => fail(err), identity)

    // Register 2 distinct Research Questions
    val rq1Run = app.engine.start("m2_research_question_intake", Map(
      "question_title" -> ujson.Str("하네스 비용 분석"),
      "research_question" -> ujson.Str("하네스 선택이 토큰 비용에 미치는 영향은?"),
      "exploration_context" -> ujson.Str("코딩 에이전트")
    )).fold(err => fail(err), identity)

    val rq2Run = app.engine.start("m2_research_question_intake", Map(
      "question_title" -> ujson.Str("에이전트 실패 패턴"),
      "research_question" -> ujson.Str("에이전트 루프 실패 지문의 원인은?"),
      "exploration_context" -> ujson.Str("실패 분류")
    )).fold(err => fail(err), identity)

    def discoverSamePaperForIntent(intentId: String, whyText: String, score: Int): Unit =
      val run = app.startLiteratureDiscoveryForIntent(intentId, 8, Some(ExecutionMode.ExternalManual)).fold(fail(_), identity)
      val json =
        s"""{
           |  "search_summary": "summary",
           |  "papers": [{
           |    "title": "The Scaffold Effect in Coding Agents",
           |    "authors": ["Naman Vats", "Oleg Golev"],
           |    "publication_year": "2026",
           |    "source_id": "arXiv:2607.22585",
           |    "abstract_url": "https://arxiv.org/abs/2607.22585",
           |    "full_text_url": "https://arxiv.org/html/2607.22585v1",
           |    "abstract_or_summary": "초기 요약",
           |    "relevance_score": $score,
           |    "quick_take": ["핵심 1"],
           |    "why_relevant": "$whyText"
           |  }]
           |}""".stripMargin
      val paused = app.engine.resumeWithExternalLlm(run.runId, json).fold(fail(_), identity)
      val disc   = read[LiteratureDiscoveryResult](paused.context("discovery_result"))
      app.engine.resumeWithInteraction(run.runId, Map("selected_candidate_ids" -> writeJs(List(disc.papers.head.candidateId)))).fold(fail(_), identity)

    discoverSamePaperForIntent(rq1Run.context("intent_id").str, "토큰 비용 40배 격차 근거", 98)
    discoverSamePaperForIntent(rq2Run.context("intent_id").str, "실패 지문 패턴 직접 근거", 92)

    // Still ONE canonical Paper on shelf, with TWO distinct RQ links!
    val papers = app.stateStore.listPreservedPapers()
    assertEquals(papers.size, 1)
    val paper = papers.head
    assertEquals(paper.effectiveQuestionLinks.size, 2)
    assert(paper.effectiveQuestionLinks.exists(_.whyRelevant.contains("토큰 비용 40배")))
    assert(paper.effectiveQuestionLinks.exists(_.whyRelevant.contains("실패 지문 패턴")))

    // Resummarize common paper info -> updates abstractOrSummary & quickTake without touching questionLinks!
    val sumRun = app.startPaperResummary(paper.paperId, Some(ExecutionMode.ExternalManual)).fold(fail(_), identity)
    assertEquals(sumRun.status, RunStatus.AwaitingExternalLlm)
    val sumJson =
      """{
        |  "overview": "하네스 선택이 모델보다 비용과 실패 패턴을 지배함을 실증한 연구입니다.",
        |  "background": "기존 리더보드는 하네스를 숨겨진 변수로 취급했습니다.",
        |  "methodology": "2개 모델 × 3개 하네스 × 50개 태스크 통제 실험.",
        |  "key_findings": ["토큰 비용 최대 40배 차이", "실패 지문 현상 재현"],
        |  "conclusions": "하네스-모델 쌍 단위로 평가해야 합니다.",
        |  "quick_take": ["하네스가 비용 지배", "실패 지문은 하네스 고유 편향"],
        |  "caution": "코딩 과제 50개 중심"
        |}""".stripMargin
    val sumDone = app.engine.resumeWithExternalLlm(sumRun.runId, sumJson).fold(fail(_), identity)
    assertEquals(sumDone.status, RunStatus.Completed)

    val updated = app.stateStore.getPreservedPaper(paper.paperId).get
    assert(updated.abstractOrSummary.contains("[핵심 발견 (Key Findings)]"))
    assert(updated.abstractOrSummary.contains("토큰 비용 최대 40배 차이"))
    assertEquals(updated.quickTake.linesIterator.toList, List("하네스가 비용 지배", "실패 지문은 하네스 고유 편향"))
    assertEquals(updated.effectiveQuestionLinks.size, 2) // M:N RQ links preserved!
