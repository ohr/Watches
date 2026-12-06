package org.ear.watches.session.transport

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge
import java.io.IOException
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Picks the transport: a shared Wi-Fi when there is one, otherwise Nearby.
 *
 * - The host offers the session on every available transport at once (Wi-Fi and Nearby), so
 *   each client can use whatever works for it.
 * - A client first looks for the host on Wi-Fi (briefly), then via Nearby.
 *
 * @param nearby null if Nearby cannot be used at all (no Google Play Services).
 */
class AutoSessionTransport(
    private val wifi: SessionTransport,
    private val nearby: SessionTransport?,
    private val wifiDiscoveryTimeout: Duration = WIFI_DISCOVERY_TIMEOUT
) : SessionTransport {

    /** The preferred kind; the actual one depends on the endpoint. */
    override val kind = TransportKind.WIFI

    override suspend fun isAvailable(): Boolean = wifi.isAvailable() || nearby?.isAvailable() == true

    override suspend fun startHosting(sessionId: String): HostedSession {
        val started = mutableListOf<HostedSession>()
        var firstError: Exception? = null
        for (transport in listOfNotNull(wifi, nearby)) {
            if (!transport.isAvailable()) continue
            try {
                started += transport.startHosting(sessionId)
            } catch (e: IOException) {
                firstError = firstError ?: e
            } catch (e: SecurityException) {
                firstError = firstError ?: e
            }
        }
        if (started.isEmpty()) {
            val reason = firstError?.message ?: "Neither Wi-Fi nor Nearby available"
            throw IOException(reason, firstError)
        }
        return object : HostedSession {
            // Wi-Fi first: preferred, and the address is useful in the details.
            override val endpoint = started.first().endpoint
            override val peers: Flow<PeerLink> = started.map { it.peers }.merge()
            override fun close() = started.forEach { it.close() }
        }
    }

    override suspend fun discover(sessionId: String, timeout: Duration): HostEndpoint? {
        if (wifi.isAvailable()) {
            wifi.discover(sessionId, minOf(timeout, wifiDiscoveryTimeout))?.let { return it }
        }
        val nearby = nearby?.takeIf { it.isAvailable() } ?: return null
        return nearby.discover(sessionId, timeout)
    }

    override suspend fun connect(endpoint: HostEndpoint): PeerLink = when (endpoint) {
        is HostEndpoint.Wifi -> wifi.connect(endpoint)
        is HostEndpoint.Nearby -> (nearby ?: throw IOException("Nearby not available")).connect(endpoint)
    }

    companion object {
        /** How long a client looks on Wi-Fi before trying Nearby. */
        val WIFI_DISCOVERY_TIMEOUT = 4.seconds
    }
}
