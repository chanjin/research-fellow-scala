package io.researchfellow.domain.curation

import io.researchfellow.domain.model.{CandidateCard, LabelNormalizer}
import io.researchfellow.engine.llm.LlmOutputParser
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class M1CandidateParser extends LlmOutputParser:
  private val FieldPattern =
    """^(?:\*{1,2}|#{1,3}\s*)?(Title|Claim|Evidence|Source Excerpt|Source_Excerpt|Labels|Conditions|Limits)(?:\*{1,2})?\s*:\s*(.*)$""".r

  override def parseAndValidate(
      raw: String,
      inputs: Map[String, ujson.Value]
  ): Either[String, ujson.Value] =
    val sourceText = inputs.get("source_text").map(_.str).getOrElse("")
    val maxCards   = inputs.get("max_cards").flatMap(v => v.numOpt.map(_.toInt)).getOrElse(5).max(1).min(5)

    parseCards(raw, sourceText, maxCards).map(cards => writeJs(cards))

  def parseCards(
      raw: String,
      sourceText: String,
      maxCards: Int = 5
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
          val canon = key.toLowerCase.replace(" ", "_")
          currentKey = Some(canon)
          fields.getOrElseUpdate(canon, new StringBuilder()).append(value.trim)
        case _ if trimmed.nonEmpty =>
          currentKey.foreach { k =>
            val sb = fields.getOrElseUpdate(k, new StringBuilder())
            if sb.nonEmpty then sb.append(" ")
            sb.append(trimmed)
          }
        case _ => ()

    val title          = fields.get("title").map(_.toString.trim).getOrElse("")
    val claim          = fields.get("claim").map(_.toString.trim).getOrElse("")
    val evidenceRaw    = fields.get("evidence").map(_.toString.trim).getOrElse("")
    val llmExcerpt     = fields.get("source_excerpt").map(_.toString.trim).getOrElse("")
    val labelsRaw      = fields.get("labels").map(_.toString.trim).getOrElse("")
    val conditions     = fields.get("conditions").map(_.toString.trim).filter(_.nonEmpty).getOrElse("원문에서 명시적 조건을 확인하지 못함")
    val limits         = fields.get("limits").map(_.toString.trim).filter(_.nonEmpty).getOrElse("이 주장에 대해 원문에서 명시적 적용 한계를 확인하지 못함")

    if title.isEmpty && claim.isEmpty then None
    else
      val evidence = evidenceRaw
        .split("""\s*/\s*""")
        .toList
        .map(stripSurroundingQuotes)
        .filter(_.nonEmpty)

      val labels = LabelNormalizer.normalizeList(
        labelsRaw.split("""[,;|]""").toList,
        maxCount = 6
      )

      val warnings = scala.collection.mutable.ListBuffer.empty[String]
      if title.isEmpty then warnings += "Title이 비어 있습니다."
      if claim.isEmpty then warnings += "Claim이 비어 있습니다."
      if evidence.isEmpty then warnings += "Evidence 발췌가 비어 있습니다."
      if labels.isEmpty then warnings += "Labels가 비어 있습니다."

      val normalizedSource = normalizeForMatching(sourceText)
      val matchedQuotes = evidence.flatMap { ex =>
        extractExactMatchedSentence(sourceText, ex)
      }
      val grounded = normalizedSource.nonEmpty && matchedQuotes.nonEmpty

      if evidence.nonEmpty && !grounded then
        warnings += "원문에서 Evidence 발췌와 정확히 일치하는 구절을 찾지 못했습니다. 승인 전 원문 확인이 필요합니다."

      // Keep ONLY the exact verbatim quote(s) directly supporting this claim (never pull unrelated surrounding paragraphs)
      val finalSourceExcerpt =
        if matchedQuotes.nonEmpty then matchedQuotes.distinct.mkString("\n")
        else if llmExcerpt.nonEmpty then llmExcerpt.take(1200)
        else evidence.mkString("\n")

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
          warnings = warnings.toList,
          sourceExcerpt = finalSourceExcerpt
        )
      )

  /**
   * Locate the exact evidence excerpt inside `sourceText` and return the verbatim
   * sentence containing it (tightly bounded to that sentence only, with zero unrelated neighbors).
   */
  private def extractExactMatchedSentence(sourceText: String, excerpt: String): Option[String] =
    if sourceText.isEmpty || excerpt.length < 12 then None
    else
      val sb      = new StringBuilder(sourceText.length)
      val origIdx = scala.collection.mutable.ArrayBuffer.empty[Int]
      var inSpace = false
      var i       = 0
      while i < sourceText.length do
        val ch = sourceText.charAt(i)
        if ch.isWhitespace then
          if !inSpace && sb.nonEmpty then
            sb.append(' ')
            origIdx += i
            inSpace = true
        else
          val normCh = ch match
            case '\u2018' | '\u2019' => '\''
            case '\u201C' | '\u201D' => '"'
            case c                   => c.toLower
          sb.append(normCh)
          origIdx += i
          inSpace = false
        i += 1

      val needle = normalizeForMatching(excerpt)
      val pos    = sb.toString.indexOf(needle)
      if pos < 0 || pos >= origIdx.length then None
      else
        val startOrig = origIdx(pos)
        val endPos    = math.min(pos + needle.length - 1, origIdx.length - 1)
        val endOrig   = origIdx(endPos) + 1

        // Snap tightly to the exact sentence boundary containing the matched excerpt (max 120 chars each side)
        val minStart = math.max(0, startOrig - 120)
        val maxEnd   = math.min(sourceText.length, endOrig + 120)

        var sentStart = startOrig
        var s         = startOrig - 1
        var foundHead = false
        while s >= minStart && !foundHead do
          val c = sourceText.charAt(s)
          if c == '\n' || ((c == '.' || c == '!' || c == '?') && s + 1 < sourceText.length && sourceText.charAt(s + 1).isWhitespace) then
            sentStart = s + 1
            foundHead = true
          s -= 1

        var sentEnd   = endOrig
        var e         = endOrig
        var foundTail = false
        while e < maxEnd && !foundTail do
          val c = sourceText.charAt(e)
          if c == '\n' then
            sentEnd = e
            foundTail = true
          else if (c == '.' || c == '!' || c == '?') && (e + 1 >= sourceText.length || sourceText.charAt(e + 1).isWhitespace) then
            sentEnd = e + 1
            foundTail = true
          e += 1

        val candidate = sourceText.substring(sentStart, sentEnd).replaceAll("""\s+""", " ").trim
        if candidate.nonEmpty then Some(candidate)
        else Some(sourceText.substring(startOrig, endOrig).replaceAll("""\s+""", " ").trim)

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
