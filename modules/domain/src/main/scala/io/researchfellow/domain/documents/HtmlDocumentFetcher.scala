package io.researchfellow.domain.documents

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.Duration

/**
 * Fetches readable text from a public scholarly HTML full-text URL (e.g., https://arxiv.org/html/...)
 * without JS rendering, stripping scripts/styles/navigation/footer boilerplate.
 */
object HtmlDocumentFetcher:
  private val MaxHtmlBytes = 8 * 1024 * 1024

  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(8))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

  def fetchReadableMarkdown(url: String, timeoutSeconds: Int = 25): Either[String, (String, String)] =
    val cleanUrl = url.trim
    if !(cleanUrl.startsWith("http://") || cleanUrl.startsWith("https://")) then
      Left(s"유효한 http(s) HTML URL이 아닙니다: $cleanUrl")
    else
      try
        val req = HttpRequest
          .newBuilder(URI.create(cleanUrl))
          .timeout(Duration.ofSeconds(timeoutSeconds.toLong))
          .header("User-Agent", "Mozilla/5.0 ResearchFellowScala/0.1")
          .header("Accept", "text/html,application/xhtml+xml;q=0.9,text/plain;q=0.8,*/*;q=0.5")
          .GET()
          .build()
        val res = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        if res.statusCode() < 200 || res.statusCode() >= 300 then
          Left(s"HTML 원문 요청 실패 (HTTP ${res.statusCode()}): $cleanUrl")
        else
          val ct = res.headers().firstValue("Content-Type").orElse("").toLowerCase
          if ct.contains("application/pdf") || cleanUrl.toLowerCase.endsWith(".pdf") then
            Left("이 URL은 HTML이 아니라 PDF 응답입니다. PDF를 다운로드해 업로드하거나 HTML full_text_url을 지정하세요.")
          else if res.body().length > MaxHtmlBytes then
            Left("HTML 응답 크기가 8MB 제한을 초과했습니다.")
          else
            val html = new String(res.body(), StandardCharsets.UTF_8)
            val (title, text) = extractReadableText(html)
            if text.length < 200 then Left("HTML 페이지에서 충분한 본문 텍스트를 추출하지 못했습니다.")
            else Right((title, text))
      catch
        case ex: Exception =>
          Left(s"HTML 원문 가져오기 오류: ${ex.getMessage}")

  def extractReadableText(html: String): (String, String) =
    val title = """(?is)<title[^>]*>(.*?)</title>""".r
      .findFirstMatchIn(html)
      .map(m => unescapeHtml(m.group(1)).replaceAll("""\s+""", " ").trim)
      .getOrElse("")

    // Remove script, style, noscript, svg, nav, footer, header blocks
    var cleaned = html
    for tag <- List("script", "style", "noscript", "svg", "canvas", "nav", "footer") do
      cleaned = cleaned.replaceAll(s"""(?is)<$tag\\b[^>]*>.*?</$tag>""", "\n")

    // Prefer <article> or <main> if present and substantial
    val mainBody = """(?is)<(?:article|main)\b[^>]*>(.*?)</(?:article|main)>""".r
      .findFirstMatchIn(cleaned)
      .map(_.group(1))
      .filter(_.length > 500)
      .getOrElse(cleaned)

    // Convert headings and block boundaries to newlines before stripping tags
    var text = mainBody
      .replaceAll("""(?is)<h([1-6])\b[^>]*>""", "\n\n## ")
      .replaceAll("""(?is)</h[1-6]>""", "\n\n")
      .replaceAll("""(?is)<(?:p|div|section|li|blockquote|tr|br)\b[^>]*>""", "\n")
      .replaceAll("""(?is)</(?:p|div|section|li|blockquote|tr)>""", "\n")
      .replaceAll("""(?is)<[^>]+>""", " ")

    text = unescapeHtml(text)
    text = text
      .replace("\r\n", "\n")
      .replace("\r", "\n")
      .replaceAll("""[ \t]+""", " ")
      .replaceAll("""[ \t]+\n""", "\n")
      .replaceAll("""\n[ \t]+""", "\n")
      .replaceAll("""\n{3,}""", "\n\n")
      .trim

    (title, text)

  private def unescapeHtml(s: String): String =
    s.replace("&nbsp;", " ")
      .replace("&amp;", "&")
      .replace("&lt;", "<")
      .replace("&gt;", ">")
      .replace("&quot;", "\"")
      .replace("&#39;", "'")
      .replace("&apos;", "'")
