package org.ear.watches.session.transport

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedSendChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import org.ear.watches.session.protocol.SessionLimits
import org.ear.watches.util.bestEffort

/**
 * [PeerLink] over a connected TCP socket, using [FrameCodec] framing.
 *
 * Nagle's algorithm is disabled so small sync messages leave immediately; clock sync relies on
 * low and stable round-trip times. A reader coroutine starts on construction and feeds [incoming].
 */
class TcpPeerLink(
    private val socket: Socket,
    parentScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::nanoTime
) : PeerLink {

    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))
    private val closed = AtomicBoolean(false)
    private val sendMutex = Mutex()
    /** Bounded: a peer that sends faster than messages are handled is slowed down by TCP itself. */
    private val received = Channel<IncomingMessage>(SessionLimits.INCOMING_QUEUE)
    private val output: DataOutputStream
    private val input: DataInputStream

    init {
        socket.tcpNoDelay = true
        socket.keepAlive = true
        output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        scope.launch(ioDispatcher) {
            try {
                while (true) {
                    val frame = FrameCodec.read(input) ?: break
                    received.send(IncomingMessage(frame, clock()))
                }
            } catch (_: IOException) {
                // Broken connection or closed socket: ends the link below.
            } catch (_: ClosedSendChannelException) {
                // Closed while waiting for room in the full queue.
            } finally {
                close()
            }
        }
    }

    override val remoteDescription: String =
        socket.inetAddress?.hostAddress?.let { "$it:${socket.port}" } ?: "unconnected"

    override val isOpen: Boolean get() = !closed.get()

    override val incoming: Flow<IncomingMessage> = received.receiveAsFlow()

    override suspend fun send(message: ByteArray) {
        if (!isOpen) throw IOException("Link closed")
        sendMutex.withLock {
            withContext(ioDispatcher) {
                try {
                    FrameCodec.write(output, message)
                } catch (e: IOException) {
                    close()
                    throw e
                }
            }
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        bestEffort { socket.close() }
        // Cancel the reader first: it may be waiting for room in the queue.
        scope.cancel()
        received.close()
    }

    companion object {
        const val CONNECT_TIMEOUT_MILLIS = 5_000

        /**
         * Connects to [host]:[port]. [socketFactory] creates the unconnected socket, so the caller
         * can bind it to a specific network (Wi-Fi rather than mobile data).
         */
        suspend fun connect(
            host: String,
            port: Int,
            scope: CoroutineScope,
            socketFactory: () -> Socket = ::Socket,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            clock: () -> Long = System::nanoTime
        ): TcpPeerLink = withContext(ioDispatcher) {
            val socket = socketFactory()
            try {
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MILLIS)
            } catch (e: IOException) {
                bestEffort { socket.close() }
                throw e
            }
            TcpPeerLink(socket, scope, ioDispatcher, clock)
        }
    }
}

/**
 * Accepts TCP clients and wraps each one in a [TcpPeerLink].
 * Binds to all interfaces on a free port unless [bindAddress]/[port] are given.
 *
 * @param linkFactory Wraps an accepted socket (replaceable in tests).
 */
class TcpSessionServer(
    parentScope: CoroutineScope,
    bindAddress: InetAddress? = null,
    port: Int = 0,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::nanoTime,
    private val linkFactory: (Socket, CoroutineScope, CoroutineDispatcher, () -> Long) -> PeerLink = ::TcpPeerLink
) : AutoCloseable {

    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))
    private val serverSocket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(bindAddress, port))
    }
    private val accepted = Channel<PeerLink>(Channel.UNLIMITED)

    val port: Int get() = serverSocket.localPort

    val peers: Flow<PeerLink> = accepted.receiveAsFlow()

    init {
        scope.launch(ioDispatcher) {
            try {
                while (true) {
                    val socket = serverSocket.accept()
                    // A client that drops right away can make setting up its link fail; that must
                    // only cost this one connection, not end accepting for everyone else.
                    val link = try {
                        linkFactory(socket, scope, ioDispatcher, clock)
                    } catch (_: IOException) {
                        bestEffort { socket.close() }
                        continue
                    }
                    accepted.send(link)
                }
            } catch (_: IOException) {
                // Server socket closed.
            } finally {
                accepted.close()
            }
        }
    }

    /** Stops accepting. Links already handed out keep running in the parent scope. */
    override fun close() {
        bestEffort { serverSocket.close() }
        accepted.close()
    }
}
