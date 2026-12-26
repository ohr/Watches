package org.ear.watches.remote

import kotlinx.coroutines.flow.StateFlow
import org.ear.watches.data.model.AppPrecision
import org.ear.watches.session.timeline.SessionEvent

/**
 * What the screens of the watch app need, wherever the watches come from: the paired phone
 * ([RemoteClient]), later also a shared session a runner's watch has joined.
 */
interface WristTiming {
    val state: StateFlow<WristState>

    /** Does [type] for [watchIds] as of [atNanos] on this device's clock; [state] shows it at once. */
    fun record(type: SessionEvent.Type, watchIds: List<String>, atNanos: Long)
}

/**
 * @property isLoaded Watches have been received at least once.
 * @property isConnected The last contact worked.
 * @property waitingActions Actions the other side has not confirmed yet.
 */
data class WristState(
    val watches: List<WristWatch> = emptyList(),
    val nextWatchId: String? = null,
    val precision: AppPrecision = AppPrecision.TENTHS,
    val isLoaded: Boolean = false,
    val isConnected: Boolean = false,
    val waitingActions: Int = 0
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
