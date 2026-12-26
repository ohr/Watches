package org.ear.watches.session.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

private const val MS = 1_000_000L
private const val S = 1_000_000_000L

class ClockSyncTest {

    /** Exchange where host = client + [offset], with the given one-way delays. */
    private fun exchange(at: Long, offset: Long, up: Long, down: Long, processing: Long = 100_000) =
        SyncExchange(t1 = at, t2 = at + up + offset, t3 = at + up + offset + processing, t4 = at + up + processing + down)

    @Test
    fun exchange_symmetricDelay_givesExactOffsetAndRtt() {
        val e = exchange(at = 10 * S, offset = 5 * S, up = 3 * MS, down = 3 * MS)
        assertEquals(5 * S, e.offsetNanos)
        assertEquals(6 * MS, e.rttNanos)
    }

    @Test
    fun exchange_asymmetricDelay_errorIsHalfTheDifference() {
        val e = exchange(at = 0, offset = 1 * S, up = 1 * MS, down = 9 * MS)
        assertEquals(1 * S - 4 * MS, e.offsetNanos)
    }

    @Test
    fun burst_prefersFastestExchanges() {
        val fast = List(4) { exchange(at = it * 50 * MS, offset = 7 * S, up = 1 * MS, down = 1 * MS) }
        // Slow ones are badly asymmetric (e.g. a retransmit on the way back).
        val slow = List(12) { exchange(at = (10 + it) * 50 * MS, offset = 7 * S, up = 1 * MS, down = 40 * MS) }

        val sample = SyncBurst.evaluate(fast + slow)

        assertNotNull(sample)
        assertEquals(7 * S, sample!!.offsetNanos)
        assertEquals(2 * MS, sample.rttNanos) // host processing time is not part of the round trip
    }

    @Test
    fun burst_tooFewAnswers_givesNoSample() {
        assertNull(SyncBurst.evaluate(List(2) { exchange(at = 0, offset = 0, up = MS, down = MS) }))
        assertNull(SyncBurst.evaluate(emptyList()))
    }

    @Test
    fun model_withoutSamples_hasNoOffset() {
        val model = ClockModel(emptyList())
        assertNull(model.offsetAt(0))
        assertNull(model.maxErrorAt(0))
        assertFalse(model.isBracketed(0))
    }

    @Test
    fun model_interpolatesBetweenSamples() {
        val model = ClockModel(
            listOf(
                SyncSample(localTimeNanos = 100 * S, offsetNanos = 1_000 * MS, rttNanos = 2 * MS),
                SyncSample(localTimeNanos = 0, offsetNanos = 0, rttNanos = 2 * MS) // unsorted on purpose
            )
        )
        assertEquals(500 * MS, model.offsetAt(50 * S))
        assertEquals(50 * S + 500 * MS, model.toHostTime(50 * S))
        assertTrue(model.isBracketed(50 * S))
        assertEquals(1 * MS, model.maxErrorAt(50 * S))
    }

    @Test
    fun model_estimatesDrift_andExtrapolatesWithIt() {
        val drift = 20e-6 // host runs 20 ppm fast
        val samples = (0..10).map { i ->
            val t = i * 10 * S
            SyncSample(localTimeNanos = t, offsetNanos = 3 * S + (t * drift).toLong(), rttNanos = 2 * MS)
        }
        val model = ClockModel(samples)

        assertEquals(20.0, model.driftPpm!!, 0.01)
        // 60 s after the last sample: 1.2 ms more offset, predicted by the drift.
        val later = 160 * S
        val expected = 3 * S + (later * drift).toLong()
        assertTrue(abs(model.offsetAt(later)!! - expected) < 1_000)
        assertFalse(model.isBracketed(later))
    }

    @Test
    fun model_shortSpan_noDrift_keepsLastOffsetAndAssumesWorstCaseError() {
        val model = ClockModel(
            listOf(
                SyncSample(0, 5 * MS, 2 * MS),
                SyncSample(10 * S, 6 * MS, 2 * MS)
            )
        )
        assertNull(model.drift)
        assertEquals(6 * MS, model.offsetAt(70 * S))
        // 1 ms (rtt/2) + 50 ppm over 60 s = 1 ms + 3 ms
        assertEquals(4 * MS, model.maxErrorAt(70 * S))
    }

    @Test
    fun model_driftIgnoresNoisySlowSamples() {
        val drift = -15e-6
        val samples = (0..20).map { i ->
            val t = i * 10 * S
            val slow = i % 3 == 0
            // Slow samples carry a large error; their weight must be small.
            val noise = if (slow) (if (i % 2 == 0) 8 * MS else -8 * MS) else 0
            SyncSample(t, (t * drift).toLong() + noise, if (slow) 30 * MS else 1 * MS)
        }
        assertEquals(-15.0, ClockModel(samples).driftPpm!!, 1.0)
    }
}
