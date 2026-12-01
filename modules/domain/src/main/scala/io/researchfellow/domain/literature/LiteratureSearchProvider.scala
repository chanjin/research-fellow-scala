package io.researchfellow.domain.literature

import io.researchfellow.domain.model.{CurationIntentRecord, LiteratureDiscoveryResult}

/**
 * Extensible deterministic provider boundary for literature discovery.
 *
 * Today literature discovery runs through the declarative `external_manual` LLM task
 * (`discover_literature_candidates.yaml` + `M1LiteratureJsonParser`).
 * When scholarly APIs (OpenAlex, Semantic Scholar, Crossref, arXiv) are connected later,
 * implement this trait and register it in `ResearchFellowApp` without changing workflow contracts.
 */
trait LiteratureSearchProvider:
  def providerId: String
  def discover(intent: CurationIntentRecord, targetCount: Int): Either[String, LiteratureDiscoveryResult]

final class DisabledApiLiteratureProvider(override val providerId: String) extends LiteratureSearchProvider:
  override def discover(intent: CurationIntentRecord, targetCount: Int): Either[String, LiteratureDiscoveryResult] =
    Left(s"API literature provider '$providerId' is not configured yet. Use external_manual LLM discovery.")
