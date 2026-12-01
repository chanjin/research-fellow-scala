package io.researchfellow.engine.dsl

import java.nio.file.Path

enum StepKind(val value: String):
  case Action      extends StepKind("action")
  case Decision    extends StepKind("decision")
  case Interaction extends StepKind("interaction")
  case Workflow    extends StepKind("workflow")

object StepKind:
  def fromString(raw: String): Option[StepKind] =
    StepKind.values.find(_.value == raw.trim.toLowerCase)

final case class TriggerSpec(
    phenomenon: String,
    from: Option[String],
    condition: Option[String]
)

final case class MemorySpec(
    reads: List[String],
    writes: List[String]
)

final case class UsesSpec(
    required: List[String],
    optional: List[String]
)

final case class EmitSpec(
    phenomenon: String,
    to: List[String]
)

final case class StepSpec(
    id: String,
    kind: StepKind,
    capability: Option[String],
    actor: Option[String],
    authority: Option[String],
    when: Option[String],
    uses: UsesSpec,
    produces: List[String],
    emits: List[EmitSpec],
    purpose: String
):
  def effectiveCapability: String = capability.getOrElse(id)

final case class OutputsSpec(
    required: List[String],
    optional: List[String]
)

final case class WorkflowSpec(
    dsl: String,
    id: String,
    revision: Int,
    agent: String,
    realizes: List[String],
    purpose: String,
    trigger: Option[TriggerSpec],
    inputs: List[String],
    memory: MemorySpec,
    steps: List[StepSpec],
    outputs: OutputsSpec,
    completionCriteria: List[String],
    invariants: List[String]
)

object WorkflowLoader:
  val DslVersion = "ajd-workflow/v0.2"

  private val ForbiddenTopLevelKeys = Set("version", "responsibility", "evaluation", "optional_outputs")
  private val ForbiddenStepKeys     = Set("type", "handler", "performer", "reads", "writes", "semantics", "description", "optional_uses")

  def loadFile(path: Path): Either[List[String], WorkflowSpec] =
    YamlHelper.parseFile(path).left.map(List(_)).flatMap(parseAndValidate)

  def loadString(content: String): Either[List[String], WorkflowSpec] =
    YamlHelper.parseString(content).left.map(List(_)).flatMap(parseAndValidate)

  def parseAndValidate(raw: Map[String, Any]): Either[List[String], WorkflowSpec] =
    val errors = scala.collection.mutable.ListBuffer.empty[String]

    val badTopKeys = raw.keySet.intersect(ForbiddenTopLevelKeys)
    if badTopKeys.nonEmpty then
      errors += s"Forbidden v0.1 top-level keys in v0.2 workflow: ${badTopKeys.mkString(", ")}"

    val dsl = YamlHelper.optString(raw, "dsl").getOrElse("")
    if dsl != DslVersion then
      errors += s"Expected dsl='$DslVersion', got '$dsl'"

    val id = YamlHelper.optString(raw, "id").getOrElse {
      errors += "Missing required field 'id'"
      ""
    }
    val revision = YamlHelper.optInt(raw, "revision").getOrElse(1)
    val agent = YamlHelper.optString(raw, "agent").getOrElse {
      errors += "Missing required field 'agent'"
      ""
    }
    val realizes = YamlHelper.stringList(raw, "realizes")
    val purpose  = YamlHelper.optString(raw, "purpose").getOrElse("")

    val trigger = raw.get("trigger").flatMap(YamlHelper.asMap).map { t =>
      TriggerSpec(
        phenomenon = YamlHelper.optString(t, "phenomenon").getOrElse(""),
        from = YamlHelper.optString(t, "from"),
        condition = YamlHelper.optString(t, "condition")
      )
    }

    val inputs = YamlHelper.stringList(raw, "inputs")

    val memory = raw.get("memory").flatMap(YamlHelper.asMap) match
      case Some(m) => MemorySpec(YamlHelper.stringList(m, "reads"), YamlHelper.stringList(m, "writes"))
      case None    => MemorySpec(Nil, Nil)

    val rawSteps = raw.get("steps").map(YamlHelper.asList).getOrElse(Nil)
    if rawSteps.isEmpty then errors += s"Workflow '$id' must define at least one step"

    val steps = rawSteps.zipWithIndex.flatMap { case (entry, idx) =>
      YamlHelper.asMap(entry) match
        case None =>
          errors += s"Step #$idx must be a mapping"
          None
        case Some(sm) =>
          val badStepKeys = sm.keySet.intersect(ForbiddenStepKeys)
          if badStepKeys.nonEmpty then
            errors += s"Step #$idx contains forbidden v0.1 keys: ${badStepKeys.mkString(", ")}"

          val stepId = YamlHelper.optString(sm, "id").getOrElse {
            errors += s"Step #$idx missing required 'id'"
            s"step_$idx"
          }
          val kindOpt = YamlHelper.optString(sm, "kind").flatMap(StepKind.fromString)
          val kind = kindOpt.getOrElse {
            errors += s"Step '$stepId' has invalid or missing kind"
            StepKind.Action
          }
          val authority = YamlHelper.optString(sm, "authority")
          val actor     = YamlHelper.optString(sm, "actor")

          if kind == StepKind.Decision && authority.isEmpty then
            errors += s"Decision step '$stepId' requires 'authority'"
          if kind == StepKind.Interaction && actor.isEmpty then
            errors += s"Interaction step '$stepId' requires 'actor'"

          val uses = sm.get("uses").flatMap(YamlHelper.asMap) match
            case Some(um) => UsesSpec(YamlHelper.stringList(um, "required"), YamlHelper.stringList(um, "optional"))
            case None     => UsesSpec(Nil, Nil)

          val emits = sm.get("emits").map(YamlHelper.asList).getOrElse(Nil).flatMap { e =>
            YamlHelper.asMap(e).map { em =>
              EmitSpec(
                phenomenon = YamlHelper.optString(em, "phenomenon").getOrElse(""),
                to = YamlHelper.stringList(em, "to")
              )
            }
          }

          Some(
            StepSpec(
              id = stepId,
              kind = kind,
              capability = YamlHelper.optString(sm, "capability"),
              actor = actor,
              authority = authority,
              when = YamlHelper.optString(sm, "when"),
              uses = uses,
              produces = YamlHelper.stringList(sm, "produces"),
              emits = emits,
              purpose = YamlHelper.optString(sm, "purpose").getOrElse("")
            )
          )
    }

    val outputs = raw.get("outputs").flatMap(YamlHelper.asMap) match
      case Some(om) => OutputsSpec(YamlHelper.stringList(om, "required"), YamlHelper.stringList(om, "optional"))
      case None     => OutputsSpec(Nil, Nil)

    val completionCriteria = raw
      .get("completion")
      .flatMap(YamlHelper.asMap)
      .map(cm => YamlHelper.stringList(cm, "criteria"))
      .getOrElse(Nil)

    val invariants = YamlHelper.stringList(raw, "invariants")

    // Static data-flow check: every step's required uses must be available from inputs or prior produces
    val available = scala.collection.mutable.Set.from(inputs)
    val seenStepIds = scala.collection.mutable.Set.empty[String]
    for step <- steps do
      if !seenStepIds.add(step.id) then
        errors += s"Duplicate step id '${step.id}' in workflow '$id'"
      val missingUses = step.uses.required.filterNot(available.contains)
      if missingUses.nonEmpty then
        errors += s"Step '${step.id}' requires unavailable data: ${missingUses.mkString(", ")}"
      available ++= step.produces

    val missingOutputs = outputs.required.filterNot(available.contains)
    if missingOutputs.nonEmpty then
      errors += s"Workflow '$id' required outputs are never produced: ${missingOutputs.mkString(", ")}"

    if errors.nonEmpty then Left(errors.toList)
    else
      Right(
        WorkflowSpec(
          dsl = dsl,
          id = id,
          revision = revision,
          agent = agent,
          realizes = realizes,
          purpose = purpose,
          trigger = trigger,
          inputs = inputs,
          memory = memory,
          steps = steps,
          outputs = outputs,
          completionCriteria = completionCriteria,
          invariants = invariants
        )
      )
