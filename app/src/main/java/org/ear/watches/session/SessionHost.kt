package org.ear.watches.session

import org.ear.watches.diagnostics.Diag
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.protocol.HandshakeTranscript
import org.ear.watches.session.protocol.KeyExchange
import org.ear.watches.session.protocol.SessionLimits
import org.ear.watches.session.protocol.SessionSecret
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.session.transport.HostedSession
import org.ear.watches.session.transport.PeerLink
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Duration

/**
 * Identifies a device in a session. [deviceId] is stable per installation; [deviceName] is the
 * name shown to others: the station name if one was given (e.g. "200 m"), else the device model.
 */
@Serializable
data class DeviceInfo(val deviceId: String, val deviceName: String)

/**
 * Master side of a session: accepts clients, answers their clock-sync requests with its own
 * clock (the reference time of the session), hands each new client the current state and relays
 * timing events between all devices.
 *
 * @param snapshot Messages that bring a newly connected client up to date (roster, all events).
 * @param onClientEvents Events received from a client; returns those that were new or newer,
 *   which are then relayed to all clients.
 */
private const val TAG = "SessionHost"

class SessionHost(
    sessionId: String,
    private val self: DeviceInfo,
    private val clock: () -> Long,
    private val scope: CoroutineScope,
    private val snapshot: () -> List<SessionMessage> = { emptyList() },
    private val onClientEvents: (List<SessionEvent>) -> List<SessionEvent> = { emptyList() }
) {
    private val secret = SessionSecret(sessionId)

    data class ConnectedClient(val linkId: Int, val device: DeviceInfo, val remoteDescription: String)

    private val _clients = MutableStateFlow<List<ConnectedClient>>(emptyList())
    val clients: StateFlow<List<ConnectedClient>> = _clients.asStateFlow()

    /** Encrypted links of clients that completed the handshake. */
    private val accepted = ConcurrentHashMap<Int, SealedLink>()
    private var nextLinkId = 0

    /** Set once the session has ended (the host's name): new clients are only told so. */
    @Volatile private var endedBy: String? = null

    /** Clients that have not yet confirmed the end with Bye (see [end]). */
    private val awaitingBye = ConcurrentHashMap<Int, CompletableDeferred<Unit>>()

    /**
     * Ends the session: tells every client and waits up to [timeout] until each has sent its
     * remaining events and Bye (or its link closed). Events arriving meanwhile are still merged.
     * Afterward a client that connects (e.g. back in range) is answered with Ended.
     */
    suspend fun end(timeout: Duration) {
        endedBy = self.deviceName
        for (linkId in accepted.keys) {
            if (!awaitingBye.containsKey(linkId)) {
                awaitingBye[linkId] = CompletableDeferred()
            }
        }
        broadcast(SessionMessage.Ended(self.deviceName))
        withTimeoutOrNull(timeout) { awaitingBye.values.toList().awaitAll() }
    }

    /** Links still in their handshake, oldest first (see [SessionLimits.MAX_PENDING_HANDSHAKES]). */
    private val inHandshake = LinkedHashMap<Int, PeerLink>()

    /**
     * Serves every client of [hosted] until the scope is canceled. When too many connections are
     * still in their handshake, the oldest of them is closed: silent connections cannot keep real
     * clients out, since a real handshake takes only a moment.
     */
    fun serve(hosted: HostedSession): Job = scope.launch {
        hosted.peers.collect { link ->
            val linkId = nextLinkId++
            startHandshake(linkId, link)?.let { oldest ->
                Diag.i(TAG) { "Too many connections in handshake, closed ${oldest.remoteDescription}" }
                oldest.close()
            }
            this@launch.launch { handle(link, linkId) }
        }
    }

    /** @return the link to close because too many are in their handshake, if any. */
    private fun startHandshake(linkId: Int, link: PeerLink): PeerLink? = synchronized(inHandshake) {
        inHandshake[linkId] = link
        if (inHandshake.size <= SessionLimits.MAX_PENDING_HANDSHAKES) {
            return null
        }
        val oldest = inHandshake.keys.first()
        inHandshake.remove(oldest)
    }

    private fun endHandshake(linkId: Int) {
        synchronized(inHandshake) { inHandshake.remove(linkId) }
    }

    /** Sends [message] to every connected client; a client whose link broke is dropped. */
    fun broadcast(message: SessionMessage) {
        accepted.values.forEach { sealed ->
            scope.launch {
                try {
                    sealed.send(message)
                } catch (_: IOException) {
                    sealed.close()
                }
            }
        }
    }

    /**
     * Serves one link: the handshake in the clear, then (once accepted) encrypted messages.
     * A message that cannot be decrypted breaks the link.
     */
    private suspend fun handle(link: PeerLink, linkId: Int) {
        var join: PendingJoin? = null
        var sealed: SealedLink? = null
        val deadline = scope.launch {
            delay(SessionLimits.HANDSHAKE_TIMEOUT)
            Diag.i(TAG) { "No handshake from ${link.remoteDescription} in time, closed" }
            link.close()
        }
        try {
            link.incoming.collect { incoming ->
                val accepted = sealed
                if (accepted == null) {
                    when (val message = SessionMessage.decode(incoming.payload)) {
                        is SessionMessage.Hello -> join = answerHello(link, join, message)
                        is SessionMessage.Proof -> sealed = answerProof(link, linkId, join, message)
                        else -> Unit // Before Welcome only the handshake counts.
                    }
                    if (sealed != null) {
                        deadline.cancel()
                        endHandshake(linkId)
                    }
                } else {
                    val client = join?.hello?.deviceId.orEmpty()
                    answerClient(accepted, linkId, client, accepted.open(incoming.payload), incoming.receivedAtNanos)
                }
            }
        } catch (e: IOException) {
            // Link broke (or a message was not from the client); the client reconnects on its own.
            Diag.i(TAG) { "Link to ${link.remoteDescription} broke: ${e.message}" }
        } finally {
            deadline.cancel()
            endHandshake(linkId)
            if (sealed != null) {
                Diag.i(TAG) { "Client ${link.remoteDescription} disconnected" }
            }
            forget(link, linkId)
        }
    }

    /** A message of the accepted client with [clientDeviceId]. */
    private suspend fun answerClient(
        sealed: SealedLink,
        linkId: Int,
        clientDeviceId: String,
        message: SessionMessage?,
        receivedAtNanos: Long
    ) {
        when (message) {
            is SessionMessage.SyncRequest -> answerSyncRequest(sealed, message, receivedAtNanos)
            is SessionMessage.Events -> relayClientEvents(clientDeviceId, message)
            is SessionMessage.Bye -> {
                awaitingBye[linkId]?.complete(Unit)
                sealed.close()
            }
            else -> Unit // Not meant for the host, or unknown (newer client): ignore.
        }
    }

    /** A client said Hello and was challenged; it joins once its proof is right. */
    private class PendingJoin(val hello: SessionMessage.Hello) {
        val keyExchange = KeyExchange()
        val transcript = HandshakeTranscript(
            hostNonce = SessionSecret.newNonce(),
            clientNonce = hello.clientNonce,
            deviceId = hello.deviceId,
            clientKey = hello.clientKey,
            hostKey = keyExchange.publicKey
        )
    }

    /**
     * Challenges the client to prove that it knows the code, or refuses it (wrong session,
     * incompatible version) and closes the link. Only the first Hello of a link counts (each
     * one costs a key pair). @return the pending join, or null if refused.
     */
    private suspend fun answerHello(link: PeerLink, earlier: PendingJoin?, hello: SessionMessage.Hello): PendingJoin? {
        if (earlier != null) {
            return earlier
        }
        val refusal = refusalOf(hello)
        if (refusal != null) {
            refuse(link, refusal)
            return null
        }
        val join = PendingJoin(hello)
        val challenge = SessionMessage.Challenge(join.transcript.hostNonce, join.transcript.hostKey)
        link.send(SessionMessage.encode(challenge))
        return join
    }

    /** Why [hello] cannot join, or null if it can. */
    private fun refusalOf(hello: SessionMessage.Hello): String? = when {
        hello.protocolVersion != SessionMessage.PROTOCOL_VERSION ->
            "Protocol version ${hello.protocolVersion} not supported (host: ${SessionMessage.PROTOCOL_VERSION})"
        !SessionLimits.isPlausible(hello) -> "Invalid hello"
        hello.sessionTag != secret.discoveryTag -> "Unknown session"
        hello.deviceId == self.deviceId -> "Same device as the host"
        else -> null
    }

    /**
     * Accepts the client if its proof is right, or tells it that the session has ended; else
     * refuses it and closes the link. @return the encrypted link if accepted.
     */
    private suspend fun answerProof(link: PeerLink, linkId: Int, join: PendingJoin?, proof: SessionMessage.Proof): SealedLink? {
        if (join == null || !secret.isClientProof(proof.proof, join.transcript)) {
            refuse(link, "Wrong code")
            return null
        }
        val endedBy = endedBy
        if (endedBy != null) {
            Diag.i(TAG) { "Told ${link.remoteDescription} that the session has ended" }
            sendAndClose(link, SessionMessage.Ended(endedBy, secret.hostProof(join.transcript)))
            return null
        }
        return accept(link, linkId, join)
    }

    private suspend fun refuse(link: PeerLink, reason: String) {
        Diag.i(TAG) { "Refused ${link.remoteDescription}: $reason" }
        sendAndClose(link, SessionMessage.Reject(reason))
    }

    /**
     * Welcomes the client (in the clear, with the host's proof) and brings it up to date (roster,
     * all events) over the now encrypted link.
     */
    private suspend fun accept(link: PeerLink, linkId: Int, join: PendingJoin): SealedLink {
        val hello = join.hello
        val keys = secret.channelKeys(join.keyExchange.sharedSecret(hello.clientKey), join.transcript)
        Diag.i(TAG) { "Client \"${SessionLimits.cleanText(hello.deviceName)}\" connected (${link.remoteDescription})" }
        val device = DeviceInfo(hello.deviceId, SessionLimits.cleanText(hello.deviceName))
        val client = ConnectedClient(linkId, device, link.remoteDescription)
        _clients.update { list -> list.filterNot { it.linkId == linkId } + client }
        val hostProof = secret.hostProof(join.transcript)
        val welcome = SessionMessage.Welcome(SessionMessage.PROTOCOL_VERSION, self.deviceId, self.deviceName, hostProof)
        link.send(SessionMessage.encode(welcome))
        val sealed = SealedLink.ofHost(link, keys)
        // Register before taking the snapshot: an event broadcast in between may arrive twice,
        // but never get lost (receivers ignore duplicates).
        accepted[linkId] = sealed
        snapshot().forEach { sealed.send(it) }
        return sealed
    }

    private suspend fun answerSyncRequest(sealed: SealedLink, request: SessionMessage.SyncRequest, receivedAtNanos: Long) {
        // t3 as late as possible: right before encoding and sending.
        val response = SessionMessage.SyncResponse(request.seq, request.t1, receivedAtNanos, clock())
        sealed.send(response)
    }

    /**
     * Merges a client's events and passes on what was new to every client. A client can only
     * record its own events: others (which would overwrite another device's laps) and implausible
     * ones are dropped.
     */
    private fun relayClientEvents(clientDeviceId: String, message: SessionMessage.Events) {
        val own = message.events
            .filter { it.deviceId == clientDeviceId && SessionLimits.isPlausible(it) }
            .map(SessionLimits::cleaned)
        if (own.size < message.events.size) {
            Diag.i(TAG) { "Dropped ${message.events.size - own.size} invalid events from $clientDeviceId" }
        }
        if (own.isEmpty()) {
            return
        }
        val changed = onClientEvents(own)
        SessionMessage.eventMessages(changed).forEach { broadcast(it) }
    }

    private suspend fun sendAndClose(link: PeerLink, message: SessionMessage) {
        link.send(SessionMessage.encode(message))
        link.close()
    }

    /** The client is gone (with or without Bye). */
    private fun forget(link: PeerLink, linkId: Int) {
        awaitingBye[linkId]?.complete(Unit) // nothing more to wait for
        accepted.remove(linkId)
        link.close()
        _clients.update { list -> list.filterNot { it.linkId == linkId } }
    }
}
