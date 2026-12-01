package io.researchfellow.engine.ledger

import java.nio.file.{Files, Path}
import java.sql.{Connection, DriverManager}
import java.time.Instant

enum RunStatus(val value: String):
  case Running             extends RunStatus("running")
  case AwaitingExternalLlm extends RunStatus("awaiting_external_llm")
  case AwaitingInteraction extends RunStatus("awaiting_interaction")
  case Completed           extends RunStatus("completed")
  case Failed              extends RunStatus("failed")

object RunStatus:
  def fromString(raw: String): RunStatus =
    RunStatus.values.find(_.value == raw).getOrElse(RunStatus.Failed)

final case class PhenomenonRecord(
    id: String,
    phenomenonType: String,
    sourceActor: String,
    targetActors: List[String],
    workflowRunId: String,
    payload: ujson.Value,
    createdAt: String
)

final case class WorkflowRunRecord(
    runId: String,
    workflowId: String,
    status: RunStatus,
    currentStepIndex: Int,
    currentStepId: String,
    context: Map[String, ujson.Value],
    pending: Option[ujson.Value],
    errorMessage: Option[String],
    createdAt: String,
    updatedAt: String
)

class LedgerStore(dbPath: Path):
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
        """CREATE TABLE IF NOT EXISTS phenomena (
          |  id TEXT PRIMARY KEY,
          |  phenomenon_type TEXT NOT NULL,
          |  source_actor TEXT NOT NULL,
          |  target_actors_json TEXT NOT NULL,
          |  workflow_run_id TEXT NOT NULL,
          |  payload_json TEXT NOT NULL,
          |  created_at TEXT NOT NULL
          |);""".stripMargin
      )
      stmt.execute(
        """CREATE TABLE IF NOT EXISTS workflow_runs (
          |  run_id TEXT PRIMARY KEY,
          |  workflow_id TEXT NOT NULL,
          |  status TEXT NOT NULL,
          |  current_step_index INTEGER NOT NULL,
          |  current_step_id TEXT NOT NULL,
          |  context_json TEXT NOT NULL,
          |  pending_json TEXT,
          |  error_message TEXT,
          |  created_at TEXT NOT NULL,
          |  updated_at TEXT NOT NULL
          |);""".stripMargin
      )
    finally stmt.close()
  }

  def recordPhenomenon(record: PhenomenonRecord): Unit = withConn { conn =>
    val ps = conn.prepareStatement(
      """INSERT OR REPLACE INTO phenomena
        |(id, phenomenon_type, source_actor, target_actors_json, workflow_run_id, payload_json, created_at)
        |VALUES (?, ?, ?, ?, ?, ?, ?)""".stripMargin
    )
    try
      ps.setString(1, record.id)
      ps.setString(2, record.phenomenonType)
      ps.setString(3, record.sourceActor)
      ps.setString(4, ujson.write(ujson.Arr.from(record.targetActors.map(ujson.Str(_)))))
      ps.setString(5, record.workflowRunId)
      ps.setString(6, ujson.write(record.payload))
      ps.setString(7, record.createdAt)
      ps.executeUpdate()
    finally ps.close()
  }

  def listPhenomena(limit: Int = 100): List[PhenomenonRecord] = withConn { conn =>
    val ps = conn.prepareStatement(
      """SELECT id, phenomenon_type, source_actor, target_actors_json, workflow_run_id, payload_json, created_at
        |FROM phenomena ORDER BY created_at DESC LIMIT ?""".stripMargin
    )
    try
      ps.setInt(1, limit)
      val rs  = ps.executeQuery()
      val buf = scala.collection.mutable.ListBuffer.empty[PhenomenonRecord]
      while rs.next() do
        val targets = ujson.read(rs.getString(4)).arr.map(_.str).toList
        buf += PhenomenonRecord(
          id = rs.getString(1),
          phenomenonType = rs.getString(2),
          sourceActor = rs.getString(3),
          targetActors = targets,
          workflowRunId = rs.getString(5),
          payload = ujson.read(rs.getString(6)),
          createdAt = rs.getString(7)
        )
      buf.toList
    finally ps.close()
  }

  def saveRun(run: WorkflowRunRecord): Unit = withConn { conn =>
    val ps = conn.prepareStatement(
      """INSERT OR REPLACE INTO workflow_runs
        |(run_id, workflow_id, status, current_step_index, current_step_id, context_json, pending_json, error_message, created_at, updated_at)
        |VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""".stripMargin
    )
    try
      ps.setString(1, run.runId)
      ps.setString(2, run.workflowId)
      ps.setString(3, run.status.value)
      ps.setInt(4, run.currentStepIndex)
      ps.setString(5, run.currentStepId)
      ps.setString(6, ujson.write(ujson.Obj.from(run.context)))
      ps.setString(7, run.pending.map(v => ujson.write(v)).orNull)
      ps.setString(8, run.errorMessage.orNull)
      ps.setString(9, run.createdAt)
      ps.setString(10, run.updatedAt)
      ps.executeUpdate()
    finally ps.close()
  }

  def getRun(runId: String): Option[WorkflowRunRecord] = withConn { conn =>
    val ps = conn.prepareStatement(
      """SELECT run_id, workflow_id, status, current_step_index, current_step_id, context_json, pending_json, error_message, created_at, updated_at
        |FROM workflow_runs WHERE run_id = ?""".stripMargin
    )
    try
      ps.setString(1, runId)
      val rs = ps.executeQuery()
      if rs.next() then Some(readRunRow(rs)) else None
    finally ps.close()
  }

  def listRuns(limit: Int = 50): List[WorkflowRunRecord] = withConn { conn =>
    val ps = conn.prepareStatement(
      """SELECT run_id, workflow_id, status, current_step_index, current_step_id, context_json, pending_json, error_message, created_at, updated_at
        |FROM workflow_runs ORDER BY updated_at DESC LIMIT ?""".stripMargin
    )
    try
      ps.setInt(1, limit)
      val rs  = ps.executeQuery()
      val buf = scala.collection.mutable.ListBuffer.empty[WorkflowRunRecord]
      while rs.next() do buf += readRunRow(rs)
      buf.toList
    finally ps.close()
  }

  private def readRunRow(rs: java.sql.ResultSet): WorkflowRunRecord =
    val ctxMap = ujson.read(rs.getString(6)).obj.toMap
    val pendingRaw = Option(rs.getString(7)).filter(_.nonEmpty).map(ujson.read(_))
    val errMsg     = Option(rs.getString(8)).filter(_.nonEmpty)
    WorkflowRunRecord(
      runId = rs.getString(1),
      workflowId = rs.getString(2),
      status = RunStatus.fromString(rs.getString(3)),
      currentStepIndex = rs.getInt(4),
      currentStepId = rs.getString(5),
      context = ctxMap,
      pending = pendingRaw,
      errorMessage = errMsg,
      createdAt = rs.getString(9),
      updatedAt = rs.getString(10)
    )

object LedgerStore:
  def nowIso(): String = Instant.now().toString
