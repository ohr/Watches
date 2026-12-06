package org.ear.watches.session

import kotlinx.coroutines.flow.StateFlow
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.timeline.SessionEvent

/**
 * What the stopwatch view model needs from a shared session. While [watches] is active the
 * device is in a session: the watches come from the session, and timing actions must be
 * [record]ed instead of applied locally.
 */
interface SessionTiming {
    /** The session's watches on this device's clock; `null` before the first session. */
    val watches: StateFlow<SessionWatches?>

    /** True on the master; only the master edits the athlete list. */
    val isHost: Boolean

    /** Records a timing action for [watchIds], taken at [localTimeNanos] on this device. */
    fun record(
        type: SessionEvent.Type,
        watchIds: List<String>,
        localTimeNanos: Long,
        wallClockMillis: Long,
        sessionName: String? = null
    )

    /** Master only: changes the athlete list (add, remove, rename, reorder). Ignored on clients. */
    fun editRoster(transform: (List<StopwatchItem>) -> List<StopwatchItem>)
}

/**
 * The watches of a session. When the session ends, the final state arrives with
 * [active] = false in the same update, so the last laps (e.g. collected from the clients while
 * ending) cannot be skipped by a collector that only sees the latest value.
 */
data class SessionWatches(val watches: List<StopwatchItem>, val active: Boolean)
