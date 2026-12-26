package org.ear.watches.wear

import org.ear.watches.remote.WristState
import kotlin.math.abs

/** The running stopwatches in one line, for the watch face and the tile. */
data class RunningSummary(val watchId: String, val name: String, val startTimeNanos: Long, val count: Int) {

    val title: String get() = if (count > 1) "$name +${count - 1}" else name

    /**
     * Every clock comparison moves the start a little. That is not worth a new notification or
     * tile: keeps the start of [previous] unless it really changed.
     */
    fun steadied(previous: RunningSummary?): RunningSummary {
        if (previous?.watchId != watchId || abs(previous.startTimeNanos - startTimeNanos) >= TOLERANCE_NANOS) {
            return this
        }
        return copy(startTimeNanos = previous.startTimeNanos)
    }

    companion object {
        private const val TOLERANCE_NANOS = 200_000_000L

        /** The running watch expected next, else the one started first; null if none runs. */
        fun of(state: WristState): RunningSummary? {
            val running = state.watches.filter { it.timing.isRunning && it.isTimeKnown }
            val shown = running.find { it.id == state.nextWatchId }
                ?: running.minByOrNull { it.timing.startTimeNanos }
                ?: return null
            return RunningSummary(shown.id, shown.timing.name, shown.timing.startTimeNanos, running.size)
        }
    }
}

/** What the tile shows; it is only updated when this changes. */
data class TileContent(val running: RunningSummary?, val athletes: Int, val isLoaded: Boolean) {
    companion object {
        fun of(state: WristState, previous: TileContent? = null) =
            TileContent(RunningSummary.of(state)?.steadied(previous?.running), state.watches.size, state.isLoaded)
    }
}
