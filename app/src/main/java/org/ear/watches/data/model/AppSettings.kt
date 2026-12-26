package org.ear.watches.data.model

import androidx.compose.runtime.Stable
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/**
 * User-configurable settings for the application.
 * Controls preferences like haptics, volume key behavior, display precision, language, and theme.
 * Designed to be serialized and persisted using DataStore.
 */
@OptIn(ExperimentalSerializationApi::class)
@Stable
@Serializable
data class AppSettings(
    val soundEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val hardwareVolumeKeysEnabled: Boolean = true,
    val timePrecision: AppPrecision = AppPrecision.TENTHS,
    val language: AppLanguage = AppLanguage.SYSTEM,
    val autoSortOption: AppAutoSortOption = AppAutoSortOption.NONE,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM_DEFAULT,
    val fontSizeScale: AppFontSize = AppFontSize.NORMAL,
    /** Watches as compact rows instead of wide tiles (more watches fit on the screen). */
    val compactTiles: Boolean = false,
    val keepScreenOnWhileRunning: Boolean = true,
    val useDynamicColor: Boolean = true,
    val showRunningNotification: Boolean = true,
    /**
     * Shows the running notification with normal importance (status bar icon, top of the
     * list, still silent) instead of low importance (only in the collapsed "silent" section).
     */
    val prominentRunningNotification: Boolean = false,
    /** Writes a diagnostic log for bug reports (test phase); see `diagnostics/Diagnostics`. */
    val diagnosticLogEnabled: Boolean = false,
    /**
     * Enables sharing a timing session with other devices (proposal #19). Off by default: when
     * off, no session controls are shown and no network or nearby-device features are used.
     */
    val sharedWatchesEnabled: Boolean = false,
    /** Name of this device's station in shared watches (e.g. "200 m"); blank = device name. */
    val stationName: String = "",
    val proposedAthleteNames: List<String> = emptyList(),
    /** Saved as "proposedSessionNames" by older versions (a run used to be called a session). */
    @JsonNames("proposedSessionNames")
    val proposedRunNames: List<String> = emptyList()
) {
    fun withProposedAthleteName(name: String): AppSettings =
        if (name in proposedAthleteNames) {
            this
        } else {
            copy(proposedAthleteNames = proposedAthleteNames + name)
        }

    fun withoutProposedAthleteName(name: String): AppSettings = copy(proposedAthleteNames = proposedAthleteNames - name)

    fun withProposedRunName(name: String): AppSettings =
        if (name in proposedRunNames) {
            this
        } else {
            copy(proposedRunNames = proposedRunNames + name)
        }

    fun withoutProposedRunName(name: String): AppSettings = copy(proposedRunNames = proposedRunNames - name)

    /** The watches keep the order the user gave them (no automatic sorting). */
    val usesManualOrder: Boolean get() = autoSortOption.isManualOrder
}
