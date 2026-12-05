package io.researchfellow.server

import io.researchfellow.domain.curation.{ConsolidationReport, ResearchFellowApp}
import io.researchfellow.domain.documents.{ArxivHtmlResolver, ExtractedDocument}
import io.researchfellow.domain.literature.{CitationDate, CitationIdentifiers}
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
              navLink("/knowledge", "승인 지식", activeNav == "knowledge"),
              navLink("/ledger", "원장 로그", activeNav == "ledger"),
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

  // --- 1. Research Questions & Literature Discovery Page (Active vs Explored History) ---

  def questionsPage(
      rqs: List[ResearchQuestionRecord],
      intents: List[CurationIntentRecord],
      preservedPapers: List[PreservedPaper],
      recentRuns: List[WorkflowRunRecord]
  ): String =
    val intentsByRq = intents.groupBy(_.rqId)
    val papersByRq  = preservedPapers.filter(_.rqId.nonEmpty).groupBy(_.rqId)
    val completedDiscoveryRqIds = recentRuns
      .filter(r => r.workflowId == "m1_literature_discovery" && r.status == RunStatus.Completed)
      .flatMap(_.context.get("rq_id").map(_.str))
      .toSet

    def isExplored(rq: ResearchQuestionRecord): Boolean =
      rq.status == "explored" ||
        papersByRq.getOrElse(rq.rqId, Nil).nonEmpty ||
        completedDiscoveryRqIds.contains(rq.rqId) ||
        intentsByRq.getOrElse(rq.rqId, Nil).exists(_.status == "completed")

    val (exploredRqs, activeRqs) = rqs.partition(isExplored)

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
        div(cls := "stack")(
          section(cls := "card")(
            h2(s"2. 문헌 탐색 대기 중인 연구질문 (${activeRqs.size})"),
            p(cls := "muted")("아직 문헌 탐색을 수행하지 않은 연구질문입니다. 탐색을 완료하면 아래 이력으로 자동 이동합니다."),
            if activeRqs.isEmpty then
              p(cls := "muted")("탐색 대기 중인 연구질문이 없습니다. 왼쪽에서 새 연구질문을 등록해 보세요.")
            else
              div(cls := "stack-sm alt-list")(
                activeRqs.map { rq =>
                  val linkedIntents = intentsByRq.getOrElse(rq.rqId, Nil)
                  div(cls := "kcard alt-item")(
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
                            div(span(cls := "pill pill-ok")("curation_intent"), " ", code(intent.intentId)),
                            div(cls := "intent-controls")(
                              select(name := "target_paper_count", cls := "select-sm")(
                                option(value := "12", selected := true)("기본 12편 (100+인용 다수 시 최대 20편)"),
                                option(value := "8")("기본 8편 (100+인용 다수 시 최대 20편)"),
                                option(value := "20")("최대 20편 탐색")
                              ),
                              button(`type` := "submit", cls := "btn-primary-sm")("M1 외부 LLM 문헌 탐색(JSON) 시작 →")
                            )
                          )
                        }
                      )
                    else frag()
                  )
                }
              )
          ),
          section(cls := "card")(
            h2(s"3. 문헌 탐색 완료 이력 (${exploredRqs.size})"),
            if exploredRqs.isEmpty then p(cls := "muted")("아직 문헌 탐색을 완료한 연구질문이 없습니다.")
            else
              div(cls := "stack-sm alt-list")(
                exploredRqs.map { rq =>
                  val rqPapers      = papersByRq.getOrElse(rq.rqId, Nil)
                  val linkedIntents = intentsByRq.getOrElse(rq.rqId, Nil)
                  div(cls := "kcard alt-item")(
                    div(cls := "run-item-top")(
                      strong(rq.title),
                      span(cls := "pill pill-ok")(s"✓ 탐색 완료 · 서재함 ${rqPapers.size}편")
                    ),
                    p(cls := "muted")(rq.question),
                    div(cls := "paper-footer")(
                      div(cls := "meta")(code(rq.rqId), " · ", rq.createdAt.take(10)),
                      div(cls := "links-row")(
                        a(href := "/papers", cls := "btn-ghost")("서재함 논문 보기 →"),
                        linkedIntents.headOption.map { intent =>
                          frag(
                            tag("details")(cls := "inline-ask")(
                              tag("summary")(cls := "btn-ghost")("+ 다른 LLM 응답 병합"),
                              form(method := "post", action := s"/intents/${intent.intentId}/merge-external-llm", cls := "ask-confirm-box stack-sm", style := "min-width:340px;")(
                                span(cls := "meta")("다른 외부 LLM(Gemini, ChatGPT, Claude 등)이 생성한 JSON 응답을 바로 붙여넣어 이 연구질문에 병합합니다."),
                                input(`type` := "text", name := "source_label", placeholder := "LLM 이름 메모 (선택, 예: Gemini, ChatGPT)"),
                                textarea(name := "raw_response", rows := 5, required := true, placeholder := """{ "search_summary": "...", "papers": [...] }""")(),
                                button(`type` := "submit", cls := "btn-primary-sm")("JSON 검증 & 후보 병합 검토로 이동 →")
                              )
                            ),
                            tag("details")(cls := "inline-ask")(
                              tag("summary")(cls := "btn-ghost")("+ 프롬프트 다시 열기"),
                              form(method := "post", action := s"/intents/${intent.intentId}/discover", cls := "ask-confirm-box")(
                                span(cls := "meta")("동일한 연구질문으로 새 탐색 프롬프트를 생성할까요?"),
                                div(cls := "intent-controls", style := "margin-top:6px;")(
                                  select(name := "target_paper_count", cls := "select-sm")(
                                    option(value := "12", selected := true)("추가 12편 (최대 20편)"),
                                    option(value := "20")("추가 20편")
                                  ),
                                  button(`type` := "submit", cls := "btn-primary-sm")("프롬프트 열기 →")
                                )
                              )
                            )
                          )
                        }
                      )
                    )
                  )
                }
              )
          )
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

  // --- 2. Paper Shelf Page (Grouped by Research Question + Common vs RQ-Specific Sections) ---

  def papersPage(
      papers: List[PreservedPaper],
      totalPaperCount: Int,
      rqs: List[ResearchQuestionRecord],
      cardsByPaper: Map[String, List[KnowledgeCard]],
      notice: Option[String],
      focusPaperId: Option[String],
      labelCounts: List[(String, Int)] = Nil,
      selectedLabels: List[String] = Nil,
      matchMode: String = "and",
      readingCountByPaper: Map[String, Int] = Map.empty
  ): String =
    val rqById = rqs.map(r => r.rqId -> r).toMap

    def buildPapersHref(labelsList: List[String], mode: String): String =
      val params = scala.collection.mutable.ListBuffer.empty[String]
      val clean  = labelsList.map(_.trim.toLowerCase).filter(_.nonEmpty).distinct
      if clean.nonEmpty then params += s"labels=${java.net.URLEncoder.encode(clean.mkString(","), java.nio.charset.StandardCharsets.UTF_8)}"
      if mode != "and" && clean.size >= 2 then params += s"match=$mode"
      if params.isEmpty then "/papers" else "/papers?" + params.mkString("&")

    def togglePaperLabelHref(lbl: String): String =
      val next =
        if selectedLabels.exists(_.equalsIgnoreCase(lbl)) then selectedLabels.filterNot(_.equalsIgnoreCase(lbl))
        else selectedLabels :+ lbl
      buildPapersHref(next, matchMode)

    // Group papers by Research Question (M:N: one paper can appear in multiple RQ groups!)
    val rqGroups: List[(String, String, List[PreservedPaper])] =
      val linkedRqIds =
        (rqs.map(_.rqId) ++ papers.flatMap(_.effectiveQuestionLinks.map(_.rqId))).distinct
      linkedRqIds.flatMap { rqId =>
        val matching = papers.filter(_.effectiveQuestionLinks.exists(_.rqId == rqId))
        if matching.isEmpty then None
        else
          val title = rqById.get(rqId).map(_.title)
            .orElse(matching.flatMap(_.effectiveQuestionLinks).find(_.rqId == rqId).map(_.rqTitle).filter(_.nonEmpty))
            .getOrElse(rqId)
          Some((rqId, title, matching))
      }

    val unlinkedPapers = papers.filter(_.effectiveQuestionLinks.isEmpty)

    def renderPaperCard(p: PreservedPaper, activeGroupRqId: Option[String]): Frag =
      val boundCards = cardsByPaper.getOrElse(p.paperId, Nil)
      val links      = p.effectiveQuestionLinks
      val showInlineNotice = focusPaperId.contains(p.paperId) && notice.isDefined
      val cardDomId  = activeGroupRqId.map(rid => s"${p.paperId}-$rid").getOrElse(p.paperId)

      div(id := p.paperId, attr("data-card-id") := cardDomId, cls := "kcard alt-item")(
        if showInlineNotice then
          div(cls := "alert alert-info", style := "margin-bottom:10px;")(notice.get)
        else frag(),
        // --- COMMON SECTION (RQ-Independent Paper Information) ---
        div(cls := "run-item-top")(
          div(
            if p.shelfStatus == "core" then span(cls := "pill pill-warn")("CORE") else frag(),
            " ",
            strong(cls := "card-title-lg")(p.title),
            " ",
            if p.publicationYear.nonEmpty then span(cls := "pill pill-muted")(p.publicationYear) else frag(),
            " ",
            renderCitationBadge(p.citationCount, p.citationCheckedAt, p.preservedAt),
            " ",
            span(cls := "pill pill-muted")(shortSourceLabel(p.citationLookupSource)),
            if links.size > 1 then span(cls := "pill pill-info", style := "margin-left:4px;")(s"질문 ${links.size}개 연결") else frag()
          ),
          code(p.paperId)
        ),
        div(cls := "meta")(
          if p.authors.nonEmpty then s"Authors: ${p.authors.mkString(", ")}" else "Authors: -",
          if p.venue.nonEmpty then s" · Venue: ${p.venue}" else "",
          if p.doi.nonEmpty then s" · DOI: ${p.doi}" else "",
          if p.sourceId.nonEmpty && p.sourceId != s"DOI:${p.doi}" then s" · ${p.sourceId}" else "",
          p.citationCount.map(c => s" · ${if p.citationSource.nonEmpty then p.citationSource else "citations"}: $c").getOrElse("")
        ),
        div(cls := "paper-common-section")(
          div(cls := "section-tag")("공통 논문 정보 (질문 무관)"),
          div(cls := "links-row", style := "margin-bottom:8px;")(
            span(cls := "meta", style := "font-weight:600;")("Labels:"),
            if p.labels.nonEmpty then
              frag(
                p.labels.map { lbl =>
                  val isActive = selectedLabels.exists(_.equalsIgnoreCase(lbl))
                  a(
                    href := togglePaperLabelHref(lbl),
                    cls := (if isActive then "tag-link tag-link-active" else "tag-link")
                  )(s"#$lbl")
                }
              )
            else
              span(cls := "meta")("없음 (외부 LLM 요약 생성 또는 아래 '서지 / Citation · 레이블 수정'에서 추가)")
          ),
          div(cls := "meta-block")(
            renderQuickTakeBlock(p.quickTake),
            if p.abstractOrSummary.nonEmpty then
              div(cls := "paper-summary-body")(
                strong("논문 핵심 설명:"),
                div(cls := "summary-paragraphs")(p.abstractOrSummary)
              )
            else
              div(cls := "meta", style := "margin:6px 0;")(
                "아직 외부 LLM 논문 요약이 생성되지 않았습니다. 아래 '외부 LLM 논문 요약 만들기' 버튼으로 개조식 요약을 생성할 수 있습니다."
              ),
            if p.originalAbstract.nonEmpty then
              tag("details")(style := "margin-top:6px;")(
                tag("summary")(cls := "meta", style := "cursor:pointer;")("원문 Abstract 보기"),
                div(cls := "summary-paragraphs", style := "margin-top:6px;font-size:0.9rem;")(p.originalAbstract)
              )
            else frag(),
            if p.caution.nonEmpty then scalatags.Text.all.p(strong("참고/주의: "), p.caution) else frag()
          )
        ),
        // --- RQ-SPECIFIC SECTION (M:N Question Links) ---
        div(cls := "paper-rq-section")(
          div(cls := "run-item-top")(
            div(cls := "section-tag-rq")(s"연구질문별 연관 정보 (${links.size})"),
            if rqs.nonEmpty then
              tag("details")(cls := "inline-ask")(
                tag("summary")(cls := "meta", style := "cursor:pointer;font-weight:600;")("+ 다른 연구질문 연결"),
                form(method := "post", action := s"/papers/${p.paperId}/link-rq", cls := "ask-confirm-box stack-sm")(
                  select(name := "rq_id", required := true)(
                    rqs.map(rq => option(value := rq.rqId)(rq.title))
                  ),
                  input(`type` := "text", name := "why_relevant", placeholder := "이 연구질문과 관련된 이유 (선택)"),
                  button(`type` := "submit", cls := "btn-primary-sm")("질문 연결 저장")
                )
              )
            else frag()
          ),
          if links.isEmpty then
            div(cls := "meta")("연결된 연구질문이 아직 없습니다. 위 '+ 다른 연구질문 연결'로 연결할 수 있습니다.")
          else
            div(cls := "stack-sm")(
              links.map { link =>
                val resolvedRqTitle = rqById.get(link.rqId).map(_.title)
                  .orElse(Option(link.rqTitle).filter(_.nonEmpty))
                  .getOrElse(link.rqId)
                val isCurrentGroup = activeGroupRqId.contains(link.rqId)
                div(cls := (if isCurrentGroup then "rq-link-box rq-link-box-active" else "rq-link-box"))(
                  div(cls := "run-item-top")(
                    strong(s"Q. $resolvedRqTitle"),
                    span(cls := "pill pill-info")(s"관련도 ${link.relevanceScore}")
                  ),
                  if link.whyRelevant.nonEmpty then
                    scalatags.Text.all.p(style := "margin:4px 0 0 0;font-size:0.92rem;")(link.whyRelevant)
                  else
                    div(cls := "meta")("관련 이유 미기입")
                )
              }
            )
        ),
        if boundCards.nonEmpty then
          div(cls := "bound-cards-box")(
            div(cls := "run-item-top")(
              span(cls := "pill pill-ok")(s"연결된 승인 지식 카드 ${boundCards.size}건"),
              a(href := s"/knowledge?paperId=${p.paperId}", cls := "meta")("이 논문의 카드만 보기 →")
            ),
            ul(cls := "warn-list", style := "margin-top:6px;")(
              boundCards.map(c => li(code(c.cardId), " ", strong(c.title)))
            )
          )
        else
          div(cls := "meta", style := "margin-top:6px;")("아직 이 논문에 연결된 승인 지식 카드가 없습니다."),
        tag("details")(style := "margin-top:8px;")(
          tag("summary")(cls := "meta", style := "cursor:pointer;")("서지 / Citation · 인용수 · 레이블 수정"),
          form(method := "post", action := s"/papers/${p.paperId}/update-citation", cls := "stack-sm", style := "margin-top:8px;")(
            div(cls := "row-3")(
              div(cls := "field")(label("제목"), input(`type` := "text", name := "title", value := p.title)),
              div(cls := "field")(label("저자 (쉼표 구분)"), input(`type` := "text", name := "authors", value := p.authors.mkString(", "))),
              div(cls := "field")(label("연도"), input(`type` := "text", name := "publication_year", value := p.publicationYear))
            ),
            div(cls := "row-3")(
              div(cls := "field")(label("학회/저널 (Venue)"), input(`type` := "text", name := "venue", value := p.venue)),
              div(cls := "field")(label("DOI"), input(`type` := "text", name := "doi", value := p.doi)),
              div(cls := "field")(label("인용수 (직접 입력 가능)"), input(`type` := "text", name := "citation_count", value := p.citationCount.map(_.toString).getOrElse(""), placeholder := "예: 19"))
            ),
            div(cls := "row-3")(
              div(cls := "field")(label("Abstract URL"), input(`type` := "text", name := "abstract_url", value := p.abstractUrl)),
              div(cls := "field")(label("Full Text URL (HTML 우선)"), input(`type` := "text", name := "full_text_url", value := p.fullTextUrl, placeholder := "https://arxiv.org/html/...")),
              div(cls := "field")(
                label("서재함 분류"),
                select(name := "shelf_status")(
                  option(value := "reference", selected := (p.shelfStatus != "core"))("reference"),
                  option(value := "core", selected := (p.shelfStatus == "core"))("core")
                )
              )
            ),
            div(cls := "field")(
              label("논문 레이블 (쉼표 구분, 최대 7개 · 소문자 자동 정규화)"),
              input(`type` := "text", name := "labels", value := p.labels.mkString(", "), placeholder := "예: coding agent, agent harness, evaluation")
            ),
            input(`type` := "hidden", name := "source_id", value := p.sourceId),
            div(button(`type` := "submit", cls := "btn-ghost")("Citation 저장"))
          )
        ),
        div(cls := "paper-footer")(
          div(cls := "links-row")(
            if p.localPdfPath.nonEmpty then
              val pdfFileName = java.nio.file.Paths.get(p.localPdfPath).getFileName.toString
              a(href := s"/papers/${p.paperId}/local-pdf", target := "_blank", cls := "btn-ghost", title := pdfFileName)(s"로컬 PDF ($pdfFileName) ↗")
            else frag(),
            if p.fullTextUrl.nonEmpty then a(href := p.fullTextUrl, target := "_blank", cls := "btn-ghost")(
              if p.fullTextUrl.toLowerCase.contains("/html/") || !p.fullTextUrl.toLowerCase.endsWith(".pdf") then "HTML 원문 ↗" else "Full Text ↗"
            ) else frag(),
            if p.abstractUrl.nonEmpty then a(href := p.abstractUrl, target := "_blank", cls := "btn-ghost")("Abstract ↗") else frag(),
            if p.pdfUrl.nonEmpty then a(href := p.pdfUrl, target := "_blank", cls := "btn-ghost")("외부 PDF ↗") else frag(),
            if p.landingUrl.nonEmpty && p.landingUrl != p.abstractUrl then a(href := p.landingUrl, target := "_blank", cls := "btn-ghost")("Landing ↗") else frag(),
            if p.extractedDocumentId.isDefined then span(cls := "pill pill-ok")(s"✓ 원문 추출됨 (${p.extractedDocumentId.get})") else frag(),
            if p.originalAbstract.nonEmpty then span(cls := "pill pill-info")("✓ Abstract 추출됨") else frag()
          ),
          div(cls := "links-row")(
            form(method := "post", action := s"/papers/${p.paperId}/send-bibdesk")(
              button(`type` := "submit", cls := "btn-ghost")("BibDesk로 보내기")
            ),
            a(href := s"/papers/export.bib?paperId=${p.paperId}", cls := "btn-ghost")(".bib"),
            form(method := "post", action := s"/papers/${p.paperId}/refresh-citation")(
              button(`type` := "submit", cls := "btn-ghost")("인용수 조회")
            ),
            form(method := "post", action := s"/papers/${p.paperId}/resummarize")(
              button(`type` := "submit", cls := "btn-ghost")(
                if p.abstractOrSummary.nonEmpty then "논문 요약 다시 만들기" else "외부 LLM 논문 요약 만들기"
              )
            ),
            {
              val qCount = readingCountByPaper.getOrElse(p.paperId, 0)
              a(href := s"/papers/${p.paperId}/reading", cls := "btn-ghost")(
                if qCount > 0 then s"2-Pass 정독 · 검증 ($qCount)" else "2-Pass 정독 · 검증"
              )
            },
            if !ArxivHtmlResolver.isHtmlUrl(p.fullTextUrl) && CitationIdentifiers.extractArxivId(s"${p.sourceId} ${p.abstractUrl} ${p.pdfUrl}").isDefined then
              form(method := "post", action := s"/papers/${p.paperId}/resolve-html")(
                button(`type` := "submit", cls := "btn-ghost")("arXiv HTML 찾기")
              )
            else frag(),
            if p.localPdfPath.isEmpty && p.pdfUrl.nonEmpty then
              form(method := "post", action := s"/papers/${p.paperId}/download-pdf")(
                button(`type` := "submit", cls := "btn-ghost")("PDF 자동 다운로드")
              )
            else frag(),
            if p.extractedDocumentId.isEmpty && ArxivHtmlResolver.isHtmlUrl(p.fullTextUrl) then
              form(method := "post", action := s"/papers/${p.paperId}/fetch-html")(
                button(`type` := "submit", cls := "btn-ghost")("HTML 원문 수집")
              )
            else frag(),
            if p.extractedDocumentId.isEmpty then
              form(method := "post", action := s"/papers/${p.paperId}/upload-pdf", enctype := "multipart/form-data", cls := "links-row")(
                input(`type` := "file", name := "file", accept := ".pdf,.txt,.md", required := true, cls := "file-input-sm"),
                button(`type` := "submit", cls := "btn-ghost")("PDF 연결")
              )
            else frag(),
            if boundCards.nonEmpty then
              tag("details")(cls := "inline-ask")(
                tag("summary")(cls := "btn-ghost")(s"✓ 추출 완료 (${boundCards.size}장) · 추가 추출?"),
                form(method := "post", action := s"/papers/${p.paperId}/curate", cls := "ask-confirm-box")(
                  span(cls := "meta")("이 논문에서 이미 지식카드가 추출되었습니다. 추가로 지식카드를 더 추출할까요?"),
                  div(style := "margin-top:6px;")(
                    button(`type` := "submit", cls := "btn-primary-sm")("네, 추가로 지식카드 추출 (최대 5장)")
                  )
                )
              )
            else
              form(method := "post", action := s"/papers/${p.paperId}/curate")(
                button(`type` := "submit", cls := "btn-primary-sm")(
                  if p.extractedDocumentId.isDefined then "연결된 원문으로 M1 지식카드 추출 →"
                  else "이 논문(초록)으로 M1 지식카드 추출 →"
                )
              )
          )
        )
      )

    layout(
      "서재함 (Paper Shelf)",
      "papers",
      div(cls := "stack")(
        notice.map(n => div(cls := "alert alert-ok")(n)),
        section(cls := "card")(
          div(cls := "card-header")(
            h2("1. PDF 파일 또는 논문 HTML 링크 등록 → Citation 자동 조회 → 서재함 추가"),
            span(cls := "pill pill-info")("Crossref · OpenAlex · arXiv · PDFBox 3")
          ),
          p(cls := "muted")(
            "PDF 파일이나 공개 HTML 논문 링크(",
            code("https://arxiv.org/html/..."),
            ", ",
            code("https://arxiv.org/abs/..."),
            " 등)를 넣으면 원문 추출 · Citation 서지 조회 후 서재함에 등록하고, ",
            strong("곧바로 외부 LLM 개조식 논문 요약 생성 단계로 이어집니다"),
            "."
          ),
          div(cls := "grid-2")(
            form(method := "post", action := "/papers/intake-pdf", enctype := "multipart/form-data", cls := "kcard stack-sm")(
              h3("① PDF / TXT / MD 파일 업로드"),
              div(cls := "field")(
                label(`for` := "shelf_pdf_file")("논문 파일 (.pdf, .txt, .md)"),
                input(id := "shelf_pdf_file", name := "file", `type` := "file", accept := ".pdf,.txt,.md", required := true)
              ),
              div(cls := "field")(
                label(`for` := "shelf_title_override")("제목 지정 (비우면 Citation 자동 조회)"),
                input(id := "shelf_title_override", name := "title_override", `type` := "text", placeholder := "자동 Citation 조회")
              ),
              div(cls := "row-2")(
                div(cls := "field")(
                  label(`for` := "shelf_status")("서재함 분류"),
                  select(id := "shelf_status", name := "shelf_status")(
                    option(value := "reference", selected := true)("참고 문헌 (reference)"),
                    option(value := "core")("핵심 문헌 (core)")
                  )
                ),
                div(cls := "field")(
                  label(`for` := "pdf_rq_id")("연결할 연구질문 (선택)"),
                  select(id := "pdf_rq_id", name := "rq_id")(
                    option(value := "")("연결 안 함 (공통)"),
                    rqs.map(rq => option(value := rq.rqId)(rq.title))
                  )
                )
              ),
              input(`type` := "hidden", name := "auto_summarize_present", value := "1"),
              label(cls := "checkbox-title", style := "font-size:0.9rem;font-weight:500;")(
                input(`type` := "checkbox", name := "auto_summarize", value := "true", checked := true),
                " 등록 직후 외부 LLM 논문 요약 생성 (m1_paper_summary)"
              ),
              div(cls := "actions")(
                button(`type` := "submit", cls := "btn-primary-sm")("PDF 등록 & 외부 LLM 요약 →")
              )
            ),
            form(method := "post", action := "/papers/intake-html", cls := "kcard stack-sm")(
              h3("② 논문 HTML 링크로 등록"),
              div(cls := "field")(
                label(`for` := "shelf_html_url")("논문 HTML URL (arXiv HTML/abs 또는 공개 논문 페이지)"),
                input(id := "shelf_html_url", name := "html_url", `type` := "text", required := true, placeholder := "https://arxiv.org/html/2607.22585v1")
              ),
              div(cls := "field")(
                label(`for` := "html_title_override")("제목 지정 (비우면 자동 추출)"),
                input(id := "html_title_override", name := "title_override", `type` := "text", placeholder := "자동 Citation / HTML 제목")
              ),
              div(cls := "row-2")(
                div(cls := "field")(
                  label(`for` := "html_shelf_status")("서재함 분류"),
                  select(id := "html_shelf_status", name := "shelf_status")(
                    option(value := "reference", selected := true)("참고 문헌 (reference)"),
                    option(value := "core")("핵심 문헌 (core)")
                  )
                ),
                div(cls := "field")(
                  label(`for` := "html_rq_id")("연결할 연구질문 (선택)"),
                  select(id := "html_rq_id", name := "rq_id")(
                    option(value := "")("연결 안 함 (공통)"),
                    rqs.map(rq => option(value := rq.rqId)(rq.title))
                  )
                )
              ),
              input(`type` := "hidden", name := "auto_summarize_present", value := "1"),
              label(cls := "checkbox-title", style := "font-size:0.9rem;font-weight:500;")(
                input(`type` := "checkbox", name := "auto_summarize", value := "true", checked := true),
                " 등록 직후 외부 LLM 논문 요약 생성 (m1_paper_summary)"
              ),
              div(cls := "actions")(
                button(`type` := "submit", cls := "btn-primary-sm")("HTML 등록 & 외부 LLM 요약 →")
              )
            )
          )
        ),
        if totalPaperCount == 0 then
          section(cls := "card")(
            h2("2. 서재함 논문 목록 (0)"),
            p(cls := "muted")("아직 서재함에 등록된 논문이 없습니다. 위에서 PDF를 올리거나 '연구질문 · 문헌탐색' 탭에서 논문을 선택해 보세요.")
          )
        else
          div(cls := "stack")(
            section(cls := "card")(
              div(cls := "card-header")(
                div(
                  h3(
                    if selectedLabels.nonEmpty then s"서재함 도구 & 레이블 필터 (${papers.size} / 전체 ${totalPaperCount}편)"
                    else s"서재함 도구 · BibDesk · PDF 파일명 정리 (총 ${totalPaperCount}편)"
                  ),
                  p(cls := "muted", style := "margin:0;")(
                    code("data/research_fellow.bib"),
                    " 자동 갱신 (Abstract → ",
                    code("abstract"),
                    ", 요약 → ",
                    code("annote"),
                    ", 레이블 → ",
                    code("keywords"),
                    ") · PDF는 ",
                    code("연도_제1저자_핵심제목요약.pdf"),
                    "(50자 이내, 중복 저장 방지)로 보관됩니다."
                  )
                ),
                div(cls := "links-row")(
                  if selectedLabels.nonEmpty then
                    a(href := "/papers", cls := "btn-ghost")(s"레이블 필터 해제 (${selectedLabels.size}) ✕")
                  else frag(),
                  form(method := "post", action := "/papers/normalize-pdf-names")(
                    button(`type` := "submit", cls := "btn-ghost")("기존 PDF 파일명 일괄 정리")
                  ),
                  a(href := "/papers/export.bib", cls := "btn-ghost")("전체 .bib 다운로드"),
                  form(method := "post", action := "/papers/send-bibdesk")(
                    button(`type` := "submit", cls := "btn-primary-sm")("전체 BibDesk로 보내기 →")
                  )
                )
              ),
              if labelCounts.nonEmpty then
                div(cls := "label-filter-bar", style := "margin-bottom:0;")(
                  a(
                    href := "/papers",
                    cls := (if selectedLabels.isEmpty then "tag-link tag-link-active" else "tag-link")
                  )(s"전체 ($totalPaperCount)"),
                  labelCounts.map { case (lbl, cnt) =>
                    val isActive = selectedLabels.exists(_.equalsIgnoreCase(lbl))
                    a(
                      href := togglePaperLabelHref(lbl),
                      cls := (if isActive then "tag-link tag-link-active" else "tag-link")
                    )((if isActive then "✓ " else "") + s"#$lbl ($cnt)")
                  },
                  if selectedLabels.size >= 2 then
                    div(cls := "links-row", style := "width:100%;margin-top:6px;padding-top:6px;border-top:1px solid #e2e8f0;")(
                      span(cls := "meta")("멀티 선택 조건:"),
                      a(
                        href := buildPapersHref(selectedLabels, "and"),
                        cls := (if matchMode == "and" then "pill pill-info" else "pill pill-muted"),
                        style := "text-decoration:none;"
                      )("AND (모두 포함)"),
                      a(
                        href := buildPapersHref(selectedLabels, "or"),
                        cls := (if matchMode == "or" then "pill pill-info" else "pill pill-muted"),
                        style := "text-decoration:none;"
                      )("OR (하나라도 포함)")
                    )
                  else frag()
                )
              else
                div(cls := "meta", style := "margin-top:8px;")("아직 논문 레이블이 부여된 논문이 없습니다. 논문을 요약(또는 '논문 요약 다시 만들기')하면 최대 7개의 레이블이 자동 생성되어 이곳에서 필터링할 수 있습니다.")
            ),
            if papers.isEmpty then
              section(cls := "card")(
                p(cls := "muted")("선택한 레이블 조건에 해당하는 서재함 논문이 없습니다."),
                a(href := "/papers", cls := "btn-ghost")("전체 논문 보기 →")
              )
            else frag(),
            rqGroups.map { case (rqId, rqTitle, groupPapers) =>
              section(cls := "card")(
                div(cls := "card-header")(
                  div(
                    span(cls := "pill pill-info")("연구질문 그룹"),
                    " ",
                    h2(style := "display:inline;margin-left:6px;")(s"$rqTitle (${groupPapers.size}편)")
                  ),
                  div(cls := "links-row")(
                    a(href := s"/papers/export.bib?rqId=$rqId", cls := "btn-ghost")("그룹 .bib"),
                    form(method := "post", action := "/papers/send-bibdesk")(
                      input(`type` := "hidden", name := "rq_id", value := rqId),
                      button(`type` := "submit", cls := "btn-ghost")("그룹 BibDesk로 보내기")
                    ),
                    code(rqId)
                  )
                ),
                div(cls := "stack alt-list")(
                  groupPapers.map(p => renderPaperCard(p, activeGroupRqId = Some(rqId)))
                )
              )
            },
            if unlinkedPapers.nonEmpty then
              section(cls := "card")(
                div(cls := "card-header")(
                  h2(s"공통 / 연구질문 미연결 논문 (${unlinkedPapers.size}편)"),
                  a(href := "/", cls := "btn-ghost")("+ 새 연구질문 등록")
                ),
                div(cls := "stack alt-list")(
                  unlinkedPapers.map(p => renderPaperCard(p, activeGroupRqId = None))
                )
              )
            else frag()
          )
      )
    )

  // --- 2b. Phase 1: 2-Pass Paper Reading & Evidence Investigation Workspace ---

  def paperReadingPage(
      paper: PreservedPaper,
      questions: List[ReadingQuestionRecord],
      reviews: List[EvidenceReviewRecord],
      rqs: List[ResearchQuestionRecord],
      notice: Option[String]
  ): String =
    val reviewsByQ = reviews.groupBy(_.questionId)

    def verdictBadge(v: String): Frag = v match
      case "supported"    => span(cls := "pill pill-ok")("✓ supported (원문 지지)")
      case "revised"      => span(cls := "pill pill-info")("✎ revised (수정·한정 필요)")
      case "contradicted" => span(cls := "pill pill-err")("✕ contradicted (반박됨)")
      case "insufficient" => span(cls := "pill pill-warn")("? insufficient (근거 불충분)")
      case other          => span(cls := "pill pill-muted")(other)

    layout(
      s"2-Pass 정독 · ${paper.title}",
      "papers",
      div(cls := "stack")(
        notice.map(n => div(cls := "alert alert-info")(n)),
        section(cls := "card")(
          div(cls := "card-header")(
            div(
              span(cls := "pill pill-info")("M1 · 2-Pass 논문 정독 & 근거 재검증"),
              h2(style := "margin-top:6px;")(paper.title),
              div(cls := "meta")(
                if paper.authors.nonEmpty then s"Authors: ${paper.authors.mkString(", ")}" else "Authors: -",
                if paper.publicationYear.nonEmpty then s" (${paper.publicationYear})" else "",
                if paper.extractedDocumentId.isDefined then s" · ✓ 추출 원문 연결됨 (${paper.extractedDocumentId.get})"
                else " · ⚠ 원문 미추출 (요약/초록 기반으로 실행됨)"
              )
            ),
            div(cls := "links-row")(
              a(href := s"/papers?focusPaper=${paper.paperId}#${paper.paperId}", cls := "btn-ghost")("← 서재함으로 돌아가기"),
              form(method := "post", action := s"/papers/${paper.paperId}/curate")(
                button(`type` := "submit", cls := "btn-ghost")("직접 M1 지식카드 추출 →")
              )
            )
          ),
          form(method := "post", action := s"/papers/${paper.paperId}/reading/start", cls := "intent-bar", style := "margin-top:10px;")(
            div(
              strong("Pass 1 · 1차 정독 질문 생성"),
              div(cls := "meta")("논문 원문을 읽고 핵심 주장·실험·한계를 점검할 정독 질문과 잠정 답변(근거 포함)을 생성합니다.")
            ),
            div(cls := "intent-controls")(
              select(name := "rq_id", cls := "select-sm")(
                option(value := "")("연결된 연구질문 자동 사용"),
                rqs.map(rq => option(value := rq.rqId)(rq.title))
              ),
              select(name := "max_questions", cls := "select-sm")(
                option(value := "6", selected := true)("최대 6개 질문"),
                option(value := "4")("최대 4개 질문"),
                option(value := "8")("최대 8개 질문")
              ),
              button(`type` := "submit", cls := "btn-primary-sm")("Pass 1 정독 질문 생성 →")
            )
          )
        ),
        section(cls := "card")(
          div(cls := "card-header")(
            h2(s"1차 정독 질문 & 2차 원문 재검증 이력 (${questions.size}건)"),
            span(cls := "meta")("Pass 2 재검증 결과는 1차 잠정 답변을 덮어쓰지 않고 별도로 누적 기록됩니다.")
          ),
          if questions.isEmpty then
            p(cls := "muted")("아직 생성된 정독 질문이 없습니다. 위 'Pass 1 정독 질문 생성 →' 버튼으로 시작해 보세요.")
          else
            form(method := "post", action := s"/papers/${paper.paperId}/reading/action", cls := "stack")(
              div(cls := "intent-bar")(
                span(cls := "meta")("아래에서 질문을 선택한 뒤 Pass 2 원문 재검증 또는 지식카드 승인 검토로 넘기세요."),
                div(cls := "links-row")(
                  button(`type` := "submit", name := "reading_action", value := "investigate", cls := "btn-ghost")(
                    "Pass 2 · 선택 질문 원문 재검증 →"
                  ),
                  button(`type` := "submit", name := "reading_action", value := "curate", cls := "btn-primary-sm")(
                    "선택 질문 → 지식카드 승인 검토 →"
                  )
                )
              ),
              div(cls := "stack-sm alt-list")(
                questions.zipWithIndex.map { case (q, idx) =>
                  val qReviews = reviewsByQ.getOrElse(q.questionId, Nil)
                  val statusPill = q.status match
                    case "curated"      => span(cls := "pill pill-ok")("✓ 지식카드 반영됨")
                    case "investigated" => span(cls := "pill pill-info")("✓ Pass 2 검증 완료")
                    case _              => span(cls := "pill pill-muted")("Pass 1 대기")
                  div(cls := "kcard alt-item")(
                    div(cls := "card-header")(
                      label(cls := "checkbox-title")(
                        input(`type` := "checkbox", name := "question_id", value := q.questionId, checked := (q.status != "curated")),
                        " ",
                        strong(s"Q${idx + 1}. ${q.question}")
                      ),
                      div(cls := "links-row")(statusPill, code(q.questionId))
                    ),
                    div(cls := "paper-common-section")(
                      div(cls := "section-tag")("Pass 1 · 1차 정독 잠정 답변 (원본 보존)"),
                      scalatags.Text.all.p(strong("잠정 답변: "), q.tentativeAnswer),
                      if q.evidence.nonEmpty then
                        div(style := "margin-top:6px;")(
                          strong("근거 힌트:"),
                          ul(cls := "quote-list")(q.evidence.map(e => li(e)))
                        )
                      else frag(),
                      if q.uncertainty.nonEmpty then scalatags.Text.all.p(strong("불확실성 / 2차 확인 포인트: "), q.uncertainty) else frag(),
                      if q.researchRelevance.nonEmpty then scalatags.Text.all.p(strong("연구 맥락 관련성 및 반론: "), q.researchRelevance) else frag(),
                      if q.suggestedLabels.nonEmpty then
                        div(cls := "links-row", style := "margin-top:6px;")(
                          q.suggestedLabels.map(l => span(cls := "tag")(s"#$l"))
                        )
                      else frag()
                    ),
                    if qReviews.nonEmpty then
                      div(cls := "paper-rq-section", style := "margin-top:10px;")(
                        div(cls := "section-tag-rq")(s"Pass 2 · 원문 재검증 결과 (${qReviews.size}건)"),
                        div(cls := "stack-sm", style := "margin-top:6px;")(
                          qReviews.map { rev =>
                            div(cls := "rq-link-box rq-link-box-active")(
                              div(cls := "run-item-top")(
                                verdictBadge(rev.verdict),
                                span(cls := "meta")(s"${rev.reviewId} · ${rev.createdAt.take(19).replace("T", " ")}")
                              ),
                              scalatags.Text.all.p(strong("수정·검증된 답변: "), rev.refinedAnswer),
                              if rev.additionalEvidence.nonEmpty then
                                div(
                                  strong("추가 원문 근거:"),
                                  ul(cls := "quote-list")(rev.additionalEvidence.map(e => li(e)))
                                )
                              else frag(),
                              if rev.remainingUncertainty.nonEmpty then
                                scalatags.Text.all.p(strong("남은 불확실성: "), rev.remainingUncertainty)
                              else frag()
                            )
                          }
                        )
                      )
                    else frag()
                  )
                }
              )
            )
        )
      )
    )

  // --- 3. Direct M1 Curation & PDF Upload Page ---

  def curationHomePage(
      app: ResearchFellowApp,
      runs: List[WorkflowRunRecord],
      cachedDocs: List[ExtractedDocument],
      shelfPapers: List[PreservedPaper],
      cardsByPaper: Map[String, List[KnowledgeCard]],
      ollamaStatus: Either[String, String]
  ): String =
    val curationRuns = runs.filter(_.workflowId == "m1_document_curation")
    val (alreadyCuratedPapers, pendingPapers) = shelfPapers.partition(p => cardsByPaper.getOrElse(p.paperId, Nil).nonEmpty)
    val statusBadge = ollamaStatus match
      case Right(msg) => span(cls := "pill pill-ok")(s"● $msg")
      case Left(_)    => span(cls := "pill pill-muted")("○ Ollama 미연결 (external_manual 모드 사용 가능)")

    layout(
      "M1 문서 큐레이션",
      "curation",
      div(cls := "grid-2")(
        div(cls := "stack")(
          section(cls := "card")(
            div(cls := "card-header")(
              h2(s"1. 지식카드 미추출 서재함 논문 (${pendingPapers.size})"),
              a(href := "/papers", cls := "btn-ghost")("서재함 관리 →")
            ),
            p(cls := "muted")("모든 승인 지식 카드는 서재함 논문(paper_id + Citation)에 바인딩됩니다. 추출이 끝난 논문은 아래 완료 이력으로 이동합니다."),
            if pendingPapers.isEmpty then
              p(cls := "muted")("미추출 대기 중인 논문이 없습니다.")
            else
              div(cls := "stack-sm alt-list")(
                pendingPapers.take(8).map { p =>
                  div(cls := "intent-bar alt-item")(
                    div(
                      strong(p.title),
                      " ",
                      code(p.paperId),
                      if p.extractedDocumentId.isDefined then span(cls := "pill pill-ok", style := "margin-left:6px;")("원문 연결됨") else frag()
                    ),
                    form(method := "post", action := s"/papers/${p.paperId}/curate")(
                      button(`type` := "submit", cls := "btn-primary-sm")("지식카드 추출 (최대 5장) →")
                    )
                  )
                }
              ),
            if alreadyCuratedPapers.nonEmpty then
              tag("details")(style := "margin-top:14px;")(
                tag("summary")(cls := "meta", style := "cursor:pointer;font-weight:600;")(
                  s"✓ 이미 지식카드 추출 완료된 논문 (${alreadyCuratedPapers.size}편) — 추가 추출이 필요하면 펼치기"
                ),
                div(cls := "stack-sm alt-list", style := "margin-top:10px;")(
                  alreadyCuratedPapers.map { p =>
                    val cnt = cardsByPaper.getOrElse(p.paperId, Nil).size
                    div(cls := "intent-bar alt-item")(
                      div(
                        strong(p.title),
                        " ",
                        span(cls := "pill pill-ok")(s"카드 ${cnt}장 완료")
                      ),
                      form(method := "post", action := s"/papers/${p.paperId}/curate")(
                        button(`type` := "submit", cls := "btn-ghost")("+ 추가로 추출하기")
                      )
                    )
                  }
                )
              )
            else frag()
          ),
          section(cls := "card")(
            div(cls := "card-header")(
              h2("2. PDF / TXT / MD 업로드 (Citation 조회·서재함 등록 후 실행)"),
              span(cls := "pill pill-info")("pdftotext + PDFBox 3 + Crossref")
            ),
            p(cls := "muted")(
              "로컬 PDF/TXT/MD에서 원문을 결정론적으로 추출·캐시(",
              code("data/extracted_documents/"),
              ")한 뒤 바로 ",
              code("m1_document_curation"),
              " 워크플로우를 시작합니다."
            ),
            form(method := "post", action := "/curation/upload", enctype := "multipart/form-data", cls := "stack")(
              div(cls := "field")(
                label(`for` := "upload_file")("파일 선택 (.pdf, .txt, .md)"),
                input(id := "upload_file", name := "file", `type` := "file", accept := ".pdf,.txt,.md", required := true)
              ),
              div(cls := "row-3")(
                div(cls := "field")(
                  label(`for` := "upload_title")("문서 제목 (비우면 자동 추정)"),
                  input(id := "upload_title", name := "document_title", `type` := "text", placeholder := "자동 추정")
                ),
                div(cls := "field")(
                  label(`for` := "upload_max_cards")("최대 카드 수"),
                  select(id := "upload_max_cards", name := "max_cards")(
                    option(value := "5", selected := true)("5"),
                    option(value := "4")("4"),
                    option(value := "3")("3"),
                    option(value := "2")("2"),
                    option(value := "1")("1")
                  )
                ),
                div(cls := "field")(
                  label(`for` := "upload_mode")("LLM 실행 모드"),
                  select(id := "upload_mode", name := "execution_mode")(
                    option(value := "external_manual", selected := true)("external_manual"),
                    option(value := "local")(s"local (${app.policy.ollama.model})")
                  )
                )
              ),
              div(cls := "actions")(
                button(`type` := "submit", cls := "btn-primary")("PDF/문서 추출 & M1 큐레이션 시작 →")
              )
            )
          ),
          section(cls := "card")(
            div(cls := "card-header")(
              h2("3. 텍스트 직접 입력 큐레이션"),
              statusBadge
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
                    option(value := "5", selected := true)("5"),
                    option(value := "4")("4"),
                    option(value := "3")("3"),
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
                textarea(id := "source_text", name := "source_text", rows := 8, required := true, placeholder := "분석할 논문 초록이나 발췌 본문을 붙여 넣으세요...")()
              ),
              div(cls := "actions")(
                button(`type` := "submit", cls := "btn-primary")("워크플로우 실행 →")
              )
            )
          )
        ),
        div(cls := "stack")(
          section(cls := "card")(
            h2(s"추출 캐시된 문서 (${cachedDocs.size})"),
            p(cls := "muted")("동일 PDF 재업로드 시 재추출하지 않고 캐시된 텍스트를 재사용합니다."),
            if cachedDocs.isEmpty then p(cls := "muted")("아직 추출된 PDF/문서가 없습니다.")
            else
              div(cls := "stack-sm")(
                cachedDocs.map { d =>
                  div(cls := "kcard")(
                    div(cls := "run-item-top")(
                      strong(d.title),
                      span(cls := "pill pill-muted")(d.extractionEngine)
                    ),
                    div(cls := "meta")(
                      code(d.documentId),
                      s" · ${d.fileName} · ${d.pages.size}/${d.originalPageCount}쪽"
                    ),
                    form(method := "post", action := s"/documents/${d.documentId}/curate", style := "margin-top:8px;")(
                      button(`type` := "submit", cls := "btn-primary-sm")("캐시 문서로 M1 큐레이션 →")
                    )
                  )
                }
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
                .orElse(r.context.get("paper_title"))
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

  def runDetailPage(
      run: WorkflowRunRecord,
      notice: Option[String] = None,
      existingPaperIds: Set[String] = Set.empty,
      canonicalPaperIdFn: LiteratureCandidate => String = _ => "",
      discoveryPromptOpt: Option[String] = None
  ): String =
    val runTitle = run.context.get("intent_title")
      .orElse(run.context.get("paper_title"))
      .orElse(run.context.get("question_title"))
      .orElse(run.context.get("document_title"))
      .map(_.str)
      .getOrElse(run.workflowId)

    val bodyContent: Frag = run.status match
      case RunStatus.AwaitingExternalLlm =>
        val pendingObj   = run.pending.map(_.obj).getOrElse(ujson.Obj().obj)
        val promptText   = pendingObj.get("prompt").map(_.str).getOrElse("")
        val message      = pendingObj.get("message").map(_.str).getOrElse("")
        val taskId       = pendingObj.get("task_id").map(_.str).getOrElse("")
        val isLitJson    = taskId == "discover_literature_candidates"
        val isPaperSum   = taskId == "summarize_paper"
        val isReadingQ   = taskId == "extract_reading_questions"
        val isEvidenceRv = taskId == "investigate_reading_evidence"
        val isJsonTask   = isLitJson || isPaperSum || isReadingQ || isEvidenceRv
        val sampleResp   =
          if isLitJson then SampleLiteratureJsonResponse
          else if isPaperSum then SamplePaperSummaryJsonResponse
          else if isReadingQ then SampleReadingQuestionsJsonResponse
          else if isEvidenceRv then SampleEvidenceReviewJsonResponse
          else SampleCurationLlmResponse
        val placeholderText =
          if isLitJson then """외부 LLM이 출력한 JSON 응답({ "search_summary": "...", "papers": [...] })을 붙여 넣으세요"""
          else if isPaperSum then """외부 LLM이 출력한 논문 요약 JSON({ "overview": "...", "background": [...], "methodology": [...], "key_findings": [...], "conclusions": [...], "quick_take": [...], "labels": [...] })을 붙여 넣으세요"""
          else if isReadingQ then """외부 LLM이 출력한 1차 정독 질문 JSON({ "questions": [...] })을 붙여 넣으세요"""
          else if isEvidenceRv then """외부 LLM이 출력한 2차 근거 검증 JSON({ "reviews": [...] })을 붙여 넣으세요"""
          else "외부 LLM이 출력한 Title:/Claim:/Evidence:... 전체 텍스트를 붙여 넣으세요"

        val paperIdOpt   = run.context.get("paper_id").flatMap(_.strOpt).filter(_.nonEmpty)

        div(cls := "stack")(
          div(cls := "alert alert-info")(
            strong(s"External LLM 경계에서 일시 정지됨 ($taskId): "),
            message,
            if isPaperSum && paperIdOpt.isDefined then
              frag(" ", a(href := s"/papers?focusPaper=${paperIdOpt.get}#${paperIdOpt.get}", style := "margin-left:8px;")("서재함으로 바로 이동 (요약 나중에 생성) →"))
            else frag()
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
              h3(if isJsonTask then "2. 외부 LLM JSON 응답 붙여넣기" else "2. 외부 LLM 응답 붙여넣기"),
              button(`type` := "button", cls := "btn-ghost", onclick := "fillSampleLlmResponse()")(
                if isLitJson then "샘플 JSON 문헌 응답 채우기"
                else if isPaperSum then "샘플 논문 요약 JSON 채우기"
                else "샘플 LLM 응답 채우기"
              )
            ),
            form(method := "post", action := s"/runs/${run.runId}/external-llm", cls := "stack")(
              textarea(id := "raw_response", name := "raw_response", rows := 14, required := true, placeholder := placeholderText)(),
              div(cls := "actions")(
                button(`type` := "submit", cls := "btn-primary")(
                  if isLitJson then "결정론 JSON 검증 & 후보 논문 검토로 이동 →"
                  else if isPaperSum then "결정론 JSON 검증 & 서재함 논문 요약 반영 →"
                  else if isReadingQ then "결정론 JSON 검증 & 1차 정독 질문 저장 →"
                  else if isEvidenceRv then "결정론 JSON 검증 & 2차 근거 검증 저장 →"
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
        val sourceCount = discovery.mergedSources.size.max(1)
        div(cls := "stack")(
          notice.map(n => div(cls := "alert alert-ok")(n)),
          div(cls := "alert alert-warn")(
            strong(s"문헌 후보 검토 대기 중 (${discovery.papers.size}편 후보 · 외부 LLM 응답 ${sourceCount}건 반영): "),
            if discovery.mergedSources.nonEmpty then
              span(cls := "pill pill-info", style := "margin-left:6px;")(discovery.mergedSources.mkString(" + "))
            else frag(),
            div(cls := "summary-paragraphs", style := "margin-top:6px;")(discovery.searchSummary)
          ),
          section(cls := "card")(
            tag("details")(
              tag("summary")(style := "cursor:pointer;font-weight:700;color:#0969da;")(
                s"+ 다른 외부 LLM 응답 추가 병합 (Gemini / ChatGPT / Claude 등 · 현재 ${sourceCount}건 반영됨)"
              ),
              div(cls := "stack-sm", style := "margin-top:12px;")(
                p(cls := "muted", style := "margin:0;")(
                  "같은 연구질문 프롬프트를 다른 외부 LLM에 실행한 JSON 응답을 붙여넣으면 DOI · arXiv ID · 제목 기준으로 중복을 자동 통합하고, 여러 LLM이 공통 추천한 논문을 상단에 강조 표시합니다."
                ),
                discoveryPromptOpt.map { promptTxt =>
                  tag("details")(
                    tag("summary")(cls := "meta", style := "cursor:pointer;font-weight:600;")("📋 다른 LLM에 붙여넣을 연구질문 프롬프트 다시 보기 / 복사"),
                    div(style := "margin-top:8px;")(
                      button(`type` := "button", cls := "btn-ghost", onclick := "copyPrompt()", style := "margin-bottom:6px;")("프롬프트 복사"),
                      pre(id := "rendered-prompt", cls := "prompt-box")(promptTxt)
                    )
                  )
                },
                form(method := "post", action := s"/runs/${run.runId}/merge-literature-llm", cls := "stack-sm")(
                  div(cls := "field")(
                    label(`for` := "merge_source_label")("외부 LLM 이름 메모 (선택)"),
                    input(id := "merge_source_label", name := "source_label", `type` := "text", placeholder := "예: Gemini, ChatGPT, Claude, Perplexity")
                  ),
                  div(cls := "field")(
                    label(`for` := "merge_raw_response")("추가 외부 LLM JSON 응답 붙여넣기"),
                    textarea(id := "merge_raw_response", name := "raw_response", rows := 8, required := true, placeholder := """{ "search_summary": "...", "papers": [...] }""")()
                  ),
                  div(cls := "actions")(
                    button(`type` := "submit", cls := "btn-primary-sm")("결정론 JSON 검증 & 현재 후보 목록에 병합 →")
                  )
                )
              )
            )
          ),
          form(method := "post", action := s"/runs/${run.runId}/interaction", cls := "stack alt-list")(
            discovery.papers.zipWithIndex.map { case (c, idx) =>
              val alreadyOnShelf = existingPaperIds.contains(canonicalPaperIdFn(c))
              div(cls := "card candidate-card alt-item")(
                div(cls := "card-header")(
                  label(cls := "checkbox-title")(
                    input(`type` := "checkbox", name := "selected_candidate_id", value := c.candidateId, checked := (c.foundByCount > 1 || c.relevanceScore >= 80)),
                    " ",
                    strong(s"#${idx + 1}. ${c.title}"),
                    if c.publicationYear.nonEmpty then span(cls := "pill pill-muted")(c.publicationYear) else frag()
                  ),
                  div(cls := "links-row")(
                    if c.foundByCount > 1 then
                      span(cls := "pill pill-ok")(s"★ ${c.foundByCount}개 LLM 공통 추천 (${c.recommendedBy.mkString(", ")})")
                    else if c.recommendedBy.nonEmpty then
                      span(cls := "pill pill-muted")(s"출처: ${c.recommendedBy.mkString(", ")}")
                    else frag(),
                    if alreadyOnShelf then
                      span(cls := "pill pill-warn")("서재함에 이미 있음 · 선택 시 병합")
                    else frag(),
                    renderCitationBadge(c.citationCount, CitationDate.currentYearMonth(), ""),
                    span(cls := "pill pill-info")(s"관련도 ${c.relevanceScore}"),
                    if c.sourceId.nonEmpty then code(c.sourceId) else frag()
                  )
                ),
                div(cls := "meta")(
                  if c.authors.nonEmpty then s"Authors: ${c.authors.mkString(", ")}" else "Authors: -",
                  c.citationCount.map(cnt => s" · ${if c.citationSource.nonEmpty then c.citationSource else "citations"}: $cnt").getOrElse("")
                ),
                if c.labels.nonEmpty then
                  div(cls := "links-row", style := "margin-top:6px;")(
                    c.labels.map(lbl => span(cls := "tag")(s"#$lbl"))
                  )
                else frag(),
                if c.warnings.nonEmpty then
                  div(cls := "alert alert-warn", style := "margin-top:8px;")(
                    ul(cls := "warn-list")(c.warnings.map(w => li(w)))
                  )
                else frag(),
                div(cls := "meta-block", style := "margin-top:8px;")(
                  renderQuickTakeBlock(c.quickTake),
                  if c.whyRelevant.nonEmpty then scalatags.Text.all.p(strong("연구질문 관련 이유: "), c.whyRelevant) else frag(),
                  if c.abstractOrSummary.nonEmpty then scalatags.Text.all.p(strong("핵심 요약 / 초록: "), c.abstractOrSummary) else frag(),
                  if c.caution.nonEmpty then scalatags.Text.all.p(strong("주의사항: "), c.caution) else frag()
                ),
                div(cls := "links-row", style := "margin-top:8px;")(
                  if c.fullTextUrl.nonEmpty then a(href := c.fullTextUrl, target := "_blank", cls := "btn-ghost")(
                    if c.fullTextUrl.toLowerCase.contains("/html/") || !c.fullTextUrl.toLowerCase.endsWith(".pdf") then "HTML 원문 ↗" else "Full Text ↗"
                  ) else frag(),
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
            strong("연구자 승인 대기 중 "),
            code(drId),
            " — 승인된 카드만 ",
            code("knowledge_cards.jsonl"),
            "에 기록됩니다. 유사 카드 묶기·충돌 정리는 승인 후 ",
            a(href := "/knowledge/consolidate")("승인 지식 → 유사 카드·충돌 정리"),
            "에서 한꺼번에 처리할 수 있습니다."
          ),
          form(method := "post", action := s"/runs/${run.runId}/interaction", cls := "stack alt-list")(
            candidates.zipWithIndex.map { case (c, idx) =>
              val defaultAction = if !c.groundedInSource then "hold" else "approve"
              div(cls := "card candidate-card alt-item")(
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
                  renderVerbatimQuotesBox(c.sourceExcerpt, c.evidence),
                  p(strong("Labels: "), c.labels.map(l => span(cls := "tag")(l))),
                  p(strong("적용 조건 (Conditions): "), c.conditions),
                  p(strong("주장 적용 한계 (Claim Limits): "), c.limits)
                ),
                div(cls := "decision-row")(
                  label(cls := "radio-pill")(
                    input(`type` := "radio", name := s"action_${c.candidateId}", value := "approve", checked := (defaultAction == "approve")),
                    " 승인 (knowledge_cards.jsonl 반영)"
                  ),
                  label(cls := "radio-pill")(
                    input(`type` := "radio", name := s"action_${c.candidateId}", value := "hold", checked := (defaultAction == "hold")),
                    " 보류 (반영 안 함)"
                  ),
                  label(cls := "radio-pill")(
                    input(`type` := "radio", name := s"action_${c.candidateId}", value := "reject"),
                    " 거절"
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
              input(`type` := "hidden", name := "target_paper_count", value := "12"),
              button(`type` := "submit", cls := "btn-primary")("바로 M1 외부 LLM 문헌 탐색(JSON) 시작 →")
            )
          )
        )

      case RunStatus.Completed if run.workflowId == "m1_paper_reading_summary" =>
        val paperId   = run.context.get("paper_id").map(_.str).getOrElse("")
        val questions = run.context.get("saved_questions").map(v => read[List[ReadingQuestionRecord]](v)).getOrElse(Nil)
        div(cls := "stack")(
          div(cls := "alert alert-ok")(strong(s"Pass 1 · 1차 정독 질문 ${questions.size}건 저장 완료!")),
          div(cls := "card")(
            ul(cls := "warn-list")(
              questions.map(q => li(strong(q.question), " — ", q.tentativeAnswer))
            ),
            div(cls := "actions", style := "margin-top:16px;")(
              a(href := s"/papers/$paperId/reading", cls := "btn-primary")("2-Pass 정독 작업실로 이동 (Pass 2 재검증 / 카드 승격) →")
            )
          )
        )

      case RunStatus.Completed if run.workflowId == "m1_evidence_investigation" =>
        val paperId = run.context.get("paper_id").map(_.str).getOrElse("")
        val reviews = run.context.get("saved_reviews").map(v => read[List[EvidenceReviewRecord]](v)).getOrElse(Nil)
        div(cls := "stack")(
          div(cls := "alert alert-ok")(strong(s"Pass 2 · 원문 근거 재검증 ${reviews.size}건 완료! "), "(1차 질문 원본은 그대로 보존되었습니다.)"),
          div(cls := "card")(
            ul(cls := "warn-list")(
              reviews.map(r => li(code(r.questionId), " ", span(cls := "pill pill-info")(r.verdict), " — ", r.refinedAnswer))
            ),
            div(cls := "actions", style := "margin-top:16px;")(
              a(href := s"/papers/$paperId/reading", cls := "btn-primary")("2-Pass 정독 작업실로 돌아가기 (지식카드 승격 검토) →")
            )
          )
        )

      case RunStatus.Completed if run.workflowId == "m1_paper_summary" =>
        val updatedPaper = read[PreservedPaper](run.context("updated_paper"))
        div(cls := "stack")(
          div(cls := "alert alert-ok")(strong("서재함 논문 요약 업데이트 완료! "), updatedPaper.title),
          div(cls := "card")(
            if updatedPaper.labels.nonEmpty then
              div(cls := "links-row", style := "margin-bottom:10px;")(
                updatedPaper.labels.map(lbl => span(cls := "tag")(s"#$lbl"))
              )
            else frag(),
            renderQuickTakeBlock(updatedPaper.quickTake),
            div(cls := "summary-paragraphs", style := "margin-top:10px;")(updatedPaper.abstractOrSummary),
            div(cls := "actions links-row", style := "margin-top:16px;")(
              a(href := s"/papers?focusPaper=${updatedPaper.paperId}#${updatedPaper.paperId}", cls := "btn-primary")("서재함에서 업데이트된 논문 보기 →"),
              form(method := "post", action := s"/papers/${updatedPaper.paperId}/curate")(
                button(`type` := "submit", cls := "btn-ghost")("이 논문으로 M1 지식카드 추출 →")
              )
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
              a(href := "/ledger", cls := "btn-ghost")("원장 로그 보기 →")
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
            div(cls := "actions links-row", style := "margin-top: 16px;")(
              a(href := "/knowledge", cls := "btn-primary")("전체 승인 지식 카드 보기 →"),
              a(href := "/knowledge/consolidate", cls := "btn-ghost")("유사 카드 묶기 · 충돌 정리 →"),
              a(href := "/ledger", cls := "btn-ghost")("원장 로그 보기 →")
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

  // --- 5. Dedicated Approved Knowledge Cards Page (Multi-Select Labels + Label Merge) ---

  def knowledgePage(
      cards: List[KnowledgeCard],
      totalCardCount: Int,
      labelCounts: List[(String, Int)],
      filterPaperId: Option[String],
      selectedLabels: List[String],
      matchMode: String,
      notice: Option[String]
  ): String =
    def buildKnowledgeHref(labelsList: List[String], mode: String, paperOpt: Option[String]): String =
      val params = scala.collection.mutable.ListBuffer.empty[String]
      paperOpt.foreach(p => params += s"paperId=${java.net.URLEncoder.encode(p, java.nio.charset.StandardCharsets.UTF_8)}")
      if labelsList.nonEmpty then
        val joined = labelsList.distinct.mkString(",")
        params += s"labels=${java.net.URLEncoder.encode(joined, java.nio.charset.StandardCharsets.UTF_8)}"
      if mode != "and" then params += s"match=$mode"
      if params.isEmpty then "/knowledge" else "/knowledge?" + params.mkString("&")

    def toggleLabelHref(lbl: String): String =
      val next =
        if selectedLabels.exists(_.equalsIgnoreCase(lbl)) then selectedLabels.filterNot(_.equalsIgnoreCase(lbl))
        else selectedLabels :+ lbl
      buildKnowledgeHref(next, matchMode, filterPaperId)

    layout(
      "승인 지식 카드",
      "knowledge",
      div(cls := "stack")(
        notice.map(n => div(cls := "alert alert-ok")(n)),
        section(cls := "card")(
          div(cls := "card-header")(
            div(
              h2(
                if selectedLabels.nonEmpty || filterPaperId.isDefined then
                  s"승인 지식 카드 (${cards.size} / 전체 ${totalCardCount}건)"
                else s"승인 지식 카드 (${cards.size}건)"
              ),
              p(cls := "muted")(
                code("data/knowledge_cards.jsonl"),
                " 정본 semantic memory · 모든 레이블은 소문자로 정규화됩니다. 여러 레이블을 클릭해 멀티 선택 필터링할 수 있습니다."
              )
            ),
            div(cls := "links-row")(
              filterPaperId.map(pid => a(href := buildKnowledgeHref(selectedLabels, matchMode, None), cls := "btn-ghost")(s"논문 필터 해제 ($pid) ✕")),
              if selectedLabels.nonEmpty then
                a(href := buildKnowledgeHref(Nil, "and", filterPaperId), cls := "btn-ghost")(s"레이블 전체 해제 (${selectedLabels.size}) ✕")
              else frag(),
              a(href := "/knowledge/consolidate", cls := "btn-primary-sm")("유사 카드 묶기 · 충돌 정리 →"),
              a(href := "/ledger", cls := "btn-ghost")("원장 로그 보기 →")
            )
          ),
          if labelCounts.nonEmpty then
            div(cls := "label-filter-bar")(
              a(
                href := buildKnowledgeHref(Nil, "and", filterPaperId),
                cls := (if selectedLabels.isEmpty then "tag-link tag-link-active" else "tag-link")
              )(s"전체 ($totalCardCount)"),
              labelCounts.map { case (lbl, cnt) =>
                val isActive = selectedLabels.exists(_.equalsIgnoreCase(lbl))
                a(
                  href := toggleLabelHref(lbl),
                  cls := (if isActive then "tag-link tag-link-active" else "tag-link")
                )((if isActive then "✓ " else "") + s"$lbl ($cnt)")
              },
              if selectedLabels.size >= 2 then
                div(cls := "links-row", style := "width:100%;margin-top:6px;padding-top:6px;border-top:1px solid #e2e8f0;")(
                  span(cls := "meta")("멀티 선택 조건:"),
                  a(
                    href := buildKnowledgeHref(selectedLabels, "and", filterPaperId),
                    cls := (if matchMode == "and" then "pill pill-info" else "pill pill-muted"),
                    style := "text-decoration:none;"
                  )("AND (모두 포함)"),
                  a(
                    href := buildKnowledgeHref(selectedLabels, "or", filterPaperId),
                    cls := (if matchMode == "or" then "pill pill-info" else "pill pill-muted"),
                    style := "text-decoration:none;"
                  )("OR (하나라도 포함)")
                )
              else frag()
            )
          else frag(),
          if labelCounts.size >= 2 then
            tag("details")(style := "margin-bottom:16px;")(
              tag("summary")(cls := "meta", style := "cursor:pointer;font-weight:600;")("⚙ 레이블 병합 · 정리 (Merge Labels)"),
              form(method := "post", action := "/knowledge/merge-labels", cls := "ask-confirm-box stack-sm")(
                p(cls := "meta", style := "margin:0;")("통합할 기존 레이블을 선택하고 대표 레이블 이름(소문자 자동 정규화)을 입력하세요. append-only 별칭으로 기록됩니다."),
                div(cls := "links-row")(
                  labelCounts.map { case (lbl, cnt) =>
                    label(cls := "radio-pill", style := "font-size:0.86rem;background:#f8fafc;padding:3px 8px;border:1px solid #e2e8f0;border-radius:6px;")(
                      input(`type` := "checkbox", name := "from_label", value := lbl),
                      s" $lbl ($cnt)"
                    )
                  }
                ),
                div(cls := "intent-controls")(
                  input(`type` := "text", name := "target_label", required := true, placeholder := "병합 대상 대표 레이블 (예: agent harness)", style := "max-width:340px;"),
                  button(`type` := "submit", cls := "btn-primary-sm")("선택 레이블 병합 →")
                )
              )
            )
          else frag(),
          if cards.isEmpty then p(cls := "muted")("조건에 해당하는 승인 지식 카드가 없습니다.")
          else div(cls := "stack alt-list")(cards.map(renderKnowledgeCard(_, showDelete = true, selectedLabels = selectedLabels, matchMode = matchMode, filterPaperId = filterPaperId)))
        )
      )
    )

  // --- 5a-2. Post-Hoc Knowledge Consolidation (Batch Similar Card Clustering & Conflict Resolution) ---

  def knowledgeConsolidationPage(
      report: ConsolidationReport,
      notice: Option[String],
      ollamaStatus: Either[String, String] = Left("offline"),
      localModelName: String = "gemma4:e4b"
  ): String =
    val ollamaPill = ollamaStatus match
      case Right(_) => span(cls := "pill pill-ok")(s"● 로컬 LLM 준비됨 ($localModelName)")
      case Left(_)  => span(cls := "pill pill-muted")(s"○ Ollama 미연결 ($localModelName) · 휴리스틱 표시 중")

    layout(
      "유사 카드 묶기 · 충돌 정리",
      "knowledge",
      div(cls := "stack")(
        notice.map(n => div(cls := "alert alert-ok")(n)),
        section(cls := "card")(
          div(cls := "card-header")(
            div(
              h2("승인 지식 사후 정리 (유사 카드 묶기 · 충돌 해결)"),
              p(cls := "muted", style := "margin:0;")(
                s"전체 활성 승인 카드 ${report.totalActiveCards}장 분석 결과: ",
                strong(s"유사 클러스터 ${report.similarClusters.size}개"),
                " · ",
                strong(s"충돌/조건 차이 ${report.conflictPairs.size}건"),
                if report.distinctPairs.nonEmpty then frag(" · ", span(cls := "meta")(s"별개 주장 제외 ${report.distinctPairs.size}건")) else frag()
              )
            ),
            div(cls := "links-row")(
              ollamaPill,
              a(href := "/knowledge", cls := "btn-ghost")("← 승인 지식 카드로 돌아가기")
            )
          ),
          div(cls := "intent-bar", style := "margin-top:12px;")(
            div(
              strong(
                s"로컬 LLM 의미 분석 (쌍 ${report.analyzedPairCount}/${report.totalCandidatePairs} · Bottom-Up 그룹 ${report.analyzedClusterCount}/${report.similarClusters.size} 분석 완료)"
              ),
              div(cls := "meta")(
                "최대 5장 단위의 Bottom-Up 통합 후보 그룹과 충돌 후보 쌍을 로컬 LLM이 분석해 그룹 핵심 주제, 대표 카드 추천 이유, 일괄 통합 가능 여부 및 카드별 통합/분리 사유를 제시합니다."
              )
            ),
            div(cls := "links-row")(
              form(method := "post", action := "/knowledge/consolidate/analyze-semantic")(
                input(`type` := "hidden", name := "force", value := "false"),
                button(`type` := "submit", cls := "btn-primary-sm")(
                  if report.unanalyzedPairCount > 0 || report.unanalyzedClusterCount > 0 then
                    s"로컬 LLM 의미·그룹 분석 실행 (미분석 쌍 ${report.unanalyzedPairCount} · 그룹 ${report.unanalyzedClusterCount}) →"
                  else "로컬 LLM 의미 분석 최신화 →"
                )
              ),
              if report.analyzedPairCount > 0 || report.analyzedClusterCount > 0 then
                form(method := "post", action := "/knowledge/consolidate/analyze-semantic")(
                  input(`type` := "hidden", name := "force", value := "true"),
                  button(`type` := "submit", cls := "btn-ghost")("전체 다시 분석")
                )
              else frag()
            )
          )
        ),
        section(cls := "card")(
          h2(s"1. Bottom-Up 통합 후보 그룹 — 최대 5장 단위 (${report.similarClusters.size}개)"),
          if report.similarClusters.isEmpty then
            p(cls := "muted")("현재 하나로 묶을 만한 중복/유사 승인 카드 그룹이 없습니다.")
          else
            div(cls := "stack alt-list")(
              report.similarClusters.zipWithIndex.map { case (cluster, idx) =>
                val verdictPill = cluster.mergeVerdict match
                  case "merge_all"     => span(cls := "pill pill-ok")("✓ 일괄 통합 가능 (merge_all)")
                  case "partial_merge" => span(cls := "pill pill-warn")("◐ 일부만 통합 권장 (partial_merge)")
                  case "keep_separate" => span(cls := "pill pill-err")("✕ 통합 비권장 · 분리 유지 (keep_separate)")
                  case _               => span(cls := "pill pill-muted")("휴리스틱 그룹 · 로컬 LLM 분석 권장")
                div(cls := "kcard alt-item")(
                  div(cls := "card-header")(
                    div(
                      strong(s"통합 후보 그룹 #${idx + 1} (${cluster.cards.size}장 / 최대 5장)"),
                      " ",
                      span(cls := "pill pill-info")(f"평균 유사도 ${cluster.avgSimilarity}%.2f"),
                      " ",
                      verdictPill,
                      if cluster.sharedLabels.nonEmpty then
                        frag(" ", cluster.sharedLabels.map(l => span(cls := "tag")(s"#$l")))
                      else frag()
                    ),
                    div(cls := "links-row")(
                      form(method := "post", action := "/knowledge/consolidate/analyze-group")(
                        cluster.cards.map(c => input(`type` := "hidden", name := "group_card_id", value := c.cardId)),
                        button(`type` := "submit", cls := "btn-ghost")(
                          if cluster.analyzedByLlm then "이 그룹 다시 분석" else "이 그룹만 로컬 LLM 바로 분석 →"
                        )
                      ),
                      code(cluster.clusterId)
                    )
                  ),
                  if cluster.clusterTheme.nonEmpty || cluster.groupSummary.nonEmpty || cluster.similarities.nonEmpty || cluster.differencesOrCautions.nonEmpty || cluster.primaryReason.nonEmpty then
                    div(cls := "alert alert-info", style := "margin-bottom:10px;padding:12px 14px;")(
                      if cluster.clusterTheme.nonEmpty then
                        div(strong("그룹 핵심 주제: "), cluster.clusterTheme)
                      else frag(),
                      if cluster.groupSummary.nonEmpty then
                        div(style := "margin-top:6px;")(strong("그룹 내용 요약: "), cluster.groupSummary)
                      else frag(),
                      if cluster.similarities.nonEmpty then
                        div(style := "margin-top:8px;")(
                          strong("핵심 유사점:"),
                          ul(cls := "warn-list", style := "margin-top:4px;")(
                            cluster.similarities.map(s => li(s))
                          )
                        )
                      else frag(),
                      if cluster.differencesOrCautions.nonEmpty then
                        div(style := "margin-top:8px;")(
                          strong("차이점 · 통합 시 참고:"),
                          ul(cls := "warn-list", style := "margin-top:4px;")(
                            cluster.differencesOrCautions.map(d => li(d))
                          )
                        )
                      else frag(),
                      if cluster.primaryReason.nonEmpty then
                        div(style := "margin-top:6px;")(strong("★ 추천 대표 선정 이유: "), cluster.primaryReason)
                      else frag()
                    )
                  else frag(),
                  {
                    val primaryCard = cluster.cards.find(_.cardId == cluster.recommendedPrimaryCardId).getOrElse(cluster.cards.head)
                    val titleInputId = s"synth_title_${cluster.clusterId}_$idx"
                    val defaultSynthTitle = cluster.titleCandidates.headOption.filter(_.nonEmpty).getOrElse(primaryCard.title)
                    form(method := "post", action := "/knowledge/consolidate/merge", cls := "stack-sm")(
                      // --- Umbrella Title & Researcher Memo (No Rewritten Card Body Preview) ---
                      div(cls := "paper-common-section", style := "background:#f8fafc;border:1px solid #cbd5e1;")(
                        div(cls := "section-tag-rq")("통합 대표 제목 (선택 변경) & 연구자 메모 — 하부 카드는 원본 그대로 내부에 임베딩 보존됩니다"),
                        if cluster.titleCandidates.nonEmpty then
                          div(style := "margin:6px 0 8px 0;")(
                            div(cls := "meta", style := "margin-bottom:4px;")("아우르는 제목 후보 (최대 3개 · 클릭하면 아래 제목 칸에 채워집니다):"),
                            div(cls := "links-row")(
                              cluster.titleCandidates.zipWithIndex.map { case (tc, tIdx) =>
                                button(
                                  `type` := "button",
                                  cls := "btn-ghost",
                                  style := "font-size:0.86rem;background:#fff;",
                                  onclick := s"document.getElementById('$titleInputId').value = ${ujson.write(ujson.Str(tc))};"
                                )(s"후보 ${tIdx + 1}: $tc")
                              }
                            )
                          )
                        else frag(),
                        div(cls := "field", style := "margin-top:6px;")(
                          label(`for` := titleInputId)("통합 대표 카드 제목 (비우면 선택된 대표 카드 제목 유지)"),
                          input(id := titleInputId, `type` := "text", name := "synthesized_title", value := defaultSynthTitle)
                        ),
                        div(cls := "field", style := "margin-top:6px;")(
                          label("연구자 메모 (Researcher Note)"),
                          textarea(
                            name := "researcher_note",
                            rows := 2,
                            placeholder := "이 카드들을 하나로 묶는 이유, 내 연구 프레임에서의 의미, 후속 확인 메모 등을 남겨두세요..."
                          )(primaryCard.researcherNote)
                        )
                      ),
                      // --- Individual Sub-Knowledge Cards (Preserved Intact as Embedded Cards) ---
                      p(cls := "meta", style := "margin:4px 0 0 0;")("대표 카드를 1개(라디오) 고르고, 대표 카드 안에 하부 카드로 임베딩 보존할 카드만 체크한 뒤 통합하세요."),
                      cluster.cards.zipWithIndex.map { case (c, cIdx) =>
                        val isRecPrimary =
                          if cluster.recommendedPrimaryCardId.nonEmpty then c.cardId == cluster.recommendedPrimaryCardId
                          else cIdx == 0
                        val noteOpt      = cluster.memberNotes.get(c.cardId)
                        val keepSeparate = noteOpt.exists(_.action == "keep_separate") || cluster.mergeVerdict == "keep_separate"
                        val defaultMerge = !isRecPrimary && !keepSeparate
                        val roleLabel    = noteOpt.map(_.relationRole).filter(_.nonEmpty).getOrElse(if isRecPrimary then "핵심 기준 근거" else "보강 근거")
                        val detailText   = noteOpt.map(_.reason).getOrElse("")
                        div(cls := (if isRecPrimary then "rq-link-box rq-link-box-active" else "rq-link-box"))(
                          input(`type` := "hidden", name := s"role_${c.cardId}", value := roleLabel),
                          input(`type` := "hidden", name := s"detail_${c.cardId}", value := detailText),
                          div(cls := "run-item-top")(
                            div(cls := "links-row")(
                              label(cls := "radio-pill", style := "font-size:0.9rem;")(
                                input(`type` := "radio", name := "primary_card_id", value := c.cardId, checked := isRecPrimary),
                                " 대표 카드"
                              ),
                              label(cls := "radio-pill", style := "font-size:0.9rem;")(
                                input(`type` := "checkbox", name := "member_card_id", value := c.cardId, checked := defaultMerge),
                                " 하부 임베딩"
                              ),
                              if isRecPrimary && cluster.recommendedPrimaryCardId.nonEmpty then
                                span(cls := "pill pill-ok")("★ 추천 대표")
                              else if keepSeparate then
                                span(cls := "pill pill-warn")("분리 유지 권장")
                              else
                                span(cls := "pill pill-info")(s"보완 역할: $roleLabel"),
                              strong(c.title)
                            ),
                            div(cls := "links-row")(
                              span(cls := "meta")(c.citation.shortLabel),
                              code(c.cardId)
                            )
                          ),
                          scalatags.Text.all.p(style := "margin:4px 0 0 0;font-size:0.93rem;")(c.claim),
                          if detailText.nonEmpty then
                            div(cls := "meta", style := "margin-top:4px;color:#0a3069;")(
                              strong(
                                noteOpt.map(_.action).getOrElse("merge") match
                                  case "primary"       => s"↳ 대표 역할 ($roleLabel): "
                                  case "keep_separate" => s"↳ 분리 유지 사유 ($roleLabel): "
                                  case _               => s"↳ 대표 지식과의 보완 관계 ($roleLabel): "
                              ),
                              detailText
                            )
                          else frag(),
                          if c.conditions.nonEmpty then div(cls := "meta")(s"조건: ${c.conditions}") else frag()
                        )
                      },
                      div(cls := "actions links-row")(
                        button(`type` := "submit", cls := "btn-primary-sm")("선택한 카드를 대표 카드 하부에 임베딩 통합 →")
                      )
                    )
                  },
                  if cluster.cards.size == 2 then
                    form(method := "post", action := "/knowledge/consolidate/dismiss", style := "margin-top:8px;")(
                      input(`type` := "hidden", name := "card_id_a", value := cluster.cards(0).cardId),
                      input(`type` := "hidden", name := "card_id_b", value := cluster.cards(1).cardId),
                      button(`type` := "submit", cls := "btn-ghost")("서로 다른 맥락임 · 이 쌍은 묶지 않고 목록에서 제외")
                    )
                  else frag()
                )
              }
            )
        ),
        section(cls := "card")(
          h2(s"2. 충돌 · 조건 차이 쌍 검토 (${report.conflictPairs.size}건)"),
          if report.conflictPairs.isEmpty then
            p(cls := "muted")("현재 검토할 충돌 또는 조건 차이 카드 쌍이 없습니다.")
          else
            div(cls := "stack alt-list")(
              report.conflictPairs.zipWithIndex.map { case (pair, idx) =>
                val relationBadge =
                  if pair.alreadyMarkedContested then span(cls := "pill pill-err")("CONTESTED · 충돌 표시됨")
                  else pair.relationType match
                    case "conflict"             => span(cls := "pill pill-err")(f"로컬 LLM 판정: 직접 충돌 · 유사도 ${pair.similarity}%.2f")
                    case "condition_difference" => span(cls := "pill pill-info")(f"로컬 LLM 판정: 조건 차이(보완) · 유사도 ${pair.similarity}%.2f")
                    case _                      => span(cls := "pill pill-warn")(f"휴리스틱 잠재 충돌 · 유사도 ${pair.similarity}%.2f")
                div(cls := "kcard alt-item")(
                  div(cls := "card-header")(
                    div(
                      strong(s"검토 쌍 #${idx + 1}"),
                      " ",
                      relationBadge
                    ),
                    code(pair.pairId)
                  ),
                  div(cls := "alert alert-info", style := "margin-bottom:10px;padding:10px 12px;")(
                    div(strong(if pair.analyzedByLlm then "의미 비교 이유 (로컬 LLM): " else "탐지 사유: "), pair.reason),
                    if pair.comparisonConditions.nonEmpty then
                      div(cls := "meta", style := "margin-top:4px;color:#0a3069;")(
                        strong("적용 조건 비교: "), pair.comparisonConditions
                      )
                    else frag()
                  ),
                  div(cls := "grid-2")(
                    div(cls := "paper-common-section")(
                      div(cls := "run-item-top")(strong(pair.cardA.title), code(pair.cardA.cardId)),
                      div(cls := "meta")(s"📄 ${pair.cardA.citation.shortLabel}"),
                      scalatags.Text.all.p(pair.cardA.claim),
                      div(cls := "meta")(s"조건: ${pair.cardA.conditions} · 한계: ${pair.cardA.limits}")
                    ),
                    div(cls := "paper-common-section")(
                      div(cls := "run-item-top")(strong(pair.cardB.title), code(pair.cardB.cardId)),
                      div(cls := "meta")(s"📄 ${pair.cardB.citation.shortLabel}"),
                      scalatags.Text.all.p(pair.cardB.claim),
                      div(cls := "meta")(s"조건: ${pair.cardB.conditions} · 한계: ${pair.cardB.limits}")
                    )
                  ),
                  div(cls := "paper-footer")(
                    if !pair.alreadyMarkedContested then
                      form(method := "post", action := "/knowledge/consolidate/conflict", cls := "intent-controls")(
                        input(`type` := "hidden", name := "card_id_a", value := pair.cardA.cardId),
                        input(`type` := "hidden", name := "card_id_b", value := pair.cardB.cardId),
                        input(`type` := "text", name := "note", value := pair.comparisonConditions, placeholder := "충돌/경계 조건 메모 (선택)", style := "width:280px;"),
                        button(`type` := "submit", cls := "btn-primary-sm")("충돌(contested) 관계로 연결 (양쪽 보존)")
                      )
                    else
                      span(cls := "meta")("이미 충돌 관계로 기록되어 있습니다."),
                    form(method := "post", action := "/knowledge/consolidate/dismiss")(
                      input(`type` := "hidden", name := "card_id_a", value := pair.cardA.cardId),
                      input(`type` := "hidden", name := "card_id_b", value := pair.cardB.cardId),
                      button(`type` := "submit", cls := "btn-ghost")("충돌 아님 · 검토 완료로 제외")
                    )
                  )
                )
              }
            )
        ),
        if report.distinctPairs.nonEmpty then
          section(cls := "card")(
            tag("details")(
              tag("summary")(style := "cursor:pointer;font-weight:600;")(
                s"3. 로컬 LLM이 '별개 주장(distinct)'으로 분류해 제외한 쌍 (${report.distinctPairs.size}건) 펼쳐보기"
              ),
              div(cls := "stack-sm alt-list", style := "margin-top:10px;")(
                report.distinctPairs.map { dp =>
                  div(cls := "kcard alt-item")(
                    div(cls := "run-item-top")(
                      strong(s"${dp.cardA.title}  ↔  ${dp.cardB.title}"),
                      span(cls := "pill pill-muted")(f"유사도 ${dp.similarity}%.2f · distinct")
                    ),
                    scalatags.Text.all.p(style := "margin:6px 0 0 0;")(strong("별개 판정 이유: "), dp.rationale),
                    if dp.comparisonConditions.nonEmpty then div(cls := "meta")(s"조건 비교: ${dp.comparisonConditions}") else frag()
                  )
                }
              )
            )
          )
        else frag()
      )
    )

  // --- 5b. Dedicated Shared-Phenomena Ledger (Observability / System Audit Log) ---

  def ledgerPage(phenomena: List[PhenomenonRecord]): String =
    layout(
      "원장 로그 (Shared-Phenomena)",
      "ledger",
      section(cls := "card")(
        div(cls := "card-header")(
          div(
            h2(s"Shared-Phenomena 원장 로그 (${phenomena.size})"),
            p(cls := "muted")(
              code("data/research_fellow.db"),
              " SQLite 원장 · M1/M2/연구자 경계를 넘나든 모든 관측 가능한 현상(curation_intent, decision_request, decision, knowledge_update, advice_report)의 감사 로그입니다."
            )
          ),
          a(href := "/knowledge", cls := "btn-ghost")("← 승인 지식 카드로 돌아가기")
        ),
        if phenomena.isEmpty then p(cls := "muted")("기록된 현상이 없습니다.")
        else
          div(cls := "stack-sm alt-list")(
            phenomena.map { ph =>
              div(cls := "ledger-item alt-item")(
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

  private def renderKnowledgeCard(
      card: KnowledgeCard,
      showDelete: Boolean,
      selectedLabels: List[String] = Nil,
      matchMode: String = "and",
      filterPaperId: Option[String] = None
  ): Frag =
    val boundPaperId = if card.paperId.nonEmpty then card.paperId else card.citation.paperId

    def cardLabelHref(l: String): String =
      val next =
        if selectedLabels.exists(_.equalsIgnoreCase(l)) then selectedLabels.filterNot(_.equalsIgnoreCase(l))
        else selectedLabels :+ l
      val params = scala.collection.mutable.ListBuffer.empty[String]
      filterPaperId.foreach(p => params += s"paperId=${java.net.URLEncoder.encode(p, java.nio.charset.StandardCharsets.UTF_8)}")
      if next.nonEmpty then params += s"labels=${java.net.URLEncoder.encode(next.distinct.mkString(","), java.nio.charset.StandardCharsets.UTF_8)}"
      if matchMode != "and" then params += s"match=$matchMode"
      if params.isEmpty then "/knowledge" else "/knowledge?" + params.mkString("&")

    div(cls := "kcard alt-item")(
      div(cls := "run-item-top")(
        div(
          if card.status == "contested" then span(cls := "pill pill-err", style := "margin-right:6px;")("CONTESTED · 충돌 후보") else frag(),
          strong(cls := "card-title-lg")(card.title),
          if card.reinforcements.nonEmpty then
            span(cls := "pill pill-ok", style := "margin-left:6px;")(s"+ 임베딩 하부 카드 ${card.reinforcements.size}장")
          else frag()
        ),
        code(card.cardId)
      ),
      if card.conflictsWithCardIds.nonEmpty then
        div(cls := "alert alert-error", style := "margin:6px 0;padding:8px 10px;font-size:0.88rem;")(
          strong("충돌 대상 기존 카드: "),
          card.conflictsWithCardIds.map(id => frag(code(id), " ")),
          " (기존 승인 카드는 덮어쓰지 않고 보존됨)"
        )
      else frag(),
      if boundPaperId.nonEmpty then
        div(cls := "citation-chip")(
          a(href := s"/papers#$boundPaperId")(
            s"📄 ${card.citation.shortLabel}",
            if card.citation.venue.nonEmpty then s" · ${card.citation.venue}" else "",
            if card.citation.doi.nonEmpty then s" · DOI:${card.citation.doi}" else ""
          ),
          " ",
          code(boundPaperId)
        )
      else frag(),
      p(cls := "claim-text")(card.claim),
      div(cls := "meta-block")(
        renderVerbatimQuotesBox(card.sourceExcerpt, card.evidence),
        p(
          strong("Labels: "),
          card.labels.map { l =>
            val isActive = selectedLabels.exists(_.equalsIgnoreCase(l))
            a(href := cardLabelHref(l), cls := (if isActive then "tag-link tag-link-active" else "tag-link"))(l)
          }
        ),
        p(strong("적용 조건 (Conditions): "), card.conditions),
        p(strong("주장 적용 한계 (Claim Limits): "), card.limits),
        if card.researcherNote.nonEmpty then
          div(cls := "alert alert-info", style := "margin:8px 0;padding:8px 12px;")(
            strong("✎ 연구자 메모: "),
            div(cls := "summary-paragraphs", style := "margin-top:4px;")(card.researcherNote)
          )
        else frag(),
        if card.reinforcements.nonEmpty then
          tag("details")(style := "margin-top:8px;")(
            tag("summary")(cls := "meta", style := "cursor:pointer;font-weight:600;color:#116329;")(
              s"✓ 임베딩된 하부 지식카드 ${card.reinforcements.size}장 펼쳐보기 (원본 카드 보존)"
            ),
            div(cls := "stack-sm", style := "margin-top:8px;padding-left:10px;border-left:3px solid #86efac;")(
              card.reinforcements.map { r =>
                r.embeddedCard match
                  case Some(sub) =>
                    div(cls := "kcard", style := "background:#f8fafc;border-color:#bbf7d0;")(
                      div(cls := "run-item-top")(
                        div(cls := "links-row")(
                          if r.relationRole.nonEmpty then span(cls := "pill pill-info")(r.relationRole) else frag(),
                          strong(sub.title)
                        ),
                        code(sub.cardId)
                      ),
                      if r.complementaryDetail.nonEmpty then
                        div(cls := "meta", style := "margin:4px 0 6px 0;color:#0a3069;")(
                          strong("대표 지식과의 보완 관계: "), r.complementaryDetail
                        )
                      else frag(),
                      if sub.paperId.nonEmpty then
                        div(cls := "citation-chip", style := "margin:4px 0 6px 0;")(
                          a(href := s"/papers#${sub.paperId}")(s"📄 ${sub.citation.shortLabel}"),
                          code(sub.paperId)
                        )
                      else frag(),
                      scalatags.Text.all.p(style := "margin:4px 0;font-weight:500;")(sub.claim),
                      renderVerbatimQuotesBox(sub.sourceExcerpt, sub.evidence),
                      if sub.labels.nonEmpty then
                        div(cls := "links-row", style := "margin:4px 0;")(
                          sub.labels.map(lbl => span(cls := "tag")(lbl))
                        )
                      else frag(),
                      if sub.conditions.nonEmpty || sub.limits.nonEmpty then
                        div(cls := "meta")(
                          if sub.conditions.nonEmpty then s"조건: ${sub.conditions}" else "",
                          if sub.conditions.nonEmpty && sub.limits.nonEmpty then " · " else "",
                          if sub.limits.nonEmpty then s"한계: ${sub.limits}" else ""
                        )
                      else frag(),
                      if sub.researcherNote.nonEmpty then
                        div(cls := "meta", style := "margin-top:4px;color:#0a3069;")(strong("✎ 하부 카드 메모: "), sub.researcherNote)
                      else frag()
                    )
                  case None =>
                    div(cls := "bound-cards-box", style := "margin-top:0;")(
                      div(cls := "run-item-top")(
                        div(cls := "links-row")(
                          if r.relationRole.nonEmpty then span(cls := "pill pill-info")(r.relationRole) else frag(),
                          strong(s"📄 ${r.citation.shortLabel}")
                        ),
                        span(cls := "meta")(r.approvedAt.take(10))
                      ),
                      if r.complementaryDetail.nonEmpty then
                        div(cls := "meta", style := "margin:4px 0;color:#0a3069;")(
                          strong("대표 지식과의 보완 관계: "), r.complementaryDetail
                        )
                      else frag(),
                      scalatags.Text.all.p(style := "margin:4px 0;")(r.claimNote),
                      if r.evidence.nonEmpty then
                        ul(cls := "quote-list")(r.evidence.map(e => li(e)))
                      else frag()
                    )
              }
            )
          )
        else frag(),
        if showDelete then
          tag("details")(style := "margin-top:8px;")(
            tag("summary")(cls := "meta", style := "cursor:pointer;")(
              if card.researcherNote.nonEmpty then "✎ 연구자 메모 수정" else "+ 연구자 메모 남기기"
            ),
            form(method := "post", action := s"/cards/${card.cardId}/note", cls := "stack-sm", style := "margin-top:6px;")(
              textarea(name := "researcher_note", rows := 2, placeholder := "이 지식카드에 대한 개인 통찰·맥락·연결 메모를 입력하세요...")(card.researcherNote),
              div(button(`type` := "submit", cls := "btn-ghost")("연구자 메모 저장"))
            )
          )
        else frag(),
        p(cls := "meta")(s"Source: ${card.sourceTitle} (${card.sourceKind}) · approved ${card.approvedAt.take(19).replace("T", " ")}")
      ),
      if showDelete then
        form(method := "post", action := s"/cards/${card.cardId}/delete", style := "margin-top:10px;")(
          button(`type` := "submit", cls := "btn-danger-sm")("논리 삭제 (Tombstone)")
        )
      else frag()
    )

  private def renderVerbatimQuotesBox(sourceExcerpt: String, evidence: List[String]): Frag =
    val lines =
      val fromExcerpt = sourceExcerpt.linesIterator.map(_.trim).filter(_.nonEmpty).toList
      if fromExcerpt.nonEmpty then fromExcerpt else evidence.map(_.trim).filter(_.nonEmpty)
    if lines.isEmpty then frag()
    else
      div(cls := "source-excerpt-box")(
        div(cls := "source-excerpt-title")("관련 원문 인용 (Verbatim Source Quotes)"),
        ul(cls := "quote-list")(
          lines.map(q => li(cls := "source-excerpt-text")(s"“$q”"))
        )
      )

  private def renderQuickTakeBlock(quickTake: String): Frag =
    val items = quickTake.linesIterator.map(_.trim.stripPrefix("-").stripPrefix("•").trim).filter(_.nonEmpty).take(3).toList
    if items.isEmpty then frag()
    else if items.size == 1 then
      scalatags.Text.all.p(strong("Quick Take: "), items.head)
    else
      div(style := "margin:6px 0;")(
        strong("Quick Take:"),
        ul(cls := "warn-list", style := "margin-top:4px;")(items.map(i => li(i)))
      )

  private def renderCitationBadge(countOpt: Option[Int], checkedAt: String, fallbackDate: String): Frag =
    val ym =
      val c = CitationDate.formatYearMonth(checkedAt)
      if c.nonEmpty then c else CitationDate.formatYearMonth(fallbackDate)
    val ymSuffix = if ym.nonEmpty then s" ($ym)" else ""
    countOpt match
      case Some(cnt) if cnt >= 100 => span(cls := "pill pill-ok")(s"★ 인용 $cnt$ymSuffix")
      case Some(cnt)               => span(cls := "pill pill-info")(s"인용 $cnt$ymSuffix")
      case None                    => span(cls := "pill pill-muted")("인용 미확인")

  private def shortSourceLabel(raw: String): String = raw.trim.toLowerCase match
    case "external_llm_json"              => "from_llm"
    case "inferred_from_pdf"              => "from_pdf"
    case "html_url"                       => "from_html"
    case "crossref_doi" | "crossref_title" => "from_crossref"
    case "arxiv_id"                       => "from_arxiv"
    case "manual_text"                    => "from_text"
    case other if other.nonEmpty          => other
    case _                                => "from_llm"

  private def statusPill(status: RunStatus): Frag = status match
    case RunStatus.Completed           => span(cls := "pill pill-ok")("completed")
    case RunStatus.AwaitingExternalLlm => span(cls := "pill pill-info")("awaiting_external_llm")
    case RunStatus.AwaitingInteraction => span(cls := "pill pill-warn")("awaiting_interaction")
    case RunStatus.Failed              => span(cls := "pill pill-err")("failed")
    case RunStatus.Running             => span(cls := "pill pill-muted")("running")

  private val SamplePaperSummaryJsonResponse =
    """{
      |  "overview": "코딩 에이전트 평가에서 모델 자체보다 에이전트 하네스(스캐폴드) 선택이 비용과 실패 패턴을 지배함을 실증",
      |  "background": [
      |    "하네스 정의: 모델에 도구 제공, 컨텍스트 관리, 종료 조건을 제어하는 외부 프레임워크(스캐폴드)",
      |    "기존 리더보드 한계: 모델명과 통과율 중심 순위로 하네스 명세를 누락해 모델 역량과 스캐폴드 효과가 혼재"
      |  ],
      |  "methodology": [
      |    "평가 대상 모델: 최신 에이전트 코딩 모델 2종 (Qwen 3.6 Plus, MiniMax M2.5)",
      |    "비교 하네스: 오픈소스 하네스 3종 (Goose, OpenCode, OpenHands-SDK)",
      |    "벤치마크: Terminal-Bench Pro 층화 추출 50개 태스크 × 300회 통제 교차 실험"
      |  ],
      |  "key_findings": [
      |    "토큰 비용 차이: 동일 모델에서도 하네스 선택에 따라 해결 과제당 토큰 소모량 최대 40배 격차",
      |    "통과율(Pass Rate): 동일 모델 내 하네스 간 차이는 0~8%p 수준으로 상대적으로 작음",
      |    "실패 지문(Failure Fingerprints): 실패 원인이 모델이 아닌 하네스 구조적 편향에서 비롯되어 모델 간 동일 패턴 재현",
      |    "하네스별 실패 패턴: Goose(과도한 추론 REASON) / OpenHands-SDK(검증 실패·MAX_TURNS) / OpenCode(유휴 루프·TIME 초과)"
      |  ],
      |  "conclusions": [
      |    "평가 단위 전환: 모델 단독 비교 대신 '하네스–모델 쌍(Harness–Model Pair)'을 기본 평가 단위로 채택 권고",
      |    "투명한 지표 공개: 통과율 외 토큰 비용, 지연 시간, 무행동 턴(No-action turns) 비율 및 전체 하네스 사양 공개 필요"
      |  ],
      |  "quick_take": [
      |    "동일 모델이라도 하네스 선택만으로 과제당 토큰 비용 최대 40배 격차",
      |    "실패 패턴은 모델이 아닌 하네스 구조에 귀속되는 '실패 지문' 현상 확인",
      |    "에이전트 평가 단위를 '하네스–모델 쌍'으로 전환해야 함을 실증"
      |  ],
      |  "caution": "터미널 기반 코딩 과제(50개) 중심 평가로 일반 사무·멀티모달 에이전트 일반화는 추가 검증 필요",
      |  "labels": [
      |    "coding agent",
      |    "agent harness",
      |    "evaluation",
      |    "token efficiency",
      |    "failure analysis",
      |    "benchmark"
      |  ]
      |}""".stripMargin

  private val SampleReadingQuestionsJsonResponse =
    """{
      |  "questions": [
      |    {
      |      "question": "하네스 선택이 동일 코딩 모델의 토큰 비용과 통과율에 각각 어느 정도 영향을 주는가?",
      |      "tentative_answer": "통과율 차이는 0~8%p로 작지만 해결 과제당 토큰 비용은 하네스 선택에 따라 최대 40배 격차가 발생함.",
      |      "evidence": [
      |        "[p.1] harness choice causes up to 40x token variance across controlled runs",
      |        "[p.4] pass rate differences remain within 0-8 percentage points"
      |      ],
      |      "uncertainty": "프롬프트 캐싱 및 장기 멀티파일 리팩토링 과제에서도 동일 비율이 유지되는지 2차 확인 필요.",
      |      "research_relevance": "에이전트 평가 프레임워크 설계에 직접 근거 제공; 일반 비코딩 에이전트 적용에는 범위 제약 존재.",
      |      "suggested_labels": ["agent harness", "token efficiency", "evaluation"],
      |      "suggested_conditions": "Terminal-Bench Pro 50개 태스크, 오픈소스 하네스 3종 비교",
      |      "suggested_limits": "상용 폐쇄형 하네스 및 50개 외 대형 저장소 과제 미검증"
      |    }
      |  ]
      |}""".stripMargin

  private val SampleEvidenceReviewJsonResponse =
    """{
      |  "reviews": [
      |    {
      |      "question_id": "rqst-sample",
      |      "verdict": "supported",
      |      "refined_answer": "원문 재검토 결과 동일 모델 내 하네스별 토큰 소비 격차 최대 40배가 Table 2에서 직접 확인됨.",
      |      "additional_evidence": [
      |        "[p.5] Table 2 compares per-resolved-task token cost across Goose, OpenHands-SDK, and OpenCode"
      |      ],
      |      "remaining_uncertainty": "토큰 단가 및 프롬프트 캐시 히트율에 따른 실제 USD 비용 환산은 원문에 제시되지 않음."
      |    }
      |  ]
      |}""".stripMargin

  private val jsHelpers =
    """function copyPrompt() {
      |  const text = document.getElementById('rendered-prompt').innerText;
      |  navigator.clipboard.writeText(text).then(() => alert('프롬프트가 클립보드에 복사되었습니다.'));
      |}""".stripMargin

  private val css =
    """* { box-sizing: border-box; }
      |html { font-size: 15px; }
      |body { margin: 0; font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Apple SD Gothic Neo", "Noto Sans KR", sans-serif; background: #f4f6f9; color: #1f2328; line-height: 1.6; font-size: 1rem; }
      |.container { max-width: 1280px; margin: 0 auto; padding: 24px; }
      |.topbar { background: #0f172a; color: #fff; border-bottom: 1px solid #1e293b; }
      |.topbar-inner { display: flex; align-items: center; justify-content: space-between; padding: 14px 24px; flex-wrap: wrap; gap: 12px; }
      |.brand { color: #fff; text-decoration: none; font-weight: 700; font-size: 1.15rem; display: flex; align-items: center; gap: 8px; }
      |.badge-scala { background: #dc322f; color: #fff; font-size: 0.78rem; padding: 2px 8px; border-radius: 999px; }
      |.nav { display: flex; gap: 6px; flex-wrap: wrap; }
      |.nav-link { color: #cbd5e1; text-decoration: none; padding: 7px 13px; border-radius: 6px; font-size: 0.94rem; }
      |.nav-link:hover, .nav-link.active { background: #1e293b; color: #fff; }
      |.grid-2 { display: grid; grid-template-columns: 1.05fr 1.15fr; gap: 22px; align-items: start; }
      |@media (max-width: 960px) { .grid-2 { grid-template-columns: 1fr; } }
      |.card { background: #fff; border: 1px solid #d0d7de; border-radius: 10px; padding: 22px; box-shadow: 0 1px 2px rgba(0,0,0,0.04); }
      |.card-header { display: flex; justify-content: space-between; align-items: center; gap: 12px; margin-bottom: 12px; flex-wrap: wrap; }
      |.page-head { display: flex; justify-content: space-between; align-items: center; margin-bottom: 18px; }
      |h2 { margin: 0 0 10px 0; font-size: 1.32rem; }
      |h3 { margin: 0 0 8px 0; font-size: 1.12rem; }
      |.card-title-lg { font-size: 1.08rem; }
      |.claim-text { font-size: 1.02rem; font-weight: 500; margin: 8px 0 12px 0; color: #0f172a; }
      |.muted { color: #57606a; font-size: 0.95rem; margin-top: 0; }
      |.meta { color: #57606a; font-size: 0.88rem; }
      |.stack { display: flex; flex-direction: column; gap: 16px; }
      |.stack-sm { display: flex; flex-direction: column; gap: 12px; }
      |.alt-list > .alt-item:nth-child(odd) { background: #ffffff; border-color: #d0d7de; }
      |.alt-list > .alt-item:nth-child(even) { background: #eef4fb; border-color: #bfd2e8; }
      |.row-2 { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; }
      |.row-3 { display: grid; grid-template-columns: 1fr 0.75fr 1.6fr; gap: 12px; }
      |.field { display: flex; flex-direction: column; gap: 6px; }
      |.field-row { display: flex; justify-content: space-between; align-items: center; }
      |label { font-weight: 600; font-size: 0.92rem; }
      |input[type=text], select, textarea { width: 100%; padding: 10px 12px; border: 1px solid #d0d7de; border-radius: 6px; font: inherit; font-size: 0.96rem; background: #fff; }
      |textarea { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 0.9rem; line-height: 1.55; }
      |.select-sm { width: auto; padding: 6px 10px; font-size: 0.88rem; }
      |.file-input-sm { font-size: 0.84rem; max-width: 210px; }
      |.bound-cards-box { margin-top: 12px; padding: 10px 12px; background: #f0fdf4; border: 1px solid #bbf7d0; border-radius: 6px; font-size: 0.92rem; }
      |.citation-chip { margin: 6px 0 10px 0; padding: 6px 10px; background: #eff6ff; border: 1px solid #bfdbfe; border-radius: 6px; font-size: 0.9rem; display: flex; justify-content: space-between; align-items: center; gap: 8px; flex-wrap: wrap; }
      |.citation-chip a { color: #1d4ed8; text-decoration: none; font-weight: 600; }
      |.citation-chip a:hover { text-decoration: underline; }
      |.source-excerpt-box { margin: 10px 0; padding: 12px 14px; background: #fffdf5; border-left: 4px solid #d97706; border-top: 1px solid #fde68a; border-right: 1px solid #fde68a; border-bottom: 1px solid #fde68a; border-radius: 6px; }
      |.source-excerpt-title { font-size: 0.84rem; font-weight: 700; color: #92400e; margin-bottom: 4px; text-transform: uppercase; letter-spacing: 0.02em; }
      |.source-excerpt-text { margin: 0; font-size: 0.93rem; color: #334155; white-space: pre-wrap; line-height: 1.6; }
      |.quote-list { margin: 4px 0 0 0; padding-left: 18px; display: flex; flex-direction: column; gap: 6px; }
      |.inline-ask { position: relative; display: inline-block; }
      |.inline-ask > summary { list-style: none; cursor: pointer; }
      |.ask-confirm-box { margin-top: 8px; padding: 10px 12px; background: #fff; border: 1px solid #cbd5e1; border-radius: 8px; box-shadow: 0 2px 8px rgba(0,0,0,0.06); }
      |.paper-common-section { margin-top: 10px; padding: 12px 14px; background: rgba(255,255,255,0.72); border: 1px solid #e2e8f0; border-radius: 8px; }
      |.paper-rq-section { margin-top: 10px; padding: 12px 14px; background: #f8fafc; border: 1px dashed #94a3b8; border-radius: 8px; }
      |.section-tag { font-size: 0.78rem; font-weight: 700; color: #475569; text-transform: uppercase; letter-spacing: 0.03em; margin-bottom: 6px; }
      |.section-tag-rq { font-size: 0.78rem; font-weight: 700; color: #0369a1; text-transform: uppercase; letter-spacing: 0.03em; }
      |.summary-paragraphs { white-space: pre-wrap; margin-top: 4px; line-height: 1.65; color: #1e293b; }
      |.rq-link-box { padding: 8px 10px; background: #fff; border: 1px solid #dbeafe; border-radius: 6px; }
      |.rq-link-box-active { border-left: 4px solid #0969da; background: #f0f7ff; }
      |.label-filter-bar { display: flex; flex-wrap: wrap; gap: 8px; margin: 12px 0 18px 0; padding: 12px; background: #f8fafc; border: 1px solid #e2e8f0; border-radius: 8px; }
      |.tag-link { display: inline-block; background: #eef2ff; color: #3730a3; padding: 3px 10px; border-radius: 999px; font-size: 0.88rem; font-weight: 600; text-decoration: none; margin-right: 5px; margin-bottom: 4px; border: 1px solid #c7d2fe; }
      |.tag-link:hover { background: #c7d2fe; color: #1e1b4b; }
      |.tag-link-active { background: #3730a3; color: #ffffff; border-color: #3730a3; }
      |.btn-primary { display: inline-block; background: #0969da; color: #fff; border: none; padding: 10px 18px; border-radius: 6px; font-weight: 600; cursor: pointer; text-decoration: none; font-size: 0.96rem; }
      |.btn-primary:hover { background: #0550ae; }
      |.btn-primary-sm { display: inline-block; background: #0969da; color: #fff; border: none; padding: 7px 14px; border-radius: 6px; font-weight: 600; cursor: pointer; text-decoration: none; font-size: 0.88rem; }
      |.btn-primary-sm:hover { background: #0550ae; }
      |.btn-ghost { display: inline-block; background: #f6f8fa; color: #24292f; border: 1px solid #d0d7de; padding: 6px 12px; border-radius: 6px; cursor: pointer; font-size: 0.88rem; text-decoration: none; }
      |.btn-ghost:hover { background: #eaeef2; }
      |.btn-danger-sm { background: #fff; color: #cf222e; border: 1px solid #cf222e; padding: 5px 11px; border-radius: 6px; cursor: pointer; font-size: 0.84rem; }
      |.pill { display: inline-block; padding: 3px 10px; border-radius: 999px; font-size: 0.82rem; font-weight: 600; }
      |.pill-ok { background: #dafbe1; color: #116329; }
      |.pill-info { background: #ddf4ff; color: #0969da; }
      |.pill-warn { background: #fff8c5; color: #9a6700; }
      |.pill-err { background: #ffebe9; color: #cf222e; }
      |.pill-muted { background: #eaeef2; color: #57606a; }
      |.run-item { display: block; text-decoration: none; color: inherit; border: 1px solid #d0d7de; border-radius: 8px; padding: 14px; background: #ffffff; }
      |.run-item:hover { border-color: #0969da; background: #f0f7ff; }
      |.run-item-top { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-bottom: 6px; flex-wrap: wrap; }
      |.intent-bar { display: flex; justify-content: space-between; align-items: center; gap: 10px; padding: 10px 12px; background: #fff; border: 1px solid #d0d7de; border-radius: 6px; flex-wrap: wrap; }
      |.intent-controls { display: flex; align-items: center; gap: 8px; }
      |.paper-footer { display: flex; justify-content: space-between; align-items: center; gap: 10px; margin-top: 14px; padding-top: 12px; border-top: 1px solid #d8dee4; flex-wrap: wrap; }
      |.links-row { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; }
      |.checkbox-title { display: flex; align-items: center; gap: 8px; font-size: 1.04rem; cursor: pointer; }
      |.alert { padding: 14px 16px; border-radius: 8px; font-size: 0.96rem; }
      |.alert-info { background: #ddf4ff; border: 1px solid #54aeff; color: #0a3069; }
      |.alert-warn { background: #fff8c5; border: 1px solid #d4a72c; color: #4d2d00; }
      |.alert-ok { background: #dafbe1; border: 1px solid #4ac26b; color: #116329; }
      |.alert-error { background: #ffebe9; border: 1px solid #ff8182; color: #82071e; }
      |.prompt-box { background: #0f172a; color: #e2e8f0; padding: 16px; border-radius: 8px; overflow-x: auto; white-space: pre-wrap; font-size: 0.88rem; max-height: 400px; line-height: 1.55; }
      |.json-box { background: #f8fafc; border: 1px solid #e2e8f0; padding: 10px; border-radius: 6px; font-size: 0.84rem; overflow-x: auto; white-space: pre-wrap; margin: 8px 0 0 0; }
      |.kcard, .ledger-item, .spec-box { border: 1px solid #d0d7de; border-radius: 8px; padding: 16px; background: #ffffff; }
      |.tag { display: inline-block; background: #eef2ff; color: #3730a3; padding: 2px 9px; border-radius: 4px; font-size: 0.86rem; margin-right: 5px; }
      |.meta-block p { margin: 6px 0; font-size: 0.94rem; }
      |.decision-row { display: flex; gap: 18px; margin-top: 12px; padding-top: 12px; border-top: 1px solid #d8dee4; }
      |.radio-pill { font-weight: 500; cursor: pointer; font-size: 0.96rem; }
      |.warn-list { margin: 0; padding-left: 20px; }
      |code { background: #eff1f3; padding: 2px 6px; border-radius: 4px; font-size: 0.88em; }
      |""".stripMargin
