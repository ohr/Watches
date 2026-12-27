package org.ear.watches.wear

import org.ear.watches.remote.RemoteWatch.Phase
import org.ear.watches.session.timeline.SessionEvent.Type
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class TouchTargetTest {

    @Test
    fun onlyAStoppedWatch_hasHalves() {
        assertEquals(TouchTarget.START_OR_REMOVE, TouchTarget.at(Phase.READY, onLeftHalf = true, canRemove = true))
        assertEquals(TouchTarget.START_OR_REMOVE, TouchTarget.at(Phase.READY, onLeftHalf = false, canRemove = true))
        assertEquals(TouchTarget.LAP_OR_STOP, TouchTarget.at(Phase.RUNNING, onLeftHalf = true, canRemove = true))
        assertEquals(TouchTarget.LAP_OR_STOP, TouchTarget.at(Phase.RUNNING, onLeftHalf = false, canRemove = true))
        assertEquals(TouchTarget.RESET, TouchTarget.at(Phase.STOPPED, onLeftHalf = true, canRemove = true))
        assertEquals(TouchTarget.RESUME, TouchTarget.at(Phase.STOPPED, onLeftHalf = false, canRemove = true))
    }

    @Test
    fun aSlowTap_isStillALap() {
        assertEquals(Type.LAP, TouchTarget.LAP_OR_STOP.released(100.milliseconds))
        assertEquals(Type.LAP, TouchTarget.LAP_OR_STOP.released(690.milliseconds))
        assertEquals(Type.STOP, TouchTarget.LAP_OR_STOP.hold)
    }

    @Test
    fun lettingGoOfDeleteEarly_doesNothing() {
        assertEquals(Type.RESET, TouchTarget.RESET.released(100.milliseconds))
        assertNull(TouchTarget.RESET.released(400.milliseconds))
        assertNull(TouchTarget.RESET.released(990.milliseconds))
        assertEquals(Type.RESET_FULL, TouchTarget.RESET.hold)
    }

    @Test
    fun swipes_needADirectionAndDistance_rightBelongsToTheSystem() {
        assertEquals(Swipe.UP, Swipe.of(x = 10f, y = -80f, minDistance = 64f))
        assertEquals(Swipe.DOWN, Swipe.of(x = -10f, y = 80f, minDistance = 64f))
        assertEquals(Swipe.LEFT, Swipe.of(x = -90f, y = 80f, minDistance = 64f))
        assertNull(Swipe.of(x = 90f, y = 10f, minDistance = 64f))
        assertNull(Swipe.of(x = 0f, y = -50f, minDistance = 64f))
    }

    @Test
    fun startAndResume_doNotCareHowLong() {
        assertEquals(Type.START, TouchTarget.START.released(5.seconds))
        assertEquals(Type.START, TouchTarget.RESUME.released(5.seconds))
    }

    @Test
    fun touchingARunningWatch_freezesTheTime_untilReleased() {
        val touch = TouchState()
        touch.begin(TouchTarget.LAP_OR_STOP, atNanos = 5L)
        assertEquals(5L, touch.frozenAtNanos)
        touch.end()
        assertEquals(5L, touch.frozenAtNanos)
        touch.release()
        assertNull(touch.frozenAtNanos)
        touch.begin(TouchTarget.RESUME, atNanos = 6L)
        assertNull(touch.frozenAtNanos)
    }

    @Test
    fun holdingAReadyWatch_removesIt_lettingGoEarlierStarts() {
        assertEquals(TouchTarget.START, TouchTarget.at(Phase.READY, onLeftHalf = true, canRemove = false))
        assertEquals(Type.START, TouchTarget.START_OR_REMOVE.released(990.milliseconds))
        assertNull(TouchTarget.START_OR_REMOVE.hold)
        val touch = TouchState()
        touch.begin(TouchTarget.START_OR_REMOVE, atNanos = 0L)
        assertNull(touch.progress(200_000_000L))
        assertEquals(0.5f, touch.progress(500_000_000L))
    }
}
