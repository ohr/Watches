package org.ear.watches.session

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.ear.watches.session.protocol.HandshakeTranscript
import org.ear.watches.session.protocol.KeyExchange
import org.ear.watches.session.protocol.SessionLimits
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.protocol.SessionSecret
import org.ear.watches.session.sync.SyncBurst
import org.ear.watches.session.sync.SyncExchange
import org.ear.watches.session.sync.SyncSample
import org.ear.watches.session.transport.PeerLink
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * The host refused the connection (wrong session or code, incompatible version), or could not
 * prove the code. Unverified: retried only slowly.
 */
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
    sessionId: String,
    private val clock: () -> Long,
    scope: CoroutineScope,
    private val onSessionMessage: (SessionMessage) -> Unit = {}
) {
    private val secret = SessionSecret(sessionId)
    private val clientNonce = SessionSecret.newNonce()
    private val keyExchange = KeyExchange()
    @Volatile private var transcript: HandshakeTranscript? = null

    /** Set once the host is verified: everything after Welcome is encrypted. */
    @Volatile private var sealed: SealedLink? = null
    private val welcome = CompletableDeferred<SessionMessage.Welcome>()
    private val pending = ConcurrentHashMap<Long, CompletableDeferred<SyncExchange>>()
    private var nextSeq = 0L

    /** Completes when the link is closed or broken. */
    val closed: Job = scope.launch {
        try {
            link.incoming.collect { incoming ->
                val session = sealed
                if (session == null) {
                    answerHandshake(SessionMessage.decode(incoming.payload))
                } else {
                    answerSession(session.open(incoming.payload), incoming.receivedAtNanos)
                }
            }
        } catch (_: IOException) {
            // Broken link, or a message not sealed by the host: the connection is over.
            link.close()
        } finally {
            val gone = IOException("Link closed")
            welcome.completeExceptionally(gone)
            pending.values.forEach { it.completeExceptionally(gone) }
            pending.clear()
        }
    }

    /** Before Welcome: the handshake, in the clear. */
    private suspend fun answerHandshake(message: SessionMessage?) {
        when (message) {
            is SessionMessage.Challenge -> answerChallenge(message)
            is SessionMessage.Welcome -> checkWelcome(message)
            is SessionMessage.Reject -> {
                welcome.completeExceptionally(SessionRejectedException(SessionLimits.cleanText(message.reason)))
                link.close()
            }
            is SessionMessage.Ended -> checkEnded(message)
            else -> Unit
        }
    }

    /**
     * Answer to our proof for a session that has ended. Believed only with the host's proof:
     * else anyone could answer "ended" and make this client leave the session for good.
     */
    private fun checkEnded(message: SessionMessage.Ended) {
        val handshake = transcript
        if (handshake != null && secret.isHostProof(message.hostProof, handshake)) {
            welcome.completeExceptionally(SessionEndedException(SessionLimits.cleanText(message.hostName)))
        } else {
            welcome.completeExceptionally(IOException("Unproven end of session"))
        }
        link.close()
    }

    /** After Welcome: decrypted messages of the verified host, checked and cleaned before use. */
    private fun answerSession(message: SessionMessage?, receivedAtNanos: Long) {
        when (message) {
            is SessionMessage.SyncResponse ->
                pending.remove(message.seq)?.complete(SyncExchange(message.t1, message.t2, message.t3, receivedAtNanos))
            is SessionMessage.Roster -> checkedRoster(message)?.let(onSessionMessage)
            is SessionMessage.Events -> checkedEvents(message)?.let(onSessionMessage)
            is SessionMessage.Ended -> onSessionMessage(message.copy(hostName = SessionLimits.cleanText(message.hostName)))
            else -> Unit
        }
    }

    /** The roster part with clean texts, or null if it is out of bounds (see [SessionLimits]). */
    private fun checkedRoster(roster: SessionMessage.Roster): SessionMessage.Roster? {
        val partsOk = roster.parts in 1..SessionLimits.MAX_ROSTER_PARTS && roster.part in 0 until roster.parts
        if (!partsOk || !SessionLimits.isPlausible(roster.watches)) {
            return null
        }
        return roster.copy(watches = SessionLimits.cleaned(roster.watches))
    }

    /** Only plausible events, with clean texts; null if none is left. */
    private fun checkedEvents(message: SessionMessage.Events): SessionMessage.Events? {
        val events = message.events.filter(SessionLimits::isPlausible).map(SessionLimits::cleaned)
        return if (events.isEmpty()) null else SessionMessage.Events(events)
    }

    /** Proves that this client knows the code (see [SessionSecret]); only the first challenge counts. */
    private suspend fun answerChallenge(challenge: SessionMessage.Challenge) {
        if (transcript != null) {
            return
        }
        if (!SessionLimits.isPlausible(challenge)) {
            welcome.completeExceptionally(SessionRejectedException("Invalid answer from host"))
            link.close()
            return
        }
        val handshake = HandshakeTranscript(
            hostNonce = challenge.hostNonce,
            clientNonce = clientNonce,
            deviceId = self.deviceId,
            clientKey = keyExchange.publicKey,
            hostKey = challenge.hostKey
        )
        transcript = handshake
        link.send(SessionMessage.encode(SessionMessage.Proof(secret.clientProof(handshake))))
    }

    /** Accepts the Welcome only from a host that knows the code too; then switches to encryption. */
    private fun checkWelcome(message: SessionMessage.Welcome) {
        val handshake = transcript
        val verified = handshake != null && secret.isHostProof(message.hostProof, handshake) &&
            SessionLimits.isId(message.hostDeviceId)
        if (!verified || welcome.isCompleted) {
            welcome.completeExceptionally(SessionRejectedException("Host does not know the code"))
            link.close()
            return
        }
        val keys = secret.channelKeys(keyExchange.sharedSecret(handshake.hostKey), handshake)
        sealed = SealedLink.ofClient(link, keys)
        welcome.complete(message.copy(hostDeviceName = SessionLimits.cleanText(message.hostDeviceName)))
    }

    /**
     * Sends Hello, proves to know the code and waits for Welcome.
     * @throws SessionRejectedException, IOException
     */
    suspend fun handshake(timeout: Duration = HANDSHAKE_TIMEOUT): SessionMessage.Welcome {
        val hello = SessionMessage.Hello(
            protocolVersion = SessionMessage.PROTOCOL_VERSION,
            sessionTag = secret.discoveryTag,
            deviceId = self.deviceId,
            deviceName = SessionLimits.cleanText(self.deviceName),
            clientNonce = clientNonce,
            clientKey = keyExchange.publicKey
        )
        link.send(SessionMessage.encode(hello))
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

    /** Runs one burst of [count] sequential pings.
     * @throws IOException if the link breaks.
     */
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
            send(SessionMessage.SyncRequest(seq, t1))
            val exchange = withTimeoutOrNull(timeout) { answer.await() }
            pending.remove(seq)
            if (exchange != null) {
                exchanges += exchange
            }
            if (index < count - 1) {
                delay(spacing)
            }
        }
        return BurstResult(SyncBurst.evaluate(exchanges), exchanges.size)
    }

    /**
     * Sends a session message to the host, encrypted.
     * @throws IOException if the link is closed or broken, or before the handshake.
     */
    suspend fun send(message: SessionMessage) {
        val session = sealed ?: throw IOException("Not connected yet")
        session.send(message)
    }

    val isOpen: Boolean get() = link.isOpen

    fun close() = link.close()

    companion object {
        val HANDSHAKE_TIMEOUT = 5.seconds
        const val BURST_SIZE = 16
        val BURST_SPACING = 20.milliseconds
        val PING_TIMEOUT = 1.seconds
    }
}
