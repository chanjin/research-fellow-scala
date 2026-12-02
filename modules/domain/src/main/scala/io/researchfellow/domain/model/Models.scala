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
    sourceExcerpt: String = ""
) derives ReadWriter

final case class CardDecision(
    candidateId: String,
    action: String, // "approve" | "reject"
    editedTitle: Option[String] = None,
    editedClaim: Option[String] = None,
    note: String = ""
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
    sourceExcerpt: String = ""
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
