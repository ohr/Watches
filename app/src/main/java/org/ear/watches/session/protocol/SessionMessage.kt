package org.ear.watches.session.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.timeline.SessionEvent

/**
 * Messages exchanged between session host (master) and clients, one per transport frame.
 *
 * All times are in nanoseconds on the sender's own monotonic clock
 * (`SystemClock.elapsedRealtimeNanos()`); converting between clocks is the job of the clock sync.
 */
@Serializable
sealed interface SessionMessage {

    /** Client → host, first message on every link. */
    @Serializable
    @SerialName("hello")
    data class Hello(
        val protocolVersion: Int,
        val sessionId: String,
        val deviceId: String,
        val deviceName: String
    ) : SessionMessage

    /** Host → client: accepted. */
    @Serializable
    @SerialName("welcome")
    data class Welcome(
        val protocolVersion: Int,
        val sessionId: String,
        val hostDeviceId: String,
        val hostDeviceName: String
    ) : SessionMessage

    /** Host → client: refused (wrong session, incompatible version); the host closes the link. */
    @Serializable
    @SerialName("reject")
    data class Reject(val reason: String) : SessionMessage

    /** Client → host. [t1] = client send time. */
    @Serializable
    @SerialName("sync_req")
    data class SyncRequest(val seq: Long, val t1: Long) : SessionMessage

    /** Host → client. [t2] = host receive time, [t3] = host send time. */
    @Serializable
    @SerialName("sync_resp")
    data class SyncResponse(val seq: Long, val t1: Long, val t2: Long, val t3: Long) : SessionMessage

    /**
     * Host → client: the athlete list with the run history from the session start, times on the
     * host's clock. Sent after Welcome and after every change; a client keeps the highest version.
     */
    @Serializable
    @SerialName("roster")
    data class Roster(val version: Long, val watches: List<StopwatchItem>) : SessionMessage

    /**
     * Timing events, both directions: a client sends its own events (again, with a higher
     * revision, when its clock sync improved); the host relays every new or changed event to all
     * clients. Receivers keep the highest revision per event, so resending is harmless.
     */
    @Serializable
    @SerialName("events")
    data class Events(val events: List<SessionEvent>) : SessionMessage

    companion object {
        const val PROTOCOL_VERSION = 1

        /** Events per message, keeping frames far below the transport limit. */
        const val EVENTS_PER_MESSAGE = 200

        private val json = Json {
            ignoreUnknownKeys = true
            classDiscriminator = "type"
        }

        fun encode(message: SessionMessage): ByteArray =
            json.encodeToString(serializer(), message).encodeToByteArray()

        /** Decodes a message; returns null for unknown or malformed messages (newer peer, garbage). */
        fun decode(bytes: ByteArray): SessionMessage? =
            runCatching { json.decodeFromString(serializer(), bytes.decodeToString()) }.getOrNull()
    }
}
