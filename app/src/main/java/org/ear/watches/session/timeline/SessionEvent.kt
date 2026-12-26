package org.ear.watches.session.timeline

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * One timing action in a shared session, recorded on the device where it happened.
 *
 * Identified by [deviceId] + [seq]. The originating device is the only one that changes an
 * event: when its clock sync improves it sends the event again with a higher [rev] and a better
 * [hostTimeNanos]. Everyone keeps the highest revision.
 *
 * @property localTimeNanos When it happened, on the originating device's clock.
 * @property hostTimeNanos The same moment on the master's clock (the session's reference time);
 *   `null` while the originating device has no sync yet.
 * @property final `true` once a sync sample exists after the event (or the master recorded it),
 *   i.e. [hostTimeNanos] will not change noticeably anymore.
 * @property wallClockMillis Time of day, for run start times in reports.
 * @property station Station (device/role) name at that moment, e.g. "200 m".
 * @property runName Run name given when starting (START only).
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class SessionEvent(
    val deviceId: String,
    val seq: Long,
    val rev: Int = 0,
    val type: Type,
    val watchId: String,
    val localTimeNanos: Long,
    val hostTimeNanos: Long?,
    val final: Boolean,
    val wallClockMillis: Long,
    val station: String,
    /** Saved as "sessionName" by earlier development builds. */
    @JsonNames("sessionName")
    val runName: String? = null
) {
    @Serializable
    enum class Type { START, STOP, LAP, RESET, RESET_FULL }

    @Serializable
    data class Id(val deviceId: String, val seq: Long)

    val id: Id get() = Id(deviceId, seq)

    /** This event with its free texts (station, run name) passed through [transform]. */
    fun withTexts(transform: (String) -> String): SessionEvent =
        copy(station = transform(station), runName = runName?.let(transform))
}
