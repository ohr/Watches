package org.ear.watches.wear

import android.content.Context
import android.os.VibrationEffect
import android.os.VibrationEffect.createOneShot
import android.os.VibrationEffect.createPredefined
import android.os.VibrationEffect.createWaveform
import android.os.Vibrator
import org.ear.watches.session.timeline.SessionEvent.Type

/** Vibrations that tell what happened without a look at the watch. */
class Feedback(context: Context) {

    private val vibrator = context.getSystemService(Vibrator::class.java)

    fun action(type: Type) = vibrator.vibrate(
        when (type) {
            Type.START, Type.LAP -> createOneShot(60, 255)
            Type.STOP -> createOneShot(300, 255)
            Type.RESET -> createWaveform(longArrayOf(0, 40, 80, 40), -1)
            Type.RESET_FULL -> deleted()
        }
    )

    fun removed() = vibrator.vibrate(deleted())

    private fun deleted() = createWaveform(longArrayOf(0, 200, 100, 200), -1)

    /** The crown moved on by one athlete. */
    fun step() = vibrator.vibrate(createPredefined(VibrationEffect.EFFECT_TICK))
}
