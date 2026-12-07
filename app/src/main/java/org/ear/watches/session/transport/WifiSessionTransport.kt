package org.ear.watches.session.transport

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import java.io.IOException
import java.net.Socket
import kotlin.time.Duration

/**
 * Session transport over the Wi-Fi network both devices are connected to: TCP links (see
 * [TcpPeerLink]) and DNS-SD discovery (see [NsdSessionDiscovery]). Needs no Play Services.
 *
 * Client sockets are bound to the Wi-Fi network explicitly. Otherwise, Android may route them over
 * mobile data when the Wi-Fi has no internet access, and the host would be unreachable.
 */
class WifiSessionTransport(
    private val lanMonitor: WifiLanMonitor,
    private val discovery: NsdSessionDiscovery,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : SessionTransport {

    override val kind = TransportKind.WIFI

    override suspend fun isAvailable(): Boolean = lanMonitor.current() != null

    override suspend fun startHosting(sessionId: String): HostedSession {
        val lan = lanMonitor.current() ?: throw IOException("Not connected to Wi-Fi")
        val server = TcpSessionServer(scope, ioDispatcher = ioDispatcher, clock = clock)
        val advertisement = try {
            discovery.advertise(sessionId, server.port)
        } catch (e: Throwable) {
            server.close()
            throw e
        }
        val host = lan.address.hostAddress ?: run {
            advertisement.close()
            server.close()
            throw IOException("Wi-Fi address unavailable")
        }
        return object : HostedSession {
            override val endpoint = HostEndpoint.Wifi(host, server.port)
            override val peers: Flow<PeerLink> = server.peers
            // Gone or a different network (new address): clients cannot reach it anymore.
            override suspend fun isUsable() = lanMonitor.current()?.address?.hostAddress == host
            override fun close() {
                advertisement.close()
                server.close()
            }
        }
    }

    override suspend fun discover(sessionId: String, timeout: Duration): HostEndpoint? =
        discovery.find(sessionId, timeout)

    override suspend fun connect(endpoint: HostEndpoint): PeerLink {
        require(endpoint is HostEndpoint.Wifi) { "Not a Wi-Fi endpoint: $endpoint" }
        val lan = lanMonitor.current()
        return TcpPeerLink.connect(
            host = endpoint.host,
            port = endpoint.port,
            scope = scope,
            socketFactory = {
                Socket().also { socket -> lan?.network?.bindSocket(socket) }
            },
            ioDispatcher = ioDispatcher,
            clock = clock
        )
    }
}
