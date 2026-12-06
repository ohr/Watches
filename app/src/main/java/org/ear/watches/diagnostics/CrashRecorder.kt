package org.ear.watches.diagnostics

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes the stack trace of an uncaught exception to [dir] before the app dies, always (also
 * while the diagnostic log is off: a crash report contains no personal data), and to the
 * diagnostic log if that is on. Keeps the newest [keep] crash files.
 */
class CrashRecorder(
    private val dir: File,
    private val log: DiagnosticLog?,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val keep: Int = 5
) {
    /** Installs itself in front of the existing handler, which still runs afterwards. */
    fun install() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            record(thread, error)
            previous?.uncaughtException(thread, error)
        }
    }

    fun record(thread: Thread, error: Throwable) {
        try {
            dir.mkdirs()
            val now = wallClock()
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(Date(now))
            File(dir, "crash-$stamp.txt").writeText(
                "Time: ${Date(now)}\nThread: ${thread.name}\n\n${error.stackTraceToString()}"
            )
            files().dropLast(keep).forEach { it.delete() }
        } catch (_: Exception) {
            // Nothing more we can do while crashing.
        }
        log?.log(DiagnosticLog.Level.ERROR, "Crash", "Uncaught exception in ${thread.name}", error)
        log?.flush()
    }

    /** Crash files, oldest first. */
    fun files(): List<File> =
        dir.listFiles { file -> file.name.startsWith("crash-") }.orEmpty().sortedBy { it.name }

    fun clear() = files().forEach { it.delete() }
}
