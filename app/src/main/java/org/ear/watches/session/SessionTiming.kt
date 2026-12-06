package org.ear.watches.session

import kotlinx.coroutines.flow.StateFlow
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.timeline.SessionEvent

/**
 * What the stopwatch view model needs from a shared session. While [watches] is non-null the
 * device is in a session: the watches come from the session, and timing actions must be
 * [record]ed instead of applied locally.
 */
interface SessionTiming {
    /** The session's watches on this device's clock, or `null` when not in a session. */
    val watches: StateFlow<List<StopwatchItem>?>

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
