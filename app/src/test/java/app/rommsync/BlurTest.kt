package app.rommsync

import app.rommsync.ui.blurred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BlurTest {
    private fun red(c: Int) = c shr 16 and 0xFF

    @Test fun oneColorStaysAsItIs() {
        val c = 0xFF336699.toInt()
        assertTrue(blurred(IntArray(12 * 7) { c }, 12, 7, 2).all { it == c })
    }

    @Test fun anEdgeIsSoftenedTheRightWayRound() {
        // Wider than tall, dark on the left: a picture turned or mirrored on the way would show.
        val (w, h) = 40 to 10
        val out = blurred(IntArray(w * h) { if (it % w < w / 2) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }, w, h, 3)
        for (y in 0 until h) {
            val row = (0 until w).map { red(out[y * w + it]) }
            assertEquals(row.sorted(), row)
            assertEquals(0, row.first())
            assertEquals(255, row.last())
            assertTrue(row[w / 2] in 100..180)
        }
    }

    @Test fun smallerThanTheBlurIsFine() {
        assertEquals(6, blurred(IntArray(6) { 0xFF102030.toInt() }, 3, 2, 4).size)
    }
}
