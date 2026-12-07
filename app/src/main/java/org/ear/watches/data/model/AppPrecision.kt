package org.ear.watches.data.model

import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Represents the formatting precision used for displaying stopwatch times.
 * Controls how many decimal digits of a second are shown (e.g., tenths, hundredths, or none).
 */
@Serializable
enum class AppPrecision(
    val displayName: String,
    val decimalDigits: Int,
    val refreshMillis: Long,
) {
    TENTHS("0.1s", 1, 50L),
    HUNDREDTHS("0.01s", 2, 16L),
    SECONDS("1s", 0, 500L);

    val refreshInterval: Duration get() = refreshMillis.milliseconds

    /**
     * The precision of a running time when this is the result precision: tenths at most (finer
     * digits only flicker while running), and only seconds from [SUBSECONDS_WHILE_RUNNING_UNTIL] on.
     */
    fun whileRunning(elapsedMillis: Long): AppPrecision {
        if (this == SECONDS || elapsedMillis >= SUBSECONDS_WHILE_RUNNING_UNTIL.inWholeMilliseconds) {
            return SECONDS
        }
        return TENTHS
    }

    companion object {
        /** Running times from this long on are shown in whole seconds. */
        val SUBSECONDS_WHILE_RUNNING_UNTIL: Duration = 5.minutes

        /** By its enum name as stored in settings, or null if unknown. */
        fun fromName(name: String?): AppPrecision? = entries.find { it.name == name }
    }
}
