package io.researchfellow.domain.memory

import io.researchfellow.domain.model.{CardReinforcement, CardTombstone, KnowledgeCard, LabelNormalizer}
import upickle.default.*

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, StandardOpenOption}
import scala.jdk.CollectionConverters.*

class KnowledgeCardStore(jsonlPath: Path):
  Files.createDirectories(jsonlPath.toAbsolutePath.getParent)

  def appendApproved(cards: List[KnowledgeCard]): Unit = synchronized {
    if cards.nonEmpty then
      val lines = cards.map(c => write(c) + "\n").mkString
      Files.writeString(
        jsonlPath,
        lines,
        StandardCharsets.UTF_8,
        StandardOpenOption.CREATE,
        StandardOpenOption.APPEND
      )
  }

  def appendTombstone(tombstone: CardTombstone): Unit = synchronized {
    val explicitObj = ujson.Obj(
      "recordType" -> "tombstone",
      "cardId"     -> tombstone.cardId,
      "reason"     -> tombstone.reason,
      "deletedAt"  -> tombstone.deletedAt
    )
    Files.writeString(
      jsonlPath,
      ujson.write(explicitObj) + "\n",
      StandardCharsets.UTF_8,
      StandardOpenOption.CREATE,
      StandardOpenOption.APPEND
    )
  }

  def appendLabelAlias(fromLabels: List[String], toLabel: String, recordedAt: String): Unit = synchronized {
    val target = LabelNormalizer.normalize(toLabel)
    val sources = fromLabels.map(LabelNormalizer.normalize).filter(s => s.nonEmpty && s != target).distinct
    if target.nonEmpty && sources.nonEmpty then
      val lines = sources.map { src =>
        val obj = ujson.Obj(
          "recordType" -> "label_alias",
          "from"       -> src,
          "to"         -> target,
          "recordedAt" -> recordedAt
        )
        ujson.write(obj) + "\n"
      }.mkString
      Files.writeString(
        jsonlPath,
        lines,
        StandardCharsets.UTF_8,
        StandardOpenOption.CREATE,
        StandardOpenOption.APPEND
      )
  }

  def appendReinforcement(targetCardId: String, reinforcement: CardReinforcement): Unit = synchronized {
    val explicitObj = ujson.Obj(
      "recordType"    -> "reinforcement",
      "targetCardId"  -> targetCardId,
      "reinforcement" -> writeJs(reinforcement)
    )
    Files.writeString(
      jsonlPath,
      ujson.write(explicitObj) + "\n",
      StandardCharsets.UTF_8,
      StandardOpenOption.CREATE,
      StandardOpenOption.APPEND
    )
  }

  def appendSynthesisUpdate(
      targetCardId: String,
      title: String,
      claim: String,
      conditions: String,
      limits: String,
      researcherNote: String,
      updatedAt: String
  ): Unit = synchronized {
    val explicitObj = ujson.Obj(
      "recordType"     -> "synthesis_update",
      "targetCardId"   -> targetCardId,
      "title"          -> title.trim,
      "claim"          -> claim.trim,
      "conditions"     -> conditions.trim,
      "limits"         -> limits.trim,
      "researcherNote" -> researcherNote.trim,
      "updatedAt"      -> updatedAt
    )
    Files.writeString(
      jsonlPath,
      ujson.write(explicitObj) + "\n",
      StandardCharsets.UTF_8,
      StandardOpenOption.CREATE,
      StandardOpenOption.APPEND
    )
  }

  def appendResearcherNote(targetCardId: String, note: String, updatedAt: String): Unit = synchronized {
    val explicitObj = ujson.Obj(
      "recordType"     -> "researcher_note",
      "targetCardId"   -> targetCardId,
      "researcherNote" -> note.trim,
      "updatedAt"      -> updatedAt
    )
    Files.writeString(
      jsonlPath,
      ujson.write(explicitObj) + "\n",
      StandardCharsets.UTF_8,
      StandardOpenOption.CREATE,
      StandardOpenOption.APPEND
    )
  }

  def appendConflictLink(cardIdA: String, cardIdB: String, note: String, recordedAt: String): Unit = synchronized {
    val explicitObj = ujson.Obj(
      "recordType" -> "conflict_link",
      "cardIdA"    -> cardIdA,
      "cardIdB"    -> cardIdB,
      "note"       -> note.trim,
      "recordedAt" -> recordedAt
    )
    Files.writeString(
      jsonlPath,
      ujson.write(explicitObj) + "\n",
      StandardCharsets.UTF_8,
      StandardOpenOption.CREATE,
      StandardOpenOption.APPEND
    )
  }

  def appendPairDismissal(cardIdA: String, cardIdB: String, reason: String, recordedAt: String): Unit = synchronized {
    val (a, b) = if cardIdA <= cardIdB then (cardIdA, cardIdB) else (cardIdB, cardIdA)
    val explicitObj = ujson.Obj(
      "recordType" -> "pair_dismissed",
      "cardIdA"    -> a,
      "cardIdB"    -> b,
      "reason"     -> reason.trim,
      "recordedAt" -> recordedAt
    )
    Files.writeString(
      jsonlPath,
      ujson.write(explicitObj) + "\n",
      StandardCharsets.UTF_8,
      StandardOpenOption.CREATE,
      StandardOpenOption.APPEND
    )
  }

  def listDismissedPairs(): Set[(String, String)] = synchronized {
    if !Files.isRegularFile(jsonlPath) then Set.empty
    else
      val dismissed = scala.collection.mutable.Set.empty[(String, String)]
      val lines     = Files.readAllLines(jsonlPath, StandardCharsets.UTF_8).asScala
      for line <- lines.map(_.trim).filter(_.nonEmpty) do
        val obj     = ujson.read(line).obj
        val recType = obj.get("recordType").flatMap(_.strOpt).getOrElse("")
        if recType == "pair_dismissed" then
          val a = obj.get("cardIdA").flatMap(_.strOpt).getOrElse("")
          val b = obj.get("cardIdB").flatMap(_.strOpt).getOrElse("")
          if a.nonEmpty && b.nonEmpty then
            dismissed += (if a <= b then (a, b) else (b, a))
      dismissed.toSet
  }

  def listActive(): List[KnowledgeCard] = synchronized {
    if !Files.isRegularFile(jsonlPath) then Nil
    else
      val cards          = scala.collection.mutable.LinkedHashMap.empty[String, KnowledgeCard]
      val tombstones     = scala.collection.mutable.Set.empty[String]
      val aliases        = scala.collection.mutable.Map.empty[String, String]
      val reinforcements = scala.collection.mutable.Map.empty[String, scala.collection.mutable.ListBuffer[CardReinforcement]]
      val conflictLinks  = scala.collection.mutable.Map.empty[String, scala.collection.mutable.LinkedHashSet[String]]
      val synthesisEdits = scala.collection.mutable.Map.empty[String, (String, String, String, String, String)]
      val noteEdits      = scala.collection.mutable.Map.empty[String, String]

      val lines = Files.readAllLines(jsonlPath, StandardCharsets.UTF_8).asScala
      for line <- lines.map(_.trim).filter(_.nonEmpty) do
        val js  = ujson.read(line)
        val obj = js.obj
        val recType = obj.get("recordType").flatMap(_.strOpt).getOrElse("")
        val isTombstone =
          recType == "tombstone" ||
            (obj.contains("deletedAt") && obj.contains("cardId") && !obj.contains("claim"))
        if isTombstone then
          tombstones += obj("cardId").str
        else if recType == "label_alias" then
          val from = LabelNormalizer.normalize(obj.get("from").flatMap(_.strOpt).getOrElse(""))
          val to   = LabelNormalizer.normalize(obj.get("to").flatMap(_.strOpt).getOrElse(""))
          if from.nonEmpty && to.nonEmpty && from != to then aliases.put(from, to)
        else if recType == "reinforcement" then
          val targetId = obj.get("targetCardId").flatMap(_.strOpt).getOrElse("")
          obj.get("reinforcement").foreach { rJs =>
            if targetId.nonEmpty then
              val r = read[CardReinforcement](rJs)
              reinforcements.getOrElseUpdate(targetId, scala.collection.mutable.ListBuffer.empty) += r
          }
        else if recType == "synthesis_update" then
          val targetId = obj.get("targetCardId").flatMap(_.strOpt).getOrElse("")
          if targetId.nonEmpty then
            val t = obj.get("title").flatMap(_.strOpt).map(_.trim).getOrElse("")
            val c = obj.get("claim").flatMap(_.strOpt).map(_.trim).getOrElse("")
            val cd = obj.get("conditions").flatMap(_.strOpt).map(_.trim).getOrElse("")
            val lm = obj.get("limits").flatMap(_.strOpt).map(_.trim).getOrElse("")
            val rn = obj.get("researcherNote").flatMap(_.strOpt).map(_.trim).getOrElse("")
            synthesisEdits.put(targetId, (t, c, cd, lm, rn))
            if rn.nonEmpty then noteEdits.put(targetId, rn)
        else if recType == "researcher_note" then
          val targetId = obj.get("targetCardId").flatMap(_.strOpt).getOrElse("")
          if targetId.nonEmpty then
            val rn = obj.get("researcherNote").flatMap(_.strOpt).map(_.trim).getOrElse("")
            noteEdits.put(targetId, rn)
        else if recType == "conflict_link" then
          val a = obj.get("cardIdA").flatMap(_.strOpt).getOrElse("")
          val b = obj.get("cardIdB").flatMap(_.strOpt).getOrElse("")
          if a.nonEmpty && b.nonEmpty && a != b then
            conflictLinks.getOrElseUpdate(a, scala.collection.mutable.LinkedHashSet.empty) += b
            conflictLinks.getOrElseUpdate(b, scala.collection.mutable.LinkedHashSet.empty) += a
        else if recType == "pair_dismissed" then
          ()
        else
          val card = read[KnowledgeCard](js)
          cards.put(card.cardId, card)

      def resolveAlias(lbl: String): String =
        var cur   = LabelNormalizer.normalize(lbl)
        val seen  = scala.collection.mutable.Set(cur)
        while aliases.contains(cur) && !seen.contains(aliases(cur)) do
          cur = aliases(cur)
          seen += cur
        cur

      cards.values
        .filterNot(c => tombstones.contains(c.cardId))
        .map { c =>
          val extraReinf      = reinforcements.get(c.cardId).map(_.toList).getOrElse(Nil)
          val mergedReinf     = (c.reinforcements ++ extraReinf).distinctBy(_.reinforcementId)
          val extraConflicts  = conflictLinks.get(c.cardId).map(_.toList).getOrElse(Nil)
          val mergedConflicts = (c.conflictsWithCardIds ++ extraConflicts).filterNot(tombstones.contains).distinct
          val effectiveStatus = if mergedConflicts.nonEmpty || c.status == "contested" then "contested" else "approved"
          val synthOpt        = synthesisEdits.get(c.cardId)
          val finalTitle      = synthOpt.map(_._1).filter(_.nonEmpty).getOrElse(c.title)
          val finalClaim      = synthOpt.map(_._2).filter(_.nonEmpty).getOrElse(c.claim)
          val finalConds      = synthOpt.map(_._3).filter(_.nonEmpty).getOrElse(c.conditions)
          val finalLimits     = synthOpt.map(_._4).filter(_.nonEmpty).getOrElse(c.limits)
          val finalNote       = noteEdits.getOrElse(c.cardId, c.researcherNote)
          c.copy(
            title = finalTitle,
            claim = finalClaim,
            conditions = finalConds,
            limits = finalLimits,
            labels = c.labels.map(resolveAlias).filter(_.nonEmpty).distinct,
            reinforcements = mergedReinf,
            conflictsWithCardIds = mergedConflicts,
            status = effectiveStatus,
            researcherNote = finalNote
          )
        }
        .toList
        .reverse
  }
