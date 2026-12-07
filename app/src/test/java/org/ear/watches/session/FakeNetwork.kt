package org.ear.watches.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import org.ear.watches.session.transport.HostEndpoint
import org.ear.watches.session.transport.HostedSession
import org.ear.watches.session.transport.IncomingMessage
import org.ear.watches.session.transport.NearbySessionTransport
import org.ear.watches.session.transport.PeerLink
import org.ear.watches.session.transport.SessionTransport
import org.ear.watches.session.transport.TransportKind
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * In-memory network for tests, driven by virtual time ([nowMillis], e.g. the test scheduler).
 * Each message is delivered after [latencyMillis] (per message, order preserved); the receiving
 * side stamps it with its own clock, like the real transport.
 */
class FakeNetwork(
    private val scope: CoroutineScope,
    private val nowMillis: () -> Long,
    var latencyMillis: (toHost: Boolean) -> Long = { 2 },
    /** Which kind of network this plays: its endpoints are Wi-Fi or Nearby endpoints. */
    private val kind: TransportKind = TransportKind.WIFI
) {
    private fun endpointFor(sessionId: String, port: Int): HostEndpoint = when (kind) {
        TransportKind.WIFI -> HostEndpoint.Wifi("fake", port)
        TransportKind.NEARBY -> HostEndpoint.Nearby(NearbySessionTransport.advertisedName(sessionId), port.toString())
    }

    private fun portOf(endpoint: HostEndpoint): Int = when (endpoint) {
        is HostEndpoint.Wifi -> endpoint.port
        is HostEndpoint.Nearby -> endpoint.endpointId?.toIntOrNull() ?: -1
    }

    /** False = devices out of range: discovery finds nothing and connecting fails. */
    var reachable = true

    /**
     * False = hosts are found but cannot be reached: a guest Wi-Fi that keeps devices apart
     * (discovery works, connections are refused).
     */
    var connectable = true

    /** Thrown by discovery while set (e.g. NSD failing to start, permission revoked). */
    var discoveryError: Exception? = null

    /**
     * True = messages silently vanish while links stay open: a half-open TCP connection after
     * the host changed networks. Neither side notices a close.
     */
    var blackhole = false

    private class Host(val sessionId: String, val peers: Channel<PeerLink>, val clock: () -> Long)

    private val hosts = mutableMapOf<Int, Host>()
    private val links = mutableListOf<FakeLink>()
    private var nextPort = 1

    /** The hosting app was killed: its sessions disappear from the network, its links break. */
    fun killHosts() {
        hosts.values.forEach { it.peers.close() }
        hosts.clear()
        breakAllLinks()
    }

    /** Breaks every open link at once, as when walking out of range (messages in flight are lost). */
    fun breakAllLinks() = links.toList().forEach { it.abort() }

    fun transport(clock: () -> Long): SessionTransport = object : SessionTransport {
        override val kind = this@FakeNetwork.kind

        override suspend fun isAvailable() = reachable

        override suspend fun startHosting(sessionId: String): HostedSession {
            if (!reachable) throw IOException("No network")
            val port = nextPort++
            val peers = Channel<PeerLink>(Channel.UNLIMITED)
            hosts[port] = Host(sessionId, peers, clock)
            return object : HostedSession {
                override val endpoint = endpointFor(sessionId, port)
                override val peers: Flow<PeerLink> = peers.receiveAsFlow()
                override suspend fun isUsable() = reachable
                override fun close() {
                    hosts.remove(port)
                    peers.close()
                }
            }
        }

        override suspend fun discover(sessionId: String, timeout: Duration): HostEndpoint? {
            discoveryError?.let { throw it }
            if (!reachable) {
                delay(timeout)
                return null
            }
            return hosts.entries.firstOrNull { it.value.sessionId == sessionId }?.let { endpointFor(sessionId, it.key) }
        }

        override suspend fun connect(endpoint: HostEndpoint): PeerLink {
            val host = hosts[portOf(endpoint)]
            if (!reachable || !connectable || host == null) throw IOException("Unreachable")
            val clientEnd = FakeLink(clock, toHost = false, "host")
            val hostEnd = FakeLink(host.clock, toHost = true, "client")
            clientEnd.peer = hostEnd
            hostEnd.peer = clientEnd
            links += clientEnd
            links += hostEnd
            host.peers.trySend(hostEnd)
            return clientEnd
        }
    }

    private inner class FakeLink(
        private val clock: () -> Long,
        private val toHost: Boolean,
        override val remoteDescription: String
    ) : PeerLink {
        lateinit var peer: FakeLink
        private var open = true
        private val inbox = Channel<IncomingMessage>(Channel.UNLIMITED)
        private val outbox = Channel<Pair<ByteArray, Long>>(Channel.UNLIMITED)
        private val pump: Job = scope.launch {
            for ([payload, deliverAt] in outbox) {
                delay((deliverAt - nowMillis()).coerceAtLeast(0).milliseconds)
                if (peer.open && !blackhole) peer.inbox.trySend(IncomingMessage(payload, peer.clock()))
            }
            // Like TCP: the other side sees the close after all data sent before it.
            peer.close()
        }

        override val isOpen get() = open
        override val incoming: Flow<IncomingMessage> = inbox.receiveAsFlow()

        override suspend fun send(message: ByteArray) {
            if (!open) throw IOException("Link closed")
            // Direction of this message: from the client end it goes to the host.
            outbox.trySend(message to nowMillis() + latencyMillis(!toHost))
        }

        override fun close() {
            if (!open) return
            open = false
            inbox.close()
            outbox.close() // the pump delivers what is left, then closes the peer
            links.remove(this)
        }

        fun abort() {
            if (!open) return
            pump.cancel()
            close()
            peer.abort()
        }
    }
}
