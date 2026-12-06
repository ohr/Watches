package org.ear.watches.session.transport

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** Real sockets over loopback; exercises the transport the Wi-Fi implementation is built on. */
@Timeout(value = 10, unit = TimeUnit.SECONDS)
class TcpLinksTest {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val loopback: InetAddress = InetAddress.getLoopbackAddress()

    @AfterEach
    fun tearDown() = scope.cancel()

    private fun server() = TcpSessionServer(scope, bindAddress = loopback)

    private suspend fun connect(server: TcpSessionServer) =
        TcpPeerLink.connect(loopback.hostAddress!!, server.port, scope)

    @Test
    fun messagesTravelBothWaysInOrder() = runBlocking {
        server().use { server ->
            val client = connect(server)
            val host = server.peers.first()

            repeat(100) { client.send("c$it".toByteArray()) }
            host.send("h".toByteArray())

            val atHost = host.incoming.take(100).toList().map { String(it.payload) }
            assertEquals((0 until 100).map { "c$it" }, atHost)
            assertEquals("h", String(client.incoming.first().payload))
            client.close()
            host.close()
        }
    }

    @Test
    fun closingOneSide_endsTheOtherSidesIncomingFlow() = runBlocking {
        server().use { server ->
            val client = connect(server)
            val host = server.peers.first()
            client.send("last".toByteArray())

            client.close()

            assertEquals(listOf("last"), host.incoming.toList().map { String(it.payload) })
            assertFalse(host.isOpen)
            assertFalse(client.isOpen)
            assertThrows<IOException> { runBlocking { client.send("x".toByteArray()) } }
        }
    }

    @Test
    fun severalClientsAreAccepted() = runBlocking {
        server().use { server ->
            val clients = List(3) { connect(server) }
            val hosts = server.peers.take(3).toList()
            assertEquals(3, hosts.size)
            assertTrue(hosts.all { it.isOpen })
            (clients + hosts).forEach { it.close() }
        }
    }

    @Test
    fun closingServer_stopsAccepting_butKeepsExistingLinks() = runBlocking {
        val server = server()
        val client = connect(server)
        val host = server.peers.first()

        server.close()

        assertThrows<IOException> { runBlocking { connect(server) } }
        client.send("still here".toByteArray())
        assertEquals("still here", String(host.incoming.first().payload))
        client.close()
        host.close()
    }

    @Test
    fun aClientThatFailsDuringSetup_doesNotStopAcceptingOthers() = runBlocking {
        var first = true
        val server = TcpSessionServer(scope, bindAddress = loopback, linkFactory = { socket, s, io, clock ->
            if (first) {
                first = false
                throw java.net.SocketException("Connection reset")
            }
            TcpPeerLink(socket, s, io, clock)
        })
        server.use {
            connect(server).close() // its link setup fails on the host
            val client = connect(server)
            val host = server.peers.first()
            client.send("hello".toByteArray())
            assertEquals("hello", String(host.incoming.first().payload))
            client.close()
            host.close()
        }
    }

    @Test
    fun connectToClosedPort_throws() {
        val port = server().let { it.close(); it.port }
        assertThrows<IOException> { runBlocking { TcpPeerLink.connect(loopback.hostAddress!!, port, scope) } }
    }
}
