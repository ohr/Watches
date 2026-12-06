package org.ear.watches.session.protocol

import org.ear.watches.data.model.StopwatchItem
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val S = 1_000_000_000L

class RosterMessagesTest {

    private fun watch(n: Int, runs: Int, lapsPerRun: Int): StopwatchItem {
        var w = StopwatchItem(id = "w$n", name = "Athlete $n", pastelColorHex = 1)
        var t = 1 * S
        repeat(runs) {
            w = w.start(t, 0)
            repeat(lapsPerRun) { t += S; w = w.lap(t) }
            t += S
            w = w.pause(t).reset(t)
        }
        return w
    }

    @Test
    fun smallRoster_isOneMessage() {
        val messages = SessionMessage.rosterMessages(5, listOf(watch(1, 1, 3), watch(2, 1, 3)))
        assertEquals(1, messages.size)
        assertEquals(Triple(0, 1, 2), Triple(messages[0].part, messages[0].parts, messages[0].watches.size))
    }

    @Test
    fun largeRoster_isSplitWithoutSplittingWatches_andEveryPartFitsTheLimit() {
        val watches = (1..20).map { watch(it, 1, 200) }
        val messages = SessionMessage.rosterMessages(7, watches, maxBytes = 64 * 1024)

        assertTrue(messages.size > 1)
        assertEquals(watches.map { it.id }, messages.flatMap { it.watches }.map { it.id })
        messages.forEachIndexed { i, m ->
            assertEquals(i, m.part)
            assertEquals(messages.size, m.parts)
            assertEquals(7, m.version)
            assertTrue(SessionMessage.encode(m).size <= 64 * 1024 + 1024)
        }
    }

    @Test
    fun singleWatchTooLarge_keepsOnlyItsLastRun() {
        val huge = watch(1, runs = 10, lapsPerRun = 100)
        val sent = SessionMessage.rosterMessages(1, listOf(huge), maxBytes = 16 * 1024).single().watches.single()
        assertEquals(1, sent.runs.size)
        assertEquals(huge.runs.last(), sent.runs.single())
    }

    @Test
    fun splitRoster_roundTrips() {
        val messages = SessionMessage.rosterMessages(2, (1..10).map { watch(it, 1, 100) }, maxBytes = 32 * 1024)
        messages.forEach { assertEquals(it, SessionMessage.decode(SessionMessage.encode(it))) }
    }
}
