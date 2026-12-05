package io.researchfellow.domain.curation

import io.researchfellow.domain.model.{CandidateCard, KnowledgeCard, LabelNormalizer, SimilarCardMatch}
import io.researchfellow.domain.retrieval.SemanticCardRetriever
import io.researchfellow.engine.llm.LlmOutputParser
import upickle.default.*

final case class ParsedReadingQuestion(
    question: String,
    tentativeAnswer: String,
    evidence: List[String],
    uncertainty: String,
    researchRelevance: String,
    suggestedLabels: List[String],
    suggestedConditions: String,
    suggestedLimits: String
) derives ReadWriter

final case class ParsedEvidenceReview(
    questionId: String,
    verdict: String,
    refinedAnswer: String,
    additionalEvidence: List[String],
    remainingUncertainty: String
) derives ReadWriter

class M1ReadingQuestionsJsonParser extends LlmOutputParser:
  override def parseAndValidate(
      raw: String,
      inputs: Map[String, ujson.Value]
  ): Either[String, ujson.Value] =
    val maxQ = inputs.get("max_questions").flatMap(_.numOpt).map(_.toInt).getOrElse(8).max(1).min(10)
    parseQuestions(raw, maxQ).map(writeJs(_))

  def parseQuestions(raw: String, maxQuestions: Int = 8): Either[String, List[ParsedReadingQuestion]] =
    JsonExtractHelper.extractJson(raw).flatMap { jsonText =>
      try
        val js = ujson.read(jsonText)
        val arrOpt: Option[List[ujson.Value]] = js match
          case obj: ujson.Obj =>
            obj.value.get("questions").collect { case ujson.Arr(xs) => xs.toList }
          case ujson.Arr(xs) => Some(xs.toList)
          case _             => None

        arrOpt match
          case None =>
            Left("JSON에 'questions' 배열 필드가 없습니다.")
          case Some(items) =>
            val parsed = items.flatMap {
              case ujson.Obj(m) =>
                val q   = str(m, "question")
                val ans = str(m, "tentative_answer")
                if q.isEmpty || ans.isEmpty then None
                else
                  Some(
                    ParsedReadingQuestion(
                      question = q,
                      tentativeAnswer = ans,
                      evidence = strList(m.get("evidence")).take(4),
                      uncertainty = str(m, "uncertainty"),
                      researchRelevance = str(m, "research_relevance"),
                      suggestedLabels = LabelNormalizer.normalizeList(labelList(m.get("suggested_labels")), maxCount = 5),
                      suggestedConditions = str(m, "suggested_conditions"),
                      suggestedLimits = str(m, "suggested_limits")
                    )
                  )
              case _ => None
            }.take(maxQuestions)

            if parsed.isEmpty then Left("유효한 question / tentative_answer 항목을 찾지 못했습니다.")
            else Right(parsed)
      catch
        case ex: Exception =>
          Left(s"1차 정독 질문 JSON 파싱 실패: ${ex.getMessage}")
    }

  private def str(m: collection.Map[String, ujson.Value], k: String): String =
    m.get(k).flatMap(_.strOpt).map(_.trim).getOrElse("")

  private def strList(vOpt: Option[ujson.Value]): List[String] = vOpt match
    case Some(ujson.Arr(xs)) => xs.flatMap(_.strOpt).map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case Some(ujson.Str(s))  => s.replace("\r\n", "\n").split("\n").map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case _                   => Nil

  private def labelList(vOpt: Option[ujson.Value]): List[String] = vOpt match
    case Some(ujson.Arr(xs)) => xs.flatMap(_.strOpt).flatMap(_.split("""[,;]""")).map(_.trim).filter(_.nonEmpty).toList
    case Some(ujson.Str(s))  => s.split("""[,;\n]""").map(_.trim).filter(_.nonEmpty).toList
    case _                   => Nil

class M1EvidenceInvestigationJsonParser extends LlmOutputParser:
  private val AllowedVerdicts = Set("supported", "revised", "contradicted", "insufficient")

  override def parseAndValidate(
      raw: String,
      inputs: Map[String, ujson.Value]
  ): Either[String, ujson.Value] =
    parseReviews(raw).map(writeJs(_))

  def parseReviews(raw: String): Either[String, List[ParsedEvidenceReview]] =
    JsonExtractHelper.extractJson(raw).flatMap { jsonText =>
      try
        val js = ujson.read(jsonText)
        val arrOpt: Option[List[ujson.Value]] = js match
          case obj: ujson.Obj =>
            obj.value.get("reviews").collect { case ujson.Arr(xs) => xs.toList }
          case ujson.Arr(xs) => Some(xs.toList)
          case _             => None

        arrOpt match
          case None => Left("JSON에 'reviews' 배열 필드가 없습니다.")
          case Some(items) =>
            val parsed = items.flatMap {
              case ujson.Obj(m) =>
                val qid     = str(m, "question_id")
                val rawVerd = str(m, "verdict").toLowerCase
                val verdict = if AllowedVerdicts.contains(rawVerd) then rawVerd else "revised"
                val ans     = str(m, "refined_answer")
                if qid.isEmpty || ans.isEmpty then None
                else
                  Some(
                    ParsedEvidenceReview(
                      questionId = qid,
                      verdict = verdict,
                      refinedAnswer = ans,
                      additionalEvidence = strList(m.get("additional_evidence")).take(5),
                      remainingUncertainty = str(m, "remaining_uncertainty")
                    )
                  )
              case _ => None
            }
            if parsed.isEmpty then Left("유효한 question_id / refined_answer 검증 결과를 찾지 못했습니다.")
            else Right(parsed)
      catch
        case ex: Exception =>
          Left(s"2차 근거 검증 JSON 파싱 실패: ${ex.getMessage}")
    }

  private def str(m: collection.Map[String, ujson.Value], k: String): String =
    m.get(k).flatMap(_.strOpt).map(_.trim).getOrElse("")

  private def strList(vOpt: Option[ujson.Value]): List[String] = vOpt match
    case Some(ujson.Arr(xs)) => xs.flatMap(_.strOpt).map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case Some(ujson.Str(s))  => s.replace("\r\n", "\n").split("\n").map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case _                   => Nil

object JsonExtractHelper:
  def extractJson(raw: String): Either[String, String] =
    val trimmed = raw.trim
    if trimmed.isEmpty then Left("응답이 비어 있습니다.")
    else
      val fence = """(?s)```(?:json|JSON)?\s*(\{.*\}|\[.*\])\s*```""".r
      fence.findFirstMatchIn(trimmed) match
        case Some(m) => Right(m.group(1).trim)
        case None =>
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

/**
 * Compares candidate knowledge cards against existing approved semantic memory
 * to suggest `new` | `reinforce` | `conflict` | `hold` BEFORE researcher approval.
 * Final authority ALWAYS stays with the researcher.
 */
object CandidateAssessmentEngine:
  private val NegationCues = Set(
    "not", "never", "no ", "fails", "fail", "cannot", "contradict", "opposite", "worse", "decrease", "reduces",
    "않는다", "않음", "없다", "없음", "실패", "반대", "모순", "저하", "감소", "불가능", "비유의", "차이 없"
  )

  def assessAgainstApproved(
      candidates: List[CandidateCard],
      approvedCards: List[KnowledgeCard],
      retriever: SemanticCardRetriever
  ): List[CandidateCard] =
    if approvedCards.isEmpty then
      candidates.map { c =>
        if !c.groundedInSource then
          c.copy(
            suggestedAction = "hold",
            assessmentReason = "원문 발췌 근거 일치 미확인 — 보류 또는 원문 재확인 권장"
          )
        else
          c.copy(
            suggestedAction = "new",
            assessmentReason = "기존 승인 카드 없음 — 신규 지식카드 등록 권장"
          )
      }
    else
      val byId = approvedCards.map(c => c.cardId -> c).toMap
      candidates.map { cand =>
        val queryText = s"${cand.title} ${cand.claim} ${cand.labels.mkString(" ")}"
        val hits = retriever
          .search(queryText, approvedCards, topK = 3)
          .filter(_.score >= 0.25)

        val similarMatches = hits.flatMap { h =>
          byId.get(h.cardId).map { card =>
            SimilarCardMatch(
              cardId = card.cardId,
              title = card.title,
              claim = card.claim,
              score = h.score,
              citationLabel = card.citation.shortLabel,
              method = h.method
            )
          }
        }

        if !cand.groundedInSource then
          cand.copy(
            suggestedAction = "hold",
            targetCardId = similarMatches.headOption.map(_.cardId).getOrElse(""),
            assessmentReason = "원문 발췌 근거가 확인되지 않아 보류(hold) 권장 — 원문 확인 후 승인 여부를 결정하세요.",
            similarCards = similarMatches
          )
        else
          similarMatches.headOption match
            case None =>
              cand.copy(
                suggestedAction = "new",
                targetCardId = "",
                assessmentReason = "유사한 기존 승인 카드 없음 — 신규 지식카드(new) 등록 권장",
                similarCards = Nil
              )
            case Some(best) =>
              val candOverlap = tokenJaccard(s"${cand.title} ${cand.claim}", s"${best.title} ${best.claim}")
              val polarityDiff = hasNegationCue(cand.claim) != hasNegationCue(best.claim)
              val isStrongMatch = best.score >= 0.45 || candOverlap >= 0.32
              if isStrongMatch && polarityDiff then
                cand.copy(
                  suggestedAction = "conflict",
                  targetCardId = best.cardId,
                  assessmentReason = f"기존 카드 [${best.cardId}]와 주제가 유사하나(점수 ${best.score}%.2f) 결론 방향이 상반될 가능성 — 충돌(conflict) 검토 권장",
                  similarCards = similarMatches
                )
              else if isStrongMatch then
                cand.copy(
                  suggestedAction = "reinforce",
                  targetCardId = best.cardId,
                  assessmentReason = f"기존 카드 [${best.cardId}]와 핵심 주장이 유사(점수 ${best.score}%.2f) — 중복 생성 대신 기존 카드 보강(reinforce) 권장",
                  similarCards = similarMatches
                )
              else
                cand.copy(
                  suggestedAction = "new",
                  targetCardId = best.cardId,
                  assessmentReason = f"유사 카드 [${best.cardId}](점수 ${best.score}%.2f)가 있으나 구분되는 주장 — 신규(new) 등록 또는 보강 선택 가능",
                  similarCards = similarMatches
                )
      }

  private def hasNegationCue(text: String): Boolean =
    val lower = text.toLowerCase
    NegationCues.exists(lower.contains)

  private def tokenJaccard(a: String, b: String): Double =
    val ta = tokenize(a)
    val tb = tokenize(b)
    if ta.isEmpty || tb.isEmpty then 0.0
    else ta.intersect(tb).size.toDouble / ta.union(tb).size.toDouble

  private def tokenize(s: String): Set[String] =
    s.toLowerCase.split("""[^a-z0-9가-힣]+""").filter(_.length >= 2).toSet
