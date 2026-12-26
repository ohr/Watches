package org.ear.watches.diagnostics

import org.ear.watches.data.model.AppSettings
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile

class DiagnosticsTest {

    @TempDir
    lateinit var dir: File

    private fun log(maxFileBytes: Long = 1_000_000) =
        DiagnosticLog(dir, maxFileBytes, wallClock = { 0L }, monotonicMillis = { 12_345_678L })

    @Test
    fun disabled_writesNothing() {
        val log = log()
        log.log(DiagnosticLog.Level.INFO, "T", "hidden")
        log.flush()
        assertTrue(log.files().isEmpty())
    }

    @Test
    fun enabled_writesLinesWithMonotonicTimeLevelTagAndStackTrace() {
        val log = log().apply { enabled = true }
        log.log(DiagnosticLog.Level.INFO, "Session", "hello")
        log.log(DiagnosticLog.Level.WARN, "Store", "failed", IllegalStateException("boom"))
        log.flush()

        val text = log.files().single().readText()
        assertTrue(text.contains("+12345.678"), text)
        assertTrue(text.contains("I/Session: hello"), text)
        assertTrue(text.contains("W/Store: failed\njava.lang.IllegalStateException: boom"), text)
    }

    @Test
    fun rotates_keepingTheCurrentAndThePreviousFileOnly() {
        val log = log(maxFileBytes = 200).apply { enabled = true }
        repeat(30) { log.log(DiagnosticLog.Level.INFO, "T", "line $it") }
        log.flush()

        val files = log.files()
        assertEquals(listOf("diagnostic-1.log", "diagnostic-0.log"), files.map { it.name })
        assertTrue(files.all { it.length() <= 200 })
        assertTrue(files.last().readText().contains("line 29"))
        assertFalse(files.joinToString { it.readText() }.contains("line 0\n"))

        log.clear()
        assertTrue(log.files().isEmpty())
    }

    @Test
    fun crashRecorder_writesTheStackTraceAlways_andKeepsTheNewestFiles() {
        val logDir = File(dir, "log")
        val log = DiagnosticLog(logDir) // off: the crash file is written anyway
        var now = 1_700_000_000_000L
        val recorder = CrashRecorder(File(dir, "crashes"), log, wallClock = { now }, keep = 2)

        repeat(3) {
            now += 1_000
            recorder.record(Thread.currentThread(), IllegalStateException("crash $it"))
        }

        val files = recorder.files()
        assertEquals(2, files.size)
        assertTrue(files.last().readText().contains("IllegalStateException: crash 2"))
        assertTrue(log.files().isEmpty())
    }

    private fun exit(time: Long, reason: Int, trace: String? = null) =
        ExitRecord(time, reason, "R$reason", "desc", importance = 100, trace = trace)

    @Test
    fun exitHistory_firstRunOnlyRemembers_thenReportsNewExitsOnce() {
        val history = ExitHistory(dir)
        assertTrue(history.takeNew(listOf(exit(1_000, ExitRecord.REASON_CRASH))).isEmpty())

        val fresh = history.takeNew(
            listOf(exit(3_000, ExitRecord.REASON_ANR, trace = "trace"), exit(2_000, 10), exit(1_000, ExitRecord.REASON_CRASH))
        )
        assertEquals(listOf(2_000L, 3_000L), fresh.map { it.timestampMillis })
        assertEquals(listOf(false, true), fresh.map { it.isUnexpected })
        assertTrue(history.takeNew(listOf(exit(3_000, ExitRecord.REASON_ANR))).isEmpty())

        val names = history.files().map { it.name }
        assertEquals(listOf("exits.txt", "exit-trace-3000.txt"), names)
        assertEquals(2, File(dir, "exits.txt").readLines().size)
    }

    @Test
    fun report_containsInfoAndAllFiles() {
        val a = File(dir, "a.log").apply { writeText("A") }
        val b = File(dir, "crash-1.txt").apply { writeText("B") }
        val zip = File(dir, "out/report.zip")

        DiagnosticReport.write(zip, "info", listOf(a, b, File(dir, "missing.txt")))

        ZipFile(zip).use { file ->
            val entries = file.entries().toList().associate { it.name to file.getInputStream(it).readBytes().decodeToString() }
            assertEquals(mapOf("info.txt" to "info", "a.log" to "A", "crash-1.txt" to "B"), entries)
        }
    }

    @Test
    fun info_hasNoNames() {
        val state = StopwatchUiState(
            stopwatches = listOf(StopwatchItem(name = "Anna Athlete", pastelColorHex = 1L)),
            settings = AppSettings(
                proposedAthleteNames = listOf("Ben Secret"),
                proposedRunNames = listOf("Final Heat"),
                diagnosticLogEnabled = true
            )
        )
        val device = DiagnosticInfo.Device("1.0.0 (42)", "Google", "Pixel", "17", 37)

        val info = DiagnosticInfo.describe(device, state, session = null)

        assertTrue(info.contains("1.0.0 (42)"))
        assertTrue(info.contains("Watches: 1, running 0"))
        assertTrue(info.contains("diagnosticLog=true"))
        listOf("Anna", "Ben", "Final Heat").forEach { assertFalse(info.contains(it), it) }
    }
}
