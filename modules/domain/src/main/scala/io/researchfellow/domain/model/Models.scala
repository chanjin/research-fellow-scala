package io.researchfellow.domain.model

import upickle.default.*

final case class CandidateCard(
    candidateId: String,
    title: String,
    claim: String,
    evidence: List[String],
    labels: List[String],
    conditions: String,
    limits: String,
    groundedInSource: Boolean,
    warnings: List[String]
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
    approvedAt: String
) derives ReadWriter

final case class CardTombstone(
    recordType: String = "tombstone",
    cardId: String,
    reason: String,
    deletedAt: String
) derives ReadWriter
