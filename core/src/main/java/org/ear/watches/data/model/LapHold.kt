package org.ear.watches.data.model

/**
 * How long the display of a running stopwatch stands still at a lap just taken, so that its time
 * can be read, before it shows the running times again. 0 seconds: not at all.
 */
object LapHold {
    const val DEFAULT_SECONDS = 2

    /** The choices in the settings. */
    val SECONDS_OPTIONS = listOf(0, 1, 2, 3, 5, 10)
}
