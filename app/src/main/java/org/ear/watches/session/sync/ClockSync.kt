package org.ear.watches.session.sync

import kotlinx.serialization.Serializable

/**
 * One NTP-style ping: [t1] client send, [t2] host receive, [t3] host send, [t4] client receive.
 * [t1]/[t4] are on the client clock, [t2]/[t3] on the host clock.
 */
data class SyncExchange(val t1: Long, val t2: Long, val t3: Long, val t4: Long) {
    /** Network round trip, without the time the host spent answering. */
    val rttNanos: Long get() = (t4 - t1) - (t3 - t2)

    /** host clock − client clock, assuming both directions take equally long. */
    val offsetNanos: Long get() = ((t2 - t1) + (t3 - t4)) / 2

    /** Client time the offset refers to (midpoint of the exchange). */
    val localMidpointNanos: Long get() = t1 + (t4 - t1) / 2
}

/**
 * Result of one sync burst: at client time [localTimeNanos], host clock = client clock + [offsetNanos].
 * The error of the offset is at most [rttNanos] / 2 (fully asymmetric delay), usually much less.
 */
@Serializable
data class SyncSample(
    val localTimeNanos: Long,
    val offsetNanos: Long,
    val rttNanos: Long
) {
    val maxErrorNanos: Long get() = rttNanos / 2
}

object SyncBurst {
    const val MIN_EXCHANGES = 3

    /**
     * Combines the exchanges of one burst into a sample. Delays only ever add time, so the
     * exchanges with the lowest round trip are the most trustworthy: keep the fastest quarter
     * (at least [MIN_EXCHANGES]) and take the median of their offsets.
     * Returns null if there are too few exchanges or none is plausible.
     */
    fun evaluate(exchanges: List<SyncExchange>): SyncSample? {
        val valid = exchanges.filter { it.rttNanos >= 0 }
        if (valid.size < MIN_EXCHANGES) return null
        val best = valid.sortedBy { it.rttNanos }.take(maxOf(MIN_EXCHANGES, valid.size / 4))
        val byOffset = best.sortedBy { it.offsetNanos }
        val median = byOffset[byOffset.size / 2]
        return SyncSample(
            localTimeNanos = median.localMidpointNanos,
            offsetNanos = median.offsetNanos,
            // The round trip of the exchange the offset came from: bounds its error honestly.
            rttNanos = median.rttNanos
        )
    }
}

/**
 * Maps client time to host (master) time from the sync samples collected so far.
 *
 * Between two samples the offset is interpolated linearly, which cancels clock drift almost
 * completely; this is why a sync after the race makes earlier times more accurate. Before the
 * first or after the last sample, the offset is extrapolated with the drift estimated over the
 * samples (if they span at least [MIN_DRIFT_SPAN_NANOS]), otherwise kept constant.
 */
class ClockModel(samples: List<SyncSample>) {

    val samples: List<SyncSample> = samples.sortedBy { it.localTimeNanos }

    /** The fastest round trip of all samples (the best connection quality seen). */
    val bestRttNanos: Long? get() = samples.minOfOrNull { it.rttNanos }

    /** Host clock rate relative to the client clock, minus 1 (e.g. 2e-5 = host runs 20 ppm fast). */
    val drift: Double? = estimateDrift(this.samples)

    val driftPpm: Double? get() = drift?.times(1e6)

    val isEmpty: Boolean get() = samples.isEmpty()

    /** host − client offset at client time [localNanos]; null without samples. */
    fun offsetAt(localNanos: Long): Long? {
        if (samples.isEmpty()) return null
        val first = samples.first()
        val last = samples.last()
        return when {
            localNanos <= first.localTimeNanos -> extrapolate(first, localNanos)
            localNanos >= last.localTimeNanos -> extrapolate(last, localNanos)
            else -> {
                val i = samples.indexOfLast { it.localTimeNanos <= localNanos }
                val a = samples[i]
                val b = samples[i + 1]
                val span = b.localTimeNanos - a.localTimeNanos
                if (span == 0L) a.offsetNanos
                else a.offsetNanos + ((b.offsetNanos - a.offsetNanos).toDouble() *
                    (localNanos - a.localTimeNanos) / span).toLong()
            }
        }
    }

    /** Client time [localNanos] in host time; null without samples. */
    fun toHostTime(localNanos: Long): Long? = offsetAt(localNanos)?.let { localNanos + it }

    /**
     * Upper bound for the error at [localNanos]: half the round trip of the samples used, plus
     * the drift accumulated when extrapolating (unknown drift counted as [ASSUMED_MAX_DRIFT]).
     * Times with a sample on both sides are "final"; others are provisional.
     */
    fun maxErrorAt(localNanos: Long): Long? {
        if (samples.isEmpty()) return null
        val first = samples.first()
        val last = samples.last()
        // Extrapolation already corrects for a known drift; only its uncertainty remains.
        val driftBound = if (drift == null) ASSUMED_MAX_DRIFT else DRIFT_UNCERTAINTY
        return when {
            localNanos < first.localTimeNanos ->
                first.maxErrorNanos + (driftBound * (first.localTimeNanos - localNanos)).toLong()
            localNanos > last.localTimeNanos ->
                last.maxErrorNanos + (driftBound * (localNanos - last.localTimeNanos)).toLong()
            else -> {
                val i = samples.indexOfLast { it.localTimeNanos <= localNanos }
                val next = samples.getOrNull(i + 1) ?: samples[i]
                maxOf(samples[i].maxErrorNanos, next.maxErrorNanos)
            }
        }
    }

    /** True if a sample exists after [localNanos], i.e. the converted time will not change much anymore. */
    fun isBracketed(localNanos: Long): Boolean =
        samples.isNotEmpty() && samples.first().localTimeNanos <= localNanos && samples.last().localTimeNanos >= localNanos

    private fun extrapolate(anchor: SyncSample, localNanos: Long): Long {
        val d = drift ?: return anchor.offsetNanos
        return anchor.offsetNanos + (d * (localNanos - anchor.localTimeNanos)).toLong()
    }

    companion object {
        /** Drift is only estimated from samples spanning at least this long (shorter: noise dominates). */
        const val MIN_DRIFT_SPAN_NANOS = 30_000_000_000L

        /** Only the samples of this last stretch are used for the drift (temperature changes it). */
        const val DRIFT_WINDOW_NANOS = 15 * 60_000_000_000L

        /** Typical worst case for phone crystals when drift is not known yet. */
        const val ASSUMED_MAX_DRIFT = 50e-6

        /** Remaining uncertainty of an estimated drift. */
        const val DRIFT_UNCERTAINTY = 5e-6

        /** Least-squares slope of offset over local time, weighted towards fast (precise) samples. */
        internal fun estimateDrift(sorted: List<SyncSample>): Double? {
            if (sorted.size < 2) return null
            val end = sorted.last().localTimeNanos
            val window = sorted.filter { end - it.localTimeNanos <= DRIFT_WINDOW_NANOS }
            if (window.size < 2) return null
            if (window.last().localTimeNanos - window.first().localTimeNanos < MIN_DRIFT_SPAN_NANOS) return null
            // Weights 1/rtt²; centred coordinates keep the doubles precise.
            val weights = window.map { 1.0 / (maxOf(it.rttNanos, 100_000L).toDouble().let { r -> r * r }) }
            val sumW = weights.sum()
            val x0 = window.first().localTimeNanos
            val y0 = window.first().offsetNanos
            val meanX = window.indices.sumOf { weights[it] * (window[it].localTimeNanos - x0) } / sumW
            val meanY = window.indices.sumOf { weights[it] * (window[it].offsetNanos - y0) } / sumW
            var sxx = 0.0
            var sxy = 0.0
            window.forEachIndexed { i, s ->
                val dx = (s.localTimeNanos - x0) - meanX
                val dy = (s.offsetNanos - y0) - meanY
                sxx += weights[i] * dx * dx
                sxy += weights[i] * dx * dy
            }
            return if (sxx == 0.0) null else sxy / sxx
        }
    }
}
