package org.ear.watches.session.protocol

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException

class SessionSecretTest {

    private val secret = SessionSecret("ABC234")

    @Test
    fun discoveryTag_isAHashThatDoesNotContainTheCode() {
        // Short on purpose: it only narrows the code down roughly.
        assertEquals(4, secret.discoveryTag.length)
        assertFalse(secret.discoveryTag.contains("ABC234", ignoreCase = true))
        assertEquals(secret.discoveryTag, SessionSecret(" abc234 ").discoveryTag)
        assertNotEquals(secret.discoveryTag, SessionSecret("ABC235").discoveryTag)
    }

    private val transcript = HandshakeTranscript("host-nonce", "client-nonce", "dev-1", "client-key", "host-key")

    @Test
    fun clientProof_holdsOnlyForTheSameCode_handshake_device_andKeys() {
        val proof = secret.clientProof(transcript)

        assertTrue(secret.isClientProof(proof, transcript))
        assertFalse(SessionSecret("ABC235").isClientProof(proof, transcript))
        assertFalse(secret.isClientProof(proof, transcript.copy(hostNonce = "other-nonce")))
        assertFalse(secret.isClientProof(proof, transcript.copy(deviceId = "dev-2")))
        // A man in the middle cannot swap a public key without breaking the proof.
        assertFalse(secret.isClientProof(proof, transcript.copy(hostKey = "attacker-key")))
    }

    @Test
    fun hostProof_cannotBeReplayedAsClientProof() {
        val hostProof = secret.hostProof(transcript)

        assertTrue(secret.isHostProof(hostProof, transcript))
        assertFalse(secret.isClientProof(hostProof, transcript))
    }

    @Test
    fun bothSides_deriveTheSameKeys_fromTheKeyExchange_andTheCode() {
        val client = KeyExchange()
        val host = KeyExchange()
        val t = transcript.copy(clientKey = client.publicKey, hostKey = host.publicKey)

        val clientKeys = secret.channelKeys(client.sharedSecret(host.publicKey), t)
        val hostKeys = secret.channelKeys(host.sharedSecret(client.publicKey), t)
        val otherCode = SessionSecret("ABC235").channelKeys(host.sharedSecret(client.publicKey), t)

        assertArrayEquals(clientKeys.clientToHost, hostKeys.clientToHost)
        assertArrayEquals(clientKeys.hostToClient, hostKeys.hostToClient)
        assertFalse(clientKeys.clientToHost.contentEquals(clientKeys.hostToClient))
        assertFalse(clientKeys.clientToHost.contentEquals(otherCode.clientToHost))
    }

    @Test
    fun sealedMessages_openOnlyOnce_inOrder_andUnchanged() {
        val key = ByteArray(32) { it.toByte() }
        val sender = MessageCipher(key)
        val first = sender.seal("one".encodeToByteArray())
        val second = sender.seal("two".encodeToByteArray())

        val receiver = MessageCipher(key)
        assertEquals("one", receiver.open(first).decodeToString())
        assertEquals("two", receiver.open(second).decodeToString())
        // Replayed, reordered or changed messages fail.
        assertThrows<IOException> { MessageCipher(key).open(second) }
        assertThrows<IOException> { receiver.open(first) }
        val changed = first.copyOf().also { it[0] = (it[0] + 1).toByte() }
        assertThrows<IOException> { MessageCipher(key).open(changed) }
    }

    @Test
    fun invalidPublicKey_isAnIOException() {
        assertThrows<IOException> { KeyExchange().sharedSecret("not a key") }
        assertThrows<IOException> { KeyExchange().sharedSecret("") }
    }

    @Test
    fun nonces_areFresh() {
        assertNotEquals(SessionSecret.newNonce(), SessionSecret.newNonce())
    }
}
