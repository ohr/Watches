package org.ear.watches.data.model

import kotlinx.serialization.Serializable

/**
 * Snapshot of the timing state (all stopwatches plus the focused watch) persisted across
 * process death and app restarts.
 *
 * Run timestamps ([Run.startTimeNanos]) come from `SystemClock.elapsedRealtimeNanos()`,
 * which restarts at zero after a reboot. [bootCount] records which boot those timestamps belong
 * to so that [reconcile] can detect a reboot and fall back to wall-clock time.
 *
 * @property version Schema version of the persisted format.
 * @property bootCount `Settings.Global.BOOT_COUNT` at save time, or `null` if unknown.
 * @property savedAtMillis Wall-clock timestamp of the save.
 * @property focusedWatchId ID of the focused stopwatch, if any.
 * @property stopwatches All stopwatches including their full run history.
 * @property minimizedWatchIds Watches shown minimized on this device.
 */
@Serializable
data class PersistedAppState(
    val version: Int = CURRENT_VERSION,
    val bootCount: Int? = null,
    val savedAtMillis: Long = 0L,
    val focusedWatchId: String? = null,
    val stopwatches: List<StopwatchItem> = emptyList(),
    val minimizedWatchIds: List<String> = emptyList()
) {
    /**
     * Returns the state adjusted for the current boot session.
     *
     * If the device has rebooted since the save, monotonic timestamps of running watches are no
     * longer meaningful. Those watches are stopped, and the duration of their active run is
     * estimated from wall-clock time ([Run.startTimeMillis]), never shorter than the last
     * recorded lap.
     *
     * @param currentBootCount The current `Settings.Global.BOOT_COUNT`, or `null` if unknown.
     * @param nowMillis Current wall-clock time in milliseconds.
     */
    fun reconcile(currentBootCount: Int?, nowMillis: Long): PersistedAppState {
        val rebooted = bootCount != null && currentBootCount != null && bootCount != currentBootCount
        if (!rebooted) return this
        return copy(
            bootCount = currentBootCount,
            stopwatches = stopwatches.map { it.stoppedAfterReboot(nowMillis) }
        )
    }

    companion object {
        const val CURRENT_VERSION = 1
    }
}
