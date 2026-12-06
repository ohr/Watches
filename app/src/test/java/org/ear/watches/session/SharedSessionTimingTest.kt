package org.ear.watches.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.SharedSessionController.Connection
import org.ear.watches.session.SharedSessionController.State
import org.ear.watches.session.timeline.SessionEvent.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val MS = 1_000_000L
private const val S = 1_000_000_000L

/**
 * Timing data across host and client controllers over [FakeNetwork] with virtual time: the
 * client clock is offset by 123 s and runs 30 ppm slow, so every time must go through the sync.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Timeout(value = 30, unit = TimeUnit.SECONDS)
class SharedSessionTimingTest {

    private val anna = StopwatchItem(id = "anna", name = "Anna", pastelColorHex = 1)
    private val ben = StopwatchItem(id = "ben", name = "Ben", pastelColorHex = 2)

    private fun TestScope.hostClock(): () -> Long = { 1_000 * S + testScheduler.currentTime * MS }
    private fun TestScope.clientClock(): () -> Long = {
        ((1_000 * S + testScheduler.currentTime * MS - 123 * S) * (1 - 30e-6)).toLong()
    }

    private class Setup(val network: FakeNetwork, val host: SharedSessionController, val client: SharedSessionController)

    private suspend fun TestScope.connected(
        roster: List<StopwatchItem> = listOf(anna, ben),
        latency: (toHost: Boolean) -> Long = { 3 }
    ): Setup {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime }, latency)
        val hostClock = hostClock()
        val clientClock = clientClock()
        val host = SharedSessionController(
            { network.transport(hostClock) }, { DeviceInfo("host-id", "Start") }, hostClock, backgroundScope,
            rosterProvider = { roster }
        )
        val client = SharedSessionController(
            { network.transport(clientClock) }, { DeviceInfo("client-id", "200 m") }, clientClock, backgroundScope
        )
        assertTrue(host.host())
        client.join((host.state.value as State.Hosting).sessionId)
        withTimeout(1.minutes) {
            client.state.first { it is State.Client && it.connection is Connection.Connected && it.samples.isNotEmpty() }
            client.watches.first { it?.watches?.size == roster.size }
        }
        return Setup(network, host, client)
    }

    private suspend fun SharedSessionController.awaitWatch(id: String, predicate: (StopwatchItem) -> Boolean): StopwatchItem =
        withTimeout(10.minutes) { watches.first { view -> view?.watches?.firstOrNull { it.id == id }?.let(predicate) == true } }!!.watches
            .first { it.id == id }

    @Test
    fun clientGetsRoster_andSeesHostStartWithCorrectElapsedTime() = runTest {
        val s = connected()
        assertEquals(listOf("Anna", "Ben"), s.client.watches.value!!.watches.map { it.name })

        s.host.record(Type.START, listOf("anna"), hostClock()(), 0)
        val onClient = s.client.awaitWatch("anna") { it.isRunning }

        advanceTimeBy(10.seconds)
        val elapsedOnClient = onClient.getElapsedNanos(clientClock()())
        val elapsedOnHost = s.host.watches.value!!.watches.first { it.id == "anna" }.getElapsedNanos(hostClock()())
        assertTrue(abs(elapsedOnClient - elapsedOnHost) < 2 * MS, "client ${elapsedOnClient / 1e6} vs host ${elapsedOnHost / 1e6} ms")
        assertEquals("Start", onClient.activeRun!!.startedBy)
    }

    @Test
    fun clientLap_reachesHost_withAccurateTime_andBecomesFinal() = runTest {
        val s = connected()
        val startAt = hostClock()()
        s.host.record(Type.START, listOf("anna"), startAt, 0)
        s.client.awaitWatch("anna") { it.isRunning }
        advanceTimeBy(42.seconds)

        val trueLapHostTime = hostClock()()
        s.client.record(Type.LAP, listOf("anna"), clientClock()(), 0)

        val lap = s.host.awaitWatch("anna") { it.currentRunLaps.isNotEmpty() }.currentRunLaps.single()
        assertEquals("200 m", lap.sourceStation)
        assertEquals("client-id", lap.sourceDeviceId)
        assertTrue(abs(lap.totalTimeNanos - (trueLapHostTime - startAt)) < 2 * MS)

        // The sync shortly after the lap makes it final.
        withTimeout(1.minutes) { s.client.stats.first { it.ownEvents == 1 && it.ownProvisional == 0 } }
    }

    @Test
    fun lapsTakenOutOfRange_arriveAfterReconnecting_inTheRightOrder() = runTest {
        val s = connected()
        val startAt = hostClock()()
        s.host.record(Type.START, listOf("anna"), startAt, 0)
        s.client.awaitWatch("anna") { it.isRunning }

        s.network.reachable = false
        s.network.breakAllLinks()
        advanceTimeBy(30.seconds)
        val lap1 = hostClock()() - startAt
        s.client.record(Type.LAP, listOf("anna"), clientClock()(), 0)
        advanceTimeBy(31.seconds)
        val lap2 = hostClock()() - startAt
        s.client.record(Type.LAP, listOf("anna"), clientClock()(), 0)
        // Meanwhile the host recorded a lap of its own between the two client laps (15 s ago).
        val hostLapAt = hostClock()() - startAt - 15 * S
        s.host.record(Type.LAP, listOf("anna"), hostClock()() - 15 * S, 0)

        // Client sees its own laps right away, even offline.
        assertEquals(2, s.client.watches.value!!.watches.first { it.id == "anna" }.currentRunLaps.size)
        assertEquals(1, s.host.watches.value!!.watches.first { it.id == "anna" }.currentRunLaps.size)

        // Back in range after the race.
        advanceTimeBy(2.minutes)
        s.network.reachable = true
        val laps = s.host.awaitWatch("anna") { it.currentRunLaps.size == 3 }.currentRunLaps

        assertEquals(listOf("200 m", "Start", "200 m"), laps.map { it.sourceStation })
        assertEquals(listOf(1, 2, 3), laps.map { it.lapNumber })
        val expected = listOf(lap1, hostLapAt, lap2)
        laps.zip(expected).forEach { (lap, truth) ->
            assertTrue(abs(lap.totalTimeNanos - truth) < 3 * MS, "lap ${lap.lapNumber}: ${lap.totalTimeNanos / 1e6} vs ${truth / 1e6} ms")
        }
        // And the client ends up with the same merged result.
        val clientLaps = s.client.awaitWatch("anna") { it.currentRunLaps.size == 3 }.currentRunLaps
        assertEquals(laps.map { it.sourceStation }, clientLaps.map { it.sourceStation })
    }

    @Test
    fun hostRosterEdits_reachClients_clientEditsAreIgnored() = runTest {
        val s = connected()

        s.host.editRoster { it + StopwatchItem(id = "cara", name = "Cara", pastelColorHex = 3) }
        withTimeout(1.minutes) { s.client.watches.first { view -> view?.watches?.any { it.name == "Cara" } == true } }

        s.client.editRoster { emptyList() }
        advanceTimeBy(5.seconds)
        assertEquals(3, s.host.watches.value!!.watches.size)
        assertEquals(3, s.client.watches.value!!.watches.size)
    }

    @Test
    fun hostStartsWithItsCurrentWatches_includingARunningOne() = runTest {
        val running = anna.start(hostClock()() - 5 * S, 0)
        val s = connected(roster = listOf(running, ben))

        val onClient = s.client.watches.first { view -> view?.watches?.first()?.isRunning == true }!!.watches.first()
        assertTrue(abs(onClient.getElapsedNanos(clientClock()()) - running.getElapsedNanos(hostClock()())) < 2 * MS)
    }

    @Test
    fun leavingAndRejoining_newLapsStillReachTheHost_andEarlierOnesComeBack() = runTest {
        val s = connected()
        val sessionId = (s.host.state.value as State.Hosting).sessionId
        s.host.record(Type.START, listOf("anna"), hostClock()(), 0)
        s.client.awaitWatch("anna") { it.isRunning }
        advanceTimeBy(10.seconds)
        s.client.record(Type.LAP, listOf("anna"), clientClock()(), 0)
        s.host.awaitWatch("anna") { it.currentRunLaps.size == 1 }

        s.client.leave()
        s.client.join(sessionId)
        // The lap from the first join comes back from the host.
        s.client.awaitWatch("anna") { it.currentRunLaps.size == 1 }
        advanceTimeBy(10.seconds)
        s.client.record(Type.LAP, listOf("anna"), clientClock()(), 0)

        // Event IDs of the second join must not collide with the first: the host gets lap 2.
        val laps = s.host.awaitWatch("anna") { it.currentRunLaps.size == 2 }.currentRunLaps
        assertEquals(listOf("200 m", "200 m"), laps.map { it.sourceStation })
        s.client.awaitWatch("anna") { it.currentRunLaps.size == 2 }
    }

    @Test
    fun largeHistory_isSentInSeveralRosterParts() = runTest {
        // About 2 MB of history: far more than one frame (1 MiB) may carry.
        val heavy = (1..40).map { n ->
            var watch = StopwatchItem(id = "w$n", name = "Athlete $n", pastelColorHex = 1).start(1 * S, 0)
            repeat(300) { lap -> watch = watch.lap((2 + lap) * S) }
            watch.pause(400 * S)
        }
        val s = connected(roster = heavy)

        val onClient = s.client.watches.value!!.watches
        assertEquals(40, onClient.size)
        assertEquals(300, onClient.last().allLaps.size)
    }

    @Test
    fun hostEndsSession_clientIsToldAndLeaves_andItsLastLapStillReachesTheHost() = runTest {
        // Client → host takes 50 ms: the last lap is still on its way when the host ends.
        val s = connected(latency = { toHost -> if (toHost) 50 else 3 })
        s.host.record(Type.START, listOf("anna"), hostClock()(), 0)
        s.client.awaitWatch("anna") { it.isRunning }
        advanceTimeBy(10.seconds)

        s.client.record(Type.LAP, listOf("anna"), clientClock()(), 0)
        s.host.leave()

        // The host waited for the client's last events before stopping.
        val hostFinal = s.host.watches.value!!
        assertEquals(false, hostFinal.active)
        assertEquals(1, hostFinal.watches.first { it.id == "anna" }.currentRunLaps.size)
        assertEquals(State.Idle, s.host.state.value)

        // The client was told, left, and keeps its watches.
        withTimeout(1.minutes) { s.client.endedByHost.first { it == "Start" } }
        withTimeout(1.minutes) { s.client.state.first { it == State.Idle } }
        val clientFinal = s.client.watches.value!!
        assertEquals(false, clientFinal.active)
        assertEquals(1, clientFinal.watches.first { it.id == "anna" }.currentRunLaps.size)
        s.client.consumeEndedNotice()
        assertNull(s.client.endedByHost.value)
    }

    @Test
    fun clientOutOfRangeWhenTheHostEnds_learnsAboutItWhenBack() = runTest {
        val s = connected()
        s.network.reachable = false
        s.network.breakAllLinks()
        s.client.state.first { it is State.Client && it.connection !is Connection.Connected }

        s.host.leave() // no client connected: ends at once, keeps answering the code

        advanceTimeBy(2.minutes)
        s.network.reachable = true
        withTimeout(1.minutes) { s.client.endedByHost.first { it == "Start" } }
        withTimeout(1.minutes) { s.client.state.first { it == State.Idle } }
    }

    @Test
    fun endedCode_isNoLongerAnsweredAfterSomeTime() = runTest {
        val s = connected()
        s.network.reachable = false
        s.network.breakAllLinks()
        s.host.leave()

        advanceTimeBy(16.minutes)
        s.network.reachable = true
        advanceTimeBy(1.minutes)
        val state = s.client.state.value as State.Client
        assertEquals("Session not found", (state.connection as Connection.Disconnected).reason)
        assertNull(s.client.endedByHost.value)
    }

    @Test
    fun switchingSharedWatchesOff_endsTheSession_withoutAnythingKeptRunning() = runTest {
        val s = connected()
        s.network.reachable = false
        s.network.breakAllLinks()

        s.host.shutdown()

        s.network.reachable = true
        advanceTimeBy(1.minutes)
        val state = s.client.state.value as State.Client
        assertEquals("Session not found", (state.connection as Connection.Disconnected).reason)
    }

    @Test
    fun stationNames_givenWhenHostingAndJoining_markRunsLapsAndDevices() = runTest {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime }, { 3 })
        val hostClock = hostClock()
        val clientClock = clientClock()
        val host = SharedSessionController(
            { network.transport(hostClock) }, { DeviceInfo("host-id", "Pixel 8 Pro") }, hostClock, backgroundScope,
            rosterProvider = { listOf(anna) }
        )
        val client = SharedSessionController(
            { network.transport(clientClock) }, { DeviceInfo("client-id", "SM-X700") }, clientClock, backgroundScope
        )
        assertTrue(host.host(stationName = "  Start "))
        client.join((host.state.value as State.Hosting).sessionId, stationName = "Ziel")
        withTimeout(1.minutes) {
            client.state.first { it is State.Client && it.connection is Connection.Connected && it.samples.isNotEmpty() }
        }
        val connected = (client.state.value as State.Client).connection as Connection.Connected
        assertEquals("Start", connected.host.deviceName)
        assertEquals("Ziel", (host.state.first { it is State.Hosting && it.clients.isNotEmpty() } as State.Hosting).clients.single().device.deviceName)

        host.record(Type.START, listOf("anna"), hostClock(), 0)
        client.awaitWatch("anna") { it.isRunning }
        advanceTimeBy(10.seconds)
        client.record(Type.LAP, listOf("anna"), clientClock(), 0)
        val watch = host.awaitWatch("anna") { it.currentRunLaps.isNotEmpty() }
        assertEquals("Start", watch.activeRun!!.startedBy)
        assertEquals("Ziel", watch.currentRunLaps.single().sourceStation)
    }

    @Test
    fun joining_replacesWatches_andLeavingEndsTheSessionView() = runTest {
        val s = connected()
        assertEquals(2, s.client.watches.value!!.watches.size)

        s.client.leave()

        // The final watches stay (inactive): the device keeps them as local watches.
        assertEquals(false, s.client.watches.value!!.active)
        assertEquals(2, s.client.watches.value!!.watches.size)
        assertEquals(State.Idle, s.client.state.value)
    }
}
