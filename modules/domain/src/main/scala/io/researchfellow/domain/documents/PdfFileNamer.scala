package io.researchfellow.domain.documents

import io.researchfellow.domain.model.PreservedPaper

import java.nio.file.{Files, Path, StandardCopyOption}
import java.security.MessageDigest
import java.text.Normalizer

/**
 * Deterministic, human-readable PDF filename builder & deduplicated archiver:
 * - Format: `연도_제1저자_핵심제목요약.pdf` (total filename length <= 50 chars, including `.pdf`)
 * - Never saves duplicate copies of the same paper (reuses existing file or migrates legacy `<paperId>.pdf` in place)
 * - Disambiguates rare hash collisions between two distinct papers while preserving the <= 50 char limit
 */
object PdfFileNamer:
  val MaxFileNameLength = 50
  private val Extension = ".pdf"
  private val MaxStemLength = MaxFileNameLength - Extension.length // 46

  private val StopWords = Set(
    "the", "a", "an", "of", "in", "on", "for", "to", "with", "and", "or", "by", "from",
    "via", "as", "is", "are", "at", "into", "through", "towards", "toward", "using",
    "based", "over", "under", "about", "beyond", "its", "their", "our", "your"
  )

  private val YearPattern = """(19|20)\d{2}""".r

  def fileNameFor(paper: PreservedPaper, disambiguator: Option[String] = None): String =
    fileNameForFields(
      publicationYear = paper.publicationYear,
      authors = paper.authors,
      title = paper.title,
      fallbackId = paper.paperId,
      disambiguator = disambiguator
    )

  def fileNameForFields(
      publicationYear: String,
      authors: List[String],
      title: String,
      fallbackId: String = "",
      disambiguator: Option[String] = None
  ): String =
    val yearPart   = extractYear(publicationYear)
    val authorPart = extractFirstAuthorToken(authors)
    val suffixPart = disambiguator.map(s => "_" + sanitizeToken(s).take(4)).filter(_.length > 1).getOrElse("")

    val prefix    = s"${yearPart}_${authorPart}_"
    val maxTitle  = (MaxStemLength - prefix.length - suffixPart.length).max(4)
    val titlePart = buildCoreTitleSummary(title, maxTitle, fallbackId)

    val rawStem = s"$prefix$titlePart$suffixPart"
    val trimmedStem =
      if rawStem.length <= MaxStemLength then rawStem
      else rawStem.take(MaxStemLength).replaceAll("""_+$""", "")

    s"$trimmedStem$Extension"

  private def extractYear(rawYear: String): String =
    YearPattern.findFirstIn(Option(rawYear).getOrElse("")).getOrElse("nd")

  private def extractFirstAuthorToken(authors: List[String]): String =
    authors.map(_.trim).find(_.nonEmpty) match
      case None => "Anon"
      case Some(first) =>
        val candidate =
          if first.contains(",") then first.split(",").headOption.getOrElse(first).trim
          else if hasKoreanOrCjk(first) then first.replaceAll("""\s+""", "")
          else first.split("""\s+""").lastOption.getOrElse(first).trim
        val cleaned = sanitizeToken(candidate).take(12)
        if cleaned.nonEmpty then cleaned else "Anon"

  private def buildCoreTitleSummary(title: String, maxLen: Int, fallbackId: String): String =
    val rawWords = Option(title)
      .getOrElse("")
      .split("""[\s\-:/,;()\[\]{}"'?!.+]+""")
      .map(sanitizeToken)
      .filter(_.nonEmpty)
      .toList

    val coreWords = rawWords.filterNot(w => w.length <= 1 || StopWords.contains(w.toLowerCase))
    val chosen    = if coreWords.nonEmpty then coreWords else rawWords

    if chosen.isEmpty then
      val fb = sanitizeToken(fallbackId).take(maxLen)
      if fb.nonEmpty then fb else "Paper"
    else
      val formatted = chosen.map { w =>
        if w.forall(c => c.isUpper || c.isDigit) && w.length <= 6 then w
        else if hasKoreanOrCjk(w) then w
        else s"${w.head.toUpper}${w.tail.toLowerCase}"
      }
      val sb = new StringBuilder()
      var stop = false
      for word <- formatted if !stop do
        val sep = if sb.isEmpty then "" else "_"
        if sb.length + sep.length + word.length <= maxLen then
          sb.append(sep).append(word)
        else if sb.isEmpty then
          sb.append(word.take(maxLen))
          stop = true
        else
          stop = true
      if sb.nonEmpty then sb.toString
      else formatted.head.take(maxLen)

  private def sanitizeToken(raw: String): String =
    val nfc = Normalizer.normalize(Option(raw).getOrElse(""), Normalizer.Form.NFC)
    nfc.filter(c => c.isLetterOrDigit)

  private def hasKoreanOrCjk(s: String): Boolean =
    s.exists { c =>
      val b = Character.UnicodeBlock.of(c)
      b == Character.UnicodeBlock.HANGUL_SYLLABLES ||
      b == Character.UnicodeBlock.HANGUL_JAMO ||
      b == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS
    }

  def sha256Hex(bytes: Array[Byte]): String =
    MessageDigest
      .getInstance("SHA-256")
      .digest(bytes)
      .map(b => f"${b & 0xff}%02x")
      .mkString

  /**
   * Archive PDF bytes under `pdfArchiveDir` with canonical `연도_제1저자_핵심제목요약.pdf` name:
   * - If this paper already has an archived file with identical bytes, moves/reuses it (no duplicate file).
   * - If target file already exists with identical bytes, reuses it (no duplicate write).
   * - If target file belongs to a different PDF (different SHA-256), appends a 4-char paperId disambiguator (still <= 50 chars).
   */
  def archiveUniquePdf(
      pdfArchiveDir: Path,
      paper: PreservedPaper,
      bytes: Array[Byte]
  ): Path =
    Files.createDirectories(pdfArchiveDir)
    val contentHash   = sha256Hex(bytes)
    val preferredPath = pdfArchiveDir.resolve(fileNameFor(paper))
    val targetPath    = resolveNonCollidingTarget(pdfArchiveDir, paper, preferredPath, contentHash)

    val existingOpt = Option(paper.localPdfPath)
      .map(_.trim)
      .filter(_.nonEmpty)
      .map(Path.of(_))
      .filter(Files.isRegularFile(_))

    // Also check legacy `<paperId>.pdf` path to migrate cleanly without duplicates
    val legacyPath = pdfArchiveDir.resolve(s"${paper.paperId}.pdf")
    val legacyOpt  = if Files.isRegularFile(legacyPath) then Some(legacyPath) else None

    val currentSourceOpt = existingOpt.orElse(legacyOpt)

    currentSourceOpt match
      case Some(existing) if existing.toAbsolutePath.normalize() == targetPath.toAbsolutePath.normalize() =>
        if sha256Hex(Files.readAllBytes(existing)) != contentHash then
          Files.write(targetPath, bytes)
        targetPath
      case Some(existing) =>
        val sameBytesAsExisting = sha256Hex(Files.readAllBytes(existing)) == contentHash
        if sameBytesAsExisting then
          if Files.isRegularFile(targetPath) && sha256Hex(Files.readAllBytes(targetPath)) == contentHash then
            Files.deleteIfExists(existing)
          else
            Files.move(existing, targetPath, StandardCopyOption.REPLACE_EXISTING)
        else
          Files.write(targetPath, bytes)
          if existing.toAbsolutePath.normalize().startsWith(pdfArchiveDir.toAbsolutePath.normalize()) then
            Files.deleteIfExists(existing)
        targetPath
      case None =>
        if !(Files.isRegularFile(targetPath) && sha256Hex(Files.readAllBytes(targetPath)) == contentHash) then
          Files.write(targetPath, bytes)
        targetPath

  /**
   * Rename an already-archived PDF in place when paper metadata (year/author/title) becomes known or changes.
   * Returns updated path if moved or already valid.
   */
  def normalizeExistingPdfPath(pdfArchiveDir: Path, paper: PreservedPaper): Option[Path] =
    val existingOpt = Option(paper.localPdfPath)
      .map(_.trim)
      .filter(_.nonEmpty)
      .map(Path.of(_))
      .filter(Files.isRegularFile(_))
      .orElse {
        val legacy = pdfArchiveDir.resolve(s"${paper.paperId}.pdf")
        if Files.isRegularFile(legacy) then Some(legacy) else None
      }

    existingOpt.map { existing =>
      val bytes = Files.readAllBytes(existing)
      archiveUniquePdf(pdfArchiveDir, paper.copy(localPdfPath = existing.toAbsolutePath.toString), bytes)
    }

  private def resolveNonCollidingTarget(
      pdfArchiveDir: Path,
      paper: PreservedPaper,
      preferredPath: Path,
      contentHash: String
  ): Path =
    if !Files.isRegularFile(preferredPath) then preferredPath
    else if sha256Hex(Files.readAllBytes(preferredPath)) == contentHash then preferredPath
    else
      val disambig = paper.paperId.replaceAll("""[^A-Za-z0-9]""", "").takeRight(4)
      val altPath  = pdfArchiveDir.resolve(fileNameFor(paper, disambiguator = Some(disambig)))
      if !Files.isRegularFile(altPath) || sha256Hex(Files.readAllBytes(altPath)) == contentHash then altPath
      else pdfArchiveDir.resolve(fileNameFor(paper, disambiguator = Some(contentHash.take(4))))
