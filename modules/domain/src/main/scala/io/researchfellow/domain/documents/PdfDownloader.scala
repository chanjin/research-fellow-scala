package io.researchfellow.domain.documents

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.file.{Files, Path}
import java.time.Duration

/**
 * Downloads a verified public PDF (e.g., https://arxiv.org/pdf/2607.22585)
 * into the local paper archive (`data/pdfs/<paperId>.pdf`).
 */
object PdfDownloader:
  private val MaxPdfBytes = 50 * 1024 * 1024 // 50 MB

  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(10))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

  def downloadBytes(pdfUrl: String, timeoutSeconds: Int = 30): Either[String, Array[Byte]] =
    val cleanUrl = pdfUrl.trim
    if !(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) then
      Left(s"유효한 PDF URL이 아닙니다: $cleanUrl")
    else
      try
        val req = HttpRequest
          .newBuilder(URI.create(cleanUrl))
          .timeout(Duration.ofSeconds(timeoutSeconds.toLong))
          .header("User-Agent", "Mozilla/5.0 ResearchFellowScala/0.1")
          .header("Accept", "application/pdf,*/*;q=0.8")
          .GET()
          .build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        if res.statusCode() < 200 || res.statusCode() >= 300 then
          Left(s"PDF 다운로드 실패 (HTTP ${res.statusCode()}): $cleanUrl")
        else
          val bytes = res.body()
          val ct    = res.headers().firstValue("Content-Type").orElse("").toLowerCase
          val isPdfMagic = bytes.length >= 4 &&
            bytes(0) == '%'.toByte && bytes(1) == 'P'.toByte && bytes(2) == 'D'.toByte && bytes(3) == 'F'.toByte
          if bytes.length > MaxPdfBytes then
            Left("PDF 파일 크기가 50MB 제한을 초과했습니다.")
          else if !isPdfMagic && !ct.contains("application/pdf") then
            Left(s"응답이 PDF 형식이 아닙니다 (Content-Type: $ct)")
          else
            Right(bytes)
      catch
        case ex: Exception =>
          Left(s"PDF 다운로드 오류: ${ex.getMessage}")

  def downloadToFile(pdfUrl: String, targetPath: Path, timeoutSeconds: Int = 30): Either[String, Array[Byte]] =
    downloadBytes(pdfUrl, timeoutSeconds).map { bytes =>
      Files.createDirectories(targetPath.toAbsolutePath.getParent)
      Files.write(targetPath, bytes)
      bytes
    }
