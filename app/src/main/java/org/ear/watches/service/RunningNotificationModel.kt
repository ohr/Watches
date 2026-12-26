package org.ear.watches.service

import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.data.model.StopwatchUiState

/**
 * Platform-independent content of the ongoing "stopwatches running" notification.
 *
 * @property targetWatchId Watch the Lap/Stop actions apply to (same target as the volume keys).
 * @property targetName Display name of [targetWatchId].
 * @property runningCount Number of running watches.
 * @property totalCount Number of watches overall.
 * @property chronometerBaseMillis Wall-clock time at which the target's current run would have
 *   started, so a notification chronometer counts up the target's elapsed time on its own.
 * @property lastLapNumber Number of the target's last lap in the current run, if any.
 * @property lastLapMillis Duration of that last lap, if any.
 * @property prominent Shown with normal instead of low importance (setting).
 */
data class RunningNotificationModel(
    val targetWatchId: String,
    val targetName: String,
    val runningCount: Int,
    val totalCount: Int,
    val chronometerBaseMillis: Long,
    val lastLapNumber: Int?,
    val lastLapMillis: Long?,
    val prominent: Boolean = false
) {
    companion object {
        /**
         * Builds the notification content, or returns `null` when no watch is running or the
         * notification is disabled in the settings (the service then stops itself).
         *
         * @param nowNanos Current monotonic time (same clock as run start timestamps).
         * @param nowMillis Current wall-clock time.
         */
        fun from(state: StopwatchUiState, nowNanos: Long, nowMillis: Long): RunningNotificationModel? {
            if (!state.settings.showRunningNotification) return null
            // Minimized watches are timed by someone else: the notification shows visible ones only.
            val visible = state.visibleStopwatches
            val targetId = StopwatchItem.resolveTargetWatchId(visible, state.activeFocusedWatchId)
                ?: return null
            val target = visible.first { it.id == targetId }
            val lastLap = target.lastLap
            return RunningNotificationModel(
                targetWatchId = target.id,
                targetName = target.name,
                runningCount = visible.count { it.isRunning }, // visible ones only
                totalCount = visible.size,
                chronometerBaseMillis = nowMillis - target.getElapsedMillis(nowNanos),
                lastLapNumber = lastLap?.lapNumber,
                lastLapMillis = lastLap?.lapTimeMillis,
                prominent = state.settings.prominentRunningNotification
            )
        }
    }
}
