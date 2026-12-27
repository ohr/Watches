package org.ear.watches.remote

import kotlinx.coroutines.flow.StateFlow
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.LapHold
import org.ear.watches.session.timeline.SessionEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What the screens of the watch app need, wherever the watches come from: the paired phone
 * ([RemoteClient]), later also a shared session a runner's watch has joined.
 */
interface WristTiming {
    val state: StateFlow<WristState>

    /** Does [type] for [watchIds] as of [atNanos] on this device's clock; [state] shows it at once. */
    fun record(type: SessionEvent.Type, watchIds: List<String>, atNanos: Long)

    /**
     * Adds a watch at the end of the list; [state] shows it at once.
     *
     * @param defaultNamePrefix Its name without the number, if the phone has not told its own yet.
     * @return its ID, or null if watches cannot be added here (see [WristState.canAddWatches]).
     */
    fun addWatch(defaultNamePrefix: String): String?

    /** Removes a watch that is ready, with its recorded runs, if [WristState.canRemoveWatches]. */
    fun removeWatch(id: String)
}

/**
 * @property isLoaded Watches have been received at least once.
 * @property isConnected The last contact worked.
 * @property canAddWatches False if the list is full, or as [canRemoveWatches].
 * @property canRemoveWatches False if the phone has joined shared watches (only the host adds and removes).
 * @property lapHold How long a lap just taken shows, see [LapHold].
 * @property waitingActions Actions the other side has not confirmed yet.
 */
data class WristState(
    val watches: List<WristWatch> = emptyList(),
    val nextWatchId: String? = null,
    val precision: AppPrecision = AppPrecision.TENTHS,
    val isLoaded: Boolean = false,
    val isConnected: Boolean = false,
    val canAddWatches: Boolean = true,
    val canRemoveWatches: Boolean = true,
    val waitingActions: Int = 0,
    val lapHold: Duration = LapHold.DEFAULT_SECONDS.seconds
) {
    val anyRunning: Boolean get() = watches.any { it.timing.isRunning }

    /** The watches "Start all" starts. */
    val stoppedWatchIds: List<String> get() = watches.filterNot { it.timing.isRunning }.map { it.id }

    fun watch(id: String): WristWatch? = watches.find { it.id == id }

    /** The watch [steps] further in the list than [id], stopping at its ends. */
    fun neighbour(id: String, steps: Int): WristWatch? {
        val index = watches.indexOfFirst { it.id == id }
        if (index < 0) {
            return null
        }
        return watches[(index + steps).coerceIn(watches.indices)]
    }
}

/**
 * @property timing The watch with its times on this device's clock.
 * @property isTimeKnown False for a running watch until the clocks have been compared.
 */
data class WristWatch(val timing: RemoteWatch, val isTimeKnown: Boolean) {
    val id: String get() = timing.id
}
