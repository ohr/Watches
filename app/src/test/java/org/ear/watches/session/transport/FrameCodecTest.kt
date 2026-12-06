package org.ear.watches.session.transport

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

class FrameCodecTest {

    private fun encode(vararg frames: ByteArray): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out -> frames.forEach { FrameCodec.write(out, it) } }
        return bytes.toByteArray()
    }

    @Test
    fun roundTrip_keepsFrameBoundaries() {
        val input = DataInputStream(ByteArrayInputStream(encode("a".toByteArray(), ByteArray(0), "hello".toByteArray())))

        assertArrayEquals("a".toByteArray(), FrameCodec.read(input))
        assertArrayEquals(ByteArray(0), FrameCodec.read(input))
        assertArrayEquals("hello".toByteArray(), FrameCodec.read(input))
        assertNull(FrameCodec.read(input))
    }

    @Test
    fun truncatedPayload_throws() {
        val bytes = encode("hello".toByteArray()).copyOf(6)
        assertThrows<IOException> { FrameCodec.read(DataInputStream(ByteArrayInputStream(bytes))) }
    }

    @Test
    fun invalidLength_throws() {
        val bytes = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(-1) }.toByteArray()
        assertThrows<IOException> { FrameCodec.read(DataInputStream(ByteArrayInputStream(bytes))) }

        val huge = ByteArrayOutputStream().also { DataOutputStream(it).writeInt(FrameCodec.MAX_FRAME_BYTES + 1) }.toByteArray()
        assertThrows<IOException> { FrameCodec.read(DataInputStream(ByteArrayInputStream(huge))) }
    }

    @Test
    fun oversizedPayload_isRejectedOnWrite_asIOException() {
        // IOException, so senders treat it like a broken link instead of crashing.
        assertThrows<IOException> {
            FrameCodec.write(DataOutputStream(ByteArrayOutputStream()), ByteArray(FrameCodec.MAX_FRAME_BYTES + 1))
        }
    }
}
