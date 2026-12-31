package app.rommsync.romm

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class PlatformFolderTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(dir: File, path: String) = File(dir, path).apply { parentFile.mkdirs(); writeText("x") }
    private fun names(dir: File) = PlatformFolder.games(dir).map { it.name }.sorted()

    @Test fun gamesInAHiddenRomsFolderCount() {
        val d = tmp.newFolder("switch")
        file(d, ".ROMs/Mario Kart 8 Deluxe [0100152000022000][v0].nsp")
        file(d, ".ROMs/Pokemon Sword [0100ABF008968000][USA][v0].nsp")
        file(d, ".nomedia")
        file(d, ".hidden/Other.nsp")
        assertEquals(listOf("Mario Kart 8 Deluxe [0100152000022000][v0].nsp", "Pokemon Sword [0100ABF008968000][USA][v0].nsp"), names(d))
    }

    @Test fun updatesDlcModsFirmwareAndRecompsAreNotGames() {
        val d = tmp.newFolder("switch")
        for (f in listOf("DLC/a.nsp", "Updates/b.nsp", "Mods/c.zip", "Firmware/d.nca", "Recomps/0100152000022000/Mario Kart 8 Deluxe.nup")) file(d, f)
        assertEquals(emptyList<String>(), names(d))
    }

    @Test fun gamesAreWhereTheOthersAre() {
        val d = tmp.newFolder("switch")
        assertEquals(d, PlatformFolder.gamesDir(d))
        file(d, "Updates/a.nsp")
        file(d, ".ROMs/Kart.nsp")
        assertEquals(File(d, ".ROMs"), PlatformFolder.gamesDir(d))
        file(d, "Loose.nsp")
        assertEquals(d, PlatformFolder.gamesDir(d))
        assertEquals(File(d, "none"), PlatformFolder.gamesDir(File(d, "none")))
    }

    @Test fun aFolderWithOnlyAGamesUpdatesIsNotAGame() {
        val d = tmp.newFolder("switch")
        file(d, "Kart.nsp")
        file(d, "Kart/update/Kart v1.nsp")
        file(d, "Kart/dlc/pack/a.nsp")
        file(d, "Kart/.nomedia")
        file(d, "Whole/Whole.nsp")
        file(d, "Whole/update/Whole v1.nsp")
        assertEquals(listOf("Kart.nsp", "Whole"), names(d))
    }

    @Test fun aRecompilersWorkFolderAndTheTitleItUnpackedAreNotGames() {
        val d = tmp.newFolder("switch2")
        file(d, "Pokemon Pokopia (Game + v2.0.1).nup")
        file(d, "0400A3A01EE4C000-work/cache.bin")
        file(d, "Pokemon Pokopia [0400A3A01EE4C000]/base/exefs/main")
        file(d, "save-backups/1.bin")
        assertEquals(listOf("Pokemon Pokopia (Game + v2.0.1).nup"), names(d))
    }

    @Test fun aFolderGameWithATitleIdIsStillAGameWithoutAWorkFolder() {
        val d = tmp.newFolder("switch")
        file(d, "Some Game [0100AAAA00000000]/game.nsp")
        assertEquals(listOf("Some Game [0100AAAA00000000]"), names(d))
    }
}
