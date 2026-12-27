package org.ear.watches.wear

import org.ear.watches.data.model.AppPrecision
import org.ear.watches.data.model.StopwatchItem
import org.ear.watches.remote.RemoteWatch
import org.ear.watches.session.timeline.SessionEvent.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class UntilNextChangeTest {

    private val margin = 1.milliseconds

    private fun after(millis: Long, precision: AppPrecision) = untilNextChange(millis * 1_000_000L, precision) - margin

    @Test
    fun tenthsAndHundredths_changeEveryTenth_whileRunning() {
        assertEquals(70.milliseconds, after(12_330, AppPrecision.TENTHS))
        assertEquals(100.milliseconds, after(12_300, AppPrecision.HUNDREDTHS))
    }

    @Test
    fun wholeSeconds_changeOnceASecond() {
        assertEquals(670.milliseconds, after(12_330, AppPrecision.SECONDS))
        assertEquals(670.milliseconds, after(5.minutes.inWholeMilliseconds + 330, AppPrecision.HUNDREDTHS))
    }

    @Test
    fun runAndLap_changeTogetherInTenths_separatelyInSeconds() {
        val minute = 60_000_000_000L
        val started = RemoteWatch.of(StopwatchItem.newAt(0, "Anna")).after(Type.START, 0L)
        val lapped = started.after(Type.LAP, 6 * minute + 250_000_000L)
        assertEquals(2_050_000_000L, lapped.lapTimeAt(6 * minute + 2_300_000_000L))
        assertEquals(50.milliseconds, untilNextChange(lapped, 6 * minute + 2_300_000_000L, AppPrecision.TENTHS, Duration.ZERO) - margin)
        // The lap changes after 250 ms, the run after a second.
        assertEquals(250.milliseconds, untilNextChange(lapped, 12 * minute, AppPrecision.TENTHS, Duration.ZERO) - margin)
        // The lap changes after 850 ms, the run after 600 ms.
        assertEquals(600.milliseconds, untilNextChange(lapped, 12 * minute + 400_000_000L, AppPrecision.TENTHS, Duration.ZERO) - margin)
    }

    @Test
    fun afterALap_nothingChangesUntilTheHoldEnds() {
        val lapped = RemoteWatch.of(StopwatchItem.newAt(0, "Anna")).after(Type.START, 0L).after(Type.LAP, 40_000_000_000L)
        assertEquals(1_500.milliseconds, untilNextChange(lapped, 40_500_000_000L, AppPrecision.TENTHS, 2.seconds) - margin)
        assertEquals(100.milliseconds, untilNextChange(lapped, 42_000_000_000L, AppPrecision.TENTHS, 2.seconds) - margin)
    }
}
