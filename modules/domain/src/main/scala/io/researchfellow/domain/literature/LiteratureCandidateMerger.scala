package io.researchfellow.domain.literature

import io.researchfellow.domain.documents.ArxivHtmlResolver
import io.researchfellow.domain.model.{LabelNormalizer, LiteratureCandidate, LiteratureDiscoveryResult}

final case class LiteratureMergeStats(
    addedCount: Int,
    mergedDuplicateCount: Int,
    totalCandidateCount: Int,
    sourceLabel: String
)

/**
 * Deterministically merges multiple external LLM literature discovery JSON results
 * for the same Research Question:
 * - Deduplicates by DOI -> version-stripped arXiv ID -> high-similarity title (>= 0.90)
 * - Combines richer summaries, original abstracts, HTML-first URLs, citation counts,
 *   Quick Takes (<= 3), labels (<= 7), and tracks how many LLMs independently recommended each paper
 */
object LiteratureCandidateMerger:

  def merge(
      existing: LiteratureDiscoveryResult,
      incoming: LiteratureDiscoveryResult,
      incomingSourceLabel: String = ""
  ): (LiteratureDiscoveryResult, LiteratureMergeStats) =
    val existingSources =
      if existing.mergedSources.nonEmpty then existing.mergedSources
      else List(if existing.provider.nonEmpty then existing.provider else "LLM #1")

    val cleanLabel =
      if incomingSourceLabel.trim.nonEmpty then incomingSourceLabel.trim
      else s"LLM #${existingSources.size + 1}"

    val basePapers = existing.papers.map { p =>
      if p.recommendedBy.nonEmpty then p
      else p.copy(recommendedBy = List(existingSources.head))
    }

    val acc = scala.collection.mutable.ArrayBuffer.from(basePapers)
    var addedCount  = 0
    var mergedCount = 0

    for cand <- incoming.papers do
      val taggedCand = cand.copy(
        foundByCount = 1,
        recommendedBy = List(cleanLabel)
      )
      findMatchingIndex(acc, taggedCand) match
        case Some(idx) =>
          acc(idx) = mergeTwoCandidates(acc(idx), taggedCand)
          mergedCount += 1
        case None =>
          acc += taggedCand
          addedCount += 1

    val sorted = acc.toList.sortBy(c => (-c.foundByCount, -c.relevanceScore, c.title.toLowerCase))

    val mergedSummary =
      val parts = scala.collection.mutable.ListBuffer.empty[String]
      if existing.searchSummary.trim.nonEmpty then parts += existing.searchSummary.trim
      if incoming.searchSummary.trim.nonEmpty && incoming.searchSummary.trim != existing.searchSummary.trim then
        parts += s"[$cleanLabel 추가] ${incoming.searchSummary.trim}"
      parts.mkString("\n")

    val allSources = (existingSources :+ cleanLabel).distinct
    val result = LiteratureDiscoveryResult(
      searchSummary = mergedSummary,
      papers = sorted,
      provider = if allSources.size > 1 then s"merged_${allSources.size}_llms" else existing.provider,
      mergedSources = allSources
    )

    val stats = LiteratureMergeStats(
      addedCount = addedCount,
      mergedDuplicateCount = mergedCount,
      totalCandidateCount = sorted.size,
      sourceLabel = cleanLabel
    )
    (result, stats)

  private def findMatchingIndex(
      existing: collection.IndexedSeq[LiteratureCandidate],
      cand: LiteratureCandidate
  ): Option[Int] =
    val candDoi   = extractDoi(cand)
    val candArxiv = extractNormalizedArxiv(cand)
    val candTitle = normalizeTitle(cand.title)

    existing.indices.find { i =>
      val e = existing(i)
      val doiMatch   = candDoi.isDefined && extractDoi(e) == candDoi
      val arxivMatch = candArxiv.isDefined && extractNormalizedArxiv(e) == candArxiv
      val titleMatch =
        candTitle.nonEmpty && (
          normalizeTitle(e.title) == candTitle ||
            CitationIdentifiers.titleSimilarity(e.title, cand.title) >= 0.90
        )
      doiMatch || arxivMatch || titleMatch
    }

  private def mergeTwoCandidates(a: LiteratureCandidate, b: LiteratureCandidate): LiteratureCandidate =
    val combinedRecommenders = (a.recommendedBy ++ b.recommendedBy).map(_.trim).filter(_.nonEmpty).distinct
    val bestFullTextUrl =
      if ArxivHtmlResolver.isHtmlUrl(a.fullTextUrl) then a.fullTextUrl
      else if ArxivHtmlResolver.isHtmlUrl(b.fullTextUrl) then b.fullTextUrl
      else if a.fullTextUrl.nonEmpty then a.fullTextUrl
      else b.fullTextUrl

    val (bestCite, bestCiteSource) = (a.citationCount, b.citationCount) match
      case (Some(ca), Some(cb)) =>
        if cb > ca then (Some(cb), if b.citationSource.nonEmpty then b.citationSource else a.citationSource)
        else (Some(ca), if a.citationSource.nonEmpty then a.citationSource else b.citationSource)
      case (Some(ca), None) => (Some(ca), a.citationSource)
      case (None, Some(cb)) => (Some(cb), b.citationSource)
      case (None, None)     => (None, "")

    val mergedQuickTake =
      (a.quickTake.linesIterator.toList ++ b.quickTake.linesIterator.toList)
        .map(_.trim.stripPrefix("•").stripPrefix("-").trim)
        .filter(_.nonEmpty)
        .distinct
        .take(3)
        .mkString("\n")

    val mergedWhy =
      if a.whyRelevant.isEmpty then b.whyRelevant
      else if b.whyRelevant.isEmpty || a.whyRelevant.contains(b.whyRelevant) then a.whyRelevant
      else if b.whyRelevant.contains(a.whyRelevant) then b.whyRelevant
      else s"${a.whyRelevant}\n• ${b.whyRelevant}"

    val mergedCaution =
      if a.caution.isEmpty then b.caution
      else if b.caution.isEmpty || a.caution.contains(b.caution) then a.caution
      else if b.caution.contains(a.caution) then b.caution
      else s"${a.caution} / ${b.caution}"

    a.copy(
      authors = if a.authors.size >= b.authors.size then a.authors else b.authors,
      publicationYear = if a.publicationYear.nonEmpty then a.publicationYear else b.publicationYear,
      sourceId = if a.sourceId.nonEmpty then a.sourceId else b.sourceId,
      abstractUrl = if a.abstractUrl.nonEmpty then a.abstractUrl else b.abstractUrl,
      fullTextUrl = bestFullTextUrl,
      pdfUrl = if a.pdfUrl.nonEmpty then a.pdfUrl else b.pdfUrl,
      landingUrl = if a.landingUrl.nonEmpty then a.landingUrl else b.landingUrl,
      abstractOrSummary = if b.abstractOrSummary.length > a.abstractOrSummary.length then b.abstractOrSummary else a.abstractOrSummary,
      originalAbstract = if b.originalAbstract.length > a.originalAbstract.length then b.originalAbstract else a.originalAbstract,
      citationCount = bestCite,
      citationSource = bestCiteSource,
      relevanceScore = math.max(a.relevanceScore, b.relevanceScore),
      quickTake = mergedQuickTake,
      whyRelevant = mergedWhy,
      caution = mergedCaution,
      warnings = (a.warnings ++ b.warnings).distinct,
      labels = LabelNormalizer.normalizeList(a.labels ++ b.labels, maxCount = 7),
      foundByCount = combinedRecommenders.size.max(a.foundByCount + 1),
      recommendedBy = combinedRecommenders
    )

  private def extractDoi(c: LiteratureCandidate): Option[String] =
    CitationIdentifiers.extractDoi(s"${c.sourceId} ${c.abstractUrl} ${c.landingUrl}").map(_.toLowerCase)

  private def extractNormalizedArxiv(c: LiteratureCandidate): Option[String] =
    CitationIdentifiers
      .extractArxivId(s"${c.sourceId} ${c.abstractUrl} ${c.fullTextUrl} ${c.pdfUrl}")
      .map(_.toLowerCase.replaceAll("""v\d+$""", ""))

  private def normalizeTitle(t: String): String =
    t.toLowerCase.replaceAll("""[^a-z0-9가-힣]+""", " ").trim
