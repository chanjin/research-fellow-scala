package io.researchfellow.domain.literature

import io.researchfellow.domain.model.{LabelNormalizer, LiteratureCandidate, LiteratureDiscoveryResult}
import io.researchfellow.engine.llm.LlmOutputParser
import upickle.default.*

import java.net.URI
import java.nio.charset.StandardCharsets
import java.security.MessageDigest

class M1LiteratureJsonParser extends LlmOutputParser:

  override def parseAndValidate(
      raw: String,
      inputs: Map[String, ujson.Value]
  ): Either[String, ujson.Value] =
    parseDiscoveryJson(raw).map(result => writeJs(result))

  def parseDiscoveryJson(raw: String, provider: String = "external_llm_json"): Either[String, LiteratureDiscoveryResult] =
    extractJsonText(raw)
      .flatMap { jsonText =>
        try Right(ujson.read(jsonText))
        catch
          case ex: Exception =>
            Left(s"JSON 파싱 실패: ${ex.getMessage}. (JSON 앞뒤 설명 텍스트나 이스케이프되지 않은 백슬래시(\\)가 있는지 확인하세요.)")
      }
      .flatMap(validateAndNormalize(_, provider))

  private def extractJsonText(raw: String): Either[String, String] =
    val trimmed = raw.trim
    if trimmed.isEmpty then Left("응답이 비어 있습니다. JSON 형식의 문헌 탐색 결과를 붙여 넣으세요.")
    else
      // 1. Prefer fenced ```json ... ``` or ``` ... ``` block if present
      val fencePattern = """(?s)```(?:json|JSON)?\s*(\{.*\}|\[.*\])\s*```""".r
      fencePattern.findFirstMatchIn(trimmed) match
        case Some(m) => Right(m.group(1).trim)
        case None =>
          // 2. Otherwise locate outermost JSON object or array
          val firstObj = trimmed.indexOf('{')
          val lastObj  = trimmed.lastIndexOf('}')
          val firstArr = trimmed.indexOf('[')
          val lastArr  = trimmed.lastIndexOf(']')
          if firstObj >= 0 && lastObj > firstObj && (firstArr < 0 || firstObj < firstArr) then
            Right(trimmed.substring(firstObj, lastObj + 1))
          else if firstArr >= 0 && lastArr > firstArr then
            Right(trimmed.substring(firstArr, lastArr + 1))
          else
            Left("응답에서 JSON 객체({ ... }) 또는 배열([ ... ])을 찾지 못했습니다.")

  private def validateAndNormalize(js: ujson.Value, provider: String): Either[String, LiteratureDiscoveryResult] =
    val (searchSummary, rawPapers) = js match
      case obj: ujson.Obj =>
        val summary = optStr(obj.value, "search_summary").getOrElse("외부 LLM 문헌 탐색 결과")
        val papersArr = obj.value.get("papers") match
          case Some(arr: ujson.Arr) => Right(arr.value.toList)
          case Some(_)              => Left("'papers' 필드는 JSON 배열이어야 합니다.")
          case None                 => Left("JSON 최상위 객체에 'papers' 배열 필드가 없습니다.")
        papersArr match
          case Left(err) => return Left(err)
          case Right(ps) => (summary, ps)
      case arr: ujson.Arr =>
        ("외부 LLM 문헌 탐색 결과", arr.value.toList)
      case _ =>
        return Left("JSON 최상위는 객체({\"search_summary\": ..., \"papers\": [...]})여야 합니다.")

    if rawPapers.isEmpty then
      return Left("'papers' 배열이 비어 있습니다. 최소 1편 이상의 논문 후보가 필요합니다.")

    val seenKeys   = scala.collection.mutable.Set.empty[String]
    val candidates = scala.collection.mutable.ListBuffer.empty[LiteratureCandidate]

    for (item, idx) <- rawPapers.zipWithIndex do
      item match
        case obj: ujson.Obj =>
          val m     = obj.value
          val title = optStr(m, "title").getOrElse("")
          if title.nonEmpty then
            val sourceId = optStr(m, "source_id").getOrElse("")
            val dedupKey =
              if sourceId.nonEmpty then s"id:${sourceId.toLowerCase}"
              else s"title:${title.toLowerCase.replaceAll("""\s+""", " ")}"

            if seenKeys.add(dedupKey) then
              val warnings = scala.collection.mutable.ListBuffer.empty[String]

              val authors = parseAuthors(m.get("authors"))
              val pubYear = optStr(m, "publication_year").getOrElse("")

              val abstractUrl = sanitizeUrl(optStr(m, "abstract_url").getOrElse(""), "abstract_url", warnings)
              val fullTextUrl = sanitizeUrl(optStr(m, "full_text_url").getOrElse(""), "full_text_url", warnings)
              val pdfUrl      = sanitizeUrl(optStr(m, "pdf_url").getOrElse(""), "pdf_url", warnings)
              val landingUrl  = sanitizeUrl(optStr(m, "landing_url").getOrElse(""), "landing_url", warnings)

              if abstractUrl.isEmpty && fullTextUrl.isEmpty && pdfUrl.isEmpty && landingUrl.isEmpty then
                warnings += "검증 가능한 접근 URL이 비어 있습니다. 서재함 보존 전 실제 논문 존재 여부를 확인하세요."

              val abstractOrSummary = optStr(m, "abstract_or_summary").getOrElse("")
              val originalAbstract  = optStr(m, "original_abstract").orElse(optStr(m, "abstract")).getOrElse("")
              if abstractOrSummary.isEmpty then
                warnings += "abstract_or_summary가 비어 있습니다."

              val citationCount  = optInt(m, "citation_count")
              val citationSource = optStr(m, "citation_source").getOrElse("")
              val relevanceScore = optInt(m, "relevance_score").getOrElse(50).max(0).min(100)
              val quickTake      = parseQuickTakes(m.get("quick_take"))
              val whyRelevant    = optStr(m, "why_relevant").getOrElse("")
              val caution        = optStr(m, "caution").getOrElse("")
              val rawLabelsVal   = findFieldCI(m, List("labels", "paper_labels", "tags", "keywords"))
              val labels         = LabelNormalizer.normalizeList(parseLabels(rawLabelsVal), maxCount = 7)

              val candId = deterministicId("lit", s"$idx|$dedupKey")

              candidates += LiteratureCandidate(
                candidateId = candId,
                title = title,
                authors = authors,
                publicationYear = pubYear,
                sourceId = sourceId,
                abstractUrl = abstractUrl,
                fullTextUrl = fullTextUrl,
                pdfUrl = pdfUrl,
                landingUrl = landingUrl,
                abstractOrSummary = abstractOrSummary,
                citationCount = citationCount,
                citationSource = citationSource,
                relevanceScore = relevanceScore,
                quickTake = quickTake,
                whyRelevant = whyRelevant,
                caution = caution,
                warnings = warnings.toList,
                originalAbstract = originalAbstract,
                labels = labels
              )
        case _ => ()

    val sorted = candidates.toList.sortBy(c => (-c.relevanceScore, c.title.toLowerCase))
    if sorted.isEmpty then
      Left("'papers' 배열에서 유효한 title을 가진 논문 후보를 찾지 못했습니다.")
    else
      Right(
        LiteratureDiscoveryResult(
          searchSummary = searchSummary,
          papers = sorted,
          provider = provider
        )
      )

  private def parseQuickTakes(valueOpt: Option[ujson.Value]): String = valueOpt match
    case Some(ujson.Arr(xs)) =>
      xs.flatMap(_.strOpt)
        .map(_.trim.stripPrefix("-").stripPrefix("•").trim)
        .filter(_.nonEmpty)
        .take(3)
        .mkString("\n")
    case Some(ujson.Str(s)) =>
      s.replace("\r\n", "\n")
        .split("\n")
        .map(_.trim.stripPrefix("-").stripPrefix("•").trim)
        .filter(_.nonEmpty)
        .take(3)
        .mkString("\n")
    case _ => ""

  private def parseAuthors(valueOpt: Option[ujson.Value]): List[String] = valueOpt match
    case Some(ujson.Arr(xs)) => xs.flatMap(_.strOpt).map(_.trim).filter(_.nonEmpty).toList
    case Some(ujson.Str(s))  => s.split("""[,;]""").map(_.trim).filter(_.nonEmpty).toList
    case _                   => Nil

  private val MarkdownLinkPattern = """^\[[^\]]*\]\((https?://[^)\s]+)\)$""".r

  private def unwrapUrl(raw: String): String =
    val t = raw.trim
    t match
      case MarkdownLinkPattern(inner) => inner.trim
      case s if s.startsWith("<") && s.endsWith(">") => s.substring(1, s.length - 1).trim
      case other => other

  private def sanitizeUrl(raw: String, field: String, warnings: scala.collection.mutable.ListBuffer[String]): String =
    val t = unwrapUrl(raw)
    if t.isEmpty || t.equalsIgnoreCase("null") || t.equalsIgnoreCase("none") || t.equalsIgnoreCase("n/a") then ""
    else
      try
        val uri    = URI.create(t)
        val scheme = Option(uri.getScheme).map(_.toLowerCase).getOrElse("")
        if (scheme == "http" || scheme == "https") && Option(uri.getHost).exists(_.nonEmpty) then t
        else
          warnings += s"$field 값이 유효한 http(s) URL이 아니어서 제거되었습니다: $t"
          ""
      catch
        case _: Exception =>
          warnings += s"$field URL 형식이 올바르지 않아 제거되었습니다: $t"
          ""

  private def optStr(m: collection.Map[String, ujson.Value], key: String): Option[String] =
    m.get(key).flatMap {
      case ujson.Str(s) =>
        val t = s.trim
        if t.isEmpty then None else Some(t)
      case ujson.Num(n) =>
        Some(if n.isWhole then n.toLong.toString else n.toString)
      case _ => None
    }

  private def findFieldCI(m: collection.Map[String, ujson.Value], keys: List[String]): Option[ujson.Value] =
    keys.iterator.flatMap(k => m.get(k).orElse(m.collectFirst { case (mk, mv) if mk.equalsIgnoreCase(k) => mv })).nextOption()

  private def parseLabels(vOpt: Option[ujson.Value]): List[String] = vOpt match
    case Some(ujson.Arr(xs)) => xs.flatMap(_.strOpt).flatMap(_.split("""[,;]""")).map(_.trim).filter(_.nonEmpty).toList
    case Some(ujson.Str(s))  => s.split("""[,;\n]""").map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case _                   => Nil

  private def optInt(m: collection.Map[String, ujson.Value], key: String): Option[Int] =
    m.get(key).flatMap {
      case ujson.Num(n) => Some(n.toInt)
      case ujson.Str(s) => s.trim.toIntOption
      case _            => None
    }

  private def deterministicId(prefix: String, seed: String): String =
    val digest = MessageDigest.getInstance("SHA-256").digest(seed.getBytes(StandardCharsets.UTF_8))
    val hex    = digest.take(6).map(b => f"${b & 0xff}%02x").mkString
    s"$prefix-$hex"
