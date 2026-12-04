package io.researchfellow.domain.literature

import io.researchfellow.domain.model.PreservedPaper

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path, Paths, StandardCopyOption}
import java.text.Normalizer

final case class RenderedBibEntry(
    paperId: String,
    citeKey: String,
    bibtex: String,
    localPdfPath: Option[Path]
)

/**
 * Deterministic BibTeX / BibDesk exporter:
 * - Maps extracted original paper abstract -> `abstract`
 * - Maps Paper Shelf structured Korean summary + Quick Take + RQ context -> `annote` (BibDesk Annotate tab)
 * - Maps local PDF (`data/pdfs/<paperId>.pdf`) -> `Local-Url`
 * - Maps HTML / Abstract / PDF URLs -> `Bdsk-Url-1..3`
 * - Maps linked Research Question titles -> `keywords` (for BibDesk Smart Groups)
 */
object BibDeskExporter:
  private val TitleStopWords = Set(
    "the", "a", "an", "on", "of", "in", "for", "to", "with", "and", "or", "by", "from", "via", "toward", "towards", "using"
  )

  private val ConferenceMarkers = List(
    "icml", "neurips", "nips", "iclr", "acl", "emnlp", "naacl", "icse", "fse", "ase",
    "colm", "chi", "aaai", "ijcai", "cvpr", "iccv", "eccv", "kdd", "www", "sigmod",
    "vldb", "osdi", "sosp", "workshop", "conference", "symposium", "proceedings"
  )

  def renderAll(
      papers: List[PreservedPaper],
      rqTitleById: Map[String, String] = Map.empty
  ): List[RenderedBibEntry] =
    val usedKeys = scala.collection.mutable.Set.empty[String]
    papers.map { p =>
      val key = uniqueCiteKey(p, usedKeys)
      usedKeys += key
      val pdfOpt = Option(p.localPdfPath)
        .map(_.trim)
        .filter(_.nonEmpty)
        .map(Paths.get(_))
        .filter(Files.isRegularFile(_))
      RenderedBibEntry(
        paperId = p.paperId,
        citeKey = key,
        bibtex = formatEntry(p, key, rqTitleById, pdfOpt),
        localPdfPath = pdfOpt
      )
    }

  def renderBibFileContent(
      papers: List[PreservedPaper],
      rqTitleById: Map[String, String] = Map.empty
  ): String =
    val header =
      """%% Research Fellow (Scala 3) -> BibDesk export
        |%% Encoding: UTF-8
        |""".stripMargin
    val entries = renderAll(papers, rqTitleById).map(_.bibtex)
    if entries.isEmpty then header + "\n"
    else header + "\n" + entries.mkString("\n\n") + "\n"

  def writeBibFile(
      papers: List[PreservedPaper],
      rqTitleById: Map[String, String],
      targetPath: Path
  ): Unit =
    try
      Files.createDirectories(targetPath.toAbsolutePath.getParent)
      val content = renderBibFileContent(papers, rqTitleById)
      val tmp     = targetPath.resolveSibling(targetPath.getFileName.toString + ".tmp")
      Files.writeString(tmp, content, StandardCharsets.UTF_8)
      Files.move(tmp, targetPath, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    catch
      case _: Exception => ()

  def formatEntry(
      paper: PreservedPaper,
      citeKey: String,
      rqTitleById: Map[String, String],
      localPdfOpt: Option[Path]
  ): String =
    val arxivOpt = CitationIdentifiers.extractArxivId(
      s"${paper.sourceId} ${paper.abstractUrl} ${paper.pdfUrl} ${paper.fullTextUrl}"
    )
    val doiOpt = Option(paper.doi)
      .map(_.trim)
      .filter(_.nonEmpty)
      .orElse(CitationIdentifiers.extractDoi(s"${paper.sourceId} ${paper.abstractUrl}"))

    val venueLower = paper.venue.trim.toLowerCase
    val entryType =
      if ConferenceMarkers.exists(venueLower.contains) then "inproceedings"
      else if paper.venue.trim.nonEmpty && venueLower != "arxiv" then "article"
      else "misc"

    val fields = scala.collection.mutable.ListBuffer.empty[(String, String)]

    if paper.authors.nonEmpty then
      fields += ("author" -> paper.authors.map(_.trim).filter(_.nonEmpty).mkString(" and "))

    fields += ("title" -> s"{${escapeBib(paper.title)}}")

    if paper.publicationYear.trim.nonEmpty then
      fields += ("year" -> paper.publicationYear.trim)

    if paper.venue.trim.nonEmpty && venueLower != "arxiv" then
      val venueKey = if entryType == "inproceedings" then "booktitle" else "journal"
      fields += (venueKey -> escapeBib(paper.venue.trim))

    doiOpt.foreach(d => fields += ("doi" -> escapeBib(d)))

    arxivOpt.foreach { aid =>
      val cleanId = aid.stripPrefix("arXiv:").trim
      fields += ("eprint" -> escapeBib(cleanId))
      fields += ("archiveprefix" -> "arXiv")
    }

    val primaryUrl = List(paper.fullTextUrl, paper.abstractUrl, paper.pdfUrl, paper.landingUrl)
      .map(_.trim)
      .find(_.nonEmpty)
    primaryUrl.foreach(u => fields += ("url" -> escapeBib(u)))

    // Original extracted Abstract -> BibTeX `abstract`
    if paper.originalAbstract.trim.nonEmpty then
      fields += ("abstract" -> escapeBib(paper.originalAbstract.trim))

    // Structured Korean summary + Quick Take + Caution + RQ links -> BibDesk `annote` (Annotate tab)
    val annoteBody = buildAnnote(paper, rqTitleById)
    if annoteBody.nonEmpty then
      fields += ("annote" -> escapeBib(annoteBody))

    // Paper labels + linked Research Question titles -> `keywords` (enables BibDesk Smart Groups)
    val rqKeywords = paper.effectiveQuestionLinks
      .map(l => rqTitleById.get(l.rqId).orElse(Option(l.rqTitle).filter(_.nonEmpty)).getOrElse(l.rqId))
      .filter(_.nonEmpty)
      .distinct
    val allKeywords = (paper.labels ++ rqKeywords ++ Option.when(paper.shelfStatus == "core")("core-paper")).distinct
    if allKeywords.nonEmpty then
      fields += ("keywords" -> escapeBib(allKeywords.mkString(", ")))

    // Local PDF link (BibDesk Local-Url)
    localPdfOpt.foreach { path =>
      fields += ("Local-Url" -> escapeBib(path.toAbsolutePath.toUri.toString))
    }

    // BibDesk clickable URL fields (HTML first, then Abstract, then PDF)
    val urls = List(paper.fullTextUrl, paper.abstractUrl, paper.pdfUrl, paper.landingUrl)
      .map(_.trim)
      .filter(_.nonEmpty)
      .distinct
    urls.zipWithIndex.take(3).foreach { case (u, idx) =>
      fields += (s"Bdsk-Url-${idx + 1}" -> escapeBib(u))
    }

    val noteParts = scala.collection.mutable.ListBuffer(s"research-fellow-id: ${paper.paperId}")
    paper.citationCount.foreach { cnt =>
      val ym = CitationDate.formatYearMonth(if paper.citationCheckedAt.nonEmpty then paper.citationCheckedAt else paper.preservedAt)
      val src = if paper.citationSource.nonEmpty then s" ${paper.citationSource}" else ""
      noteParts += s"citations: $cnt$src${if ym.nonEmpty then s" ($ym)" else ""}"
    }
    fields += ("note" -> escapeBib(noteParts.mkString("; ")))

    val body = fields.map { case (k, v) => s"  $k = {$v}" }.mkString(",\n")
    s"@$entryType{$citeKey,\n$body\n}"

  private def buildAnnote(paper: PreservedPaper, rqTitleById: Map[String, String]): String =
    val sections = scala.collection.mutable.ListBuffer.empty[String]

    if paper.quickTake.trim.nonEmpty then
      val bullets = paper.quickTake.linesIterator.map(_.trim).filter(_.nonEmpty).map(l => s"• $l").mkString("\n")
      sections += s"[Quick Take]\n$bullets"

    if paper.abstractOrSummary.trim.nonEmpty then
      sections += s"[논문 핵심 요약]\n${paper.abstractOrSummary.trim}"

    if paper.caution.trim.nonEmpty then
      sections += s"[참고 및 주의사항]\n${paper.caution.trim}"

    val links = paper.effectiveQuestionLinks
    if links.nonEmpty then
      val linkLines = links.map { l =>
        val qTitle = rqTitleById.get(l.rqId).orElse(Option(l.rqTitle).filter(_.nonEmpty)).getOrElse(l.rqId)
        val why    = if l.whyRelevant.nonEmpty then s" — ${l.whyRelevant}" else ""
        s"• $qTitle (관련도 ${l.relevanceScore})$why"
      }.mkString("\n")
      sections += s"[연결된 연구질문]\n$linkLines"

    sections.mkString("\n\n")

  private def uniqueCiteKey(paper: PreservedPaper, used: collection.Set[String]): String =
    val authorPart = paper.authors.headOption
      .map(lastNameAscii)
      .filter(_.nonEmpty)
      .getOrElse("paper")
    val yearPart = paper.publicationYear.filter(_.isDigit).take(4)
    val wordPart = firstTitleWordAscii(paper.title)
    val base =
      val raw = s"$authorPart$yearPart$wordPart"
      if raw.length >= 4 then raw else paper.paperId.replaceAll("[^a-zA-Z0-9]", "")

    if !used.contains(base) then base
    else
      Iterator
        .from(0)
        .map(i => s"$base${('a' + (i % 26)).toChar}${if i >= 26 then i / 26 else ""}")
        .find(!used.contains(_))
        .get

  private def lastNameAscii(author: String): String =
    val cleaned =
      if author.contains(",") then author.split(",").head.trim
      else author.trim.split("""\s+""").lastOption.getOrElse("")
    toAsciiAlnum(cleaned).toLowerCase.take(16)

  private def firstTitleWordAscii(title: String): String =
    title
      .split("""[^A-Za-z0-9]+""")
      .map(_.toLowerCase)
      .find(w => w.length >= 3 && !TitleStopWords.contains(w))
      .getOrElse("")
      .take(14)

  private def toAsciiAlnum(s: String): String =
    Normalizer
      .normalize(s, Normalizer.Form.NFD)
      .replaceAll("""\p{InCombiningDiacriticalMarks}+""", "")
      .replaceAll("""[^A-Za-z0-9]""", "")

  private def escapeBib(raw: String): String =
    raw
      .replace("\r\n", "\n")
      .replace("\r", "\n")
      .replace("{", "\\{")
      .replace("}", "\\}")
