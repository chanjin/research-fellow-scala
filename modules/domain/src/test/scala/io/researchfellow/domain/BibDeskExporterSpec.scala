package io.researchfellow.domain

import io.researchfellow.domain.documents.DocumentTextNormalizer
import io.researchfellow.domain.literature.{BibDeskExporter, CitationIdentifiers}
import io.researchfellow.domain.model.{PaperQuestionLink, PreservedPaper}

import java.nio.file.Files

class BibDeskExporterSpec extends munit.FunSuite:

  test("DocumentTextNormalizer extracts original Abstract section cleanly up to Introduction"):
    val sampleDocText =
      """The Scaffold Effect in Coding Agents
        |Naman Vats, Oleg Golev
        |
        |Abstract
        |Public coding-agent leaderboards rank models by pass rate while leaving the surrounding agent harness
        |unspecified. Across 300 controlled runs, we show harness choice creates up to 40x token variance.
        |
        |1. Introduction
        |Recent coding agents rely on shell execution loops.""".stripMargin

    val extracted = DocumentTextNormalizer.extractAbstractFromText(sampleDocText)
    assert(extracted.isDefined, "Expected original Abstract to be extracted")
    assert(extracted.get.contains("Public coding-agent leaderboards rank models"))
    assert(extracted.get.contains("40x token variance"))
    assert(!extracted.get.contains("Recent coding agents rely on shell"))

  test("CitationIdentifiers.parseArxivAtom preserves original arXiv <summary> as originalAbstract"):
    val atomXml =
      """<?xml version="1.0" encoding="UTF-8"?>
        |<feed xmlns="http://www.w3.org/2005/Atom">
        |  <entry>
        |    <title>The Scaffold Effect in Coding Agents</title>
        |    <summary>We isolate the effect of agent harnesses across 300 controlled evaluations.</summary>
        |    <published>2026-07-15T00:00:00Z</published>
        |    <author><name>Naman Vats</name></author>
        |    <author><name>Oleg Golev</name></author>
        |  </entry>
        |</feed>""".stripMargin

    val parsed = CitationIdentifiers.parseArxivAtom(atomXml, "2607.22585")
    assert(parsed.isDefined)
    assertEquals(parsed.get.originalAbstract, "We isolate the effect of agent harnesses across 300 controlled evaluations.")

  test("BibDeskExporter maps originalAbstract -> abstract, summary -> annote, and local PDF -> Local-Url"):
    val tmpPdf = Files.createTempFile("rf-bibdesk-test-", ".pdf")
    try
      Files.write(tmpPdf, "%PDF-1.4\n".getBytes)
      val p1 = PreservedPaper(
        paperId = "paper-abc123",
        rqId = "rq-1",
        intentId = "ci-1",
        title = "The Scaffold Effect in Coding Agents",
        authors = List("Naman Vats", "Oleg Golev"),
        publicationYear = "2026",
        sourceId = "arXiv:2607.22585",
        abstractUrl = "https://arxiv.org/abs/2607.22585",
        fullTextUrl = "https://arxiv.org/html/2607.22585v1",
        pdfUrl = "https://arxiv.org/pdf/2607.22585",
        landingUrl = "https://arxiv.org/abs/2607.22585",
        abstractOrSummary = "[핵심 발견]\n• 동일 모델에서도 하네스에 따라 토큰 비용 최대 40배 격차",
        citationCount = Some(19),
        citationSource = "OpenAlex",
        relevanceScore = 98,
        quickTake = "하네스가 비용과 실패 패턴을 지배\n평가 단위를 하네스-모델 쌍으로 전환",
        whyRelevant = "하네스 엔지니어링의 핵심 정량 근거",
        caution = "코딩 과제 50개 중심",
        preservedAt = "2026-12-03T00:00:00Z",
        venue = "ICML 2026 DL4C Workshop",
        citationCheckedAt = "26.12",
        questionLinks = List(
          PaperQuestionLink("rq-1", "하네스 비용 분석", "ci-1", "토큰 40배 격차 직접 근거", 98, "2026-12-03T00:00:00Z")
        ),
        localPdfPath = tmpPdf.toAbsolutePath.toString,
        originalAbstract = "We show that harness choice dominates token cost and failure fingerprints."
      )

      val bib = BibDeskExporter.renderBibFileContent(List(p1), Map("rq-1" -> "하네스 비용 분석"))
      assert(bib.contains("@inproceedings{vats2026scaffold,"), s"Expected citekey & entry type, got:\n$bib")
      assert(bib.contains("author = {Naman Vats and Oleg Golev}"))
      assert(bib.contains("eprint = {2607.22585}"))
      assert(bib.contains("archiveprefix = {arXiv}"))
      assert(bib.contains("abstract = {We show that harness choice dominates token cost and failure fingerprints.}"))
      assert(bib.contains("annote = {[Quick Take]"))
      assert(bib.contains("동일 모델에서도 하네스에 따라 토큰 비용 최대 40배 격차"))
      assert(bib.contains("Local-Url = {file://"))
      assert(bib.contains("Bdsk-Url-1 = {https://arxiv.org/html/2607.22585v1}"))
      assert(bib.contains("keywords = {하네스 비용 분석}"))
    finally
      Files.deleteIfExists(tmpPdf)
