package io.researchfellow.domain.retrieval

import io.researchfellow.domain.model.{KnowledgeCard, MatchedKnowledgeHit}
import io.researchfellow.engine.dsl.OllamaConfig
import upickle.default.*

import java.net.URI
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.security.MessageDigest
import java.time.Duration

trait EmbeddingClient:
  def modelName: String
  def embed(text: String): Either[String, Array[Double]]

class OllamaEmbeddingClient(config: OllamaConfig) extends EmbeddingClient:
  override val modelName: String = config.embeddingModel

  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(3))
    .build()

  override def embed(text: String): Either[String, Array[Double]] =
    val bounded = text.trim.take(6000)
    if bounded.isEmpty then Left("Empty embedding input")
    else
      callModernEmbedApi(bounded).orElse(callLegacyEmbeddingsApi(bounded))

  private def callModernEmbedApi(input: String): Either[String, Array[Double]] =
    try
      val endpoint = s"${config.baseUrl.stripSuffix("/")}/api/embed"
      val payload  = ujson.Obj("model" -> modelName, "input" -> input)
      val req = HttpRequest
        .newBuilder(URI.create(endpoint))
        .timeout(Duration.ofSeconds(12))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(ujson.write(payload)))
        .build()
      val res = http.send(req, HttpResponse.BodyHandlers.ofString())
      if res.statusCode() < 200 || res.statusCode() >= 300 then Left(s"HTTP ${res.statusCode()}")
      else
        val arr = ujson.read(res.body()).obj("embeddings").arr.head.arr.map(_.num).toArray
        if arr.isEmpty then Left("Empty embedding vector") else Right(arr)
    catch
      case ex: Exception => Left(ex.getMessage)

  private def callLegacyEmbeddingsApi(prompt: String): Either[String, Array[Double]] =
    try
      val endpoint = s"${config.baseUrl.stripSuffix("/")}/api/embeddings"
      val payload  = ujson.Obj("model" -> modelName, "prompt" -> prompt)
      val req = HttpRequest
        .newBuilder(URI.create(endpoint))
        .timeout(Duration.ofSeconds(12))
        .header("Content-Type", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(ujson.write(payload)))
        .build()
      val res = http.send(req, HttpResponse.BodyHandlers.ofString())
      if res.statusCode() < 200 || res.statusCode() >= 300 then Left(s"HTTP ${res.statusCode()}")
      else
        val arr = ujson.read(res.body()).obj("embedding").arr.map(_.num).toArray
        if arr.isEmpty then Left("Empty embedding vector") else Right(arr)
    catch
      case ex: Exception => Left(ex.getMessage)

final private case class CachedEmbeddingEntry(
    cardId: String,
    textHash: String,
    model: String,
    vector: List[Double]
) derives ReadWriter

/**
 * Embedding-first hybrid retriever for selecting Top-K relevant approved Knowledge Cards
 * for a Research Question prompt (instead of stuffing all cards into the prompt).
 *
 * - Caches per-card embeddings in a regenerable local JSON index (`data/card_embeddings_cache.json`)
 * - Automatically falls back to deterministic lexical search when Ollama/embedding model is unavailable
 */
class SemanticCardRetriever(
    cachePath: Path,
    embeddingClient: EmbeddingClient
):
  def search(
      query: String,
      cards: List[KnowledgeCard],
      topK: Int = 10,
      minCosine: Double = 0.25
  ): List[MatchedKnowledgeHit] =
    if cards.isEmpty || query.trim.isEmpty then Nil
    else
      val lexicalHits  = LexicalCardRetriever.search(query, cards, topK = cards.size)
      val lexicalById  = lexicalHits.map(h => h.cardId -> h).toMap
      val maxLexical   = lexicalHits.map(_.score).maxOption.getOrElse(1.0).max(1.0)

      embeddingClient.embed(query) match
        case Left(_) =>
          // Graceful deterministic fallback when Ollama or embedding model is offline
          lexicalHits.take(topK).map(_.copy(method = "lexical_fallback"))

        case Right(queryVec) =>
          val cache    = loadCache()
          var dirty    = false
          val scored   = scala.collection.mutable.ListBuffer.empty[MatchedKnowledgeHit]

          for card <- cards do
            val text     = cardEmbeddingText(card)
            val hash     = sha256Hex(text)
            val cachedOk = cache.get(card.cardId).filter(e => e.textHash == hash && e.model == embeddingClient.modelName)
            val cardVecOpt: Option[Array[Double]] = cachedOk match
              case Some(entry) => Some(entry.vector.toArray)
              case None =>
                embeddingClient.embed(text).toOption.map { vec =>
                  cache.put(card.cardId, CachedEmbeddingEntry(card.cardId, hash, embeddingClient.modelName, vec.toList))
                  dirty = true
                  vec
                }

            cardVecOpt.foreach { vec =>
              val cos     = cosineSimilarity(queryVec, vec)
              val lexHit  = lexicalById.get(card.cardId)
              val lexNorm = lexHit.map(_.score / maxLexical).getOrElse(0.0)
              val hybrid  = (0.78 * cos) + (0.22 * lexNorm)
              if cos >= minCosine || lexNorm > 0.0 then
                scored += MatchedKnowledgeHit(
                  cardId = card.cardId,
                  title = card.title,
                  claim = card.claim,
                  labels = card.labels,
                  score = hybrid,
                  matchedTerms = lexHit.map(_.matchedTerms).getOrElse(Nil),
                  method = s"embedding(${embeddingClient.modelName})+lexical"
                )
            }

          if dirty then saveCache(cache)

          val ranked = scored.toList.sortBy(h => (-h.score, h.cardId)).take(topK)
          if ranked.nonEmpty then ranked
          else lexicalHits.take(topK).map(_.copy(method = "lexical_fallback"))

  private def cardEmbeddingText(card: KnowledgeCard): String =
    val subTexts = card.reinforcements.flatMap { r =>
      r.embeddedCard match
        case Some(sub) => List(sub.title, sub.claim, sub.labels.mkString(", "))
        case None      => List(r.claimNote)
    }
    (List(
      card.title,
      card.claim,
      card.labels.mkString(", "),
      card.conditions,
      card.limits,
      card.researcherNote
    ) ++ subTexts).filter(_.nonEmpty).mkString("\n")

  private def cosineSimilarity(a: Array[Double], b: Array[Double]): Double =
    val len = math.min(a.length, b.length)
    if len == 0 then 0.0
    else
      var dot = 0.0
      var na  = 0.0
      var nb  = 0.0
      var i   = 0
      while i < len do
        dot += a(i) * b(i)
        na += a(i) * a(i)
        nb += b(i) * b(i)
        i += 1
      val denom = math.sqrt(na) * math.sqrt(nb)
      if denom == 0.0 then 0.0 else dot / denom

  private def loadCache(): scala.collection.mutable.Map[String, CachedEmbeddingEntry] =
    if !Files.isRegularFile(cachePath) then scala.collection.mutable.Map.empty
    else
      try
        val entries = read[List[CachedEmbeddingEntry]](Files.readString(cachePath, StandardCharsets.UTF_8))
        scala.collection.mutable.Map.from(entries.map(e => e.cardId -> e))
      catch
        case _: Exception => scala.collection.mutable.Map.empty

  private def saveCache(entries: scala.collection.mutable.Map[String, CachedEmbeddingEntry]): Unit =
    try
      Files.createDirectories(cachePath.toAbsolutePath.getParent)
      Files.writeString(cachePath, write(entries.values.toList), StandardCharsets.UTF_8)
    catch
      case _: Exception => ()

  private def sha256Hex(s: String): String =
    MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)).take(8).map(b => f"${b & 0xff}%02x").mkString
