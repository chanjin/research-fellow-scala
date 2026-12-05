package io.researchfellow.domain.model

import upickle.default.*

final case class PaperCitation(
    paperId: String = "",
    title: String = "",
    authors: List[String] = Nil,
    publicationYear: String = "",
    venue: String = "",
    doi: String = "",
    sourceId: String = "",
    abstractUrl: String = "",
    documentId: String = ""
) derives ReadWriter:
  def shortLabel: String =
    val authorPart = authors match
      case Nil          => ""
      case a :: Nil     => a
      case a :: _       => s"$a et al."
    val yearPart = if publicationYear.nonEmpty then s"($publicationYear)" else ""
    val head     = List(authorPart, yearPart).filter(_.nonEmpty).mkString(" ")
    if head.nonEmpty then head
    else if title.nonEmpty then title.take(50)
    else paperId

final case class SimilarCardMatch(
    cardId: String,
    title: String,
    claim: String,
    score: Double,
    citationLabel: String = "",
    method: String = "lexical"
) derives ReadWriter

final case class EmbeddedSubCard(
    cardId: String,
    title: String,
    claim: String,
    evidence: List[String],
    labels: List[String],
    conditions: String,
    limits: String,
    sourceTitle: String,
    sourceKind: String,
    workflowRunId: String,
    decisionRequestId: String,
    approvedAt: String,
    paperId: String = "",
    citation: PaperCitation = PaperCitation(),
    sourceExcerpt: String = "",
    researcherNote: String = ""
) derives ReadWriter

object EmbeddedSubCard:
  def fromKnowledgeCard(c: KnowledgeCard): EmbeddedSubCard =
    EmbeddedSubCard(
      cardId = c.cardId,
      title = c.title,
      claim = c.claim,
      evidence = c.evidence,
      labels = c.labels,
      conditions = c.conditions,
      limits = c.limits,
      sourceTitle = c.sourceTitle,
      sourceKind = c.sourceKind,
      workflowRunId = c.workflowRunId,
      decisionRequestId = c.decisionRequestId,
      approvedAt = c.approvedAt,
      paperId = c.paperId,
      citation = c.citation,
      sourceExcerpt = c.sourceExcerpt,
      researcherNote = c.researcherNote
    )

final case class CardReinforcement(
    reinforcementId: String,
    paperId: String,
    citation: PaperCitation,
    claimNote: String,
    evidence: List[String],
    sourceExcerpt: String = "",
    conditions: String = "",
    limits: String = "",
    approvedAt: String,
    relationRole: String = "",
    complementaryDetail: String = "",
    embeddedCard: Option[EmbeddedSubCard] = None
) derives ReadWriter

final case class CandidateCard(
    candidateId: String,
    title: String,
    claim: String,
    evidence: List[String],
    labels: List[String],
    conditions: String,
    limits: String,
    groundedInSource: Boolean,
    warnings: List[String],
    sourceExcerpt: String = "",
    suggestedAction: String = "new", // "new" | "reinforce" | "conflict" | "hold"
    targetCardId: String = "",
    assessmentReason: String = "",
    similarCards: List[SimilarCardMatch] = Nil,
    sourceQuestionId: String = ""
) derives ReadWriter

final case class CardDecision(
    candidateId: String,
    action: String, // "approve" | "reinforce" | "conflict" | "hold" | "reject"
    editedTitle: Option[String] = None,
    editedClaim: Option[String] = None,
    note: String = "",
    targetCardId: String = ""
) derives ReadWriter

final case class KnowledgeCard(
    cardId: String,
    title: String,
    claim: String,
    evidence: List[String],
    labels: List[String],
    conditions: String,
    limits: String,
    sourceTitle: String,
    sourceKind: String,
    workflowRunId: String,
    decisionRequestId: String,
    approvedAt: String,
    paperId: String = "",
    citation: PaperCitation = PaperCitation(),
    sourceExcerpt: String = "",
    status: String = "approved", // "approved" | "contested"
    conflictsWithCardIds: List[String] = Nil,
    reinforcements: List[CardReinforcement] = Nil,
    researcherNote: String = ""
) derives ReadWriter

final case class ReadingQuestionRecord(
    questionId: String,
    paperId: String,
    rqId: String = "",
    question: String,
    tentativeAnswer: String,
    evidence: List[String],
    uncertainty: String,
    researchRelevance: String,
    suggestedLabels: List[String] = Nil,
    suggestedConditions: String = "",
    suggestedLimits: String = "",
    status: String = "open", // "open" | "investigated" | "curated"
    createdAt: String
) derives ReadWriter

final case class EvidenceReviewRecord(
    reviewId: String,
    questionId: String,
    paperId: String,
    verdict: String, // "supported" | "revised" | "contradicted" | "insufficient"
    refinedAnswer: String,
    additionalEvidence: List[String],
    remainingUncertainty: String,
    createdAt: String
) derives ReadWriter

final case class CardTombstone(
    cardId: String,
    reason: String,
    deletedAt: String,
    recordType: String
) derives ReadWriter

object CardTombstone:
  def create(cardId: String, reason: String, deletedAt: String): CardTombstone =
    CardTombstone(cardId = cardId, reason = reason, deletedAt = deletedAt, recordType = "tombstone")

object LabelNormalizer:
  /** Canonical deterministic label rule: lowercase, trimmed, single spaces. */
  def normalize(raw: String): String =
    raw
      .trim
      .toLowerCase
      .replaceAll("""[\s_]+""", " ")
      .replaceAll("""^[,;.\-]+|[,;.\-]+$""", "")
      .trim

  def normalizeList(labels: List[String], maxCount: Int = 8): List[String] =
    labels.map(normalize).filter(_.nonEmpty).distinct.take(maxCount)
