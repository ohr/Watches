package org.ear.watches.wear

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CrownStepsTest {

    @Test
    fun smallMovements_addUp() {
        val crown = CrownSteps()
        assertEquals(listOf(0, 0, 1, 0), listOf(0.4f, 0.4f, 0.4f, 0.4f).map(crown::add))
    }

    @Test
    fun turningBack_startsOver() {
        val crown = CrownSteps()
        crown.add(0.9f)
        assertEquals(0, crown.add(-0.5f))
        assertEquals(-1, crown.add(-0.6f))
    }

    @Test
    fun aFastTurn_isSeveralSteps() {
        assertEquals(3, CrownSteps().add(3.2f))
    }
}
