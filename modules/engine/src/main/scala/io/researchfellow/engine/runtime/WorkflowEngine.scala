package io.researchfellow.engine.runtime

import io.researchfellow.engine.dsl.{ExecutionMode, LlmTaskSpec, StepKind, StepSpec, WorkflowSpec}
import io.researchfellow.engine.ledger.{LedgerStore, PhenomenonRecord, RunStatus, WorkflowRunRecord}
import io.researchfellow.engine.llm.{LlmTaskExecutor, LlmTaskOutcome}

import java.util.UUID

final case class StepExecutionContext(
    runId: String,
    workflow: WorkflowSpec,
    step: StepSpec,
    state: Map[String, ujson.Value],
    modeOverride: Option[ExecutionMode],
    manualLlmResponse: Option[String]
)

enum CapabilityResult:
  case Produced(
      values: Map[String, ujson.Value],
      emittedPayloads: Map[String, ujson.Value] = Map.empty
  )
  case PauseForExternalLlm(
      taskId: String,
      stage: String,
      renderedPrompt: String,
      message: String
  )
  case Failed(reason: String)

trait CapabilityHandler:
  def execute(ctx: StepExecutionContext): CapabilityResult

class WorkflowEngine(
    val workflows: Map[String, WorkflowSpec],
    val llmTasks: Map[String, LlmTaskSpec],
    llmExecutor: LlmTaskExecutor,
    capabilities: Map[String, CapabilityHandler],
    val ledger: LedgerStore
):
  def start(
      workflowId: String,
      inputs: Map[String, ujson.Value],
      modeOverride: Option[ExecutionMode] = None
  ): Either[String, WorkflowRunRecord] =
    workflows.get(workflowId) match
      case None => Left(s"Unknown workflow: '$workflowId'")
      case Some(wf) =>
        val missingInputs = wf.inputs.filterNot(inputs.contains)
        if missingInputs.nonEmpty then
          Left(s"Missing required workflow inputs for '$workflowId': ${missingInputs.mkString(", ")}")
        else
          val now   = LedgerStore.nowIso()
          val runId = s"run-${UUID.randomUUID().toString.take(8)}"
          val initialRun = WorkflowRunRecord(
            runId = runId,
            workflowId = wf.id,
            status = RunStatus.Running,
            currentStepIndex = 0,
            currentStepId = wf.steps.head.id,
            context = inputs,
            pending = None,
            errorMessage = None,
            createdAt = now,
            updatedAt = now
          )
          ledger.saveRun(initialRun)
          Right(advance(wf, initialRun, modeOverride, manualLlmResponse = None))

  def resumeWithExternalLlm(
      runId: String,
      rawResponse: String
  ): Either[String, WorkflowRunRecord] =
    for
      run <- ledger.getRun(runId).toRight(s"Workflow run '$runId' not found")
      _   <- Either.cond(run.status == RunStatus.AwaitingExternalLlm, (), s"Run '$runId' is not awaiting external LLM (status=${run.status.value})")
      wf  <- workflows.get(run.workflowId).toRight(s"Unknown workflow '${run.workflowId}'")
    yield advance(wf, run.copy(status = RunStatus.Running, errorMessage = None), modeOverride = None, manualLlmResponse = Some(rawResponse))

  def resumeWithInteraction(
      runId: String,
      resolutionValues: Map[String, ujson.Value]
  ): Either[String, WorkflowRunRecord] =
    for
      run <- ledger.getRun(runId).toRight(s"Workflow run '$runId' not found")
      _   <- Either.cond(run.status == RunStatus.AwaitingInteraction, (), s"Run '$runId' is not awaiting interaction (status=${run.status.value})")
      wf  <- workflows.get(run.workflowId).toRight(s"Unknown workflow '${run.workflowId}'")
      step = wf.steps(run.currentStepIndex)
      missing = step.produces.filterNot(resolutionValues.contains)
      _   <- Either.cond(missing.isEmpty, (), s"Interaction resolution missing required outputs: ${missing.mkString(", ")}")
    yield
      val mergedCtx = run.context ++ resolutionValues
      val nextIdx   = run.currentStepIndex + 1
      val resumed = run.copy(
        status = RunStatus.Running,
        currentStepIndex = nextIdx,
        currentStepId = if nextIdx < wf.steps.size then wf.steps(nextIdx).id else "completed",
        context = mergedCtx,
        pending = None,
        errorMessage = None,
        updatedAt = LedgerStore.nowIso()
      )
      ledger.saveRun(resumed)
      advance(wf, resumed, modeOverride = None, manualLlmResponse = None)

  private def advance(
      wf: WorkflowSpec,
      startRun: WorkflowRunRecord,
      modeOverride: Option[ExecutionMode],
      manualLlmResponse: Option[String]
  ): WorkflowRunRecord =
    var run         = startRun
    var manualReply = manualLlmResponse

    while run.currentStepIndex < wf.steps.size do
      val step = wf.steps(run.currentStepIndex)

      // Check optional `when` condition
      val guardPassed = step.when match
        case None => true
        case Some(flagName) =>
          run.context.get(flagName) match
            case Some(ujson.Bool(b)) => b
            case Some(ujson.Str(s))  => s.equalsIgnoreCase("true")
            case _                   => false

      if !guardPassed then
        val nextIdx = run.currentStepIndex + 1
        run = run.copy(
          currentStepIndex = nextIdx,
          currentStepId = if nextIdx < wf.steps.size then wf.steps(nextIdx).id else "completed",
          updatedAt = LedgerStore.nowIso()
        )
        ledger.saveRun(run)
      else
        step.kind match
          case StepKind.Interaction =>
            val interactionPayload = ujson.Obj(
              "step_id" -> step.id,
              "actor"   -> step.actor.getOrElse("researcher"),
              "purpose" -> step.purpose,
              "uses"    -> ujson.Obj.from(step.uses.required.flatMap(k => run.context.get(k).map(k -> _)))
            )
            val paused = run.copy(
              status = RunStatus.AwaitingInteraction,
              currentStepId = step.id,
              pending = Some(interactionPayload),
              updatedAt = LedgerStore.nowIso()
            )
            ledger.saveRun(paused)
            return paused

          case StepKind.Action | StepKind.Decision =>
            val ctx = StepExecutionContext(
              runId = run.runId,
              workflow = wf,
              step = step,
              state = run.context,
              modeOverride = modeOverride,
              manualLlmResponse = manualReply
            )
            val wasManualReply = manualReply.isDefined
            // Consume manual reply once on the paused step
            manualReply = None

            executeStep(ctx) match
              case CapabilityResult.PauseForExternalLlm(taskId, stage, prompt, msg) =>
                val pending = ujson.Obj(
                  "task_id" -> taskId,
                  "stage"   -> stage,
                  "prompt"  -> prompt,
                  "message" -> msg,
                  "step_id" -> step.id
                )
                val paused = run.copy(
                  status = RunStatus.AwaitingExternalLlm,
                  currentStepId = step.id,
                  pending = Some(pending),
                  errorMessage = None,
                  updatedAt = LedgerStore.nowIso()
                )
                ledger.saveRun(paused)
                return paused

              case CapabilityResult.Failed(reason) if wasManualReply =>
                // Keep paused in AwaitingExternalLlm so researcher can correct and re-submit
                val stillWaiting = run.copy(
                  status = RunStatus.AwaitingExternalLlm,
                  currentStepId = step.id,
                  errorMessage = Some(reason),
                  updatedAt = LedgerStore.nowIso()
                )
                ledger.saveRun(stillWaiting)
                return stillWaiting

              case CapabilityResult.Failed(reason) =>
                val failed = run.copy(
                  status = RunStatus.Failed,
                  currentStepId = step.id,
                  errorMessage = Some(reason),
                  updatedAt = LedgerStore.nowIso()
                )
                ledger.saveRun(failed)
                return failed

              case CapabilityResult.Produced(values, emittedPayloads) =>
                val updatedCtx = run.context ++ values
                // Record declared shared phenomena in SQLite ledger
                step.emits.foreach { emit =>
                  val payload = emittedPayloads.getOrElse(
                    emit.phenomenon,
                    ujson.Obj.from(step.produces.flatMap(k => updatedCtx.get(k).map(k -> _)))
                  )
                  ledger.recordPhenomenon(
                    PhenomenonRecord(
                      id = s"ph-${UUID.randomUUID().toString.take(8)}",
                      phenomenonType = emit.phenomenon,
                      sourceActor = step.actor.getOrElse(wf.agent),
                      targetActors = emit.to,
                      workflowRunId = run.runId,
                      payload = payload,
                      createdAt = LedgerStore.nowIso()
                    )
                  )
                }

                val nextIdx = run.currentStepIndex + 1
                run = run.copy(
                  currentStepIndex = nextIdx,
                  currentStepId = if nextIdx < wf.steps.size then wf.steps(nextIdx).id else "completed",
                  context = updatedCtx,
                  pending = None,
                  errorMessage = None,
                  updatedAt = LedgerStore.nowIso()
                )
                ledger.saveRun(run)

          case StepKind.Workflow =>
            val failed = run.copy(
              status = RunStatus.Failed,
              currentStepId = step.id,
              errorMessage = Some(s"Child workflow step '${step.id}' is not enabled in Step 1 skeleton yet"),
              updatedAt = LedgerStore.nowIso()
            )
            ledger.saveRun(failed)
            return failed

    val completed = run.copy(
      status = RunStatus.Completed,
      currentStepId = "completed",
      pending = None,
      updatedAt = LedgerStore.nowIso()
    )
    ledger.saveRun(completed)
    completed

  private def executeStep(ctx: StepExecutionContext): CapabilityResult =
    val capId = ctx.step.effectiveCapability
    capabilities.get(capId) match
      case Some(handler) => handler.execute(ctx)
      case None =>
        llmTasks.get(capId) match
          case Some(taskSpec) =>
            llmExecutor.execute(
              task = taskSpec,
              state = ctx.state,
              modeOverride = ctx.modeOverride,
              manualResponse = ctx.manualLlmResponse
            ) match
              case LlmTaskOutcome.Completed(parsed, raw, _, source) =>
                CapabilityResult.Produced(
                  values = Map(
                    taskSpec.produces.parsedKey -> parsed,
                    taskSpec.produces.rawKey    -> ujson.Str(raw),
                    taskSpec.produces.sourceKey -> ujson.Str(source)
                  )
                )
              case LlmTaskOutcome.AwaitingExternalLlm(taskId, stage, renderedPrompt, msg) =>
                CapabilityResult.PauseForExternalLlm(taskId, stage, renderedPrompt, msg)
              case LlmTaskOutcome.Failed(_, reason, _, _) =>
                CapabilityResult.Failed(reason)
          case None =>
            CapabilityResult.Failed(s"No Scala capability or declarative LLM task bound for '$capId'")
