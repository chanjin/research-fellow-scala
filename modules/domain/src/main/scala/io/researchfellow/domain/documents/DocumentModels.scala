package io.researchfellow.domain.documents

import upickle.default.*

final case class ExtractedBlock(
    blockId: String,
    text: String,
    blockType: String = "text"
) derives ReadWriter

final case class ExtractedPage(
    pageNumber: Int,
    text: String,
    section: Option[String] = None,
    truncated: Boolean = false,
    blocks: List[ExtractedBlock] = Nil
) derives ReadWriter

final case class ExtractedDocument(
    schemaVersion: Int,
    documentId: String,
    fileName: String,
    title: String,
    author: String,
    sourceFormat: String,
    originalPageCount: Int,
    pages: List[ExtractedPage],
    extractionNote: String,
    extractionEngine: String,
    cacheHit: Boolean = false
) derives ReadWriter

final case class InferredBibliographicMetadata(
    title: String,
    authors: List[String],
    publicationYear: String
) derives ReadWriter
