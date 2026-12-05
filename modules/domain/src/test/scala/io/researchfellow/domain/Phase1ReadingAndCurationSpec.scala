package io.researchfellow.domain

import io.researchfellow.domain.curation.ResearchFellowApp
import io.researchfellow.domain.documents.{ExtractedDocument, InferredBibliographicMetadata}
import io.researchfellow.domain.literature.{CitationLookupService, ResolvedCitation}
import io.researchfellow.domain.model.{CandidateCard, CardDecision}
import io.researchfellow.domain.retrieval.EmbeddingClient
import io.researchfellow.engine.dsl.ExecutionMode
import io.researchfellow.engine.ledger.RunStatus
import io.researchfellow.engine.llm.LlmClient
import upickle.default.*

import java.nio.file.{Files, Paths}

class Phase1ReadingAndCurationSpec extends munit.FunSuite:
  private val projectRoot = Paths.get(".").toAbsolutePath.normalize()
  private val specsDir    = projectRoot.resolve("specs")

  private def bootstrapApp(tempData: java.nio.file.Path): ResearchFellowApp =
    val stubLlm = new LlmClient:
      override def generate(prompt: String, modelOverride: Option[String]): Either[String, String] = Left("unused")
      override def checkHealth(): Either[String, String]                                         = Right("stub")
    val stubCitation = new CitationLookupService:
      override def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation =
        val fullText = doc.pages.map(_.text).mkString("\n")
        val arxivId =
          if fullText.contains("2608.11111") then "2608.11111"
          else "2607.22585"
        ResolvedCitation(
          title = inferred.title,
          authors = List("Naman Vats", "Oleg Golev"),
          publicationYear = "2026",
          venue = "ICML 2026 Workshop",
          doi = "",
          arxivId = arxivId,
          sourceId = s"arXiv:$arxivId",
          abstractUrl = s"https://arxiv.org/abs/$arxivId",
          pdfUrl = s"https://arxiv.org/pdf/$arxivId",
          citationCount = Some(19),
          citationSource = "OpenAlex",
          lookupSource = "stub"
        )
    val offlineEmbed = new EmbeddingClient:
      override def embed(text: String): Either[String, Array[Double]] = Left("offline test lexical fallback")
      override def modelName: String                                  = "stub-offline"

    ResearchFellowApp
      .bootstrap(
        projectRoot,
        specsDir,
        tempData,
        llmClientOverride = Some(stubLlm),
        citationLookupOverride = Some(stubCitation),
        embeddingClientOverride = Some(offlineEmbed),
        autoDownloadPdfs = false
      )
      .fold(err => fail(err), identity)

  test("2-Pass Paper Reading -> Pass 2 Evidence Investigation preserves Pass 1 -> Promote to new/reinforce/conflict/hold"):
    val tempData = Files.createTempDirectory("rf-phase1-e2e-")
    val app      = bootstrapApp(tempData)

    // 1. Register Paper A via HTML intake
    val paperA = app
      .intakeHtmlContentToPaperShelf(
        sourceUrl = "https://arxiv.org/html/2607.22585v1",
        htmlTitle = "The Scaffold Effect in Coding Agents",
        readableText =
          """Abstract
            |Harness choice causes up to 40x token variance across controlled coding agent runs.
            |Pass rate differences remain within 0 to 8 percentage points across open-source harnesses.""".stripMargin
      )
      .fold(err => fail(err), identity)
      .paper

    // 2. Pass 1: Extract reading questions (must NOT modify knowledge_cards.jsonl)
    val pass1Run = app
      .startPaperReadingPass1(paperA.paperId, maxQuestions = 4, modeOverride = Some(ExecutionMode.ExternalManual))
      .fold(err => fail(err), identity)
    assertEquals(pass1Run.status, RunStatus.AwaitingExternalLlm)

    val pass1Json =
      """{
        |  "questions": [
        |    {
        |      "question": "에이전트 하네스 선택이 토큰 비용과 통과율에 미치는 영향은 무엇인가?",
        |      "tentative_answer": "동일 모델에서 하네스 선택은 토큰 비용을 최대 40배까지 변동시킨다.",
        |      "evidence": ["[p.1] Harness choice causes up to 40x token variance across controlled coding agent runs."],
        |      "uncertainty": "프롬프트 캐시 적용 시 실제 비용 변화 확인 필요",
        |      "research_relevance": "에이전트 평가 프레임워크 설계 기준 제시",
        |      "suggested_labels": ["agent harness", "token efficiency"],
        |      "suggested_conditions": "Terminal-Bench Pro 50개 태스크",
        |      "suggested_limits": "오픈소스 하네스 3종 한정"
        |    },
        |    {
        |      "question": "통과율 차이가 통계적으로 유의미한가?",
        |      "tentative_answer": "동일 모델 내 하네스 간 통과율 차이는 0~8%p 수준으로 작다.",
        |      "evidence": ["[p.1] Pass rate differences remain within 0 to 8 percentage points across open-source harnesses."],
        |      "uncertainty": "표본 수 확대 시 유의성 검증 필요",
        |      "research_relevance": "통과율 단독 리더보드 한계 지적",
        |      "suggested_labels": ["evaluation", "pass rate"],
        |      "suggested_conditions": "50개 층화 추출 과제",
        |      "suggested_limits": "소규모 표본 한계"
        |    }
        |  ]
        |}""".stripMargin

    val pass1Done = app.engine.resumeWithExternalLlm(pass1Run.runId, pass1Json).fold(err => fail(err), identity)
    assertEquals(pass1Done.status, RunStatus.Completed)
    assertEquals(app.cardStore.listActive(), Nil) // Reading questions are NOT approved knowledge!

    val savedQuestions = app.stateStore.listReadingQuestionsForPaper(paperA.paperId)
    assertEquals(savedQuestions.size, 2)
    val q1 = savedQuestions.head
    val q2 = savedQuestions(1)

    // 3. Pass 2: Evidence Investigation on Q1 (must NOT overwrite Pass 1 tentativeAnswer!)
    val pass2Run = app
      .startEvidenceInvestigationPass2(paperA.paperId, List(q1.questionId), modeOverride = Some(ExecutionMode.ExternalManual))
      .fold(err => fail(err), identity)
    assertEquals(pass2Run.status, RunStatus.AwaitingExternalLlm)

    val pass2Json =
      s"""{
         |  "reviews": [
         |    {
         |      "question_id": "${q1.questionId}",
         |      "verdict": "supported",
         |      "refined_answer": "원문 재검증 완료: 동일 모델에서 하네스 선택만으로 해결 과제당 토큰 비용이 최대 40배 격차를 보인다.",
         |      "additional_evidence": ["[p.5] Goose vs OpenCode token ratio reaches 38.7x on verified subset"],
         |      "remaining_uncertainty": "캐시 히트율에 따른 실제 API 과금 비율은 미명시"
         |    }
         |  ]
         |}""".stripMargin

    val pass2Done = app.engine.resumeWithExternalLlm(pass2Run.runId, pass2Json).fold(err => fail(err), identity)
    assertEquals(pass2Done.status, RunStatus.Completed)

    val reloadedQ1 = app.stateStore.listReadingQuestionsForPaper(paperA.paperId).find(_.questionId == q1.questionId).get
    assertEquals(reloadedQ1.tentativeAnswer, q1.tentativeAnswer) // Pass 1 preserved intact!
    assertEquals(reloadedQ1.status, "investigated")
    val savedReviews = app.stateStore.listEvidenceReviewsForPaper(paperA.paperId)
    assertEquals(savedReviews.size, 1)
    assertEquals(savedReviews.head.verdict, "supported")

    // 4. Promote Q1 & Q2 from Paper A -> approve Q1 as NEW, hold Q2 (must NOT write held card!)
    val curateRun1 = app.startCurationFromReadingQuestions(paperA.paperId, List(q1.questionId, q2.questionId)).fold(err => fail(err), identity)
    assertEquals(curateRun1.status, RunStatus.AwaitingInteraction)
    val cands1 = read[List[CandidateCard]](curateRun1.context("candidates"))
    assertEquals(cands1.size, 2)
    assertEquals(cands1.head.suggestedAction, "new")
    assert(cands1.head.claim.contains("원문 재검증 완료")) // Uses Pass 2 refined answer!

    val done1 = app.engine
      .resumeWithInteraction(
        curateRun1.runId,
        Map(
          "card_decisions" -> writeJs(
            List(
              CardDecision(cands1.head.candidateId, "approve"),
              CardDecision(cands1(1).candidateId, "hold")
            )
          )
        )
      )
      .fold(err => fail(err), identity)
    assertEquals(done1.status, RunStatus.Completed)
    assertEquals(done1.context("held_count").num.toInt, 1)

    val cardsAfter1 = app.cardStore.listActive()
    assertEquals(cardsAfter1.size, 1)
    val baseCard = cardsAfter1.head
    assertEquals(baseCard.status, "approved")

    // 5. Register Paper B with 1 reinforcing claim & 1 conflicting claim against baseCard!
    val paperB = app
      .intakeHtmlContentToPaperShelf(
        sourceUrl = "https://arxiv.org/html/2608.11111v1",
        htmlTitle = "Follow-up Study on Agent Harness Token Variance",
        readableText =
          """Abstract
            |Independent replication confirms agent harness choice causes huge token cost variance on coding benchmarks.
            |However, on single-file edits, harness choice does not cause token cost variance.""".stripMargin
      )
      .fold(err => fail(err), identity)
      .paper

    val pass1B = app
      .startPaperReadingPass1(paperB.paperId, maxQuestions = 4, modeOverride = Some(ExecutionMode.ExternalManual))
      .fold(err => fail(err), identity)
    val pass1BJson =
      """{
        |  "questions": [
        |    {
        |      "question": "동일 모델에서 하네스 선택이 토큰 비용에 미치는 재현 결과는?",
        |      "tentative_answer": "동일 모델에서 하네스 선택만으로 해결 과제당 토큰 비용이 크게 변동함을 독립 재현했다.",
        |      "evidence": ["[p.1] Independent replication confirms agent harness choice causes huge token cost variance on coding benchmarks."],
        |      "uncertainty": "없음",
        |      "research_relevance": "기존 결과 보강",
        |      "suggested_labels": ["agent harness", "token efficiency"],
        |      "suggested_conditions": "멀티파일 코딩 벤치마크",
        |      "suggested_limits": "단일 파일 과제 제외"
        |    },
        |    {
        |      "question": "단일 파일 편집에서도 하네스 선택이 토큰 비용 격차를 만드는가?",
        |      "tentative_answer": "단일 파일 편집 과제에서는 하네스 선택이 토큰 비용 격차를 만들지 않는다.",
        |      "evidence": ["[p.1] However, on single-file edits, harness choice does not cause token cost variance."],
        |      "uncertainty": "소규모 태스크 기준",
        |      "research_relevance": "기존 주장에 대한 반례·경계 조건",
        |      "suggested_labels": ["agent harness", "token efficiency"],
        |      "suggested_conditions": "단일 파일 편집 과제",
        |      "suggested_limits": "단순 버그 수정 한정"
        |    }
        |  ]
        |}""".stripMargin

    app.engine.resumeWithExternalLlm(pass1B.runId, pass1BJson).fold(err => fail(err), identity)
    val qsB = app.stateStore.listReadingQuestionsForPaper(paperB.paperId)

    val curateRun2 = app.startCurationFromReadingQuestions(paperB.paperId, qsB.map(_.questionId)).fold(err => fail(err), identity)
    assertEquals(curateRun2.status, RunStatus.AwaitingInteraction)
    val cands2 = read[List[CandidateCard]](curateRun2.context("candidates"))
    assertEquals(cands2.size, 2)
    // Fast upfront approval: no forced upfront similarity/conflict friction
    assertEquals(cands2.head.similarCards, Nil)

    val done2 = app.engine
      .resumeWithInteraction(
        curateRun2.runId,
        Map(
          "card_decisions" -> writeJs(
            List(
              CardDecision(cands2.head.candidateId, "approve"),
              CardDecision(cands2(1).candidateId, "approve")
            )
          )
        )
      )
      .fold(err => fail(err), identity)
    assertEquals(done2.status, RunStatus.Completed)

    // Now we have 3 approved cards across Paper A & Paper B!
    val allThree = app.cardStore.listActive()
    assertEquals(allThree.size, 3)

    // 6. Post-hoc holistic consolidation: detect similar cluster & conflict pair across ALL approved cards
    val report1 = app.analyzeKnowledgeConsolidation()
    assertEquals(report1.totalActiveCards, 3)
    assert(report1.similarClusters.nonEmpty, s"Expected similar cluster for replication card, got $report1")
    assert(report1.conflictPairs.nonEmpty, s"Expected conflict pair for opposing claim, got $report1")

    val simCluster   = report1.similarClusters.head
    val secondaryIds = simCluster.cards.map(_.cardId).filterNot(_ == baseCard.cardId)
    assert(secondaryIds.nonEmpty)

    // Merge similar card into baseCard as append-only reinforcement (zero duplicate clutter!)
    app.mergeSimilarCardsIntoPrimary(baseCard.cardId, secondaryIds).fold(err => fail(err), identity)

    // Mark opposing pair as contested conflict (both cards preserved!)
    val confPair = report1.conflictPairs.head
    app.markConflictBetweenCards(confPair.cardA.cardId, confPair.cardB.cardId, "단일 파일 vs 멀티파일 경계 조건 차이").fold(err => fail(err), identity)

    // Verify append-only projection in knowledge_cards.jsonl:
    val finalCards = app.cardStore.listActive()
    // 1 baseCard (reinforced + contested) + 1 opposing card (contested) = 2 active cards (folded card tombstoned!)
    assertEquals(finalCards.size, 2)

    val updatedBase = finalCards.find(_.cardId == baseCard.cardId).get
    assertEquals(updatedBase.reinforcements.size, 1)
    assertEquals(updatedBase.reinforcements.head.paperId, paperB.paperId)
    assertEquals(updatedBase.status, "contested")
    assert(updatedBase.conflictsWithCardIds.nonEmpty)

    val opposingCard = finalCards.find(_.cardId != baseCard.cardId).get
    assertEquals(opposingCard.status, "contested")
    assertEquals(opposingCard.conflictsWithCardIds, List(baseCard.cardId))

    // Dismissing the reviewed pair removes it from future consolidation queues
    app.dismissConsolidationPair(updatedBase.cardId, opposingCard.cardId, "reviewed_boundary").fold(err => fail(err), identity)
    val reportAfter = app.analyzeKnowledgeConsolidation()
    assertEquals(reportAfter.conflictPairs, Nil)
    assertEquals(reportAfter.similarClusters, Nil)

  test("Bottom-up max-5 group consolidation runs holistic local LLM group review, explains primary & member notes, and caches"):
    val tempData = Files.createTempDirectory("rf-local-llm-consolidate-")
    var pairCallCount  = 0
    var groupCallCount = 0
    val stubLocalLlm = new LlmClient:
      override def generate(prompt: String, modelOverride: Option[String]): Either[String, String] =
        if prompt.contains("CANDIDATE GROUP (MAX 5 CARDS)") then
          groupCallCount += 1
          Right(
            """{
              |  "cluster_theme": "동일 코딩 모델에서 에이전트 하네스 선택이 토큰 비용을 크게 좌우한다는 실증 그룹",
              |  "group_summary": "이 그룹은 동일 모델 기준 에이전트 하네스 선택이 토큰 소비량을 크게 좌우한다는 원 실험과 멀티파일 독립 재현 결과를 담고 있습니다.",
              |  "similarities": [
              |    "핵심 변수 일치: 모델 자체보다 하네스 설계가 토큰 비용 편차를 지배한다는 동일 결론을 제시함.",
              |    "평가 도메인 일치: 멀티파일·터미널 코딩 벤치마크를 대상으로 함."
              |  ],
              |  "differences_or_cautions": [
              |    "정량 범위 차이: 한 카드는 40배 수치를 명시하고 다른 카드는 방향성 재현에 초점을 둠."
              |  ],
              |  "merge_verdict": "merge_all",
              |  "can_merge_together": true,
              |  "title_candidates": [
              |    "코딩 에이전트에서 하네스 선택의 토큰 비용 지배 효과",
              |    "동일 모델 대비 에이전트 하네스 설계의 토큰 효율 격차",
              |    "하네스–모델 쌍 기준의 코딩 에이전트 비용 편차 원리",
              |    "초과 후보 4번은 자동 절단됨"
              |  ],
              |  "recommended_primary_id": "kc-aaa111",
              |  "primary_reason": "40배라는 구체적 정량 수치와 50개 태스크 실험 범위가 가장 명확해 대표 카드로 적합함.",
              |  "member_notes": [
              |    {"card_id": "kc-aaa111", "action": "primary", "relation_role": "핵심 정량 기준", "reason": "정량 수치와 실험 조건이 가장 포괄적인 기준 카드."},
              |    {"card_id": "kc-bbb222", "action": "merge", "relation_role": "독립 재현 보강", "reason": "동일 주장을 뒷받침하는 독립 재현 근거로 외적 타당도를 보완함."}
              |  ]
              |}""".stripMargin
          )
        else
          pairCallCount += 1
          assert(prompt.contains("CANDIDATE PAIRS"))
          Right(
            """{
              |  "judgments": [
              |    {
              |      "pair_id": "pair-1",
              |      "relation": "merge_candidate",
              |      "rationale": "두 카드 모두 동일 모델에서 하네스 선택이 토큰 비용을 크게 좌우한다는 동일한 주장을 독립 실험으로 뒷받침함.",
              |      "comparison_conditions": "A: Terminal-Bench 50개 과제 / B: 멀티파일 벤치마크 재현",
              |      "recommended_primary": "card_a"
              |    },
              |    {
              |      "pair_id": "pair-2",
              |      "relation": "condition_difference",
              |      "rationale": "토큰 격차 여부가 상반되나 멀티파일 vs 단일파일 과제 복잡도 차이에 따른 경계 조건 차이임.",
              |      "comparison_conditions": "A: 멀티파일 터미널 과제 / B: 단일 파일 단순 편집",
              |      "recommended_primary": ""
              |    },
              |    {
              |      "pair_id": "pair-3",
              |      "relation": "distinct",
              |      "rationale": "공통 키워드는 있으나 서로 다른 평가 축을 다루는 별개 주장임.",
              |      "comparison_conditions": "평가 대상 상이",
              |      "recommended_primary": ""
              |    }
              |  ]
              |}""".stripMargin
          )
      override def checkHealth(): Either[String, String] = Right("Ollama stub ready")

    val stubCitation = new CitationLookupService:
      override def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation =
        ResolvedCitation(inferred.title, Nil, "2026", "", "", "", "", "", "", None, "", "stub")
    val offlineEmbed = new EmbeddingClient:
      override def embed(text: String): Either[String, Array[Double]] = Left("offline")
      override def modelName: String                                  = "stub-offline"

    val app = ResearchFellowApp
      .bootstrap(
        projectRoot,
        specsDir,
        tempData,
        llmClientOverride = Some(stubLocalLlm),
        citationLookupOverride = Some(stubCitation),
        embeddingClientOverride = Some(offlineEmbed),
        autoDownloadPdfs = false
      )
      .fold(err => fail(err), identity)

    val now = "2026-12-05T00:00:00Z"
    app.cardStore.appendApproved(
      List(
        io.researchfellow.domain.model.KnowledgeCard(
          cardId = "kc-aaa111",
          title = "하네스 선택의 토큰 비용 영향",
          claim = "동일 모델에서 하네스 선택이 해결 과제당 토큰 비용을 최대 40배까지 변동시킨다.",
          evidence = List("40x token variance"),
          labels = List("agent harness", "token efficiency"),
          conditions = "Terminal-Bench 50개 과제",
          limits = "오픈소스 하네스 3종",
          sourceTitle = "Paper A",
          sourceKind = "paper",
          workflowRunId = "run-1",
          decisionRequestId = "dr-1",
          approvedAt = now,
          paperId = "paper-a"
        ),
        io.researchfellow.domain.model.KnowledgeCard(
          cardId = "kc-bbb222",
          title = "하네스 선택의 토큰 비용 재현",
          claim = "동일 모델에서 하네스 선택이 해결 과제당 토큰 비용을 크게 변동시킴을 독립 재현함.",
          evidence = List("replicated token variance"),
          labels = List("agent harness", "token efficiency"),
          conditions = "멀티파일 벤치마크",
          limits = "단일 파일 제외",
          sourceTitle = "Paper B",
          sourceKind = "paper",
          workflowRunId = "run-2",
          decisionRequestId = "dr-2",
          approvedAt = now,
          paperId = "paper-b"
        ),
        io.researchfellow.domain.model.KnowledgeCard(
          cardId = "kc-ccc333",
          title = "단일 파일 편집에서의 하네스 토큰 영향",
          claim = "단일 파일 단순 편집에서는 하네스 선택이 토큰 비용을 크게 변동시키지 않는다.",
          evidence = List("no variance on single file"),
          labels = List("agent harness", "token efficiency"),
          conditions = "단일 파일 단순 편집",
          limits = "소규모 버그 수정 한정",
          sourceTitle = "Paper C",
          sourceKind = "paper",
          workflowRunId = "run-3",
          decisionRequestId = "dr-3",
          approvedAt = now,
          paperId = "paper-c"
        )
      )
    )

    // First run calls local LLM for pairs (1x) + bottom-up group (1x) and caches both
    val msg1 = app.runLocalSemanticConsolidation(forceRefresh = false).fold(err => fail(err), identity)
    assert(msg1.contains("Bottom-Up 통합 그룹 1개"), s"Unexpected message: $msg1")
    assertEquals(pairCallCount, 1)
    assertEquals(groupCallCount, 1)

    // Second run hits cache with 0 additional LLM calls
    app.runLocalSemanticConsolidation(forceRefresh = false).fold(err => fail(err), identity)
    assertEquals(pairCallCount, 1)
    assertEquals(groupCallCount, 1)

    val report = app.analyzeKnowledgeConsolidation()
    assertEquals(report.unanalyzedPairCount, 0)
    assertEquals(report.unanalyzedClusterCount, 0)
    assertEquals(report.similarClusters.size, 1)
    val grp = report.similarClusters.head
    assert(grp.cards.size <= 5)
    assertEquals(grp.mergeVerdict, "merge_all")
    assertEquals(grp.recommendedPrimaryCardId, "kc-aaa111")
    assert(grp.clusterTheme.contains("에이전트 하네스 선택"))
    assert(grp.groupSummary.contains("독립 재현"))
    assertEquals(grp.similarities.size, 2)
    assertEquals(grp.differencesOrCautions.size, 1)
    assertEquals(grp.titleCandidates.size, 3) // Strictly capped at <= 3!
    assert(grp.primaryReason.contains("40배"))
    assertEquals(grp.memberNotes("kc-bbb222").action, "merge")
    assertEquals(grp.memberNotes("kc-bbb222").relationRole, "독립 재현 보강")
    assert(report.conflictPairs.exists(p => p.analyzedByLlm && p.relationType == "condition_difference" && p.comparisonConditions.contains("멀티파일")))
    assertEquals(report.distinctPairs.size, 1)

    // Execute merge preserving the FULL original sub-card as an EmbeddedSubCard + umbrella title + researcher note!
    app
      .mergeSimilarCardsIntoPrimary(
        primaryCardId = "kc-aaa111",
        mergedCardIds = List("kc-bbb222"),
        synthesizedTitle = grp.titleCandidates.head,
        researcherNote = "내 연구 프레임의 핵심 평가 단위 원칙으로 채택함.",
        memberRelations = Map("kc-bbb222" -> ("독립 재현 보강", "외적 타당도 보완 근거"))
      )
      .fold(err => fail(err), identity)

    val activeAfterMerge = app.cardStore.listActive()
    val synthesizedCard  = activeAfterMerge.find(_.cardId == "kc-aaa111").get
    assertEquals(synthesizedCard.title, "코딩 에이전트에서 하네스 선택의 토큰 비용 지배 효과")
    // Primary card's original claim stays intact (not rewritten by local LLM)
    assert(synthesizedCard.claim.contains("최대 40배까지 변동시킨다"))
    assertEquals(synthesizedCard.researcherNote, "내 연구 프레임의 핵심 평가 단위 원칙으로 채택함.")
    assertEquals(synthesizedCard.reinforcements.size, 1)
    val reinf = synthesizedCard.reinforcements.head
    assertEquals(reinf.relationRole, "독립 재현 보강")
    assertEquals(reinf.complementaryDetail, "외적 타당도 보완 근거")
    // Full original sub-card is preserved intact inside embeddedCard!
    assert(reinf.embeddedCard.isDefined)
    val sub = reinf.embeddedCard.get
    assertEquals(sub.cardId, "kc-bbb222")
    assertEquals(sub.title, "하네스 선택의 토큰 비용 재현")
    assertEquals(sub.conditions, "멀티파일 벤치마크")
    assertEquals(sub.paperId, "paper-b")

    // Searching by text unique to the embedded sub-card still finds the parent unified card!
    val searchHits = app.cardRetriever.search("독립 재현", activeAfterMerge, topK = 5)
    assert(searchHits.exists(_.cardId == "kc-aaa111"), s"Expected parent card to match embedded sub-card text, got $searchHits")

    // Updating researcher note directly on an approved card works append-only
    app.saveCardResearcherNote("kc-aaa111", "수정된 연구자 메모: 숏페이퍼 서론에 인용 예정").fold(err => fail(err), identity)
    assertEquals(app.cardStore.listActive().find(_.cardId == "kc-aaa111").get.researcherNote, "수정된 연구자 메모: 숏페이퍼 서론에 인용 예정")

    // Verify bottom-up strict <= 5 card cap even when 7 nearly identical cards exist!
    val sevenCards = (1 to 7).map { i =>
      io.researchfellow.domain.model.KnowledgeCard(
        cardId = s"kc-bulk0$i",
        title = s"Agent harness token efficiency finding $i",
        claim = s"Agent harness choice causes large token efficiency variance across coding benchmarks ($i).",
        evidence = List(s"evidence $i"),
        labels = List("agent harness", "token efficiency"),
        conditions = "coding benchmarks",
        limits = "limit",
        sourceTitle = s"Paper $i",
        sourceKind = "paper",
        workflowRunId = s"run-$i",
        decisionRequestId = s"dr-$i",
        approvedAt = now,
        paperId = s"paper-$i"
      )
    }.toList
    val bulkReport = io.researchfellow.domain.curation.KnowledgeConsolidator.analyze(sevenCards, Set.empty, app.cardRetriever)
    assert(bulkReport.similarClusters.nonEmpty)
    assert(bulkReport.similarClusters.forall(_.cards.size <= 5), s"Expected every group <= 5 cards, got ${bulkReport.similarClusters.map(_.cards.size)}")
