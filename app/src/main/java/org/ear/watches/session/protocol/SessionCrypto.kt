package org.ear.watches.session.protocol

import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One side's ephemeral key pair for a handshake (ECDH on P-256, available on every Android
 * version and the JVM). The shared secret it yields is unknown to anyone who only listens, even
 * if they later find the session code; the code binds it to the session (see
 * [SessionSecret.channelKeys]) so a man in the middle cannot swap keys.
 */
class KeyExchange {
    private val keyPair: KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    /** Sent to the other side (X.509 encoding, Base64). */
    val publicKey: String = Base64.getEncoder().encodeToString(keyPair.public.encoded)

    /** The shared secret with the other side's [publicKey]. @throws IOException if that key is invalid. */
    fun sharedSecret(otherPublicKey: String): ByteArray = try {
        val decoded = Base64.getDecoder().decode(otherPublicKey)
        val other = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(decoded))
        KeyAgreement.getInstance("ECDH").run {
            init(keyPair.private)
            doPhase(other, true)
            generateSecret()
        }
    } catch (e: GeneralSecurityException) {
        throw IOException("Invalid key from the other side", e)
    } catch (e: IllegalArgumentException) {
        throw IOException("Invalid key from the other side", e)
    }
}

/** The two keys of one connection, one per direction, so the counters never meet. */
class ChannelKeys(val clientToHost: ByteArray, val hostToClient: ByteArray)

/**
 * AES-GCM for one direction of a link. The nonce is a message counter: links deliver in order
 * and without loss, so the receiver knows the next counter; a message that was dropped, repeated,
 * reordered or changed fails to open, and the link is then treated as broken.
 *
 * Not thread-safe: one sender (under a lock) and one reader per instance.
 */
class MessageCipher(key: ByteArray) {
    private val key = SecretKeySpec(key, "AES")
    private val cipher: Cipher = Cipher.getInstance(TRANSFORMATION)
    private var counter = 0L

    fun seal(plain: ByteArray): ByteArray {
        cipher.init(Cipher.ENCRYPT_MODE, key, nextNonce())
        return cipher.doFinal(plain)
    }

    /** @throws IOException if the message was not sealed with this key and counter. */
    fun open(sealed: ByteArray): ByteArray = try {
        cipher.init(Cipher.DECRYPT_MODE, key, nextNonce())
        cipher.doFinal(sealed)
    } catch (e: GeneralSecurityException) {
        throw IOException("Message could not be decrypted", e)
    }

    private fun nextNonce(): GCMParameterSpec {
        val nonce = ByteBuffer.allocate(NONCE_BYTES).putInt(0).putLong(counter++).array()
        return GCMParameterSpec(TAG_BITS, nonce)
    }

    companion object {
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val NONCE_BYTES = 12
        private const val TAG_BITS = 128

        /** Bytes a sealed message is longer than the plain one. */
        const val OVERHEAD_BYTES = TAG_BITS / 8
    }
}

/** HKDF (RFC 5869) with HMAC-SHA256: derives [length] bytes from [inputKey]. */
internal fun hkdf(salt: ByteArray, inputKey: ByteArray, info: ByteArray, length: Int): ByteArray {
    val prk = hmacSha256(salt, inputKey)
    val output = ByteArray(length)
    var block = ByteArray(0)
    var filled = 0
    var index = 1
    while (filled < length) {
        block = hmacSha256(prk, block + info + index.toByte())
        val count = minOf(block.size, length - filled)
        block.copyInto(output, filled, 0, count)
        filled += count
        index++
    }
    return output
}

internal fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
    val mac = Mac.getInstance("HmacSHA256")
    mac.init(SecretKeySpec(key, "HmacSHA256"))
    return mac.doFinal(data)
}
