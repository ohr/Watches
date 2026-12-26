package org.ear.watches.wear

import org.ear.watches.remote.RemoteWatch.Phase
import org.ear.watches.session.timeline.SessionEvent.Type
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * What a touch on the timing screen does. The whole screen is the button; only a stopped watch
 * has two halves.
 *
 * @property hold Done as soon as the finger has stayed for [holdTime]; null if holding is nothing special.
 * @property tapUntil Lifting the finger later than this (and before [holdTime]) does nothing.
 * @property ringFrom The ring that fills while holding shows from here on, not for a short tap.
 */
enum class TouchTarget(
    val tap: Type,
    val hold: Type? = null,
    val holdTime: Duration = Duration.INFINITE,
    val tapUntil: Duration = holdTime,
    val ringFrom: Duration = Duration.INFINITE
) {
    START(tap = Type.START),
    LAP_OR_STOP(tap = Type.LAP, hold = Type.STOP, holdTime = 700.milliseconds, ringFrom = 200.milliseconds),
    RESUME(tap = Type.START),

    /** Deleting all runs is not asked for again: letting go early must not even reset. */
    RESET(
        tap = Type.RESET, hold = Type.RESET_FULL, holdTime = 1_000.milliseconds,
        tapUntil = 300.milliseconds, ringFrom = 300.milliseconds
    );

    /** The action when the finger is lifted after [held], or null. */
    fun released(held: Duration): Type? = tap.takeIf { held < tapUntil }

    companion object {
        fun at(phase: Phase, onLeftHalf: Boolean): TouchTarget = when (phase) {
            Phase.READY -> START
            Phase.RUNNING -> LAP_OR_STOP
            Phase.STOPPED -> if (onLeftHalf) RESET else RESUME
        }
    }
}
