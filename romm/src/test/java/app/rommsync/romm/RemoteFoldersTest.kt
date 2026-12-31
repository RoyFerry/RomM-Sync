package app.rommsync.romm

import org.junit.Assert.assertEquals
import org.junit.Test

class RemoteFoldersTest {
    @Test fun aGameWithOnlyARecompHereIsCountedOnBothSides() {
        val report = RemoteReport(
            0, listOf(RemotePlatform(1, "switch", "Switch", 3, folder = "switch", both = 1, deviceOnly = 1, remoteOnly = 2)),
            listOf(
                RemoteGame("switch", 1, "Kart", romId = 10), RemoteGame("switch", 1, "Sword", romId = 11),
                RemoteGame("switch", 1, "Zelda", path = "/r/switch/Zelda.nsp", romId = 12), RemoteGame("switch", 1, "Hack", path = "/r/switch/Hack.nsp"),
            ), emptyList(),
        )
        // One with its file here stays as it is.
        val got = report.withRecomps(mapOf(10 to "/r/switch/Recomps/Kart.nup", 12 to "/r/switch/Recomps/Zelda.nup"))
        assertEquals(listOf("/r/switch/Recomps/Kart.nup", null, "/r/switch/Zelda.nsp", "/r/switch/Hack.nsp"), got.games.map { it.here })
        assertEquals(null, got.games[2].recomp)
        assertEquals(listOf(2, 1, 1), got.platforms.single().let { listOf(it.both, it.deviceOnly, it.remoteOnly) })
        assertEquals(report, report.withRecomps(emptyMap()))
    }

    @Test fun looseFilesGoWithTheirGameAndArentCounted() {
        val report = RemoteReport(
            0, listOf(RemotePlatform(1, "switch", "Switch", 1, folder = "switch", both = 1, deviceOnly = 2)),
            listOf(
                RemoteGame("switch", 1, "Kart", path = "/r/switch/Kart.nsp", romId = 10), RemoteGame("switch", 1, "Kart DLC", path = "/r/switch/Kart DLC.nsp"),
                RemoteGame("switch", 1, "Hack", path = "/r/switch/Hack.nsp"), RemoteGame("odd", null, "A", path = "/r/odd/A.nsp"), RemoteGame("odd", null, "A up", path = "/r/odd/A up.nsp"),
            ), listOf(UnpairedFolder("odd", 2)),
        )
        val got = report.withLoose(mapOf("/r/switch/Kart DLC.nsp" to "r10", "/r/odd/A up.nsp" to "d/r/odd/A.nsp", "/r/switch/Hack.nsp" to "r99"))
        assertEquals(listOf("Kart", "Hack", "A"), got.games.map { it.name })
        assertEquals(listOf(listOf("/r/switch/Kart DLC.nsp"), emptyList(), listOf("/r/odd/A up.nsp")), got.games.map { it.loose })
        assertEquals(1 to 1, got.platforms.single().let { it.both to it.deviceOnly })
        assertEquals(1, got.unpairedFolders.single().games)
        assertEquals(report, report.withLoose(emptyMap()))
    }

    @Test fun gamesGoToTheirFolderAndUnpairedPlatformsStandAlone() {
        val report = RemoteReport(
            at = 0,
            platforms = listOf(
                RemotePlatform(1, "snes", "Super Nintendo", 3, folder = "snes"),
                RemotePlatform(2, "sfc", "Super Famicom", 1, folder = "snes"),
                RemotePlatform(3, "3do", "3DO", 1),
                RemotePlatform(4, "gba", "Game Boy Advance", 1, folder = "gba"),
            ),
            games = listOf(
                RemoteGame("snes", 1, "Zelda", path = "/r/snes/Zelda.sfc", romId = 10),
                RemoteGame("snes", 2, "Mother 2", romId = 11, remoteName = "Mother 2"),
                RemoteGame("snes", null, "Hack", path = "/r/snes/Hack.sfc"),
                RemoteGame("3do", 3, "Gex", romId = 12),
                RemoteGame("gba", 4, "Wario", path = "/r/gba/Wario.gba", romId = 13),
            ),
            unpairedFolders = emptyList(),
        )
        val fs = RemoteFolder.of(report)
        assertEquals(listOf("gba", "snes", "!3do"), fs.map { it.key })
        val snes = fs[1]
        assertEquals(listOf("Super Nintendo", "Super Famicom"), snes.platforms.map { it.name })
        assertEquals(listOf("Mother 2"), snes.remoteOnly.map { it.name })
        assertEquals(listOf("Hack"), snes.deviceOnly.map { it.name })
        assertEquals(listOf("Zelda"), snes.both.map { it.name })
        assertEquals(listOf("Gex"), fs[2].remoteOnly.map { it.name })
        assertEquals(listOf(false, true, true), fs.map { it.different })
    }
}
