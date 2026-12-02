package io.researchfellow.domain.documents

import io.researchfellow.domain.literature.CitationIdentifiers

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration

/**
 * Deterministically checks whether an arXiv paper has an official HTML full-text version
 * at `https://arxiv.org/html/<id>` (with optional ar5iv fallback) when the external LLM
 * only returned a PDF URL.
 */
trait ArxivHtmlResolver:
  def resolveHtmlUrl(
      sourceId: String,
      abstractUrl: String,
      pdfUrl: String,
      currentFullTextUrl: String
  ): Option[String]

object ArxivHtmlResolver:
  def isHtmlUrl(url: String): Boolean =
    val u = url.trim.toLowerCase
    u.nonEmpty &&
      (u.startsWith("http://") || u.startsWith("https://")) &&
      !u.endsWith(".pdf") &&
      !u.contains("/pdf/")

  def candidateHtmlUrlsForArxivId(arxivId: String): List[String] =
    val trimmed = arxivId.stripPrefix("arXiv:").stripPrefix("arxiv:").trim
    val base    = trimmed.replaceAll("""v\d+$""", "")
    val primary = List(
      s"https://arxiv.org/html/$trimmed",
      s"https://arxiv.org/html/$base",
      s"https://ar5iv.labs.arxiv.org/html/$base"
    )
    primary.distinct

class LiveArxivHtmlResolver(timeoutSeconds: Int = 6) extends ArxivHtmlResolver:
  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(4))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

  override def resolveHtmlUrl(
      sourceId: String,
      abstractUrl: String,
      pdfUrl: String,
      currentFullTextUrl: String
  ): Option[String] =
    if ArxivHtmlResolver.isHtmlUrl(currentFullTextUrl) then Some(currentFullTextUrl.trim)
    else
      val arxivOpt = CitationIdentifiers.extractArxivId(s"$sourceId $abstractUrl $pdfUrl $currentFullTextUrl")
      arxivOpt.flatMap { arxivId =>
        ArxivHtmlResolver.candidateHtmlUrlsForArxivId(arxivId).find(probeHtmlAvailable)
      }

  private def probeHtmlAvailable(url: String): Boolean =
    try
      val headReq = HttpRequest
        .newBuilder(URI.create(url))
        .timeout(Duration.ofSeconds(timeoutSeconds.toLong))
        .header("User-Agent", "Mozilla/5.0 ResearchFellowScala/0.1")
        .method("HEAD", HttpRequest.BodyPublishers.noBody())
        .build()
      val headRes = http.send(headReq, HttpResponse.BodyHandlers.discarding())
      val ct      = headRes.headers().firstValue("Content-Type").orElse("").toLowerCase
      if headRes.statusCode() >= 200 && headRes.statusCode() < 300 && ct.contains("text/html") then
        true
      else if headRes.statusCode() == 405 then
        // Some servers reject HEAD; fall back to lightweight GET check
        val getReq = HttpRequest
          .newBuilder(URI.create(url))
          .timeout(Duration.ofSeconds(timeoutSeconds.toLong))
          .header("User-Agent", "Mozilla/5.0 ResearchFellowScala/0.1")
          .GET()
          .build()
        val getRes = http.send(getReq, HttpResponse.BodyHandlers.ofString())
        val getCt  = getRes.headers().firstValue("Content-Type").orElse("").toLowerCase
        val body   = getRes.body().take(2000).toLowerCase
        getRes.statusCode() >= 200 && getRes.statusCode() < 300 &&
          getCt.contains("text/html") &&
          !body.contains("html is not available for the source")
      else false
    catch
      case _: Exception => false

object DisabledArxivHtmlResolver extends ArxivHtmlResolver:
  override def resolveHtmlUrl(
      sourceId: String,
      abstractUrl: String,
      pdfUrl: String,
      currentFullTextUrl: String
  ): Option[String] =
    if ArxivHtmlResolver.isHtmlUrl(currentFullTextUrl) then Some(currentFullTextUrl.trim) else None
