package org.ear.watches.data.util

import org.ear.watches.data.model.AppPrecision
import kotlin.math.abs

/**
 * Utility object responsible for formatting millisecond durations into human-readable strings.
 * Handles formatting logic for different precisions (e.g., tenths, hundredths, seconds),
 * and supports both absolute time formatting and delta time formatting.
 *
 * Optimized for high-frequency execution (60+ FPS) without "String.format" overhead to minimize GC pressure.
 */
object TimeFormatter {

    /**
     * Stands for a digit of the result precision that a running time does not show yet, e.g.
     * `05:12.––` with hundredths; one cell wide in the monospaced time font.
     */
    const val PLACEHOLDER = '–'

    /**
     * A time in [precision]; a time that is still [running] at most in tenths and in whole seconds
     * from five minutes on (see [AppPrecision.whileRunning]), the missing digits as [PLACEHOLDER]s
     * so the time keeps its width and shows which precision the result will have.
     */
    fun formatTime(
        millis: Long,
        precision: AppPrecision,
        subsecondSeparator: String = ".",
        running: Boolean = false
    ): String {
        val safeMillis = if (millis < 0) 0L else millis
        if (!running) {
            return formatTimeInternal(safeMillis, precision, subsecondSeparator)
        }
        val shown = precision.whileRunning(safeMillis)
        return formatTimeInternal(safeMillis, shown, subsecondSeparator) +
            placeholders(precision, shown, subsecondSeparator)
    }

    /** The digits of [result] precision that [shown] leaves out, as placeholders. */
    private fun placeholders(result: AppPrecision, shown: AppPrecision, subsecondSeparator: String): String {
        val missing = result.decimalDigits - shown.decimalDigits
        if (missing <= 0) {
            return ""
        }
        val separator = if (shown.decimalDigits == 0) subsecondSeparator else ""
        return separator + PLACEHOLDER.toString().repeat(missing)
    }

    fun formatDeltaTime(
        deltaMillis: Long,
        precision: AppPrecision = AppPrecision.TENTHS,
        subsecondSeparator: String = "."
    ): String {
        return formatTimeInternal(
            millis = abs(deltaMillis),
            precision = precision,
            subsecondSeparator = subsecondSeparator,
            prefix = if (deltaMillis > 0) "+" else if (deltaMillis < 0) "-" else "",
            compact = true,
            unit = "s"
        )
    }

    /**
     * The fraction of a second of [millis] in [precision], with its separator (".3", ".34"; empty
     * for whole seconds); truncated like the times themselves. For clock times such as a run's start.
     */
    fun formatFraction(millis: Long, precision: AppPrecision, subsecondSeparator: String = "."): String {
        val remainderMillis = abs(millis) % 1_000
        return when (precision) {
            AppPrecision.SECONDS -> ""
            AppPrecision.TENTHS -> subsecondSeparator + remainderMillis / 100
            AppPrecision.HUNDREDTHS -> subsecondSeparator + (remainderMillis / 10).toString().padStart(2, '0')
        }
    }

    /** A short time without leading zeros, e.g. "13.25" or "1:02.40" (lap times in a list). */
    fun formatCompactTime(
        millis: Long,
        precision: AppPrecision,
        subsecondSeparator: String = "."
    ): String = formatTimeInternal(millis, precision, subsecondSeparator, compact = true)

    fun formatDeltaTime(
        deltaMillis: Long,
        subsecondSeparator: String
    ): String = formatDeltaTime(deltaMillis, AppPrecision.TENTHS, subsecondSeparator)

    internal fun formatTimeInternal(
        millis: Long,
        precision: AppPrecision,
        subsecondSeparator: String,
        prefix: String = "",
        compact: Boolean = false,
        unit: String = ""
    ): String {
        val safeMillis = abs(millis)

        val hours = safeMillis / 3_600_000
        val minutes = (safeMillis % 3_600_000) / 60_000
        val seconds = (safeMillis % 60_000) / 1_000
        val remainderMillis = safeMillis % 1_000

        val sb = StringBuilder(16)
        if (prefix.isNotEmpty()) {
            sb.append(prefix)
        }

        if (compact) {
            if (hours > 0) {
                appendDigits(sb, hours)
                sb.append(':')
                appendTwoDigits(sb, minutes)
                sb.append(':')
                appendTwoDigits(sb, seconds)
            } else if (minutes > 0) {
                appendDigits(sb, minutes)
                sb.append(':')
                appendTwoDigits(sb, seconds)
            } else {
                appendDigits(sb, seconds)
            }
        } else {
            if (hours > 0) {
                appendTwoDigits(sb, hours)
                sb.append(':')
                appendTwoDigits(sb, minutes)
                sb.append(':')
                appendTwoDigits(sb, seconds)
            } else {
                appendTwoDigits(sb, minutes)
                sb.append(':')
                appendTwoDigits(sb, seconds)
            }
        }

        when (precision) {
            AppPrecision.TENTHS -> {
                val tenths = remainderMillis / 100
                sb.append(subsecondSeparator)
                sb.append(tenths)
            }
            AppPrecision.HUNDREDTHS -> {
                val hundredths = remainderMillis / 10
                sb.append(subsecondSeparator)
                appendTwoDigits(sb, hundredths)
            }
            AppPrecision.SECONDS -> {}
        }

        sb.append(unit)

        return sb.toString()
    }

    private fun appendTwoDigits(sb: StringBuilder, number: Long) {
        val n = (number % 100).toInt()
        sb.append((n / 10 + '0'.code).toChar())
        sb.append((n % 10 + '0'.code).toChar())
    }

    private fun appendDigits(sb: StringBuilder, number: Long) {
        if (number < 10) {
            sb.append((number.toInt() + '0'.code).toChar())
        } else {
            sb.append(number.toString())
        }
    }
}
