package org.ear.watches.session

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.ear.watches.session.protocol.ChannelKeys
import org.ear.watches.session.protocol.MessageCipher
import org.ear.watches.session.protocol.SessionMessage
import org.ear.watches.session.transport.PeerLink
import java.io.IOException

/**
 * A link after the handshake: every message is encrypted and authenticated (see
 * [MessageCipher]). Sealing and sending happen under one lock, so messages leave in the order
 * of their counters even when several coroutines send at once.
 */
class SealedLink private constructor(
    val link: PeerLink,
    sendKey: ByteArray,
    receiveKey: ByteArray
) {
    private val sender = MessageCipher(sendKey)
    private val receiver = MessageCipher(receiveKey)
    private val sendLock = Mutex()

    /** @throws IOException if the link is closed or broken. */
    suspend fun send(message: SessionMessage) {
        val bytes = SessionMessage.encode(message)
        sendLock.withLock { link.send(sender.seal(bytes)) }
    }

    /**
     * The message in a received [payload]; null if it is not a known message.
     * Called by the single reader of the link, in order.
     * @throws IOException if the payload was not sealed by the other side (or was changed).
     */
    fun open(payload: ByteArray): SessionMessage? = SessionMessage.decode(receiver.open(payload))

    val isOpen: Boolean get() = link.isOpen

    fun close() = link.close()

    companion object {
        fun ofClient(link: PeerLink, keys: ChannelKeys) = SealedLink(link, keys.clientToHost, keys.hostToClient)

        fun ofHost(link: PeerLink, keys: ChannelKeys) = SealedLink(link, keys.hostToClient, keys.clientToHost)
    }
}
