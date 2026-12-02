package io.researchfellow.engine.dsl

import java.nio.file.Path

enum ExecutionMode(val value: String):
  case ExternalManual extends ExecutionMode("external_manual")
  case Local          extends ExecutionMode("local")

object ExecutionMode:
  def fromString(raw: String): Option[ExecutionMode] =
    ExecutionMode.values.find(_.value == raw.trim.toLowerCase)

final case class OllamaConfig(
    baseUrl: String,
    model: String,
    timeoutSeconds: Int,
    embeddingModel: String = "nomic-embed-text"
)

final case class LlmExecutionPolicy(
    profile: String,
    defaultMode: ExecutionMode,
    ollama: OllamaConfig,
    stages: Map[String, ExecutionMode]
):
  def modeFor(stage: String): ExecutionMode =
    stages.getOrElse(stage, defaultMode)

final case class LlmTaskProduces(
    parsedKey: String,
    rawKey: String,
    sourceKey: String
)

final case class LlmTaskSpec(
    id: String,
    stage: String,
    description: String,
    promptPath: String,
    inputMappings: Map[String, String],
    maxAttempts: Int,
    outputFormat: String,
    parserId: String,
    validatorId: Option[String],
    produces: LlmTaskProduces
)

object LlmExecutionPolicyLoader:
  def loadFile(path: Path): Either[String, LlmExecutionPolicy] =
    YamlHelper.parseFile(path).flatMap(parse)

  def parse(raw: Map[String, Any]): Either[String, LlmExecutionPolicy] =
    val profile = YamlHelper.optString(raw, "profile").getOrElse("default")
    val defaultMode = YamlHelper
      .optString(raw, "default")
      .flatMap(ExecutionMode.fromString)
      .getOrElse(ExecutionMode.ExternalManual)

    val ollamaMap = raw.get("ollama").flatMap(YamlHelper.asMap).getOrElse(Map.empty)
    val ollama = OllamaConfig(
      baseUrl = YamlHelper.optString(ollamaMap, "base_url").getOrElse("http://localhost:11434"),
      model = YamlHelper.optString(ollamaMap, "model").getOrElse("gemma4:e4b"),
      timeoutSeconds = YamlHelper.optInt(ollamaMap, "timeout_seconds").getOrElse(120),
      embeddingModel = YamlHelper.optString(ollamaMap, "embedding_model").getOrElse("nomic-embed-text")
    )

    val stages = YamlHelper.stringMap(raw, "stages").flatMap { case (k, v) =>
      ExecutionMode.fromString(v).map(k -> _)
    }

    Right(LlmExecutionPolicy(profile, defaultMode, ollama, stages))

object LlmTaskLoader:
  val TaskVersion = "ajd-llm-task/v0.1"

  def loadFile(path: Path): Either[String, LlmTaskSpec] =
    YamlHelper.parseFile(path).flatMap(parse)

  def parse(raw: Map[String, Any]): Either[String, LlmTaskSpec] =
    for
      version <- YamlHelper.reqString(raw, "task", "llm task")
      _ <- Either.cond(version == TaskVersion, (), s"Expected task='$TaskVersion', got '$version'")
      id     <- YamlHelper.reqString(raw, "id", "llm task")
      stage  <- YamlHelper.reqString(raw, "stage", s"llm task '$id'")
      prompt <- YamlHelper.reqString(raw, "prompt", s"llm task '$id'")
      outputMap <- raw.get("output").flatMap(YamlHelper.asMap).toRight(s"Missing 'output' block in llm task '$id'")
      parserId  <- YamlHelper.reqString(outputMap, "parser", s"llm task '$id' output")
    yield
      val execMap = raw.get("execution").flatMap(YamlHelper.asMap).getOrElse(Map.empty)
      val producesMap = YamlHelper.stringMap(outputMap, "produces")
      LlmTaskSpec(
        id = id,
        stage = stage,
        description = YamlHelper.optString(raw, "description").getOrElse(""),
        promptPath = prompt,
        inputMappings = YamlHelper.stringMap(raw, "inputs"),
        maxAttempts = YamlHelper.optInt(execMap, "max_attempts").getOrElse(3),
        outputFormat = YamlHelper.optString(outputMap, "format").getOrElse("text"),
        parserId = parserId,
        validatorId = YamlHelper.optString(outputMap, "validator"),
        produces = LlmTaskProduces(
          parsedKey = producesMap.getOrElse("parsed", "result"),
          rawKey = producesMap.getOrElse("raw", "raw_llm_output"),
          sourceKey = producesMap.getOrElse("source", "llm_source")
        )
      )
