package app.rommsync.roms

import org.junit.Assert.assertEquals
import org.junit.Test

class SizesTest {
    @Test fun scalingDoesntOverflowOnBigDiscs() {
        val disc = 4_214_095_872L // a real PS2 DVD image
        assertEquals(disc / 2, Sizes.scale(disc / 2, disc, disc))
        assertEquals(disc, Sizes.scale(disc, disc, disc))
        assertEquals(0, Sizes.scale(5, 0, disc))
        assertEquals("never past the end", 100, Sizes.scale(200, 100, 100))
    }

    @Test fun formats() {
        assertEquals("512 B", Sizes.format(512))
        assertEquals("3.9 GB", Sizes.format(4_214_095_872L))
    }
}
