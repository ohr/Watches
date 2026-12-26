package org.ear.watches.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.ear.watches.session.SharedSessionController.Connection
import org.ear.watches.session.SharedSessionController.State
import org.ear.watches.session.transport.HostEndpoint
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private const val MS = 1_000_000L
private const val S = 1_000_000_000L

/**
 * Host and client controllers over [FakeNetwork] with virtual time. The client clock has a known
 * offset and drift relative to the host clock, so sync accuracy can be checked exactly.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@Timeout(value = 20, unit = TimeUnit.SECONDS)
class SharedSessionControllerTest {

    /** Host clock: virtual time in nanoseconds, starting at an arbitrary "boot" value. */
    private fun TestScope.hostClock(): () -> Long = { 1_000 * S + testScheduler.currentTime * MS }

    /** Client clock: booted 123.456789 s later than the host, running [driftPpm] slower. */
    private fun TestScope.clientClock(driftPpm: Double = 0.0): () -> Long = {
        val hostNow = 1_000 * S + testScheduler.currentTime * MS
        ((hostNow - 123_456_789_000L) * (1 - driftPpm * 1e-6)).toLong()
    }

    private class Setup(val network: FakeNetwork, val host: SharedSessionController, val client: SharedSessionController)

    private fun TestScope.setup(
        driftPpm: Double = 0.0,
        latency: (toHost: Boolean) -> Long = { 2 }
    ): Setup {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime }, latency)
        val hostClock = hostClock()
        val clientClock = clientClock(driftPpm)
        val host = SharedSessionController(
            transportFactory = { network.transport(hostClock) },
            deviceInfo = { DeviceInfo("host-id", "Host") },
            clock = hostClock,
            scope = backgroundScope
        )
        val client = SharedSessionController(
            transportFactory = { network.transport(clientClock) },
            deviceInfo = { DeviceInfo("client-id", "Client") },
            clock = clientClock,
            scope = backgroundScope
        )
        return Setup(network, host, client)
    }

    private suspend fun SharedSessionController.awaitClient(predicate: (State.Client) -> Boolean): State.Client =
        withTimeout(10.minutes) { state.first { it is State.Client && predicate(it) } as State.Client }

    private suspend fun SharedSessionController.hostSessionId(): String {
        assertTrue(host())
        return (state.value as State.Hosting).sessionId
    }

    @Test
    fun join_connectsAndCollectsAccurateSample() = runTest {
        // Jittery, asymmetric network: 1–15 ms each way.
        val random = Random(42)
        val s = setup(latency = { 1L + random.nextLong(15) })
        val sessionId = s.host.hostSessionId()

        s.client.join(sessionId)
        val state = s.client.awaitClient { it.samples.isNotEmpty() }

        assertTrue(state.connection is Connection.Connected)
        val hostState = s.host.state.first { it is State.Hosting && it.clients.isNotEmpty() } as State.Hosting
        assertEquals("Client", hostState.clients.single().device.deviceName)

        // Truth: host − client = 123.456789 s (no drift).
        val sample = state.samples.single()
        val error = abs(sample.offsetNanos - 123_456_789_000L)
        assertTrue(error <= sample.maxErrorNanos, "error $error > bound ${sample.maxErrorNanos}")
        assertTrue(error <= 2 * MS, "error ${error / 1e6} ms")
    }

    @Test
    fun periodicAndOnDemandSync_addSamples() = runTest {
        val s = setup()
        s.client.join(s.host.hostSessionId())
        s.client.awaitClient { it.samples.size == 1 }

        advanceTimeBy(21.seconds)
        s.client.awaitClient { it.samples.size == 2 }

        s.client.syncNow()
        val state = s.client.awaitClient { it.samples.size == 3 }
        // On demand: well before the next 20 s interval.
        assertTrue(state.samples[2].localTimeNanos - state.samples[1].localTimeNanos < 5 * S)
    }

    @Test
    fun drift_isEstimated_andConversionStaysAccurate() = runTest {
        val s = setup(driftPpm = 30.0)
        s.client.join(s.host.hostSessionId())
        val state = s.client.awaitClient { it.samples.size >= 8 } // ~2.5 min of samples

        val model = state.clockModel
        assertEquals(30.0, model.driftPpm!!, 3.0)
        // Convert "now" on the client clock and compare with the host clock.
        val clientNow = clientClock(30.0)()
        val hostNow = hostClock()()
        assertTrue(abs(model.toHostTime(clientNow)!! - hostNow) < 2 * MS)
    }

    @Test
    fun lostConnection_reconnects_andKeepsSamples() = runTest {
        val s = setup()
        s.client.join(s.host.hostSessionId())
        s.client.awaitClient { it.samples.size == 1 }

        // Walk out of range.
        s.network.reachable = false
        s.network.breakAllLinks()
        val away = s.client.awaitClient { it.connection is Connection.Disconnected }
        assertEquals(1, away.samples.size)
        advanceTimeBy(1.minutes)
        assertTrue((s.client.state.value as State.Client).connection !is Connection.Connected)

        // Back in range after the race.
        s.network.reachable = true
        val back = s.client.awaitClient { it.connection is Connection.Connected && it.samples.size >= 2 }
        assertEquals(2, back.samples.size)
    }

    @Test
    fun wrongSessionAtKnownEndpoint_isRejected_andRetriedOnlySlowly() = runTest {
        val s = setup()
        s.host.hostSessionId()
        val endpoint = (s.host.state.value as State.Hosting).endpoint as HostEndpoint.Wifi

        s.client.join("WRONG1", endpoint)
        val state = s.client.awaitClient { it.connection is Connection.Rejected }

        // The host never learns the code the client typed, only that it is not its session.
        assertEquals("Unknown session", (state.connection as Connection.Rejected).reason)
        advanceTimeBy(30.seconds)
        assertTrue((s.client.state.value as State.Client).connection is Connection.Rejected)
    }

    @Test
    fun unknownSession_isNotFound_andKeepsSearching() = runTest {
        val s = setup()
        s.host.hostSessionId()

        s.client.join("NOSUCH")
        val state = s.client.awaitClient { it.connection is Connection.Disconnected }

        assertEquals("Session not found", (state.connection as Connection.Disconnected).reason)
    }

    @Test
    fun leave_returnsToIdle_andHostSeesClientGo() = runTest {
        val s = setup()
        s.client.join(s.host.hostSessionId())
        s.client.awaitClient { it.samples.isNotEmpty() }
        s.host.state.first { it is State.Hosting && it.clients.isNotEmpty() }

        s.client.leave()

        assertEquals(State.Idle, s.client.state.value)
        s.host.state.first { it is State.Hosting && it.clients.isEmpty() }

        s.host.leave()
        assertEquals(State.Idle, s.host.state.value)
        assertTrue(s.host.host()) // can host again afterward
    }

    @Test
    fun host_withoutNetwork_reportsError() = runTest {
        val s = setup()
        s.network.reachable = false

        assertFalse(s.host.host())
        assertEquals(State.Idle, s.host.state.value)
        assertEquals("No network", s.host.lastError.value)
    }

    @Test
    fun counters_trackReconnectsAndFailedSyncs() = runTest {
        var dropReplies = false
        val s = setup(latency = { toHost -> if (!toHost && dropReplies) 5_000 else 2 })
        s.client.join(s.host.hostSessionId())
        s.client.awaitClient { it.samples.size == 1 && it.connections == 1 }

        // Replies slower than the 1 s ping timeout: the burst fails, the link stays up.
        dropReplies = true
        s.client.syncNow()
        s.client.awaitClient { it.failedSyncs == 1 }
        dropReplies = false

        s.network.breakAllLinks()
        val state = s.client.awaitClient { it.connections == 2 && it.samples.size >= 2 }
        assertEquals(1, state.failedSyncs)
    }

    @Test
    fun latencyLock_heldOnlyWhileInSession() = runTest {
        var held = 0
        val lock = object : SharedSessionController.LatencyLock {
            override fun acquire() { held++ }
            override fun release() { held-- }
        }
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        val clock = hostClock()
        val controller = SharedSessionController(
            transportFactory = { network.transport(clock) },
            deviceInfo = { DeviceInfo("id", "name") },
            clock = clock,
            scope = backgroundScope,
            latencyLock = lock
        )

        assertTrue(controller.host())
        assertEquals(1, held)
        controller.join("ABCDEF") // switching sessions does not stack locks
        assertEquals(1, held)
        controller.leave()
        assertEquals(0, held)
        controller.leave()
        assertEquals(0, held)

        network.reachable = false
        assertFalse(controller.host()) // failed start: no lock, back to idle
        assertEquals(0, held)
        assertEquals(State.Idle, controller.state.value)
    }

    @Test
    fun discoveryError_doesNotCrash_clientKeepsRetrying() = runTest {
        val s = setup()
        val sessionId = s.host.hostSessionId()
        s.network.discoveryError = java.io.IOException("NSD discovery failed: 4")

        s.client.join(sessionId)
        val failing = s.client.awaitClient { it.connection is Connection.Disconnected }
        assertEquals("NSD discovery failed: 4", (failing.connection as Connection.Disconnected).reason)

        s.network.discoveryError = SecurityException("Missing local network permission")
        advanceTimeBy(10.seconds)
        assertTrue((s.client.state.value as State.Client).connection is Connection.Disconnected)

        s.network.discoveryError = null
        s.client.awaitClient { it.connection is Connection.Connected && it.samples.isNotEmpty() }
    }

    @Test
    fun halfOpenConnection_isDetected_andTheClientReconnects() = runTest {
        val s = setup()
        s.client.join(s.host.hostSessionId())
        s.client.awaitClient { it.samples.size == 1 }

        // Host changes networks: the link looks open, but nothing gets through anymore.
        s.network.blackhole = true
        s.client.syncNow()
        val dead = s.client.awaitClient { it.connection is Connection.Disconnected }
        assertEquals("No answer from host", (dead.connection as Connection.Disconnected).reason)

        s.network.blackhole = false
        s.network.breakAllLinks() // the old half-open links are gone by now
        s.client.awaitClient { it.connection is Connection.Connected && it.connections == 2 }
    }

    @Test
    fun sessionIds_useUnambiguousCharacters() {
        repeat(200) {
            val id = SharedSessionController.newSessionId()
            assertEquals(6, id.length)
            assertTrue(id.none { it in "01ILO" }, id)
        }
    }
}
