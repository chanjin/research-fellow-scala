package io.researchfellow.domain

import io.researchfellow.domain.curation.{M1CandidateParser, ResearchFellowApp}
import io.researchfellow.domain.memory.KnowledgeCardStore
import io.researchfellow.domain.model.{CandidateCard, CardDecision, CardTombstone, KnowledgeCard}
import io.researchfellow.engine.dsl.ExecutionMode
import io.researchfellow.engine.ledger.RunStatus
import io.researchfellow.engine.llm.LlmClient
import upickle.default.*

import java.nio.file.{Files, Paths}

class M1DocumentCurationE2ESpec extends munit.FunSuite:
  private val projectRoot = Paths.get(".").toAbsolutePath.normalize()
  private val specsDir    = projectRoot.resolve("specs")

  private val sampleSource =
    "Separating declarative YAML workflows from a deterministic Scala engine guarantees 100% provenance traceability."

  private val sampleLlmReply =
    """Title: 선언적 YAML과 결정론 Scala 엔진 분리
      |Claim: 선언적 YAML 워크플로우와 결정론적 Scala 엔진을 분리하면 출처 추적성을 보장할 수 있다.
      |Evidence: Separating declarative YAML workflows from a deterministic Scala engine guarantees 100% provenance traceability.
      |Labels: scala, declarative workflow, provenance
      |Conditions: 에이전트 워크플로우 아키텍처
      |Limits: 원문에서 명시적 한계를 확인하지 못함
      |---
      |Title: 근거 불일치 테스트 카드
      |Claim: 원문에 없는 인용구가 들어간 카드는 경고 플래그가 붙어야 한다.
      |Evidence: This quote does not appear anywhere in the original source text at all.
      |Labels: verification, grounding
      |Conditions: 테스트 조건
      |Limits: 테스트 한계""".stripMargin

  test("M1CandidateParser parses cards and deterministically verifies source grounding"):
    val parser = new M1CandidateParser()
    val res    = parser.parseCards(sampleLlmReply, sampleSource, maxCards = 3)
    assert(res.isRight, s"Parse failed: $res")
    val cards = res.toOption.get
    assertEquals(cards.size, 2)
    assertEquals(cards.head.groundedInSource, true)
    assertEquals(cards.head.warnings, Nil)
    assert(cards.head.sourceExcerpt.contains("Separating declarative YAML workflows"), s"Expected verbatim sourceExcerpt, got: ${cards.head.sourceExcerpt}")
    assertEquals(cards(1).groundedInSource, false)
    assert(cards(1).warnings.nonEmpty)

  test("Full E2E M1 curation workflow: external_manual -> parse -> interaction -> JSONL & SQLite ledger"):
    val tempData = Files.createTempDirectory("rf-scala-e2e-")
    val stubLlm = new LlmClient:
      override def generate(prompt: String, modelOverride: Option[String]): Either[String, String] = Right(sampleLlmReply)
      override def checkHealth(): Either[String, String]                                         = Right("stub")

    val app = ResearchFellowApp
      .bootstrap(projectRoot, specsDir, tempData, llmClientOverride = Some(stubLlm))
      .fold(err => fail(s"Bootstrap failed: $err"), identity)

    // 1. Register paper on shelf and start workflow in external_manual mode -> pauses with rendered Jinja prompt
    val shelfPaper = app.registerManualTextToPaperShelf("Scala Engine Paper", "paper", sampleSource)
    val started = app.engine.start(
      "m1_document_curation",
      Map(
        "paper_id"       -> ujson.Str(shelfPaper.paperId),
        "document_title" -> ujson.Str("Scala Engine Paper"),
        "source_kind"    -> ujson.Str("paper"),
        "source_text"    -> ujson.Str(sampleSource),
        "max_cards"      -> ujson.Num(3)
      ),
      modeOverride = Some(ExecutionMode.ExternalManual)
    ).fold(err => fail(err), identity)

    assertEquals(started.status, RunStatus.AwaitingExternalLlm)
    assert(started.pending.exists(_.obj("prompt").str.contains("Document title: Scala Engine Paper")))
    // Semantic memory must still be empty before approval
    assertEquals(app.cardStore.listActive(), Nil)

    // 2. Submit external LLM response -> parses deterministically, emits decision_request, pauses at interaction
    val afterLlm = app.engine
      .resumeWithExternalLlm(started.runId, sampleLlmReply)
      .fold(err => fail(err), identity)

    assertEquals(afterLlm.status, RunStatus.AwaitingInteraction)
    assertEquals(afterLlm.currentStepId, "review_curation_candidates")
    val candidates = read[List[CandidateCard]](afterLlm.context("candidates"))
    assertEquals(candidates.size, 2)
    assertEquals(app.cardStore.listActive(), Nil) // still unapproved!

    // 3. Approve card #1 and reject card #2 -> writes ONLY card #1 to knowledge_cards.jsonl & emits decision + knowledge_update
    val decisions = List(
      CardDecision(candidates.head.candidateId, "approve"),
      CardDecision(candidates(1).candidateId, "reject")
    )
    val completed = app.engine
      .resumeWithInteraction(started.runId, Map("card_decisions" -> writeJs(decisions)))
      .fold(err => fail(err), identity)

    assertEquals(completed.status, RunStatus.Completed)
    assertEquals(completed.context("summary_status").str, "approved=1, reinforced=0, conflict=0, held=0, rejected=1")

    val approvedCards = app.cardStore.listActive()
    assertEquals(approvedCards.size, 1)
    assertEquals(approvedCards.head.title, "선언적 YAML과 결정론 Scala 엔진 분리")
    assert(approvedCards.head.sourceExcerpt.contains("provenance traceability"))

    val ledgerTypes = app.ledger.listPhenomena().map(_.phenomenonType).toSet
    assertEquals(ledgerTypes, Set("decision_request", "decision", "knowledge_update"))

  test("KnowledgeCardStore tombstones logically delete cards and tolerate legacy tombstone lines without recordType"):
    val tempDir = Files.createTempDirectory("rf-tombstone-test-")
    val jsonl   = tempDir.resolve("knowledge_cards.jsonl")
    val store   = new KnowledgeCardStore(jsonl)

    val c1 = KnowledgeCard("kc-1", "Card 1", "Claim one here", List("ev1"), List("l1"), "cond", "lim", "Paper", "paper", "run-1", "dr-1", "2026-12-01T00:00:00Z")
    val c2 = KnowledgeCard("kc-2", "Card 2", "Claim two here", List("ev2"), List("l2"), "cond", "lim", "Paper", "paper", "run-1", "dr-1", "2026-12-01T00:00:00Z")
    store.appendApproved(List(c1, c2))

    // Normal tombstone (must serialize recordType explicitly)
    store.appendTombstone(CardTombstone.create("kc-1", "researcher_logical_delete", "2026-12-02T00:00:00Z"))
    assertEquals(store.listActive().map(_.cardId), List("kc-2"))

    // Simulate legacy tombstone line where uPickle omitted default recordType
    Files.writeString(
      jsonl,
      """{"cardId":"kc-2","reason":"researcher_logical_delete","deletedAt":"2026-12-02T00:01:00Z"}""" + "\n",
      java.nio.charset.StandardCharsets.UTF_8,
      java.nio.file.StandardOpenOption.APPEND
    )
    assertEquals(store.listActive(), Nil)
