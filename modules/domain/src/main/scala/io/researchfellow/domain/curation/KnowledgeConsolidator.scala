package io.researchfellow.domain.curation

import io.researchfellow.domain.model.KnowledgeCard
import io.researchfellow.domain.retrieval.SemanticCardRetriever
import io.researchfellow.engine.llm.LlmClient
import io.researchfellow.engine.prompt.PromptRenderer
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.security.MessageDigest

final case class SemanticPairJudgment(
    cardIdA: String,
    cardIdB: String,
    contentHash: String,
    relation: String, // "merge_candidate" | "conflict" | "condition_difference" | "distinct"
    rationale: String,
    comparisonConditions: String,
    recommendedPrimaryCardId: String = "",
    modelName: String = ""
) derives ReadWriter

final case class ClusterMemberNote(
    cardId: String,
    action: String, // "primary" | "merge" | "keep_separate"
    reason: String,
    relationRole: String = ""
) derives ReadWriter

final case class SemanticClusterJudgment(
    groupKey: String,
    contentHash: String,
    clusterTheme: String,
    mergeVerdict: String, // "merge_all" | "partial_merge" | "keep_separate"
    canMergeTogether: Boolean,
    recommendedPrimaryCardId: String,
    primaryReason: String,
    groupRationale: String,
    comparisonConditions: String,
    memberNotes: List[ClusterMemberNote] = Nil,
    modelName: String = "",
    groupSummary: String = "",
    similarities: List[String] = Nil,
    differencesOrCautions: List[String] = Nil,
    titleCandidates: List[String] = Nil
) derives ReadWriter

final case class ConsolidationCacheEnvelope(
    pairs: Map[String, SemanticPairJudgment] = Map.empty,
    clusters: Map[String, SemanticClusterJudgment] = Map.empty
) derives ReadWriter

final case class SimilarCardCluster(
    clusterId: String,
    cards: List[KnowledgeCard],
    avgSimilarity: Double,
    sharedLabels: List[String],
    clusterTheme: String = "",
    mergeVerdict: String = "heuristic", // "merge_all" | "partial_merge" | "keep_separate" | "heuristic"
    canMergeTogether: Boolean = true,
    recommendedPrimaryCardId: String = "",
    primaryReason: String = "",
    rationale: String = "",
    comparisonConditions: String = "",
    memberNotes: Map[String, ClusterMemberNote] = Map.empty,
    analyzedByLlm: Boolean = false,
    groupSummary: String = "",
    similarities: List[String] = Nil,
    differencesOrCautions: List[String] = Nil,
    titleCandidates: List[String] = Nil
)

final case class ConflictCandidatePair(
    pairId: String,
    cardA: KnowledgeCard,
    cardB: KnowledgeCard,
    similarity: Double,
    reason: String,
    alreadyMarkedContested: Boolean,
    relationType: String = "heuristic_conflict", // "conflict" | "condition_difference" | "heuristic_conflict"
    comparisonConditions: String = "",
    analyzedByLlm: Boolean = false
)

final case class DistinctReviewedPair(
    pairId: String,
    cardA: KnowledgeCard,
    cardB: KnowledgeCard,
    similarity: Double,
    rationale: String,
    comparisonConditions: String
)

final case class ConsolidationReport(
    totalActiveCards: Int,
    similarClusters: List[SimilarCardCluster],
    conflictPairs: List[ConflictCandidatePair],
    distinctPairs: List[DistinctReviewedPair] = Nil,
    totalCandidatePairs: Int = 0,
    analyzedPairCount: Int = 0,
    unanalyzedPairCount: Int = 0,
    analyzedClusterCount: Int = 0,
    unanalyzedClusterCount: Int = 0
)

/**
 * Persistent local JSON cache for local-LLM pair & bottom-up group judgments
 * (`data/consolidation_semantic_cache.json`). Recomputes only when card content changes.
 */
class SemanticConsolidationCache(cachePath: Path):
  Files.createDirectories(cachePath.toAbsolutePath.getParent)

  def loadEnvelope(): ConsolidationCacheEnvelope = synchronized {
    if !Files.isRegularFile(cachePath) then ConsolidationCacheEnvelope()
    else
      try
        val raw = Files.readString(cachePath, StandardCharsets.UTF_8)
        val js  = ujson.read(raw)
        js match
          case ujson.Obj(m) if m.contains("pairs") || m.contains("clusters") =>
            read[ConsolidationCacheEnvelope](js)
          case _ =>
            // Transparently migrate legacy flat pair-map cache files
            ConsolidationCacheEnvelope(pairs = read[Map[String, SemanticPairJudgment]](js))
      catch case _: Exception => ConsolidationCacheEnvelope()
  }

  def saveEnvelope(envelope: ConsolidationCacheEnvelope): Unit = synchronized {
    try
      Files.createDirectories(cachePath.toAbsolutePath.getParent)
      Files.writeString(cachePath, write(envelope, indent = 2), StandardCharsets.UTF_8)
    catch case _: Exception => ()
  }

/**
 * Post-hoc knowledge consolidation analyzer using Bottom-Up bounded groups (<= 5 cards):
 * 1) Pre-filters candidate pairs via SemanticCardRetriever (embeddings + lexical)
 * 2) Applies cached local-LLM pairwise judgments (`merge_candidate` | `conflict` | `condition_difference` | `distinct`)
 * 3) Forms cohesive Bottom-Up merge groups of 2..5 cards (no unbounded transitive chaining!)
 * 4) Runs holistic local-LLM group analysis (`m1_cluster_consolidation.j2`) explaining:
 *    - `cluster_theme` (what the group means as a whole)
 *    - `recommended_primary_id` + `primary_reason` (why this card is recommended as canonical)
 *    - `merge_verdict` + `group_rationale` (whether the rest can be merged at once)
 *    - per-card `member_notes` (`primary` | `merge` | `keep_separate` + 1-line Korean reason)
 */
object KnowledgeConsolidator:
  val MaxGroupSize = 5

  private val AllowedRelations     = Set("merge_candidate", "conflict", "condition_difference", "distinct")
  private val AllowedMergeVerdicts = Set("merge_all", "partial_merge", "keep_separate")
  private val AllowedMemberActions = Set("primary", "merge", "keep_separate")

  private val NegationCues = Set(
    "not", "never", "no ", "fails", "fail", "cannot", "contradict", "opposite", "worse", "decrease", "reduces",
    "않는다", "않음", "없다", "없음", "실패", "반대", "모순", "저하", "감소", "불가능", "비유의", "차이 없"
  )

  private final case class ScoredPair(
      cardA: KnowledgeCard,
      cardB: KnowledgeCard,
      score: Double,
      cacheKey: String,
      contentHash: String
  )

  private final case class RawBottomUpGroup(
      groupKey: String,
      contentHash: String,
      cards: List[KnowledgeCard],
      avgSimilarity: Double,
      pairJudgments: List[SemanticPairJudgment]
  )

  def analyze(
      activeCards: List[KnowledgeCard],
      dismissedPairs: Set[(String, String)],
      retriever: SemanticCardRetriever,
      cacheEnvelope: ConsolidationCacheEnvelope = ConsolidationCacheEnvelope()
  ): ConsolidationReport =
    if activeCards.size < 2 then
      ConsolidationReport(activeCards.size, Nil, Nil)
    else
      val byId        = activeCards.map(c => c.cardId -> c).toMap
      val scoredPairs = collectCandidatePairs(activeCards, dismissedPairs, retriever, minScore = 0.25)
      val validPairs  = scala.collection.mutable.Map.empty[(String, String), SemanticPairJudgment]
      var unanalyzedPairs = 0

      for sp <- scoredPairs do
        cacheEnvelope.pairs.get(sp.cacheKey) match
          case Some(j) if j.contentHash == sp.contentHash =>
            validPairs.put((sp.cardA.cardId, sp.cardB.cardId), j)
          case _ =>
            unanalyzedPairs += 1

      val conflictPairsBuf = scala.collection.mutable.ListBuffer.empty[ConflictCandidatePair]
      val distinctPairsBuf = scala.collection.mutable.ListBuffer.empty[DistinctReviewedPair]
      val conflictKeySet   = scala.collection.mutable.Set.empty[(String, String)]

      // 1. Include already-marked conflict links (unless dismissed)
      for
        card <- activeCards
        otherId <- card.conflictsWithCardIds
        if byId.contains(otherId)
      do
        val key = canonicalPair(card.cardId, otherId)
        if !dismissedPairs.contains(key) && conflictKeySet.add(key) then
          val cA = byId(key._1)
          val cB = byId(key._2)
          val sim = scoredPairs.find(sp => (sp.cardA.cardId, sp.cardB.cardId) == key).map(_.score)
            .getOrElse(tokenJaccard(s"${cA.title} ${cA.claim}", s"${cB.title} ${cB.claim}"))
          val jOpt = validPairs.get(key)
          conflictPairsBuf += ConflictCandidatePair(
            pairId = s"conf-${key._1.takeRight(4)}-${key._2.takeRight(4)}",
            cardA = cA,
            cardB = cB,
            similarity = sim,
            reason = jOpt.map(_.rationale).filter(_.nonEmpty).getOrElse("이미 충돌(contested) 관계로 연결된 카드 쌍입니다."),
            alreadyMarkedContested = true,
            relationType = jOpt.map(_.relation).getOrElse("conflict"),
            comparisonConditions = jOpt.map(_.comparisonConditions).getOrElse(""),
            analyzedByLlm = jOpt.isDefined
          )

      // 2. Partition candidate pairs & build identical Bottom-Up groups (shared with runLocalSemanticReview!)
      val (extraConflicts, distinctPairs, mergeEdges) =
        partitionScoredPairs(scoredPairs, validPairs.toMap, conflictKeySet)
      conflictPairsBuf ++= extraConflicts
      distinctPairsBuf ++= distinctPairs

      // 3. Build cohesive Bottom-Up bounded groups (strictly 2..5 cards max per group!)
      val rawGroups = buildBottomUpGroups(mergeEdges, byId, maxGroupSize = MaxGroupSize)
      var analyzedClusters   = 0
      var unanalyzedClusters = 0

      val clusters = rawGroups.map { g =>
        val sharedLbls = g.cards.map(_.labels.toSet).reduceOption(_.intersect(_)).getOrElse(Set.empty).toList.sorted
        val groupCardIds = g.cards.map(_.cardId).toSet

        cacheEnvelope.clusters.get(g.groupKey).filter(_.contentHash == g.contentHash) match
          case Some(cj) =>
            analyzedClusters += 1
            val recPrimary =
              if groupCardIds.contains(cj.recommendedPrimaryCardId) then cj.recommendedPrimaryCardId
              else g.cards.head.cardId
            val orderedCards = g.cards.sortBy(c => (if c.cardId == recPrimary then 0 else 1, -c.reinforcements.size, c.approvedAt))
            val notesMap = cj.memberNotes.filter(n => groupCardIds.contains(n.cardId)).map(n => n.cardId -> n).toMap
            SimilarCardCluster(
              clusterId = s"grp-${recPrimary.takeRight(6)}",
              cards = orderedCards,
              avgSimilarity = g.avgSimilarity,
              sharedLabels = sharedLbls,
              clusterTheme = cj.clusterTheme,
              mergeVerdict = cj.mergeVerdict,
              canMergeTogether = cj.canMergeTogether,
              recommendedPrimaryCardId = recPrimary,
              primaryReason = cj.primaryReason,
              rationale = cj.groupRationale,
              comparisonConditions = cj.comparisonConditions,
              memberNotes = notesMap,
              analyzedByLlm = true,
              groupSummary = cj.groupSummary,
              similarities = cj.similarities,
              differencesOrCautions = cj.differencesOrCautions,
              titleCandidates = cj.titleCandidates.take(3)
            )
          case None =>
            unanalyzedClusters += 1
            val recPrimaryFromPairs = g.pairJudgments
              .map(_.recommendedPrimaryCardId)
              .filter(id => id.nonEmpty && groupCardIds.contains(id))
              .groupBy(identity)
              .maxByOption(_._2.size)
              .map(_._1)
              .getOrElse(g.cards.head.cardId)
            val orderedCards = g.cards.sortBy(c => (if c.cardId == recPrimaryFromPairs then 0 else 1, -c.reinforcements.size, c.approvedAt))
            val fallbackRationale = g.pairJudgments.map(_.rationale).filter(_.nonEmpty).distinct.mkString(" / ")
            val fallbackConds     = g.pairJudgments.map(_.comparisonConditions).filter(_.nonEmpty).distinct.mkString(" / ")
            SimilarCardCluster(
              clusterId = s"grp-${recPrimaryFromPairs.takeRight(6)}",
              cards = orderedCards,
              avgSimilarity = g.avgSimilarity,
              sharedLabels = sharedLbls,
              clusterTheme = "",
              mergeVerdict = "heuristic",
              canMergeTogether = true,
              recommendedPrimaryCardId = recPrimaryFromPairs,
              primaryReason = "",
              rationale = fallbackRationale,
              comparisonConditions = fallbackConds,
              memberNotes = Map.empty,
              analyzedByLlm = false
            )
      }

      ConsolidationReport(
        totalActiveCards = activeCards.size,
        similarClusters = clusters.sortBy(c => (c.mergeVerdict == "keep_separate", -c.cards.size, -c.avgSimilarity)),
        conflictPairs = conflictPairsBuf.toList.sortBy(p => (p.alreadyMarkedContested, p.relationType == "condition_difference", -p.similarity)),
        distinctPairs = distinctPairsBuf.toList.sortBy(-_.similarity),
        totalCandidatePairs = scoredPairs.size,
        analyzedPairCount = validPairs.size,
        unanalyzedPairCount = unanalyzedPairs,
        analyzedClusterCount = analyzedClusters,
        unanalyzedClusterCount = unanalyzedClusters
      )

  /**
   * Bottom-up cohesive group builder (2..maxGroupSize cards):
   * Seeds from highest-similarity pairs and greedily absorbs only cards whose
   * average similarity to ALL current group members stays >= 0.30 (prevents transitive chain bloat).
   */
  private def buildBottomUpGroups(
      mergeEdges: List[(String, String, Double, Option[SemanticPairJudgment])],
      byId: Map[String, KnowledgeCard],
      maxGroupSize: Int
  ): List[RawBottomUpGroup] =
    if mergeEdges.isEmpty then Nil
    else
      val edgeScore = scala.collection.mutable.Map.empty[(String, String), Double]
      val edgeJudg  = scala.collection.mutable.Map.empty[(String, String), SemanticPairJudgment]
      val neighbors = scala.collection.mutable.Map.empty[String, scala.collection.mutable.Set[String]]

      for (a, b, sc, jOpt) <- mergeEdges do
        val k = canonicalPair(a, b)
        if sc > edgeScore.getOrElse(k, 0.0) then edgeScore.put(k, sc)
        jOpt.foreach(j => edgeJudg.put(k, j))
        neighbors.getOrElseUpdate(a, scala.collection.mutable.Set.empty) += b
        neighbors.getOrElseUpdate(b, scala.collection.mutable.Set.empty) += a

      val sortedSeeds = edgeScore.toList.sortBy(-_._2)
      val assigned    = scala.collection.mutable.Set.empty[String]
      val groups      = scala.collection.mutable.ListBuffer.empty[RawBottomUpGroup]

      for ((a, b), _) <- sortedSeeds do
        if !assigned.contains(a) && !assigned.contains(b) && byId.contains(a) && byId.contains(b) then
          val members = scala.collection.mutable.ArrayBuffer(a, b)
          assigned += a
          assigned += b

          var growing = true
          while growing && members.size < maxGroupSize do
            // Candidate must be unassigned and directly connected to at least one member
            val candidatePool = members.flatMap(m => neighbors.getOrElse(m, Set.empty)).distinct.filterNot(assigned.contains)
            val bestNextOpt = candidatePool.flatMap { candId =>
              byId.get(candId).flatMap { candCard =>
                val simsToMembers = members.map { mId =>
                  val k = canonicalPair(candId, mId)
                  edgeScore.getOrElse(k, tokenJaccard(s"${candCard.title} ${candCard.claim}", s"${byId(mId).title} ${byId(mId).claim}"))
                }
                val minSim = simsToMembers.min
                val avgSim = simsToMembers.sum / simsToMembers.size
                if minSim >= 0.22 && avgSim >= 0.30 then Some((candId, avgSim))
                else None
              }
            }.maxByOption(_._2)

            bestNextOpt match
              case Some((nextId, _)) =>
                members += nextId
                assigned += nextId
              case None =>
                growing = false

          val memberCards = members.toList.flatMap(byId.get).sortBy(_.cardId)
          if memberCards.size >= 2 then
            val internalScores = for
              i <- memberCards.indices
              j <- (i + 1) until memberCards.size
            yield
              val k = canonicalPair(memberCards(i).cardId, memberCards(j).cardId)
              edgeScore.getOrElse(k, tokenJaccard(s"${memberCards(i).title} ${memberCards(i).claim}", s"${memberCards(j).title} ${memberCards(j).claim}"))
            val avgSim = if internalScores.nonEmpty then internalScores.sum / internalScores.size else 0.0
            val pJudgs = (for
              i <- memberCards.indices
              j <- (i + 1) until memberCards.size
              jObj <- edgeJudg.get(canonicalPair(memberCards(i).cardId, memberCards(j).cardId))
            yield jObj).toList
            val gKey = memberCards.map(_.cardId).sorted.mkString("::")
            groups += RawBottomUpGroup(
              groupKey = gKey,
              contentHash = groupContentHash(memberCards),
              cards = memberCards,
              avgSimilarity = avgSim,
              pairJudgments = pJudgs
            )

      groups.toList

  /**
   * Shared deterministic partitioning of candidate pairs into conflicts, distinct pairs, and merge edges.
   * Used identically by both `analyze()` and `runLocalSemanticReview()` so Bottom-Up group keys ALWAYS match the cache!
   */
  private def partitionScoredPairs(
      scoredPairs: List[ScoredPair],
      validPairs: Map[(String, String), SemanticPairJudgment],
      existingConflictKeys: scala.collection.mutable.Set[(String, String)]
  ): (
      List[ConflictCandidatePair],
      List[DistinctReviewedPair],
      List[(String, String, Double, Option[SemanticPairJudgment])]
  ) =
    val conflicts = scala.collection.mutable.ListBuffer.empty[ConflictCandidatePair]
    val distincts = scala.collection.mutable.ListBuffer.empty[DistinctReviewedPair]
    val mergeEdges = scala.collection.mutable.ListBuffer.empty[(String, String, Double, Option[SemanticPairJudgment])]

    for sp <- scoredPairs do
      val key = (sp.cardA.cardId, sp.cardB.cardId)
      if !existingConflictKeys.contains(key) then
        validPairs.get(key) match
          case Some(j) =>
            j.relation match
              case "merge_candidate" =>
                mergeEdges += ((sp.cardA.cardId, sp.cardB.cardId, sp.score, Some(j)))
              case "conflict" | "condition_difference" =>
                existingConflictKeys += key
                conflicts += ConflictCandidatePair(
                  pairId = s"conf-${sp.cardA.cardId.takeRight(4)}-${sp.cardB.cardId.takeRight(4)}",
                  cardA = sp.cardA,
                  cardB = sp.cardB,
                  similarity = sp.score,
                  reason = j.rationale,
                  alreadyMarkedContested = false,
                  relationType = j.relation,
                  comparisonConditions = j.comparisonConditions,
                  analyzedByLlm = true
                )
              case "distinct" =>
                distincts += DistinctReviewedPair(
                  pairId = s"dist-${sp.cardA.cardId.takeRight(4)}-${sp.cardB.cardId.takeRight(4)}",
                  cardA = sp.cardA,
                  cardB = sp.cardB,
                  similarity = sp.score,
                  rationale = j.rationale,
                  comparisonConditions = j.comparisonConditions
                )
              case _ => ()
          case None =>
            if sp.score >= 0.30 then
              val polarityDiff = hasNegationCue(sp.cardA.claim) != hasNegationCue(sp.cardB.claim)
              if polarityDiff then
                existingConflictKeys += key
                conflicts += ConflictCandidatePair(
                  pairId = s"conf-${sp.cardA.cardId.takeRight(4)}-${sp.cardB.cardId.takeRight(4)}",
                  cardA = sp.cardA,
                  cardB = sp.cardB,
                  similarity = sp.score,
                  reason = f"임베딩/어휘 유사도 ${sp.score}%.2f + 부정/반대 표현 차이 감지 (상단 '로컬 LLM 의미 분석'을 실행하면 구체적 이유를 생성합니다)",
                  alreadyMarkedContested = false,
                  relationType = "heuristic_conflict",
                  comparisonConditions = s"A: ${sp.cardA.conditions} / B: ${sp.cardB.conditions}",
                  analyzedByLlm = false
                )
              else if sp.score >= 0.35 then
                mergeEdges += ((sp.cardA.cardId, sp.cardB.cardId, sp.score, None))

    (conflicts.toList, distincts.toList, mergeEdges.toList)

  /**
   * Two-stage bounded local-LLM semantic review (Ollama):
   * Stage 1: Pairwise semantic classification (`m1_consolidation_review.j2`) on unanalyzed pairs
   * Stage 2: Holistic bottom-up group analysis (`m1_cluster_consolidation.j2`) on the EXACT groups `analyze()` displays!
   */
  def runLocalSemanticReview(
      activeCards: List[KnowledgeCard],
      dismissedPairs: Set[(String, String)],
      retriever: SemanticCardRetriever,
      cache: SemanticConsolidationCache,
      promptRenderer: PromptRenderer,
      llmClient: LlmClient,
      modelName: String,
      forceRefresh: Boolean = false,
      maxPairsPerRun: Int = 20,
      maxGroupsPerRun: Int = 10
  ): Either[String, (Int, Int, Int)] =
    val byId        = activeCards.map(c => c.cardId -> c).toMap
    val scoredPairs = collectCandidatePairs(activeCards, dismissedPairs, retriever, minScore = 0.25)
    if scoredPairs.isEmpty then Right((0, 0, 0))
    else
      val env          = cache.loadEnvelope()
      val updatedPairs = scala.collection.mutable.Map.from(env.pairs)
      val updatedClus  = scala.collection.mutable.Map.from(env.clusters)
      var newlyPairs   = 0
      var newlyGroups  = 0
      var lastError: Option[String] = None

      // Stage 1: Filter unanalyzed pairs FIRST, then cap batch per run so repeat clicks progress through ALL pairs!
      val targetPairs =
        (if forceRefresh then scoredPairs
         else scoredPairs.filterNot(sp => updatedPairs.get(sp.cacheKey).exists(_.contentHash == sp.contentHash)))
          .take(maxPairsPerRun)

      for batch <- targetPairs.grouped(5) do
        val batchById = batch.zipWithIndex.map { case (sp, i) => s"pair-${i + 1}" -> sp }.toMap
        val pairsText = batch.zipWithIndex.map { case (sp, i) =>
          val pid = s"pair-${i + 1}"
          s"""[$pid] (similarity=${f"${sp.score}%.2f"})
             |  Card A (${sp.cardA.cardId} | ${sp.cardA.citation.shortLabel}):
             |    Title: ${sp.cardA.title}
             |    Claim: ${sp.cardA.claim}
             |    Conditions: ${sp.cardA.conditions}
             |    Limits: ${sp.cardA.limits}
             |  Card B (${sp.cardB.cardId} | ${sp.cardB.citation.shortLabel}):
             |    Title: ${sp.cardB.title}
             |    Claim: ${sp.cardB.claim}
             |    Conditions: ${sp.cardB.conditions}
             |    Limits: ${sp.cardB.limits}""".stripMargin
        }.mkString("\n\n")

        promptRenderer.renderFile("prompts/m1_consolidation_review.j2", Map("pairs_text" -> ujson.Str(pairsText))) match
          case Left(err) => lastError = Some(err)
          case Right(renderedPrompt) =>
            llmClient.generate(renderedPrompt, modelOverride = Option(modelName).filter(_.nonEmpty)) match
              case Left(err) => lastError = Some(err)
              case Right(raw) =>
                parseSemanticJudgments(raw, batchById, modelName) match
                  case Left(err) => lastError = Some(err)
                  case Right(judgments) =>
                    for (cacheKey, j) <- judgments do
                      updatedPairs.put(cacheKey, j)
                      newlyPairs += 1

      // Stage 2: Build the EXACT same Bottom-Up groups as `analyze()` using ALL scoredPairs + updatedPairs!
      val conflictKeySet = scala.collection.mutable.Set.empty[(String, String)]
      for
        card <- activeCards
        otherId <- card.conflictsWithCardIds
        if byId.contains(otherId)
      do
        val key = canonicalPair(card.cardId, otherId)
        if !dismissedPairs.contains(key) then conflictKeySet += key

      val validPairsNow = scoredPairs.flatMap { sp =>
        updatedPairs.get(sp.cacheKey).filter(_.contentHash == sp.contentHash).map(j => (sp.cardA.cardId, sp.cardB.cardId) -> j)
      }.toMap

      val (_, _, mergeEdges) = partitionScoredPairs(scoredPairs, validPairsNow, conflictKeySet)
      val bottomUpGroups     = buildBottomUpGroups(mergeEdges, byId, maxGroupSize = MaxGroupSize)
      val targetGroups =
        (if forceRefresh then bottomUpGroups
         else bottomUpGroups.filterNot(g => updatedClus.get(g.groupKey).exists(_.contentHash == g.contentHash)))
          .take(maxGroupsPerRun)

      for g <- targetGroups do
        analyzeSingleGroupWithLlm(g, promptRenderer, llmClient, modelName) match
          case Left(err) => lastError = Some(err)
          case Right(cj) =>
            updatedClus.put(g.groupKey, cj)
            newlyGroups += 1

      if newlyPairs > 0 || newlyGroups > 0 then
        cache.saveEnvelope(ConsolidationCacheEnvelope(updatedPairs.toMap, updatedClus.toMap))
        Right((newlyPairs, newlyGroups, scoredPairs.size))
      else if targetPairs.isEmpty && targetGroups.isEmpty then
        Right((0, 0, scoredPairs.size))
      else
        Left(lastError.getOrElse("로컬 LLM에서 유효한 의미 판정 결과를 받지 못했습니다."))

  /** Analyze one specific Bottom-Up group of cards immediately via local LLM and cache the result. */
  def analyzeSpecificGroup(
      cards: List[KnowledgeCard],
      cache: SemanticConsolidationCache,
      promptRenderer: PromptRenderer,
      llmClient: LlmClient,
      modelName: String
  ): Either[String, SemanticClusterJudgment] =
    val ordered = cards.distinctBy(_.cardId).sortBy(_.cardId).take(MaxGroupSize)
    if ordered.size < 2 then Left("그룹 분석에는 최소 2장의 카드가 필요합니다.")
    else
      val group = RawBottomUpGroup(
        groupKey = ordered.map(_.cardId).mkString("::"),
        contentHash = groupContentHash(ordered),
        cards = ordered,
        avgSimilarity = 0.0,
        pairJudgments = Nil
      )
      analyzeSingleGroupWithLlm(group, promptRenderer, llmClient, modelName).map { cj =>
        val env = cache.loadEnvelope()
        cache.saveEnvelope(env.copy(clusters = env.clusters + (group.groupKey -> cj)))
        cj
      }

  private def analyzeSingleGroupWithLlm(
      g: RawBottomUpGroup,
      promptRenderer: PromptRenderer,
      llmClient: LlmClient,
      modelName: String
  ): Either[String, SemanticClusterJudgment] =
    val cardsText = g.cards.zipWithIndex.map { case (c, idx) =>
      s"""[Card ${idx + 1}] card_id: ${c.cardId}
         |  Citation: ${c.citation.shortLabel}
         |  Title: ${c.title}
         |  Claim: ${c.claim}
         |  Conditions: ${c.conditions}
         |  Limits: ${c.limits}
         |  Labels: ${c.labels.mkString(", ")}
         |  Existing Embedded Sub-cards: ${c.reinforcements.size}""".stripMargin
    }.mkString("\n\n")

    for
      renderedPrompt <- promptRenderer.renderFile("prompts/m1_cluster_consolidation.j2", Map("group_cards_text" -> ujson.Str(cardsText)))
      raw            <- llmClient.generate(renderedPrompt, modelOverride = Option(modelName).filter(_.nonEmpty))
      cj             <- parseClusterJudgment(raw, g, modelName)
    yield cj

  private def parseClusterJudgment(
      raw: String,
      group: RawBottomUpGroup,
      modelName: String
  ): Either[String, SemanticClusterJudgment] =
    JsonExtractHelper.extractJson(raw).flatMap { jsonText =>
      try
        val js = ujson.read(jsonText)
        js match
          case ujson.Obj(m) =>
            val validIds = group.cards.map(_.cardId).toSet
            val theme    = optStr(m, "cluster_theme")
            val rawVerd  = optStr(m, "merge_verdict").toLowerCase
            val verdict  = if AllowedMergeVerdicts.contains(rawVerd) then rawVerd else "partial_merge"
            val canMerge = m.get("can_merge_together").flatMap(_.boolOpt).getOrElse(verdict != "keep_separate")
            val rawRec   = optStr(m, "recommended_primary_id")
            val recPrimary =
              if validIds.contains(rawRec) then rawRec
              else group.cards.head.cardId
            val primaryReason = optStr(m, "primary_reason")
            val groupSummary  = optStr(m, "group_summary")
            val similarities  = optStrList(m.get("similarities")).take(5)
            val diffCautions  = optStrList(m.get("differences_or_cautions")).take(4)
            val groupRat      = optStr(m, "group_rationale")
            val compConds     = optStr(m, "comparison_conditions")
            val titleCands    = optStrList(m.get("title_candidates")).distinct.take(3)

            val notes = m.get("member_notes") match
              case Some(ujson.Arr(xs)) =>
                xs.flatMap {
                  case ujson.Obj(nm) =>
                    val cid    = optStr(nm, "card_id")
                    val rawAct = optStr(nm, "action").toLowerCase
                    val act =
                      if AllowedMemberActions.contains(rawAct) then rawAct
                      else if cid == recPrimary then "primary"
                      else if verdict == "keep_separate" then "keep_separate"
                      else "merge"
                    val role   = optStr(nm, "relation_role")
                    val reason = optStr(nm, "reason")
                    if validIds.contains(cid) then Some(ClusterMemberNote(cid, act, reason, role))
                    else None
                  case _ => None
                }.toList
              case _ => Nil

            if theme.isEmpty && groupSummary.isEmpty && similarities.isEmpty && primaryReason.isEmpty then
              Left("로컬 LLM 그룹 판정 JSON에 cluster_theme / group_summary / similarities가 비어 있습니다.")
            else
              Right(
                SemanticClusterJudgment(
                  groupKey = group.groupKey,
                  contentHash = group.contentHash,
                  clusterTheme = theme,
                  mergeVerdict = verdict,
                  canMergeTogether = canMerge,
                  recommendedPrimaryCardId = recPrimary,
                  primaryReason = primaryReason,
                  groupRationale = if groupRat.nonEmpty then groupRat else groupSummary,
                  comparisonConditions = compConds,
                  memberNotes = notes,
                  modelName = modelName,
                  groupSummary = groupSummary,
                  similarities = similarities,
                  differencesOrCautions = diffCautions,
                  titleCandidates = titleCands
                )
              )
          case _ => Left("그룹 판정 응답은 JSON 객체({ ... })여야 합니다.")
      catch
        case ex: Exception => Left(s"그룹 의미 판정 JSON 파싱 실패: ${ex.getMessage}")
    }

  private def parseSemanticJudgments(
      raw: String,
      batchById: Map[String, ScoredPair],
      modelName: String
  ): Either[String, List[(String, SemanticPairJudgment)]] =
    JsonExtractHelper.extractJson(raw).flatMap { jsonText =>
      try
        val js = ujson.read(jsonText)
        val arrOpt: Option[List[ujson.Value]] = js match
          case ujson.Obj(m) => m.get("judgments").collect { case ujson.Arr(xs) => xs.toList }
          case ujson.Arr(xs) => Some(xs.toList)
          case _             => None
        arrOpt match
          case None => Left("로컬 LLM 응답 JSON에 'judgments' 배열이 없습니다.")
          case Some(items) =>
            val out = items.flatMap {
              case ujson.Obj(m) =>
                val pid = optStr(m, "pair_id")
                batchById.get(pid).map { sp =>
                  val rawRel = optStr(m, "relation").toLowerCase
                  val rel    = if AllowedRelations.contains(rawRel) then rawRel else "distinct"
                  val rat    = optStr(m, "rationale")
                  val cond   = optStr(m, "comparison_conditions")
                  val recRaw = optStr(m, "recommended_primary").toLowerCase
                  val recId = recRaw match
                    case "card_a" => sp.cardA.cardId
                    case "card_b" => sp.cardB.cardId
                    case _        => ""
                  sp.cacheKey -> SemanticPairJudgment(
                    cardIdA = sp.cardA.cardId,
                    cardIdB = sp.cardB.cardId,
                    contentHash = sp.contentHash,
                    relation = rel,
                    rationale = rat,
                    comparisonConditions = cond,
                    recommendedPrimaryCardId = recId,
                    modelName = modelName
                  )
                }
              case _ => None
            }
            if out.isEmpty then Left("파싱 가능한 pair_id 의미 판정 항목이 없습니다.")
            else Right(out)
      catch
        case ex: Exception => Left(s"로컬 LLM 의미 판정 JSON 파싱 실패: ${ex.getMessage}")
    }

  private def optStr(m: collection.Map[String, ujson.Value], k: String): String =
    m.get(k).flatMap(_.strOpt).map(_.trim).getOrElse("")

  private def optStrList(vOpt: Option[ujson.Value]): List[String] = vOpt match
    case Some(ujson.Arr(xs)) => xs.flatMap(_.strOpt).map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case Some(ujson.Str(s))  => s.replace("\r\n", "\n").split("\n").map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).toList
    case _                   => Nil

  private def collectCandidatePairs(
      activeCards: List[KnowledgeCard],
      dismissedPairs: Set[(String, String)],
      retriever: SemanticCardRetriever,
      minScore: Double
  ): List[ScoredPair] =
    val byId      = activeCards.map(c => c.cardId -> c).toMap
    val pairScore = scala.collection.mutable.Map.empty[(String, String), Double]

    for card <- activeCards do
      val query  = s"${card.title} ${card.claim} ${card.labels.mkString(" ")}"
      val others = activeCards.filterNot(_.cardId == card.cardId)
      val hits   = retriever.search(query, others, topK = 5)
      for hit <- hits do
        val key = canonicalPair(card.cardId, hit.cardId)
        if !dismissedPairs.contains(key) then
          val other      = byId(hit.cardId)
          val lexOverlap = tokenJaccard(s"${card.title} ${card.claim}", s"${other.title} ${other.claim}")
          val combined   = math.max(hit.score, lexOverlap)
          val prev       = pairScore.getOrElse(key, 0.0)
          if combined > prev then pairScore.put(key, combined)

    pairScore.toList
      .filter(_._2 >= minScore)
      .sortBy(-_._2)
      .map { case ((idA, idB), score) =>
        val cA = byId(idA)
        val cB = byId(idB)
        ScoredPair(
          cardA = cA,
          cardB = cB,
          score = score,
          cacheKey = s"$idA::$idB",
          contentHash = pairContentHash(cA, cB)
        )
      }

  private def pairContentHash(a: KnowledgeCard, b: KnowledgeCard): String =
    val payload = s"${a.title}|${a.claim}|${a.conditions}|${a.limits}||${b.title}|${b.claim}|${b.conditions}|${b.limits}"
    sha256Short(payload)

  private def groupContentHash(cards: List[KnowledgeCard]): String =
    val payload = "v3|" + cards
      .sortBy(_.cardId)
      .map(c => s"${c.cardId}|${c.title}|${c.claim}|${c.conditions}|${c.limits}")
      .mkString("||")
    sha256Short(payload)

  private def sha256Short(payload: String): String =
    MessageDigest
      .getInstance("SHA-256")
      .digest(payload.getBytes(StandardCharsets.UTF_8))
      .take(8)
      .map(byte => f"${byte & 0xff}%02x")
      .mkString

  private def canonicalPair(a: String, b: String): (String, String) =
    if a <= b then (a, b) else (b, a)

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
