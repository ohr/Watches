package org.ear.watches.session.protocol

import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.timeline.SessionEvent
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
        val messages = SessionMessage.rosterMessages(7, watches)

        assertTrue(messages.size > 1)
        assertEquals(watches.map { it.id }, messages.flatMap { it.watches }.map { it.id })
        messages.forEachIndexed { i, m ->
            assertEquals(i, m.part)
            assertEquals(messages.size, m.parts)
            assertEquals(7, m.version)
            assertTrue(SessionMessage.encode(m).size <= SessionMessage.MAX_MESSAGE_BYTES)
        }
    }

    @Test
    fun hugeWatch_isSplitIntoFragments_andReassembledCompletely() {
        // 10 runs, the last one with 600 laps: far more than one message may carry.
        val runs = watch(1, runs = 9, lapsPerRun = 50).runs
        var long = StopwatchItem(id = "w1", name = "Athlete 1", pastelColorHex = 1, runs = runs).start(10_000 * S, 0)
        repeat(600) { long = long.lap((10_001 + it) * S) }
        val messages = SessionMessage.rosterMessages(3, listOf(long, watch(2, 1, 3)))

        assertTrue(messages.size > 1)
        messages.forEach { assertTrue(SessionMessage.encode(it).size <= SessionMessage.MAX_MESSAGE_BYTES, "${SessionMessage.encode(it).size}") }
        val merged = SessionMessage.mergeRosterFragments(messages.flatMap { it.watches })
        assertEquals(listOf(long, watch(2, 1, 3)), merged)
        assertEquals((1..600).toList(), merged.first().runs.last().laps.map { it.lapNumber })
    }

    @Test
    fun manyEvents_areSplitIntoMessagesBelowTheLimit() {
        val events = (0 until 1_000L).map { seq ->
            SessionEvent("device-$seq", seq, 3, SessionEvent.Type.LAP, "watch-$seq", seq, seq, true, seq, "Station $seq")
        }
        val messages = SessionMessage.eventMessages(events)
        assertTrue(messages.size > 1)
        messages.forEach { assertTrue(SessionMessage.encode(it).size <= SessionMessage.MAX_MESSAGE_BYTES) }
        assertEquals(events, messages.flatMap { it.events })
    }

    @Test
    fun splitRoster_roundTrips() {
        val messages = SessionMessage.rosterMessages(2, (1..10).map { watch(it, 1, 100) }, maxBytes = 32 * 1024)
        messages.forEach { assertEquals(it, SessionMessage.decode(SessionMessage.encode(it))) }
    }
}
