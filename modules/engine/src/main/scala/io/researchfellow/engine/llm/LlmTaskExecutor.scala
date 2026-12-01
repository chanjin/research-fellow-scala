package io.researchfellow.engine.llm

import io.researchfellow.engine.dsl.{ExecutionMode, LlmExecutionPolicy, LlmTaskSpec}
import io.researchfellow.engine.prompt.PromptRenderer

trait LlmOutputParser:
  def parseAndValidate(raw: String, inputs: Map[String, ujson.Value]): Either[String, ujson.Value]

enum LlmTaskOutcome:
  case Completed(parsed: ujson.Value, raw: String, attempts: Int, source: String)
  case AwaitingExternalLlm(taskId: String, stage: String, renderedPrompt: String, message: String)
  case Failed(stage: String, reason: String, attempts: Int, renderedPrompt: String)

class LlmTaskExecutor(
    renderer: PromptRenderer,
    policy: LlmExecutionPolicy,
    client: LlmClient,
    parsers: Map[String, LlmOutputParser]
):
  def execute(
      task: LlmTaskSpec,
      state: Map[String, ujson.Value],
      modeOverride: Option[ExecutionMode] = None,
      manualResponse: Option[String] = None
  ): LlmTaskOutcome =
    val parser = parsers.get(task.parserId) match
      case Some(p) => p
      case None =>
        return LlmTaskOutcome.Failed(task.stage, s"No parser registered for id '${task.parserId}'", 0, "")

    val resolvedInputs = task.inputMappings.map { case (templateVar, stateKey) =>
      templateVar -> state.getOrElse(stateKey, ujson.Null)
    }

    val missingKeys = resolvedInputs.collect { case (k, ujson.Null) => k }.toList
    if missingKeys.nonEmpty then
      return LlmTaskOutcome.Failed(
        task.stage,
        s"Missing required LLM task inputs: ${missingKeys.mkString(", ")}",
        0,
        ""
      )

    val renderedPrompt = renderer.renderFile(task.promptPath, resolvedInputs) match
      case Right(p)  => p
      case Left(err) => return LlmTaskOutcome.Failed(task.stage, err, 0, "")

    // Manual external LLM response supplied -> run the exact same deterministic parser & validator
    manualResponse.map(_.trim).filter(_.nonEmpty) match
      case Some(rawManual) =>
        parser.parseAndValidate(rawManual, resolvedInputs) match
          case Right(parsed) => LlmTaskOutcome.Completed(parsed, rawManual, attempts = 1, source = "manual")
          case Left(err)     => LlmTaskOutcome.Failed(task.stage, s"외부 LLM 응답 검증 실패: $err", 1, renderedPrompt)

      case None =>
        val effectiveMode = modeOverride.getOrElse(policy.modeFor(task.stage))
        effectiveMode match
          case ExecutionMode.ExternalManual =>
            LlmTaskOutcome.AwaitingExternalLlm(
              taskId = task.id,
              stage = task.stage,
              renderedPrompt = renderedPrompt,
              message = "이 단계는 현재 실행 정책(external_manual)에 따라 외부 LLM 응답을 대기합니다. 아래 프롬프트를 실행하고 응답을 붙여 넣으세요."
            )

          case ExecutionMode.Local =>
            runLocalWithRetry(task, parser, renderedPrompt, resolvedInputs)

  private def runLocalWithRetry(
      task: LlmTaskSpec,
      parser: LlmOutputParser,
      renderedPrompt: String,
      inputs: Map[String, ujson.Value]
  ): LlmTaskOutcome =
    val maxAttempts = math.max(1, task.maxAttempts)
    var attempt     = 0
    var lastError   = "Unknown LLM execution error"

    while attempt < maxAttempts do
      attempt += 1
      client.generate(renderedPrompt) match
        case Left(err) =>
          lastError = err
        case Right(raw) =>
          parser.parseAndValidate(raw, inputs) match
            case Right(parsed) =>
              return LlmTaskOutcome.Completed(parsed, raw, attempts = attempt, source = "local_llm")
            case Left(parseErr) =>
              lastError = s"Attempt $attempt parser/validation failed: $parseErr"

    LlmTaskOutcome.Failed(task.stage, lastError, attempt, renderedPrompt)
