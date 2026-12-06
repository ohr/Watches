package org.ear.watches.diagnostics

import org.ear.watches.data.model.AppSettings
import org.ear.watches.data.model.StopwatchUiState

/**
 * The `info.txt` of a diagnostic report. Contains no personal data: settings are listed one by
 * one (not the proposed athlete and run names), watches only as counts.
 */
object DiagnosticInfo {

    data class Device(
        val appVersion: String,
        val manufacturer: String,
        val model: String,
        val androidRelease: String,
        val sdkInt: Int,
        /** Further facts about the environment, one per line (locale, screen, permissions …). */
        val environment: List<String> = emptyList()
    )

    fun describe(device: Device, state: StopwatchUiState, session: String?): String = buildString {
        appendLine("Coach Stopwatch ${device.appVersion}")
        appendLine("Device: ${device.manufacturer} ${device.model}, Android ${device.androidRelease} (API ${device.sdkInt})")
        device.environment.forEach { appendLine(it) }
        appendLine()
        appendLine("Settings:")
        settingsLines(state.settings).forEach { appendLine("  $it") }
        appendLine()
        val watches = state.stopwatches
        appendLine(
            "Watches: ${watches.size}, running ${watches.count { it.isRunning }}, " +
                "minimized ${state.minimizedWatchIds.size}"
        )
        appendLine()
        appendLine("Shared watches: ${session ?: "not active"}")
    }

    /** The settings in one line each, without names. */
    fun settingsLines(s: AppSettings): List<String> = listOf(
        "sound=${s.soundEnabled}, haptics=${s.hapticsEnabled}, volumeKeys=${s.hardwareVolumeKeysEnabled}",
        "precision=${s.timePrecision}, runningPrecision=${s.runningDisplayPrecision}, autoSort=${s.autoSortOption}",
        "language=${s.language}, theme=${s.themeMode}, fontSize=${s.fontSizeScale}, dynamicColor=${s.useDynamicColor}",
        "keepScreenOn=${s.keepScreenOnWhileRunning}, notification=${s.showRunningNotification}, " +
            "prominentNotification=${s.prominentRunningNotification}",
        "sharedWatches=${s.sharedWatchesEnabled}, diagnosticLog=${s.diagnosticLogEnabled}"
    )
}
