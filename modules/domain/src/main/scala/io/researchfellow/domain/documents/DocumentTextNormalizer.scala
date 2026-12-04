package io.researchfellow.domain.documents

import java.nio.file.Paths
import java.util.regex.Pattern

object DocumentTextNormalizer:
  private val BoilerplatePatterns: List[Pattern] = List(
    Pattern.compile("""^this work is licensed under a creative commons attribution""", Pattern.CASE_INSENSITIVE),
    Pattern.compile("""^for more information,? see https?://creativecommons\.org/licenses/""", Pattern.CASE_INSENSITIVE),
    Pattern.compile("""^https?://creativecommons\.org/licenses/""", Pattern.CASE_INSENSITIVE),
    Pattern.compile(
      """^(?:january|february|march|april|may|june|july|august|september|october|november|december)(?:/(?:january|february|march|april|may|june|july|august|september|october|november|december))?\s+\d{4}\s*\|\s*ieee software\s+\d+\s*$""",
      Pattern.CASE_INSENSITIVE
    )
  )

  private val LeadingMetaNoise =
    Pattern.compile("""^(?:arxiv|doi:|https?://|copyright|©)""", Pattern.CASE_INSENSITIVE)
  private val AffiliationNoise =
    Pattern.compile("""\b(?:university|department|institute|school)\b""", Pattern.CASE_INSENSITIVE)
  private val AuthorStopNoise =
    Pattern.compile("""\b(?:university|department|institute|school|published|received|accepted)\b|@""", Pattern.CASE_INSENSITIVE)
  private val AuthorNamePattern =
    Pattern.compile("""^[A-Z][A-Za-z.'-]+(?:\s+[A-Z][A-Za-z.'-]+){1,3}$""")
  private val SectionNumberPattern =
    Pattern.compile("""^(?:\d+(?:\.\d+)*|[IVXLC]+)[.)]?\s+""")

  /** Drop known PDF page furniture line-by-line before joining wrapped lines. */
  def removeExtractionBoilerplate(text: String): String =
    val normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    val kept = normalized.split("\n", -1).filter { rawLine =>
      val line = rawLine.trim
      line.nonEmpty && !BoilerplatePatterns.exists(_.matcher(line).find())
    }
    kept.mkString("\n")

  /** Restore hyphen-wrapped words while preserving paragraph boundaries. */
  def normalizePdfText(text: String): String =
    var out = text.replace("\r\n", "\n").replace("\r", "\n").replace("\u00ad", "")
    out = out.replaceAll("""(?<=[A-Za-z])[-‐‑‒–]\s*\n\s*(?=[a-z])""", "")
    out = out.replaceAll("""(?<=\w)\s*\n\s*-\s*\n?\s*(?=\w)""", "")
    out = out.replaceAll("""(?<!\n)\n(?!\n)""", " ")
    out = out.replaceAll("""[ \t]+""", " ")
    out = out.replaceAll(""" ?\n\s*\n+ ?""", "\n\n")
    out.trim

  def detectSectionHeading(text: String): Option[String] =
    text.linesIterator.take(12).collectFirst {
      case rawLine if {
            val line = rawLine.trim.dropWhile(_ == '#').trim
            line.nonEmpty && line.length <= 140 && (
              rawLine.trim.startsWith("#") ||
                SectionNumberPattern.matcher(line).find() ||
                (line == line.toUpperCase && line.exists(_.isLetter) && line.split("""\s+""").length <= 16)
            )
          } =>
        rawLine.trim.dropWhile(_ == '#').trim
    }

  def renderPlainText(doc: ExtractedDocument): String =
    val header = scala.collection.mutable.ListBuffer(
      s"# ${doc.title}",
      s"Source: ${doc.fileName}",
      s"Format: ${doc.sourceFormat}",
      s"Engine: ${doc.extractionEngine}",
      s"Extraction note: ${doc.extractionNote}"
    )
    if doc.author.nonEmpty then header += s"Author: ${doc.author}"

    val body = doc.pages.zipWithIndex.map { case (page, idx) =>
      val secSuffix = page.section.map(s => s" · $s").getOrElse("")
      val segmentBody =
        if page.blocks.nonEmpty then page.blocks.map(b => s"[block ${b.blockId}]\n${b.text}\n").mkString
        else page.text
      s"\n\n===== Extracted segment ${idx + 1}$secSuffix =====\n$segmentBody"
    }.mkString

    header.mkString("\n") + body + "\n"

  def inferBibliographicMetadata(doc: ExtractedDocument): InferredBibliographicMetadata =
    val opening        = doc.pages.take(2).map(_.text).mkString("\n").take(8000)
    val beforeAbstract = opening.split("""(?im)^\s*(?:abstract|요약)\b""", 2).headOption.getOrElse(opening)
    val lines = beforeAbstract.linesIterator
      .map(_.trim.replaceAll("""\s+""", " "))
      .filter(l => l.nonEmpty && !LeadingMetaNoise.matcher(l).find())
      .toList

    var title      = ""
    var titleIndex = -1
    var idx        = 0
    while idx < math.min(lines.size, 12) && title.isEmpty do
      val line = lines(idx)
      if line.length >= 12 && line.length <= 240 && !line.contains("@") && !AffiliationNoise.matcher(line).find() then
        title = line
        titleIndex = idx
        if idx + 1 < lines.size then
          val nextLine = lines(idx + 1)
          if nextLine.length >= 8 && nextLine.length <= 140 && !nextLine.contains(",") && !nextLine.exists(c => c == '@' || c.isDigit) then
            title = s"$title $nextLine"
            titleIndex += 1
      idx += 1

    if title.isEmpty then
      title = if doc.title.nonEmpty then doc.title else stemName(doc.fileName)

    val authors = scala.collection.mutable.ListBuffer.empty[String]
    if titleIndex >= 0 then
      val candidateLines = lines.slice(titleIndex + 1, titleIndex + 3)
      var stop           = false
      for authorLine <- candidateLines if !stop do
        if AuthorStopNoise.matcher(authorLine).find() then stop = true
        else
          val blob = authorLine.replaceAll("""(?i)\b(?:and|&|및)\b""", ",")
          var foundOnLine = 0
          for raw <- blob.split("""\s*,\s*|\s{2,}""") do
            val cleaned = raw.replaceAll("""[\d*†‡§]+""", "").trim.stripPrefix(",").stripSuffix(",").stripSuffix(";").trim
            if AuthorNamePattern.matcher(cleaned).matches() then
              authors += cleaned
              foundOnLine += 1
          if foundOnLine == 0 then stop = true

    if authors.isEmpty && doc.author.nonEmpty && !Set("researcher", "unknown").contains(doc.author.toLowerCase) then
      authors ++= doc.author.split("""[,;]""").map(_.trim).filter(_.nonEmpty)

    val datedContext = lines.take(20).mkString("\n")
    val contextualYear = """(?i)(?:published|accepted|received|copyright|©)\D{0,18}((?:19|20)\d{2})""".r
      .findFirstMatchIn(datedContext)
      .map(_.group(1))
    val anyYear = """\b((?:19|20)\d{2})\b""".r.findFirstMatchIn(datedContext).map(_.group(1))
    val year    = contextualYear.orElse(anyYear).getOrElse("")

    InferredBibliographicMetadata(title = title, authors = authors.toList.distinct, publicationYear = year)

  /**
   * Deterministically extract the original Abstract section from the opening pages of a PDF/HTML document.
   */
  def extractAbstractFromDocument(doc: ExtractedDocument): Option[String] =
    val opening = doc.pages.take(2).map(_.text).mkString("\n\n").take(12000)
    extractAbstractFromText(opening)

  def extractAbstractFromText(text: String): Option[String] =
    val normalized = text.replace("\r\n", "\n").replace("\r", "\n")
    val startMatcher = Pattern
      .compile("""(?im)(?:^|\n|\s{2,})(?:#{1,3}\s*)?abstract\s*[:.\-—]?\s+""")
      .matcher(normalized)
    if !startMatcher.find() then None
    else
      val afterHeading = normalized.substring(startMatcher.end()).trim
      val stopMatcher = Pattern
        .compile("""(?im)(?:^|\n|\s{2,})(?:(?:#{1,3}\s*)?(?:1\.?\s+introduction|i\.?\s+introduction|introduction\b|keywords\b|index terms\b|ccs concepts\b|categories and subject descriptors\b))""")
        .matcher(afterHeading)
      val candidateRaw =
        if stopMatcher.find() && stopMatcher.start() >= 60 then afterHeading.substring(0, stopMatcher.start())
        else afterHeading.take(2500)

      val cleaned = candidateRaw.replaceAll("""\s+""", " ").trim
      if cleaned.length >= 60 then Some(cleaned.take(3000)) else None

  def stemName(fileName: String): String =
    val base = Option(Paths.get(fileName).getFileName).map(_.toString).getOrElse(fileName)
    val dot  = base.lastIndexOf('.')
    if dot > 0 then base.substring(0, dot) else base
