package org.ear.watches.session.transport

import org.ear.watches.diagnostics.Diag
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Picks the transport: a shared Wi-Fi when there is one, otherwise Nearby.
 *
 * - The host offers the session on every available transport at once (Wi-Fi and Nearby), so
 *   each client can use whatever works for it. While serving, it checks every
 *   [hostRecheckInterval]: transport that becomes available is added (e.g. Wi-Fi switched on
 *   after starting on Nearby), one that is no longer usable is restarted (e.g. a new Wi-Fi).
 * - A client first looks for the host on Wi-Fi (briefly), then via Nearby. Connected via Nearby,
 *   it is told when the host can be found on Wi-Fi as well ([findBetter]); the controller only
 *   moves there after a trial connection worked.
 *
 * @param nearby null if Nearby cannot be used at all (no Google Play Services).
 */
class AutoSessionTransport(
    private val wifi: SessionTransport,
    private val nearby: SessionTransport?,
    private val wifiDiscoveryTimeout: Duration = WIFI_DISCOVERY_TIMEOUT,
    private val hostRecheckInterval: Duration = HOST_RECHECK_INTERVAL
) : SessionTransport {

    /** The preferred kind; the actual one depends on the endpoint. */
    override val kind = TransportKind.WIFI

    /** In order of preference. */
    private val transports = listOfNotNull(wifi, nearby)

    override suspend fun isAvailable(): Boolean = wifi.isAvailable() || nearby?.isAvailable() == true

    override suspend fun startHosting(sessionId: String): HostedSession {
        val session = MultiHostedSession(sessionId)
        val firstError = session.startMissing()
        if (session.isEmpty()) {
            val reason = firstError?.message ?: "Neither Wi-Fi nor Nearby available"
            throw IOException(reason, firstError)
        }
        return session
    }

    override suspend fun discover(sessionId: String, timeout: Duration): HostEndpoint? =
        discover(sessionId, timeout, lastResort = emptySet())

    override suspend fun discover(sessionId: String, timeout: Duration, lastResort: Set<TransportKind>): HostEndpoint? {
        val [others, last] = transports.partition { it.kind !in lastResort }
        for (transport in others + last) {
            if (!transport.isAvailable()) continue
            // Wi-Fi only briefly: Nearby is the fallback and needs its time.
            val wait = if (transport === wifi) minOf(timeout, wifiDiscoveryTimeout) else timeout
            transport.discover(sessionId, wait)?.let { return it }
        }
        return null
    }

    override suspend fun connect(endpoint: HostEndpoint): PeerLink = when (endpoint) {
        is HostEndpoint.Wifi -> wifi.connect(endpoint)
        is HostEndpoint.Nearby -> (nearby ?: throw IOException("Nearby not available")).connect(endpoint)
    }

    override suspend fun findBetter(sessionId: String, current: HostEndpoint): HostEndpoint? {
        if (current !is HostEndpoint.Nearby || !wifi.isAvailable()) return null
        return wifi.discover(sessionId, wifiDiscoveryTimeout)
    }

    /** The session offered on several transports; see the class description. */
    private inner class MultiHostedSession(private val sessionId: String) : HostedSession {
        /** Running per transport; only changed by [startMissing] / [dropUnusable] and [close]. */
        private val running = mutableMapOf<SessionTransport, HostedSession>()
        @Volatile private var closed = false

        private val _endpoints = MutableStateFlow<HostEndpoint>(HostEndpoint.Nearby(""))
        override val endpoints: StateFlow<HostEndpoint> = _endpoints.asStateFlow()

        // The preferred transport's: Wi-Fi first, and its address is useful in the details.
        override val endpoint: HostEndpoint get() = _endpoints.value

        fun isEmpty() = synchronized(running) { running.isEmpty() }

        /** Starts hosting on every available transport not running yet; returns the first error. */
        suspend fun startMissing(): Exception? {
            var firstError: Exception? = null
            for (transport in transports) {
                if (closed || synchronized(running) { transport in running }) continue
                if (!transport.isAvailable()) continue
                try {
                    val started = transport.startHosting(sessionId)
                    val keep = synchronized(running) { if (closed) false else { running[transport] = started; true } }
                    if (keep) Diag.i(TAG) { "Hosting $sessionId on ${transport.kind}: ${started.endpoint}" } else started.close()
                } catch (e: IOException) {
                    Diag.i(TAG) { "Hosting on ${transport.kind} failed: ${e.message}" }
                    firstError = firstError ?: e
                } catch (e: SecurityException) {
                    Diag.i(TAG) { "Hosting on ${transport.kind} not permitted: ${e.message}" }
                    firstError = firstError ?: e
                }
            }
            updateEndpoint()
            return firstError
        }

        /** Stops the transports clients can no longer reach, so [startMissing] restarts them. */
        private suspend fun dropUnusable() {
            for ([transport, session] in synchronized(running) { running.toList() }) {
                if (session.isUsable()) continue
                Diag.i(TAG) { "${transport.kind} no longer reachable at ${session.endpoint}: restarting" }
                session.close()
                synchronized(running) { running.remove(transport) }
            }
        }

        /** The endpoint of the most preferred running transport (not the first one started). */
        private fun updateEndpoint() {
            synchronized(running) { transports.firstNotNullOfOrNull { running[it] } }
                ?.let { _endpoints.value = it.endpoint }
        }

        override val peers: Flow<PeerLink> = channelFlow {
            val forwarding = mutableMapOf<HostedSession, Job>()
            while (!closed) {
                forwardNew(forwarding)
                delay(hostRecheckInterval)
                dropUnusable()
                startMissing()
            }
        }

        /** Hands on the clients of every running transport not forwarded yet. */
        private fun ProducerScope<PeerLink>.forwardNew(forwarding: MutableMap<HostedSession, Job>) {
            val current = synchronized(running) { running.values.toList() }
            forwarding.keys.filter { it !in current }.forEach { forwarding.remove(it)?.cancel() }
            for (session in current) {
                if (session !in forwarding) {
                    forwarding[session] = launch { session.peers.collect { send(it) } }
                }
            }
        }

        override fun close() {
            val sessions = synchronized(running) {
                closed = true
                running.values.toList().also { running.clear() }
            }
            sessions.forEach { it.close() }
        }
    }

    companion object {
        private const val TAG = "Transport"

        /** How long a client looks on Wi-Fi before trying Nearby. */
        val WIFI_DISCOVERY_TIMEOUT = 4.seconds

        /** How often a host checks whether transport became available or unusable. */
        val HOST_RECHECK_INTERVAL = 5.seconds
    }
}
