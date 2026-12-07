package org.ear.watches.data.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** State queries that the model classes offer instead of callers combining their fields. */
class ModelQueriesTest {

    private fun lap(number: Int, lapMillis: Long, station: String? = null, provisional: Boolean = false) =
        LapRecord(number, lapMillis * 1_000_000, number * lapMillis * 1_000_000, sourceStation = station, provisional = provisional)

    @Test
    fun run_bestLap_deltas_andSourceInfo() {
        val run = Run(runIndex = 1, laps = listOf(lap(1, 70_000), lap(2, 65_000), lap(3, 68_000)))

        assertEquals(2, run.bestLap?.lapNumber)
        assertNull(run.lapDeltaMillis(0))
        assertEquals(-5_000L, run.lapDeltaMillis(1))
        assertFalse(run.hasLapSourceInfo)
        assertTrue(run.copy(laps = listOf(lap(1, 70_000, provisional = true))).hasLapSourceInfo)
        assertNull(Run(runIndex = 1).bestLap)
    }

    @Test
    fun watch_lapsFromStations() {
        val local = StopwatchItem(name = "A", pastelColorHex = 1L, runs = listOf(Run(1, laps = listOf(lap(1, 60_000)))))
        val shared = local.copy(runs = listOf(Run(1, laps = listOf(lap(1, 60_000, station = "200 m")))))

        assertFalse(local.hasLapsFromStations)
        assertTrue(shared.hasLapsFromStations)
    }

    @Test
    fun uiState_runningQueries_notification_andReordering() {
        val stopped = StopwatchItem(id = "s", name = "S", pastelColorHex = 1L)
        val running = StopwatchItem(id = "r", name = "R", pastelColorHex = 1L).start(1_000L, 1L)
        val state = StopwatchUiState(stopwatches = listOf(stopped, running))

        assertTrue(state.anyRunning)
        assertEquals(1, state.runningCount)
        assertEquals(listOf("r"), state.runningWatchIds)
        assertEquals(listOf("s"), state.stoppedWatchIds)
        assertEquals(running, state.watch("r"))
        assertTrue(state.wantsRunningNotification)

        val runningMinimized = state.copy(minimizedWatchIds = setOf("r"))
        assertTrue(runningMinimized.anyRunning)
        assertFalse(runningMinimized.anyVisibleRunning)
        assertFalse(runningMinimized.wantsRunningNotification)

        assertTrue(state.canReorderWatches)
        assertFalse(state.copy(settings = AppSettings(autoSortOption = AppAutoSortOption.BY_NAME)).canReorderWatches)
        assertFalse(state.copy(session = SessionUiInfo(isHost = false)).canReorderWatches)
    }

    @Test
    fun enums_fromStoredValues() {
        assertEquals(AppAutoSortOption.BY_NAME, AppAutoSortOption.fromStored("by_name"))
        assertEquals(AppAutoSortOption.BY_NAME, AppAutoSortOption.fromStored("BY_NAME"))
        assertEquals(AppAutoSortOption.NONE, AppAutoSortOption.fromStored("unknown"))
        assertEquals(AppLanguage.GERMAN, AppLanguage.fromLanguageTag("de"))
        assertEquals(AppLanguage.SYSTEM, AppLanguage.fromLanguageTag("xx"))
        assertEquals(AppLanguage.FRENCH, AppLanguage.fromName("FRENCH"))
        assertNull(AppPrecision.fromName(null))
    }
}
