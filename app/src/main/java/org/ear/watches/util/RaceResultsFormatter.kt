package org.ear.watches.util

import android.content.Context
import org.ear.watches.R
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.LapRecord
import org.ear.watches.data.model.Run
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.util.TimeFormatter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Utility responsible for formatting stopwatch data (laps, runs, elapsed times) into plain text reports.
 * Generates clear, readable output suitable for sharing or reviewing multi-stopwatch race results.
 */
object RaceResultsFormatter {

    private fun getString(context: Context?, resId: Int, vararg args: Any): String? {
        return context?.getString(resId, *args)
    }

    fun formatRaceResults(
        context: Context?,
        stopwatches: List<StopwatchItem>,
        precision: AppPrecision = AppPrecision.HUNDREDTHS,
        nowNanos: Long = 0L,
        subsecondSeparator: String? = null
    ): String {
        if (stopwatches.isEmpty()) {
            return getString(context, R.string.report_no_data)
                ?: "Coach Stopwatch Report\nNo stopwatch data available."
        }
        val separator = subsecondSeparator
            ?: context?.getString(R.string.subsecond_separator)
            ?: "."
        val report = ReportWriter(context, precision, separator, nowNanos)
        report.header(stopwatches.size)
        stopwatches.forEachIndexed { index, watch -> report.watch(index + 1, watch) }
        return report.result()
    }

    /** Builds the text report; each section in its own function. */
    private class ReportWriter(
        private val context: Context?,
        private val precision: AppPrecision,
        private val separator: String,
        private val nowNanos: Long
    ) {
        private val sb = StringBuilder()

        fun result(): String = sb.toString().trimEnd()

        fun header(watchCount: Int) {
            sb.appendLine("========================================")
            sb.appendLine("         ${text(R.string.report_header_banner, "COACH STOPWATCH RESULTS")}        ")
            sb.appendLine("========================================")
            sb.appendLine(text(R.string.report_total_athletes, "Total Athletes/Stopwatches: $watchCount", watchCount))
            sb.appendLine()
        }

        fun watch(number: Int, watch: StopwatchItem) {
            val status = if (watch.isRunning) {
                text(R.string.status_running, "RUNNING")
            } else {
                text(R.string.status_stopped, "STOPPED")
            }
            val total = format(watch.getTotalCumulativeMillis(nowNanos))
            sb.appendLine(text(R.string.report_runner_format, "$number. Runner: ${watch.name}", number, watch.name))
            sb.appendLine("   ${text(R.string.report_status, "Status")}: $status")
            sb.appendLine("   ${text(R.string.label_total_all_runs, "Total (All Runs)")}: $total")

            val runs = watch.effectiveRuns
            if (runs.isEmpty()) {
                noLaps(indent = "   ")
            } else {
                runs.forEach { run(watch, it) }
            }
            sb.appendLine("----------------------------------------")
        }

        private fun run(watch: StopwatchItem, run: Run) {
            val title = run.getDisplayName(text(R.string.label_run, "Run ${run.runIndex}", run.runIndex))
            val startTime = run.startedAtMillis?.let { SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(it)) } ?: "-"
            val durationMillis = if (watch.isTiming(run)) {
                watch.getElapsedMillis(nowNanos)
            } else {
                run.accumulatedMillis
            }
            sb.appendLine("   --- $title ---")
            sb.appendLine("     ${text(R.string.label_start_time, "Start Time")}: $startTime")
            sb.appendLine("     ${text(R.string.label_run_duration, "Run Duration")}: ${format(durationMillis)}")
            if (run.laps.isEmpty()) {
                noLaps(indent = "     ")
            } else {
                laps(run)
            }
        }

        private fun laps(run: Run) {
            val laps = run.laps
            val best = run.bestLap ?: return
            val bestTime = format(best.lapTimeMillis)
            sb.appendLine("     ${text(R.string.report_best_lap_format, "Best Lap: $bestTime (Lap ${best.lapNumber})", bestTime, best.lapNumber)}")
            val breakdown = context?.resources?.getQuantityString(R.plurals.report_lap_breakdown_format, laps.size, laps.size)
                ?: "Lap Breakdown (${laps.size} laps):"
            sb.appendLine("     $breakdown")
            laps.forEach { lap ->
                val lapTime = format(lap.lapTimeMillis)
                val cumulative = format(lap.totalTimeMillis)
                val entry = text(
                    R.string.report_lap_entry_format,
                    "- Lap ${lap.lapNumber}: $lapTime | Cumulative: $cumulative",
                    lap.lapNumber, lapTime, cumulative
                )
                sb.appendLine("       $entry${lapSourceSuffix(context, lap)}")
            }
        }

        private fun noLaps(indent: String) {
            sb.appendLine("$indent${text(R.string.report_best_lap_na, "Best Lap: N/A")}")
            sb.appendLine("$indent${text(R.string.report_laps_none, "Laps: None recorded")}")
        }

        private fun format(millis: Long) = TimeFormatter.formatTime(millis, precision, separator)

        /** The localized text, or [fallback] without a context (tests, previews). */
        private fun text(resId: Int, fallback: String, vararg args: Any): String =
            getString(context, resId, *args) ?: fallback
    }

    fun formatRaceResults(
        stopwatches: List<StopwatchItem>,
        precision: AppPrecision = AppPrecision.HUNDREDTHS,
        nowNanos: Long = 0L,
        subsecondSeparator: String = "."
    ): String = formatRaceResults(null, stopwatches, precision, nowNanos, subsecondSeparator)

    fun formatSingleStopwatchResults(
        context: Context?,
        watch: StopwatchItem,
        precision: AppPrecision = AppPrecision.HUNDREDTHS,
        nowNanos: Long = 0L,
        subsecondSeparator: String? = null
    ): String = formatRaceResults(context, listOf(watch), precision, nowNanos, subsecondSeparator)

    fun formatSingleStopwatchResults(
        watch: StopwatchItem,
        precision: AppPrecision = AppPrecision.HUNDREDTHS,
        nowNanos: Long = 0L,
        subsecondSeparator: String = "."
    ): String = formatSingleStopwatchResults(null, watch, precision, nowNanos, subsecondSeparator)

    /** Shared watches: " station (provisional)" after a lap; empty for local laps. */
    private fun lapSourceSuffix(context: Context?, lap: LapRecord): String {
        val station = lap.sourceStation?.let { " [$it]" }.orEmpty()
        val provisional = if (lap.provisional) " (${getString(context, R.string.label_provisional) ?: "provisional"})" else ""
        return station + provisional
    }

    /**
     * Text for a quoted CSV cell. Names may come from other devices: a leading =, +, -, @ (or tab,
     * carriage return) would make a spreadsheet run it as a formula, so such text gets a leading
     * apostrophe (the usual CSV-injection defense); quotes are doubled.
     */
    internal fun csvText(text: String): String {
        val safe = if (text.firstOrNull() in FORMULA_STARTS) "'$text" else text
        return safe.replace("\"", "\"\"")
    }

    private val FORMULA_STARTS = setOf('=', '+', '-', '@', '\t', '\r')

    fun formatAsCsv(
        stopwatches: List<StopwatchItem>,
        precision: AppPrecision = AppPrecision.HUNDREDTHS
    ): String {
        val sb = StringBuilder()
        // Station columns only for results from shared watches, so other exports stay unchanged.
        val withStations = stopwatches.any { it.hasLapsFromStations }
        val stationHeader = if (withStations) ",\"Station\",\"Provisional\"" else ""
        sb.appendLine("\"Athlete\",\"Run\",\"Lap Number\",\"Lap Time\",\"Total Time\"$stationHeader")

        stopwatches.forEach { watch ->
            val escapedName = csvText(watch.name)
            watch.runs.forEach { run ->
                val runName = csvText(run.getDisplayName("Run ${run.runIndex}"))
                run.laps.forEach { lap ->
                    val formattedLapTime = TimeFormatter.formatTime(lap.lapTimeMillis, precision)
                    val formattedTotalTime = TimeFormatter.formatTime(lap.totalTimeMillis, precision)
                    val stationColumns = if (withStations) {
                        val station = csvText(lap.sourceStation.orEmpty())
                        ",\"$station\",\"${if (lap.provisional) "yes" else ""}\""
                    } else {
                        ""
                    }
                    sb.appendLine("\"$escapedName\",\"$runName\",\"${lap.lapNumber}\",\"$formattedLapTime\",\"$formattedTotalTime\"$stationColumns")
                }
            }
        }

        return sb.toString().trimEnd()
    }

    fun formatSingleAsCsv(
        watch: StopwatchItem,
        precision: AppPrecision = AppPrecision.HUNDREDTHS,
        nowNanos: Long = 0L
    ): String = formatAsCsv(listOf(watch), precision)
}
