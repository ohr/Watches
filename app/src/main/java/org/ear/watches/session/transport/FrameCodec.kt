package org.ear.watches.session.transport

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException

/**
 * Length-prefixed framing for stream transports: a 4-byte big-endian length, then the payload.
 * Lets a TCP byte stream carry discrete messages.
 */
object FrameCodec {
    /** Upper bound for one message; protects against garbage or hostile length prefixes. */
    const val MAX_FRAME_BYTES = 1 shl 20

    /** @throws IOException also for a payload over [MAX_FRAME_BYTES], so callers handle it like a broken link. */
    fun write(output: DataOutputStream, payload: ByteArray) {
        if (payload.size > MAX_FRAME_BYTES) throw IOException("Frame too large: ${payload.size} bytes")
        output.writeInt(payload.size)
        output.write(payload)
        output.flush()
    }

    /**
     * Reads one frame, or returns null if the stream ended cleanly before a new frame started.
     * @throws IOException on a truncated frame or an invalid length.
     */
    fun read(input: DataInputStream): ByteArray? {
        val length = try {
            input.readInt()
        } catch (_: EOFException) {
            return null
        }
        if (length !in 0..MAX_FRAME_BYTES) throw IOException("Invalid frame length: $length")
        return ByteArray(length).also(input::readFully)
    }
}
