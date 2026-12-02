package io.researchfellow.engine.prompt

import com.hubspot.jinjava.{Jinjava, JinjavaConfig}
import com.hubspot.jinjava.interpret.TemplateError

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import scala.jdk.CollectionConverters.*

class PromptRenderer(baseDir: Path):
  private val config: JinjavaConfig = JinjavaConfig
    .newBuilder()
    .withFailOnUnknownTokens(true)
    .withNestedInterpretationEnabled(false)
    .build()

  private val jinjava = new Jinjava(config)

  def renderFile(relativePromptPath: String, context: Map[String, ujson.Value]): Either[String, String] =
    val fullPath = baseDir.resolve(relativePromptPath).normalize()
    if !Files.isRegularFile(fullPath) then
      Left(s"Prompt template not found: $fullPath")
    else
      val template = Files.readString(fullPath, StandardCharsets.UTF_8)
      renderTemplate(template, context)

  def renderTemplate(template: String, context: Map[String, ujson.Value]): Either[String, String] =
    try
      val javaMap = new java.util.HashMap[String, Object]()
      context.foreach { case (k, v) => javaMap.put(k, toJavaObject(v)) }
      val result = jinjava.renderForResult(template, javaMap)
      val fatalErrors = result.getErrors.asScala.toList.filter { err =>
        err.getSeverity == TemplateError.ErrorType.FATAL ||
        err.getReason == TemplateError.ErrorReason.UNKNOWN ||
        err.getReason == TemplateError.ErrorReason.SYNTAX_ERROR
      }
      if fatalErrors.nonEmpty then
        Left("Prompt template rendering errors: " + fatalErrors.map(_.getMessage).mkString("; "))
      else
        Right(result.getOutput)
    catch
      case ex: Exception => Left(s"Prompt rendering failed: ${ex.getMessage}")

  private def toJavaObject(value: ujson.Value): Object = value match
    case ujson.Str(s)  => s
    case ujson.Num(n)  => if n.isWhole then java.lang.Long.valueOf(n.toLong) else java.lang.Double.valueOf(n)
    case ujson.Bool(b) => java.lang.Boolean.valueOf(b)
    case ujson.Null    => null
    case ujson.Arr(xs) =>
      val list = new java.util.ArrayList[Object](xs.size)
      xs.foreach(item => list.add(toJavaObject(item)))
      list
    case ujson.Obj(fields) =>
      val map = new java.util.HashMap[String, Object]()
      fields.foreach { case (k, v) => map.put(k, toJavaObject(v)) }
      map
