package io.researchfellow.domain

import io.researchfellow.domain.curation.ResearchFellowApp
import io.researchfellow.domain.documents.{ExtractedDocument, InferredBibliographicMetadata}
import io.researchfellow.domain.literature.{CitationIdentifiers, CitationLookupService, ResolvedCitation}
import io.researchfellow.domain.model.{CandidateCard, CardDecision}
import io.researchfellow.engine.dsl.ExecutionMode
import io.researchfellow.engine.ledger.RunStatus
import io.researchfellow.engine.llm.LlmClient
import org.apache.pdfbox.pdmodel.{PDDocument, PDPage, PDPageContentStream}
import org.apache.pdfbox.pdmodel.font.{PDType1Font, Standard14Fonts}
import upickle.default.*

import java.io.ByteArrayOutputStream
import java.nio.file.{Files, Paths}

class CitationAndPaperBindingSpec extends munit.FunSuite:
  private val projectRoot = Paths.get(".").toAbsolutePath.normalize()
  private val specsDir    = projectRoot.resolve("specs")

  private def buildPdfWithDoi(): Array[Byte] =
    val doc  = new PDDocument()
    val page = new PDPage()
    doc.addPage(page)
    val font = new PDType1Font(Standard14Fonts.FontName.HELVETICA)
    val cs   = new PDPageContentStream(doc, page)
    try
      cs.beginText()
      cs.setFont(font, 11)
      cs.setLeading(14.5f)
      cs.newLineAtOffset(50, 740)
      for line <- List(
            "StateFlow: Enhancing LLM Task-Solving through State-Driven Workflows",
            "DOI: 10.48550/arXiv.2403.11322",
            "Abstract",
            "Modeling complex LLM tasks as explicit state machines improves verification and auditability."
          )
      do
        cs.showText(line)
        cs.newLine()
      cs.endText()
    finally cs.close()
    val out = new ByteArrayOutputStream()
    try
      doc.save(out)
      out.toByteArray
    finally doc.close()

  test("CitationIdentifiers extracts DOI/arXiv IDs and parses Crossref & arXiv payloads deterministically"):
    assertEquals(
      CitationIdentifiers.extractDoi("Published at DOI: 10.1145/3597503.3623316."),
      Some("10.1145/3597503.3623316")
    )
    assertEquals(
      CitationIdentifiers.extractArxivId("Preprint arXiv:2403.11322v2 [cs.AI]"),
      Some("2403.11322v2")
    )
    assert(CitationIdentifiers.titleSimilarity("StateFlow LLM Workflows", "StateFlow: LLM Workflows") >= 0.9)
    assert(CitationIdentifiers.titleSimilarity("StateFlow LLM Workflows", "Quantum Computing Hardware") < 0.2)

    val crossrefJson = ujson.read(
      """{
        |  "DOI": "10.1145/3597503.3623316",
        |  "title": ["Deterministic Research Workflows"],
        |  "author": [{"given": "Alice", "family": "Park"}, {"given": "Bob", "family": "Kim"}],
        |  "issued": {"date-parts": [[2025, 5, 1]]},
        |  "container-title": ["ICSE 2025"],
        |  "is-referenced-by-count": 42
        |}""".stripMargin
    ).obj
    val parsedCr = CitationIdentifiers.parseCrossrefWork(ujson.Obj.from(crossrefJson), "crossref_doi")
    assert(parsedCr.isDefined)
    assertEquals(parsedCr.get.authors, List("Alice Park", "Bob Kim"))
    assertEquals(parsedCr.get.publicationYear, "2025")
    assertEquals(parsedCr.get.venue, "ICSE 2025")
    assertEquals(parsedCr.get.citationCount, Some(42))

    val arxivAtom =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<feed xmlns="http://www.w3.org/2005/Atom">
        |  <entry>
        |    <title>StateFlow: Enhancing LLM Task-Solving</title>
        |    <published>2024-03-17T00:00:00Z</published>
        |    <author><name>Yiran Wu</name></author>
        |    <author><name>Qingyun Wu</name></author>
        |  </entry>
        |</feed>""".stripMargin
    val parsedArxiv = CitationIdentifiers.parseArxivAtom(arxivAtom, "2403.11322")
    assert(parsedArxiv.isDefined)
    assertEquals(parsedArxiv.get.sourceId, "arXiv:2403.11322")
    assertEquals(parsedArxiv.get.publicationYear, "2024")
    assertEquals(parsedArxiv.get.authors, List("Yiran Wu", "Qingyun Wu"))

  test("End-to-End Paper-First flow: PDF -> Citation lookup -> Paper Shelf -> M1 Curation -> Bound KnowledgeCard"):
    val tempData = Files.createTempDirectory("rf-paper-card-bind-")
    val stubLlm = new LlmClient:
      override def generate(prompt: String, modelOverride: Option[String]): Either[String, String] = Left("unused")
      override def checkHealth(): Either[String, String]                                         = Right("stub")

    val stubCitationLookup = new CitationLookupService:
      override def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation =
        val doi = CitationIdentifiers.extractDoi(doc.pages.head.text).getOrElse("")
        ResolvedCitation(
          title = "StateFlow: Enhancing LLM Task-Solving through State-Driven Workflows",
          authors = List("Yiran Wu", "Qingyun Wu"),
          publicationYear = "2024",
          venue = "COLM 2024",
          doi = doi,
          arxivId = "2403.11322",
          sourceId = s"DOI:$doi",
          abstractUrl = s"https://doi.org/$doi",
          pdfUrl = "https://arxiv.org/pdf/2403.11322",
          citationCount = Some(64),
          citationSource = "Crossref",
          lookupSource = "crossref_doi"
        )

    val app = ResearchFellowApp
      .bootstrap(
        projectRoot,
        specsDir,
        tempData,
        llmClientOverride = Some(stubLlm),
        citationLookupOverride = Some(stubCitationLookup)
      )
      .fold(err => fail(err), identity)

    // 1. PDF intake -> extracts PDF, resolves citation, creates Paper Shelf entry (zero cards yet!)
    val intake = app
      .intakeDocumentToPaperShelf("stateflow.pdf", buildPdfWithDoi(), shelfStatus = "core")
      .fold(err => fail(err), identity)

    assertEquals(intake.paper.venue, "COLM 2024")
    assertEquals(intake.paper.doi, "10.48550/arXiv.2403.11322")
    assertEquals(intake.paper.authors, List("Yiran Wu", "Qingyun Wu"))
    assertEquals(intake.paper.citationLookupSource, "crossref_doi")
    assertEquals(app.cardStore.listActive(), Nil)

    // 2. Start M1 Curation bound to the Paper Shelf entry
    val run = app
      .startCurationForPaper(intake.paper.paperId, maxCards = 3, modeOverride = Some(ExecutionMode.ExternalManual))
      .fold(err => fail(err), identity)
    assertEquals(run.status, RunStatus.AwaitingExternalLlm)

    val llmReply =
      """Title: 상태 머신 기반 LLM 태스크 모델링의 검증 가능성 향상
        |Claim: 복잡한 LLM 태스크를 명시적 상태 머신으로 모델링하면 검증 가능성과 감사 가능성이 높아진다.
        |Evidence: Modeling complex LLM tasks as explicit state machines improves verification and auditability.
        |Labels: state machine, llm workflow, verification
        |Conditions: 복잡한 LLM 태스크 실행 워크플로우
        |Limits: 원문에서 명시적 한계를 확인하지 못함""".stripMargin

    val pausedReview = app.engine.resumeWithExternalLlm(run.runId, llmReply).fold(err => fail(err), identity)
    assertEquals(pausedReview.status, RunStatus.AwaitingInteraction)

    val candidates = read[List[CandidateCard]](pausedReview.context("candidates"))
    assertEquals(candidates.size, 1)
    assertEquals(candidates.head.groundedInSource, true)

    val completed = app.engine
      .resumeWithInteraction(
        run.runId,
        Map("card_decisions" -> writeJs(List(CardDecision(candidates.head.candidateId, "approve"))))
      )
      .fold(err => fail(err), identity)

    assertEquals(completed.status, RunStatus.Completed)

    // 3. Verify the approved KnowledgeCard is strictly bound to the Paper Shelf entry & its Citation!
    val cards = app.cardStore.listActive()
    assertEquals(cards.size, 1)
    val card = cards.head
    assertEquals(card.paperId, intake.paper.paperId)
    assertEquals(card.citation.paperId, intake.paper.paperId)
    assertEquals(card.citation.venue, "COLM 2024")
    assertEquals(card.citation.doi, "10.48550/arXiv.2403.11322")
    assertEquals(card.citation.authors, List("Yiran Wu", "Qingyun Wu"))
    assertEquals(card.citation.documentId, intake.document.documentId)

  test("HTML paper link intake caches readable text, attaches arXiv URLs, extracts Abstract, and syncs BibTeX"):
    val tempData = Files.createTempDirectory("rf-html-intake-")
    val stubLlm = new LlmClient:
      override def generate(prompt: String, modelOverride: Option[String]): Either[String, String] = Left("unused")
      override def checkHealth(): Either[String, String]                                         = Right("stub")
    val stubCitation = new CitationLookupService:
      override def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation =
        ResolvedCitation(
          title = "The Scaffold Effect in Coding Agents",
          authors = List("Naman Vats", "Oleg Golev"),
          publicationYear = "2026",
          venue = "arXiv",
          doi = "",
          arxivId = "2607.22585",
          sourceId = "arXiv:2607.22585",
          abstractUrl = "https://arxiv.org/abs/2607.22585",
          pdfUrl = "https://arxiv.org/pdf/2607.22585",
          citationCount = Some(19),
          citationSource = "OpenAlex",
          lookupSource = "arxiv_id"
        )

    val app = ResearchFellowApp
      .bootstrap(
        projectRoot,
        specsDir,
        tempData,
        llmClientOverride = Some(stubLlm),
        citationLookupOverride = Some(stubCitation),
        autoDownloadPdfs = false
      )
      .fold(err => fail(err), identity)

    val readableHtmlBody =
      """Abstract
        |Coding agent leaderboards rank models while treating the surrounding harness as an unspecified constant.
        |Across 300 controlled runs, harness choice causes up to 40x token variance.
        |
        |1. Introduction
        |Agent harnesses determine tools, context management, and stopping criteria.""".stripMargin

    val intake = app
      .intakeHtmlContentToPaperShelf(
        sourceUrl = "https://arxiv.org/html/2607.22585v1",
        htmlTitle = "The Scaffold Effect in Coding Agents",
        readableText = readableHtmlBody,
        shelfStatus = "core"
      )
      .fold(err => fail(err), identity)

    assertEquals(intake.paper.fullTextUrl, "https://arxiv.org/html/2607.22585v1")
    assertEquals(intake.paper.intakeSource, "html_url")
    assertEquals(intake.paper.shelfStatus, "core")
    assertEquals(intake.paper.abstractOrSummary, "")
    assert(intake.paper.extractedDocumentId.isDefined)
    assert(intake.paper.originalAbstract.contains("40x token variance"))
    assert(Files.isRegularFile(app.bibFilePath))

    // Proceed immediately into external LLM paper summary workflow (m1_paper_summary)
    val sumRun = app
      .startPaperResummary(intake.paper.paperId, modeOverride = Some(ExecutionMode.ExternalManual))
      .fold(err => fail(err), identity)
    assertEquals(sumRun.status, RunStatus.AwaitingExternalLlm)
    val promptText = sumRun.pending.get.obj("prompt").str
    assert(promptText.contains("40x token variance"), "Rendered m1_paper_summary prompt should include cached HTML full text")

    val summaryJson =
      """{
        |  "overview": "코딩 에이전트 평가에서 하네스 선택이 토큰 비용과 실패 패턴을 지배함을 실증.",
        |  "background": ["하네스 정의: 도구·컨텍스트·종료 조건을 제어하는 외부 스캐폴드"],
        |  "methodology": ["벤치마크: Terminal-Bench Pro 50개 태스크 통제 교차 실험"],
        |  "key_findings": ["토큰 비용: 동일 모델에서 하네스별 최대 40배 차이"],
        |  "conclusions": ["평가 단위 전환: 하네스-모델 쌍 기준 평가 권고"],
        |  "quick_take": ["하네스 선택이 토큰 비용 최대 40배 격차 유발", "실패 지문은 모델보다 하네스에 종속"],
        |  "caution": "50개 태스크 하위 집합 기준 실험",
        |  "labels": ["Coding Agent", "agent_harness", "coding agent", "Evaluation", "Token Efficiency", "Benchmark", "Failure Analysis", "LLM", "Extra Label 8"]
        |}""".stripMargin

    val completedSum = app.engine.resumeWithExternalLlm(sumRun.runId, summaryJson).fold(err => fail(err), identity)
    assertEquals(completedSum.status, RunStatus.Completed)

    val updated = app.stateStore.getPreservedPaper(intake.paper.paperId).get
    assert(updated.abstractOrSummary.contains("최대 40배 차이"))
    assert(updated.quickTake.contains("하네스 선택이 토큰 비용 최대 40배 격차 유발"))
    assertEquals(
      updated.labels,
      List("coding agent", "agent harness", "evaluation", "token efficiency", "benchmark", "failure analysis", "llm")
    )
    assertEquals(updated.labels.size, 7)
    val bibContent = Files.readString(app.bibFilePath)
    assert(bibContent.contains("abstract = {"))
    assert(bibContent.contains("annote = {"))
    assert(bibContent.contains("최대 40배 차이"))
    assert(bibContent.contains("keywords = {coding agent, agent harness"))
