package io.researchfellow.engine

import io.researchfellow.engine.dsl.{LlmExecutionPolicyLoader, LlmTaskLoader, WorkflowLoader}
import io.researchfellow.engine.prompt.PromptRenderer

import java.nio.file.Paths

class EngineSpec extends munit.FunSuite:
  private val projectRoot = Paths.get(".").toAbsolutePath.normalize()

  test("AJD Workflow DSL v0.2 loader parses and validates all shipped workflows"):
    val workflows = List(
      "specs/workflows/m1/document_curation.yaml"        -> "m1_document_curation",
      "specs/workflows/m1/literature_discovery.yaml"     -> "m1_literature_discovery",
      "specs/workflows/m1/paper_summary.yaml"            -> "m1_paper_summary",
      "specs/workflows/m2/research_question_intake.yaml" -> "m2_research_question_intake"
    )
    for (relPath, expectedId) <- workflows do
      val result = WorkflowLoader.loadFile(projectRoot.resolve(relPath))
      assert(result.isRight, s"Expected valid workflow $relPath, got: $result")
      assertEquals(result.toOption.get.id, expectedId)

  test("AJD Workflow DSL v0.2 rejects unavailable required step uses"):
    val badYaml =
      """dsl: ajd-workflow/v0.2
        |id: broken_wf
        |agent: m1
        |inputs: [a]
        |steps:
        |  - id: s1
        |    kind: action
        |    uses:
        |      required: [missing_var]
        |    produces: [out]
        |outputs:
        |  required: [out]
        |""".stripMargin
    val result = WorkflowLoader.loadString(badYaml)
    assert(result.isLeft)
    assert(result.left.toOption.get.exists(_.contains("missing_var")))

  test("Declarative LLM task and execution policy load cleanly"):
    val task   = LlmTaskLoader.loadFile(projectRoot.resolve("specs/llm_tasks/extract_knowledge_candidates.yaml"))
    val policy = LlmExecutionPolicyLoader.loadFile(projectRoot.resolve("specs/llm_execution_policy.yaml"))
    assert(task.isRight, s"Task error: $task")
    assert(policy.isRight, s"Policy error: $policy")
    assertEquals(task.toOption.get.parserId, "m1_candidate_cards")

  test("PromptRenderer renders m1_curation.j2 via Jinjava and rejects missing variables"):
    val renderer = new PromptRenderer(projectRoot)
    val ok = renderer.renderFile(
      "prompts/m1_curation.j2",
      Map(
        "max_cards"      -> ujson.Num(3),
        "document_title" -> ujson.Str("Test Paper"),
        "source_kind"    -> ujson.Str("paper"),
        "source_text"    -> ujson.Str("Exact source sentence here.")
      )
    )
    assert(ok.isRight, s"Expected rendered prompt, got: $ok")
    assert(ok.toOption.get.contains("Document title: Test Paper"))
    assert(ok.toOption.get.contains("Exact source sentence here."))

    val missing = renderer.renderFile(
      "prompts/m1_curation.j2",
      Map("max_cards" -> ujson.Num(3))
    )
    assert(missing.isLeft, "Expected unknown token failure when required template vars are omitted")

  test("PromptRenderer does not re-interpret Jinja/LaTeX braces inside source_text variable values"):
    val renderer = new PromptRenderer(projectRoot)
    val trickyPaperText =
      """Prompt template from paper: {{ Tool Definition }} and {{ Formatting Instruction }}
        |{{ Example: Find the current price of Legendary Wand. }} and {{ ... }} and {% if foo %}bar{% endif %}""".stripMargin

    val rendered = renderer.renderFile(
      "prompts/m1_curation.j2",
      Map(
        "max_cards"      -> ujson.Num(3),
        "document_title" -> ujson.Str("Agent Prompt Paper"),
        "source_kind"    -> ujson.Str("paper"),
        "source_text"    -> ujson.Str(trickyPaperText)
      )
    )
    assert(rendered.isRight, s"Expected literal rendering without nested interpretation, got: $rendered")
    assert(rendered.toOption.get.contains("{{ Tool Definition }}"))
    assert(rendered.toOption.get.contains("{{ Example: Find the current price of Legendary Wand. }}"))
