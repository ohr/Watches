package org.ear.watches.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.sync.SyncBurst
import org.ear.watches.session.sync.SyncExchange
import org.ear.watches.session.sync.SyncSample
import org.ear.watches.session.transport.PeerLink
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** The host refused the connection (wrong session, incompatible version). Retrying will not help. */
class SessionRejectedException(reason: String) : IOException(reason)

/** The host has ended the session ([hostName] ended it). Retrying will not help. */
class SessionEndedException(val hostName: String) : IOException("Session ended by $hostName")

/**
 * Client side of one link to the host: handshake, clock-sync bursts on request, and session data
 * (roster, events) in both directions.
 * One instance per connection; when the link breaks, [closed] completes and a new instance is
 * created for the next connection.
 *
 * @param onSessionMessage Roster and event messages from the host.
 */
class SyncClient(
    private val link: PeerLink,
    private val self: DeviceInfo,
    private val sessionId: String,
    private val clock: () -> Long,
    scope: CoroutineScope,
    private val onSessionMessage: (SessionMessage) -> Unit = {}
) {
    private val welcome = CompletableDeferred<SessionMessage.Welcome>()
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<SyncExchange>>()
    private var nextSeq = 0L

    /** Completes when the link is closed or broken. */
    val closed: Job

    init {
        closed = scope.launch {
            try {
                link.incoming.collect { incoming ->
                    when (val message = SessionMessage.decode(incoming.payload)) {
                        is SessionMessage.Welcome -> welcome.complete(message)
                        is SessionMessage.Reject -> {
                            welcome.completeExceptionally(SessionRejectedException(message.reason))
                            link.close()
                        }
                        is SessionMessage.SyncResponse -> pending.remove(message.seq)?.complete(
                            SyncExchange(message.t1, message.t2, message.t3, incoming.receivedAtNanos)
                        )
                        is SessionMessage.Ended ->
                            // Before Welcome: answer to our Hello for an ended session.
                            if (!welcome.completeExceptionally(SessionEndedException(message.hostName))) {
                                onSessionMessage(message)
                            }
                        is SessionMessage.Roster, is SessionMessage.Events -> onSessionMessage(message)
                        else -> Unit
                    }
                }
            } finally {
                val gone = IOException("Link closed")
                welcome.completeExceptionally(gone)
                pending.values.forEach { it.completeExceptionally(gone) }
                pending.clear()
            }
        }
    }

    /** Sends Hello and waits for Welcome. @throws SessionRejectedException, IOException */
    suspend fun handshake(timeout: Duration = HANDSHAKE_TIMEOUT): SessionMessage.Welcome {
        link.send(
            SessionMessage.encode(
                SessionMessage.Hello(SessionMessage.PROTOCOL_VERSION, sessionId, self.deviceId, self.deviceName)
            )
        )
        return try {
            withTimeout(timeout) { welcome.await() }
        } catch (e: TimeoutCancellationException) {
            link.close()
            throw IOException("No answer from host", e)
        }
    }

    /**
     * Result of one burst: the sample (null if too few answers came back) and how many pings were
     * answered at all. No answer at all means the host is gone even if the link still looks open
     * (half-open TCP connection after the host changed networks or went out of range).
     */
    data class BurstResult(val sample: SyncSample?, val answers: Int)

    /** Runs one burst of [count] sequential pings. @throws IOException if the link breaks. */
    suspend fun burst(
        count: Int = BURST_SIZE,
        spacing: Duration = BURST_SPACING,
        timeout: Duration = PING_TIMEOUT
    ): BurstResult {
        val exchanges = ArrayList<SyncExchange>(count)
        repeat(count) { index ->
            if (!link.isOpen) throw IOException("Link closed")
            val seq = nextSeq++
            val answer = CompletableDeferred<SyncExchange>()
            pending[seq] = answer
            val t1 = clock()
            link.send(SessionMessage.encode(SessionMessage.SyncRequest(seq, t1)))
            val exchange = withTimeoutOrNull(timeout) { answer.await() }
            pending.remove(seq)
            if (exchange != null) exchanges += exchange
            if (index < count - 1) delay(spacing)
        }
        return BurstResult(SyncBurst.evaluate(exchanges), exchanges.size)
    }

    /** Sends a session message to the host. @throws IOException if the link is closed or broken. */
    suspend fun send(message: SessionMessage) = link.send(SessionMessage.encode(message))

    val isOpen: Boolean get() = link.isOpen

    fun close() = link.close()

    companion object {
        val HANDSHAKE_TIMEOUT = 5.seconds
        const val BURST_SIZE = 16
        val BURST_SPACING = 20.milliseconds
        val PING_TIMEOUT = 1.seconds
    }
}
