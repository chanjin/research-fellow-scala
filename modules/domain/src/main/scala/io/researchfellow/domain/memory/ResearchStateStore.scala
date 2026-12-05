package io.researchfellow.domain.memory

import io.researchfellow.domain.model.{
  CurationIntentRecord,
  EvidenceReviewRecord,
  LabelNormalizer,
  PaperQuestionLink,
  PreservedPaper,
  ReadingQuestionRecord,
  ResearchQuestionRecord
}
import upickle.default.*

import java.nio.file.{Files, Path}
import java.sql.{Connection, DriverManager}

class ResearchStateStore(dbPath: Path):
  Files.createDirectories(dbPath.toAbsolutePath.getParent)
  private val jdbcUrl = s"jdbc:sqlite:${dbPath.toAbsolutePath}"
  initSchema()

  private def withConn[A](f: Connection => A): A =
    val conn = DriverManager.getConnection(jdbcUrl)
    try
      val stmt = conn.createStatement()
      try
        stmt.execute("PRAGMA journal_mode=WAL;")
        stmt.execute("PRAGMA busy_timeout=5000;")
      finally stmt.close()
      f(conn)
    finally conn.close()

  private def initSchema(): Unit = withConn { conn =>
    val stmt = conn.createStatement()
    try
      stmt.execute(
        """CREATE TABLE IF NOT EXISTS research_questions (
          |  rq_id TEXT PRIMARY KEY,
          |  payload_json TEXT NOT NULL,
          |  created_at TEXT NOT NULL
          |);""".stripMargin
      )
      stmt.execute(
        """CREATE TABLE IF NOT EXISTS curation_intents (
          |  intent_id TEXT PRIMARY KEY,
          |  rq_id TEXT NOT NULL,
          |  payload_json TEXT NOT NULL,
          |  created_at TEXT NOT NULL
          |);""".stripMargin
      )
      stmt.execute(
        """CREATE TABLE IF NOT EXISTS paper_shelf (
          |  paper_id TEXT PRIMARY KEY,
          |  rq_id TEXT NOT NULL,
          |  intent_id TEXT NOT NULL,
          |  payload_json TEXT NOT NULL,
          |  preserved_at TEXT NOT NULL
          |);""".stripMargin
      )
      stmt.execute(
        """CREATE TABLE IF NOT EXISTS reading_questions (
          |  question_id TEXT PRIMARY KEY,
          |  paper_id TEXT NOT NULL,
          |  payload_json TEXT NOT NULL,
          |  created_at TEXT NOT NULL
          |);""".stripMargin
      )
      stmt.execute(
        """CREATE TABLE IF NOT EXISTS evidence_reviews (
          |  review_id TEXT PRIMARY KEY,
          |  question_id TEXT NOT NULL,
          |  paper_id TEXT NOT NULL,
          |  payload_json TEXT NOT NULL,
          |  created_at TEXT NOT NULL
          |);""".stripMargin
      )
    finally stmt.close()
  }

  def saveResearchQuestion(rq: ResearchQuestionRecord): Unit = withConn { conn =>
    val ps = conn.prepareStatement(
      "INSERT OR REPLACE INTO research_questions (rq_id, payload_json, created_at) VALUES (?, ?, ?)"
    )
    try
      ps.setString(1, rq.rqId)
      ps.setString(2, write(rq))
      ps.setString(3, rq.createdAt)
      ps.executeUpdate()
    finally ps.close()
  }

  def listResearchQuestions(limit: Int = 50): List[ResearchQuestionRecord] = withConn { conn =>
    val ps = conn.prepareStatement(
      "SELECT payload_json FROM research_questions ORDER BY created_at DESC LIMIT ?"
    )
    try
      ps.setInt(1, limit)
      val rs  = ps.executeQuery()
      val buf = scala.collection.mutable.ListBuffer.empty[ResearchQuestionRecord]
      while rs.next() do buf += read[ResearchQuestionRecord](rs.getString(1))
      buf.toList
    finally ps.close()
  }

  def markResearchQuestionExplored(rqId: String): Unit =
    listResearchQuestions(500).find(_.rqId == rqId).foreach { rq =>
      saveResearchQuestion(rq.copy(status = "explored"))
    }

  def markCurationIntentCompleted(intentId: String): Unit =
    getCurationIntent(intentId).foreach { intent =>
      saveCurationIntent(intent.copy(status = "completed"))
    }

  def saveCurationIntent(intent: CurationIntentRecord): Unit = withConn { conn =>
    val ps = conn.prepareStatement(
      "INSERT OR REPLACE INTO curation_intents (intent_id, rq_id, payload_json, created_at) VALUES (?, ?, ?, ?)"
    )
    try
      ps.setString(1, intent.intentId)
      ps.setString(2, intent.rqId)
      ps.setString(3, write(intent))
      ps.setString(4, intent.createdAt)
      ps.executeUpdate()
    finally ps.close()
  }

  def getCurationIntent(intentId: String): Option[CurationIntentRecord] = withConn { conn =>
    val ps = conn.prepareStatement("SELECT payload_json FROM curation_intents WHERE intent_id = ?")
    try
      ps.setString(1, intentId)
      val rs = ps.executeQuery()
      if rs.next() then Some(read[CurationIntentRecord](rs.getString(1))) else None
    finally ps.close()
  }

  def listCurationIntents(limit: Int = 50): List[CurationIntentRecord] = withConn { conn =>
    val ps = conn.prepareStatement(
      "SELECT payload_json FROM curation_intents ORDER BY created_at DESC LIMIT ?"
    )
    try
      ps.setInt(1, limit)
      val rs  = ps.executeQuery()
      val buf = scala.collection.mutable.ListBuffer.empty[CurationIntentRecord]
      while rs.next() do buf += read[CurationIntentRecord](rs.getString(1))
      buf.toList
    finally ps.close()
  }

  def savePreservedPapers(papers: List[PreservedPaper]): Unit = withConn { conn =>
    val ps = conn.prepareStatement(
      "INSERT OR REPLACE INTO paper_shelf (paper_id, rq_id, intent_id, payload_json, preserved_at) VALUES (?, ?, ?, ?, ?)"
    )
    try
      for p <- papers do
        ps.setString(1, p.paperId)
        ps.setString(2, p.rqId)
        ps.setString(3, p.intentId)
        ps.setString(4, write(p))
        ps.setString(5, p.preservedAt)
        ps.addBatch()
      ps.executeBatch()
    finally ps.close()
  }

  def getPreservedPaper(paperId: String): Option[PreservedPaper] = withConn { conn =>
    val ps = conn.prepareStatement("SELECT payload_json FROM paper_shelf WHERE paper_id = ?")
    try
      ps.setString(1, paperId)
      val rs = ps.executeQuery()
      if rs.next() then Some(read[PreservedPaper](rs.getString(1))) else None
    finally ps.close()
  }

  def attachExtractedDocument(paperId: String, documentId: String, fileName: String): Option[PreservedPaper] =
    getPreservedPaper(paperId).map { existing =>
      val updated = existing.copy(
        extractedDocumentId = Some(documentId),
        extractedFileName = Some(fileName)
      )
      savePreservedPapers(List(updated))
      updated
    }

  def updatePaperCitation(
      paperId: String,
      title: String,
      authors: List[String],
      publicationYear: String,
      venue: String,
      doi: String,
      sourceId: String,
      abstractUrl: String,
      fullTextUrl: String,
      shelfStatus: String,
      citationCountOpt: Option[Int] = None,
      citationCheckedAt: String = "",
      labelsOpt: Option[List[String]] = None
  ): Option[PreservedPaper] =
    getPreservedPaper(paperId).map { existing =>
      val updated = existing.copy(
        title = if title.trim.nonEmpty then title.trim else existing.title,
        authors = authors,
        publicationYear = publicationYear.trim,
        venue = venue.trim,
        doi = doi.trim,
        sourceId = if sourceId.trim.nonEmpty then sourceId.trim else existing.sourceId,
        abstractUrl = abstractUrl.trim,
        fullTextUrl = fullTextUrl.trim,
        shelfStatus = if shelfStatus.trim.nonEmpty then shelfStatus.trim else existing.shelfStatus,
        citationCount = citationCountOpt.orElse(existing.citationCount),
        citationSource = if citationCountOpt.isDefined && existing.citationSource.isEmpty then "manual" else existing.citationSource,
        citationCheckedAt = if citationCountOpt.isDefined && citationCheckedAt.nonEmpty then citationCheckedAt else existing.citationCheckedAt,
        labels = labelsOpt.map(ls => LabelNormalizer.normalizeList(ls, maxCount = 7)).getOrElse(existing.labels)
      )
      savePreservedPapers(List(updated))
      updated
    }

  def updatePaperSummary(
      paperId: String,
      formattedSummary: String,
      quickTake: String,
      caution: String,
      originalAbstract: String = "",
      labels: List[String] = Nil
  ): Option[PreservedPaper] =
    getPreservedPaper(paperId).map { existing =>
      val normalizedLabels = LabelNormalizer.normalizeList(labels, maxCount = 7)
      val updated = existing.copy(
        abstractOrSummary = formattedSummary,
        quickTake = if quickTake.nonEmpty then quickTake else existing.quickTake,
        caution = if caution.nonEmpty then caution else existing.caution,
        originalAbstract =
          if existing.originalAbstract.trim.nonEmpty then existing.originalAbstract
          else originalAbstract.trim,
        labels = if normalizedLabels.nonEmpty then normalizedLabels else existing.labels
      )
      savePreservedPapers(List(updated))
      updated
    }

  def linkPaperToResearchQuestion(paperId: String, link: PaperQuestionLink): Option[PreservedPaper] =
    getPreservedPaper(paperId).map { existing =>
      val updated = existing.withMergedQuestionLink(link)
      savePreservedPapers(List(updated))
      updated
    }

  def listPreservedPapers(limit: Int = 100): List[PreservedPaper] = withConn { conn =>
    val ps = conn.prepareStatement(
      "SELECT payload_json FROM paper_shelf ORDER BY preserved_at DESC LIMIT ?"
    )
    try
      ps.setInt(1, limit)
      val rs  = ps.executeQuery()
      val buf = scala.collection.mutable.ListBuffer.empty[PreservedPaper]
      while rs.next() do buf += read[PreservedPaper](rs.getString(1))
      buf.toList
    finally ps.close()
  }

  // --- 2-Pass Paper Reading Questions & Evidence Reviews ---

  def saveReadingQuestions(questions: List[ReadingQuestionRecord]): Unit = withConn { conn =>
    val ps = conn.prepareStatement(
      "INSERT OR REPLACE INTO reading_questions (question_id, paper_id, payload_json, created_at) VALUES (?, ?, ?, ?)"
    )
    try
      for q <- questions do
        ps.setString(1, q.questionId)
        ps.setString(2, q.paperId)
        ps.setString(3, write(q))
        ps.setString(4, q.createdAt)
        ps.addBatch()
      ps.executeBatch()
    finally ps.close()
  }

  def listReadingQuestionsForPaper(paperId: String): List[ReadingQuestionRecord] = withConn { conn =>
    val ps = conn.prepareStatement(
      "SELECT payload_json FROM reading_questions WHERE paper_id = ? ORDER BY created_at ASC, rowid ASC"
    )
    try
      ps.setString(1, paperId)
      val rs  = ps.executeQuery()
      val buf = scala.collection.mutable.ListBuffer.empty[ReadingQuestionRecord]
      while rs.next() do buf += read[ReadingQuestionRecord](rs.getString(1))
      buf.toList
    finally ps.close()
  }

  def countReadingQuestionsByPaper(): Map[String, Int] = withConn { conn =>
    val ps = conn.prepareStatement("SELECT paper_id, COUNT(*) FROM reading_questions GROUP BY paper_id")
    try
      val rs  = ps.executeQuery()
      val buf = scala.collection.mutable.Map.empty[String, Int]
      while rs.next() do buf.put(rs.getString(1), rs.getInt(2))
      buf.toMap
    finally ps.close()
  }

  def markReadingQuestionsStatus(questionIds: List[String], newStatus: String): Unit =
    if questionIds.nonEmpty then
      withConn { conn =>
        val selectPs = conn.prepareStatement("SELECT payload_json FROM reading_questions WHERE question_id = ?")
        val updatePs = conn.prepareStatement("UPDATE reading_questions SET payload_json = ? WHERE question_id = ?")
        try
          for qid <- questionIds.distinct do
            selectPs.setString(1, qid)
            val rs = selectPs.executeQuery()
            if rs.next() then
              val updated = read[ReadingQuestionRecord](rs.getString(1)).copy(status = newStatus)
              updatePs.setString(1, write(updated))
              updatePs.setString(2, qid)
              updatePs.executeUpdate()
            rs.close()
        finally
          selectPs.close()
          updatePs.close()
      }

  def saveEvidenceReviews(reviews: List[EvidenceReviewRecord]): Unit = withConn { conn =>
    val ps = conn.prepareStatement(
      "INSERT OR REPLACE INTO evidence_reviews (review_id, question_id, paper_id, payload_json, created_at) VALUES (?, ?, ?, ?, ?)"
    )
    try
      for r <- reviews do
        ps.setString(1, r.reviewId)
        ps.setString(2, r.questionId)
        ps.setString(3, r.paperId)
        ps.setString(4, write(r))
        ps.setString(5, r.createdAt)
        ps.addBatch()
      ps.executeBatch()
    finally ps.close()
  }

  def listEvidenceReviewsForPaper(paperId: String): List[EvidenceReviewRecord] = withConn { conn =>
    val ps = conn.prepareStatement(
      "SELECT payload_json FROM evidence_reviews WHERE paper_id = ? ORDER BY created_at DESC, rowid DESC"
    )
    try
      ps.setString(1, paperId)
      val rs  = ps.executeQuery()
      val buf = scala.collection.mutable.ListBuffer.empty[EvidenceReviewRecord]
      while rs.next() do buf += read[EvidenceReviewRecord](rs.getString(1))
      buf.toList
    finally ps.close()
  }
