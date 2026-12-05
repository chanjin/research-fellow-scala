package io.researchfellow.domain.model

import upickle.default.*

final case class MatchedKnowledgeHit(
    cardId: String,
    title: String,
    claim: String,
    labels: List[String],
    score: Double,
    matchedTerms: List[String],
    method: String = "lexical"
) derives ReadWriter

final case class PaperQuestionLink(
    rqId: String,
    rqTitle: String = "",
    intentId: String = "",
    whyRelevant: String = "",
    relevanceScore: Int = 50,
    linkedAt: String = ""
) derives ReadWriter

final case class ResearchQuestionRecord(
    rqId: String,
    title: String,
    question: String,
    context: String,
    status: String,
    matchedCardIds: List[String],
    inspectionSummary: String,
    createdAt: String
) derives ReadWriter

final case class CurationIntentRecord(
    intentId: String,
    rqId: String,
    title: String,
    question: String,
    context: String,
    approvedKnowledgeSummary: String,
    status: String,
    createdAt: String
) derives ReadWriter

final case class LiteratureCandidate(
    candidateId: String,
    title: String,
    authors: List[String],
    publicationYear: String,
    sourceId: String,
    abstractUrl: String,
    fullTextUrl: String,
    pdfUrl: String,
    landingUrl: String,
    abstractOrSummary: String,
    citationCount: Option[Int],
    citationSource: String,
    relevanceScore: Int,
    quickTake: String,
    whyRelevant: String,
    caution: String,
    warnings: List[String],
    originalAbstract: String = "",
    labels: List[String] = Nil,
    foundByCount: Int = 1,
    recommendedBy: List[String] = Nil
) derives ReadWriter

final case class LiteratureDiscoveryResult(
    searchSummary: String,
    papers: List[LiteratureCandidate],
    provider: String,
    mergedSources: List[String] = Nil
) derives ReadWriter

final case class PreservedPaper(
    paperId: String,
    rqId: String,
    intentId: String,
    title: String,
    authors: List[String],
    publicationYear: String,
    sourceId: String,
    abstractUrl: String,
    fullTextUrl: String,
    pdfUrl: String,
    landingUrl: String,
    abstractOrSummary: String,
    citationCount: Option[Int],
    citationSource: String,
    relevanceScore: Int,
    quickTake: String,
    whyRelevant: String,
    caution: String,
    preservedAt: String,
    extractedDocumentId: Option[String] = None,
    extractedFileName: Option[String] = None,
    venue: String = "",
    doi: String = "",
    citationLookupSource: String = "external_llm_json",
    assetType: String = "paper",
    intakeSource: String = "literature_discovery",
    shelfStatus: String = "reference",
    citationCheckedAt: String = "",
    questionLinks: List[PaperQuestionLink] = Nil,
    localPdfPath: String = "",
    originalAbstract: String = "",
    labels: List[String] = Nil
) derives ReadWriter:
  /** M:N links to Research Questions, transparently migrating legacy single-rqId rows. */
  def effectiveQuestionLinks: List[PaperQuestionLink] =
    if questionLinks.nonEmpty then questionLinks
    else if rqId.nonEmpty then
      List(
        PaperQuestionLink(
          rqId = rqId,
          rqTitle = "",
          intentId = intentId,
          whyRelevant = whyRelevant,
          relevanceScore = relevanceScore,
          linkedAt = preservedAt
        )
      )
    else Nil

  def withMergedQuestionLink(link: PaperQuestionLink): PreservedPaper =
    val current = effectiveQuestionLinks
    val updated =
      if current.exists(_.rqId == link.rqId) then
        current.map { existing =>
          if existing.rqId == link.rqId then
            existing.copy(
              rqTitle = if link.rqTitle.nonEmpty then link.rqTitle else existing.rqTitle,
              intentId = if link.intentId.nonEmpty then link.intentId else existing.intentId,
              whyRelevant = if link.whyRelevant.nonEmpty then link.whyRelevant else existing.whyRelevant,
              relevanceScore = math.max(existing.relevanceScore, link.relevanceScore),
              linkedAt = if link.linkedAt.nonEmpty then link.linkedAt else existing.linkedAt
            )
          else existing
        }
      else current :+ link
    copy(
      rqId = if rqId.nonEmpty then rqId else link.rqId,
      intentId = if intentId.nonEmpty then intentId else link.intentId,
      questionLinks = updated
    )
