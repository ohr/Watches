package org.ear.watches.session.timeline

import kotlinx.serialization.Serializable
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.protocol.SessionLimits
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.sync.ClockModel
import org.ear.watches.session.timeline.SessionEvent.Type.LAP
import org.ear.watches.session.timeline.SessionEvent.Type.RESET
import org.ear.watches.session.timeline.SessionEvent.Type.RESET_FULL
import org.ear.watches.session.timeline.SessionEvent.Type.START
import org.ear.watches.session.timeline.SessionEvent.Type.STOP
import java.security.SecureRandom

/**
 * The shared state of a session on one device: the athlete list (roster) defined by the master,
 * and the merged timing events of all devices. The watches shown on screen are not stored but
 * rebuilt from these by [project]: events are replayed in master-time order through the normal
 * [StopwatchItem] transitions. That makes merging trivial:
 * - a lap that arrives late lands in the right place, and lap numbers, lap times and deltas are
 *   recalculated;
 * - if two devices start (or stop) the same watch, the earlier one wins, the later is a no-op;
 * - better clock sync later simply moves events and the next projection is more accurate.
 *
 * Not thread-safe; [org.ear.watches.session.SharedSessionController] serialises access.
 *
 * @param selfDeviceId This device; its own events are converted with its own clock model.
 * @param seqBase First sequence number of events recorded here. Random by default, so a device
 *   that leaves and rejoins (or restarts) never reuses an event ID the host already has.
 */
class SessionTimeline(
    private val selfDeviceId: String,
    seqBase: Long = randomSeqBase()
) {

    /**
     * The master's watches when the session started (plus later edits by the master), with run
     * times on the master's clock. Events are applied on top of this baseline.
     */
    var roster: List<StopwatchItem> = emptyList()
        private set

    var rosterVersion: Long = 0
        private set

    private val events = LinkedHashMap<SessionEvent.Id, SessionEvent>()
    private var nextSeq = seqBase

    /**
     * Events recorded by this timeline. Only these are converted with this device's clock model
     * and resent. Events of the same device from an earlier join come back from the host and are
     * treated like any other device's (their local times may belong to another boot).
     */
    private val recordedHere = HashSet<SessionEvent.Id>()

    val allEvents: List<SessionEvent> get() = events.values.toList()

    val ownEvents: List<SessionEvent> get() = events.values.filter { it.id in recordedHere }

    /** Own events whose master time may still change (no sync sample after them yet). */
    val ownProvisionalCount: Int get() = ownEvents.count { !it.final }

    /** Client: replaces the roster if [version] is newer (the master's versions start at 1). @return true if it changed. */
    fun applyRoster(version: Long, watches: List<StopwatchItem>): Boolean {
        if (version <= rosterVersion) return false
        roster = watches
        rosterVersion = version
        pendingRosterParts.keys.removeAll { it <= version }
        return true
    }

    /** Parts received so far, per roster version (see [applyRosterPart]). */
    private val pendingRosterParts = HashMap<Long, Array<List<StopwatchItem>?>>()

    /**
     * Client: collects one part of a split roster; applies the version once all [parts] are there.
     * Parts may arrive in any order. @return true if the roster changed.
     */
    fun applyRosterPart(version: Long, part: Int, parts: Int, watches: List<StopwatchItem>): Boolean {
        if (parts <= 1) return applyRoster(version, SessionMessage.mergeRosterFragments(watches))
        if (version <= rosterVersion || part !in 0 until parts || parts > SessionLimits.MAX_ROSTER_PARTS) {
            return false
        }
        if (version !in pendingRosterParts && pendingRosterParts.size >= SessionLimits.MAX_PENDING_ROSTER_VERSIONS) {
            // Unfinished older versions are superseded by newer ones anyway; a late part of an
            // even older version is not worth keeping.
            val oldest = pendingRosterParts.keys.min()
            if (version < oldest) {
                return false
            }
            pendingRosterParts.remove(oldest)
        }
        val received = pendingRosterParts.getOrPut(version) { arrayOfNulls(parts) }
        if (received.size != parts) return false
        received[part] = watches
        return !received.any { it == null } &&
                applyRoster(version, SessionMessage.mergeRosterFragments(received.flatMap { it.orEmpty() }))
    }

    /** Master only: edits the roster and bumps its version. */
    fun editRoster(transform: (List<StopwatchItem>) -> List<StopwatchItem>) {
        roster = transform(roster)
        rosterVersion++
    }

    /** Records an action on this device. [hostTimeNanos]/[final] as far as known now. */
    fun recordOwn(
        type: SessionEvent.Type,
        watchId: String,
        localTimeNanos: Long,
        hostTimeNanos: Long?,
        final: Boolean,
        wallClockMillis: Long,
        station: String,
        runName: String? = null
    ): SessionEvent {
        val event = SessionEvent(
            deviceId = selfDeviceId,
            seq = nextSeq++,
            type = type,
            watchId = watchId,
            localTimeNanos = localTimeNanos,
            hostTimeNanos = hostTimeNanos,
            final = final,
            wallClockMillis = wallClockMillis,
            station = station,
            runName = runName
        )
        events[event.id] = event
        recordedHere += event.id
        return event
    }

    /**
     * Merges events from another device. New events beyond [SessionLimits.MAX_EVENTS] are
     * dropped (a session that large is not real use). @return the events that were new or newer.
     */
    fun merge(incoming: Collection<SessionEvent>): List<SessionEvent> {
        val changed = ArrayList<SessionEvent>()
        for (event in incoming) {
            // Own events are only ever changed here; an echo from the master is never newer.
            if (event.id in recordedHere) continue
            val existing = events[event.id]
            if (existing == null && events.size >= SessionLimits.MAX_EVENTS) {
                continue
            }
            if (existing == null || event.rev > existing.rev) {
                events[event.id] = event
                changed += event
            }
        }
        return changed
    }

    /**
     * Client: recomputes the master time of this device's events with the latest clock [model].
     * @return the events whose master time or finality changed (new revisions, to be sent again).
     */
    fun refreshOwnHostTimes(model: ClockModel, minChangeNanos: Long = MIN_RESEND_CHANGE_NANOS): List<SessionEvent> {
        if (model.isEmpty) return emptyList()
        val changed = ArrayList<SessionEvent>()
        for (event in ownEvents) {
            val hostTime = model.toHostTime(event.localTimeNanos) ?: continue
            val final = model.isBracketed(event.localTimeNanos)
            val old = event.hostTimeNanos
            val moved = old == null || kotlin.math.abs(hostTime - old) >= minChangeNanos
            if (moved || final != event.final) {
                val updated = event.copy(rev = event.rev + 1, hostTimeNanos = hostTime, final = final)
                events[updated.id] = updated
                changed += updated
            }
        }
        return changed
    }

    /**
     * Rebuilds the watches on this device's clock.
     *
     * @param hostToLocalOffset master clock − this device's clock *now* (0 on the master). One
     *   constant offset for everything keeps all durations exactly as on the master's clock.
     * @param ownHostTime master time of one of this device's events, from its own clock model
     *   (identity on the master). Used for own events so they follow the latest sync.
     * @return the watches in roster order. If [hostToLocalOffset] is unknown (client before its
     *   first sync), master times cannot be placed yet: the roster is shown without its timing,
     *   with only this device's own actions applied on its local clock, so they are visible.
     */
    fun project(hostToLocalOffset: Long?, ownHostTime: (SessionEvent) -> Long?): List<StopwatchItem> {
        if (hostToLocalOffset == null) {
            val ownByWatch = ownEvents.groupBy { it.watchId }
            return roster.map { baseline ->
                ownByWatch[baseline.id].orEmpty()
                    .sortedWith(compareBy({ it.localTimeNanos }, { it.seq }))
                    .fold(baseline.copy(isRunning = false, runs = emptyList())) { watch, event ->
                        watch.apply(event, event.localTimeNanos)
                    }
            }
        }
        val byWatch = events.values
            .mapNotNull { event ->
                val hostTime = if (event.id in recordedHere) ownHostTime(event) ?: event.hostTimeNanos
                else event.hostTimeNanos
                hostTime?.let { event to it }
            }
            .groupBy { [event, _] -> event.watchId }

        return roster.map { baseline ->
            val ordered = byWatch[baseline.id].orEmpty()
                .sortedWith(compareBy({ it.second }, { it.first.deviceId }, { it.first.seq }))
            ordered.fold(baseline.shiftedBy(-hostToLocalOffset)) { watch, [event, hostTime] ->
                watch.apply(event, hostTime - hostToLocalOffset)
            }
        }
    }

    private fun StopwatchItem.apply(event: SessionEvent, localNanos: Long): StopwatchItem = when (event.type) {
        START -> start(localNanos, event.wallClockMillis, event.runName, event.station)
        STOP -> pause(localNanos, event.station)
        LAP -> lap(localNanos, event.deviceId, event.station, provisional = !event.final)
        RESET -> reset(localNanos)
        RESET_FULL -> resetFull()
    }

    /** Everything needed to continue this timeline after the app was restarted. */
    @Serializable
    data class Snapshot(
        val roster: List<StopwatchItem>,
        val rosterVersion: Long,
        val events: List<SessionEvent>,
        val recordedHere: List<SessionEvent.Id>,
        val nextSeq: Long
    )

    fun snapshot(): Snapshot = Snapshot(roster, rosterVersion, events.values.toList(), recordedHere.toList(), nextSeq)

    companion object {
        /**
         * Continues a saved timeline. With [ownLocalTimesValid] = false (the device rebooted, so its
         * clock restarted) this device's earlier events keep the master time they had but are no
         * longer converted or resent, like another device's; new events get new IDs.
         */
        fun restore(selfDeviceId: String, snapshot: Snapshot, ownLocalTimesValid: Boolean): SessionTimeline =
            SessionTimeline(selfDeviceId, if (ownLocalTimesValid) snapshot.nextSeq else randomSeqBase()).apply {
                roster = snapshot.roster
                rosterVersion = snapshot.rosterVersion
                snapshot.events.forEach { events[it.id] = it }
                if (ownLocalTimesValid) {
                    recordedHere += snapshot.recordedHere
                }
            }

        /** Own events are re-sent only if their master time moved at least this much. */
        const val MIN_RESEND_CHANGE_NANOS = 100_000L

        private val random = SecureRandom()

        /** Random start in [0, 2^62): unique per join, and far from overflowing when counting up. */
        fun randomSeqBase(): Long = random.nextLong() ushr 2
    }
}
