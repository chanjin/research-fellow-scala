package io.researchfellow.domain.literature

import java.nio.charset.StandardCharsets
import java.nio.file.{Files, Path}
import java.util.concurrent.TimeUnit

final case class BibDeskSendResult(
    added: Int,
    skippedDuplicates: Int,
    attachedPdfs: Int,
    message: String
)

/**
 * macOS AppleScript bridge for importing RenderedBibEntry items directly into
 * the frontmost open BibDesk library document (creating one if none is open),
 * with duplicate detection by citekey/title and automatic local PDF linking.
 */
object BibDeskBridge:
  def isMacOs: Boolean =
    sys.props.getOrElse("os.name", "").toLowerCase.contains("mac")

  def sendEntries(entries: List[RenderedBibEntry]): Either[String, BibDeskSendResult] =
    if !isMacOs then
      Left("BibDesk 직접 전송은 macOS에서만 지원됩니다. 대신 'BibTeX (.bib) 다운로드'를 이용해 주세요.")
    else if entries.isEmpty then
      Left("BibDesk로 전송할 논문이 없습니다.")
    else
      val tmpDir = Files.createTempDirectory("rf-bibdesk-")
      try
        var added    = 0
        var skipped  = 0
        var pdfLinks = 0
        var lastErr  = Option.empty[String]

        for entry <- entries if lastErr.isEmpty do
          sendSingleEntry(entry, tmpDir) match
            case Right((wasAdded, pdfAttached)) =>
              if wasAdded then added += 1 else skipped += 1
              if pdfAttached then pdfLinks += 1
            case Left(err) =>
              lastErr = Some(err)

        lastErr match
          case Some(err) => Left(err)
          case None =>
            val summary =
              s"BibDesk 전송 완료: 새로 추가 ${added}편, 기존 중복 건너뜀 ${skipped}편" +
                (if pdfLinks > 0 then s", 로컬 PDF 자동 첨부 ${pdfLinks}편" else "")
            Right(BibDeskSendResult(added, skipped, pdfLinks, summary))
      finally
        deleteQuietly(tmpDir)

  private def sendSingleEntry(entry: RenderedBibEntry, tmpDir: Path): Either[String, (Boolean, Boolean)] =
    val bibFile = tmpDir.resolve(s"${entry.paperId}.bib")
    Files.writeString(bibFile, entry.bibtex + "\n", StandardCharsets.UTF_8)

    val pdfArg = entry.localPdfPath.map(_.toAbsolutePath.toString).getOrElse("")
    val script =
      """on run argv
        |  set bibPosix to item 1 of argv
        |  set targetKey to item 2 of argv
        |  set pdfPosix to item 3 of argv
        |  set bibText to (read POSIX file bibPosix as «class utf8»)
        |  tell application "BibDesk"
        |    activate
        |    if (count of documents) is 0 then
        |      make new document
        |    end if
        |    set targetDoc to front document
        |    set existingPubs to (every publication of targetDoc whose cite key is targetKey)
        |    if (count of existingPubs) > 0 then
        |      return "DUPLICATE"
        |    end if
        |    set importedList to import targetDoc from bibText
        |    set pdfAttached to "0"
        |    if (count of importedList) > 0 and pdfPosix is not "" then
        |      try
        |        set thePub to item 1 of importedList
        |        add (POSIX file pdfPosix) to linked files of thePub
        |        set pdfAttached to "1"
        |      end try
        |    end if
        |    return "ADDED:" & pdfAttached
        |  end tell
        |end run
        |""".stripMargin

    val scriptFile = tmpDir.resolve("import_bibdesk.applescript")
    Files.writeString(scriptFile, script, StandardCharsets.UTF_8)

    try
      val proc = new ProcessBuilder(
        "osascript",
        scriptFile.toAbsolutePath.toString,
        bibFile.toAbsolutePath.toString,
        entry.citeKey,
        pdfArg
      ).redirectErrorStream(true).start()

      val done = proc.waitFor(20, TimeUnit.SECONDS)
      if !done then
        proc.destroyForcibly()
        Left("BibDesk 응답 시간이 초과되었습니다. BibDesk 앱이 열려 있고 권한 팝업이 떠 있지 않은지 확인하세요.")
      else
        val out = new String(proc.getInputStream.readAllBytes(), StandardCharsets.UTF_8).trim
        if proc.exitValue() != 0 then
          if out.contains("-1743") || out.toLowerCase.contains("not authorized") then
            Left(
              "macOS 자동화(Automation) 권한이 필요합니다. [시스템 설정 → 개인정보 보호 및 보안 → 자동화]에서 Terminal/Java의 BibDesk 제어 권한을 허용해 주세요. (또는 '.bib 다운로드'를 바로 이용하실 수 있습니다.)"
            )
          else if out.toLowerCase.contains("can't get application") || out.contains("-10814") then
            Left("BibDesk 앱을 찾을 수 없습니다. /Applications/BibDesk.app이 설치되어 있는지 확인하세요.")
          else
            Left(s"BibDesk AppleScript 오류: ${out.take(300)}")
        else if out.startsWith("DUPLICATE") then
          Right((false, false))
        else if out.startsWith("ADDED:1") then
          Right((true, true))
        else
          Right((true, false))
    catch
      case ex: Exception =>
        Left(s"osascript 실행 실패: ${ex.getMessage}")

  private def deleteQuietly(dir: Path): Unit =
    try
      val stream = Files.walk(dir)
      try stream.sorted(java.util.Comparator.reverseOrder()).forEach(p => Files.deleteIfExists(p))
      finally stream.close()
    catch
      case _: Exception => ()
