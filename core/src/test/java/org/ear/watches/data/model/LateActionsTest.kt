package org.ear.watches.data.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class LateActionsTest {

    private val second = 1_000_000_000L
    private val started = StopwatchItem(id = "a", name = "Anna", pastelColorHex = 1).start(100 * second, 1_000L)

    @Test
    fun lapAt_onTime_isTheSameAsLap() {
        val expected = started.lap(110 * second).lap(125 * second)
        assertEquals(expected, started.lapAt(110 * second).lapAt(125 * second))
    }

    @Test
    fun lapAt_late_isSortedIn_andFollowingLapsAreRecalculated() {
        val inOrder = started.lap(110 * second).lap(125 * second).lap(130 * second)
        val late = started.lap(110 * second).lap(130 * second).lapAt(125 * second)
        assertEquals(inOrder, late)
    }

    @Test
    fun lapAt_twice_changesNothing() {
        val once = started.lapAt(110 * second)
        assertEquals(once, once.lapAt(110 * second))
    }

    @Test
    fun lapAt_afterStop_countsOnlyIfTakenBeforeTheStop() {
        val stopped = started.pause(130 * second)
        assertEquals(listOf(20 * second), stopped.lapAt(120 * second).currentRunLaps.map { it.totalTimeNanos })
        assertSame(stopped, stopped.lapAt(140 * second))
        assertEquals(30 * second, stopped.lapAt(120 * second).getElapsedNanos())
    }

    @Test
    fun lapAt_afterReset_goesIntoTheEarlierRun() {
        val reset = started.pause(130 * second).reset(131 * second)
        val late = reset.lapAt(120 * second)
        assertEquals(1, late.runs.first().laps.size)
        assertEquals(0, late.currentRunLaps.size)
    }

    @Test
    fun lapAt_beforeTheStart_isIgnored() {
        assertSame(started, started.lapAt(90 * second))
    }

    @Test
    fun lapAt_keepsTheStationOfOtherLaps() {
        val late = started.lap(120 * second, "dev", "200 m").lapAt(110 * second)
        assertEquals(listOf(null, "200 m"), late.currentRunLaps.map { it.sourceStation })
    }

    @Test
    fun pauseAt_usesTheGivenTime_butNeverBeforeTheLastLap() {
        assertEquals(20 * second, started.pauseAt(120 * second).getElapsedNanos())
        val afterLap = started.lap(130 * second).pauseAt(120 * second)
        assertFalse(afterLap.isRunning)
        assertEquals(30 * second, afterLap.getElapsedNanos())
    }

    @Test
    fun pauseAt_beforeTheCurrentRun_doesNotStopIt() {
        val newRun = started.pause(130 * second).reset(131 * second).start(200 * second, 2_000L)
        assertSame(newRun, newRun.pauseAt(120 * second))
    }

    @Test
    fun startAt_resumes_unlessARunHasEndedSince() {
        val stopped = started.pause(130 * second)
        assertSame(stopped, stopped.startAt(120 * second, 0L, nowNanos = 150 * second))
        val reset = stopped.reset(131 * second)
        assertSame(reset, reset.startAt(120 * second, 0L, nowNanos = 150 * second))

        val resumed = stopped.startAt(140 * second, 0L, nowNanos = 150 * second)
        assertEquals(40 * second, resumed.getElapsedNanos(150 * second))
    }

    @Test
    fun startAt_afterAReboot_ignoresRunEndsOfTheOldClock() {
        val stopped = started.pause(130 * second)
        assertEquals(true, stopped.startAt(20 * second, 0L, nowNanos = 21 * second).isRunning)
    }
}
