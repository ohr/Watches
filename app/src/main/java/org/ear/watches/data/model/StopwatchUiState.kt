package org.ear.watches.data.model

import androidx.compose.runtime.Stable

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
    val pendingImportPayload: StopwatchBackupPayload? = null,
    val session: SessionUiInfo? = null,
    val minimizedWatchIds: Set<String> = emptySet()
) {
    /** Watches not minimized: focus, volume keys and the notification only act on these. */
    val visibleStopwatches: List<StopwatchItem>
        get() = if (minimizedWatchIds.isEmpty()) stopwatches else stopwatches.filterNot { it.id in minimizedWatchIds }

    fun isMinimized(id: String): Boolean = id in minimizedWatchIds

    /** Adding, removing, renaming and reordering watches: locally and on the host, not on clients. */
    val canEditWatches: Boolean get() = session?.isHost != false

    /** Naming runs is not shared between devices yet, so it is off during shared watches. */
    val canNameRuns: Boolean get() = session == null

    /** An import would replace the shared watches, so it is off during shared watches. */
    val canImport: Boolean get() = session == null
}

/** Shared watches as far as the UI needs to know: whether this device is the host. */
@Stable
data class SessionUiInfo(val isHost: Boolean)
