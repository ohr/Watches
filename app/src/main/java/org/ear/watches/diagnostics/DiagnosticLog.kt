package org.ear.watches.diagnostics

import org.ear.watches.util.bestEffort
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Opt-in diagnostic log for testers: lines go to two rotating files in [dir] (the current one and
 * the previous one, each up to [maxFileBytes]), written on a background thread so callers never
 * wait for the disk. While [enabled] is false nothing is written.
 *
 * Each line carries the wall-clock time and [monotonicMillis] (time since boot), because the
 * session code reasons in monotonic time.
 */
class DiagnosticLog(
    private val dir: File,
    private val maxFileBytes: Long = 1_000_000,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val monotonicMillis: () -> Long = { 0L },
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "diagnostic-log").apply { isDaemon = true }
    }
) {
    enum class Level(val letter: Char) { DEBUG('D'), INFO('I'), WARN('W'), ERROR('E') }

    @Volatile var enabled: Boolean = false

    private val current = File(dir, "diagnostic-0.log")
    private val previous = File(dir, "diagnostic-1.log")
    private val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.ROOT)

    fun log(level: Level, tag: String, message: String, error: Throwable? = null) {
        if (!enabled) return
        // Formatted here, so the time is when it happened, not when the writer gets to it.
        val line = format(level, tag, message, error)
        executor.execute { append(line) }
    }

    /** Waits (up to [timeoutMillis]) until everything logged so far is on disk. */
    fun flush(timeoutMillis: Long = 1_000) {
        // A timeout only means the disk is slow: go on without waiting longer.
        bestEffort { executor.submit {}.get(timeoutMillis, TimeUnit.MILLISECONDS) }
    }

    /** The log files, oldest first. */
    fun files(): List<File> = listOf(previous, current).filter { it.exists() }

    /** Deletes the log files (after everything pending was written). */
    fun clear() {
        flush()
        files().forEach { it.delete() }
    }

    private fun format(level: Level, tag: String, message: String, error: Throwable?): String = buildString {
        synchronized(timeFormat) { append(timeFormat.format(Date(wallClock()))) }
        append(" +").append(formatMonotonic(monotonicMillis()))
        append(' ').append('[').append(Thread.currentThread().name).append(']')
        append(' ').append(level.letter).append('/').append(tag).append(": ").append(message)
        if (error != null) {
            append('\n').append(error.stackTraceToString().trimEnd())
        }
        append('\n')
    }

    private fun append(line: String) {
        try {
            dir.mkdirs()
            val bytes = line.toByteArray()
            if (current.exists() && current.length() + bytes.size > maxFileBytes) {
                previous.delete()
                current.renameTo(previous)
            }
            FileOutputStream(current, true).use { it.write(bytes) }
        } catch (_: Exception) {
            // Diagnostics must never break the app; a full disk just loses lines.
        }
    }

    private companion object {
        /** Seconds since boot with milliseconds, e.g. "12345.678". */
        fun formatMonotonic(millis: Long): String = "%d.%03d".format(Locale.ROOT, millis / 1000, millis % 1000)
    }
}
