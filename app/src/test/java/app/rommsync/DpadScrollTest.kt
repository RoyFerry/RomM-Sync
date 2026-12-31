package app.rommsync

import androidx.compose.ui.geometry.Rect
import app.rommsync.ui.isFar
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DpadScrollTest {
    private fun at(top: Int, height: Int = 50) = Rect(0f, top.toFloat(), 100f, (top + height).toFloat())
    private fun down(focused: Rect, vararg others: Rect) = isFar(true, 1000f, focused, others.toList() + focused)
    private fun up(focused: Rect, vararg others: Rect) = isFar(false, 1000f, focused, others.toList() + focused)

    @Test fun whatsNearGetsTheFocus() {
        assertFalse(down(at(200), at(700)))
        assertFalse(down(at(200), at(1400)))
        assertFalse(up(at(700), at(200)))
        assertFalse(up(at(700), at(-400)))
    }

    @Test fun whatsFarIsScrolledTo() {
        assertTrue(down(at(200), at(1800)))
        assertTrue(up(at(700), at(-900)))
        // What's beside it, or behind it, isn't on the way.
        assertTrue(down(at(200), at(200), at(100), at(1800)))
        assertTrue(up(at(700), at(700), at(800), at(-900)))
    }

    @Test fun theFocusIsScrolledBackToWhereItWasLeft() {
        // Left below by scrolling up, or above by scrolling down.
        assertTrue(down(at(1300), at(1400)))
        assertTrue(up(at(-300), at(-400)))
        // On the way on, it's left behind.
        assertFalse(down(at(-300), at(600)))
        assertFalse(up(at(1300), at(600)))
    }

    @Test fun aTallOneThatWontFitInAStepIsScrolledTo() = assertTrue(down(at(900), at(960, height = 2000)))
}
