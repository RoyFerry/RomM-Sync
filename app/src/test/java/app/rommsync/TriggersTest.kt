package app.rommsync

import org.junit.Assert.assertEquals
import org.junit.Test

class TriggersTest {
    private val steps = mutableListOf<Int>()
    private val triggers = Triggers { steps += it }

    @Test fun aPullSentBothWaysIsOneStep() {
        triggers.axes(0f, 0.3f)
        triggers.key(1, true)
        triggers.axes(0f, 1f)
        triggers.key(1, true)
        triggers.key(1, false)
        triggers.axes(0f, 0f)
        assertEquals(listOf(1), steps)
        triggers.key(1, true)
        assertEquals(listOf(1, 1), steps)
    }

    @Test fun oneHeldHalfwayStepsOnce() {
        for (at in listOf(0.4f, 0.55f, 0.45f, 0.55f)) triggers.axes(at, 0f)
        assertEquals(listOf(-1), steps)
        triggers.axes(0.1f, 0f)
        triggers.axes(0.6f, 0f)
        assertEquals(listOf(-1, -1), steps)
    }

    @Test fun oneLetGoOfElsewhereStepsAgain() {
        triggers.key(-1, true)
        triggers.release()
        triggers.key(-1, true)
        assertEquals(listOf(-1, -1), steps)
    }
}
