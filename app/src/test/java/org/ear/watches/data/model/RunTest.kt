package org.ear.watches.data.model

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit

@Timeout(value = 10, unit = TimeUnit.SECONDS)
class RunTest {

    @Test
    fun domainHelpers_defaultUnstartedSession() {
        val run = Run(runIndex = 1)

        assertTrue(run.isUnstarted)
        assertFalse(run.isStarted)
        assertFalse(run.isRunning)
        assertFalse(run.isFinished)
        assertEquals(0L, run.accumulatedMillis)
    }

    @Test
    fun domainHelpers_activeRunningSession() {
        val run = Run(
            runIndex = 1,
            startTimeNanos = 1_000_000_000L,
            startTimeMillis = 1_000L,
        )

        assertFalse(run.isUnstarted)
        assertTrue(run.isStarted)
        assertTrue(run.isRunning)
        assertFalse(run.isFinished)
    }

    @Test
    fun domainHelpers_finishedSession() {
        val run = Run(
            runIndex = 1,
            startTimeNanos = 1_000_000_000L,
            endTimeNanos = 6_000_000_000L,
            accumulatedNanos = 5_000_000_000L,
            startTimeMillis = 1_000L
        )

        assertFalse(run.isUnstarted)
        assertTrue(run.isStarted)
        assertFalse(run.isRunning)
        assertTrue(run.isFinished)
        assertEquals(5000L, run.accumulatedMillis)
    }

    @Test
    fun getDisplayName_returnsCustomNameOrFallback() {
        val unnamedRun = Run(runIndex = 1)
        assertEquals("Run 1", unnamedRun.getDisplayName("Run 1"))

        val blankNamedRun = Run(runIndex = 1, name = "   ")
        assertEquals("Run 1", blankNamedRun.getDisplayName("Run 1"))

        val customNamedRun = Run(runIndex = 1, name = "Warm-up")
        assertEquals("Warm-up", customNamedRun.getDisplayName("Run 1"))
    }

    @Test
    fun dataAndWallClockTimes() {
        val empty = Run(runIndex = 1)
        val justStarted = Run(runIndex = 1, startTimeNanos = 5L, startTimeMillis = 10_000L)
        val finished = Run(runIndex = 1, startTimeNanos = 5L, endTimeNanos = 9L, accumulatedNanos = 2_500_000_000L, startTimeMillis = 10_000L)

        assertFalse(empty.hasData)
        assertTrue(justStarted.hasData)
        assertFalse(justStarted.hasRecordedTime)
        assertTrue(finished.hasRecordedTime)

        assertEquals(null, empty.startedAtMillis)
        assertEquals(10_000L, justStarted.startedAtMillis)
        assertEquals(null, justStarted.endedAtMillis)
        assertEquals(12_500L, finished.endedAtMillis)
        assertEquals(null, finished.copy(startTimeMillis = 0L).endedAtMillis)
    }
}
