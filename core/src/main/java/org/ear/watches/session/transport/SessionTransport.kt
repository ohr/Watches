package org.ear.watches.session.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.io.IOException
import kotlin.time.Duration

/**
 * Transport layer for shared multi-device sessions (proposal #19).
 *
 * A transport only moves opaque messages between the session host (master) and its clients.
 * Clock sync and event replication sit on top and do not know which transport is in use, so a
 * device may use Wi-Fi for one connection and Nearby for the next one.
 *
 * Messages are delivered reliably and in order per link. Lost connections are expected (devices
 * walk out of range during a race): callers reconnect and resynchronize, nothing here retries.
 */
interface SessionTransport {
    val kind: TransportKind

    /** True if this transport can be used right now (for example: Wi-Fi is connected). */
    suspend fun isAvailable(): Boolean

    /**
     * Starts accepting clients for [sessionId] and makes the session discoverable.
     * @throws IOException if the transport is not available or the server cannot be started.
     */
    suspend fun startHosting(sessionId: String): HostedSession

    /** Looks for the host of [sessionId]; returns null if none was found within [timeout]. */
    suspend fun discover(sessionId: String, timeout: Duration): HostEndpoint?

    /**
     * Like [discover], but tries the transports in [lastResort] only after the others, e.g. one
     * whose connection just failed although its discovery found the host (a guest Wi-Fi that
     * keeps devices apart). A single transport has no choice and ignores it.
     */
    suspend fun discover(sessionId: String, timeout: Duration, lastResort: Set<TransportKind>): HostEndpoint? =
        discover(sessionId, timeout)

    /** Opens a link to a host. @throws IOException if the host cannot be reached. */
    suspend fun connect(endpoint: HostEndpoint): PeerLink

    /**
     * A better way to reach the host of [sessionId] than [current], if there is one right now
     * (e.g. Wi-Fi instead of Nearby); null if [current] is already the best.
     */
    suspend fun findBetter(sessionId: String, current: HostEndpoint): HostEndpoint? = null
}

enum class TransportKind { WIFI, NEARBY }

/** How a client reaches a session host: found by discovery or read from the QR code. */
@Serializable
sealed interface HostEndpoint {
    val kind: TransportKind

    /** Host on the same Wi-Fi network. [host] is a numeric IP address. */
    @Serializable
    @SerialName("wifi")
    data class Wifi(val host: String, val port: Int) : HostEndpoint {
        override val kind get() = TransportKind.WIFI
    }

    /**
     * Host reachable via Nearby Connections. [name] is what the host advertises (it contains the
     * code); [endpointId] is only known after discovery and only valid for a while.
     */
    @Serializable
    @SerialName("nearby")
    data class Nearby(val name: String, val endpointId: String? = null) : HostEndpoint {
        override val kind get() = TransportKind.NEARBY
    }
}

/** A running host: hands out one [PeerLink] per connected client. */
interface HostedSession : AutoCloseable {
    /** Where clients can reach this host (goes into the QR code). */
    val endpoint: HostEndpoint

    /** [endpoint], following changes (e.g. Wi-Fi offered later); fixed unless overridden. */
    val endpoints: StateFlow<HostEndpoint> get() = MutableStateFlow(endpoint)

    /** False once clients can no longer reach it, e.g. the Wi-Fi it was offered on is gone. */
    suspend fun isUsable(): Boolean = true

    /** Newly connected clients. Completes when the session is closed. */
    val peers: Flow<PeerLink>

    /** Stops accepting clients and stops advertising. Existing links stay open. */
    override fun close()
}

/**
 * A received message. [receivedAtNanos] is taken by the transport as soon as the message arrives
 * (same clock as `SystemClock.elapsedRealtimeNanos()` in the app), before any queueing, so clock
 * sync is not skewed by how quickly the receiver gets to process it.
 */
class IncomingMessage(val payload: ByteArray, val receivedAtNanos: Long)

/** One bidirectional, ordered, reliable message link between host and client. */
interface PeerLink : AutoCloseable {
    /** Human-readable description of the other side, for logs and debug screens. */
    val remoteDescription: String

    val isOpen: Boolean

    /** Received messages. Completes when the link closes (by either side or because it broke). */
    val incoming: Flow<IncomingMessage>

    /** Sends one message. @throws IOException if the link is closed or broken. */
    suspend fun send(message: ByteArray)

    override fun close()
}
