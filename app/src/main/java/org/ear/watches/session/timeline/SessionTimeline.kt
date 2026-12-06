package org.ear.watches.session.timeline

import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.sync.ClockModel
import org.ear.watches.session.timeline.SessionEvent.Type.LAP
import org.ear.watches.session.timeline.SessionEvent.Type.RESET
import org.ear.watches.session.timeline.SessionEvent.Type.RESET_FULL
import org.ear.watches.session.timeline.SessionEvent.Type.START
import org.ear.watches.session.timeline.SessionEvent.Type.STOP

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
 */
class SessionTimeline(private val selfDeviceId: String) {

    /**
     * The master's watches when the session started (plus later edits by the master), with run
     * times on the master's clock. Events are applied on top of this baseline.
     */
    var roster: List<StopwatchItem> = emptyList()
        private set

    var rosterVersion: Long = 0
        private set

    private val events = LinkedHashMap<SessionEvent.Id, SessionEvent>()
    private var nextSeq = 0L

    val allEvents: List<SessionEvent> get() = events.values.toList()

    val ownEvents: List<SessionEvent> get() = events.values.filter { it.deviceId == selfDeviceId }

    /** Client: replaces the roster if [version] is newer (the master's versions start at 1). @return true if it changed. */
    fun applyRoster(version: Long, watches: List<StopwatchItem>): Boolean {
        if (version <= rosterVersion) return false
        roster = watches
        rosterVersion = version
        return true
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
        sessionName: String? = null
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
            sessionName = sessionName
        )
        events[event.id] = event
        return event
    }

    /** Merges events from another device. @return the events that were new or newer. */
    fun merge(incoming: Collection<SessionEvent>): List<SessionEvent> {
        val changed = ArrayList<SessionEvent>()
        for (event in incoming) {
            // Own events are only ever changed here; an echo from the master is never newer.
            if (event.deviceId == selfDeviceId) continue
            val existing = events[event.id]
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
     * @return the watches in roster order, or the roster without timing if [hostToLocalOffset]
     *   is unknown (client before its first sync: master times cannot be placed yet).
     */
    fun project(hostToLocalOffset: Long?, ownHostTime: (SessionEvent) -> Long?): List<StopwatchItem> {
        if (hostToLocalOffset == null) {
            return roster.map { it.copy(isRunning = false, runs = emptyList()) }
        }
        val byWatch = events.values
            .mapNotNull { event ->
                val hostTime = if (event.deviceId == selfDeviceId) ownHostTime(event) ?: event.hostTimeNanos
                else event.hostTimeNanos
                hostTime?.let { event to it }
            }
            .groupBy { (event, _) -> event.watchId }

        return roster.map { baseline ->
            val ordered = byWatch[baseline.id].orEmpty()
                .sortedWith(compareBy({ it.second }, { it.first.deviceId }, { it.first.seq }))
            ordered.fold(baseline.shiftedBy(-hostToLocalOffset)) { watch, (event, hostTime) ->
                watch.apply(event, hostTime - hostToLocalOffset)
            }
        }
    }

    private fun StopwatchItem.apply(event: SessionEvent, localNanos: Long): StopwatchItem = when (event.type) {
        START -> start(localNanos, event.wallClockMillis, event.sessionName, event.station)
        STOP -> pause(localNanos, event.station)
        LAP -> lap(localNanos, event.deviceId, event.station)
        RESET -> reset(localNanos)
        RESET_FULL -> resetFull()
    }

    companion object {
        /** Own events are re-sent only if their master time moved at least this much. */
        const val MIN_RESEND_CHANGE_NANOS = 100_000L
    }
}
