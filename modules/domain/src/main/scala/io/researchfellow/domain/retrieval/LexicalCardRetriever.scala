package io.researchfellow.domain.retrieval

import io.researchfellow.domain.model.{KnowledgeCard, MatchedKnowledgeHit}

object LexicalCardRetriever:
  private val StopWords = Set(
    "the", "and", "for", "with", "that", "this", "from", "into", "about", "what", "how", "why",
    "are", "was", "were", "can", "does", "using", "based", "연구", "질문", "관련", "대한", "에서", "으로", "하는", "있는"
  )

  def search(query: String, cards: List[KnowledgeCard], topK: Int = 10): List[MatchedKnowledgeHit] =
    val terms = tokenize(query)
    if terms.isEmpty || cards.isEmpty then Nil
    else
      cards
        .flatMap { card =>
          val subTitles = card.reinforcements.flatMap(_.embeddedCard.map(_.title)).mkString(" ")
          val subLabels = card.reinforcements.flatMap(_.embeddedCard.toList.flatMap(_.labels)).mkString(" ")
          val subClaims = card.reinforcements.map(r => r.embeddedCard.map(_.claim).getOrElse(r.claimNote)).mkString(" ")
          val titleTokens = s"${card.title} $subTitles".toLowerCase
          val labelTokens = s"${card.labels.mkString(" ")} $subLabels".toLowerCase
          val claimTokens = s"${card.claim} $subClaims".toLowerCase
          val bodyTokens  = (card.evidence.mkString(" ") + " " + card.conditions + " " + card.limits + " " + card.researcherNote).toLowerCase

          val matched = scala.collection.mutable.ListBuffer.empty[String]
          var score   = 0
          for t <- terms do
            var hit = false
            if titleTokens.contains(t) then { score += 3; hit = true }
            if labelTokens.contains(t) then { score += 3; hit = true }
            if claimTokens.contains(t) then { score += 2; hit = true }
            if bodyTokens.contains(t) then { score += 1; hit = true }
            if hit then matched += t

          if score > 0 then
            Some(
              MatchedKnowledgeHit(
                cardId = card.cardId,
                title = card.title,
                claim = card.claim,
                labels = card.labels,
                score = score.toDouble,
                matchedTerms = matched.toList.distinct,
                method = "lexical"
              )
            )
          else None
        }
        .sortBy(h => (-h.score, h.cardId))
        .take(topK)

  def formatSummaryForPrompt(hits: List[MatchedKnowledgeHit]): String =
    if hits.isEmpty then
      "현재 승인된 지식 카드(knowledge_cards.jsonl) 중 이 연구질문과 직접 일치하는 항목이 아직 없습니다."
    else
      hits.zipWithIndex
        .map { case (h, idx) =>
          val scoreStr = f"${h.score}%.2f"
          s"${idx + 1}. [${h.cardId}] ${h.title} — ${h.claim} (labels: ${h.labels.mkString(", ")}; retrieval=${h.method}, score=$scoreStr)"
        }
        .mkString("\n")

  private def tokenize(text: String): List[String] =
    text
      .toLowerCase
      .split("""[^\p{L}\p{N}_-]+""")
      .toList
      .map(_.trim)
      .filter(t => t.length >= 2 && !StopWords.contains(t))
      .distinct
