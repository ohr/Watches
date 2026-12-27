package org.ear.watches.data.model

import androidx.compose.runtime.Stable
import org.ear.watches.remote.RemoteWatches
import kotlin.time.Duration

/**
 * The primary UI state holding the entire configuration and data payload for the app.
 * Contains the list of active stopwatches, user settings, the currently focused watch (if any),
 * and dialog visibility flags.
 *
 * @property session Set while this device takes part in shared watches (see [SessionUiInfo]).
 * @property minimizedWatchIds Watches shown as a title row only, at the end of the list. Local to
 *   this device (in shared watches, too: not synchronized).
 */
@Stable
data class StopwatchUiState(
    val stopwatches: List<StopwatchItem> = emptyList(),
    val settings: AppSettings = AppSettings(),
    val activeFocusedWatchId: String? = null,
    val showHelpDialog: Boolean = false,
    val showAboutDialog: Boolean = false,
    val pendingImportPayload: StopwatchFilePayload? = null,
    val session: SessionUiInfo? = null,
    val minimizedWatchIds: Set<String> = emptySet()
) {
    /** Watches not minimized: focus, volume keys and the notification only act on these. */
    val visibleStopwatches: List<StopwatchItem>
        get() = if (minimizedWatchIds.isEmpty()) stopwatches else stopwatches.filterNot { it.id in minimizedWatchIds }

    fun isMinimized(id: String): Boolean = id in minimizedWatchIds

    fun watch(id: String): StopwatchItem? = stopwatches.find { it.id == id }

    val anyRunning: Boolean get() = stopwatches.any { it.isRunning }

    /**
     * How often running times must be redrawn: often while one of them still shows tenths (its
     * time since the last lap is the shortest time shown), else for whole seconds.
     */
    fun refreshInterval(nowNanos: Long): Duration {
        val showsTenths = stopwatches.any { it.isRunning && showsTenthsWhileRunning(it, nowNanos) }
        return if (showsTenths) AppPrecision.TENTHS.refreshInterval else AppPrecision.SECONDS.refreshInterval
    }

    private fun showsTenthsWhileRunning(watch: StopwatchItem, nowNanos: Long): Boolean =
        settings.timePrecision.whileRunning(watch.getMillisSinceLastLap(nowNanos)) != AppPrecision.SECONDS

    /** Volume keys and the notification act on visible (not minimized) watches only. */
    val anyVisibleRunning: Boolean get() = visibleStopwatches.any { it.isRunning }

    val runningCount: Int get() = stopwatches.count { it.isRunning }

    /** Some watch has recorded time or laps (something to share). */
    val hasRunData: Boolean get() = stopwatches.any { it.hasRunData }

    /** The runs of all watches can be deleted: none is running, and there are runs. */
    val canDeleteAllRuns: Boolean get() = !anyRunning && stopwatches.any { it.runs.isNotEmpty() }

    val runningWatchIds: List<String> get() = stopwatches.filter { it.isRunning }.map { it.id }

    val stoppedWatchIds: List<String> get() = stopwatches.filterNot { it.isRunning }.map { it.id }

    /** The ongoing notification (and the foreground service behind it) is wanted. */
    val wantsRunningNotification: Boolean get() = settings.showRunningNotification && anyVisibleRunning

    /** Tiles can be dragged into another order: manual order, and this device may edit the list. */
    val canReorderWatches: Boolean get() = settings.usesManualOrder && canEditWatches

    /** Adding, removing, renaming and reordering watches: locally and on the host, not on clients. */
    val canEditWatches: Boolean get() = session?.isHost != false

    /** Naming runs is not shared between devices yet, so it is off during shared watches. */
    val canNameRuns: Boolean get() = session == null

    /** An import would replace the shared watches, so it is off during shared watches. */
    val canImport: Boolean get() = session == null

    /** What the Wear OS remote shows: the visible watches, and which one is expected next. */
    fun toRemoteWatches(namePrefix: String? = null): RemoteWatches =
        RemoteWatches.of(visibleStopwatches, activeFocusedWatchId, settings.timePrecision)
            .copy(
                totalWatches = stopwatches.size, canAddWatches = canEditWatches, namePrefix = namePrefix,
                lapHoldSeconds = settings.lapHoldSeconds
            )

    // ---- Transitions: each returns the new state, sorted and with a valid focus ---------------

    /**
     * Sorted per the settings (minimized watches at the end) and focused on [preferredFocus] if
     * that is visible, else on the watch predicted next.
     */
    fun arranged(preferredFocus: String? = activeFocusedWatchId): StopwatchUiState {
        // A minimized watch never has the focus.
        val focus = preferredFocus?.takeUnless { isMinimized(it) }
            ?: StopwatchItem.calculateNextFocusedWatchId(visibleStopwatches, activeFocusedWatchId?.takeUnless { isMinimized(it) })
        return copy(
            stopwatches = StopwatchItem.arrangeStopwatches(stopwatches, settings.autoSortOption, minimizedWatchIds),
            activeFocusedWatchId = focus
        )
    }

    /** The watches changed by timing ([transform]): sorted again, and the focus follows the prediction. */
    fun withWatches(transform: (List<StopwatchItem>) -> List<StopwatchItem>): StopwatchUiState {
        val updated = copy(stopwatches = transform(stopwatches))
        val visible = updated.visibleStopwatches
        val currentFocus = activeFocusedWatchId?.takeIf { id -> visible.any { it.id == id } }
        return updated.copy(
            stopwatches = StopwatchItem.arrangeStopwatches(updated.stopwatches, settings.autoSortOption, minimizedWatchIds),
            activeFocusedWatchId = StopwatchItem.calculateNextFocusedWatchId(visible, currentFocus)
        )
    }

    fun withWatch(id: String, transform: (StopwatchItem) -> StopwatchItem): StopwatchUiState =
        withWatches { list -> list.map { if (it.id == id) transform(it) else it } }

    fun withAllWatches(transform: (StopwatchItem) -> StopwatchItem): StopwatchUiState =
        withWatches { list -> list.map(transform) }

    /** [added] at the end; without a focus so far, the first of them gets it. */
    fun withAddedWatches(added: List<StopwatchItem>): StopwatchUiState {
        if (added.isEmpty()) {
            return this
        }
        val focus = activeFocusedWatchId ?: added.first().id
        return copy(stopwatches = stopwatches + added, activeFocusedWatchId = focus).arranged(focus)
    }

    /** Without watch [id]; if it had the focus, the next visible watch gets it. */
    fun withoutWatch(id: String): StopwatchUiState {
        val remaining = copy(stopwatches = stopwatches.filterNot { it.id == id }, minimizedWatchIds = minimizedWatchIds - id)
        val focus = activeFocusedWatchId.takeUnless { it == id }
            ?: StopwatchItem.calculateNextFocusedWatchId(remaining.visibleStopwatches)
        return remaining.copy(activeFocusedWatchId = focus).arranged(focus)
    }

    fun withoutWatches(): StopwatchUiState =
        copy(stopwatches = emptyList(), activeFocusedWatchId = null, minimizedWatchIds = emptySet())

    /** Watch [id] minimized (or shown again); it loses the focus either way. */
    fun withMinimizedToggled(id: String): StopwatchUiState {
        val minimized = if (isMinimized(id)) minimizedWatchIds - id else minimizedWatchIds + id
        val focus = activeFocusedWatchId.takeUnless { it == id }
        return copy(minimizedWatchIds = minimized, activeFocusedWatchId = focus).arranged(focus)
    }

    fun withFocus(id: String): StopwatchUiState = copy(activeFocusedWatchId = id).arranged(id)

    /**
     * A watch may be dragged from [fromIndex] to [toIndex]: manual order only, and only among the
     * visible watches (minimized ones stay at the end).
     */
    fun canMove(fromIndex: Int, toIndex: Int): Boolean {
        val visibleCount = visibleStopwatches.size
        return settings.usesManualOrder &&
            fromIndex != toIndex &&
            fromIndex in 0 until visibleCount &&
            toIndex in 0 until visibleCount
    }

    /** The order after moving the watch at [fromIndex] to [toIndex] (see [canMove]). */
    fun orderAfterMove(fromIndex: Int, toIndex: Int): List<StopwatchItem> =
        stopwatches.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }

    fun withMoved(fromIndex: Int, toIndex: Int): StopwatchUiState {
        if (!canMove(fromIndex, toIndex)) {
            return this
        }
        return copy(stopwatches = orderAfterMove(fromIndex, toIndex))
    }

    /** New settings; with another auto sort the watches are sorted again. */
    fun withSettings(settings: AppSettings): StopwatchUiState {
        val updated = copy(settings = settings)
        if (settings.autoSortOption == this.settings.autoSortOption) {
            return updated
        }
        return updated.arranged()
    }

    fun withSettings(change: AppSettings.() -> AppSettings): StopwatchUiState = withSettings(settings.change())

    /**
     * The saved state put back after a restart. Watches the user created while it was loading
     * are kept; the saved focus applies only if that watch still exists.
     */
    fun mergedWith(saved: PersistedAppState): StopwatchUiState {
        val savedIds = saved.stopwatches.mapTo(HashSet()) { it.id }
        val combined = saved.stopwatches + stopwatches.filterNot { it.id in savedIds }
        val focus = saved.focusedWatchId?.takeIf { id -> combined.any { it.id == id } } ?: activeFocusedWatchId
        return copy(
            stopwatches = combined,
            activeFocusedWatchId = focus,
            minimizedWatchIds = minimizedWatchIds + saved.minimizedWatchIds
        ).arranged(focus)
    }

    /** The watches of a backup replace all watches. */
    fun withImportReplacing(imported: List<StopwatchItem>): StopwatchUiState {
        val focus = StopwatchItem.calculateNextFocusedWatchId(imported)
        return copy(
            stopwatches = imported,
            activeFocusedWatchId = focus,
            pendingImportPayload = null,
            minimizedWatchIds = emptySet()
        ).arranged(focus)
    }

    /** The watches of a backup are added to the existing ones. */
    fun withImportAppended(imported: List<StopwatchItem>): StopwatchUiState {
        val combined = stopwatches + imported
        val focus = activeFocusedWatchId ?: StopwatchItem.calculateNextFocusedWatchId(combined)
        return copy(stopwatches = combined, activeFocusedWatchId = focus, pendingImportPayload = null).arranged(focus)
    }

    /** What is saved to survive a restart. */
    fun toPersistedState(): PersistedAppState = PersistedAppState(
        focusedWatchId = activeFocusedWatchId,
        stopwatches = stopwatches,
        minimizedWatchIds = minimizedWatchIds.toList()
    )
}

/** Shared watches as far as the UI needs to know: whether this device is the host. */
@Stable
data class SessionUiInfo(val isHost: Boolean)
