package io.researchfellow.domain.curation

import io.researchfellow.domain.model.CandidateCard
import io.researchfellow.engine.llm.LlmOutputParser
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class M1CandidateParser extends LlmOutputParser:
  private val FieldPattern = """^(?:\*{1,2}|#{1,3}\s*)?(Title|Claim|Evidence|Labels|Conditions|Limits)(?:\*{1,2})?\s*:\s*(.*)$""".r

  override def parseAndValidate(
      raw: String,
      inputs: Map[String, ujson.Value]
  ): Either[String, ujson.Value] =
    val sourceText = inputs.get("source_text").map(_.str).getOrElse("")
    val maxCards   = inputs.get("max_cards").flatMap(v => v.numOpt.map(_.toInt)).getOrElse(3).max(1).min(5)

    parseCards(raw, sourceText, maxCards).map(cards => writeJs(cards))

  def parseCards(
      raw: String,
      sourceText: String,
      maxCards: Int = 3
  ): Either[String, List[CandidateCard]] =
    val blocks = splitBlocks(raw)
    val parsed = blocks.zipWithIndex.flatMap { case (block, idx) =>
      parseBlock(block, sourceText, idx)
    }.take(maxCards)

    if parsed.isEmpty then
      Left("유효한 후보 카드를 찾지 못했습니다. Title:, Claim:, Evidence: 라벨 형식이 포함되어 있는지 확인하세요.")
    else
      Right(parsed)

  private def splitBlocks(raw: String): List[String] =
    val normalized = raw.replace("\r\n", "\n").trim
    if normalized.isEmpty then return Nil

    val byDivider = normalized.split("""(?m)^\s*---+\s*$""").toList.map(_.trim).filter(_.nonEmpty)
    if byDivider.size > 1 then byDivider
    else
      // Fallback: split when a new `Title:` line starts after an existing block
      val buf     = scala.collection.mutable.ListBuffer.empty[String]
      val current = new StringBuilder()
      for line <- normalized.linesIterator do
        val trimmed = line.trim
        val isNewTitle = trimmed match
          case FieldPattern(key, _) if key.equalsIgnoreCase("Title") => true
          case _                                                     => false
        if isNewTitle && current.toString.trim.nonEmpty then
          buf += current.toString.trim
          current.clear()
        current.append(line).append("\n")
      if current.toString.trim.nonEmpty then buf += current.toString.trim
      buf.toList

  private def parseBlock(block: String, sourceText: String, index: Int): Option[CandidateCard] =
    val fields      = scala.collection.mutable.Map.empty[String, StringBuilder]
    var currentKey  = Option.empty[String]

    for line <- block.linesIterator do
      val trimmed = line.trim
      trimmed match
        case FieldPattern(key, value) =>
          val canon = key.toLowerCase
          currentKey = Some(canon)
          fields.getOrElseUpdate(canon, new StringBuilder()).append(value.trim)
        case _ if trimmed.nonEmpty =>
          currentKey.foreach { k =>
            val sb = fields.getOrElseUpdate(k, new StringBuilder())
            if sb.nonEmpty then sb.append(" ")
            sb.append(trimmed)
          }
        case _ => ()

    val title      = fields.get("title").map(_.toString.trim).getOrElse("")
    val claim      = fields.get("claim").map(_.toString.trim).getOrElse("")
    val evidenceRaw = fields.get("evidence").map(_.toString.trim).getOrElse("")
    val labelsRaw  = fields.get("labels").map(_.toString.trim).getOrElse("")
    val conditions = fields.get("conditions").map(_.toString.trim).filter(_.nonEmpty).getOrElse("원문에서 명시적 조건을 확인하지 못함")
    val limits     = fields.get("limits").map(_.toString.trim).filter(_.nonEmpty).getOrElse("원문에서 명시적 한계를 확인하지 못함")

    if title.isEmpty && claim.isEmpty then None
    else
      val evidence = evidenceRaw
        .split("""\s*/\s*""")
        .toList
        .map(stripSurroundingQuotes)
        .filter(_.nonEmpty)

      val labels = labelsRaw
        .split("""[,;|]""")
        .toList
        .map(_.trim)
        .filter(_.nonEmpty)
        .distinct
        .take(6)

      val warnings = scala.collection.mutable.ListBuffer.empty[String]
      if title.isEmpty then warnings += "Title이 비어 있습니다."
      if claim.isEmpty then warnings += "Claim이 비어 있습니다."
      if evidence.isEmpty then warnings += "Evidence 발췌가 비어 있습니다."
      if labels.isEmpty then warnings += "Labels가 비어 있습니다."

      val normalizedSource = normalizeForMatching(sourceText)
      val grounded =
        evidence.nonEmpty &&
          normalizedSource.nonEmpty &&
          evidence.exists { ex =>
            val normEx = normalizeForMatching(ex)
            normEx.length >= 12 && normalizedSource.contains(normEx)
          }

      if evidence.nonEmpty && !grounded then
        warnings += "원문에서 Evidence 발췌와 정확히 일치하는 구절을 찾지 못했습니다. 승인 전 원문 확인이 필요합니다."

      val effectiveTitle = if title.nonEmpty then title else s"Untitled Candidate ${index + 1}"
      val candidateId    = deterministicId("cand", s"$index|$effectiveTitle|$claim")

      Some(
        CandidateCard(
          candidateId = candidateId,
          title = effectiveTitle,
          claim = claim,
          evidence = evidence,
          labels = labels,
          conditions = conditions,
          limits = limits,
          groundedInSource = grounded,
          warnings = warnings.toList
        )
      )

  private def stripSurroundingQuotes(s: String): String =
    val t = s.trim
    t.stripPrefix("\"").stripSuffix("\"").stripPrefix("“").stripSuffix("”").stripPrefix("'").stripSuffix("'").trim

  private def normalizeForMatching(text: String): String =
    text
      .toLowerCase
      .replaceAll("""[\u2018\u2019']""", "'")
      .replaceAll("""[\u201C\u201D"]""", "\"")
      .replaceAll("""\s+""", " ")
      .trim

  private def deterministicId(prefix: String, seed: String): String =
    val digest = MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8))
    val hex    = digest.take(6).map(b => f"${b & 0xff}%02x").mkString
    s"$prefix-$hex"
