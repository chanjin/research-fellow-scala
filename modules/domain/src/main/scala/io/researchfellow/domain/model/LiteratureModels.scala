package io.researchfellow.domain.model

import upickle.default.*

final case class MatchedKnowledgeHit(
    cardId: String,
    title: String,
    claim: String,
    labels: List[String],
    score: Int,
    matchedTerms: List[String]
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
    warnings: List[String]
) derives ReadWriter

final case class LiteratureDiscoveryResult(
    searchSummary: String,
    papers: List[LiteratureCandidate],
    provider: String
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
    preservedAt: String
) derives ReadWriter
