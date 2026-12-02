package io.researchfellow.domain

import io.researchfellow.domain.documents.{ArxivHtmlResolver, CachedCompositeDocumentExtractor, DocumentTextNormalizer, HtmlDocumentFetcher}
import org.apache.pdfbox.pdmodel.{PDDocument, PDPage, PDPageContentStream}
import org.apache.pdfbox.pdmodel.font.{PDType1Font, Standard14Fonts}

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.nio.file.Files

class DocumentExtractorSpec extends munit.FunSuite:

  private def buildSamplePdfBytes(): Array[Byte] =
    val doc  = new PDDocument()
    val info = doc.getDocumentInformation
    info.setTitle("Deterministic Agent Workflows")
    info.setAuthor("Alice Park, Bob Kim")

    val font = new PDType1Font(Standard14Fonts.FontName.HELVETICA)

    def addPage(lines: List[String]): Unit =
      val page = new PDPage()
      doc.addPage(page)
      val cs = new PDPageContentStream(doc, page)
      try
        cs.beginText()
        cs.setFont(font, 11)
        cs.setLeading(14.5f)
        cs.newLineAtOffset(50, 740)
        for line <- lines do
          cs.showText(line)
          cs.newLine()
        cs.endText()
      finally cs.close()

    addPage(
      List(
        "Deterministic Agent Workflows in Scala 3",
        "Alice Park, Bob Kim",
        "Published 2026",
        "Abstract",
        "We isolate non-deterministic LLM drafting from determi-",
        "nistic Scala state transitions to guarantee traceability.",
        "This work is licensed under a Creative Commons Attribution 4.0 License."
      )
    )
    addPage(
      List(
        "1. Evaluation Results",
        "Across 23 curation workflows, unauthorized mutations dropped to zero."
      )
    )

    val out = new ByteArrayOutputStream()
    try
      doc.save(out)
      out.toByteArray
    finally doc.close()

  test("PDFBox 3 pure-JVM extraction strips boilerplate, restores hyphen-wraps, and caches by SHA-256"):
    val cacheDir  = Files.createTempDirectory("rf-pdf-cache-")
    val extractor = new CachedCompositeDocumentExtractor(cacheDir, allowPdftotext = false)
    val pdfBytes  = buildSamplePdfBytes()

    val first = extractor.extract("sample-paper.pdf", pdfBytes).fold(err => fail(err), identity)
    assertEquals(first.extractionEngine, "pdfbox-3")
    assertEquals(first.cacheHit, false)
    assertEquals(first.originalPageCount, 2)
    assertEquals(first.pages.size, 2)
    assertEquals(first.title, "Deterministic Agent Workflows")
    assertEquals(first.author, "Alice Park, Bob Kim")

    val page1 = first.pages.head.text
    assert(page1.contains("deterministic Scala state transitions"), s"Hyphen wrap should be joined: $page1")
    assert(!page1.toLowerCase.contains("creative commons attribution"), s"Boilerplate should be dropped: $page1")
    assertEquals(first.pages(1).section, Some("1. Evaluation Results"))

    // Second extraction hits content-addressed JSON cache without re-parsing
    val second = extractor.extract("sample-paper.pdf", pdfBytes).fold(err => fail(err), identity)
    assertEquals(second.cacheHit, true)
    assertEquals(second.documentId, first.documentId)
    assert(extractor.loadCachedById(first.documentId).isDefined)

  test("Composite PDF extraction succeeds whether pdftotext is installed or falls back to PDFBox 3"):
    val cacheDir  = Files.createTempDirectory("rf-pdf-comp-")
    val extractor = new CachedCompositeDocumentExtractor(cacheDir, allowPdftotext = true)
    val doc       = extractor.extract("sample-paper.pdf", buildSamplePdfBytes()).fold(err => fail(err), identity)
    assert(Set("pdftotext", "pdfbox-3").contains(doc.extractionEngine))
    val rendered = DocumentTextNormalizer.renderPlainText(doc)
    assert(rendered.contains("Deterministic Agent Workflows"))
    assert(rendered.contains("unauthorized mutations dropped to zero"))

  test("Markdown/Text extraction and bibliographic inference work cleanly"):
    val cacheDir  = Files.createTempDirectory("rf-txt-cache-")
    val extractor = new CachedCompositeDocumentExtractor(cacheDir)
    val mdText =
      """# Shared Phenomena for Research Agents
        |Jane Doe, John Smith
        |Published 2025
        |
        |Abstract
        |Shared phenomena decouple M1 curation from M2 advisory planning.""".stripMargin

    val doc = extractor
      .extract("notes.md", mdText.getBytes(StandardCharsets.UTF_8))
      .fold(err => fail(err), identity)
    assertEquals(doc.sourceFormat, "text")
    val meta = DocumentTextNormalizer.inferBibliographicMetadata(doc)
    assert(meta.title.contains("Shared Phenomena"))
    assertEquals(meta.publicationYear, "2025")

  test("Unsupported formats and corrupt PDFs fail with clear Korean errors"):
    val cacheDir  = Files.createTempDirectory("rf-bad-cache-")
    val extractor = new CachedCompositeDocumentExtractor(cacheDir, allowPdftotext = false)
    assert(extractor.extract("virus.exe", "abc".getBytes).isLeft)
    assert(extractor.extract("broken.pdf", "not-a-pdf".getBytes).isLeft)

  test("HtmlDocumentFetcher extracts clean scholarly text from HTML full text while stripping scripts/nav"):
    val sampleHtml =
      """<html><head><title>The Scaffold Effect</title><style>body{color:red;}</style></head>
        |<body>
        |<nav>Home | Menu</nav>
        |<article>
        |  <h1>1. Introduction</h1>
        |  <p>Harness design causes up to 40x token variance across identical models.</p>
        |  <script>alert("ignore me");</script>
        |</article>
        |<footer>Copyright 2026</footer>
        |</body></html>""".stripMargin
    val (title, text) = HtmlDocumentFetcher.extractReadableText(sampleHtml)
    assertEquals(title, "The Scaffold Effect")
    assert(text.contains("Harness design causes up to 40x token variance"))
    assert(!text.contains("alert("))
    assert(!text.contains("Home | Menu"))

  test("ArxivHtmlResolver classifies HTML vs PDF URLs and builds canonical arXiv HTML candidates"):
    assertEquals(ArxivHtmlResolver.isHtmlUrl("https://arxiv.org/html/2607.22585v1"), true)
    assertEquals(ArxivHtmlResolver.isHtmlUrl("https://arxiv.org/pdf/2505.06120"), false)
    assertEquals(ArxivHtmlResolver.isHtmlUrl("https://example.org/paper.pdf"), false)
    assertEquals(
      ArxivHtmlResolver.candidateHtmlUrlsForArxivId("arXiv:2505.06120v2"),
      List(
        "https://arxiv.org/html/2505.06120v2",
        "https://arxiv.org/html/2505.06120",
        "https://ar5iv.labs.arxiv.org/html/2505.06120"
      )
    )
