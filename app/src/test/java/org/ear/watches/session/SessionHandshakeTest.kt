package org.ear.watches.session

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.ear.watches.session.protocol.KeyExchange
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.protocol.SessionSecret
import org.ear.watches.session.transport.PeerLink
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.time.Duration

/** Joining needs the code itself; the advertised hash ([SessionSecret.discoveryTag]) is not enough. */
@OptIn(ExperimentalCoroutinesApi::class)
class SessionHandshakeTest {

    private val code = "ABC234"
    private val client = DeviceInfo("dev-1", "Pixel")

    private class Setup(val network: FakeNetwork, val clock: () -> Long)

    private fun TestScope.setup(): Setup {
        val network = FakeNetwork(backgroundScope, { testScheduler.currentTime })
        return Setup(network) { testScheduler.currentTime * 1_000_000 }
    }

    private suspend fun TestScope.startHost(s: Setup): SessionHost {
        val hosted = s.network.transport(s.clock).startHosting(code)
        val host = SessionHost(code, DeviceInfo("dev-0", "Host"), s.clock, backgroundScope)
        host.serve(hosted)
        return host
    }

    private suspend fun connect(s: Setup): PeerLink {
        val transport = s.network.transport(s.clock)
        return transport.connect(transport.discover(code, Duration.ZERO)!!)
    }

    private suspend fun PeerLink.receive(): SessionMessage? = SessionMessage.decode(incoming.first().payload)

    private suspend fun PeerLink.send(message: SessionMessage) = send(SessionMessage.encode(message))

    @Test
    fun clientWithTheCode_isWelcomed() = runTest {
        val s = setup()
        val host = startHost(s)

        val welcome = SyncClient(connect(s), client, code, s.clock, backgroundScope).handshake()

        assertEquals("Host", welcome.hostDeviceName)
        assertEquals(listOf("Pixel"), host.clients.first { it.isNotEmpty() }.map { it.device.deviceName })
    }

    @Test
    fun deviceThatOnlyKnowsTheAdvertisedTag_isRefused() = runTest {
        val s = setup()
        val host = startHost(s)
        val link = connect(s)

        val hello = SessionMessage.Hello(
            SessionMessage.PROTOCOL_VERSION, SessionSecret(code).discoveryTag, "x", "Stranger", "n", KeyExchange().publicKey
        )
        link.send(hello)
        assertTrue(link.receive() is SessionMessage.Challenge)
        link.send(SessionMessage.Proof("guessed"))

        assertEquals(SessionMessage.Reject("Wrong code"), link.receive())
        assertTrue(host.clients.value.isEmpty())
    }

    @Test
    fun proofBeforeChallenge_isRefused() = runTest {
        val s = setup()
        startHost(s)
        val link = connect(s)

        link.send(SessionMessage.Proof("anything"))

        assertEquals(SessionMessage.Reject("Wrong code"), link.receive())
    }

    @Test
    fun hostThatDoesNotKnowTheCode_isNotTrusted() = runTest {
        val s = setup()
        // A fake host under the advertised tag: answers like a real one but cannot prove the code.
        val hosted = s.network.transport(s.clock).startHosting(code)
        backgroundScope.launch { hosted.peers.collect { link ->
            this@launch.launch {
                actAsFakeHost(
                    link
                )
            }
        } }

        val syncClient = SyncClient(connect(s), client, code, s.clock, backgroundScope)

        assertThrows<SessionRejectedException> { syncClient.handshake() }
    }

    private suspend fun actAsFakeHost(link: PeerLink) {
        link.incoming.collect { incoming ->
            when (SessionMessage.decode(incoming.payload)) {
                is SessionMessage.Hello -> link.send(SessionMessage.Challenge("n", KeyExchange().publicKey))
                is SessionMessage.Proof -> link.send(SessionMessage.Welcome(SessionMessage.PROTOCOL_VERSION, "dev-9", "Fake", "no-proof"))
                else -> Unit
            }
        }
    }
}
