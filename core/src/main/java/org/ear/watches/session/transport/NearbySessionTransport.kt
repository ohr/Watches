package org.ear.watches.session.transport

import org.ear.watches.session.protocol.SessionLimits
import org.ear.watches.session.protocol.SessionSecret
import android.content.Context
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.nearby.Nearby
import com.google.android.gms.nearby.connection.AdvertisingOptions
import com.google.android.gms.nearby.connection.ConnectionInfo
import com.google.android.gms.nearby.connection.ConnectionLifecycleCallback
import com.google.android.gms.nearby.connection.ConnectionResolution
import com.google.android.gms.nearby.connection.ConnectionsClient
import com.google.android.gms.nearby.connection.DiscoveredEndpointInfo
import com.google.android.gms.nearby.connection.DiscoveryOptions
import com.google.android.gms.nearby.connection.EndpointDiscoveryCallback
import com.google.android.gms.nearby.connection.Payload
import com.google.android.gms.nearby.connection.PayloadCallback
import com.google.android.gms.nearby.connection.PayloadTransferUpdate
import com.google.android.gms.nearby.connection.Strategy
import com.google.android.gms.tasks.Task
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Session transport over Google Nearby Connections (Bluetooth, BLE, Wi-Fi Direct / hotspot,
 * chosen by Play Services): works without a shared Wi-Fi. Needs Google Play Services and the
 * permissions in [SessionPermissions.nearby] (finding a host also needs location).
 *
 * The host advertises a name containing the session code; clients discover it by that name.
 */
class NearbySessionTransport(
    private val context: Context,
    private val clock: () -> Long
) : SessionTransport {

    override val kind = TransportKind.NEARBY

    private val client: ConnectionsClient by lazy { Nearby.getConnectionsClient(context.applicationContext) }

    /** Open links by endpoint ID, to route disconnects. */
    private val links = ConcurrentHashMap<String, NearbyPeerLink>()

    /** True if Google Play Services is installed and usable (else Nearby cannot work at all). */
    val playServicesAvailable: Boolean
        get() = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS

    override suspend fun isAvailable(): Boolean =
        playServicesAvailable && SessionPermissions.missing(context, SessionPermissions.nearby(discovering = false)).isEmpty()

    override suspend fun startHosting(sessionId: String): HostedSession {
        if (!isAvailable()) throw IOException("Nearby not available")
        val name = advertisedName(sessionId)
        val peers = Channel<PeerLink>(Channel.UNLIMITED)
        val pending = ConcurrentHashMap<String, NearbyPeerLink>()
        val lifecycle = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(endpointId: String, info: ConnectionInfo) {
                val link = NearbyPeerLink(client, endpointId, clock) { links.remove(endpointId) }
                pending[endpointId] = link
                client.acceptConnection(endpointId, link.payloadCallback)
            }

            override fun onConnectionResult(endpointId: String, resolution: ConnectionResolution) {
                val link = pending.remove(endpointId) ?: return
                if (resolution.status.isSuccess) {
                    links[endpointId] = link
                    peers.trySend(link)
                } else {
                    link.closeLocally()
                }
            }

            override fun onDisconnected(endpointId: String) {
                links[endpointId]?.closeLocally()
            }
        }
        val options = AdvertisingOptions.Builder().setStrategy(STRATEGY).build()
        client.startAdvertising(name, SERVICE_ID, lifecycle, options).await()
        return object : HostedSession {
            override val endpoint = HostEndpoint.Nearby(name)
            override val peers: Flow<PeerLink> = peers.receiveAsFlow()
            override fun close() {
                client.stopAdvertising()
                peers.close()
            }
        }
    }

    override suspend fun discover(sessionId: String, timeout: Duration): HostEndpoint? {
        if (!isAvailable()) return null
        // Reported as such (not as "not found"), so the user knows what to do.
        if (SessionPermissions.missing(context, SessionPermissions.nearby(discovering = true)).isNotEmpty()) {
            throw SecurityException("Location permission needed to find the host nearby")
        }
        val wanted = advertisedName(sessionId)
        return withTimeoutOrNull(timeout) {
            discoveredEndpoints().firstOrNull { [_, info] -> info.endpointName == wanted }
                ?.let { [endpointId, _] -> HostEndpoint.Nearby(wanted, endpointId) }
        }
    }

    private fun discoveredEndpoints(): Flow<Pair<String, DiscoveredEndpointInfo>> = callbackFlow {
        val callback = object : EndpointDiscoveryCallback() {
            override fun onEndpointFound(endpointId: String, info: DiscoveredEndpointInfo) {
                trySend(endpointId to info)
            }

            override fun onEndpointLost(endpointId: String) = Unit
        }
        val options = DiscoveryOptions.Builder().setStrategy(STRATEGY).build()
        try {
            client.startDiscovery(SERVICE_ID, callback, options).await()
        } catch (e: IOException) {
            close(e)
        }
        // Stop scanning once found: connecting works better without a running discovery.
        awaitClose { client.stopDiscovery() }
    }

    override suspend fun connect(endpoint: HostEndpoint): PeerLink {
        require(endpoint is HostEndpoint.Nearby) { "Not a Nearby endpoint: $endpoint" }
        // Endpoint IDs are short-lived: without one (e.g. saved before a restart) look it up.
        val endpointId = endpoint.endpointId
            ?: (discoverByName(endpoint.name) ?: throw IOException("Host not found nearby"))
        val result = CompletableDeferred<NearbyPeerLink>()
        val link = NearbyPeerLink(client, endpointId, clock) { links.remove(endpointId) }
        val lifecycle = object : ConnectionLifecycleCallback() {
            override fun onConnectionInitiated(id: String, info: ConnectionInfo) {
                client.acceptConnection(id, link.payloadCallback)
            }

            override fun onConnectionResult(id: String, resolution: ConnectionResolution) {
                if (resolution.status.isSuccess) {
                    links[id] = link
                    result.complete(link)
                } else {
                    result.completeExceptionally(IOException("Nearby connection refused: ${resolution.status.statusCode}"))
                }
            }

            override fun onDisconnected(id: String) {
                link.closeLocally()
            }
        }
        client.requestConnection(LOCAL_NAME, endpointId, lifecycle).await()
        return try {
            withTimeout(CONNECT_TIMEOUT) { result.await() }
        } catch (e: TimeoutCancellationException) {
            client.disconnectFromEndpoint(endpointId)
            throw IOException("Nearby connection timed out", e)
        }
    }

    private suspend fun discoverByName(name: String): String? = withTimeoutOrNull(CONNECT_TIMEOUT) {
        discoveredEndpoints().firstOrNull { [_, info] -> info.endpointName == name }?.first
    }

    companion object {
        const val SERVICE_ID = "org.ear.watches.session"
        private const val LOCAL_NAME = "watches"

        /** Several clients connect to one host. */
        private val STRATEGY = Strategy.P2P_STAR
        private val CONNECT_TIMEOUT = 20.seconds

        /** Only a hash of the code (see [SessionSecret.discoveryTag]), never the code itself. */
        fun advertisedName(sessionId: String) = "cw-${SessionSecret(sessionId).discoveryTag}"
    }
}

/**
 * One Nearby connection as a [PeerLink]: one message = one byte payload (messages are kept below
 * [org.ear.watches.session.protocol.SessionMessage.MAX_MESSAGE_BYTES], which fits Nearby's 32 KiB limit).
 */
internal class NearbyPeerLink(
    private val client: ConnectionsClient,
    private val endpointId: String,
    private val clock: () -> Long,
    private val onClosed: () -> Unit
) : PeerLink {

    private val closed = AtomicBoolean(false)
    /** Bounded by bytes ([queuedBytes]): Nearby cannot slow the sender down. */
    private val received = Channel<IncomingMessage>(Channel.UNLIMITED)
    private val queuedBytes = AtomicLong(0)
    private val sendMutex = Mutex()

    val payloadCallback = object : PayloadCallback() {
        override fun onPayloadReceived(endpointId: String, payload: Payload) {
            if (!queue(payload)) {
                close()
            }
        }

        override fun onPayloadTransferUpdate(endpointId: String, update: PayloadTransferUpdate) = Unit
    }

    /**
     * Queues a received message. @return false for a payload this protocol never sends (files,
     * streams, too large) or when the peer sends more than [SessionLimits.NEARBY_QUEUE_BYTES]
     * ahead of what is handled.
     */
    private fun queue(payload: Payload): Boolean {
        val bytes = payload.asBytes() ?: return false
        if (bytes.size > SessionLimits.MAX_FRAME_BYTES) {
            return false
        }
        if (queuedBytes.addAndGet(bytes.size.toLong()) > SessionLimits.NEARBY_QUEUE_BYTES) {
            return false
        }
        return received.trySend(IncomingMessage(bytes, clock())).isSuccess
    }

    override val remoteDescription: String = "nearby:$endpointId"

    override val isOpen: Boolean get() = !closed.get()

    override val incoming: Flow<IncomingMessage> =
        received.receiveAsFlow().onEach { queuedBytes.addAndGet(-it.payload.size.toLong()) }

    override suspend fun send(message: ByteArray) {
        if (!isOpen) throw IOException("Link closed")
        if (message.size > ConnectionsClient.MAX_BYTES_DATA_SIZE) throw IOException("Message too large: ${message.size} bytes")
        sendMutex.withLock {
            try {
                client.sendPayload(endpointId, Payload.fromBytes(message)).await()
            } catch (e: IOException) {
                close()
                throw e
            }
        }
    }

    /** The other side disconnected (or the connection failed): no need to tell Nearby. */
    fun closeLocally() {
        if (!closed.compareAndSet(false, true)) return
        received.close()
        onClosed()
    }

    override fun close() {
        if (!isOpen) return
        client.disconnectFromEndpoint(endpointId)
        closeLocally()
    }
}

/**
 * Awaits a Play Services task; failures become [IOException] (handled like a broken link).
 * Each listener checks that the coroutine is still waiting: resuming it twice (e.g. a failure
 * followed by a cancellation while Play Services restarts) would throw on the main thread.
 */
internal suspend fun <T> Task<T>.await(): T = suspendCancellableCoroutine { continuation ->
    addOnSuccessListener { if (continuation.isActive) continuation.resume(it) }
    addOnFailureListener {
        if (continuation.isActive) {
            continuation.resumeWithException(IOException(it.message ?: it.toString(), it))
        }
    }
    addOnCanceledListener { if (continuation.isActive) continuation.cancel() }
}
