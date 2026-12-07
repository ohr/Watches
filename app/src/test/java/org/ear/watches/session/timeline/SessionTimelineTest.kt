package org.ear.watches.session.timeline

import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.sync.ClockModel
import org.ear.watches.session.sync.SyncSample
import org.ear.watches.session.timeline.SessionEvent.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val MS = 1_000_000L
private const val S = 1_000_000_000L

class SessionTimelineTest {

    private val anna = StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1)
    private val ben = StopwatchItem(id = "ben", name = "Ben", pastelColorHex = 2)

    /** Host timeline with Anna and Ben. Host clock = master clock. */
    private fun host() = SessionTimeline("host").apply { editRoster { listOf(anna, ben) } }

    private fun SessionTimeline.hostRecord(type: Type, watch: String, at: Long, station: String = "Start") =
        recordOwn(type, watch, at, at, true, 0, station)

    /** An event from another device, already converted to master time. */
    private fun remote(device: String, seq: Long, type: Type, watch: String, hostTime: Long, station: String, rev: Int = 0) =
        SessionEvent(device, seq, rev, type, watch, localTimeNanos = -1, hostTimeNanos = hostTime, final = true,
            wallClockMillis = 0, station = station)

    private fun SessionTimeline.onHost() = project(0L) { it.localTimeNanos }

    @Test
    fun rosterParts_outOfBounds_areIgnored_andPendingVersionsAreCapped() {
        val client = SessionTimeline("client")
        assertFalse(client.applyRosterPart(1, 0, Int.MAX_VALUE, listOf(anna)))
        // Many unfinished versions do not pile up; the newest one still completes.
        for (version in 1L..100L) {
            client.applyRosterPart(version, 0, 2, listOf(anna))
        }
        assertTrue(client.applyRosterPart(100, 1, 2, listOf(ben)))
        assertEquals(listOf("anna", "ben"), client.roster.map { it.id })
    }

    @Test
    fun lapsFromSeveralDevices_areMergedInTimeOrder_andRenumbered() {
        val timeline = host()
        timeline.hostRecord(Type.START, "anna", 100 * S)
        timeline.merge(listOf(remote("finish", 0, Type.LAP, "anna", 200 * S, "Finish")))
        // Arrives later but happened earlier: must become lap 1.
        timeline.merge(listOf(remote("200m", 0, Type.LAP, "anna", 130 * S, "200 m")))

        val laps = timeline.onHost().first { it.id == "anna" }.currentRunLaps

        assertEquals(listOf(1, 2), laps.map { it.lapNumber })
        assertEquals(listOf(30 * S, 70 * S), laps.map { it.lapTimeNanos })
        assertEquals(listOf(30 * S, 100 * S), laps.map { it.totalTimeNanos })
        assertEquals(listOf("200 m", "Finish"), laps.map { it.sourceStation })
        assertEquals(listOf("200m", "finish"), laps.map { it.sourceDeviceId })
        assertEquals(40 * S, laps[1].lapDeltaNanos)
    }

    @Test
    fun lapsAreProvisionalUntilTheirTimeIsFinal() {
        val timeline = host()
        timeline.hostRecord(Type.START, "anna", 100 * S)
        timeline.merge(listOf(remote("c", 0, Type.LAP, "anna", 130 * S, "200 m").copy(final = false)))
        assertTrue(timeline.onHost().first { it.id == "anna" }.currentRunLaps.single().provisional)

        timeline.merge(listOf(remote("c", 0, Type.LAP, "anna", 130 * S, "200 m", rev = 1)))
        assertFalse(timeline.onHost().first { it.id == "anna" }.currentRunLaps.single().provisional)
    }

    @Test
    fun earliestStartAndEarliestStopWin() {
        val timeline = host()
        timeline.merge(listOf(remote("b", 0, Type.START, "anna", 10 * S + 5 * MS, "B")))
        timeline.hostRecord(Type.START, "anna", 10 * S, station = "A")
        timeline.merge(listOf(remote("b", 1, Type.STOP, "anna", 70 * S + 20 * MS, "B")))
        timeline.hostRecord(Type.STOP, "anna", 70 * S, station = "A")

        val run = timeline.onHost().first { it.id == "anna" }.activeRun!!

        assertEquals(60 * S, run.accumulatedNanos)
        assertEquals("A", run.startedBy)
        assertEquals("A", run.stoppedBy)
    }

    @Test
    fun runningWatch_clientView_matchesHostElapsed() {
        val timeline = host()
        timeline.hostRecord(Type.START, "anna", 1_000 * S)
        // Client clock = host clock − 300 s.
        val client = SessionTimeline("client")
        client.applyRoster(timeline.rosterVersion, timeline.roster)
        client.merge(timeline.allEvents)

        val onClient = client.project(hostToLocalOffset = 300 * S) { null }.first { it.id == "anna" }

        assertTrue(onClient.isRunning)
        // At host time 1_010 s = client time 710 s, 10 s have elapsed.
        assertEquals(10 * S, onClient.getElapsedNanos(710 * S))
    }

    @Test
    fun baselineRunsFromBeforeTheSession_areShiftedToClientClock_evenBelowZero() {
        // Anna was started on the host at host time 50 s, before the session existed.
        val runningAnna = anna.start(50 * S, 0)
        val timeline = SessionTimeline("host").apply { editRoster { listOf(runningAnna) } }
        val client = SessionTimeline("client").apply { applyRoster(timeline.rosterVersion, timeline.roster) }

        // Client booted 100 s after the host: its clock is 100 s behind, so the start is at −50 s.
        val onClient = client.project(hostToLocalOffset = 100 * S) { null }.single()

        assertTrue(onClient.isRunning)
        assertEquals(-50 * S, onClient.activeRun!!.startTimeNanos)
        assertEquals(70 * S, onClient.getElapsedNanos(20 * S))
    }

    @Test
    fun ownEvents_useOwnClockModel_andGetNewRevisionsWhenItImproves() {
        val client = SessionTimeline("client").apply { applyRoster(1, listOf(anna)) }
        client.merge(listOf(remote("host", 0, Type.START, "anna", 100 * S, "Start")))
        // Lap at client time 50 s, before any sync: no master time yet.
        val lap = client.recordOwn(Type.LAP, "anna", 50 * S, null, false, 0, "200 m")
        assertNull(lap.hostTimeNanos)

        // Sync: host − client = 80 s (one sample, before the lap → not final).
        val early = ClockModel(listOf(SyncSample(40 * S, 80 * S, 2 * MS)))
        val first = client.refreshOwnHostTimes(early).single()
        assertEquals(130 * S, first.hostTimeNanos)
        assertEquals(1, first.rev)
        assertFalse(first.final)

        // Unchanged model: nothing to resend.
        assertTrue(client.refreshOwnHostTimes(early).isEmpty())

        // A sample after the lap brackets it: final, and slightly corrected by interpolation.
        val bracketed = ClockModel(listOf(SyncSample(40 * S, 80 * S, 2 * MS), SyncSample(60 * S, 80 * S + 2 * MS, 2 * MS)))
        val second = client.refreshOwnHostTimes(bracketed).single()
        assertTrue(second.final)
        assertEquals(130 * S + 1 * MS, second.hostTimeNanos)
        assertEquals(2, second.rev)

        val lapOnClient = client.project(80 * S + 2 * MS) { bracketed.toHostTime(it.localTimeNanos) }
            .single().currentRunLaps.single()
        assertEquals(30 * S + 1 * MS, lapOnClient.totalTimeNanos)
    }

    @Test
    fun merge_keepsHighestRevision_andIgnoresEchoesOfOwnEvents() {
        val timeline = host()
        assertEquals(1, timeline.merge(listOf(remote("c", 0, Type.LAP, "anna", 5 * S, "C", rev = 1))).size)
        assertTrue(timeline.merge(listOf(remote("c", 0, Type.LAP, "anna", 4 * S, "C", rev = 0))).isEmpty())
        assertEquals(1, timeline.merge(listOf(remote("c", 0, Type.LAP, "anna", 6 * S, "C", rev = 2))).size)
        assertEquals(6 * S, timeline.allEvents.single().hostTimeNanos)

        val own = timeline.hostRecord(Type.START, "ben", 1 * S)
        assertTrue(timeline.merge(listOf(own.copy(rev = 9, hostTimeNanos = 0))).isEmpty())
    }

    @Test
    fun clientWithoutSync_showsRosterWithoutTiming() {
        val client = SessionTimeline("client").apply { applyRoster(1, listOf(anna.start(5 * S, 0))) }
        val shown = client.project(hostToLocalOffset = null) { null }.single()
        assertEquals("Anna", shown.name)
        assertFalse(shown.isRunning)
        assertTrue(shown.runs.isEmpty())
    }

    @Test
    fun clientWithoutSync_showsItsOwnActionsOnItsLocalClock() {
        val client = SessionTimeline("client").apply { applyRoster(1, listOf(anna, ben)) }
        client.recordOwn(Type.START, "anna", 10 * S, null, false, 0, "200 m")
        client.recordOwn(Type.LAP, "anna", 14 * S, null, false, 0, "200 m")
        // Another device's event cannot be placed without a sync yet.
        client.merge(listOf(remote("host", 0, Type.START, "ben", 5 * S, "Start")))

        val shown = client.project(hostToLocalOffset = null) { null }

        val annaShown = shown.first { it.id == "anna" }
        assertTrue(annaShown.isRunning)
        assertEquals(4 * S, annaShown.currentRunLaps.single().totalTimeNanos)
        assertFalse(shown.first { it.id == "ben" }.isRunning)
    }

    @Test
    fun eventIds_areUniquePerTimeline_soRejoiningDoesNotReuseThem() {
        val first = SessionTimeline("client").recordOwn(Type.LAP, "anna", 1, null, false, 0, "x")
        val second = SessionTimeline("client").recordOwn(Type.LAP, "anna", 1, null, false, 0, "x")
        assertTrue(first.id != second.id)

        // Events of this device from an earlier join come back from the host and are kept.
        val rejoined = SessionTimeline("client")
        assertEquals(1, rejoined.merge(listOf(first.copy(hostTimeNanos = 7 * S, final = true))).size)
        assertTrue(rejoined.ownEvents.isEmpty()) // not converted or resent by this join
    }

    @Test
    fun splitRoster_isAppliedOnceAllPartsArrived_inAnyOrder() {
        val client = SessionTimeline("client")
        assertFalse(client.applyRosterPart(3, part = 1, parts = 2, watches = listOf(ben)))
        assertTrue(client.roster.isEmpty())
        assertTrue(client.applyRosterPart(3, part = 0, parts = 2, watches = listOf(anna)))
        assertEquals(listOf("anna", "ben"), client.roster.map { it.id })
        // A late part of an older version changes nothing.
        assertFalse(client.applyRosterPart(2, part = 0, parts = 2, watches = emptyList()))
    }

    @Test
    fun roster_olderVersionsAreIgnored_andEventsOfRemovedWatchesAreNotShown() {
        val client = SessionTimeline("client")
        assertTrue(client.applyRoster(2, listOf(anna, ben)))
        assertFalse(client.applyRoster(1, listOf(anna)))
        client.merge(listOf(remote("host", 0, Type.START, "ben", 1 * S, "Start")))
        assertTrue(client.applyRoster(3, listOf(anna)))

        assertEquals(listOf("anna"), client.project(0L) { null }.map { it.id })
    }

    @Test
    fun resetStartsNewRun_andResetFullClearsHistory() {
        val timeline = host()
        timeline.hostRecord(Type.START, "anna", 1 * S)
        timeline.hostRecord(Type.STOP, "anna", 11 * S)
        timeline.hostRecord(Type.RESET, "anna", 12 * S)
        timeline.hostRecord(Type.START, "anna", 20 * S)
        assertEquals(2, timeline.onHost().first { it.id == "anna" }.runs.size)

        timeline.hostRecord(Type.RESET_FULL, "anna", 30 * S)
        assertTrue(timeline.onHost().first { it.id == "anna" }.runs.isEmpty())
    }

    @Test
    fun lapBeforeStart_isIgnored() {
        val timeline = host()
        timeline.merge(listOf(remote("c", 0, Type.LAP, "anna", 5 * S, "C")))
        timeline.hostRecord(Type.START, "anna", 10 * S)
        assertTrue(timeline.onHost().first { it.id == "anna" }.currentRunLaps.isEmpty())
    }
}
