package org.ear.watches.wear

import org.ear.watches.remote.RemoteWatch.Phase
import org.ear.watches.session.timeline.SessionEvent.Type
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/**
 * What a touch on the timing screen does. The whole screen is the button; only a stopped watch
 * has two halves.
 *
 * @property hold Done as soon as the finger has stayed for [holdTime]; null if holding is nothing special,
 *   or if it [removes] the watch.
 * @property tapUntil Lifting the finger later than this (and before [holdTime]) does nothing.
 * @property ringFrom The ring that fills while holding shows from here on, not for a short tap.
 */
enum class TouchTarget(
    val tap: Type,
    val hold: Type? = null,
    val holdTime: Duration = Duration.INFINITE,
    val tapUntil: Duration = holdTime,
    val ringFrom: Duration = Duration.INFINITE,
    val removes: Boolean = false
) {
    /** Where watches cannot be removed. */
    START(tap = Type.START),

    /** Letting go early still starts: a start that was pressed a little long must not be lost. */
    START_OR_REMOVE(tap = Type.START, holdTime = 1_000.milliseconds, ringFrom = 300.milliseconds, removes = true),
    LAP_OR_STOP(tap = Type.LAP, hold = Type.STOP, holdTime = 700.milliseconds, ringFrom = 200.milliseconds),
    RESUME(tap = Type.START),

    /** Deleting all runs is not asked for again: letting go early must not even reset. */
    RESET(
        tap = Type.RESET, hold = Type.RESET_FULL, holdTime = 1_000.milliseconds,
        tapUntil = 300.milliseconds, ringFrom = 300.milliseconds
    );

    val canHold: Boolean get() = hold != null || removes

    /** Holding deletes something, so its ring warns. */
    val deletes: Boolean get() = removes || hold == Type.RESET_FULL

    /** The action when the finger is lifted after [held], or null. */
    fun released(held: Duration): Type? = tap.takeIf { held < tapUntil }

    companion object {
        fun at(phase: Phase, onLeftHalf: Boolean, canRemove: Boolean): TouchTarget = when (phase) {
            Phase.READY -> if (canRemove) START_OR_REMOVE else START
            Phase.RUNNING -> LAP_OR_STOP
            Phase.STOPPED -> if (onLeftHalf) RESET else RESUME
        }
    }
}
