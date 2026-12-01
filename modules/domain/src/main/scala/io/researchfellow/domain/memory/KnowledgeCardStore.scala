package io.researchfellow.domain.memory

import io.researchfellow.domain.model.{CardTombstone, KnowledgeCard}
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
    Files.writeString(
      jsonlPath,
      write(tombstone) + "\n",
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

      val lines = Files.readAllLines(jsonlPath, StandardCharsets.UTF_8).asScala
      for line <- lines.map(_.trim).filter(_.nonEmpty) do
        val js = ujson.read(line)
        if js.obj.get("recordType").exists(_.str == "tombstone") then
          tombstones += js.obj("cardId").str
        else
          val card = read[KnowledgeCard](js)
          cards.put(card.cardId, card)

      cards.values.filterNot(c => tombstones.contains(c.cardId)).toList.reverse
  }
