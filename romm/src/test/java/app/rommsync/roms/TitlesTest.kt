package app.rommsync.roms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TitlesTest {
    @Test fun titlesCompareAcrossNamingStyles() {
        val dat = Titles.title("Legend of Zelda, The - A Link to the Past (USA)")
        assertEquals(dat, Titles.title("The Legend of Zelda - A Link to the Past (U) [!].sfc"))
        assertEquals(dat, Titles.title("legend of zelda a link to the past.zip"))
        assertEquals(Titles.title("Mario & Wario (Japan)"), Titles.title("Mario and Wario.sfc"))
    }

    @Test fun decryptedImagesKeepTheirTitle() {
        assertEquals(Titles.title("Burnout Paradise (USA)"), Titles.title("Burnout Paradise (USA).dec.chd"))
        assertEquals(setOf("usa"), Titles.tags("Burnout Paradise (USA).dec.iso"))
    }

    @Test fun tags() {
        assertEquals(setOf("usa", "rev 1"), Titles.tags("Game (USA) (Rev 1) [!].sfc"))
        assertEquals(setOf("usa", "europe"), Titles.tags("Game (U, E).zip"))
    }

    @Test fun discsMustAgree() {
        assertNull(Titles.score("Game (Disc 1).chd", "Game (USA) (Disc 2)"))
        assertTrue(Titles.score("Game (USA) (Disc 2).chd", "Game (USA) (Disc 2)")!! > Titles.score("Game (Disc 2).chd", "Game (Japan) (Disc 2)")!!)
    }

    @Test fun extensions() {
        assertTrue(Titles.compatible("chd", setOf("cue", "bin")))
        assertTrue(Titles.compatible("smc", setOf("sfc")))
        assertTrue(Titles.compatible("zip", setOf("nes")))
        assertFalse(Titles.compatible("gba", setOf("sfc")))
    }

    @Test fun accentsDontMatter() {
        org.junit.Assert.assertEquals(Titles.title("Pokemon - Heart & Soul.gba"), Titles.title("Pok\u00e9mon - Heart & Soul.gba"))
    }
}
