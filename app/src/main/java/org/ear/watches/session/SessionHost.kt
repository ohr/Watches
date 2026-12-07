package org.ear.watches.session

import org.ear.watches.diagnostics.Diag
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import org.ear.watches.session.protocol.SessionMessage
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
    private val sessionId: String,
    private val self: DeviceInfo,
    private val clock: () -> Long,
    private val scope: CoroutineScope,
    private val snapshot: () -> List<SessionMessage> = { emptyList() },
    private val onClientEvents: (List<SessionEvent>) -> List<SessionEvent> = { emptyList() }
) {
    data class ConnectedClient(val linkId: Int, val device: DeviceInfo, val remoteDescription: String)

    private val _clients = MutableStateFlow<List<ConnectedClient>>(emptyList())
    val clients: StateFlow<List<ConnectedClient>> = _clients.asStateFlow()

    /** Links of clients that completed the handshake. */
    private val accepted = ConcurrentHashMap<Int, PeerLink>()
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

    /** Serves every client of [hosted] until the scope is canceled. */
    fun serve(hosted: HostedSession): Job = scope.launch {
        hosted.peers.collect { link ->
            val linkId = nextLinkId++
            this@launch.launch { handle(link, linkId) }
        }
    }

    /** Sends [message] to every connected client; a client whose link broke is dropped. */
    fun broadcast(message: SessionMessage) {
        if (accepted.isEmpty()) return
        val bytes = SessionMessage.encode(message)
        accepted.forEach { [_, link] ->
            scope.launch {
                try {
                    link.send(bytes)
                } catch (_: IOException) {
                    link.close()
                }
            }
        }
    }

    private suspend fun handle(link: PeerLink, linkId: Int) {
        var isAccepted = false
        try {
            link.incoming.collect { incoming ->
                when (val message = SessionMessage.decode(incoming.payload)) {
                    is SessionMessage.Hello -> isAccepted = answerHello(link, linkId, message)
                    is SessionMessage.SyncRequest -> if (isAccepted) {
                        answerSyncRequest(link, message, incoming.receivedAtNanos)
                    }
                    is SessionMessage.Events -> if (isAccepted) {
                        relayClientEvents(message)
                    }
                    is SessionMessage.Bye -> {
                        awaitingBye[linkId]?.complete(Unit)
                        link.close()
                    }
                    else -> Unit // Not meant for the host, or unknown (newer client): ignore.
                }
            }
        } catch (e: IOException) {
            // Link broke; the client reconnects on its own.
            Diag.i(TAG) { "Link to ${link.remoteDescription} broke: ${e.message}" }
        } finally {
            if (isAccepted) {
                Diag.i(TAG) { "Client ${link.remoteDescription} disconnected" }
            }
            forget(link, linkId)
        }
    }

    /**
     * Accepts the client, or tells it that the session has ended or is not this one (and closes
     * the link). @return true if accepted.
     */
    private suspend fun answerHello(link: PeerLink, linkId: Int, hello: SessionMessage.Hello): Boolean {
        val endedBy = endedBy
        if (endedBy != null) {
            Diag.i(TAG) { "Told ${link.remoteDescription} that the session has ended" }
            sendAndClose(link, SessionMessage.Ended(endedBy))
            return false
        }
        val refusal = refusalOf(hello)
        if (refusal != null) {
            Diag.i(TAG) { "Refused ${link.remoteDescription}: $refusal" }
            sendAndClose(link, SessionMessage.Reject(refusal))
            return false
        }
        accept(link, linkId, hello)
        return true
    }

    /** Why [hello] cannot join, or null if it can. */
    private fun refusalOf(hello: SessionMessage.Hello): String? = when {
        hello.protocolVersion != SessionMessage.PROTOCOL_VERSION ->
            "Protocol version ${hello.protocolVersion} not supported (host: ${SessionMessage.PROTOCOL_VERSION})"
        hello.sessionId != sessionId -> "Unknown session ${hello.sessionId}"
        else -> null
    }

    /** Welcomes the client and brings it up to date (roster, all events). */
    private suspend fun accept(link: PeerLink, linkId: Int, hello: SessionMessage.Hello) {
        Diag.i(TAG) { "Client \"${hello.deviceName}\" connected (${link.remoteDescription})" }
        val client = ConnectedClient(linkId, DeviceInfo(hello.deviceId, hello.deviceName), link.remoteDescription)
        _clients.update { list -> list.filterNot { it.linkId == linkId } + client }
        val welcome = SessionMessage.Welcome(SessionMessage.PROTOCOL_VERSION, sessionId, self.deviceId, self.deviceName)
        link.send(SessionMessage.encode(welcome))
        // Register before taking the snapshot: an event broadcast in between may arrive twice,
        // but never get lost (receivers ignore duplicates).
        accepted[linkId] = link
        snapshot().forEach { link.send(SessionMessage.encode(it)) }
    }

    private suspend fun answerSyncRequest(link: PeerLink, request: SessionMessage.SyncRequest, receivedAtNanos: Long) {
        // t3 as late as possible: right before encoding and sending.
        val response = SessionMessage.SyncResponse(request.seq, request.t1, receivedAtNanos, clock())
        link.send(SessionMessage.encode(response))
    }

    /** Merges a client's events and passes on what was new to every client. */
    private fun relayClientEvents(message: SessionMessage.Events) {
        val changed = onClientEvents(message.events)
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
