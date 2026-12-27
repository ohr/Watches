package org.ear.watches.remote

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.LapHold
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.timeline.SessionEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds

/**
 * Messages between a Wear OS remote and the phone it is paired with. The remote shows the phone's
 * watches and sends what the user does as [SessionEvent]s, the format of shared watches, whether
 * the phone is in a shared session or not.
 *
 * `hostBoot` is the phone's boot count: its clock restarts with a reboot, so times converted to
 * the clock of an earlier boot mean nothing afterwards.
 */
@Serializable
sealed interface RemoteMessage {

    /** Remote → phone, clock sync as in shared watches. [t1] = remote send time. */
    @Serializable
    @SerialName("sync_req")
    data class SyncRequest(val seq: Long, val t1: Long) : RemoteMessage

    /** Phone → remote. [t2] = phone receive time, [t3] = phone send time. */
    @Serializable
    @SerialName("sync_resp")
    data class SyncResponse(val seq: Long, val t1: Long, val t2: Long, val t3: Long, val hostBoot: Int?) : RemoteMessage

    /**
     * Remote → phone: actions in the order of their `seq`, with `hostTimeNanos` on the phone's
     * clock. [newWatches] and [removedWatches] share the numbering, so events of a new watch come
     * after it. Sent again until the phone confirms them with [Ack].
     */
    @Serializable
    @SerialName("actions")
    data class Actions(
        val events: List<SessionEvent>,
        val hostBoot: Int?,
        val newWatches: List<NewWatch> = emptyList(),
        val removedWatches: List<RemovedWatch> = emptyList()
    ) : RemoteMessage

    /**
     * Phone → remote: all actions up to [lastSeq] are handled and need not be sent again. [state]
     * already contains them, so the remote changes from its own preview to it in one step.
     */
    @Serializable
    @SerialName("ack")
    data class Ack(val lastSeq: Long, val state: State? = null) : RemoteMessage

    /** Remote → phone: the remote was opened, send the current state. */
    @Serializable
    @SerialName("state_req")
    data object StateRequest : RemoteMessage

    /**
     * Phone → remote: what to show, sent after every change. Times are on the phone's clock, also
     * [createdAtNanos], which tells the newer one of two states.
     */
    @Serializable
    @SerialName("state")
    data class State(val content: RemoteWatches, val hostBoot: Int?, val createdAtNanos: Long) : RemoteMessage

    companion object {
        /** Message path of the Data Layer, both directions. */
        const val MESSAGE_PATH = "/remote/message"

        /** Data item with the latest [State]; Play Services delivers it once the remote is in range. */
        const val STATE_PATH = "/remote/state"

        private val json = Json {
            ignoreUnknownKeys = true
            classDiscriminator = "type"
        }

        fun encode(message: RemoteMessage): ByteArray = json.encodeToString(serializer(), message).encodeToByteArray()

        /** Decodes a message; null for unknown or malformed ones (a newer app on the other side). */
        fun decode(bytes: ByteArray): RemoteMessage? =
            runCatching { json.decodeFromString(serializer(), bytes.decodeToString()) }.getOrNull()
    }
}

/**
 * The watches as the remote shows them.
 *
 * @property nextWatchId The watch whose next lap is expected first.
 * @property totalWatches All watches of the phone, also those not in [watches] (minimized ones).
 * @property canAddWatches False on a phone that has joined shared watches: only the host adds and removes.
 * @property lapHoldSeconds The phone's setting, see [LapHold].
 * @property namePrefix What the phone names new watches, in its language ("Athlete"); see [NewWatch].
 */
@Serializable
data class RemoteWatches(
    val watches: List<RemoteWatch>,
    val nextWatchId: String?,
    val precision: AppPrecision,
    val totalWatches: Int = watches.size,
    val canAddWatches: Boolean = true,
    val namePrefix: String? = null,
    val lapHoldSeconds: Int = LapHold.DEFAULT_SECONDS
) {
    companion object {
        /** Keeps the state below the 100 KB limit of a data item, far above what fits a wrist. */
        const val MAX_WATCHES = 200

        fun of(watches: List<StopwatchItem>, nextWatchId: String?, precision: AppPrecision): RemoteWatches {
            val shown = watches.take(MAX_WATCHES).map(RemoteWatch::of)
            return RemoteWatches(shown, nextWatchId?.takeIf { id -> shown.any { it.id == id } }, precision)
        }
    }
}

/**
 * A watch added on the remote. It gets its ID there, so it can be timed before the phone knows it.
 *
 * @property position Its place in the phone's list, from 0, as far as the remote knew it.
 */
@Serializable
data class NewWatch(
    val deviceId: String,
    val seq: Long,
    val id: String,
    val namePrefix: String,
    val position: Int
) {
    /**
     * The watch, named and colored by its place like one added on the phone. A place further back if
     * there are more watches by now ([existing]), so that no two get the same name.
     */
    fun toStopwatch(existing: Int = 0): StopwatchItem {
        val place = maxOf(position, existing)
        return StopwatchItem.newAt(place, "$namePrefix ${place + 1}").copy(id = id)
    }
}

/**
 * A watch removed on the remote.
 *
 * @property hadRuns Whether the remote knew of recorded runs. If not, but there are some on the
 *   phone by now, they must not be lost.
 */
@Serializable
data class RemovedWatch(val deviceId: String, val seq: Long, val id: String, val hadRuns: Boolean) {
    /** False if [watch] was used on the phone in the meantime. */
    fun appliesTo(watch: RemoteWatch): Boolean =
        watch.phase == RemoteWatch.Phase.READY && (hadRuns || !watch.hasRuns)
}

/**
 * One watch without its history, to keep the messages small.
 *
 * @property startTimeNanos Start of the current run while [isRunning] (see `Run.startTimeNanos`).
 * @property elapsedNanos Time of the current run while stopped.
 * @property hasRuns There is something a reset or deleting all runs would change.
 */
@Serializable
data class RemoteWatch(
    val id: String,
    val name: String,
    val colorHex: Long,
    val isRunning: Boolean,
    val startTimeNanos: Long,
    val elapsedNanos: Long,
    val lapCount: Int,
    val lastLapNanos: Long?,
    val lastLapTotalNanos: Long?,
    val hasRuns: Boolean
) {
    enum class Phase { READY, RUNNING, STOPPED }

    val phase: Phase
        get() = when {
            isRunning -> Phase.RUNNING
            elapsedNanos > 0L -> Phase.STOPPED
            else -> Phase.READY
        }

    /** Time of the current run at [nowNanos], on the clock of [startTimeNanos]. */
    fun timeAt(nowNanos: Long): Long =
        if (isRunning) (nowNanos - startTimeNanos).coerceAtLeast(0L) else elapsedNanos

    /** Time of the lap in progress (when stopped: since the last lap) at [nowNanos], as [timeAt]. */
    fun lapTimeAt(nowNanos: Long): Long =
        (timeAt(nowNanos) - (lastLapTotalNanos ?: 0L)).coerceAtLeast(0L)

    /** How long the lap just taken still shows at [nowNanos] (see [LapHold]); zero if it does not. */
    fun lapHoldLeft(nowNanos: Long, hold: Duration): Duration {
        if (!isRunning || lapCount == 0) {
            return Duration.ZERO
        }
        return (hold - lapTimeAt(nowNanos).nanoseconds).coerceAtLeast(Duration.ZERO)
    }

    /** The same watch on a clock that is [offsetNanos] behind. */
    fun shiftedBy(offsetNanos: Long): RemoteWatch =
        if (isRunning) copy(startTimeNanos = startTimeNanos - offsetNanos) else this

    /**
     * What the phone will make of [type] done at [atNanos] (see `StopwatchItem`), so the remote
     * can show it at once.
     */
    fun after(type: SessionEvent.Type, atNanos: Long): RemoteWatch = when (type) {
        SessionEvent.Type.START -> started(atNanos)
        SessionEvent.Type.LAP -> lapped(atNanos)
        SessionEvent.Type.STOP -> stopped(atNanos)
        SessionEvent.Type.RESET -> if (isRunning) this else withoutTime()
        SessionEvent.Type.RESET_FULL -> if (isRunning) this else withoutTime().copy(hasRuns = false)
    }

    private fun started(atNanos: Long): RemoteWatch {
        if (isRunning) {
            return this
        }
        return copy(isRunning = true, startTimeNanos = atNanos - elapsedNanos, elapsedNanos = 0L, hasRuns = true)
    }

    private fun lapped(atNanos: Long): RemoteWatch {
        val total = atNanos - startTimeNanos
        val lapTime = total - (lastLapTotalNanos ?: 0L)
        if (!isRunning || lapTime <= 0L) {
            return this
        }
        return copy(lapCount = lapCount + 1, lastLapNanos = lapTime, lastLapTotalNanos = total)
    }

    private fun stopped(atNanos: Long): RemoteWatch {
        if (!isRunning || atNanos < startTimeNanos) {
            return this
        }
        val time = maxOf(atNanos - startTimeNanos, lastLapTotalNanos ?: 0L)
        return copy(isRunning = false, startTimeNanos = 0L, elapsedNanos = time)
    }

    private fun withoutTime(): RemoteWatch =
        copy(elapsedNanos = 0L, lapCount = 0, lastLapNanos = null, lastLapTotalNanos = null)

    companion object {
        private const val MAX_NAME_LENGTH = 40

        fun of(watch: StopwatchItem) = RemoteWatch(
            id = watch.id,
            name = watch.name.take(MAX_NAME_LENGTH),
            colorHex = watch.pastelColorHex,
            isRunning = watch.isRunning,
            startTimeNanos = if (watch.isRunning) watch.activeRun?.startTimeNanos ?: 0L else 0L,
            elapsedNanos = if (watch.isRunning) 0L else watch.getElapsedNanos(),
            lapCount = watch.currentRunLaps.size,
            lastLapNanos = watch.lastLap?.lapTimeNanos,
            lastLapTotalNanos = watch.lastLap?.totalTimeNanos,
            hasRuns = watch.runs.isNotEmpty()
        )
    }
}
