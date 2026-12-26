package org.ear.watches.diagnostics

import java.io.File
import java.util.Date

/**
 * Why the app's process ended earlier, as reported by Android on the next start
 * (`ApplicationExitInfo`, API 30+), reduced to what a report needs.
 *
 * @property reason One of `ApplicationExitInfo.REASON_*`.
 * @property trace ANR traces or a native tombstone summary, if Android kept one.
 */
data class ExitRecord(
    val timestampMillis: Long,
    val reason: Int,
    val reasonName: String,
    val description: String?,
    val importance: Int,
    val trace: String? = null
) {
    /** A crash or a freeze (not the user, the system cleaning up, or an update). */
    val isUnexpected: Boolean get() = reason in UNEXPECTED_REASONS

    companion object {
        // Values of ApplicationExitInfo.REASON_*, so this stays testable on the JVM.
        const val REASON_CRASH = 4
        const val REASON_CRASH_NATIVE = 5
        const val REASON_ANR = 6
        const val REASON_INITIALIZATION_FAILURE = 7
        private val UNEXPECTED_REASONS = setOf(REASON_CRASH, REASON_CRASH_NATIVE, REASON_ANR, REASON_INITIALIZATION_FAILURE)
    }
}

/**
 * Keeps track of process exits already seen (in [dir]) and stores new ones for the report:
 * one line each in `exits.txt` (the last [keepLines]), traces in their own files (the newest
 * [keepTraces], each at most [maxTraceChars]).
 */
class ExitHistory(
    private val dir: File,
    private val keepLines: Int = 50,
    private val keepTraces: Int = 3,
    private val maxTraceChars: Int = 256 * 1024
) {
    private val seenFile = File(dir, "last-seen-exit")
    private val linesFile = File(dir, "exits.txt")

    /**
     * Stores the [records] (newest first, as Android lists them) that were not seen before and
     * returns them. The very first call only remembers the newest one: exits from before this
     * feature existed are not reported.
     */
    fun takeNew(records: List<ExitRecord>): List<ExitRecord> {
        dir.mkdirs()
        val lastSeen = seenFile.takeIf { it.exists() }?.readText()?.trim()?.toLongOrNull()
        val newest = records.maxOfOrNull { it.timestampMillis }
        if (newest != null) {
            seenFile.writeText(newest.toString())
        }
        if (lastSeen == null) return emptyList()
        val fresh = records.filter { it.timestampMillis > lastSeen }.sortedBy { it.timestampMillis }
        if (fresh.isEmpty()) return fresh
        val lines = linesFile.takeIf { it.exists() }?.readLines().orEmpty() + fresh.map(::describe)
        linesFile.writeText(lines.takeLast(keepLines).joinToString("\n", postfix = "\n"))
        for (record in fresh) {
            val trace = record.trace ?: continue
            File(dir, "exit-trace-${record.timestampMillis}.txt").writeText(trace.take(maxTraceChars))
        }
        traceFiles().dropLast(keepTraces).forEach { it.delete() }
        return fresh
    }

    /** Files for the report, oldest first. */
    fun files(): List<File> = listOf(linesFile).filter { it.exists() } + traceFiles()

    fun clear() = files().forEach { it.delete() }

    private fun traceFiles(): List<File> =
        dir.listFiles { file -> file.name.startsWith("exit-trace-") }.orEmpty().sortedBy { it.name }

    companion object {
        fun describe(record: ExitRecord): String =
            "${Date(record.timestampMillis)} ${record.reasonName} importance=${record.importance}" +
                (record.description?.let { " – $it" } ?: "")
    }
}
