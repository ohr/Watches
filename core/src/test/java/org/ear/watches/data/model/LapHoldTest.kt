package org.ear.watches.data.model

import org.ear.watches.remote.RemoteWatch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class LapHoldTest {

    private val second = 1_000_000_000L
    private val started = StopwatchItem(name = "Anna", pastelColorHex = 1).start(10 * second, 0L)
    private val lapped = started.lapAt(50 * second)

    @Test
    fun aLapShows_untilTheHoldIsOver_onPhoneAndWatchAlike() {
        assertEquals(40_000L, lapped.heldLap(50 * second, 2.seconds)?.lapTimeMillis)
        assertEquals(1, lapped.heldLap(51_999_000_000L, 2.seconds)?.lapNumber)
        assertNull(lapped.heldLap(52 * second, 2.seconds))

        val remote = RemoteWatch.of(lapped)
        assertEquals(1_500.milliseconds, remote.lapHoldLeft(50_500_000_000L, 2.seconds))
        assertEquals(Duration.ZERO, remote.lapHoldLeft(52 * second, 2.seconds))
    }

    @Test
    fun aDisplayClockSlightlyBehindTheLap_showsItToo() {
        assertEquals(1, lapped.heldLap(49_990_000_000L, 2.seconds)?.lapNumber)
        assertEquals(2.seconds, RemoteWatch.of(lapped).lapHoldLeft(49_990_000_000L, 2.seconds))
    }

    @Test
    fun withoutHold_withoutLap_orStopped_theRunningTimesShow() {
        assertNull(lapped.heldLap(50 * second, Duration.ZERO))
        assertNull(started.heldLap(11 * second, 2.seconds))
        assertNull(lapped.pauseAt(51 * second).heldLap(51 * second, 2.seconds))
        assertEquals(Duration.ZERO, RemoteWatch.of(started).lapHoldLeft(11 * second, 2.seconds))
        assertEquals(Duration.ZERO, RemoteWatch.of(lapped.pauseAt(51 * second)).lapHoldLeft(51 * second, 2.seconds))
    }
}
