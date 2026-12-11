package org.ear.watches.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.session.protocol.KeyExchange
import org.ear.watches.session.protocol.SessionLimits
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.session.transport.IncomingMessage
import org.ear.watches.session.transport.PeerLink
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Nobody on the network can read the session, tie up the host, or slip in data on behalf of
 * another device; implausible data from a device that knows the code is dropped or cleaned.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionHardeningTest {

    private val code = "ABC234"
    private val self = DeviceInfo("dev-1", "Pixel")

    private class Setup(val network: FakeNetwork, val clock: () -> Long) {
        val eventsFromClients = mutableListOf<SessionEvent>()
    }

    private fun TestScope.setup(): Setup {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        return Setup(network) { testScheduler.currentTime * 1_000_000 }
    }

    private suspend fun TestScope.startHost(s: Setup): SessionHost {
        val hosted = s.network.transport(s.clock).startHosting(code)
        val host = SessionHost(
            code, DeviceInfo("dev-0", "Host"), s.clock, backgroundScope,
            onClientEvents = { events -> s.eventsFromClients += events; events }
        )
        host.serve(hosted)
        return host
    }

    private suspend fun connect(s: Setup): PeerLink {
        val transport = s.network.transport(s.clock)
        return transport.connect(transport.discover(code, Duration.ZERO)!!)
    }

    /** Remembers every payload that went over the wire to this side. */
    private class RecordingLink(private val inner: PeerLink) : PeerLink by inner {
        val received = mutableListOf<ByteArray>()
        override val incoming: Flow<IncomingMessage> = inner.incoming.onEach { received += it.payload }
    }

    private fun event(deviceId: String, seq: Long = 1, station: String = "200 m") = SessionEvent(
        deviceId = deviceId, seq = seq, type = SessionEvent.Type.LAP, watchId = "w1",
        localTimeNanos = 1_000, hostTimeNanos = 1_000, final = true, wallClockMillis = 1, station = station
    )

    @Test
    fun afterTheHandshake_nothingIsReadableOnTheWire() = runTest {
        val s = setup()
        val host = startHost(s)
        val link = RecordingLink(connect(s))
        val received = mutableListOf<SessionMessage>()
        SyncClient(link, self, code, s.clock, backgroundScope) { received += it }.handshake()

        host.broadcast(SessionMessage.Roster(1, listOf(StopwatchItem(id = "w1", name = "Anna Secret", pastelColorHex = 1))))
        advanceTimeBy(1.seconds)

        assertEquals("Anna Secret", (received.single() as SessionMessage.Roster).watches.single().name)
        assertFalse(link.received.any { it.decodeToString().contains("Anna") })
        assertFalse(link.received.any { it.decodeToString().contains(code) })
    }

    @Test
    fun silentConnections_areClosed_andCannotBlockTheHost() = runTest {
        val s = setup()
        startHost(s)
        val silent = List(SessionLimits.MAX_PENDING_HANDSHAKES + 1) { connect(s) }
        advanceTimeBy(1.seconds)

        // One too many: the oldest is closed at once.
        assertEquals(SessionLimits.MAX_PENDING_HANDSHAKES, silent.count { it.isOpen })
        assertFalse(silent.first().isOpen)

        // A real client still gets in while the silent ones hold the queue ...
        SyncClient(connect(s), self, code, s.clock, backgroundScope).handshake()

        // ... and the silent ones are closed after the handshake timeout.
        advanceTimeBy(SessionLimits.HANDSHAKE_TIMEOUT)
        runCurrent()
        assertTrue(silent.none { it.isOpen })
    }

    @Test
    fun aClient_cannotRecordEventsForAnotherDevice() = runTest {
        val s = setup()
        startHost(s)
        val client = SyncClient(connect(s), self, code, s.clock, backgroundScope)
        client.handshake()

        client.send(SessionMessage.Events(listOf(event("dev-1", seq = 1), event("dev-2", seq = 2), event("dev-0", seq = 3))))
        advanceTimeBy(1.seconds)

        assertEquals(listOf("dev-1"), s.eventsFromClients.map { it.deviceId })
    }

    @Test
    fun eventTexts_areCleaned_andImplausibleEventsDropped() = runTest {
        val s = setup()
        startHost(s)
        val client = SyncClient(connect(s), self, code, s.clock, backgroundScope)
        client.handshake()

        client.send(SessionMessage.Events(listOf(event("dev-1", station = "200\nm‮"), event("dev-1", seq = -5))))
        advanceTimeBy(1.seconds)

        assertEquals(listOf("200m"), s.eventsFromClients.map { it.station })
    }

    @Test
    fun hostMessagesOutOfBounds_areIgnoredByTheClient() = runTest {
        val s = setup()
        val host = startHost(s)
        val received = mutableListOf<SessionMessage>()
        SyncClient(connect(s), self, code, s.clock, backgroundScope) { received += it }.handshake()

        val watch = StopwatchItem(id = "w1", name = "Line\nbreak", pastelColorHex = 1)
        host.broadcast(SessionMessage.Roster(1, listOf(watch), part = 0, parts = Int.MAX_VALUE))
        host.broadcast(SessionMessage.Roster(2, List(SessionLimits.MAX_WATCHES + 1) { watch.copy(id = "w$it") }))
        host.broadcast(SessionMessage.Roster(3, listOf(watch.copy(name = "x".repeat(10_000)))))
        host.broadcast(SessionMessage.Events(listOf(event("dev-0").copy(watchId = ""))))
        advanceTimeBy(1.seconds)

        val roster = received.single() as SessionMessage.Roster
        assertEquals(3, roster.version)
        assertEquals(SessionLimits.MAX_TEXT_LENGTH, roster.watches.single().name.length)
    }

    @Test
    fun aFakeHost_cannotEndTheSession_ofAClient() = runTest {
        val s = setup()
        // A fake host under the advertised tag that answers every proof with "ended".
        val hosted = s.network.transport(s.clock).startHosting(code)
        backgroundScope.launch {
            hosted.peers.collect { link ->
                this@launch.launch {
                    link.incoming.collect { incoming ->
                        if (SessionMessage.decode(incoming.payload) is SessionMessage.Hello) {
                            link.send(
                                SessionMessage.encode(
                                    SessionMessage.Challenge(
                                        "n",
                                        KeyExchange().publicKey
                                    )
                                )
                            )
                        } else {
                            link.send(SessionMessage.encode(SessionMessage.Ended("Fake")))
                        }
                    }
                }
            }
        }

        val error = assertThrows<IOException> { SyncClient(connect(s), self, code, s.clock, backgroundScope).handshake() }

        // An ordinary connection failure (retried), not the end of the session.
        assertFalse(error is SessionEndedException)
    }

    @Test
    fun anEndedHost_provesIt() = runTest {
        val s = setup()
        val host = startHost(s)
        host.end(Duration.ZERO)

        val error = assertThrows<SessionEndedException> { SyncClient(connect(s), self, code, s.clock, backgroundScope).handshake() }

        assertEquals("Host", error.hostName)
    }
}
