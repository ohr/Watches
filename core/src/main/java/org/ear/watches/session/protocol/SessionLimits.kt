package org.ear.watches.session.protocol

import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.remote.NewWatch
import org.ear.watches.remote.RemovedWatch
import org.ear.watches.session.timeline.SessionEvent
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Bounds for everything that comes over the network, so that no other device (one that only
 * found the session, or even one that knows the code) can exhaust memory, storage or CPU, or
 * smuggle odd text into the app, logs or exports. Generous for real use: a track meeting has
 * tens of athletes with tens of laps each, from a handful of devices.
 */
object SessionLimits {
    /** One message on the wire, encrypted ([SessionMessage.MAX_MESSAGE_BYTES] plus the tag). */
    const val MAX_FRAME_BYTES = SessionMessage.MAX_MESSAGE_BYTES + MessageCipher.OVERHEAD_BYTES

    /** TCP: messages received but not handled yet, per link; a peer that floods is slowed down. */
    const val INCOMING_QUEUE = 256

    /**
     * Nearby: bytes received but not handled yet, per link (Nearby cannot slow the sender down,
     * so a peer beyond this is disconnected). Room for the largest snapshot a host may send.
     */
    const val NEARBY_QUEUE_BYTES = 16L * 1024 * 1024

    /** Links that have not finished the handshake yet; further connections are closed right away. */
    const val MAX_PENDING_HANDSHAKES = 8

    /** A link must finish the handshake within this time, else the host closes it. */
    val HANDSHAKE_TIMEOUT: Duration = 10.seconds

    const val MAX_WATCHES = 500
    const val MAX_ROSTER_PARTS = 200
    const val MAX_PENDING_ROSTER_VERSIONS = 4

    /** All timing events of a session together (laps, starts, stops of every device). */
    const val MAX_EVENTS = 100_000

    /** IDs (devices, watches): longer ones or ones with control characters are refused. */
    const val MAX_ID_LENGTH = 64

    /** Names, stations, run names: longer ones are cut. */
    const val MAX_TEXT_LENGTH = 200

    /** Nonces, proofs, public keys of the handshake. */
    const val MAX_HANDSHAKE_FIELD_LENGTH = 512

    /** Bidirectional overrides can make a name display as something else. */
    private val DIRECTION_OVERRIDES = setOf(
        '\u202A', '\u202B', '\u202C', '\u202D', '\u202E', '\u2066', '\u2067', '\u2068', '\u2069'
    )

    private fun isUnsafe(char: Char): Boolean = char.isISOControl() || char in DIRECTION_OVERRIDES

    /**
     * Text from another device as shown here: without control characters (line breaks would fake
     * log lines or break exports) and direction overrides, and at most [MAX_TEXT_LENGTH] long.
     */
    fun cleanText(text: String): String = text.filterNot(::isUnsafe).take(MAX_TEXT_LENGTH)

    fun isId(text: String, maxLength: Int = MAX_ID_LENGTH): Boolean =
        text.isNotEmpty() && text.length <= maxLength && text.none(::isUnsafe)

    private fun isHandshakeField(value: String): Boolean =
        value.length <= MAX_HANDSHAKE_FIELD_LENGTH && value.none(::isUnsafe)

    fun isPlausible(hello: SessionMessage.Hello): Boolean =
        isId(hello.deviceId) && hello.deviceName.length <= MAX_TEXT_LENGTH &&
            isHandshakeField(hello.sessionTag) && isHandshakeField(hello.clientNonce) && isHandshakeField(hello.clientKey)

    fun isPlausible(challenge: SessionMessage.Challenge): Boolean =
        isHandshakeField(challenge.hostNonce) && isHandshakeField(challenge.hostKey)

    /** An event as a real device records it: valid IDs, times not negative. */
    fun isPlausible(event: SessionEvent): Boolean =
        isId(event.deviceId) && isId(event.watchId) && event.seq >= 0 && event.rev >= 0 &&
            event.localTimeNanos >= 0 && event.wallClockMillis >= 0

    /** A watch added on a Wear OS remote. */
    fun isPlausible(watch: NewWatch): Boolean =
        isId(watch.deviceId) && isId(watch.id) && watch.seq >= 0 && watch.position in 0 until MAX_WATCHES &&
            watch.namePrefix == cleanText(watch.namePrefix)

    fun isPlausible(watch: RemovedWatch): Boolean =
        isId(watch.deviceId) && isId(watch.id) && watch.seq >= 0

    /** [event] with its texts cleaned (see [cleanText]). */
    fun cleaned(event: SessionEvent): SessionEvent = event.withTexts(::cleanText)

    /** A roster (part) as a real host sends it: not too many watches, valid IDs. */
    fun isPlausible(watches: List<StopwatchItem>): Boolean =
        watches.size <= MAX_WATCHES && watches.all { isId(it.id) }

    /** [watches] with all their texts cleaned (see [cleanText]). */
    fun cleaned(watches: List<StopwatchItem>): List<StopwatchItem> = watches.map { it.withTexts(::cleanText) }
}
