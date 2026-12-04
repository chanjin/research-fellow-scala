package io.researchfellow.domain.literature

import io.researchfellow.domain.documents.{ExtractedDocument, InferredBibliographicMetadata}
import io.researchfellow.domain.model.PreservedPaper
import upickle.default.*

import java.net.URI
import java.net.URLEncoder
import java.net.http.{HttpClient, HttpRequest, HttpResponse}
import java.nio.charset.StandardCharsets
import java.time.{Duration, LocalDate}
import java.time.format.DateTimeFormatter

final case class ResolvedCitation(
    title: String,
    authors: List[String],
    publicationYear: String,
    venue: String,
    doi: String,
    arxivId: String,
    sourceId: String,
    abstractUrl: String,
    pdfUrl: String,
    citationCount: Option[Int],
    citationSource: String,
    lookupSource: String, // "crossref_doi" | "arxiv_id" | "crossref_title" | "inferred_from_pdf"
    notes: List[String] = Nil,
    originalAbstract: String = ""
) derives ReadWriter

trait CitationLookupService:
  def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation
  def enrichCitationCount(paper: PreservedPaper): PreservedPaper = enrichCitationCountWithNote(paper)._1
  def enrichCitationCountWithNote(paper: PreservedPaper): (PreservedPaper, String) = (paper, "인용수 조회기 미연결")
  def fetchOriginalAbstract(paper: PreservedPaper): Option[String] = None

object CitationDate:
  private val YearMonthFmt = DateTimeFormatter.ofPattern("yy.MM")

  def currentYearMonth(): String = LocalDate.now().format(YearMonthFmt)

  def formatYearMonth(raw: String): String =
    val t = raw.trim
    if """^\d{2}\.\d{2}$""".r.matches(t) then t
    else if t.length >= 7 && t.charAt(4) == '-' then s"${t.substring(2, 4)}.${t.substring(5, 7)}"
    else ""

object CitationIdentifiers:
  private val DoiPattern      = """(?i)\b(10\.\d{4,9}/[-._;()/:A-Za-z0-9]+)\b""".r
  private val ArxivPattern    = """(?i)\barXiv\s*:\s*(\d{4}\.\d{4,5}(?:v\d+)?)\b""".r
  private val ArxivUrlPattern = """(?i)arxiv\.org/(?:abs|pdf|html)/(\d{4}\.\d{4,5}(?:v\d+)?)""".r

  def extractDoi(text: String): Option[String] =
    DoiPattern.findFirstMatchIn(text).map { m =>
      m.group(1).stripSuffix(".").stripSuffix(",").stripSuffix(";").stripSuffix(")")
    }

  def extractArxivId(text: String): Option[String] =
    ArxivPattern
      .findFirstMatchIn(text)
      .orElse(ArxivUrlPattern.findFirstMatchIn(text))
      .map(_.group(1).trim)

  /** Jaccard token similarity used to guard against wrong Crossref title matches. */
  def titleSimilarity(a: String, b: String): Double =
    val ta = normalizeTitleTokens(a)
    val tb = normalizeTitleTokens(b)
    if ta.isEmpty || tb.isEmpty then 0.0
    else ta.intersect(tb).size.toDouble / ta.union(tb).size.toDouble

  private def normalizeTitleTokens(s: String): Set[String] =
    s.toLowerCase
      .split("""[^\p{L}\p{N}]+""")
      .filter(_.length >= 2)
      .toSet

  def parseCrossrefWork(workObj: ujson.Obj, lookupSource: String): Option[ResolvedCitation] =
    val m = workObj.value
    val title = m.get("title") match
      case Some(ujson.Arr(xs)) => xs.headOption.flatMap(_.strOpt).map(_.trim).getOrElse("")
      case Some(ujson.Str(s))  => s.trim
      case _                   => ""
    if title.isEmpty then None
    else
      val doi = m.get("DOI").flatMap(_.strOpt).map(_.trim).getOrElse("")
      val authors = m.get("author") match
        case Some(ujson.Arr(arr)) =>
          arr.flatMap {
            case ao: ujson.Obj =>
              val givenName = ao.value.get("given").flatMap(_.strOpt).map(_.trim).getOrElse("")
              val family    = ao.value.get("family").flatMap(_.strOpt).map(_.trim).getOrElse("")
              val full      = List(givenName, family).filter(_.nonEmpty).mkString(" ")
              Option.when(full.nonEmpty)(full)
            case _ => None
          }.toList
        case _ => Nil

      val year = List("published-print", "published-online", "issued", "created").collectFirst {
        case key if m.get(key).exists {
              case obj: ujson.Obj =>
                obj.value.get("date-parts").exists {
                  case ujson.Arr(outer) => outer.headOption.exists {
                      case ujson.Arr(inner) => inner.headOption.flatMap(_.numOpt).isDefined
                      case _                => false
                    }
                  case _ => false
                }
              case _ => false
            } =>
          m(key).obj("date-parts").arr.head.arr.head.num.toInt.toString
      }.getOrElse("")

      val venue = m.get("container-title") match
        case Some(ujson.Arr(xs)) => xs.headOption.flatMap(_.strOpt).map(_.trim).getOrElse("")
        case Some(ujson.Str(s))  => s.trim
        case _                   => ""

      val pdfUrl = m.get("link") match
        case Some(ujson.Arr(links)) =>
          links.collectFirst {
            case lo: ujson.Obj
                if lo.value.get("content-type").flatMap(_.strOpt).exists(_.toLowerCase.contains("pdf")) =>
              lo.value.get("URL").flatMap(_.strOpt).map(_.trim).getOrElse("")
          }.getOrElse("")
        case _ => ""

      val abstractUrl =
        if doi.nonEmpty then s"https://doi.org/$doi"
        else m.get("URL").flatMap(_.strOpt).map(_.trim).getOrElse("")

      val citationCount = m.get("is-referenced-by-count").flatMap(_.numOpt).map(_.toInt)
      val sourceId      = if doi.nonEmpty then s"DOI:$doi" else ""
      val rawAbstract = m
        .get("abstract")
        .flatMap(_.strOpt)
        .map(s => s.replaceAll("""(?is)<[^>]+>""", " ").replaceAll("""\s+""", " ").trim)
        .getOrElse("")

      Some(
        ResolvedCitation(
          title = title,
          authors = authors,
          publicationYear = year,
          venue = venue,
          doi = doi,
          arxivId = "",
          sourceId = sourceId,
          abstractUrl = abstractUrl,
          pdfUrl = pdfUrl,
          citationCount = citationCount,
          citationSource = if citationCount.isDefined then "Crossref" else "",
          lookupSource = lookupSource,
          notes = List(s"Crossref API($lookupSource)로 서지 정보를 확인했습니다."),
          originalAbstract = rawAbstract
        )
      )

  def parseArxivAtom(xmlBody: String, arxivId: String): Option[ResolvedCitation] =
    try
      // Simple regex-free XML parsing via JDK javax.xml.parsers (zero extra scala-xml dep!)
      val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance()
      factory.setNamespaceAware(true)
      val builder = factory.newDocumentBuilder()
      val dom     = builder.parse(new java.io.ByteArrayInputStream(xmlBody.getBytes(StandardCharsets.UTF_8)))
      val entries = dom.getElementsByTagNameNS("http://www.w3.org/2005/Atom", "entry")
      if entries.getLength == 0 then None
      else
        val entry = entries.item(0).asInstanceOf[org.w3c.dom.Element]
        def firstText(tag: String): String =
          val nodes = entry.getElementsByTagNameNS("http://www.w3.org/2005/Atom", tag)
          if nodes.getLength > 0 then nodes.item(0).getTextContent.replaceAll("""\s+""", " ").trim else ""

        val title = firstText("title")
        if title.isEmpty then None
        else
          val authorNodes = entry.getElementsByTagNameNS("http://www.w3.org/2005/Atom", "author")
          val authors = (0 until authorNodes.getLength).flatMap { i =>
            val el    = authorNodes.item(i).asInstanceOf[org.w3c.dom.Element]
            val names = el.getElementsByTagNameNS("http://www.w3.org/2005/Atom", "name")
            if names.getLength > 0 then Some(names.item(0).getTextContent.trim).filter(_.nonEmpty) else None
          }.toList

          val published = firstText("published")
          val summary   = firstText("summary")
          val year      = """^(\d{4})""".r.findFirstMatchIn(published).map(_.group(1)).getOrElse("")
          val cleanId   = arxivId.stripPrefix("arXiv:").trim

          Some(
            ResolvedCitation(
              title = title,
              authors = authors,
              publicationYear = year,
              venue = "arXiv",
              doi = "",
              arxivId = cleanId,
              sourceId = s"arXiv:$cleanId",
              abstractUrl = s"https://arxiv.org/abs/$cleanId",
              pdfUrl = s"https://arxiv.org/pdf/$cleanId",
              citationCount = None,
              citationSource = "",
              lookupSource = "arxiv_id",
              notes = List(s"arXiv API(arXiv:$cleanId)로 서지 정보를 확인했습니다."),
              originalAbstract = summary
            )
          )
    catch
      case _: Exception => None

class ScholarlyCitationLookupService(timeoutSeconds: Int = 8) extends CitationLookupService:
  private val http = HttpClient
    .newBuilder()
    .connectTimeout(Duration.ofSeconds(4))
    .followRedirects(HttpClient.Redirect.NORMAL)
    .build()

  override def resolve(doc: ExtractedDocument, inferred: InferredBibliographicMetadata): ResolvedCitation =
    val opening = doc.pages.take(2).map(_.text).mkString("\n").take(10000)
    val doiOpt  = CitationIdentifiers.extractDoi(opening)
    val arxivOpt = CitationIdentifiers.extractArxivId(opening)

    val byDoi = doiOpt.flatMap(lookupCrossrefByDoi)
    val byArxiv = byDoi match
      case Some(_) => None
      case None    => arxivOpt.flatMap(lookupArxivById)
    val byTitle = (byDoi orElse byArxiv) match
      case Some(_) => None
      case None    => lookupCrossrefByTitle(inferred.title)

    (byDoi orElse byArxiv orElse byTitle) match
      case Some(resolved) =>
        resolved.copy(
          title = if resolved.title.nonEmpty then resolved.title else inferred.title,
          authors = if resolved.authors.nonEmpty then resolved.authors else inferred.authors,
          publicationYear = if resolved.publicationYear.nonEmpty then resolved.publicationYear else inferred.publicationYear
        )
      case None =>
        ResolvedCitation(
          title = inferred.title,
          authors = inferred.authors,
          publicationYear = inferred.publicationYear,
          venue = "",
          doi = doiOpt.getOrElse(""),
          arxivId = arxivOpt.getOrElse(""),
          sourceId = doiOpt.map(d => s"DOI:$d").orElse(arxivOpt.map(a => s"arXiv:$a")).getOrElse(doc.documentId),
          abstractUrl = doiOpt.map(d => s"https://doi.org/$d").orElse(arxivOpt.map(a => s"https://arxiv.org/abs/$a")).getOrElse(""),
          pdfUrl = arxivOpt.map(a => s"https://arxiv.org/pdf/$a").getOrElse(""),
          citationCount = None,
          citationSource = "",
          lookupSource = "inferred_from_pdf",
          notes = List("외부 서지 검색(Crossref/arXiv) 일치 항목이 없어 PDF 본문/메타데이터 추정치를 사용했습니다. 서재함에서 수정할 수 있습니다.")
        )

  private def lookupCrossrefByDoi(doi: String): Option[ResolvedCitation] =
    val encoded = URLEncoder.encode(doi, StandardCharsets.UTF_8)
    getText(s"https://api.crossref.org/works/$encoded").flatMap { body =>
      try
        val msg = ujson.read(body).obj("message").obj
        CitationIdentifiers.parseCrossrefWork(ujson.Obj.from(msg), "crossref_doi")
      catch
        case _: Exception => None
    }

  private def lookupArxivById(arxivId: String): Option[ResolvedCitation] =
    val encoded = URLEncoder.encode(arxivId, StandardCharsets.UTF_8)
    getText(s"https://export.arxiv.org/api/query?id_list=$encoded").flatMap { body =>
      CitationIdentifiers.parseArxivAtom(body, arxivId)
    }

  private def lookupCrossrefByTitle(title: String): Option[ResolvedCitation] =
    val cleanTitle = title.trim
    if cleanTitle.length < 10 then None
    else
      val encoded = URLEncoder.encode(cleanTitle.take(200), StandardCharsets.UTF_8)
      getText(s"https://api.crossref.org/works?query.bibliographic=$encoded&rows=3").flatMap { body =>
        try
          val items = ujson.read(body).obj("message").obj("items").arr
          items.toList
            .flatMap {
              case obj: ujson.Obj => CitationIdentifiers.parseCrossrefWork(obj, "crossref_title")
              case _              => None
            }
            .map(c => c -> CitationIdentifiers.titleSimilarity(cleanTitle, c.title))
            .filter(_._2 >= 0.65)
            .sortBy(-_._2)
            .headOption
            .map(_._1)
        catch
          case _: Exception => None
      }

  override def enrichCitationCountWithNote(paper: PreservedPaper): (PreservedPaper, String) =
    val nowYm = CitationDate.currentYearMonth()
    val explicitDoi = Option(paper.doi).map(_.trim).filter(_.nonEmpty)
      .orElse(CitationIdentifiers.extractDoi(s"${paper.sourceId} ${paper.abstractUrl}"))
    val arxivOpt   = CitationIdentifiers.extractArxivId(s"${paper.sourceId} ${paper.abstractUrl} ${paper.pdfUrl} ${paper.fullTextUrl}")
    val cleanArxiv = arxivOpt.map(_.replaceAll("""v\d+$""", ""))
    val effectiveDoi = explicitDoi.orElse(cleanArxiv.map(id => s"10.48550/arXiv.$id"))

    // 1. OpenAlex filter by DOI (including arXiv DOI 10.48550/arXiv.<id>) — fast, free, no broken slash encoding!
    val openAlexByDoi: Option[(Int, String)] = effectiveDoi.flatMap { doi =>
      val url = s"https://api.openalex.org/works?filter=doi:https://doi.org/$doi&select=cited_by_count,title&mailto=research-fellow@local"
      getText(url).flatMap { body =>
        try
          ujson.read(body).obj.get("results").flatMap(_.arr.headOption)
            .flatMap(_.obj.get("cited_by_count").flatMap(_.numOpt))
            .map(n => (n.toInt, "OpenAlex"))
        catch case _: Exception => None
      }
    }

    // 2. OpenAlex title search (strict Jaccard >= 0.65 guard)
    val openAlexByTitle: Option[(Int, String)] = openAlexByDoi.orElse {
      val cleanTitle = paper.title.trim
      if cleanTitle.length < 10 then None
      else
        val encoded = URLEncoder.encode(cleanTitle.take(200), StandardCharsets.UTF_8)
        getText(s"https://api.openalex.org/works?search=$encoded&per-page=3&select=cited_by_count,title&mailto=research-fellow@local").flatMap { body =>
          try
            val results = ujson.read(body).obj.get("results").map(_.arr.toList).getOrElse(Nil)
            results
              .flatMap {
                case obj: ujson.Obj =>
                  val t   = obj.value.get("title").flatMap(_.strOpt).getOrElse("")
                  val cnt = obj.value.get("cited_by_count").flatMap(_.numOpt).map(_.toInt)
                  cnt.map(c => (c, CitationIdentifiers.titleSimilarity(cleanTitle, t)))
                case _ => None
              }
              .filter(_._2 >= 0.65)
              .sortBy(-_._2)
              .headOption
              .map { case (c, _) => (c, "OpenAlex") }
          catch case _: Exception => None
        }
    }

    // 3. Semantic Scholar Graph API (ARXIV:<id> or DOI:<doi>; supports optional SEMANTIC_SCHOLAR_API_KEY)
    val s2Lookup: Option[(Int, String)] = openAlexByTitle.orElse {
      val s2IdOpt = cleanArxiv.map(id => s"ARXIV:$id").orElse(explicitDoi.map(d => s"DOI:$d"))
      val s2Key   = sys.env.get("SEMANTIC_SCHOLAR_API_KEY").map(_.trim).filter(_.nonEmpty)
      val headers = s2Key.map(k => Map("x-api-key" -> k)).getOrElse(Map.empty)
      s2IdOpt.flatMap { s2Id =>
        val encoded = URLEncoder.encode(s2Id, StandardCharsets.UTF_8)
        getText(s"https://api.semanticscholar.org/graph/v1/paper/$encoded?fields=citationCount", headers).flatMap { body =>
          try ujson.read(body).obj.get("citationCount").flatMap(_.numOpt).map(n => (n.toInt, "Semantic Scholar"))
          catch case _: Exception => None
        }
      }
    }

    // 4. Crossref & OpenCitations fallback
    val crossrefOrOc: Option[(Int, String)] = s2Lookup
      .orElse(effectiveDoi.flatMap(lookupCrossrefByDoi).flatMap(c => c.citationCount.map(cnt => (cnt, "Crossref"))))
      .orElse(effectiveDoi.flatMap { doi =>
        getText(s"https://opencitations.net/index/api/v2/citation-count/doi:$doi").flatMap { body =>
          try
            ujson.read(body).arr.headOption
              .flatMap(_.obj.get("count").flatMap(_.strOpt).flatMap(_.toIntOption))
              .map(cnt => (cnt, "OpenCitations"))
          catch case _: Exception => None
        }
      })

    crossrefOrOc match
      case Some((cnt, src)) =>
        val updated = paper.copy(citationCount = Some(cnt), citationSource = src, citationCheckedAt = nowYm)
        (updated, s"$src 기준 인용수 ${cnt}회 확인 ($nowYm)")
      case None =>
        val fallback =
          if paper.citationCount.isDefined && paper.citationCheckedAt.isEmpty then
            paper.copy(citationCheckedAt = nowYm)
          else paper
        (fallback, "OpenAlex / Semantic Scholar / Crossref에서 인용수를 찾지 못했습니다. '서지/Citation 수정'에서 직접 입력할 수 있습니다.")

  override def fetchOriginalAbstract(paper: PreservedPaper): Option[String] =
    val arxivOpt = CitationIdentifiers.extractArxivId(s"${paper.sourceId} ${paper.abstractUrl} ${paper.pdfUrl} ${paper.fullTextUrl}")
    val fromArxiv = arxivOpt.flatMap(lookupArxivById).map(_.originalAbstract).filter(_.length >= 40)
    fromArxiv.orElse {
      val doiOpt = Option(paper.doi).map(_.trim).filter(_.nonEmpty)
        .orElse(CitationIdentifiers.extractDoi(s"${paper.sourceId} ${paper.abstractUrl}"))
      doiOpt.flatMap(lookupCrossrefByDoi).map(_.originalAbstract).filter(_.length >= 40)
    }

  private def getText(url: String, extraHeaders: Map[String, String] = Map.empty): Option[String] =
    try
      val builder = HttpRequest
        .newBuilder(URI.create(url))
        .timeout(Duration.ofSeconds(timeoutSeconds.toLong))
        .header("User-Agent", "ResearchFellowScala/0.1 (mailto:research-fellow@local)")
      extraHeaders.foreach { case (k, v) => builder.header(k, v) }
      val res = http.send(builder.GET().build(), HttpResponse.BodyHandlers.ofString())
      if res.statusCode() >= 200 && res.statusCode() < 300 then Some(res.body()) else None
    catch
      case _: Exception => None
