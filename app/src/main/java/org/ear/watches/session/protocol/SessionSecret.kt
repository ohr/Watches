package org.ear.watches.session.protocol

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.Locale
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * What both sides of one handshake exchanged in the clear: the nonces, the joining device and
 * the public keys of the key exchange ([KeyExchange]). Proofs and keys are bound to all of it.
 */
data class HandshakeTranscript(
    val hostNonce: String,
    val clientNonce: String,
    val deviceId: String,
    val clientKey: String,
    val hostKey: String
)

/**
 * The session code as a shared secret. The code itself never goes over the air:
 * - hosts advertise only [discoveryTag], a short hash of the code, and clients compute the same
 *   tag to find the host. It is deliberately short (16 bits): with ~890 million possible codes,
 *   some 13 000 share each tag, so it narrows the code down only roughly. Another session under
 *   the same tag is told apart by the proofs;
 * - when a client connects, both prove that they know the code (challenge-response with HMAC
 *   over fresh nonces and the public keys of both sides), so a device that only saw the tag can
 *   neither join nor pose as the host, nor swap the keys in between;
 * - everything after the handshake is encrypted with [channelKeys]: from a key exchange (so a
 *   listener cannot decrypt, even knowing the code) bound to the code.
 *
 * Limit: a code of six characters can be found by trying all codes against a recorded handshake
 * (a few seconds to minutes of computing). Someone who does that can then join or pose as the
 * host in later handshakes; recorded traffic stays unreadable.
 */
class SessionSecret(code: String) {

    private val key: ByteArray = normalized(code).toByteArray(Charsets.UTF_8)

    /** Advertised instead of the code (Wi-Fi service name, Nearby endpoint name); see the class comment. */
    val discoveryTag: String = tagOf(key)

    /** Client → host: the client knows the code. Bound to this handshake and the client's device. */
    fun clientProof(t: HandshakeTranscript): String =
        hmac(CLIENT_PROOF, t.hostNonce, t.clientNonce, t.deviceId, t.clientKey, t.hostKey)

    /** Host → client: the host knows the code. Bound to this handshake. */
    fun hostProof(t: HandshakeTranscript): String =
        hmac(HOST_PROOF, t.hostNonce, t.clientNonce, t.deviceId, t.clientKey, t.hostKey)

    fun isClientProof(proof: String, t: HandshakeTranscript): Boolean = sameProof(proof, clientProof(t))

    fun isHostProof(proof: String, t: HandshakeTranscript): Boolean = sameProof(proof, hostProof(t))

    /** The keys for everything after the handshake, from the key exchange's [sharedSecret]. */
    fun channelKeys(sharedSecret: ByteArray, t: HandshakeTranscript): ChannelKeys {
        val info = (CHANNEL_KEYS + t.hostNonce + "/" + t.clientNonce).toByteArray(Charsets.UTF_8)
        val bytes = hkdf(salt = key, inputKey = sharedSecret, info = info, length = 2 * KEY_BYTES)
        return ChannelKeys(
            clientToHost = bytes.copyOfRange(0, KEY_BYTES),
            hostToClient = bytes.copyOfRange(KEY_BYTES, 2 * KEY_BYTES)
        )
    }

    private fun hmac(purpose: String, vararg parts: String): String {
        val mac = Mac.getInstance(HMAC_ALGORITHM)
        mac.init(SecretKeySpec(key, HMAC_ALGORITHM))
        mac.update(purpose.toByteArray(Charsets.UTF_8))
        // Length-prefixed, so different splits of the same characters never give the same input.
        parts.forEach { part ->
            val bytes = part.toByteArray(Charsets.UTF_8)
            mac.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
            mac.update(':'.code.toByte())
            mac.update(bytes)
        }
        return base64(mac.doFinal())
    }

    companion object {
        private const val HMAC_ALGORITHM = "HmacSHA256"
        private const val DISCOVERY_PREFIX = "coach-watches/discovery/"
        private const val CLIENT_PROOF = "coach-watches/client-proof/"
        private const val HOST_PROOF = "coach-watches/host-proof/"
        private const val CHANNEL_KEYS = "coach-watches/channel-keys/"
        private const val KEY_BYTES = 32
        private const val TAG_HEX_DIGITS = 4
        private const val NONCE_BYTES = 16
        private val random = SecureRandom()

        /** Codes are typed in capitals without spaces (see the join dialog); accept them in any case. */
        fun normalized(code: String): String = code.trim().uppercase(Locale.ROOT)

        /** A fresh random value for one handshake. */
        fun newNonce(): String = base64(ByteArray(NONCE_BYTES).also(random::nextBytes))

        private fun tagOf(key: ByteArray): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(DISCOVERY_PREFIX.toByteArray(Charsets.UTF_8))
            val hash = digest.digest(key)
            return hash.joinToString("") { "%02x".format(it) }.take(TAG_HEX_DIGITS)
        }

        private fun sameProof(a: String, b: String): Boolean =
            MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))

        private fun base64(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)
    }
}
