package io.researchfellow.domain.documents

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.text.PDFTextStripper
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths, StandardCopyOption}
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import scala.jdk.CollectionConverters.*

trait DocumentExtractor:
  def extract(
      fileName: String,
      content: Array[Byte],
      maxPages: Int = DocumentExtractor.DefaultMaxPages,
      charsPerPage: Int = DocumentExtractor.DefaultCharsPerPage
  ): Either[String, ExtractedDocument]

object DocumentExtractor:
  val DefaultMaxPages: Int         = 20
  val DefaultCharsPerPage: Int     = 6000
  val ExtractionSchemaVersion: Int = 4

/**
 * Deterministic document extractor with content-addressed JSON caching:
 * - Primary PDF engine: Poppler `pdftotext` (when installed) for 2-column academic reading order
 * - Built-in JVM fallback & metadata reader: Apache PDFBox 3.x (zero Python dependency)
 * - Plain text / Markdown support (.txt, .md)
 *
 * Only derived text & metadata are stored in `cacheDir` (never raw PDF bytes or images).
 */
class CachedCompositeDocumentExtractor(
    cacheDir: Path,
    allowPdftotext: Boolean = true
) extends DocumentExtractor:
  Files.createDirectories(cacheDir)

  override def extract(
      fileName: String,
      content: Array[Byte],
      maxPages: Int = DocumentExtractor.DefaultMaxPages,
      charsPerPage: Int = DocumentExtractor.DefaultCharsPerPage
  ): Either[String, ExtractedDocument] =
    if maxPages < 1 || charsPerPage < 1 then
      Left("maxPages와 charsPerPage는 1 이상이어야 합니다.")
    else if content == null || content.isEmpty then
      Left("업로드된 파일이 비어 있습니다.")
    else
      val safeName = Option(fileName).map(_.trim).filter(_.nonEmpty).getOrElse("uploaded-document")
      val suffix   = extensionOf(safeName)
      if !Set(".pdf", ".txt", ".md").contains(suffix) then
        Left("PDF(.pdf), TXT(.txt), 또는 Markdown(.md) 파일만 지원합니다.")
      else
        val docId     = computeDocumentId(suffix, content)
        val cachePath = cacheFileFor(docId, maxPages, charsPerPage)
        readCache(cachePath) match
          case Some(cached) =>
            Right(
              cached.copy(
                cacheHit = true,
                extractionNote = s"${cached.extractionNote} 추출 캐시를 재사용했습니다."
              )
            )
          case None =>
            val extracted =
              if suffix == ".pdf" then extractPdf(safeName, content, docId, maxPages, charsPerPage)
              else extractText(safeName, content, docId, maxPages, charsPerPage)
            extracted.foreach(doc => writeCache(cachePath, doc))
            extracted

  def loadCachedById(documentId: String): Option[ExtractedDocument] =
    if !Files.isDirectory(cacheDir) then None
    else
      val stream = Files.list(cacheDir)
      try
        stream
          .iterator()
          .asScala
          .find(p => p.getFileName.toString.startsWith(s"$documentId-") && p.getFileName.toString.endsWith(".json"))
          .flatMap(readCache)
      finally stream.close()

  def listCachedDocuments(limit: Int = 50): List[ExtractedDocument] =
    if !Files.isDirectory(cacheDir) then Nil
    else
      val stream = Files.list(cacheDir)
      try
        stream
          .iterator()
          .asScala
          .filter(_.getFileName.toString.endsWith(".json"))
          .toList
          .sortBy(p => -Files.getLastModifiedTime(p).toMillis)
          .take(limit)
          .flatMap(readCache)
      finally stream.close()

  private def extractPdf(
      fileName: String,
      content: Array[Byte],
      documentId: String,
      maxPages: Int,
      charsPerPage: Int
  ): Either[String, ExtractedDocument] =
    val pdfMetadata = readPdfBoxMetadata(content)

    val pdftotextAttempt: Either[String, ExtractedDocument] =
      if allowPdftotext then
        findPdftotextExecutable() match
          case Some(execPath) =>
            extractWithPdftotext(execPath, fileName, content, documentId, maxPages, charsPerPage, pdfMetadata)
          case None =>
            Left("pdftotext not installed")
      else Left("pdftotext disabled")

    pdftotextAttempt match
      case Right(doc) => Right(doc)
      case Left(_) =>
        extractWithPdfBox(fileName, content, documentId, maxPages, charsPerPage, usedFallback = allowPdftotext)

  private def extractWithPdftotext(
      executable: Path,
      fileName: String,
      content: Array[Byte],
      documentId: String,
      maxPages: Int,
      charsPerPage: Int,
      metadata: (String, String)
  ): Either[String, ExtractedDocument] =
    val tmpDir = Files.createTempDirectory("rf-scala-pdf-")
    try
      val srcPdf = tmpDir.resolve("source.pdf")
      val outTxt = tmpDir.resolve("source.txt")
      Files.write(srcPdf, content)

      val proc = new ProcessBuilder(executable.toString, "-enc", "UTF-8", srcPdf.toString, outTxt.toString)
        .redirectErrorStream(true)
        .start()

      val finished = proc.waitFor(60, TimeUnit.SECONDS)
      if !finished then
        proc.destroyForcibly()
        return Left("pdftotext timed out after 60s")
      if proc.exitValue() != 0 || !Files.isRegularFile(outTxt) then
        val errOut = new String(proc.getInputStream.readAllBytes(), StandardCharsets.UTF_8).take(300)
        return Left(s"pdftotext failed: $errOut")

      val rawText     = Files.readString(outTxt, StandardCharsets.UTF_8)
      val rawSegments = rawText.split("\f", -1).toList
      val pages       = scala.collection.mutable.ListBuffer.empty[ExtractedPage]

      for (rawSegment, idx) <- rawSegments.zipWithIndex if pages.size < maxPages do
        val withoutBoilerplate = DocumentTextNormalizer.removeExtractionBoilerplate(rawSegment)
        val section            = DocumentTextNormalizer.detectSectionHeading(withoutBoilerplate)
        val cleaned            = DocumentTextNormalizer.normalizePdfText(withoutBoilerplate)
        if cleaned.nonEmpty then
          val truncated = cleaned.length > charsPerPage
          val bounded   = cleaned.take(charsPerPage).trim
          val blockId   = f"segment-${pages.size + 1}%02d"
          pages += ExtractedPage(
            pageNumber = idx + 1,
            text = bounded,
            section = section,
            truncated = truncated,
            blocks = List(ExtractedBlock(blockId, bounded))
          )

      if pages.isEmpty then Left("pdftotext에서 추출 가능한 본문 텍스트를 찾지 못했습니다.")
      else
        val (metaTitle, metaAuthor) = metadata
        val notes = scala.collection.mutable.ListBuffer(
          "Poppler pdftotext 기본 읽기 순서로 본문을 추출했습니다. 원본 PDF 바이트는 캐시에 저장하지 않습니다."
        )
        if rawSegments.size > maxPages then notes += s"처음 ${maxPages}개 텍스트 구간만 사용했습니다."
        Right(
          ExtractedDocument(
            schemaVersion = DocumentExtractor.ExtractionSchemaVersion,
            documentId = documentId,
            fileName = fileName,
            title = if metaTitle.nonEmpty then metaTitle else DocumentTextNormalizer.stemName(fileName),
            author = metaAuthor,
            sourceFormat = "pdf",
            originalPageCount = rawSegments.size,
            pages = pages.toList,
            extractionNote = notes.mkString(" "),
            extractionEngine = "pdftotext"
          )
        )
    catch
      case ex: Exception => Left(s"pdftotext execution error: ${ex.getMessage}")
    finally
      deleteRecursively(tmpDir)

  private def extractWithPdfBox(
      fileName: String,
      content: Array[Byte],
      documentId: String,
      maxPages: Int,
      charsPerPage: Int,
      usedFallback: Boolean
  ): Either[String, ExtractedDocument] =
    try
      val pdDoc = Loader.loadPDF(content)
      try
        val totalPages = pdDoc.getNumberOfPages
        val info       = pdDoc.getDocumentInformation
        val metaTitle  = sanitizeMetaTitle(Option(info).flatMap(i => Option(i.getTitle)).getOrElse(""))
        val metaAuthor = Option(info).flatMap(i => Option(i.getAuthor)).map(_.trim).getOrElse("")

        val stripper = new PDFTextStripper()
        stripper.setSortByPosition(true)

        val pages       = scala.collection.mutable.ListBuffer.empty[ExtractedPage]
        val failedPages = scala.collection.mutable.ListBuffer.empty[Int]
        val limit       = math.min(totalPages, maxPages)

        for pageNum <- 1 to limit do
          try
            stripper.setStartPage(pageNum)
            stripper.setEndPage(pageNum)
            val raw                = Option(stripper.getText(pdDoc)).getOrElse("")
            val withoutBoilerplate = DocumentTextNormalizer.removeExtractionBoilerplate(raw)
            val section            = DocumentTextNormalizer.detectSectionHeading(withoutBoilerplate)
            val cleaned            = DocumentTextNormalizer.normalizePdfText(withoutBoilerplate)
            if cleaned.nonEmpty then
              val truncated = cleaned.length > charsPerPage
              val bounded   = cleaned.take(charsPerPage).trim
              val blockId   = f"p$pageNum-b01"
              pages += ExtractedPage(
                pageNumber = pageNum,
                text = bounded,
                section = section,
                truncated = truncated,
                blocks = List(ExtractedBlock(blockId, bounded))
              )
          catch
            case _: Exception => failedPages += pageNum

        if pages.isEmpty then
          Left(s"${fileName}에서 추출 가능한 텍스트를 찾지 못했습니다. 스캔 이미지 PDF라면 OCR 처리 후 다시 업로드하세요.")
        else
          val notes = scala.collection.mutable.ListBuffer(
            if usedFallback then "Apache PDFBox 3 (순수 JVM)으로 텍스트를 추출했으며 원본 PDF 바이트는 저장하지 않습니다."
            else "Apache PDFBox 3 (순수 JVM)으로 텍스트를 추출했습니다."
          )
          if totalPages > maxPages then notes += s"처음 ${maxPages}쪽만 추출했습니다(전체 ${totalPages}쪽)."
          if failedPages.nonEmpty then notes += s"텍스트를 읽지 못한 쪽: ${failedPages.mkString(", ")}."

          Right(
            ExtractedDocument(
              schemaVersion = DocumentExtractor.ExtractionSchemaVersion,
              documentId = documentId,
              fileName = fileName,
              title = if metaTitle.nonEmpty then metaTitle else DocumentTextNormalizer.stemName(fileName),
              author = metaAuthor,
              sourceFormat = "pdf",
              originalPageCount = totalPages,
              pages = pages.toList,
              extractionNote = notes.mkString(" "),
              extractionEngine = "pdfbox-3"
            )
          )
      finally pdDoc.close()
    catch
      case _: InvalidPasswordException =>
        Left("암호로 보호된 PDF입니다. 암호를 제거한 파일을 업로드하세요.")
      case ex: Exception =>
        Left(s"${fileName} 파일을 PDF로 열 수 없습니다: ${ex.getMessage}")

  private def extractText(
      fileName: String,
      content: Array[Byte],
      documentId: String,
      maxPages: Int,
      charsPerPage: Int
  ): Either[String, ExtractedDocument] =
    val raw = new String(content, StandardCharsets.UTF_8).stripPrefix("\uFEFF").trim
    if raw.isEmpty then Left(s"${fileName}에서 사용할 텍스트를 찾지 못했습니다.")
    else
      val parts = raw.split("\f").toList.map(_.trim).filter(_.nonEmpty)
      val segments = parts.flatMap { part =>
        part.grouped(charsPerPage).toList
      }
      val pages = segments.take(maxPages).zipWithIndex.map { case (seg, idx) =>
        val num = idx + 1
        ExtractedPage(
          pageNumber = num,
          text = seg,
          section = DocumentTextNormalizer.detectSectionHeading(seg),
          truncated = false,
          blocks = List(ExtractedBlock(s"p$num-b01", seg))
        )
      }
      val note =
        if segments.size > maxPages then
          s"원본 텍스트 파일은 저장하지 않고 처음 ${maxPages}개 구간만 추출했습니다(전체 ${segments.size}개 구간)."
        else "원본 텍스트 파일은 저장하지 않고 추출 텍스트 구간만 사용합니다."

      Right(
        ExtractedDocument(
          schemaVersion = DocumentExtractor.ExtractionSchemaVersion,
          documentId = documentId,
          fileName = fileName,
          title = DocumentTextNormalizer.stemName(fileName),
          author = "researcher",
          sourceFormat = "text",
          originalPageCount = segments.size,
          pages = pages,
          extractionNote = note,
          extractionEngine = "scala-text"
        )
      )

  private def readPdfBoxMetadata(content: Array[Byte]): (String, String) =
    try
      val pdDoc = Loader.loadPDF(content)
      try
        val info   = pdDoc.getDocumentInformation
        val title  = sanitizeMetaTitle(Option(info).flatMap(i => Option(i.getTitle)).getOrElse(""))
        val author = Option(info).flatMap(i => Option(i.getAuthor)).map(_.trim).getOrElse("")
        (title, author)
      finally pdDoc.close()
    catch
      case _: Exception => ("", "")

  private def sanitizeMetaTitle(raw: String): String =
    val t = raw.trim
    if Set("untitled", "none", "").contains(t.toLowerCase) then "" else t

  private def findPdftotextExecutable(): Option[Path] =
    val pathEntries = sys.env.getOrElse("PATH", "").split(java.io.File.pathSeparator).toList
    val candidates  = (pathEntries ++ List("/opt/homebrew/bin", "/usr/local/bin", "/usr/bin")).distinct
    candidates
      .map(dir => Paths.get(dir, "pdftotext"))
      .find(p => Files.isRegularFile(p) && Files.isExecutable(p))

  private def extensionOf(fileName: String): String =
    val dot = fileName.lastIndexOf('.')
    if dot >= 0 then fileName.substring(dot).toLowerCase else ""

  private def computeDocumentId(suffix: String, content: Array[Byte]): String =
    val kind   = if suffix == ".pdf" then "pdf" else "note"
    val digest = MessageDigest.getInstance("SHA-256").digest(content)
    val hex    = digest.take(8).map(b => f"${b & 0xff}%02x").mkString
    s"$kind-$hex"

  private def cacheFileFor(documentId: String, maxPages: Int, charsPerPage: Int): Path =
    cacheDir.resolve(s"$documentId-v${DocumentExtractor.ExtractionSchemaVersion}-p$maxPages-c$charsPerPage.json")

  private def readCache(path: Path): Option[ExtractedDocument] =
    if !Files.isRegularFile(path) then None
    else
      try
        val doc = read[ExtractedDocument](Files.readString(path, StandardCharsets.UTF_8))
        if doc.schemaVersion == DocumentExtractor.ExtractionSchemaVersion then Some(doc) else None
      catch
        case _: Exception => None

  private def writeCache(path: Path, doc: ExtractedDocument): Unit =
    try
      Files.createDirectories(path.getParent)
      val tmp = path.resolveSibling(path.getFileName.toString + ".tmp")
      Files.writeString(tmp, write(doc.copy(cacheHit = false)), StandardCharsets.UTF_8)
      Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    catch
      case _: Exception => ()

  private def deleteRecursively(root: Path): Unit =
    try
      val stream = Files.walk(root)
      try stream.sorted(java.util.Comparator.reverseOrder()).forEach(p => Files.deleteIfExists(p))
      finally stream.close()
    catch
      case _: Exception => ()
