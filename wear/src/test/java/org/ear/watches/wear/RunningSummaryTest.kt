package org.ear.watches.wear

import org.ear.watches.remote.RemoteWatch
import org.ear.watches.remote.WristState
import org.ear.watches.remote.WristWatch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RunningSummaryTest {

    private fun watch(id: String, startedAt: Long?, isTimeKnown: Boolean = true) = WristWatch(
        RemoteWatch(id, id, 0L, startedAt != null, startedAt ?: 0L, 0L, 0, null, null, startedAt != null), isTimeKnown
    )

    private fun state(vararg watches: WristWatch, next: String? = null) =
        WristState(watches = watches.toList(), nextWatchId = next, isLoaded = true)

    @Test
    fun showsTheOneExpectedNext_elseTheFirstStarted() {
        val watches = arrayOf(watch("anna", 200), watch("ben", 100), watch("chris", null))
        assertEquals("ben +1", RunningSummary.of(state(*watches))?.title)
        assertEquals("anna +1", RunningSummary.of(state(*watches, next = "anna"))?.title)
        assertEquals("ben +1", RunningSummary.of(state(*watches, next = "chris"))?.title)
    }

    @Test
    fun nothingRunning_orTimeUnknown_isNull() {
        assertNull(RunningSummary.of(state(watch("anna", null))))
        assertNull(RunningSummary.of(state(watch("anna", 100, isTimeKnown = false))))
    }

    @Test
    fun aSmallClockCorrection_changesNothing_aNewStartDoes() {
        val first = TileContent.of(state(watch("anna", 1_000_000_000)))
        assertEquals(first, TileContent.of(state(watch("anna", 1_005_000_000)), first))
        assertNotEquals(first, TileContent.of(state(watch("anna", 3_000_000_000)), first))
    }
}
