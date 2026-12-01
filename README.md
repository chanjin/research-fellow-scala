# Research Fellow (Scala 3 + Declarative YAML)

**결정론 엔진(Scala 3)**과 **선언적 워크플로우·LLM Task 명세(YAML + `.j2`)**를 분리한 Research Fellow v2 구현입니다.

## 현재 구현된 E2E 연구 순환 (Closed Loop)

1. **연구질문 등록 (`m2_research_question_intake`)**: 승인 지식(`knowledge_cards.jsonl`) lexical 검색 → `ResearchQuestion` 저장 → M1 향 `curation_intent` + `advice_report` 발행
2. **외부 LLM JSON 문헌 탐색 (`m1_literature_discovery`)**: 선언적 LLM Task(`prompts/m1_literature_discovery.j2`)로 구조화된 JSON 논문 후보 요청 → Scala 결정론 JSON 파서(`M1LiteratureJsonParser`, 코드블록 추출·중복 제거·URL 검증) → 연구자 선택 Interaction → 서재함(`paper_shelf`) 보존 *(향후 `LiteratureSearchProvider` 트레이트로 OpenAlex/Semantic Scholar/arXiv API 플러그인 연결 가능)*
3. **M1 문서 큐레이션 (`m1_document_curation`)**: 서재함 논문 또는 직접 입력 원문 → 선언적 LLM Task(`prompts/m1_curation.j2`) → Scala 결정론 파서 & 원문 발췌 근거 일치 검증 → 연구자 승인 Interaction → 승인 카드만 `knowledge_cards.jsonl` 기록 + `decision` / `knowledge_update` 원장 발행

## 실행 방법

```bash
sbt test   # 단위 + 전체 닫힌 루프 E2E 테스트 (8/8)
sbt run    # http://127.0.0.1:8080 서버 실행
```

## IntelliJ IDEA에서 열기

1. **Plugins**에서 **Scala** 플러그인 설치
2. **Open**으로 `/Users/chanjinpark/projects/research-fellow-scala` 선택 (`build.sbt` 자동 임포트)
3. Project SDK를 **Temurin JDK 21**로 지정
