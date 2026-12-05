package io.researchfellow.domain.literature

import io.researchfellow.domain.model.LabelNormalizer
import io.researchfellow.engine.llm.LlmOutputParser
import upickle.default.*

final case class StructuredPaperSummary(
    formattedSummary: String,
    quickTake: String,
    caution: String,
    originalAbstract: String = "",
    labels: List[String] = Nil
) derives ReadWriter

class M1PaperSummaryJsonParser extends LlmOutputParser:
  override def parseAndValidate(
      raw: String,
      inputs: Map[String, ujson.Value]
  ): Either[String, ujson.Value] =
    parseSummaryJson(raw).map(writeJs(_))

  def parseSummaryJson(raw: String): Either[String, StructuredPaperSummary] =
    extractJsonObject(raw).flatMap { jsonText =>
      try
        val js = ujson.read(jsonText)
        js match
          case obj: ujson.Obj =>
            val m           = obj.value
            val overview    = optStr(m, "overview")
            val background  = parseStringList(m.get("background"))
            val methodology = parseStringList(m.get("methodology"))
            val findings    = parseStringList(m.get("key_findings"))
            val conclusions = parseStringList(m.get("conclusions"))
            val quickTakes       = parseStringList(m.get("quick_take")).take(3)
            val caution          = parseStringList(m.get("caution")).mkString(" / ")
            val originalAbstract = optStr(m, "original_abstract")
            val rawLabelsVal     = findFieldCI(m, List("labels", "paper_labels", "tags", "keywords"))
            val labels           = LabelNormalizer.normalizeList(parseLabels(rawLabelsVal), maxCount = 7)

            val sections = scala.collection.mutable.ListBuffer.empty[String]
            if overview.nonEmpty then sections += s"• 개요: $overview"
            if background.nonEmpty then
              sections += "[연구 배경 및 문제 의식]\n" + background.map(b => s"• $b").mkString("\n")
            if methodology.nonEmpty then
              sections += "[실험 설계 및 방법론]\n" + methodology.map(x => s"• $x").mkString("\n")
            if findings.nonEmpty then
              sections += "[핵심 발견 (Key Findings)]\n" + findings.map(f => s"• $f").mkString("\n")
            if conclusions.nonEmpty then
              sections += "[결론 및 제언]\n" + conclusions.map(c => s"• $c").mkString("\n")

            val fullSummary =
              if sections.nonEmpty then sections.mkString("\n\n")
              else optStr(m, "abstract_or_summary")

            if fullSummary.isEmpty then
              Left("JSON에 overview / background / methodology / key_findings / conclusions 내용이 비어 있습니다.")
            else
              Right(
                StructuredPaperSummary(
                  formattedSummary = fullSummary,
                  quickTake = quickTakes.mkString("\n"),
                  caution = caution,
                  originalAbstract = originalAbstract,
                  labels = labels
                )
              )
          case _ =>
            Left("최상위 JSON 객체({ ... }) 형식이어야 합니다.")
      catch
        case ex: Exception =>
          Left(s"논문 요약 JSON 파싱 실패: ${ex.getMessage}")
    }

  private def extractJsonObject(raw: String): Either[String, String] =
    val trimmed = raw.trim
    if trimmed.isEmpty then Left("응답이 비어 있습니다.")
    else
      val fence = """(?s)```(?:json|JSON)?\s*(\{.*\})\s*```""".r
      fence.findFirstMatchIn(trimmed) match
        case Some(m) => Right(m.group(1).trim)
        case None =>
          val first = trimmed.indexOf('{')
          val last  = trimmed.lastIndexOf('}')
          if first >= 0 && last > first then Right(trimmed.substring(first, last + 1))
          else Left("응답에서 JSON 객체({ ... })를 찾지 못했습니다.")

  private def optStr(m: collection.Map[String, ujson.Value], key: String): String =
    m.get(key).flatMap(_.strOpt).map(_.trim).getOrElse("")

  private def parseStringList(vOpt: Option[ujson.Value]): List[String] = vOpt match
    case Some(ujson.Arr(xs)) => xs.flatMap(_.strOpt).map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case Some(ujson.Str(s))  => s.replace("\r\n", "\n").split("\n").map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case _                   => Nil

  private def findFieldCI(m: collection.Map[String, ujson.Value], keys: List[String]): Option[ujson.Value] =
    keys.iterator.flatMap(k => m.get(k).orElse(m.collectFirst { case (mk, mv) if mk.equalsIgnoreCase(k) => mv })).nextOption()

  private def parseLabels(vOpt: Option[ujson.Value]): List[String] = vOpt match
    case Some(ujson.Arr(xs)) => xs.flatMap(_.strOpt).flatMap(_.split("""[,;]""")).map(_.trim).filter(_.nonEmpty).toList
    case Some(ujson.Str(s))  => s.split("""[,;\n]""").map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case _                   => Nil
