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
        assertEquals(TouchTarget.START, TouchTarget.at(Phase.READY, onLeftHalf = true))
        assertEquals(TouchTarget.START, TouchTarget.at(Phase.READY, onLeftHalf = false))
        assertEquals(TouchTarget.LAP_OR_STOP, TouchTarget.at(Phase.RUNNING, onLeftHalf = true))
        assertEquals(TouchTarget.LAP_OR_STOP, TouchTarget.at(Phase.RUNNING, onLeftHalf = false))
        assertEquals(TouchTarget.RESET, TouchTarget.at(Phase.STOPPED, onLeftHalf = true))
        assertEquals(TouchTarget.RESUME, TouchTarget.at(Phase.STOPPED, onLeftHalf = false))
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
    fun onlyAClearVerticalSwipe_changesTheAthlete() {
        assertEquals(1, swipeSteps(x = 10f, y = -80f, minDistance = 64f))
        assertEquals(-1, swipeSteps(x = -10f, y = 80f, minDistance = 64f))
        assertEquals(0, swipeSteps(x = 0f, y = -50f, minDistance = 64f))
        assertEquals(0, swipeSteps(x = 90f, y = 80f, minDistance = 64f))
    }

    @Test
    fun startAndResume_doNotCareHowLong() {
        assertEquals(Type.START, TouchTarget.START.released(5.seconds))
        assertEquals(Type.START, TouchTarget.RESUME.released(5.seconds))
    }
}
