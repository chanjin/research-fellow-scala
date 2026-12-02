package io.researchfellow.domain.memory

import io.researchfellow.domain.model.{CardTombstone, KnowledgeCard, LabelNormalizer}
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

  def listActive(): List[KnowledgeCard] = synchronized {
    if !Files.isRegularFile(jsonlPath) then Nil
    else
      val cards      = scala.collection.mutable.LinkedHashMap.empty[String, KnowledgeCard]
      val tombstones = scala.collection.mutable.Set.empty[String]
      val aliases    = scala.collection.mutable.Map.empty[String, String]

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
        .map(c => c.copy(labels = c.labels.map(resolveAlias).filter(_.nonEmpty).distinct))
        .toList
        .reverse
  }
