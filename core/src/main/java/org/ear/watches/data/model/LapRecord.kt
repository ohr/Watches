package org.ear.watches.data.model

import androidx.compose.runtime.Stable
import kotlinx.serialization.Serializable

/**
 * Represents a recorded lap within a specific [Run].
 * Contains information about the lap number, its duration in nanoseconds, the total cumulative time
 * at the point of recording, and any delta compared to previous laps.
 *
 * In a shared session, [sourceDeviceId] and [sourceStation] tell which device (and its station
 * name, e.g. "200 m") took the lap; both are `null` for laps taken locally. [provisional] laps
 * were taken on another device whose clock sync has not confirmed the time yet.
 */
@Stable
@Serializable
data class LapRecord(
    val lapNumber: Int,
    val lapTimeNanos: Long,
    val totalTimeNanos: Long,
    val lapDeltaNanos: Long? = null,
    val sourceDeviceId: String? = null,
    val sourceStation: String? = null,
    val provisional: Boolean = false
) {
    val lapTimeMillis: Long get() = lapTimeNanos / 1_000_000L
    val totalTimeMillis: Long get() = totalTimeNanos / 1_000_000L
    val lapDeltaMillis: Long? get() = lapDeltaNanos?.let { it / 1_000_000L }

    /** Taken by a station of shared watches. */
    val hasStation: Boolean get() = sourceStation != null

    /** Shared watches: there is a station or a "provisional" mark to show with this lap. */
    val hasSourceInfo: Boolean get() = hasStation || provisional

    /** This lap with its texts (station, device) passed through [transform]. */
    fun withTexts(transform: (String) -> String): LapRecord =
        copy(sourceDeviceId = sourceDeviceId?.let(transform), sourceStation = sourceStation?.let(transform))
}
