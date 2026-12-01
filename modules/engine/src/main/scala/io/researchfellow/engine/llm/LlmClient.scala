package io.researchfellow.engine.llm

import io.researchfellow.engine.dsl.OllamaConfig

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.time.Duration

trait LlmClient:
  def generate(prompt: String, modelOverride: Option[String] = None): Either[String, String]
  def checkHealth(): Either[String, String]

class OllamaLlmClient(config: OllamaConfig) extends LlmClient:
  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(5))
    .build()

  override def generate(prompt: String, modelOverride: Option[String] = None): Either[String, String] =
    val model = modelOverride.filter(_.trim.nonEmpty).getOrElse(config.model)
    val payload = ujson.Obj(
      "model"  -> model,
      "prompt" -> prompt,
      "stream" -> false
    )
    try
      val endpoint = s"${config.baseUrl.stripSuffix("/")}/api/generate"
      val request = HttpRequest
        .newBuilder(URI.create(endpoint))
        .timeout(Duration.ofSeconds(config.timeoutSeconds.toLong))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(ujson.write(payload)))
        .build()

      val response = http.send(request, HttpResponse.BodyHandlers.ofString())
      if response.statusCode() < 200 || response.statusCode() >= 300 then
        Left(s"Ollama HTTP ${response.statusCode()}: ${response.body().take(300)}")
      else
        val parsed = ujson.read(response.body())
        val text   = parsed.obj.get("response").map(_.str).getOrElse("")
        if text.trim.isEmpty then Left("Ollama returned an empty response")
        else Right(text)
    catch
      case ex: Exception =>
        Left(s"Ollama request failed (${config.baseUrl}): ${ex.getMessage}")

  override def checkHealth(): Either[String, String] =
    try
      val endpoint = s"${config.baseUrl.stripSuffix("/")}/api/tags"
      val request = HttpRequest
        .newBuilder(URI.create(endpoint))
        .timeout(Duration.ofSeconds(3))
        .GET()
        .build()
      val response = http.send(request, HttpResponse.BodyHandlers.ofString())
      if response.statusCode() == 200 then Right(s"Ollama reachable (${config.model})")
      else Left(s"Ollama HTTP ${response.statusCode()}")
    catch
      case ex: Exception => Left(s"Ollama unreachable: ${ex.getMessage}")
