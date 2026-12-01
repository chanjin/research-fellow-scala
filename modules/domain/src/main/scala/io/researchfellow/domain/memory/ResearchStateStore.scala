package io.researchfellow.domain.memory

import io.researchfellow.domain.model.{CurationIntentRecord, PreservedPaper, ResearchQuestionRecord}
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
