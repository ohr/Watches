package org.ear.watches.session

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.timeline.SessionEvent
import org.ear.watches.session.transport.HostedSession
import org.ear.watches.session.transport.PeerLink
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Identifies a device in a session. [deviceId] is stable per installation. */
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
                        val refusal = when {
                            message.protocolVersion != SessionMessage.PROTOCOL_VERSION ->
                                "Protocol version ${message.protocolVersion} not supported (host: ${SessionMessage.PROTOCOL_VERSION})"
                            message.sessionId != sessionId -> "Unknown session ${message.sessionId}"
                            else -> null
                        }
                        if (refusal != null) {
                            link.send(SessionMessage.encode(SessionMessage.Reject(refusal)))
                            link.close()
                            return@collect
                        }
                        isAccepted = true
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
                        changed.chunked(SessionMessage.EVENTS_PER_MESSAGE).forEach { broadcast(SessionMessage.Events(it)) }
                    }

                    else -> Unit // Not meant for the host, or unknown (newer client): ignore.
                }
            }
        } catch (_: IOException) {
            // Link broke; the client reconnects on its own.
        } finally {
            accepted.remove(linkId)
            link.close()
            _clients.update { list -> list.filterNot { it.linkId == linkId } }
        }
    }
}
