package org.ear.watches.data.model

import androidx.compose.runtime.Stable
import kotlinx.serialization.Serializable

/**
 * Represents a continuous recording period (run) of a stopwatch, starting when the stopwatch is resumed/started
 * and ending when it is paused or stopped. Holds all [LapRecord]s recorded during this period.
 *
 * ### Dual-Clock Architecture
 * [Run] uses two distinct clock sources to fulfill different requirements:
 * - **Monotonic Clock ([startTimeNanos], [endTimeNanos])**: Sourced from high-precision monotonic timers
 *   (e.g., `SystemClock.elapsedRealtimeNanos()`). Used for all duration calculations, lap timing, and
 *   active ticking logic. Monotonic clocks guarantee continuous upward time progression unaffected by system
 *   clock changes, NTP sync, daylight saving adjustments, or timezone shifts.
 * - **Calendar Clock ([startTimeMillis])**: Sourced from wall-clock time (e.g., `System.currentTimeMillis()`).
 *   Recorded when a run begins, used purely for user-facing time-of-day displays and report headers
 *   (e.g., displaying "Start Time: 14:30:15").
 *
 * @property runIndex 1-based sequential identifier for this run within the owning stopwatch.
 * @property startTimeNanos Monotonic start timestamp in nanoseconds, or 0L if unstarted.
 * @property endTimeNanos Monotonic end timestamp in nanoseconds, or 0L if currently active or unstarted.
 * @property accumulatedNanos Total duration accumulated in nanoseconds during this run.
 * @property startTimeMillis Wall-clock start timestamp in milliseconds for time-of-day display.
 * @property laps Recorded lap splits belonging to this run.
 * @property name Optional custom title/label assigned to this run.
 * @property startedBy Shared sessions: station (device/role) that started this run; `null` locally.
 * @property stoppedBy Shared sessions: station that stopped this run; `null` locally or while running.
 *
 * In a shared session, times are converted to this device's clock and may be negative (a run
 * started before this device booted). Only exactly 0 means "not set".
 */
@Stable
@Serializable
data class Run(
    val runIndex: Int,
    val startTimeNanos: Long = 0L,
    val endTimeNanos: Long = 0L,
    val accumulatedNanos: Long = 0L,
    val startTimeMillis: Long = 0L,
    val laps: List<LapRecord> = emptyList(),
    val name: String? = null,
    val startedBy: String? = null,
    val stoppedBy: String? = null
) {
    val accumulatedMillis: Long get() = accumulatedNanos / 1_000_000L

    /**
     * Returns the custom session name if non-blank, otherwise returns the provided [fallback] string.
     */
    fun getDisplayName(fallback: String): String = name?.takeIf { it.isNotBlank() } ?: fallback

    /**
     * `true` if this run has not been started yet ([startTimeNanos] is 0L).
     */
    val isUnstarted: Boolean get() = startTimeNanos == 0L

    /**
     * `true` if this run has been started ([startTimeNanos] != 0L).
     */
    val isStarted: Boolean get() = startTimeNanos != 0L

    /**
     * `true` if this run is actively running ([startTimeNanos] != 0L and [endTimeNanos] is 0L).
     */
    val isRunning: Boolean get() = (startTimeNanos != 0L) && (endTimeNanos == 0L)

    /**
     * `true` if this run has completed ([endTimeNanos] != 0L).
     */
    val isFinished: Boolean get() = endTimeNanos != 0L

    /** Anything happened in this run (started, time or laps); empty runs are left out of results. */
    val hasData: Boolean get() = isStarted || isFinished || accumulatedNanos > 0L || laps.isNotEmpty()

    /** The fastest lap, or null without laps. */
    val bestLap: LapRecord? get() = laps.minByOrNull { it.lapTimeMillis }

    /** This run with all its texts (name, stations, laps) passed through [transform]. */
    fun withTexts(transform: (String) -> String): Run = copy(
        name = name?.let(transform),
        startedBy = startedBy?.let(transform),
        stoppedBy = stoppedBy?.let(transform),
        laps = laps.map { it.withTexts(transform) }
    )

    /** Some lap has a station or a "provisional" mark (shared watches). */
    val hasLapSourceInfo: Boolean get() = laps.any { it.hasSourceInfo }

    /** Difference of lap [index] to the previous lap: stored with the lap, else computed (older data). */
    fun lapDeltaMillis(index: Int): Long? {
        val lap = laps[index]
        if (lap.lapDeltaMillis != null || index == 0) {
            return lap.lapDeltaMillis
        }
        return lap.lapTimeMillis - laps[index - 1].lapTimeMillis
    }

    /** Wall-clock start time, or null if unknown. */
    val startedAtMillis: Long? get() = startTimeMillis.takeIf { it > 0L }

    /** Wall-clock end time of a finished run, or null (not finished, or start unknown). */
    val endedAtMillis: Long?
        get() {
            if (!isFinished) {
                return null
            }
            return startedAtMillis?.plus(accumulatedMillis)
        }

    /** Time or laps were recorded (a run just started at 0 does not count yet). */
    val hasRecordedTime: Boolean get() = isFinished || accumulatedNanos > 0L || laps.isNotEmpty()

    /** This run with all absolute times moved by [deltaNanos] (another device's clock); 0 stays "not set". */
    fun shiftedBy(deltaNanos: Long): Run =
        if (deltaNanos == 0L) this
        else copy(startTimeNanos = startTimeNanos.shiftNonZero(deltaNanos), endTimeNanos = endTimeNanos.shiftNonZero(deltaNanos))

    private fun Long.shiftNonZero(delta: Long): Long =
        if (this == 0L) 0L else (this + delta).let { if (it == 0L) -1L else it }
}
