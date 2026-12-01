package io.researchfellow.server

import io.researchfellow.domain.curation.ResearchFellowApp
import io.researchfellow.domain.model.*
import io.researchfellow.engine.ledger.{PhenomenonRecord, RunStatus, WorkflowRunRecord}
import scalatags.Text.all.*
import scalatags.Text.tags2.{nav, section}
import upickle.default.*

object Views:
  private val SampleRqTitle = "결정론 엔진과 선언적 LLM 워크플로우 분리의 신뢰성 효과"
  private val SampleRqQuestion =
    "LLM 기반 연구 에이전트에서 워크플로우 제어·검증을 결정론 엔진으로 분리하고 LLM을 구조화된 비결정론 태스크로 제한하면 출처 추적성과 환각 억제에 어떤 효과가 있는가?"
  private val SampleRqContext =
    "학술 문헌 조사 및 지식 카드 큐레이션 에이전트를 대상으로 함. 순수 프롬프트 체이닝/자율 루프 대비 human-in-the-loop 승인 경계와 결정론적 상태 전이 검증의 장단점을 비교하고자 함."

  private val SampleTitle = "Shared-Phenomena Architecture for Deterministic Agent Workflows"
  private val SampleText =
    """Modern LLM-based research assistants often mix non-deterministic language generation with state transitions,
      |making provenance and verification difficult to audit. We propose separating workflows into a declarative
      |YAML specification layer and a strictly deterministic Scala runtime engine.
      |
      |In our evaluation across 23 academic curation workflows, isolating plain-text LLM drafting from deterministic
      |parsing and human-in-the-loop approval eliminated unauthorized memory mutations and ensured 100% source
      |traceability for approved knowledge cards. However, the current evaluation relies on local single-user
      |SQLite ledgers and has not yet been benchmarked under multi-researcher concurrent editing.""".stripMargin

  private val SampleCurationLlmResponse =
    """Title: 선언적 YAML과 결정론 Scala 엔진 분리로 감사 가능성 확보
      |Claim: LLM 기반 연구 에이전트에서 선언적 워크플로우 명세와 결정론적 런타임 엔진을 분리하면 상태 전이와 출처 추적의 감사 가능성이 높아진다.
      |Evidence: We propose separating workflows into a declarative YAML specification layer and a strictly deterministic Scala runtime engine.
      |Labels: agent architecture, deterministic engine, declarative workflow, provenance
      |Conditions: LLM 기반 연구 보조 에이전트 워크플로우 설계 맥락
      |Limits: 원문에서 명시적 한계를 확인하지 못함
      |---
      |Title: 평문 초안과 결정론 승인 분리로 무단 지식 변경 차단
      |Claim: 평문 LLM 초안 생성을 결정론적 파싱 및 연구자 승인과 분리하면 승인되지 않은 지식 저장소 변경을 방지하고 출처 추적성을 보장할 수 있다.
      |Evidence: isolating plain-text LLM drafting from deterministic parsing and human-in-the-loop approval eliminated unauthorized memory mutations and ensured 100% source traceability for approved knowledge cards.
      |Labels: human-in-the-loop, knowledge curation, source traceability, verification
      |Conditions: 23개 학술 큐레이션 워크플로우 평가 환경
      |Limits: 단일 연구자용 로컬 SQLite 원장 기준 평가이며 다중 연구자 동시 편집 환경에서는 아직 검증되지 않음""".stripMargin

  private val SampleLiteratureJsonResponse =
    """{
      |  "search_summary": "결정론적 워크플로우 오케스트레이션, 근거 기반 문헌 검증, 그리고 human-in-the-loop 연구 보조 에이전트 분야의 핵심 논문 3편을 선별했습니다.",
      |  "papers": [
      |    {
      |      "title": "StateFlow: Enhancing LLM Task-Solving through State-Driven Workflows",
      |      "authors": ["Yiran Wu", "Tianwei Yue", "Shaokun Zhang", "Chi Wang", "Qingyun Wu"],
      |      "publication_year": "2024",
      |      "abstract_url": "https://arxiv.org/abs/2403.11322",
      |      "full_text_url": "https://arxiv.org/pdf/2403.11322",
      |      "pdf_url": "https://arxiv.org/pdf/2403.11322",
      |      "landing_url": "https://arxiv.org/abs/2403.11322",
      |      "source_id": "arXiv:2403.11322",
      |      "abstract_or_summary": "복잡한 LLM 태스크를 유한 상태 머신(FSM) 기반 워크플로우로 모델링하여 상태 전이 제어와 출력 검증을 분리함으로써 자유 형식 ReAct 에이전트 대비 성공률과 비용 효율을 크게 높인 연구입니다.",
      |      "citation_count": 64,
      |      "citation_source": "Semantic Scholar",
      |      "relevance_score": 94,
      |      "quick_take": "LLM 추론과 결정론적 상태 전이를 분리한 StateFlow 워크플로우 프레임워크를 제안한다.",
      |      "why_relevant": "선언적 워크플로우와 결정론 엔진 분리의 실증적 성능·신뢰성 근거를 직접 제공한다.",
      |      "caution": "학술 문헌 큐레이션보다 SQL/코딩 벤치마크 중심으로 평가되어 연구 도메인 일반화 확인이 필요하다."
      |    },
      |    {
      |      "title": "PaperQA: Retrieval-Augmented Generative Agent for Scientific Research",
      |      "authors": ["Jakub Lála", "Odhran O'Donoghue", "Aleksandar Shtedritski", "Sam Cox", "Samuel G. Rodriques", "Andrew D. White"],
      |      "publication_year": "2023",
      |      "abstract_url": "https://arxiv.org/abs/2312.07559",
      |      "full_text_url": "https://arxiv.org/pdf/2312.07559",
      |      "pdf_url": "https://arxiv.org/pdf/2312.07559",
      |      "landing_url": "https://arxiv.org/abs/2312.07559",
      |      "source_id": "arXiv:2312.07559",
      |      "abstract_or_summary": "과학 논문에서 원문 인용과 근거 발췌를 강제하는 RAG 에이전트 파이프라인을 통해 환각률을 낮추고 문헌 기반 질의응답 정확도를 높인 연구입니다.",
      |      "citation_count": 180,
      |      "citation_source": "Semantic Scholar",
      |      "relevance_score": 89,
      |      "quick_take": "논문 원문 근거 기반 문헌 탐색 및 인용 검증 파이프라인을 제시한다.",
      |      "why_relevant": "M1 원문 근거 검증과 승인 지식 기반 답변 생성 설계의 직접적인 비교 기준이 된다.",
      |      "caution": "장기 연구상태 관리나 연구자 명시적 승인 경계(human-in-the-loop)는 핵심 범위가 아니다."
      |    },
      |    {
      |      "title": "Problem Frames: Analysing & Structuring Software Development Problems",
      |      "authors": ["Michael Jackson"],
      |      "publication_year": "2001",
      |      "abstract_url": "https://dl.acm.org/doi/book/10.5555/374082",
      |      "full_text_url": "",
      |      "pdf_url": "",
      |      "landing_url": "https://dl.acm.org/doi/book/10.5555/374082",
      |      "source_id": "ISBN:978-0201596274",
      |      "abstract_or_summary": "기계(Machine)와 문제 도메인(Problem Domain) 사이의 인터페이스를 공유 현상(Shared Phenomena)으로 정의해 요구사항과 시스템 경계를 엄밀히 분리하는 소프트웨어 공학 이론서입니다.",
      |      "citation_count": null,
      |      "citation_source": "",
      |      "relevance_score": 82,
      |      "quick_take": "도메인 경계를 공유 현상(Shared Phenomena)으로 구조화하는 이론적 토대를 제공한다.",
      |      "why_relevant": "M1·M2·연구자 간 공유 현상 원장 아키텍처의 원천 이론으로 인용 가치가 높다.",
      |      "caution": "고전 저서이므로 LLM 에이전트 적용은 해석적 매핑이 필요하다."
      |    }
      |  ]
      |}""".stripMargin

  private def layout(pageTitle: String, activeNav: String, content: Frag*): String =
    "<!DOCTYPE html>" + html(lang := "ko")(
      head(
        meta(charset := "utf-8"),
        meta(name := "viewport", attr("content") := "width=device-width, initial-scale=1"),
        tag("title")(s"$pageTitle · Research Fellow (Scala 3)"),
        tag("script")(src := "https://unpkg.com/htmx.org@2.0.4"),
        tag("style")(raw(css))
      ),
      body(
        header(cls := "topbar")(
          div(cls := "container topbar-inner")(
            a(href := "/", cls := "brand")("Research Fellow ", span(cls := "badge-scala")("Scala 3")),
            nav(cls := "nav")(
              navLink("/", "연구질문 · 문헌탐색", activeNav == "questions"),
              navLink("/papers", "서재함", activeNav == "papers"),
              navLink("/curation", "M1 큐레이션", activeNav == "curation"),
              navLink("/inbox", "대기함", activeNav == "inbox"),
              navLink("/knowledge", "승인 지식 · 원장", activeNav == "knowledge"),
              navLink("/specs", "YAML 명세", activeNav == "specs")
            )
          )
        ),
        tag("main")(cls := "container")(content),
        tag("script")(raw(jsHelpers))
      )
    ).render

  private def navLink(hrefUrl: String, label: String, active: Boolean): Frag =
    a(href := hrefUrl, cls := (if active then "nav-link active" else "nav-link"))(label)

  // --- 1. Research Questions & Literature Discovery Page (Primary Entry) ---

  def questionsPage(
      rqs: List[ResearchQuestionRecord],
      intents: List[CurationIntentRecord],
      recentRuns: List[WorkflowRunRecord]
  ): String =
    val intentsByRq = intents.groupBy(_.rqId)

    layout(
      "연구질문 · 문헌탐색",
      "questions",
      div(cls := "grid-2")(
        section(cls := "card")(
          div(cls := "card-header")(
            h2("1. 새 연구질문 등록 (M2)"),
            button(`type` := "button", cls := "btn-ghost", onclick := "fillSampleRq()")("샘플 연구질문 채우기")
          ),
          p(cls := "muted")(
            "M2(",
            code("m2_research_question_intake"),
            ")가 기존 승인 지식(",
            code("knowledge_cards.jsonl"),
            ")을 먼저 검색한 뒤, M1이 실행할 ",
            code("curation_intent"),
            "를 발행합니다."
          ),
          form(method := "post", action := "/questions/start", cls := "stack")(
            div(cls := "field")(
              label(`for` := "question_title")("연구질문 제목"),
              input(id := "question_title", name := "question_title", `type` := "text", required := true, placeholder := "핵심 주제를 짧게 입력하세요")
            ),
            div(cls := "field")(
              label(`for` := "research_question")("연구질문 (Research Question)"),
              textarea(id := "research_question", name := "research_question", rows := 3, required := true, placeholder := "탐색하고자 하는 구체적인 연구질문을 입력하세요...")()
            ),
            div(cls := "field")(
              label(`for` := "exploration_context")("탐색 맥락 · 제약 조건"),
              textarea(id := "exploration_context", name := "exploration_context", rows := 4, placeholder := "비교 대상, 도메인 범위, 제외할 방향 등 맥락을 적으면 외부 LLM 문헌 탐색 품질이 높아집니다.")()
            ),
            div(cls := "actions")(
              button(`type` := "submit", cls := "btn-primary")("연구질문 등록 & Curation Intent 발행 →")
            )
          )
        ),
        section(cls := "card")(
          h2(s"2. 등록된 연구질문 & 문헌 탐색 시작 (${rqs.size})"),
          p(cls := "muted")("발행된 Curation Intent에서 외부 LLM(JSON) 기반 M1 문헌 탐색을 바로 시작할 수 있습니다."),
          if rqs.isEmpty then
            p(cls := "muted")("아직 등록된 연구질문이 없습니다. 왼쪽에서 '샘플 연구질문 채우기'로 첫 흐름을 시작해 보세요.")
          else
            div(cls := "stack-sm")(
              rqs.map { rq =>
                val linkedIntents = intentsByRq.getOrElse(rq.rqId, Nil)
                div(cls := "kcard")(
                  div(cls := "run-item-top")(
                    strong(rq.title),
                    span(cls := "pill pill-info")(s"기존 승인 지식 ${rq.matchedCardIds.size}건 매칭")
                  ),
                  p(rq.question),
                  div(cls := "meta")(code(rq.rqId), " · ", rq.createdAt.take(19).replace("T", " ")),
                  if linkedIntents.nonEmpty then
                    div(cls := "stack-sm", style := "margin-top:10px;")(
                      linkedIntents.map { intent =>
                        form(method := "post", action := s"/intents/${intent.intentId}/discover", cls := "intent-bar")(
                          div(
                            span(cls := "pill pill-ok")("curation_intent"),
                            " ",
                            code(intent.intentId)
                          ),
                          div(cls := "intent-controls")(
                            select(name := "target_paper_count", cls := "select-sm")(
                              option(value := "8", selected := true)("목표 8편"),
                              option(value := "5")("목표 5편"),
                              option(value := "12")("목표 12편")
                            ),
                            button(`type` := "submit", cls := "btn-primary-sm")("M1 외부 LLM 문헌 탐색(JSON) 시작 →")
                          )
                        )
                      }
                    )
                  else frag()
                )
              }
            ),
          if recentRuns.nonEmpty then
            div(style := "margin-top:20px;")(
              h3("최근 워크플로우 실행"),
              div(cls := "stack-sm")(
                recentRuns.take(6).map { r =>
                  val title = r.context.get("intent_title")
                    .orElse(r.context.get("question_title"))
                    .orElse(r.context.get("document_title"))
                    .map(_.str)
                    .getOrElse(r.workflowId)
                  a(href := s"/runs/${r.runId}", cls := "run-item")(
                    div(cls := "run-item-top")(strong(title), statusPill(r.status)),
                    div(cls := "meta")(code(r.workflowId), " · ", code(r.runId), " · step: ", code(r.currentStepId))
                  )
                }
              )
            )
          else frag()
        )
      ),
      tag("script")(
        raw(
          s"""function fillSampleRq() {
             |  document.getElementById('question_title').value = ${ujson.write(ujson.Str(SampleRqTitle))};
             |  document.getElementById('research_question').value = ${ujson.write(ujson.Str(SampleRqQuestion))};
             |  document.getElementById('exploration_context').value = ${ujson.write(ujson.Str(SampleRqContext))};
             |}""".stripMargin
        )
      )
    )

  // --- 2. Paper Shelf Page ---

  def papersPage(papers: List[PreservedPaper]): String =
    layout(
      "서재함 (Paper Shelf)",
      "papers",
      section(cls := "card")(
        div(cls := "card-header")(
          h2(s"서재함 · 연구자가 선택한 논문 (${papers.size})"),
          a(href := "/", cls := "btn-ghost")("+ 새 연구질문 / 문헌 탐색")
        ),
        p(cls := "muted")("문헌 탐색 후보 중 연구자가 명시적으로 선택한 논문만 보존됩니다. 원하는 논문에서 바로 M1 큐레이션(지식 카드 추출)을 실행할 수 있습니다."),
        if papers.isEmpty then p(cls := "muted")("아직 서재함에 보존된 논문이 없습니다. 먼저 '연구질문 · 문헌탐색' 탭에서 문헌을 탐색하고 논문을 선택해 보세요.")
        else
          div(cls := "stack")(
            papers.map { p =>
              div(cls := "kcard")(
                div(cls := "run-item-top")(
                  div(
                    strong(p.title),
                    " ",
                    if p.publicationYear.nonEmpty then span(cls := "pill pill-muted")(p.publicationYear) else frag(),
                    " ",
                    span(cls := "pill pill-info")(s"관련도 ${p.relevanceScore}")
                  ),
                  code(p.paperId)
                ),
                div(cls := "meta")(
                  if p.authors.nonEmpty then s"Authors: ${p.authors.mkString(", ")}" else "Authors: -",
                  if p.sourceId.nonEmpty then s" · ${p.sourceId}" else "",
                  p.citationCount.map(c => s" · citations: $c (${p.citationSource})").getOrElse("")
                ),
                div(cls := "meta-block", style := "margin-top:8px;")(
                  if p.quickTake.nonEmpty then scalatags.Text.all.p(strong("핵심 기여: "), p.quickTake) else frag(),
                  if p.whyRelevant.nonEmpty then scalatags.Text.all.p(strong("관련 이유: "), p.whyRelevant) else frag(),
                  if p.abstractOrSummary.nonEmpty then scalatags.Text.all.p(strong("초록/요약: "), p.abstractOrSummary) else frag(),
                  if p.caution.nonEmpty then scalatags.Text.all.p(strong("주의사항: "), p.caution) else frag()
                ),
                div(cls := "paper-footer")(
                  div(cls := "links-row")(
                    if p.abstractUrl.nonEmpty then a(href := p.abstractUrl, target := "_blank", cls := "btn-ghost")("Abstract ↗") else frag(),
                    if p.pdfUrl.nonEmpty then a(href := p.pdfUrl, target := "_blank", cls := "btn-ghost")("PDF ↗") else frag(),
                    if p.landingUrl.nonEmpty && p.landingUrl != p.abstractUrl then a(href := p.landingUrl, target := "_blank", cls := "btn-ghost")("Landing ↗") else frag()
                  ),
                  form(method := "post", action := s"/papers/${p.paperId}/curate")(
                    button(`type` := "submit", cls := "btn-primary-sm")("이 논문으로 M1 큐레이션 실행 →")
                  )
                )
              )
            }
          )
      )
    )

  // --- 3. Direct M1 Curation Page ---

  def curationHomePage(app: ResearchFellowApp, runs: List[WorkflowRunRecord], ollamaStatus: Either[String, String]): String =
    val curationRuns = runs.filter(_.workflowId == "m1_document_curation")
    val statusBadge = ollamaStatus match
      case Right(msg) => span(cls := "pill pill-ok")(s"● $msg")
      case Left(_)    => span(cls := "pill pill-muted")("○ Ollama 미연결 (external_manual 모드 사용 가능)")

    layout(
      "M1 문서 큐레이션",
      "curation",
      div(cls := "grid-2")(
        section(cls := "card")(
          div(cls := "card-header")(
            h2("M1 문서 큐레이션 실행"),
            statusBadge
          ),
          p(cls := "muted")(
            "선언적 워크플로우(",
            code("m1_document_curation"),
            ")와 LLM Task(",
            code("extract_knowledge_candidates"),
            ")를 Scala 결정론 엔진으로 실행합니다."
          ),
          form(method := "post", action := "/runs/start", cls := "stack")(
            div(cls := "field")(
              label(`for` := "document_title")("문서 제목"),
              input(id := "document_title", name := "document_title", `type` := "text", required := true, placeholder := "논문 또는 노트 제목을 입력하세요")
            ),
            div(cls := "row-3")(
              div(cls := "field")(
                label(`for` := "source_kind")("문서 유형"),
                select(id := "source_kind", name := "source_kind")(
                  option(value := "paper")("paper"),
                  option(value := "preprint")("preprint"),
                  option(value := "technical_note")("technical_note")
                )
              ),
              div(cls := "field")(
                label(`for` := "max_cards")("최대 카드 수"),
                select(id := "max_cards", name := "max_cards")(
                  option(value := "3", selected := true)("3"),
                  option(value := "2")("2"),
                  option(value := "1")("1")
                )
              ),
              div(cls := "field")(
                label(`for` := "execution_mode")("LLM 실행 모드"),
                select(id := "execution_mode", name := "execution_mode")(
                  option(value := "external_manual", selected := true)("external_manual (프롬프트 복사/붙여넣기)"),
                  option(value := "local")(s"local (Ollama: ${app.policy.ollama.model})")
                )
              )
            ),
            div(cls := "field")(
              div(cls := "field-row")(
                label(`for` := "source_text")("원문 텍스트"),
                button(`type` := "button", cls := "btn-ghost", onclick := "fillSampleDocument()")("샘플 논문 텍스트 채우기")
              ),
              textarea(id := "source_text", name := "source_text", rows := 10, required := true, placeholder := "분석할 논문 초록이나 발췌 본문을 붙여 넣으세요...")()
            ),
            div(cls := "actions")(
              button(`type` := "submit", cls := "btn-primary")("워크플로우 실행 →")
            )
          )
        ),
        section(cls := "card")(
          h2("최근 M1 큐레이션 실행"),
          if curationRuns.isEmpty then p(cls := "muted")("아직 실행 이력이 없습니다.")
          else
            div(cls := "stack-sm")(
              curationRuns.map { r =>
                val title = r.context.get("document_title").map(_.str).getOrElse(r.workflowId)
                a(href := s"/runs/${r.runId}", cls := "run-item")(
                  div(cls := "run-item-top")(strong(title), statusPill(r.status)),
                  div(cls := "meta")(code(r.runId), " · step: ", code(r.currentStepId), " · ", r.updatedAt.take(19).replace("T", " "))
                )
              }
            )
        )
      ),
      tag("script")(
        raw(
          s"""function fillSampleDocument() {
             |  document.getElementById('document_title').value = ${ujson.write(ujson.Str(SampleTitle))};
             |  document.getElementById('source_text').value = ${ujson.write(ujson.Str(SampleText))};
             |}""".stripMargin
        )
      )
    )

  // --- 4. Inbox & Run Detail Page (Unified for M2 Intake, M1 Literature Discovery, M1 Curation) ---

  def inboxPage(runs: List[WorkflowRunRecord]): String =
    val waiting = runs.filter(r => r.status == RunStatus.AwaitingExternalLlm || r.status == RunStatus.AwaitingInteraction)
    layout(
      "대기함",
      "inbox",
      section(cls := "card")(
        h2(s"사람 개입 / 외부 LLM 대기함 (${waiting.size})"),
        p(cls := "muted")("체크포인트로 일시 정지된 워크플로우입니다. 클릭해서 이어서 진행하세요."),
        if waiting.isEmpty then p(cls := "muted")("현재 대기 중인 작업이 없습니다.")
        else
          div(cls := "stack-sm")(
            waiting.map { r =>
              val title = r.context.get("intent_title")
                .orElse(r.context.get("document_title"))
                .orElse(r.context.get("question_title"))
                .map(_.str)
                .getOrElse(r.workflowId)
              a(href := s"/runs/${r.runId}", cls := "run-item")(
                div(cls := "run-item-top")(strong(title), statusPill(r.status)),
                div(cls := "meta")(code(r.workflowId), " · ", code(r.runId), " · 대기 스텝: ", code(r.currentStepId))
              )
            }
          )
      )
    )

  def runDetailPage(run: WorkflowRunRecord): String =
    val runTitle = run.context.get("intent_title")
      .orElse(run.context.get("question_title"))
      .orElse(run.context.get("document_title"))
      .map(_.str)
      .getOrElse(run.workflowId)

    val bodyContent: Frag = run.status match
      case RunStatus.AwaitingExternalLlm =>
        val pendingObj = run.pending.map(_.obj).getOrElse(ujson.Obj().obj)
        val promptText = pendingObj.get("prompt").map(_.str).getOrElse("")
        val message    = pendingObj.get("message").map(_.str).getOrElse("")
        val taskId     = pendingObj.get("task_id").map(_.str).getOrElse("")
        val isLitJson  = taskId == "discover_literature_candidates"
        val sampleResp = if isLitJson then SampleLiteratureJsonResponse else SampleCurationLlmResponse
        val placeholderText =
          if isLitJson then """외부 LLM이 출력한 JSON 응답({ "search_summary": "...", "papers": [...] })을 붙여 넣으세요 (```json 코드블록 포함 가능)"""
          else "외부 LLM이 출력한 Title:/Claim:/Evidence:... 전체 텍스트를 붙여 넣으세요"

        div(cls := "stack")(
          div(cls := "alert alert-info")(
            strong(s"External LLM 경계에서 일시 정지됨 ($taskId): "),
            message
          ),
          run.errorMessage.map(err => div(cls := "alert alert-error")(strong("검증 오류: "), err)),
          div(cls := "card")(
            div(cls := "card-header")(
              h3("1. Jinjava로 렌더링된 프롬프트 (복사해서 외부 LLM에 실행)"),
              button(`type` := "button", cls := "btn-ghost", onclick := "copyPrompt()")("프롬프트 복사")
            ),
            pre(id := "rendered-prompt", cls := "prompt-box")(promptText)
          ),
          div(cls := "card")(
            div(cls := "card-header")(
              h3(if isLitJson then "2. 외부 LLM JSON 응답 붙여넣기" else "2. 외부 LLM 응답 붙여넣기"),
              button(`type` := "button", cls := "btn-ghost", onclick := "fillSampleLlmResponse()")(
                if isLitJson then "샘플 JSON 문헌 응답 채우기" else "샘플 LLM 응답 채우기"
              )
            ),
            form(method := "post", action := s"/runs/${run.runId}/external-llm", cls := "stack")(
              textarea(id := "raw_response", name := "raw_response", rows := 14, required := true, placeholder := placeholderText)(),
              div(cls := "actions")(
                button(`type` := "submit", cls := "btn-primary")(
                  if isLitJson then "결정론 JSON 검증 & 후보 논문 검토로 이동 →"
                  else "결정론 파싱 & 워크플로우 재개 →"
                )
              )
            )
          ),
          tag("script")(
            raw(
              s"""function fillSampleLlmResponse() {
                 |  document.getElementById('raw_response').value = ${ujson.write(ujson.Str(sampleResp))};
                 |}""".stripMargin
            )
          )
        )

      case RunStatus.AwaitingInteraction if run.currentStepId == "review_literature_candidates" =>
        val discovery = read[LiteratureDiscoveryResult](run.context("discovery_result"))
        div(cls := "stack")(
          div(cls := "alert alert-warn")(
            strong(s"문헌 후보 검토 Interaction 대기 중 (${discovery.papers.size}편 발견): "),
            discovery.searchSummary
          ),
          form(method := "post", action := s"/runs/${run.runId}/interaction", cls := "stack")(
            discovery.papers.zipWithIndex.map { case (c, idx) =>
              div(cls := "card candidate-card")(
                div(cls := "card-header")(
                  label(cls := "checkbox-title")(
                    input(`type` := "checkbox", name := "selected_candidate_id", value := c.candidateId, checked := (c.relevanceScore >= 80)),
                    " ",
                    strong(s"#${idx + 1}. ${c.title}"),
                    if c.publicationYear.nonEmpty then span(cls := "pill pill-muted")(c.publicationYear) else frag()
                  ),
                  div(cls := "links-row")(
                    span(cls := "pill pill-info")(s"관련도 ${c.relevanceScore}"),
                    if c.sourceId.nonEmpty then code(c.sourceId) else frag()
                  )
                ),
                div(cls := "meta")(
                  if c.authors.nonEmpty then s"Authors: ${c.authors.mkString(", ")}" else "Authors: -",
                  c.citationCount.map(cnt => s" · citations: $cnt (${c.citationSource})").getOrElse("")
                ),
                if c.warnings.nonEmpty then
                  div(cls := "alert alert-warn", style := "margin-top:8px;")(
                    ul(cls := "warn-list")(c.warnings.map(w => li(w)))
                  )
                else frag(),
                div(cls := "meta-block", style := "margin-top:8px;")(
                  if c.quickTake.nonEmpty then scalatags.Text.all.p(strong("핵심 기여: "), c.quickTake) else frag(),
                  if c.whyRelevant.nonEmpty then scalatags.Text.all.p(strong("연구질문 관련 이유: "), c.whyRelevant) else frag(),
                  if c.abstractOrSummary.nonEmpty then scalatags.Text.all.p(strong("초록/요약: "), c.abstractOrSummary) else frag(),
                  if c.caution.nonEmpty then scalatags.Text.all.p(strong("주의사항: "), c.caution) else frag()
                ),
                div(cls := "links-row", style := "margin-top:8px;")(
                  if c.abstractUrl.nonEmpty then a(href := c.abstractUrl, target := "_blank", cls := "btn-ghost")("Abstract ↗") else frag(),
                  if c.pdfUrl.nonEmpty then a(href := c.pdfUrl, target := "_blank", cls := "btn-ghost")("PDF ↗") else frag(),
                  if c.landingUrl.nonEmpty && c.landingUrl != c.abstractUrl then a(href := c.landingUrl, target := "_blank", cls := "btn-ghost")("Landing ↗") else frag()
                )
              )
            },
            div(cls := "actions")(
              button(`type` := "submit", cls := "btn-primary")("선택한 논문 서재함(Paper Shelf)에 보존 →")
            )
          )
        )

      case RunStatus.AwaitingInteraction =>
        val candidates = run.context.get("candidates").map(v => read[List[CandidateCard]](v)).getOrElse(Nil)
        val drId       = run.context.get("decision_request_id").map(_.str).getOrElse("")
        div(cls := "stack")(
          div(cls := "alert alert-warn")(
            strong("연구자 승인 Interaction 대기 중 "),
            code(drId),
            " — 승인된 카드만 ",
            code("knowledge_cards.jsonl"),
            "에 기록됩니다."
          ),
          form(method := "post", action := s"/runs/${run.runId}/interaction", cls := "stack")(
            candidates.zipWithIndex.map { case (c, idx) =>
              div(cls := "card candidate-card")(
                div(cls := "card-header")(
                  div(strong(s"후보 #${idx + 1} · "), code(c.candidateId)),
                  if c.groundedInSource then span(cls := "pill pill-ok")("✓ 원문 발췌 근거 일치")
                  else span(cls := "pill pill-warn")("⚠ 원문 일치 미확인")
                ),
                if c.warnings.nonEmpty then
                  div(cls := "alert alert-warn")(ul(cls := "warn-list")(c.warnings.map(w => li(w))))
                else frag(),
                div(cls := "field")(
                  label("제목 (수정 가능)"),
                  input(`type` := "text", name := s"title_${c.candidateId}", value := c.title)
                ),
                div(cls := "field")(
                  label("주장 / Claim (수정 가능)"),
                  textarea(name := s"claim_${c.candidateId}", rows := 3)(c.claim)
                ),
                div(cls := "meta-block")(
                  p(strong("Evidence: "), c.evidence.mkString(" / ")),
                  p(strong("Labels: "), c.labels.map(l => span(cls := "tag")(l))),
                  p(strong("Conditions: "), c.conditions),
                  p(strong("Limits: "), c.limits)
                ),
                div(cls := "decision-row")(
                  label(cls := "radio-pill")(
                    input(`type` := "radio", name := s"action_${c.candidateId}", value := "approve", checked := true),
                    " 승인 (knowledge_cards.jsonl에 반영)"
                  ),
                  label(cls := "radio-pill")(
                    input(`type` := "radio", name := s"action_${c.candidateId}", value := "reject"),
                    " 거절 (반영 안 함)"
                  )
                )
              )
            },
            div(cls := "actions")(
              button(`type` := "submit", cls := "btn-primary")("연구자 결정 확정 & 커밋 →")
            )
          )
        )

      case RunStatus.Completed if run.workflowId == "m2_research_question_intake" =>
        val intentId   = run.context.get("intent_id").map(_.str).getOrElse("")
        val matched    = run.context.get("matched_cards").map(v => read[List[MatchedKnowledgeHit]](v)).getOrElse(Nil)
        val summaryTxt = run.context.get("inspection_summary").map(_.str).getOrElse("")
        div(cls := "stack")(
          div(cls := "alert alert-ok")(
            strong("M2 연구질문 등록 완료! "),
            "Curation Intent ",
            code(intentId),
            "가 M1에게 발행되었습니다."
          ),
          div(cls := "card")(
            h3(s"기존 승인 지식 검색 결과 (${matched.size}건)"),
            pre(cls := "json-box")(summaryTxt),
            form(method := "post", action := s"/intents/$intentId/discover", style := "margin-top:16px;")(
              input(`type` := "hidden", name := "target_paper_count", value := "8"),
              button(`type` := "submit", cls := "btn-primary")("바로 M1 외부 LLM 문헌 탐색(JSON) 시작 →")
            )
          )
        )

      case RunStatus.Completed if run.workflowId == "m1_literature_discovery" =>
        val preserved = run.context.get("preserved_papers").map(v => read[List[PreservedPaper]](v)).getOrElse(Nil)
        val summary   = run.context.get("summary_status").map(_.str).getOrElse("completed")
        div(cls := "stack")(
          div(cls := "alert alert-ok")(strong("문헌 탐색 & 서재함 보존 완료! "), code(summary)),
          div(cls := "card")(
            h3(s"서재함에 보존된 논문 (${preserved.size}편)"),
            if preserved.isEmpty then p(cls := "muted")("선택된 논문이 없습니다.")
            else
              div(cls := "stack-sm")(
                preserved.map { p =>
                  div(cls := "kcard")(
                    div(cls := "run-item-top")(strong(p.title), code(p.paperId)),
                    scalatags.Text.all.p(p.quickTake),
                    form(method := "post", action := s"/papers/${p.paperId}/curate")(
                      button(`type` := "submit", cls := "btn-primary-sm")("이 논문으로 M1 큐레이션 실행 →")
                    )
                  )
                }
              ),
            div(cls := "actions", style := "margin-top:16px;")(
              a(href := "/papers", cls := "btn-ghost")("서재함 전체 보기 →"),
              " ",
              a(href := "/knowledge", cls := "btn-ghost")("Shared-Phenomena 원장 보기 →")
            )
          )
        )

      case RunStatus.Completed =>
        val approved = run.context.get("approved_cards").map(v => read[List[KnowledgeCard]](v)).getOrElse(Nil)
        val summary  = run.context.get("summary_status").map(_.str).getOrElse("completed")
        div(cls := "stack")(
          div(cls := "alert alert-ok")(strong("워크플로우 완료! "), code(summary)),
          div(cls := "card")(
            h3(s"이번 실행으로 승인된 지식 카드 (${approved.size})"),
            if approved.isEmpty then p(cls := "muted")("승인된 카드가 없습니다.")
            else div(cls := "stack-sm")(approved.map(renderKnowledgeCard(_, showDelete = false))),
            div(cls := "actions", style := "margin-top: 16px;")(
              a(href := "/knowledge", cls := "btn-primary")("전체 승인 지식 · Shared-Phenomena 원장 보기 →")
            )
          )
        )

      case RunStatus.Failed =>
        div(cls := "alert alert-error")(strong("실행 실패: "), run.errorMessage.getOrElse("Unknown error"))

      case RunStatus.Running =>
        div(cls := "alert alert-info")("실행 중입니다...")

    layout(
      s"실행 ${run.runId}",
      "inbox",
      div(cls := "page-head")(
        div(
          h2(runTitle),
          div(cls := "meta")(
            code(run.runId),
            " · workflow: ",
            code(run.workflowId),
            " · step: ",
            code(run.currentStepId)
          )
        ),
        statusPill(run.status)
      ),
      bodyContent
    )

  // --- 5. Knowledge Cards & Shared-Phenomena Ledger Page ---

  def knowledgeAndLedgerPage(cards: List[KnowledgeCard], phenomena: List[PhenomenonRecord]): String =
    layout(
      "승인 지식 · 원장",
      "knowledge",
      div(cls := "grid-2")(
        section(cls := "card")(
          h2(s"승인 지식 카드 (${cards.size})"),
          p(cls := "muted")(code("data/knowledge_cards.jsonl"), " 정본 semantic memory (승인된 카드만 포함)"),
          if cards.isEmpty then p(cls := "muted")("아직 승인된 지식 카드가 없습니다.")
          else div(cls := "stack-sm")(cards.map(renderKnowledgeCard(_, showDelete = true)))
        ),
        section(cls := "card")(
          h2(s"Shared-Phenomena 원장 (${phenomena.size})"),
          p(cls := "muted")(code("data/research_fellow.db"), " SQLite 원장 (도메인 경계를 넘은 관측 가능 현상)"),
          if phenomena.isEmpty then p(cls := "muted")("기록된 현상이 없습니다.")
          else
            div(cls := "stack-sm")(
              phenomena.map { ph =>
                div(cls := "ledger-item")(
                  div(cls := "run-item-top")(
                    span(cls := "pill pill-info")(ph.phenomenonType),
                    span(cls := "meta")(s"${ph.sourceActor} → ${ph.targetActors.mkString(", ")}")
                  ),
                  div(cls := "meta")(
                    code(ph.id),
                    " · run: ",
                    a(href := s"/runs/${ph.workflowRunId}")(code(ph.workflowRunId)),
                    " · ",
                    ph.createdAt.take(19).replace("T", " ")
                  ),
                  pre(cls := "json-box")(ujson.write(ph.payload, indent = 2))
                )
              }
            )
        )
      )
    )

  // --- 6. Declarative YAML Specs Viewer ---

  def specsPage(app: ResearchFellowApp): String =
    layout(
      "선언적 YAML 명세",
      "specs",
      div(cls := "stack")(
        section(cls := "card")(
          h2(s"로드된 AJD Workflows (v0.2 · ${app.engine.workflows.size}개)"),
          div(cls := "stack-sm")(
            app.engine.workflows.values.toList.sortBy(_.id).map { wf =>
              div(cls := "spec-box")(
                h3(s"${wf.id} (rev ${wf.revision}, agent: ${wf.agent})"),
                p(wf.purpose),
                p(strong("Inputs: "), wf.inputs.map(i => span(cls := "tag")(i))),
                ol(
                  wf.steps.map { s =>
                    li(
                      strong(s.id),
                      " ",
                      span(cls := "pill pill-muted")(s.kind.value),
                      if s.emits.nonEmpty then
                        span(cls := "meta")(" · emits: " + s.emits.map(e => s"${e.phenomenon}→${e.to.mkString(",")}").mkString("; "))
                      else frag(),
                      div(cls := "muted")(s.purpose)
                    )
                  }
                ),
                p(strong("Invariants: "), wf.invariants.mkString(" · "))
              )
            }
          )
        ),
        section(cls := "card")(
          h2(s"로드된 선언적 LLM Tasks (v0.1 · ${app.engine.llmTasks.size}개)"),
          div(cls := "stack-sm")(
            app.engine.llmTasks.values.toList.sortBy(_.id).map { t =>
              div(cls := "spec-box")(
                h3(s"${t.id} (stage: ${t.stage}, format: ${t.outputFormat})"),
                p(t.description),
                p(
                  strong("Prompt: "), code(t.promptPath), " · ",
                  strong("Parser: "), code(t.parserId), " · ",
                  strong("Policy mode: "), code(app.policy.modeFor(t.stage).value)
                )
              )
            }
          )
        ),
        section(cls := "card")(
          h2("향후 확장용 문헌 검색 API 프로바이더 슬롯"),
          p(cls := "muted")("현재는 외부 LLM 직접 문헌 탐색(JSON)을 사용하며, 아래 API 프로바이더 인터페이스가 준비되어 있습니다:"),
          div(cls := "links-row")(
            app.literatureProviders.keys.toList.sorted.map(id => span(cls := "pill pill-muted")(id))
          )
        )
      )
    )

  private def renderKnowledgeCard(card: KnowledgeCard, showDelete: Boolean): Frag =
    div(cls := "kcard")(
      div(cls := "run-item-top")(strong(card.title), code(card.cardId)),
      p(card.claim),
      div(cls := "meta-block")(
        p(strong("Evidence: "), card.evidence.mkString(" / ")),
        p(strong("Labels: "), card.labels.map(l => span(cls := "tag")(l))),
        p(strong("Conditions: "), card.conditions),
        p(strong("Limits: "), card.limits),
        p(cls := "meta")(s"Source: ${card.sourceTitle} (${card.sourceKind}) · approved ${card.approvedAt.take(19).replace("T", " ")}")
      ),
      if showDelete then
        form(method := "post", action := s"/cards/${card.cardId}/delete", style := "margin-top:8px;")(
          button(`type` := "submit", cls := "btn-danger-sm")("논리 삭제 (Tombstone)")
        )
      else frag()
    )

  private def statusPill(status: RunStatus): Frag = status match
    case RunStatus.Completed           => span(cls := "pill pill-ok")("completed")
    case RunStatus.AwaitingExternalLlm => span(cls := "pill pill-info")("awaiting_external_llm")
    case RunStatus.AwaitingInteraction => span(cls := "pill pill-warn")("awaiting_interaction")
    case RunStatus.Failed              => span(cls := "pill pill-err")("failed")
    case RunStatus.Running             => span(cls := "pill pill-muted")("running")

  private val jsHelpers =
    """function copyPrompt() {
      |  const text = document.getElementById('rendered-prompt').innerText;
      |  navigator.clipboard.writeText(text).then(() => alert('프롬프트가 클립보드에 복사되었습니다.'));
      |}""".stripMargin

  private val css =
    """* { box-sizing: border-box; }
      |body { margin: 0; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, sans-serif; background: #f6f8fa; color: #1f2328; line-height: 1.5; }
      |.container { max-width: 1220px; margin: 0 auto; padding: 20px; }
      |.topbar { background: #0f172a; color: #fff; border-bottom: 1px solid #1e293b; }
      |.topbar-inner { display: flex; align-items: center; justify-content: space-between; padding: 12px 20px; flex-wrap: wrap; gap: 10px; }
      |.brand { color: #fff; text-decoration: none; font-weight: 700; font-size: 1.05rem; display: flex; align-items: center; gap: 8px; }
      |.badge-scala { background: #dc322f; color: #fff; font-size: 0.72rem; padding: 2px 7px; border-radius: 999px; }
      |.nav { display: flex; gap: 6px; flex-wrap: wrap; }
      |.nav-link { color: #cbd5e1; text-decoration: none; padding: 6px 11px; border-radius: 6px; font-size: 0.88rem; }
      |.nav-link:hover, .nav-link.active { background: #1e293b; color: #fff; }
      |.grid-2 { display: grid; grid-template-columns: 1.05fr 1.15fr; gap: 20px; align-items: start; }
      |@media (max-width: 920px) { .grid-2 { grid-template-columns: 1fr; } }
      |.card { background: #fff; border: 1px solid #d0d7de; border-radius: 10px; padding: 20px; box-shadow: 0 1px 2px rgba(0,0,0,0.03); }
      |.card-header { display: flex; justify-content: space-between; align-items: center; gap: 12px; margin-bottom: 10px; flex-wrap: wrap; }
      |.page-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; }
      |h2, h3 { margin: 0 0 8px 0; }
      |.muted { color: #57606a; font-size: 0.9rem; margin-top: 0; }
      |.meta { color: #57606a; font-size: 0.82rem; }
      |.stack { display: flex; flex-direction: column; gap: 14px; }
      |.stack-sm { display: flex; flex-direction: column; gap: 10px; }
      |.row-3 { display: grid; grid-template-columns: 1fr 0.7fr 1.6fr; gap: 10px; }
      |.field { display: flex; flex-direction: column; gap: 5px; }
      |.field-row { display: flex; justify-content: space-between; align-items: center; }
      |label { font-weight: 600; font-size: 0.86rem; }
      |input[type=text], select, textarea { width: 100%; padding: 9px 11px; border: 1px solid #d0d7de; border-radius: 6px; font: inherit; font-size: 0.92rem; }
      |textarea { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 0.84rem; }
      |.select-sm { width: auto; padding: 5px 8px; font-size: 0.82rem; }
      |.btn-primary { display: inline-block; background: #0969da; color: #fff; border: none; padding: 9px 16px; border-radius: 6px; font-weight: 600; cursor: pointer; text-decoration: none; font-size: 0.9rem; }
      |.btn-primary:hover { background: #0550ae; }
      |.btn-primary-sm { display: inline-block; background: #0969da; color: #fff; border: none; padding: 6px 12px; border-radius: 6px; font-weight: 600; cursor: pointer; text-decoration: none; font-size: 0.82rem; }
      |.btn-primary-sm:hover { background: #0550ae; }
      |.btn-ghost { display: inline-block; background: #f6f8fa; color: #24292f; border: 1px solid #d0d7de; padding: 5px 10px; border-radius: 6px; cursor: pointer; font-size: 0.82rem; text-decoration: none; }
      |.btn-ghost:hover { background: #eaeef2; }
      |.btn-danger-sm { background: #fff; color: #cf222e; border: 1px solid #cf222e; padding: 4px 9px; border-radius: 6px; cursor: pointer; font-size: 0.78rem; }
      |.pill { display: inline-block; padding: 2px 9px; border-radius: 999px; font-size: 0.76rem; font-weight: 600; }
      |.pill-ok { background: #dafbe1; color: #116329; }
      |.pill-info { background: #ddf4ff; color: #0969da; }
      |.pill-warn { background: #fff8c5; color: #9a6700; }
      |.pill-err { background: #ffebe9; color: #cf222e; }
      |.pill-muted { background: #eaeef2; color: #57606a; }
      |.run-item { display: block; text-decoration: none; color: inherit; border: 1px solid #e5e7eb; border-radius: 8px; padding: 12px; background: #fbfcfd; }
      |.run-item:hover { border-color: #0969da; background: #f0f7ff; }
      |.run-item-top { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-bottom: 4px; flex-wrap: wrap; }
      |.intent-bar { display: flex; justify-content: space-between; align-items: center; gap: 10px; padding: 8px 10px; background: #fff; border: 1px solid #d0d7de; border-radius: 6px; flex-wrap: wrap; }
      |.intent-controls { display: flex; align-items: center; gap: 8px; }
      |.paper-footer { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-top: 12px; padding-top: 10px; border-top: 1px solid #e5e7eb; flex-wrap: wrap; }
      |.links-row { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; }
      |.checkbox-title { display: flex; align-items: center; gap: 8px; font-size: 0.96rem; cursor: pointer; }
      |.alert { padding: 12px 14px; border-radius: 8px; font-size: 0.9rem; }
      |.alert-info { background: #ddf4ff; border: 1px solid #54aeff; color: #0a3069; }
      |.alert-warn { background: #fff8c5; border: 1px solid #d4a72c; color: #4d2d00; }
      |.alert-ok { background: #dafbe1; border: 1px solid #4ac26b; color: #116329; }
      |.alert-error { background: #ffebe9; border: 1px solid #ff8182; color: #82071e; }
      |.prompt-box { background: #0f172a; color: #e2e8f0; padding: 14px; border-radius: 8px; overflow-x: auto; white-space: pre-wrap; font-size: 0.82rem; max-height: 360px; }
      |.json-box { background: #f6f8fa; border: 1px solid #e5e7eb; padding: 8px; border-radius: 6px; font-size: 0.78rem; overflow-x: auto; white-space: pre-wrap; margin: 6px 0 0 0; }
      |.kcard, .ledger-item, .spec-box { border: 1px solid #e5e7eb; border-radius: 8px; padding: 12px; background: #fbfcfd; }
      |.tag { display: inline-block; background: #eef2ff; color: #3730a3; padding: 1px 7px; border-radius: 4px; font-size: 0.78rem; margin-right: 4px; }
      |.meta-block p { margin: 4px 0; font-size: 0.86rem; }
      |.decision-row { display: flex; gap: 16px; margin-top: 10px; padding-top: 10px; border-top: 1px solid #e5e7eb; }
      |.radio-pill { font-weight: 500; cursor: pointer; }
      |.warn-list { margin: 0; padding-left: 18px; }
      |code { background: #eff1f3; padding: 1px 5px; border-radius: 4px; font-size: 0.85em; }
      |""".stripMargin
