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
