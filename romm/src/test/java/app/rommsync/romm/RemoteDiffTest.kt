package app.rommsync.romm

import app.rommsync.roms.RomHashes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class RemoteDiffTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(name: String, size: Int = 10) = LocalGame(File(tmp.root, name).apply { writeBytes(ByteArray(size)) }, false, size.toLong())
    private fun dir(name: String) = LocalGame(File(tmp.root, name).apply { mkdirs() }, true, 0)
    private fun rom(id: Int, name: String, size: Long = 10, sha1: String? = null, crc: String? = null, files: List<RommRomFile> = emptyList()) =
        RommRom(id, 1, name, size = size, sha1 = sha1, crc = crc, files = files)

    @Test fun namesPairIgnoringCaseAndFoldersPairWithTheirZip() {
        val d = RemoteDiff.diff(
            listOf(file("Star Pilot (USA).sfc"), dir("Disc Game (USA)")),
            listOf(rom(1, "star pilot (usa).SFC"), rom(2, "Disc Game (USA).zip"), rom(3, "Other.sfc")),
            hashOf = { null },
        )
        assertEquals(listOf(1 to PairedBy.NAME, 2 to PairedBy.NAME), d.both.map { it.rom.id to it.by })
        assertEquals(listOf(3), d.remoteOnly.map { it.id })
        assertEquals(emptyList<LocalGame>(), d.deviceOnly)
    }

    @Test fun renamedFilesPairByContents() {
        val hashed = ArrayList<String>()
        val d = RemoteDiff.diff(
            listOf(file("renamed.sfc", 10), file("crc only.gb", 20), file("odd size.gba", 99)),
            listOf(rom(1, "Real Name.sfc", 10, sha1 = "ABC"), rom(2, "Real.gb", 20, crc = "0000beef")),
            hashOf = { f ->
                hashed += f.name
                when (f.name) {
                    "renamed.sfc" -> RomHashes(10, 1, "abc")
                    else -> RomHashes(20, 0xbeef, "nope")
                }
            },
        )
        assertEquals(listOf("renamed.sfc" to 1, "crc only.gb" to 2), d.both.map { it.local.name to it.rom.id })
        assertEquals("a file no ROM's size fits isn't hashed", listOf("renamed.sfc", "crc only.gb"), hashed)
        assertEquals(listOf("odd size.gba"), d.deviceOnly.map { it.name })
    }

    @Test fun zipsPairByTheirEntriesCrcs() {
        val d = RemoteDiff.diff(
            listOf(file("mine.zip", 5)),
            listOf(rom(1, "Theirs.zip", 7, files = listOf(RommRomFile(1, "a.bin", crc = "0000000a"), RommRomFile(2, "b.bin", crc = "0000000b")))),
            hashOf = { null }, archiveCrcs = { setOf(0xaL, 0xbL, 0xcL) },
        )
        assertEquals(PairedBy.HASH, d.both.single().by)
    }

    @Test fun foldersPairByARememberedHashInside() {
        val g = dir("My Disc")
        File(g.file, "track.bin").writeBytes(ByteArray(3))
        val d = RemoteDiff.diff(
            listOf(g),
            listOf(rom(1, "Disc (USA)", files = listOf(RommRomFile(1, "Disc (USA).bin", sha1 = "f00d")))),
            hashOf = { null }, knownHash = { RomHashes(3, 0, "F00D") },
        )
        assertEquals(PairedBy.HASH, d.both.single().by)
    }

    @Test fun titlesPairOnlyWhenUnambiguousAndDiscsAgree() {
        val d = RemoteDiff.diff(
            listOf(file("Skies (USA) (Disc 1).chd"), file("Skies (USA) (Disc 2).chd"), file("Racer (Europe).chd"), file("Puzzle (USA) (Disc 1).chd")),
            listOf(rom(1, "Racer (USA).zip"), rom(2, "Skies (USA).zip"), rom(3, "Puzzle (USA) (Disc 2).cue")),
            hashOf = { null },
        )
        assertEquals("two local discs share the title, so neither pairs", listOf("Racer (Europe).chd" to 1), d.both.map { it.local.name to it.rom.id })
        assertEquals(PairedBy.TITLE, d.both.single().by)
        assertEquals(listOf(2, 3), d.remoteOnly.map { it.id })
    }

    @Test fun aGameRommConvertedPairsWithTheOriginalHere() {
        fun pairs(local: List<String>, remote: List<String>) =
            RemoteDiff.diff(local.map { file(it) }, remote.mapIndexed { i, n -> rom(i, n, size = 5) }, hashOf = { null }).both.map { it.local.name to it.rom.fsName }
        // The title alone wouldn't tell these apart.
        val discs = listOf("Skies (USA) (Disc 1)", "Skies (USA) (Disc 2)", "Skies (Europe)")
        assertEquals(discs.map { "$it.iso" to "$it.rvz" }, pairs(discs.map { "$it.iso" }, discs.map { "$it.rvz" }))
        assertEquals(listOf("A.nkit.iso" to "A.rvz", "B.3ds" to "B.zcci", "C [0100].nsp" to "C [0100].nsz"), pairs(listOf("A.nkit.iso", "B.3ds", "C [0100].nsp"), listOf("A.rvz", "B.zcci", "C [0100].nsz")))
        // Either could be it, or it's no dump of the same kind.
        assertEquals(emptyList<Any>(), pairs(listOf("Two (USA).iso", "Two (USA).chd"), listOf("Two (USA).cso")))
        assertEquals("RomM makes no NSZ of an XCI", listOf("C.nsp" to "C.nsz"), pairs(listOf("C.xci", "C.nsp"), listOf("C.nsz")))
        assertEquals("the tracks would be left over", emptyList<Any>(), pairs(listOf("D (USA).cue", "D (USA) (Track 1).bin"), listOf("D (USA).chd")))
        assertEquals("by title", listOf("E (U).3ds" to "E (USA).zcci"), pairs(listOf("E (U).3ds"), listOf("E (USA).zcci")))
        assertEquals("the very same name goes first", listOf("Two (USA).chd" to "Two (USA).chd"), pairs(listOf("Two (USA).chd"), listOf("Two (USA).cso", "Two (USA).chd")))
    }

    @Test fun formatsAreConvertedAsRommDoes() {
        assertEquals("G.rvz", RomFormats.converted("ngc", "rvz", "G.nkit.iso"))
        assertEquals("G.zcci", RomFormats.converted("3ds", "z3ds", "G.3ds"))
        assertEquals("G.chd", RomFormats.converted("psx", "chd", "G.CUE"))
        for ((slug, to, name) in listOf(Triple("psx", "chd", "G.bin"), Triple("ngc", "rvz", "G.rvz"), Triple("ngc", "iso", "G.rvz"), Triple("switch", "nsz", "G.xci"), Triple("wii", "chd", "G.iso"), Triple("psx", "chd", "G.zip")))
            assertNull("$slug $to $name", RomFormats.converted(slug, to, name))
    }

    @Test fun aPatchedGameIsntItsOriginal() {
        fun pairs(local: List<String>, remote: List<String>) =
            RemoteDiff.diff(local.map { file(it) }, remote.mapIndexed { i, n -> rom(i, n) }, hashOf = { null }).both.map { it.local.name to it.rom.fsName }
        assertEquals(emptyList<Any>(), pairs(listOf("Quest (USA) (patched-Hack).gba"), listOf("Quest (USA).gba")))
        assertEquals(emptyList<Any>(), pairs(listOf("Quest (USA).gba"), listOf("Quest (USA) (patched-Hack).gba")))
        assertEquals("the original still pairs beside it", listOf("Quest.gba" to "Quest (USA).gba"), pairs(listOf("Quest.gba", "Quest (USA) (patched-Hack).gba"), listOf("Quest (USA).gba")))
        assertEquals(1, pairs(listOf("Quest (USA) (patched-Hack).gba"), listOf("Quest (USA) (patched-Hack).zip")).size)
    }

    @Test fun dlcIsntTakenForItsGameByTitle() {
        fun pairs(vararg local: String) = RemoteDiff.diff(local.map { file(it) }, listOf(rom(1, "Kart.nsp")), hashOf = { null }).both.map { it.local.name }
        val dlc = "Kart [DLC][0100152000023001].nsp"
        assertEquals(emptyList<String>(), pairs(dlc))
        assertEquals("nor does it keep the game from pairing", listOf("Kart [0100152000022000].xci"), pairs("Kart [0100152000022000].xci", dlc))
        assertEquals("told by its tags", listOf("Kart (USA).xci"), pairs("Kart (USA).xci", "Kart [Update 3.0.1].nsp"))
        assertEquals("by itself it may be the whole game", listOf("Kart (Update 1).zip"), pairs("Kart (Update 1).zip"))
    }

    @Test fun romFolderPathsComeFromTheRomsOwnName() {
        val r = RommRom(1, 1, "Disc (USA)", fsPath = "/romm/library/roms/psx", multipleFiles = true)
        assertEquals("Disc (USA).cue", r.relPath(RommRomFile(1, "Disc (USA).cue", fullPath = "romm/library/roms/psx/Disc (USA)/Disc (USA).cue")))
        assertEquals("sub/t.bin", r.relPath(RommRomFile(2, "t.bin", fullPath = "/elsewhere/Disc (USA)/sub/t.bin")))
        val single = RommRom(2, 1, "Tetris.gb", fsPath = "", files = listOf(RommRomFile(3, "Tetris.gb", fullPath = "Tetris.gb")))
        assertEquals("", single.relPath(single.files[0]))
        assertEquals(false, single.isFolder)
    }

    @Test fun platformMapping() {
        fun p(slug: String, fs: String = slug, name: String = "") = RommPlatform(1, slug, fs, name)
        assertEquals("genesis", RommPlatforms.folderFor(p("genesis-slash-megadrive"), emptyMap(), emptySet()))
        assertEquals("dreamcast", RommPlatforms.folderFor(p("dc"), emptyMap(), emptySet()))
        assertEquals("gba", RommPlatforms.folderFor(p("gba"), emptyMap(), emptySet()))
        assertEquals("an fs_slug the user renamed matches its ES-DE name", "psx", RommPlatforms.folderFor(p("ps", "psx"), emptyMap(), emptySet()))
        assertEquals("a folder the Library has", "Homebrew", RommPlatforms.folderFor(p("homebrew"), emptyMap(), setOf("Homebrew")))
        assertNull(RommPlatforms.folderFor(p("mystery"), emptyMap(), emptySet()))
        assertNull("left out by the user", RommPlatforms.folderFor(p("gba"), mapOf("gba" to ""), emptySet()))
        assertEquals("gbahacks", RommPlatforms.folderFor(p("gba"), mapOf("gba" to "gbahacks"), emptySet()))
        assertEquals("the Library's own spelling", "Switch", RommPlatforms.folderFor(p("switch"), emptyMap(), setOf("Switch")))
        assertEquals("an ES-DE fs_slug still pairs with the folder the Library has", "tg16",
            RommPlatforms.folderFor(p("turbografx-16-slash-pc-engine", "pcengine"), emptyMap(), setOf("tg16")))
        assertEquals("pcengine", RommPlatforms.folderFor(p("turbografx-16-slash-pc-engine", "pcengine"), emptyMap(), setOf("pcengine")))
        assertEquals("genesis", RommPlatforms.folderFor(p("megadrive"), emptyMap(), emptySet()))
        assertEquals("megadrive", RommPlatforms.folderFor(p("megadrive"), emptyMap(), setOf("megadrive")))
        assertEquals(false, RommPlatforms.validFolder("../x"))
        assertEquals(false, RommPlatforms.validFolder("a/b"))
    }

    @Test fun addressesAreNormalised() {
        assertEquals("http://romm.local:8080/", RommClient.normalize(" romm.local:8080 "))
        assertEquals("https://x.example/romm/", RommClient.normalize("https://x.example/romm"))
        assertEquals(3 to 4L, RommClient.chunkLayout(10, 4))
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { RommClient.normalize("file:///etc") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { RommClient.normalize("http://u:p@host") }
    }

    private fun promoted(id: Int, name: String, vararg extras: String): RommRom {
        val folder = name.substringBeforeLast('.')
        val files = (listOf(name) + extras).mapIndexed { i, f -> RommRomFile(id * 10 + i, f.substringAfterLast('/'), "roms/switch/$folder/$f", 100L + i) }
        return RommRom(id, 1, folder, size = files.sumOf { it.size }, multipleFiles = false, nestedSingleFile = true, files = files)
    }

    @Test fun aGameWithDlcInItsFolderIsItsOwnFile() {
        val r = promoted(1, "Kart [0100152000022000][v0].nsp", "update/Kart [0100152000022800].nsp", "dlc/pack/Kart DLC.nsp")
        assertEquals("Kart [0100152000022000][v0].nsp", r.gameFile?.fileName)
        assertEquals(100L, r.gameAlone().size)
        assertEquals(false, r.gameAlone().isFolder)
        assertEquals("", r.gameAlone().let { it.relPath(it.files.single()) })
        // Its extras gone again, the folder RomM made is still the one file.
        assertEquals("Kart.nsp", promoted(2, "Kart.nsp").gameFile?.fileName)
        // Games that are folders in their own right stay whole.
        assertEquals(null, promoted(3, "Game.cue", "data/track.bin").gameFile)
        assertEquals(null, promoted(4, "Game.cue", "../Game/Game.bin").copy(files = listOf(RommRomFile(1, "a.cue", "roms/psx/Game/a.cue"), RommRomFile(2, "a.bin", "roms/psx/Game/a.bin"), RommRomFile(3, "u.bin", "roms/psx/Game/update/u.bin"))).gameFile)
        assertEquals(null, RommRom(5, 1, "Game.gba", files = listOf(RommRomFile(1, "Game.gba", "roms/gba/Game.gba"))).gameFile)
    }

    @Test fun updatesAndDlcRightBesideAGameAreToldByName() {
        val base = "Kart [0100152000022000][v0].nsp"
        val r = promoted(1, base, "Kart [0100152000022800][v1507328][US][Up v4.0.1].nsp", "Kart [Wave 1-6 DLC Unlocker][010015200002300x][USA].nsp")
        assertEquals(base, r.gameFile?.fileName)
        assertEquals(listOf("update", "dlc"), r.beside.map { it.first })
        assertEquals(PairedBy.NAME, RemoteDiff.diff(listOf(LocalGame(java.io.File("/r/switch/$base"), false, 100)), listOf(r), { null }).both.single().by)
        // Two games stay a folder, their update still told. One that is all there is, is the game.
        promoted(2, "A.nsp", "B.nsp", "A [Update 1.1].nsp").let { assertNull(it.gameFile); assertEquals(1, it.beside.size) }
        assertEquals(emptyList<Any>(), promoted(3, "A [Update 1.1].nsp", "dlc/x.nsp").beside)
        fun told(n: String) = RommRom.extraByName(n)
        assertEquals("dlc", told("X [0100152000023001].nsp"))
        assertEquals("update", told("X [0004000E00055D00].cia"))
        // Switch 2's ids start with 04. A game with its DLC built in has the game's own.
        assertEquals("dlc", told("Pokopia [0400A3A01EE4D001].nsp"))
        assertEquals("update", told("Pokopia [0400A3A01EE4C800].nsp"))
        assertNull(told("Pokopia [0400A3A01EE4C000][v0][v3.0.0][DLC].nup"))
        assertEquals("dlc", told("X [0004008C00055D00].cia"))
        assertEquals("update", told("Game (En+Fr+De) [Update 1.0.2].nsp"))
        assertEquals("dlc", told("Smash [DLC - Fighters Pass 1 + 2].nsp"))
        assertEquals("update", told("Game [2024011512345678] [Update 1.1].nsp"))
        // An update RomM has lost doesn't mean it lost the game.
        assertEquals(true, r.copy(files = r.files.map { if (it.id == 11) it.copy(missing = true) else it }).hasGame)
        assertEquals(false, r.copy(files = r.files.map { if (it.id == 10) it.copy(missing = true) else it }).hasGame)
        for (n in listOf("X [v1.2+3DLC].nsp", base, "X [0004000000055D00] (DLC).cia", "Update.pkg", "DLC Quest.nsp", "X [Base+Update+DLC].nsp", "X (incl. DLC).nsp", "X [12 DLCs].xci", "X (USA) (Disc 2).chd")) assertNull(n, told(n))
    }

    @Test fun aModsFolderNamedLikeTheGameIsStillTheMods() {
        val r = promoted(1, "Celeste.nsp", "mod/Celeste/main.bin").copy(fsPath = "roms/switch")
        assertEquals("mod/Celeste/main.bin", r.relPath(r.files[1]))
        assertEquals("Celeste.nsp", r.gameFile?.fileName)
    }

    @Test fun onlyUpdatesLeftIsNotHavingTheGame() {
        val r = promoted(1, "Kart.nsp", "update/v1.nsp")
        assertEquals(true, r.hasGame)
        assertEquals(false, r.copy(files = r.files.drop(1)).hasGame)
        assertEquals(false, r.copy(files = listOf(r.files[0].copy(missing = true), r.files[1])).hasGame)
        assertEquals(true, r.copy(files = listOf(r.files[0], r.files[1].copy(missing = true))).hasGame)
        assertEquals(true, r.copy(files = emptyList()).hasGame)
        assertEquals(false, r.copy(missingFromFs = true).hasGame)
    }

    @Test fun aGameRommMovedIntoAFolderStillPairsByName() {
        val r = promoted(1, "Kart [0100152000022000][v0].nsp", "update/Up.nsp")
        val file = LocalGame(java.io.File("/r/switch/Kart [0100152000022000][v0].nsp"), false, 100)
        val d = RemoteDiff.diff(listOf(file), listOf(r), { null })
        assertEquals(PairedBy.NAME, d.both.single().by)
        assertEquals(r, d.both.single().rom)
        // A folder here just like RomM's pairs too.
        val dir = LocalGame(java.io.File("/r/switch/Kart [0100152000022000][v0]"), true, 101)
        assertEquals(PairedBy.NAME, RemoteDiff.diff(listOf(dir), listOf(r), { null }).both.single().by)
        // Only one of them takes it.
        assertEquals(1, RemoteDiff.diff(listOf(file, dir), listOf(r), { null }).both.size)
    }

    @Test fun ofSeveralRomsWithTheSameContentsEachPairsOnceInRommsOrder() {
        val d = RemoteDiff.diff(
            listOf(file("b.sfc"), file("a.sfc"), file("c.sfc"), file("two.zip", 7), file("half.zip", 8)),
            listOf(rom(5, "Five.sfc", sha1 = "AB"), rom(3, "Three.sfc", files = listOf(RommRomFile(1, "x", size = 10, sha1 = "ab"))), rom(1, "One.sfc", crc = "1"),
                rom(7, "Seven.zip", 70, files = listOf(RommRomFile(2, "p", crc = "a"), RommRomFile(3, "q", crc = null))), rom(8, "Eight.zip", 70, crc = "b")),
            hashOf = { if (it.name == "c.sfc") RomHashes(10, 1, "zz") else RomHashes(10, 9, "ab") },
            archiveCrcs = { if (it.name == "two.zip") setOf(0xbL, 0xcL) else if (it.name == "half.zip") setOf(0xaL) else emptySet() },
        )
        assertEquals(listOf("b.sfc" to 5, "a.sfc" to 3, "c.sfc" to 1, "two.zip" to 8), d.both.map { it.local.name to it.rom.id })
        assertEquals(listOf("half.zip"), d.deviceOnly.map { it.name })
    }
}
