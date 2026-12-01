package io.researchfellow.engine.dsl

import org.yaml.snakeyaml.{LoaderOptions, Yaml}
import org.yaml.snakeyaml.constructor.SafeConstructor

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

object YamlHelper:
  def parseFile(path: Path): Either[String, Map[String, Any]] =
    try
      val content = Files.readString(path, StandardCharsets.UTF_8)
      parseString(content)
    catch
      case ex: Exception => Left(s"Failed to read YAML file $path: ${ex.getMessage}")

  def parseString(content: String): Either[String, Map[String, Any]] =
    try
      val yaml = new Yaml(new SafeConstructor(new LoaderOptions()))
      val loaded = yaml.load[Any](content)
      asMap(loaded).toRight("YAML root must be a mapping")
    catch
      case ex: Exception => Left(s"Invalid YAML syntax: ${ex.getMessage}")

  def asMap(value: Any): Option[Map[String, Any]] = value match
    case m: java.util.Map[?, ?] =>
      Some(m.asScala.map { case (k, v) => String.valueOf(k) -> v.asInstanceOf[Any] }.toMap)
    case m: Map[?, ?] =>
      Some(m.map { case (k, v) => String.valueOf(k) -> v.asInstanceOf[Any] })
    case _ => None

  def asList(value: Any): List[Any] = value match
    case l: java.util.List[?] => l.asScala.map(_.asInstanceOf[Any]).toList
    case l: Seq[?]            => l.map(_.asInstanceOf[Any]).toList
    case _                    => Nil

  def optString(map: Map[String, Any], key: String): Option[String] =
    map.get(key).flatMap {
      case null => None
      case v =>
        val s = String.valueOf(v).trim
        if s.isEmpty then None else Some(s)
    }

  def reqString(map: Map[String, Any], key: String, context: String): Either[String, String] =
    optString(map, key).toRight(s"Missing required string field '$key' in $context")

  def optInt(map: Map[String, Any], key: String): Option[Int] =
    map.get(key).flatMap {
      case n: Number => Some(n.intValue())
      case s: String => s.trim.toIntOption
      case _         => None
    }

  def stringList(map: Map[String, Any], key: String): List[String] =
    map.get(key).map(asList).getOrElse(Nil).map(v => String.valueOf(v).trim).filter(_.nonEmpty)

  def stringMap(map: Map[String, Any], key: String): Map[String, String] =
    map
      .get(key)
      .flatMap(asMap)
      .getOrElse(Map.empty)
      .map { case (k, v) => k -> String.valueOf(v).trim }
