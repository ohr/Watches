package org.ear.watches.session.protocol

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SessionMessageTest {

    @Test
    fun allMessages_roundTrip() {
        val messages = listOf(
            SessionMessage.Hello(1, "ABC234", "dev-1", "Pixel"),
            SessionMessage.Welcome(1, "ABC234", "dev-0", "Host"),
            SessionMessage.Reject("nope"),
            SessionMessage.SyncRequest(7, Long.MAX_VALUE - 1),
            SessionMessage.SyncResponse(7, 1, 2, 3)
        )
        messages.forEach { assertEquals(it, SessionMessage.decode(SessionMessage.encode(it))) }
    }

    @Test
    fun encoding_usesTypeDiscriminator() {
        val json = SessionMessage.encode(SessionMessage.SyncRequest(1, 2)).decodeToString()
        assertTrue(json.contains("\"type\":\"sync_req\""), json)
    }

    @Test
    fun unknownOrBrokenMessages_decodeToNull() {
        assertNull(SessionMessage.decode("""{"type":"future_message","x":1}""".encodeToByteArray()))
        assertNull(SessionMessage.decode("not json".encodeToByteArray()))
    }

    @Test
    fun unknownFields_areIgnored() {
        val decoded = SessionMessage.decode("""{"type":"sync_req","seq":1,"t1":2,"newField":true}""".encodeToByteArray())
        assertEquals(SessionMessage.SyncRequest(1, 2), decoded)
    }
}
