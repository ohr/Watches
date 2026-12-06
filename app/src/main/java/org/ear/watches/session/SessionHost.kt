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
     * Afterwards a client that connects (e.g. back in range) is answered with Ended.
     */
    suspend fun end(timeout: Duration) {
        endedBy = self.deviceName
        for (linkId in accepted.keys) {
            if (!awaitingBye.containsKey(linkId)) awaitingBye[linkId] = CompletableDeferred()
        }
        broadcast(SessionMessage.Ended(self.deviceName))
        withTimeoutOrNull(timeout) { awaitingBye.values.toList().awaitAll() }
    }

    /** Serves every client of [hosted] until the scope is cancelled. */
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
        accepted.forEach { (_, link) ->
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
                    is SessionMessage.Hello -> {
                        endedBy?.let { hostName ->
                            Diag.i(TAG) { "Told ${link.remoteDescription} that the session has ended" }
                            link.send(SessionMessage.encode(SessionMessage.Ended(hostName)))
                            link.close()
                            return@collect
                        }
                        val refusal = when {
                            message.protocolVersion != SessionMessage.PROTOCOL_VERSION ->
                                "Protocol version ${message.protocolVersion} not supported (host: ${SessionMessage.PROTOCOL_VERSION})"
                            message.sessionId != sessionId -> "Unknown session ${message.sessionId}"
                            else -> null
                        }
                        if (refusal != null) {
                            Diag.i(TAG) { "Refused ${link.remoteDescription}: $refusal" }
                            link.send(SessionMessage.encode(SessionMessage.Reject(refusal)))
                            link.close()
                            return@collect
                        }
                        isAccepted = true
                        Diag.i(TAG) { "Client \"${message.deviceName}\" connected (${link.remoteDescription})" }
                        _clients.update { list ->
                            list.filterNot { it.linkId == linkId } +
                                ConnectedClient(linkId, DeviceInfo(message.deviceId, message.deviceName), link.remoteDescription)
                        }
                        link.send(
                            SessionMessage.encode(
                                SessionMessage.Welcome(SessionMessage.PROTOCOL_VERSION, sessionId, self.deviceId, self.deviceName)
                            )
                        )
                        // Register before taking the snapshot: an event broadcast in between may
                        // arrive twice, but never get lost (receivers ignore duplicates).
                        accepted[linkId] = link
                        snapshot().forEach { link.send(SessionMessage.encode(it)) }
                    }

                    is SessionMessage.SyncRequest -> if (isAccepted) {
                        // t3 as late as possible: right before encoding and sending.
                        val response = SessionMessage.SyncResponse(message.seq, message.t1, incoming.receivedAtNanos, clock())
                        link.send(SessionMessage.encode(response))
                    }

                    is SessionMessage.Events -> if (isAccepted) {
                        val changed = onClientEvents(message.events)
                        SessionMessage.eventMessages(changed).forEach { broadcast(it) }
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
            if (isAccepted) Diag.i(TAG) { "Client ${link.remoteDescription} disconnected" }
            awaitingBye[linkId]?.complete(Unit) // gone without Bye: nothing more to wait for
            accepted.remove(linkId)
            link.close()
            _clients.update { list -> list.filterNot { it.linkId == linkId } }
        }
    }
}
