package org.ear.watches.data.model

import androidx.compose.runtime.Stable
import kotlinx.serialization.Serializable
import java.util.UUID
import kotlin.time.Duration

/**
 * Represents a single stopwatch instance containing its core configuration, current state,
 * and a history of all [Run]s. Provides utility properties and methods for calculating
 * elapsed time and laps across runs.
 */
@Stable
@Serializable
data class StopwatchItem(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val pastelColorHex: Long,
    val isRunning: Boolean = false,
    val runs: List<Run> = emptyList()
) {
    /**
     * Retrieves the current or latest active [Run], or `null` if no runs exist.
     */
    val activeRun: Run?
        get() = runs.lastOrNull()

    /**
     * Returns the list of [LapRecord]s recorded in the active run.
     */
    val currentRunLaps: List<LapRecord>
        get() = activeRun?.laps ?: emptyList()

    /** The last lap of the active run, if any. */
    val lastLap: LapRecord?
        get() = currentRunLaps.lastOrNull()

    /** The runs in which anything happened, as shown in results and details. */
    val effectiveRuns: List<Run>
        get() = runs.filter { it.hasData }

    /** The last [count] laps of the active run, newest first. */
    fun recentLaps(count: Int): List<LapRecord> = currentRunLaps.takeLast(count).asReversed()

    /** The lap in progress in the active run (one more than the laps taken so far). */
    val currentLapNumber: Int
        get() = currentRunLaps.size + 1

    /** The title names the current run: there were earlier runs, or the run has a name. */
    val namesCurrentRunInTitle: Boolean
        get() = effectiveRuns.size > 1 || activeRun?.name != null

    /** Some run has recorded time or laps (something to share). */
    val hasRunData: Boolean
        get() = runs.any { it.hasRecordedTime }

    /** Runs can be deleted only while the watch is stopped. */
    val canDeleteRuns: Boolean
        get() = !isRunning && runs.isNotEmpty()

    /** This watch with all its texts (name, runs) passed through [transform]. */
    fun withTexts(transform: (String) -> String): StopwatchItem =
        copy(name = transform(name), runs = runs.map { it.withTexts(transform) })

    /** [run] is the latest run (the one a running watch adds time to). */
    fun isLatestRun(run: Run): Boolean = run.runIndex == effectiveRuns.size

    /** [run] is being timed right now. */
    fun isTiming(run: Run): Boolean = isRunning && run.isRunning

    /** [run] is the latest run and being timed right now (its duration changes). */
    fun isLiveRun(run: Run): Boolean = isTiming(run) && isLatestRun(run)

    /** Some lap was taken by a station of shared watches. */
    val hasLapsFromStations: Boolean
        get() = runs.any { run -> run.laps.any { it.hasStation } }

    /** Running, or stopped with time in the current run (not after a reset). */
    val hasTimeInCurrentRun: Boolean
        get() = isRunning || getElapsedNanos() > 0

    /**
     * Returns all [LapRecord]s recorded across all runs in chronological order.
     */
    val allLaps: List<LapRecord>
        get() = runs.flatMap { it.laps }

    /**
     * Returns the wall-clock start timestamp in milliseconds of the first run, or 0 if no runs exist.
     */
    val initialStartTimeMillis: Long
        get() = runs.firstOrNull()?.startTimeMillis ?: 0L

    /**
     * Returns the total cumulative duration in milliseconds across all completed and active runs.
     */
    val totalCumulativeMillis: Long
        get() = getTotalCumulativeMillis(0L)

    /**
     * Calculates the total cumulative duration in nanoseconds across all completed runs and the currently active run.
     *
     * @param nowNanos The current System.nanoTime() baseline used to compute active run elapsed duration.
     * @return Total duration in nanoseconds across all runs.
     */
    fun getTotalCumulativeNanos(nowNanos: Long = 0L): Long {
        val completedSum = runs.asSequence().filter { it.isFinished }.sumOf { it.accumulatedNanos }
        val active = activeRun
        val activeElapsed = if (isRunning && (active != null) && active.isRunning) {
            (nowNanos - active.startTimeNanos).coerceAtLeast(0L)
        } else {
            0L
        }
        return completedSum + activeElapsed
    }

    /**
     * Calculates the total cumulative duration in milliseconds across all completed runs and the currently active run.
     *
     * @param nowNanos The current System.nanoTime() baseline used to compute active run elapsed duration.
     * @return Total duration in milliseconds across all runs.
     */
    fun getTotalCumulativeMillis(nowNanos: Long = 0L): Long =
        getTotalCumulativeNanos(nowNanos) / 1_000_000L

    /**
     * Calculates the elapsed duration in nanoseconds for the active run.
     *
     * @param nowNanos The current System.nanoTime() baseline used if the active run is currently running.
     * @return Elapsed duration in nanoseconds for the active run.
     */
    fun getElapsedNanos(nowNanos: Long = 0L): Long {
        val currentRun = activeRun ?: return 0L
        return if (isRunning) {
            if (currentRun.isRunning) {
                (nowNanos - currentRun.startTimeNanos).coerceAtLeast(0L)
            } else {
                currentRun.accumulatedNanos
            }
        } else {
            if (currentRun.isFinished) {
                currentRun.accumulatedNanos
            } else {
                0L
            }
        }
    }

    /**
     * Calculates the elapsed duration in milliseconds for the active run.
     *
     * @param nowNanos The current System.nanoTime() baseline used if the active run is currently running.
     * @return Elapsed duration in milliseconds for the active run.
     */
    fun getElapsedMillis(nowNanos: Long = 0L): Long =
        getElapsedNanos(nowNanos) / 1_000_000L

    /** The time of the active run since its last lap (the whole run before the first lap). */
    fun getMillisSinceLastLap(nowNanos: Long = 0L): Long {
        val lastLapTotal = lastLap?.totalTimeMillis ?: 0L
        return (getElapsedMillis(nowNanos) - lastLapTotal).coerceAtLeast(0L)
    }

    /** The lap just taken, for [hold] after it (see [LapHold]); null if the running times show. */
    fun heldLap(nowNanos: Long, hold: Duration): LapRecord? =
        lastLap?.takeIf { isRunning && getMillisSinceLastLap(nowNanos) < hold.inWholeMilliseconds }

    /**
     * Calculates the predictive timestamp (in nanoseconds) for the next lap completion based on average lap duration.
     *
     * The algorithm computes the average duration of existing laps in the current run and adds it to the last lap's
     * total elapsed time. Returns 0 if no laps have been recorded in the current run.
     *
     * @return Expected total run duration in nanoseconds when the next lap is expected to complete.
     */
    fun calculateExpectedNextLapTime(): Long {
        if (currentRunLaps.isEmpty()) return 0L
        val lastTotalTime = currentRunLaps.last().totalTimeNanos
        val lapCount = currentRunLaps.size
        return lastTotalTime + (lastTotalTime / lapCount)
    }

    /**
     * Predicts the absolute monotonic timestamp (in nanoseconds, same clock as [Run.startTimeNanos])
     * at which the next lap of the active run is expected to complete.
     *
     * Unlike [calculateExpectedNextLapTime], which is relative to the start of each watch's own run, this
     * value is comparable across watches that were started at different times (staggered starts).
     *
     * @return The expected absolute completion timestamp, or `null` if the active run has no laps yet.
     */
    fun calculateExpectedNextLapAtNanos(): Long? {
        val run = activeRun ?: return null
        if (run.laps.isEmpty()) return null
        return run.startTimeNanos + calculateExpectedNextLapTime()
    }

    /**
     * Performs an immutable state transition when starting or resuming timing.
     *
     * - No run yet: creates run 1.
     * - Last run stopped ([Run.isFinished]): resumes it, so time and laps continue where they
     *   stopped. Its start is shifted forward by the paused interval, which keeps elapsed and lap totals
     *   (both measured from [Run.startTimeNanos]) free of the pause. A new run only begins after
     *   [reset].
     * - Last run prepared by [reset] (unstarted): starts it.
     *
     * Sets [isRunning] to `true`. Optionally assigns a custom session [runName].
     *
     * @param nowNanos Current system monotonic timestamp in nanoseconds (System.nanoTime()).
     * @param nowMillis Current wall-clock timestamp in milliseconds (System.currentTimeMillis()).
     * @param runName Optional title to assign to the newly created or activated [Run].
     * @param station Shared sessions: station that started the run (see [Run.startedBy]).
     * @return A new [StopwatchItem] instance with updated running state and runs.
     */
    fun start(nowNanos: Long, nowMillis: Long, runName: String? = null, station: String? = null): StopwatchItem {
        if (isRunning) return this
        val newRuns = if (runs.isEmpty()) {
            listOf(
                Run(
                    runIndex = 1,
                    startTimeNanos = nowNanos.nonZero(),
                    startTimeMillis = nowMillis,
                    name = runName,
                    startedBy = station
                )
            )
        } else {
            val lastRun = runs.last()
            if (lastRun.isFinished) {
                val resumedRun = lastRun.copy(
                    // Must not be 0: a start time of 0 marks an unstarted run.
                    startTimeNanos = (nowNanos - lastRun.accumulatedNanos).nonZero(),
                    endTimeNanos = 0L,
                    name = runName ?: lastRun.name,
                    stoppedBy = null
                )
                runs.dropLast(1) + resumedRun
            } else {
                val updatedLastRun = lastRun.copy(
                    startTimeNanos = nowNanos.nonZero(),
                    startTimeMillis = if (lastRun.startTimeMillis == 0L)
                        nowMillis else lastRun.startTimeMillis,
                    name = runName ?: lastRun.name,
                    startedBy = station
                )
                runs.dropLast(1) + updatedLastRun
            }
        }
        return copy(
            isRunning = true,
            runs = newRuns
        )
    }

    /**
     * Updates the custom session name of the currently active [Run] (if one exists).
     *
     * @param newName The new session name to assign.
     * @return A new [StopwatchItem] instance with the updated active session name.
     */
    fun updateActiveRunName(newName: String): StopwatchItem {
        val active = activeRun ?: return this
        val updatedRun = active.copy(name = newName)
        val newRuns = runs.dropLast(1) + updatedRun
        return copy(runs = newRuns)
    }

    /**
     * Updates the custom session name of a specific [Run] identified by its [runIndex].
     *
     * @param runIndex The 1-based index of the run to update.
     * @param newName The new session name to assign.
     * @return A new [StopwatchItem] instance with the updated session name.
     */
    fun updateRunName(runIndex: Int, newName: String): StopwatchItem {
        val newRuns = runs.map { session ->
            if (session.runIndex == runIndex) {
                session.copy(name = newName)
            } else {
                session
            }
        }
        return copy(runs = newRuns)
    }

    /**
     * Performs an immutable state transition when pausing or stopping timing.
     *
     * Finalizes the current active run by calculating its accumulated duration and setting its end time.
     * Sets [isRunning] to `false`.
     *
     * @param nowNanos Current system monotonic timestamp in nanoseconds (System.nanoTime()).
     * @param station Shared sessions: station that stopped the run (see [Run.stoppedBy]).
     * @return A new [StopwatchItem] instance with paused state and completed run.
     */
    fun pause(nowNanos: Long, station: String? = null): StopwatchItem {
        if (!isRunning) return this
        val newRuns = if (runs.isNotEmpty()) {
            val activeRun = runs.last()
            val runDuration = (nowNanos - activeRun.startTimeNanos).coerceAtLeast(0L)
            val completedRun = activeRun.copy(
                // Must not be 0: an end time of 0 marks a run that is not finished.
                endTimeNanos = nowNanos.nonZero(),
                accumulatedNanos = runDuration,
                stoppedBy = station
            )
            runs.dropLast(1) + completedRun
        } else {
            emptyList()
        }
        return copy(
            isRunning = false,
            runs = newRuns
        )
    }

    /**
     * Performs an immutable state transition when recording a lap split with delta comparison against previous laps.
     *
     * Calculates the current lap time, cumulative total time, and delta comparison against the previous lap,
     * adding the resulting [LapRecord] to the current active run.
     *
     * @param nowNanos Current system monotonic timestamp in nanoseconds (System.nanoTime()).
     * @param sourceDeviceId Shared sessions: device that took the lap (see [LapRecord.sourceDeviceId]).
     * @param sourceStation Shared sessions: its station name (see [LapRecord.sourceStation]).
     * @param provisional Shared sessions: the time is not confirmed by clock sync yet.
     * @return A new [StopwatchItem] instance containing the newly recorded lap.
     */
    fun lap(
        nowNanos: Long,
        sourceDeviceId: String? = null,
        sourceStation: String? = null,
        provisional: Boolean = false
    ): StopwatchItem {
        // A running watch always has an active run (created by start()).
        val currentRun = activeRun?.takeIf { isRunning } ?: return this
        val currentRunTime = (nowNanos - currentRun.startTimeNanos).coerceAtLeast(0L)
        val lastLap = currentRun.laps.lastOrNull()
        val lastTotalTime = lastLap?.totalTimeNanos ?: 0L
        val lapTime = currentRunTime - lastTotalTime
        val lapDeltaNanos = lastLap?.let { lapTime - it.lapTimeNanos }
        val newLap = LapRecord(
            lapNumber = currentRun.laps.size + 1,
            lapTimeNanos = lapTime,
            totalTimeNanos = currentRunTime,
            lapDeltaNanos = lapDeltaNanos,
            sourceDeviceId = sourceDeviceId,
            sourceStation = sourceStation,
            provisional = provisional
        )
        val updatedLaps = currentRun.laps + newLap
        val updatedRun = currentRun.copy(laps = updatedLaps)
        return copy(runs = runs.dropLast(1) + updatedRun)
    }

    /**
     * Performs short reset behavior by resetting current active time to 0 and preparing a new run while preserving history.
     *
     * Finalizes any currently running session, resets current active timing to zero, and prepares a new
     * unstarted [Run] while preserving historical runs and laps. Sets [isRunning] to `false`.
     *
     * @param nowNanos Current system monotonic timestamp in nanoseconds (System.nanoTime()).
     * @return A new [StopwatchItem] instance with current active time reset and history preserved.
     */
    fun reset(nowNanos: Long): StopwatchItem {
        val finalizedRuns = if (runs.isNotEmpty()) {
            val lastRun = runs.last()
            if (lastRun.isRunning) {
                val duration = (nowNanos - lastRun.startTimeNanos).coerceAtLeast(0L)
                runs.dropLast(1) + lastRun.copy(
                    endTimeNanos = nowNanos.nonZero(),
                    accumulatedNanos = duration
                )
            } else {
                runs
            }
        } else {
            emptyList()
        }

        val preparedRuns = if (finalizedRuns.isNotEmpty() &&
            !finalizedRuns.last().isStarted &&
            !finalizedRuns.last().isFinished
        ) {
            finalizedRuns
        } else {
            finalizedRuns + Run(
                runIndex = finalizedRuns.size + 1,
                startTimeNanos = 0L,
                endTimeNanos = 0L,
                accumulatedNanos = 0L,
                startTimeMillis = 0L,
                laps = emptyList()
            )
        }

        return copy(
            isRunning = false,
            runs = preparedRuns
        )
    }

    /**
     * A lap taken at [timeNanos] that may arrive late (from a Wear OS remote): it goes into the run
     * that was timed then, even if that has been stopped or reset since. Without such a run nothing
     * changes. Limit: if the run was stopped and resumed after [timeNanos], the pause is missing
     * from the lap's time, because a resumed run only keeps its shifted start.
     */
    fun lapAt(timeNanos: Long): StopwatchItem {
        val index = runs.indexOfLast { it.covers(timeNanos) }
        if (index < 0) {
            return this
        }
        return copy(runs = runs.mapIndexed { i, run -> if (i == index) run.withLapAt(timeNanos) else run })
    }

    /**
     * Started (or resumed) at [timeNanos], which may be in the past. Outdated, so nothing changes,
     * if a run has ended since. Run ends after [nowNanos] do not count: they are from before a
     * reboot, when the clock started again.
     */
    fun startAt(timeNanos: Long, timeMillis: Long, nowNanos: Long): StopwatchItem {
        val endedSince = runs.any { it.isFinished && it.endTimeNanos > timeNanos && it.endTimeNanos <= nowNanos }
        if (endedSince) {
            return this
        }
        return start(timeNanos, timeMillis)
    }

    /**
     * Stopped at [timeNanos], which may be in the past, but never before the last lap. A stop from
     * before the start of the current run was meant for an earlier one: nothing changes.
     */
    fun pauseAt(timeNanos: Long): StopwatchItem {
        val run = activeRun ?: return this
        if (timeNanos < run.startTimeNanos) {
            return this
        }
        val lastLapAt = run.startTimeNanos + (lastLap?.totalTimeNanos ?: 0L)
        return pause(maxOf(timeNanos, lastLapAt))
    }

    /** This watch with all absolute run times moved by [deltaNanos] (see [Run.shiftedBy]). */
    fun shiftedBy(deltaNanos: Long): StopwatchItem =
        if (deltaNanos == 0L) this else copy(runs = runs.map { it.shiftedBy(deltaNanos) })

    /**
     * This watch stopped after a device reboot, when its monotonic timestamps are no longer
     * meaningful. The duration of the active run is estimated from wall-clock time
     * ([Run.startTimeMillis]), never shorter than the last recorded lap.
     *
     * @param nowMillis Current wall-clock time in milliseconds.
     */
    fun stoppedAfterReboot(nowMillis: Long): StopwatchItem {
        val run = activeRun
        if (!isRunning || run == null || !run.isRunning) {
            return copy(isRunning = false)
        }
        val wallClockNanos = if (run.startTimeMillis > 0L) {
            (nowMillis - run.startTimeMillis).coerceAtLeast(0L) * 1_000_000L
        } else {
            0L
        }
        val minimumNanos = run.laps.lastOrNull()?.totalTimeNanos ?: 0L
        val duration = maxOf(wallClockNanos, minimumNanos)
        val stoppedRun = run.copy(
            // Any positive end marks the run as finished; old-boot nanos are only kept for consistency.
            endTimeNanos = (run.startTimeNanos + duration).coerceAtLeast(1L),
            accumulatedNanos = duration
        )
        return copy(isRunning = false, runs = runs.dropLast(1) + stoppedRun)
    }

    /**
     * Performs full reset behavior by clearing all runs and laps completely.
     *
     * @return A new [StopwatchItem] instance with all history and state cleared.
     */
    fun resetFull(): StopwatchItem {
        return copy(
            isRunning = false,
            runs = emptyList()
        )
    }

    /** A copy for importing from a backup: a new identity, and not running. */
    fun asImported(): StopwatchItem = copy(id = UUID.randomUUID().toString(), isRunning = false)

    companion object {
        /** The default color of the watch at [position] in the list (the colors repeat). */
        fun defaultColor(position: Int): Long = DEFAULT_PASTEL_COLORS[position % DEFAULT_PASTEL_COLORS.size]

        /** A new watch named [name], with the default color for [position]. */
        fun newAt(position: Int, name: String): StopwatchItem =
            StopwatchItem(name = name, pastelColorHex = defaultColor(position))

        /**
         * Run times of exactly 0 mean "not set" (see [Run.isStarted]); a real timestamp that happens
         * to be 0 (possible on another device's clock in shared sessions) is stored as 1 nanosecond.
         */
        private fun Long.nonZero(): Long = if (this == 0L) 1L else this

        val DEFAULT_PASTEL_COLORS = listOf(
            0xFFEF9A9AL, // Pastel Red
            0xFF90CAF9L, // Pastel Blue
            0xFFA5D6A7L, // Pastel Green
            0xFFFFE082L, // Pastel Amber
            0xFFCE93D8L, // Pastel Purple
            0xFF80CBC4L, // Pastel Teal
            0xFFFFAB91L, // Pastel Orange
            0xFFF48FB1L, // Pastel Pink
            0xFFB0BEC5L, // Pastel Blue Grey
            0xFFB39DDBL  // Pastel Deep Purple
        )

        /**
         * Calculates focus selection based on running status, lap history, and predictive next-lap completion algorithms.
         *
         * Prioritizes currently running stopwatches, favoring those with zero recorded laps.
         * For watches with laps recorded, selects the watch whose next lap is expected to complete soonest
         * (absolute time, see [calculateExpectedNextLapAtNanos]).
         *
         * @param stopwatches List of stopwatches to evaluate.
         * @param currentFocusedId Currently focused stopwatch ID, if any.
         * @return The ID of the stopwatch that should gain focus, or `null` if the list is empty.
         */
        fun calculateNextFocusedWatchId(
            stopwatches: List<StopwatchItem>,
            currentFocusedId: String? = null
        ): String? {
            if (stopwatches.isEmpty()) return null

            val runningWatches = stopwatches.filter { it.isRunning }
            val candidates = runningWatches.ifEmpty { stopwatches }

            val zeroLapCandidates = candidates.filter { it.currentRunLaps.isEmpty() }
            if (zeroLapCandidates.isNotEmpty()) {
                return if ((currentFocusedId != null) && zeroLapCandidates.any { it.id == currentFocusedId }) {
                    currentFocusedId
                } else {
                    zeroLapCandidates.first().id
                }
            }

            val bestWatch = candidates.minByOrNull { watch ->
                watch.calculateExpectedNextLapAtNanos() ?: Long.MAX_VALUE
            }

            return bestWatch?.id ?: currentFocusedId ?: stopwatches.firstOrNull()?.id
        }

        /**
         * Resolves the running watch that a single "lap"/"stop" control (volume keys, notification
         * actions) should act on: the focused watch if it is running, otherwise the running watch
         * predicted to lap next, otherwise the first running watch.
         *
         * @return The target watch ID, or `null` if no watch is running.
         */
        fun resolveTargetWatchId(
            stopwatches: List<StopwatchItem>,
            focusedId: String?
        ): String? {
            fun String.ifRunning() = takeIf { id -> stopwatches.any { it.id == id && it.isRunning } }
            return focusedId?.ifRunning()
                ?: calculateNextFocusedWatchId(stopwatches, focusedId)?.ifRunning()
                ?: stopwatches.firstOrNull { it.isRunning }?.id
        }

        /**
         * Auto-sorts a list of stopwatches based on the specified [AppAutoSortOption].
         *
         * - [AppAutoSortOption.NONE]: Returns the list as-is without reordering.
         * - [AppAutoSortOption.BY_FASTEST_LAP]: Stopwatches with zero recorded laps in their current run are placed first (expected time 0), followed by stopwatches sorted in ascending order of their predicted next-lap completion times.
         * - [AppAutoSortOption.BY_NAME]: Stopwatches are sorted alphabetically by [name] using [String.CASE_INSENSITIVE_ORDER].
         *
         * @param stopwatches List of stopwatches to sort.
         * @param autoSortOption Sorting algorithm option to apply. Defaults to [AppAutoSortOption.BY_FASTEST_LAP].
         * @return A sorted list of [StopwatchItem] instances.
         */
        fun sortStopwatches(
            stopwatches: List<StopwatchItem>,
            autoSortOption: AppAutoSortOption = AppAutoSortOption.BY_FASTEST_LAP
        ): List<StopwatchItem> = autoSortOption.sort(stopwatches)

        /**
         * The display order: watches that are not minimized, sorted by [autoSortOption], then the
         * minimized ones in their current order (sorting ignores them).
         */
        fun arrangeStopwatches(
            stopwatches: List<StopwatchItem>,
            autoSortOption: AppAutoSortOption,
            minimizedIds: Set<String>
        ): List<StopwatchItem> {
            if (minimizedIds.isEmpty()) return sortStopwatches(stopwatches, autoSortOption)
            val [minimized, visible] = stopwatches.partition { it.id in minimizedIds }
            return sortStopwatches(visible, autoSortOption) + minimized
        }
    }
}
