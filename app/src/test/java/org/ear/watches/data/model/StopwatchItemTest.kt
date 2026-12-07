package org.ear.watches.data.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit

@Timeout(value = 10, unit = TimeUnit.SECONDS)
class StopwatchItemTest {

    private val initialWatch = StopwatchItem(
        name = "Test Athlete",
        pastelColorHex = 0xFF90CAF9L
    )

    @Test
    fun start_newWatch_setsIsRunningAndCreatesInitialRun() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L)

        assertTrue(started.isRunning)
        assertEquals(1, started.runs.size)
        val activeRun = started.activeRun!!
        assertEquals(1, activeRun.runIndex)
        assertEquals(1_000_000_000L, activeRun.startTimeNanos)
        assertEquals(1_000L, activeRun.startTimeMillis)
        assertTrue(activeRun.isRunning)
        assertFalse(activeRun.isFinished)
    }

    @Test
    fun start_alreadyRunningWatch_returnsSameInstance() {
        val startedOnce = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L)
        val startedAgain = startedOnce.start(nowNanos = 2_000_000_000L, nowMillis = 2_000L)

        assertSame(startedOnce, startedAgain)
    }

    @Test
    fun start_stoppedWatch_resumesSameRunWithoutCountingThePause() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L)
            .lap(nowNanos = 3_000_000_000L)
        val paused = started.pause(nowNanos = 5_000_000_000L)

        // Paused for 2 s, then resumed.
        val resumed = paused.start(nowNanos = 7_000_000_000L, nowMillis = 7_000L)

        assertTrue(resumed.isRunning)
        assertEquals(1, resumed.runs.size)
        val run = resumed.runs[0]
        assertTrue(run.isRunning)
        assertEquals(1_000L, run.startTimeMillis) // wall-clock start of the run is kept
        assertEquals(1, run.laps.size)
        // Continues at 4 s, not at 0 and not at 6 s (pause excluded).
        assertEquals(4_000L, resumed.getElapsedMillis(nowNanos = 7_000_000_000L))
        assertEquals(5_000L, resumed.getElapsedMillis(nowNanos = 8_000_000_000L))
        assertEquals(5_000L, resumed.getTotalCumulativeMillis(nowNanos = 8_000_000_000L))

        // The next lap is measured from the previous one on the paused-adjusted clock: 2 s + 1 s.
        val lapped = resumed.lap(nowNanos = 8_000_000_000L)
        val lap2 = lapped.runs[0].laps[1]
        assertEquals(3_000_000_000L, lap2.lapTimeNanos)
        assertEquals(5_000_000_000L, lap2.totalTimeNanos)

        // Stopping again accumulates the whole run time.
        val pausedAgain = lapped.pause(nowNanos = 9_000_000_000L)
        assertEquals(6_000_000_000L, pausedAgain.runs[0].accumulatedNanos)
        assertEquals(6_000L, pausedAgain.getElapsedMillis())
    }

    @Test
    fun start_stoppedWatch_keepsRunNameUnlessANewOneIsGiven() {
        val paused = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L, runName = "Heat 1")
            .pause(nowNanos = 2_000_000_000L)

        assertEquals("Heat 1", paused.start(3_000_000_000L, 3_000L).runs[0].name)
        assertEquals("Final", paused.start(3_000_000_000L, 3_000L, runName = "Final").runs[0].name)
    }

    @Test
    fun start_watchAfterShortReset_activatesPreparedRun() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L)
        val resetWatch = started.reset(nowNanos = 5_000_000_000L)

        assertFalse(resetWatch.isRunning)
        assertEquals(2, resetWatch.runs.size)
        assertTrue(resetWatch.runs.last().isUnstarted)

        val restarted = resetWatch.start(nowNanos = 8_000_000_000L, nowMillis = 8_000L)

        assertTrue(restarted.isRunning)
        assertEquals(2, restarted.runs.size)
        val activeRun = restarted.activeRun!!
        assertEquals(2, activeRun.runIndex)
        assertEquals(8_000_000_000L, activeRun.startTimeNanos)
        assertEquals(8_000L, activeRun.startTimeMillis)
    }

    @Test
    fun pause_runningWatch_stopsWatchAndCalculatesAccumulatedNanos() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L)
        val paused = started.pause(nowNanos = 6_000_000_000L)

        assertFalse(paused.isRunning)
        assertEquals(1, paused.runs.size)
        val activeRun = paused.activeRun!!
        assertEquals(6_000_000_000L, activeRun.endTimeNanos)
        assertTrue(activeRun.isFinished)
        assertFalse(activeRun.isRunning)
        assertEquals(5_000_000_000L, activeRun.accumulatedNanos)
        assertEquals(5000L, paused.getElapsedMillis(nowNanos = 6_000_000_000L))
    }

    @Test
    fun pause_notRunningWatch_returnsSameInstance() {
        val paused = initialWatch.pause(nowNanos = 1_000_000_000L)

        assertSame(initialWatch, paused)
    }

    @Test
    fun lap_runningWatch_recordsLapsWithCorrectDeltaAndTotalTime() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 0L)
        val lap1 = started.lap(nowNanos = 5_000_000_000L)
        val lap2 = lap1.lap(nowNanos = 11_000_000_000L)

        val laps = lap2.currentRunLaps
        assertEquals(2, laps.size)

        assertEquals(1, laps[0].lapNumber)
        assertEquals(4_000_000_000L, laps[0].lapTimeNanos)
        assertEquals(4_000_000_000L, laps[0].totalTimeNanos)
        assertNull(laps[0].lapDeltaNanos)

        assertEquals(2, laps[1].lapNumber)
        assertEquals(6_000_000_000L, laps[1].lapTimeNanos)
        assertEquals(10_000_000_000L, laps[1].totalTimeNanos)
        assertEquals(2_000_000_000L, laps[1].lapDeltaNanos)
    }

    @Test
    fun lap_notRunningWatch_returnsSameInstance() {
        val lapped = initialWatch.lap(nowNanos = 1_000_000_000L)

        assertSame(initialWatch, lapped)
    }

    @Test
    fun reset_runningWatch_finalizesActiveRunAndPreparesNewRun() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L)
        val resetWatch = started.reset(nowNanos = 5_000_000_000L)

        assertFalse(resetWatch.isRunning)
        assertEquals(2, resetWatch.runs.size)
        assertEquals(4_000_000_000L, resetWatch.runs[0].accumulatedNanos)
        assertTrue(resetWatch.runs[1].isUnstarted)

        assertEquals(0L, resetWatch.getElapsedMillis(nowNanos = 5_000_000_000L))
        assertEquals(4000L, resetWatch.getTotalCumulativeMillis(nowNanos = 5_000_000_000L))
    }

    @Test
    fun reset_stoppedWatchWithCompletedRun_resetsDisplayTimeAndPreparesNewSession() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 0L)
        val paused = started.pause(nowNanos = 4_000_000_000L)
        val resetWatch = paused.reset(nowNanos = 4_000_000_000L)

        assertFalse(resetWatch.isRunning)
        assertEquals(0L, resetWatch.getElapsedMillis(nowNanos = 4_000_000_000L))
        assertEquals(3000L, resetWatch.getTotalCumulativeMillis(nowNanos = 4_000_000_000L))
    }

    @Test
    fun timestampsOfExactlyZero_areStoredAsOneNanosecond_soRunsStayStartedAndFinished() {
        // 0 means "not set"; on another device's clock (shared sessions) a real time can be 0.
        val started = initialWatch.start(nowNanos = 0L, nowMillis = 0L)
        assertTrue(started.activeRun!!.isStarted)
        assertTrue(started.activeRun!!.isRunning)

        val reset = initialWatch.start(nowNanos = -5_000_000_000L, nowMillis = 0L).reset(nowNanos = 0L)
        assertTrue(reset.runs.first().isFinished)

        val prepared = reset.start(nowNanos = 0L, nowMillis = 0L)
        assertTrue(prepared.activeRun!!.isRunning)
    }

    @Test
    fun reset_alreadyPreparedWatch_doesNotDuplicatePreparedSessions() {
        val started = initialWatch.start(nowNanos = 0L, nowMillis = 0L)
        val resetOnce = started.reset(nowNanos = 2_000_000_000L)
        val resetTwice = resetOnce.reset(nowNanos = 2_000_000_000L)

        assertEquals(resetOnce.runs.size, resetTwice.runs.size)
    }

    @Test
    fun resetFull_clearsAllRunsAndHistory() {
        val started = initialWatch.start(nowNanos = 0L, nowMillis = 0L)
        val lapped = started.lap(nowNanos = 2_000_000_000L)
        val paused = lapped.pause(nowNanos = 5_000_000_000L)

        val resetFullWatch = paused.resetFull()

        assertFalse(resetFullWatch.isRunning)
        assertTrue(resetFullWatch.runs.isEmpty())
        assertTrue(resetFullWatch.allLaps.isEmpty())
        assertEquals(0L, resetFullWatch.getElapsedMillis(nowNanos = 5_000_000_000L))
        assertEquals(0L, resetFullWatch.getTotalCumulativeMillis(nowNanos = 5_000_000_000L))
    }

    @Test
    fun start_withRunName_assignsCustomRunName() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L, runName = "Warm-up")

        assertEquals("Warm-up", started.activeRun?.name)
        assertEquals("Warm-up", started.activeRun?.getDisplayName("Run 1"))
    }

    @Test
    fun updateActiveRunName_updatesNameOfActiveSession() {
        val started = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L)
        val updated = started.updateActiveRunName("Heat 1")

        assertEquals("Heat 1", updated.activeRun?.name)
    }

    @Test
    fun updateRunName_updatesSpecificSessionByIndex() {
        val started1 = initialWatch.start(nowNanos = 1_000_000_000L, nowMillis = 1_000L, runName = "Run 1 Name")
        val paused1 = started1.pause(nowNanos = 5_000_000_000L).reset(nowNanos = 5_000_000_000L)
        val started2 = paused1.start(nowNanos = 6_000_000_000L, nowMillis = 6_000L, runName = "Run 2 Name")

        val updated = started2.updateRunName(runIndex = 1, newName = "Warm-up Final")

        assertEquals("Warm-up Final", updated.runs[0].name)
        assertEquals("Run 2 Name", updated.runs[1].name)
    }

    @Test
    fun sortStopwatches_none_preservesOriginalOrder() {
        val w1 = StopwatchItem(name = "Charlie", pastelColorHex = 1L)
        val w2 = StopwatchItem(name = "Alice", pastelColorHex = 2L)
        val w3 = StopwatchItem(name = "Bob", pastelColorHex = 3L)

        val sorted = StopwatchItem.sortStopwatches(listOf(w1, w2, w3), AppAutoSortOption.NONE)

        assertEquals(listOf("Charlie", "Alice", "Bob"), sorted.map { it.name })
    }

    @Test
    fun sortStopwatches_byFastestLap_ordersZeroLapsFirstThenExpectedNextLapTime() {
        val w1 = StopwatchItem(name = "Slow Lap", pastelColorHex = 1L)
            .start(0L, 0L).lap(10_000_000_000L)
        val w2 = StopwatchItem(name = "Fast Lap", pastelColorHex = 2L)
            .start(0L, 0L).lap(4_000_000_000L)
        val w3 = StopwatchItem(name = "Zero Laps", pastelColorHex = 3L)
            .start(0L, 0L)

        val sorted = StopwatchItem.sortStopwatches(listOf(w1, w2, w3), AppAutoSortOption.BY_FASTEST_LAP)

        assertEquals(listOf("Zero Laps", "Fast Lap", "Slow Lap"), sorted.map { it.name })
    }

    @Test
    fun sortStopwatches_byName_sortsAlphabeticallyCaseInsensitive() {
        val w1 = StopwatchItem(name = "charlie", pastelColorHex = 1L)
        val w2 = StopwatchItem(name = "Alice", pastelColorHex = 2L)
        val w3 = StopwatchItem(name = "bob", pastelColorHex = 3L)

        val sorted = StopwatchItem.sortStopwatches(listOf(w1, w2, w3), AppAutoSortOption.BY_NAME)

        assertEquals(listOf("Alice", "bob", "charlie"), sorted.map { it.name })
    }

    @Test
    fun repeatedShortResets_doNotGrowRunHistory() {
        var watch = StopwatchItem(name = "A", pastelColorHex = 1L)
            .start(1_000_000_000L, 1L)
            .pause(2_000_000_000L)
        repeat(5) { watch = watch.reset(3_000_000_000L + it) }

        // One finished run plus a single prepared (unstarted) run, regardless of how often reset is pressed.
        assertEquals(2, watch.runs.size)
        assertTrue(watch.runs.last().isUnstarted)

        // Starting reuses the prepared run instead of appending another one.
        watch = watch.start(4_000_000_000L, 2L)
        assertEquals(2, watch.runs.size)
        assertEquals(4_000_000_000L, watch.activeRun!!.startTimeNanos)
    }

    @Test
    fun lap_onStoppedWatch_isNoOp() {
        val idle = StopwatchItem(name = "A", pastelColorHex = 1L)
        assertEquals(idle, idle.lap(5_000_000_000L))

        val paused = idle.start(1_000_000_000L, 1L).pause(2_000_000_000L)
        assertEquals(paused, paused.lap(5_000_000_000L))
    }

    @Test
    fun defaultPalette_containsOnlyPastelColors() {
        // Every channel of a pastel tone is reasonably light (guards against typos like 0xFFF48F11).
        StopwatchItem.DEFAULT_PASTEL_COLORS.forEach { argb ->
            val channels = listOf((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
            assertTrue(channels.min() >= 0x80, "Not pastel: ${argb.toString(16)}")
        }
    }

    @Test
    fun legacyJsonWithIsFocusedField_stillDecodes() {
        val legacy = """{"id":"x","name":"Old","pastelColorHex":1,"isRunning":false,"runs":[],"isFocused":true}"""
        val decoded = lenientJson.decodeFromString(StopwatchItem.serializer(), legacy)
        assertEquals("Old", decoded.name)
    }

    private companion object {
        val lenientJson = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    }

    @Test
    fun runQueries_effectiveRunsDataDeletionAndLiveRun() {
        val fresh = StopwatchItem(name = "A", pastelColorHex = 1L)
        assertTrue(fresh.effectiveRuns.isEmpty())
        assertFalse(fresh.hasRunData)
        assertFalse(fresh.hasTimeInCurrentRun)

        val running = fresh.start(1_000_000_000L, 1L).lap(3_000_000_000L)
        val run = running.runs.single()
        assertEquals(listOf(run), running.effectiveRuns)
        assertTrue(running.hasRunData)
        assertFalse(running.canDeleteRuns) // not while running
        assertTrue(running.isLiveRun(run))
        assertEquals(1, running.lastLap?.lapNumber)

        val stopped = running.pause(4_000_000_000L)
        assertTrue(stopped.canDeleteRuns)
        assertFalse(stopped.isLiveRun(stopped.runs.single()))
        assertTrue(stopped.hasTimeInCurrentRun)
    }
}
