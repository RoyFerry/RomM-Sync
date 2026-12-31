package app.rommsync.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Platforms with save folders of their own beside the shared ones. */
class SaveRootsTest {
    @get:Rule val tmp = TemporaryFolder()
    private fun dir(p: String) = File(tmp.root, p).apply { mkdirs() }
    private fun game(folder: String) = RemoteGame(folder = folder, name = "Aladdin.zip", path = "/$folder/Aladdin.zip", romId = folder.hashCode())

    @Test fun aPickedCoreFolderStaysThatCores() {
        val saves = dir("RetroArch/saves"); val mgba = dir("RetroArch/saves/mGBA"); dir("RetroArch/saves/gpSP")
        val r = SaveRoots(listOf(saves), mapOf("gba" to listOf(mgba)))
        assertEquals("mGBA", r.core(mgba))
        assertNull(r.core(saves))
        assertEquals(mgba, r.target("gba", "mGBA"))
        assertNull("another core's save doesn't go in it", r.target("gba", "gpSP"))
        assertEquals(File(saves, "gpSP"), r.target("gbc", "gpSP"))
        assertNull("nor one of no known core, which would go back up as mGBA's", r.target("gba", null))
        val top = File(mgba, "Game.srm"); val deeper = File(dir("RetroArch/saves/mGBA/backup"), "Game.srm")
        assertEquals("what's in a core's folder further down isn't a save", listOf(top), r.kept(listOf(top, top, deeper)))
        assertEquals(setOf("mGBA", "gpSP"), r.cores().toSet())
    }

    @Test fun aPlatformsFolderElsewhereIsNoCores() {
        val gba = dir("Emulation/saves/gba")
        val r = SaveRoots(emptyList(), mapOf("gba" to listOf(gba)))
        assertNull(r.core(gba))
        assertEquals(gba, r.target("gba", null))
        assertEquals(gba, r.target("gba", "mGBA"))
    }

    @Test fun aFolderOfItsOwnSettlesWhoseSaveItIs() {
        val saves = dir("RetroArch/saves"); val snes = dir("SNES")
        val games = listOf(game("snes"), game("genesis"))
        val own = SaveRoots(listOf(saves), mapOf("snes" to listOf(snes)))
        assertEquals(listOf(games[0]), own.candidates(File(snes, "Aladdin.srm"), games))
        assertEquals("one left in the shared folder could still be either's", games, own.candidates(File(saves, "Aladdin.srm"), games))
        assertFalse(own.takes(games[0], File(saves, "Aladdin.srm")))
        assertTrue(own.takes(games[1], File(saves, "Aladdin.srm")))
    }

    @Test fun offAndMissingFoldersDontFallBackToTheSharedOnes() {
        val saves = dir("RetroArch/saves")
        val r = SaveRoots(listOf(saves), mapOf("genesis" to emptyList(), "gba" to listOf(File(tmp.root, "gone"))))
        assertTrue("its regional twin too", r.off("megadrive"))
        assertNull(r.target("megadrive", null))
        assertFalse(r.off("gba"))
        assertNull(r.target("gba", null))
        assertEquals(saves, r.target("snes", null))
    }

    @Test fun anOldConflictIsOnlySettledWhereItsPlatformStillIs() {
        val saves = dir("RetroArch/saves"); val f = File(saves, "Aladdin.srm")
        val gone = File(tmp.root, "gone")
        val g = game("snes")
        val report = RemoteReport(0, emptyList(), listOf(g), emptyList())
        assertTrue(SaveRoots(listOf(saves)).stillUsed(f, g.romId!!, null))
        val moved = SaveRoots(listOf(saves), mapOf("snes" to listOf(gone)))
        assertFalse(moved.stillUsed(f, g.romId!!, null))
        assertFalse(moved.stillUsed(f, g.romId!!, report))
        assertFalse("not into a folder that's missing", moved.stillUsed(File(gone, "Aladdin.srm"), g.romId!!, report))
        assertEquals(mapOf(g.romId to gone), moved.away(report))
    }
}
