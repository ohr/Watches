package org.ear.watches.session.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.ear.watches.data.model.LapRecord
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
     * A long history is split into [parts] messages (see [rosterMessages]); the client applies
     * the version once all parts have arrived.
     */
    @Serializable
    @SerialName("roster")
    data class Roster(
        val version: Long,
        val watches: List<StopwatchItem>,
        val part: Int = 0,
        val parts: Int = 1
    ) : SessionMessage

    /**
     * Timing events, both directions: a client sends its own events (again, with a higher
     * revision, when its clock sync improved); the host relays every new or changed event to all
     * clients. Receivers keep the highest revision per event, so resending is harmless.
     */
    @Serializable
    @SerialName("events")
    data class Events(val events: List<SessionEvent>) : SessionMessage

    /**
     * Host → client: the host ended the session (also the answer to a Hello for a session that
     * has ended). The client sends its remaining events and [Bye], then leaves.
     */
    @Serializable
    @SerialName("ended")
    data class Ended(val hostName: String) : SessionMessage

    /** Client → host after [Ended]: everything this client had is sent. */
    @Serializable
    @SerialName("bye")
    data object Bye : SessionMessage

    companion object {
        const val PROTOCOL_VERSION = 1

        /**
         * Upper bound for one encoded message. Every transport carries a message as one unit
         * (Nearby: one byte payload of at most 32 KiB), so long histories and many events are
         * split into several messages instead.
         */
        const val MAX_MESSAGE_BYTES = 30 * 1024

        /** Room for the message envelope (type, version, part numbers) around the content. */
        private const val ENVELOPE_BYTES = 256

        /**
         * Splits the roster into messages of at most [maxBytes]. A watch that does not fit into
         * one message is split into fragments (by runs, and a run with many laps by laps); the
         * client puts them together again (see [mergeRosterFragments]), so nothing is lost.
         */
        fun rosterMessages(version: Long, watches: List<StopwatchItem>, maxBytes: Int = MAX_MESSAGE_BYTES): List<Roster> {
            val budget = maxBytes - ENVELOPE_BYTES
            val parts = packBySize(watches.flatMap { fragments(it, budget) }, budget) { size(it) }
            return parts.mapIndexed { index, part -> Roster(version, part, index, parts.size) }
        }

        /** Events split into messages of at most [maxBytes]. */
        fun eventMessages(events: List<SessionEvent>, maxBytes: Int = MAX_MESSAGE_BYTES): List<Events> =
            packBySize(events, maxBytes - ENVELOPE_BYTES) { json.encodeToString(SessionEvent.serializer(), it).length + 1 }
                .map { Events(it) }

        /**
         * Puts roster fragments back together: fragments of the same watch (same ID, in order)
         * are joined; a run continued in the next fragment (same run index) gets its laps appended.
         */
        fun mergeRosterFragments(fragments: List<StopwatchItem>): List<StopwatchItem> {
            val merged = LinkedHashMap<String, StopwatchItem>()
            for (fragment in fragments) {
                val existing = merged[fragment.id]
                if (existing == null) {
                    merged[fragment.id] = fragment
                    continue
                }
                val runs = existing.runs.toMutableList()
                for (run in fragment.runs) {
                    val last = runs.lastOrNull()
                    if (last != null && last.runIndex == run.runIndex) {
                        runs[runs.lastIndex] = last.copy(laps = last.laps + run.laps)
                    } else {
                        runs += run
                    }
                }
                merged[fragment.id] = existing.copy(runs = runs)
            }
            return merged.values.toList()
        }

        private fun size(watch: StopwatchItem) = json.encodeToString(StopwatchItem.serializer(), watch).length + 1

        /** [watch] as one piece if it fits into [budget], else split by runs and laps. */
        private fun fragments(watch: StopwatchItem, budget: Int): List<StopwatchItem> {
            if (size(watch) <= budget) return listOf(watch)
            // Every run, and every run part of a long run, carried by an otherwise empty watch.
            val pieces = watch.runs.flatMap { run ->
                val single = watch.copy(runs = listOf(run))
                if (size(single) <= budget) {
                    listOf(single)
                } else {
                    packBySize(run.laps, budget - size(single.copy(runs = listOf(run.copy(laps = emptyList()))))) {
                        json.encodeToString(LapRecord.serializer(), it).length + 1
                    }.map { laps -> watch.copy(runs = listOf(run.copy(laps = laps))) }
                }
            }.ifEmpty { listOf(watch) }
            // Join consecutive pieces again as far as they fit.
            return packBySize(pieces, budget) { size(it) }.map { group ->
                group.reduce { a, b -> mergeRosterFragments(listOf(a, b)).single() }
            }
        }

        /** Greedy packing: consecutive [items] grouped so that each group stays within [budget]. */
        private fun <T> packBySize(items: List<T>, budget: Int, sizeOf: (T) -> Int): List<List<T>> {
            val groups = mutableListOf<MutableList<T>>(mutableListOf())
            var groupBytes = 0
            for (item in items) {
                val itemBytes = sizeOf(item)
                if (groupBytes + itemBytes > budget && groups.last().isNotEmpty()) {
                    groups += mutableListOf<T>()
                    groupBytes = 0
                }
                groups.last() += item
                groupBytes += itemBytes
            }
            return groups
        }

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
