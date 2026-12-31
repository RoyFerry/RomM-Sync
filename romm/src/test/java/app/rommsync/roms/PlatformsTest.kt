package app.rommsync.roms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformsTest {
    @Test fun esDeFoldersAndRegionalTwins() {
        for (f in listOf("switch", "switch2", "famicom", "megadrive", "pcengine", "sfc", "neogeo", "c64", "ps4", "zxspectrum")) {
            assertEquals(f, Platforms.byFolder(f)?.folder)
        }
        assertEquals("snes", Platforms.byFolder("SNES")?.folder)
        assertNull(Platforms.byFolder("superconsole"))
        assertTrue(Platforms.sameSystem("megadrive", "Genesis"))
        assertFalse(Platforms.sameSystem("snes", "nes"))
        // Screens show folders and names: no two platforms share either.
        assertEquals(Platforms.all.size, Platforms.all.map { it.folder }.toSet().size)
        assertEquals(Platforms.all.size, Platforms.all.map { it.name.lowercase() }.toSet().size)
    }
}
