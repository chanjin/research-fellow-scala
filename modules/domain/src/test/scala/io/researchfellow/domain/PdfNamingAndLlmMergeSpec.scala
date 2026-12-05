package io.researchfellow.domain

import io.researchfellow.domain.curation.ResearchFellowApp
import io.researchfellow.domain.documents.{ExtractedDocument, InferredBibliographicMetadata, PdfFileNamer}
import io.researchfellow.domain.literature.{CitationLookupService, ResolvedCitation}
import io.researchfellow.domain.model.{LiteratureDiscoveryResult, PreservedPaper}
import io.researchfellow.engine.dsl.ExecutionMode
import io.researchfellow.engine.ledger.RunStatus
import io.researchfellow.engine.llm.LlmClient
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Paths}

class PdfNamingAndLlmMergeSpec extends munit.FunSuite:
  private val projectRoot = Paths.get(".").toAbsolutePath.normalize()
  private val specsDir    = projectRoot.resolve("specs")

  private def stubPaper(
      id: String,
      year: String,
      authors: List[String],
      title: String
  ): PreservedPaper =
    PreservedPaper(
      paperId = id,
      rqId = "",
      intentId = "",
      title = title,
      authors = authors,
      publicationYear = year,
      sourceId = id,
      abstractUrl = "",
      fullTextUrl = "",
      pdfUrl = "",
      landingUrl = "",
      abstractOrSummary = "",
      citationCount = None,
      citationSource = "",
      relevanceScore = 90,
      quickTake = "",
      whyRelevant = "",
      caution = "",
      preservedAt = "2026-12-04T00:00:00Z"
    )

  test("PdfFileNamer formats 연도_제1저자_핵심제목요약.pdf within 50 chars and deduplicates archives"):
    val enPaper = stubPaper(
      id = "paper-a1b2c3",
      year = "2026",
      authors = List("Naman Vats", "Oleg Golev"),
      title = "The Scaffold Effect in Coding Agents: Harness Choice as a Hidden Variable in Coding-Agent Evaluation"
    )
    val enName = PdfFileNamer.fileNameFor(enPaper)
    assert(enName.length <= 50, s"Expected <= 50 chars, got ${enName.length}: $enName")
    assert(enName.startsWith("2026_Vats_"), s"Unexpected prefix: $enName")
    assert(enName.endsWith(".pdf"))

    val koPaper = stubPaper(
      id = "paper-k99887",
      year = "2025",
      authors = List("박찬진", "홍길동"),
      title = "코딩 에이전트 평가에서 하네스 선택이 토큰 비용과 실패 지문에 미치는 실증적 영향 연구"
    )
    val koName = PdfFileNamer.fileNameFor(koPaper)
    assert(koName.length <= 50, s"Expected <= 50 chars, got ${koName.length}: $koName")
    assert(koName.startsWith("2025_박찬진_"), s"Unexpected Korean prefix: $koName")
    assert(koName.endsWith(".pdf"))

    // Deduplication: archiving same bytes twice + migrating legacy `<paperId>.pdf` leaves exactly 1 file
    val tempPdfDir = Files.createTempDirectory("rf-pdf-dedup-")
    val pdfBytes   = "%PDF-1.4\n%fake-pdf-body-for-vats-2026\n".getBytes(StandardCharsets.UTF_8)

    val legacyFile = tempPdfDir.resolve(s"${enPaper.paperId}.pdf")
    Files.write(legacyFile, pdfBytes)

    val firstPath = PdfFileNamer.archiveUniquePdf(tempPdfDir, enPaper.copy(localPdfPath = legacyFile.toString), pdfBytes)
    assertEquals(firstPath.getFileName.toString, enName)
    assert(!Files.exists(legacyFile), "Legacy <paperId>.pdf should be moved in-place, not duplicated")

    val secondPath = PdfFileNamer.archiveUniquePdf(tempPdfDir, enPaper.copy(localPdfPath = firstPath.toString), pdfBytes)
    assertEquals(secondPath, firstPath)

    val allFiles = Files.list(tempPdfDir).toList
    assertEquals(allFiles.size, 1, s"Expected exactly 1 PDF file without duplicates, found: $allFiles")

    // Distinct paper with same name collision gets disambiguated and stays <= 50 chars
    val otherPaper = enPaper.copy(paperId = "paper-z9y8x7")
    val otherBytes = "%PDF-1.4\n%different-paper-bytes\n".getBytes(StandardCharsets.UTF_8)
    val otherPath  = PdfFileNamer.archiveUniquePdf(tempPdfDir, otherPaper, otherBytes)
    assert(otherPath != firstPath)
    assert(otherPath.getFileName.toString.length <= 50)
    assertEquals(Files.list(tempPdfDir).toList.size, 2)

  test("Multi-LLM literature response merge deduplicates overlapping papers, merges labels, and preserves cleanly"):
    val tempData = Files.createTempDirectory("rf-multi-llm-merge-")
    val stubLlm = new LlmClient:
      override def generate(prompt: String, modelOverride: Option[String]): Either[String, String] = Left("unused")
      override def checkHealth(): Either[String, String]                                         = Right("stub")
    val stubCitation = new CitationLookupService:
      override def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation =
        ResolvedCitation(
          title = inferred.title,
          authors = Nil,
          publicationYear = "",
          venue = "",
          doi = "",
          arxivId = "",
          sourceId = "",
          abstractUrl = "",
          pdfUrl = "",
          citationCount = None,
          citationSource = "",
          lookupSource = "stub"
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

    // 1. Create Research Question & Curation Intent
    val rqRun = app.engine
      .start(
        "m2_research_question_intake",
        Map(
          "question_title"      -> ujson.Str("Coding Agent Harness Evaluation"),
          "research_question"   -> ujson.Str("How does agent harness choice affect cost and reliability?"),
          "exploration_context" -> ujson.Str("Focus on coding agents and evaluation benchmarks.")
        )
      )
      .fold(err => fail(err), identity)
    val intentId = rqRun.context("intent_id").str

    // 2. Start discovery & feed LLM #1 (Claude) JSON response
    val discRun = app
      .startLiteratureDiscoveryForIntent(intentId, targetPaperCount = 8, modeOverride = Some(ExecutionMode.ExternalManual))
      .fold(err => fail(err), identity)
    assertEquals(discRun.status, RunStatus.AwaitingExternalLlm)

    val llm1Json =
      """{
        |  "search_summary": "Claude 탐색 결과",
        |  "papers": [
        |    {
        |      "title": "The Scaffold Effect in Coding Agents",
        |      "authors": ["Naman Vats", "Oleg Golev"],
        |      "publication_year": "2026",
        |      "source_id": "arXiv:2607.22585",
        |      "abstract_url": "https://arxiv.org/abs/2607.22585",
        |      "full_text_url": "https://arxiv.org/pdf/2607.22585",
        |      "pdf_url": "https://arxiv.org/pdf/2607.22585",
        |      "abstract_or_summary": "짧은 요약",
        |      "citation_count": 15,
        |      "citation_source": "OpenAlex",
        |      "relevance_score": 88,
        |      "quick_take": ["하네스 선택이 토큰 비용을 지배"],
        |      "why_relevant": "하네스 비교 실험",
        |      "caution": "50개 태스크 기준",
        |      "labels": ["coding agent", "agent harness"]
        |    },
        |    {
        |      "title": "SWE-agent: Agent-Computer Interfaces Enable Automated Software Engineering",
        |      "authors": ["John Yang"],
        |      "publication_year": "2024",
        |      "source_id": "arXiv:2405.15793",
        |      "abstract_url": "https://arxiv.org/abs/2405.15793",
        |      "full_text_url": "https://arxiv.org/html/2405.15793v1",
        |      "abstract_or_summary": "ACI 설계가 코딩 에이전트 성능에 미치는 영향",
        |      "citation_count": 320,
        |      "citation_source": "Semantic Scholar",
        |      "relevance_score": 92,
        |      "quick_take": ["ACI 설계의 중요성"],
        |      "why_relevant": "인터페이스 설계 기준선",
        |      "caution": "SWE-bench 중심",
        |      "labels": ["aci", "swe-bench"]
        |    }
        |  ]
        |}""".stripMargin

    val paused1 = app.engine.resumeWithExternalLlm(discRun.runId, llm1Json).fold(err => fail(err), identity)
    assertEquals(paused1.status, RunStatus.AwaitingInteraction)
    assert(app.renderDiscoveryPromptForRun(paused1).exists(_.contains("Coding Agent Harness Evaluation")))

    // 3. Merge LLM #2 (Gemini) JSON response with 1 overlapping arXiv paper (richer HTML URL + higher citations + extra labels) + 1 new paper
    val llm2Json =
      """{
        |  "search_summary": "Gemini 추가 탐색 결과",
        |  "papers": [
        |    {
        |      "title": "The Scaffold Effect in Coding Agents: Harness Choice as a Hidden Variable",
        |      "authors": ["Naman Vats", "Oleg Golev"],
        |      "publication_year": "2026",
        |      "source_id": "arXiv:2607.22585v1",
        |      "abstract_url": "https://arxiv.org/abs/2607.22585",
        |      "full_text_url": "https://arxiv.org/html/2607.22585v1",
        |      "pdf_url": "https://arxiv.org/pdf/2607.22585",
        |      "abstract_or_summary": "훨씬 더 풍부하고 상세한 한국어 개조식 요약 본문으로 토큰 40배 격차와 실패 지문을 설명",
        |      "original_abstract": "Coding agent leaderboards rank models while treating the surrounding harness as an unspecified constant.",
        |      "citation_count": 19,
        |      "citation_source": "OpenAlex",
        |      "relevance_score": 96,
        |      "quick_take": ["하네스 선택이 토큰 비용을 지배", "실패 지문은 하네스에 종속"],
        |      "why_relevant": "하네스-모델 쌍 평가 필요성 실증",
        |      "caution": "터미널 벤치마크 중심",
        |      "labels": ["Agent Harness", "Evaluation", "Token Efficiency", "Failure Analysis"]
        |    },
        |    {
        |      "title": "OpenHands: An Open Platform for AI Software Developers",
        |      "authors": ["Xingyao Wang"],
        |      "publication_year": "2024",
        |      "source_id": "arXiv:2407.16741",
        |      "abstract_url": "https://arxiv.org/abs/2407.16741",
        |      "full_text_url": "https://arxiv.org/html/2407.16741v1",
        |      "abstract_or_summary": "오픈소스 에이전트 하네스 플랫폼 설계",
        |      "citation_count": 180,
        |      "citation_source": "OpenAlex",
        |      "relevance_score": 85,
        |      "quick_take": ["오픈소스 코딩 에이전트 플랫폼"],
        |      "why_relevant": "비교 대상 하네스 아키텍처",
        |      "caution": "",
        |      "labels": ["openhands", "agent platform"]
        |    }
        |  ]
        |}""".stripMargin

    val (mergedRun, stats) = app
      .mergeExternalLiteratureResponse(discRun.runId, llm2Json, sourceLabel = "Gemini")
      .fold(err => fail(err), identity)

    assertEquals(stats.addedCount, 1)
    assertEquals(stats.mergedDuplicateCount, 1)
    assertEquals(stats.totalCandidateCount, 3)

    val mergedDisc = read[LiteratureDiscoveryResult](mergedRun.context("discovery_result"))
    assertEquals(mergedDisc.papers.size, 3)
    // Multi-LLM consensus paper floats to top!
    val top = mergedDisc.papers.head
    assertEquals(top.foundByCount, 2)
    assertEquals(top.fullTextUrl, "https://arxiv.org/html/2607.22585v1")
    assertEquals(top.citationCount, Some(19))
    assert(top.abstractOrSummary.contains("토큰 40배 격차"))
    assert(top.labels.contains("coding agent"))
    assert(top.labels.contains("token efficiency"))

    // 4. Preserve all 3 candidates -> verify labels & zero duplicates on Paper Shelf
    val completed = app.engine
      .resumeWithInteraction(
        discRun.runId,
        Map("selected_candidate_ids" -> writeJs(mergedDisc.papers.map(_.candidateId)))
      )
      .fold(err => fail(err), identity)
    assertEquals(completed.status, RunStatus.Completed)

    val shelfPapers = app.stateStore.listPreservedPapers(50)
    assertEquals(shelfPapers.size, 3)
    val scaffoldPaper = shelfPapers.find(_.sourceId.contains("2607.22585")).get
    assert(scaffoldPaper.labels.contains("agent harness"))
    assert(scaffoldPaper.labels.contains("token efficiency"))
