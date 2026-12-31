package app.rommsync.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FolderSavesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(path: String, text: String = "x") = File(tmp.root, path).apply { parentFile.mkdirs(); writeText(text) }
    private fun dir(path: String) = File(tmp.root, path).apply { mkdirs() }
    private val data = "Android/data"

    @Test fun findsEachAppsSaveFolders() {
        file("$data/dev.nxnative.android.peanuts/files/saves/0100152000022000/userdata.dat")
        file("$data/dev.nxnative.android.peanuts/files/saves/0100152000022000_device/rp.dat")
        file("$data/dev.nxnative.android.peanuts/files/saves/0100152000022000.lock")
        dir("$data/dev.nxnative.android.peanuts/files/saves/0100152000022000.work")
        file("$data/dev.eden.eden_emulator.nightly/files/nand/user/save/0000000000000000/27962C9B5263E0FF19C173FF3E0F9E00/0100152000022000/userdata.dat")
        dir("$data/dev.eden.eden_emulator.nightly/files/nand/user/save/0000000000000000/00000000000000000000000000000000/0100152000022000")
        file("$data/xendroid.compose/files/compose/content/E0300000692A020E/454107D9/00000001/ROY/ROY")
        file("$data/xendroid.compose/files/compose/content/E0300000692A020E/454107D9/Headers/00000001/ROY.header")
        file("$data/xendroid.compose/files/compose/content/E0300000692A020E/FFFE07D1/00010000/profile")
        file("$data/com.armsx3/files/config/dev_hdd0/home/00000001/savedata/BCUS98111-AUTOSAVE/PARAM.SFO")
        file("$data/com.armsx3/files/config/dev_hdd0/home/00000001/savedata/BCUS98111-USERDATA/PARAM.SFO")
        val found = FolderSaves.find(AppFolders(mapOf("Peanuts" to "dev.nxnative.android.peanuts", "Eden" to "dev.eden.eden_emulator.nightly", "Xendroid" to "xendroid.compose", "ARMSX3" to "com.armsx3")
            .mapValues { File(tmp.root, "$data/${it.value}/files").path })).map { "${it.app} ${it.format.name} ${it.id} ${it.slot} ${it.fileName}" }.toSet()
        assertEquals(
            setOf(
                "Peanuts SWITCH 0100152000022000 autosave 0100152000022000.zip",
                "Peanuts SWITCH 0100152000022000 device 0100152000022000_device.zip",
                "Eden SWITCH 0100152000022000 autosave 0100152000022000.zip",
                "Eden SWITCH 0100152000022000 device 0100152000022000_device.zip",
                "Xendroid XBOX360 454107D9 autosave 454107D9.zip",
                "ARMSX3 PS3 BCUS98111 BCUS98111-AUTOSAVE BCUS98111-AUTOSAVE.zip",
                "ARMSX3 PS3 BCUS98111 BCUS98111-USERDATA BCUS98111-USERDATA.zip",
            ),
            found,
        )
    }

    @Test fun aFoldersHashIsThatOfItsZip() {
        val d = dir("save")
        file("save/G00/CMNDAT.BIN", "common")
        file("save/S00/SYDAT.BIN", "system")
        val zip = FolderSaves.zip(d, File(tmp.root, "out/save.zip"))
        assertEquals(SaveSync.contentHash(zip), FolderSaves.hash(d))
        assertNull("an empty folder has no save", FolderSaves.hash(dir("empty")))
    }

    @Test fun replacingAFolderWritesTheZipsFilesAndRemovesTheRest() {
        val src = dir("src")
        file("src/a/one.bin", "new one")
        file("src/two.bin", "two")
        val zip = FolderSaves.zip(src, File(tmp.root, "src.zip"))
        val dest = dir("dest")
        file("dest/a/one.bin", "old one")
        file("dest/stale/gone.bin", "stale")
        FolderSaves.replaceFrom(zip, dest)
        assertEquals("new one", File(dest, "a/one.bin").readText())
        assertEquals("two", File(dest, "two.bin").readText())
        assertFalse(File(dest, "stale").exists())
        assertEquals(FolderSaves.hash(src), FolderSaves.hash(dest))
    }

    @Test fun aZipReachingOutOfTheFolderChangesNothing() {
        val zip = File(tmp.root, "bad.zip")
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("fine.bin")); z.write(1); z.closeEntry()
            z.putNextEntry(ZipEntry("../escape.bin")); z.write(2); z.closeEntry()
        }
        val dest = dir("dest")
        file("dest/keep.bin", "kept")
        val thrown = runCatching { FolderSaves.replaceFrom(zip, dest) }.exceptionOrNull()
        assertTrue(thrown is IOException)
        assertFalse(File(tmp.root, "escape.bin").exists())
        assertEquals("kept", File(dest, "keep.bin").readText())
        assertFalse(File(dest, "fine.bin").exists())
    }

    @Test fun aZipThatUnpacksToTooMuchChangesNothing() {
        val zip = File(tmp.root, "bomb.zip")
        ZipOutputStream(zip.outputStream()).use { z -> for (n in 1..3) { z.putNextEntry(ZipEntry("$n.bin")); z.write(ByteArray(100_000)); z.closeEntry() } }
        val dest = dir("dest")
        file("dest/keep.bin", "kept")
        assertTrue(runCatching { FolderSaves.replaceFrom(zip, dest, maxBytes = 250_000) }.exceptionOrNull() is IOException)
        assertTrue(runCatching { FolderSaves.replaceFrom(zip, dest, maxFiles = 2) }.exceptionOrNull() is IOException)
        assertEquals(listOf("keep.bin"), dest.list()!!.toList())
        FolderSaves.replaceFrom(zip, dest, maxBytes = 300_000, maxFiles = 3)
        assertEquals(3, dest.list()!!.size)
    }

    @Test fun updatesAndDlcLeadBackToTheBaseGame() {
        assertEquals("0100152000022000", FolderSaves.baseTitle("0100152000022800"))
        assertEquals("0100152000022000", FolderSaves.baseTitle("0100152000023001"))
        assertEquals("0100152000022000", FolderSaves.baseTitle("0100152000022000"))
    }

    @Test fun readsTheTitleIdOutOfAnXbox360Disc() {
        val iso = File(tmp.root, "game.iso")
        RandomAccessFile(iso, "rw").use { f ->
            fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
            fun be32(v: Long) = byteArrayOf((v shr 24).toByte(), (v shr 16).toByte(), (v shr 8).toByte(), v.toByte())
            f.seek(32 * 2048L); f.write("MICROSOFT*XBOX*MEDIA".toByteArray()); f.write(le32(33)); f.write(le32(2048))
            // Root table: one entry on the left of another, so the tree is walked.
            f.seek(33 * 2048L)
            f.write(byteArrayOf(5, 0, 0, 0)); f.write(le32(40)); f.write(le32(10)); f.write(byteArrayOf(0, 5)); f.write("media".toByteArray())
            f.seek(33 * 2048L + 20)
            f.write(byteArrayOf(0, 0, 0, 0)); f.write(le32(34)); f.write(le32(512)); f.write(byteArrayOf(0, 11)); f.write("default.xex".toByteArray())
            f.seek(34 * 2048L)
            f.write("XEX2".toByteArray()); f.write(ByteArray(16)); f.write(be32(1)); f.write(be32(0x00040006)); f.write(be32(0x100))
            f.seek(34 * 2048L + 0x100); f.write(ByteArray(12)); f.write(be32(0x454107D9))
        }
        assertEquals("454107D9", FolderSaves.xbox360Id(iso))
        assertEquals("4D5307E6", FolderSaves.xbox360Id(dir("4D5307E6")))
        assertNull(FolderSaves.xbox360Id(file("other.iso", "not a disc")))
    }

    @Test fun readsParamSfo() {
        val keys = "TITLE\u0000TITLE_ID\u0000".toByteArray()
        val v1 = "God of War III\u0000".toByteArray(); val v2 = "BCUS98111\u0000".toByteArray()
        fun le16(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte())
        fun le32(v: Int) = le16(v) + le16(v shr 16)
        val keyOff = 20 + 2 * 16; val dataOff = keyOff + keys.size
        val entries = le16(0) + le16(0x0204) + le32(v1.size) + le32(v1.size) + le32(0) +
            le16(6) + le16(0x0204) + le32(v2.size) + le32(v2.size) + le32(v1.size)
        val sfo = byteArrayOf(0, 'P'.code.toByte(), 'S'.code.toByte(), 'F'.code.toByte()) + le32(0x101) + le32(keyOff) + le32(dataOff) + le32(2) + entries + keys + v1 + v2
        val f = File(dir("game/PS3_GAME"), "PARAM.SFO").apply { writeBytes(sfo) }
        assertEquals(mapOf("TITLE" to "God of War III", "TITLE_ID" to "BCUS98111"), FolderSaves.sfo(f))
        assertEquals("BCUS98111", FolderSaves.ps3FolderSerial(File(tmp.root, "game")))
    }

    private fun report(vararg games: RemoteGame) = RemoteReport(
        0,
        listOf(RemotePlatform(8, "switch", "Nintendo Switch", 0, "switch"), RemotePlatform(9, "xbox360", "Xbox 360", 0, "xbox360"), RemotePlatform(10, "ps3", "PlayStation 3", 0, "ps3")),
        games.toList(), emptyList(),
    )

    private fun game(folder: String, name: String, romId: Int?, isDir: Boolean = false) =
        RemoteGame(folder, name = name, path = File(tmp.root, "ROMs/$folder/$name").apply { if (isDir) mkdirs() else { parentFile.mkdirs(); writeText("rom") } }.path, isDir = isDir, romId = romId)

    private fun save(format: SaveFormat, id: String, slot: String = FolderSaves.SLOT) = FolderSave(dir("saves/$id"), "App", format, id, slot)

    @Test fun switchSavesGoToTheBaseGameNotItsUpdates() {
        val base = game("switch", "Mario Kart 8 Deluxe [0100152000022000][v0].nsp", 76)
        val update = game("switch", "Mario Kart 8 Deluxe [0100152000022800][v1441792][Up v4.0.0].nsp", 77)
        val index = FolderSaves.Index(report(base, update), listOf(tmp.root))
        assertEquals(76, (index.match(save(SaveFormat.SWITCH, "0100152000022000")) as FolderSaves.Match.Game).game.romId)
        assertTrue(index.match(save(SaveFormat.SWITCH, "01001F5010DFA000")) is FolderSaves.Match.None)
    }

    @Test fun aRecompsFolderSaysWhoseSaveItIs() {
        // RomM's name has no id, and nothing was built from the recomp yet.
        val kart = RemoteGame("switch", 12, "Mario Kart 8 Deluxe", romId = 76, remoteName = "Mario Kart 8 Deluxe", recomp = file("ROMs/switch/Recomps/0100152000022000/Mario Kart 8 Deluxe.nup").path)
        fun of(g: RemoteGame) = FolderSaves.Index(report(g), listOf(tmp.root)).match(save(SaveFormat.SWITCH, "0100152000022000"))
        assertEquals(76, (of(kart) as FolderSaves.Match.Game).game.romId)
        assertTrue(of(kart.copy(recomp = null)) is FolderSaves.Match.None)
        // By itself, a readiness report names it: RomM's folder name has a dot that's no extension.
        file("$data/dev.nxnative.android.peanuts/files/readiness-010015100B514000.txt", "nxnative readiness report\nGame: Super Mario Bros. Wonder 010015100B514000 (start-up check)\n")
        val wonder = RemoteGame("switch", 12, "Super Mario Bros. Wonder", romId = 80, recomp = file("ROMs/switch/Recomps/Super Mario Bros. Wonder.nup").path)
        assertEquals(80, (FolderSaves.Index(report(wonder), listOf(tmp.root)).match(save(SaveFormat.SWITCH, "010015100B514000")) as FolderSaves.Match.Game).game.romId)
    }

    @Test fun aLooseRecompSaysWhoseSaveItIs() {
        val old = game("switch2", "Pokemon Pokopia (Game + v2.0.1).nup", 90)
        val new = file("ROMs/switch2/Pokémon Pokopia [0400A3A01EE4C000][v0][v3.0.0][DLC].nup").path
        fun of(g: RemoteGame) = FolderSaves.Index(report(g), listOf(tmp.root)).match(save(SaveFormat.SWITCH, "0400A3A01EE4C000"))
        assertTrue(of(old) is FolderSaves.Match.None)
        // DLC's id leads to its game's.
        assertEquals(90, (of(old.copy(loose = listOf("/r/Pokemon Pokopia [DLC][0400A3A01EE4D001].nsp"))) as FolderSaves.Match.Game).game.romId)
        assertEquals(90, (of(old.copy(loose = listOf(new))) as FolderSaves.Match.Game).game.romId)
    }

    @Test fun aSwitchGameNamedWithoutItsIdIsFoundByRecompilationsReport() {
        file("$data/dev.nxnative.android.peanuts/files/readiness-0100F43008C44000.txt", "nxnative readiness report\nGame: Pokémon Legends Z-A 0100F43008C44000 (start-up check)\n")
        val za = game("switch", "Pokemon Legends Z-A.nsp", 10)
        val nup = game("switch2", "Pokemon Pokopia (Game + v2.0.1).nup", 90)
        dir("ROMs/switch2/0400A3A01EE4C000-work")
        val r = report(za, nup).let { it.copy(platforms = it.platforms + RemotePlatform(13, "switch-2", "Nintendo Switch 2", 0, "switch2")) }
        val index = FolderSaves.Index(r, listOf(tmp.root))
        assertEquals(10, (index.match(save(SaveFormat.SWITCH, "0100F43008C44000")) as FolderSaves.Match.Game).game.romId)
        assertEquals(90, (index.match(save(SaveFormat.SWITCH, "0400A3A01EE4C000")) as FolderSaves.Match.Game).game.romId)
    }

    @Test fun ps3AndXbox360SavesFindTheirGames() {
        val gow = game("ps3", "God of War III [BCUS98111].iso", 30)
        val nfs = game("xbox360", "4D5307E6", 40, isDir = true)
        val notOnRomm = game("ps3", "Demon's Souls [BLUS30443].iso", null)
        val index = FolderSaves.Index(report(gow, nfs, notOnRomm), listOf(tmp.root))
        assertEquals(30, (index.match(save(SaveFormat.PS3, "BCUS98111", "BCUS98111-AUTOSAVE")) as FolderSaves.Match.Game).game.romId)
        assertEquals(40, (index.match(save(SaveFormat.XBOX360, "4D5307E6")) as FolderSaves.Match.Game).game.romId)
        assertTrue((index.match(save(SaveFormat.PS3, "BLUS30443")) as FolderSaves.Match.None).reason.contains("isn't on RomM"))
    }

    @Test fun aNewSlotGoesWhereTheAppWouldKeepIt() {
        val peanuts = FolderSave(dir("$data/p/files/saves/0100152000022000"), "Peanuts", SaveFormat.SWITCH, "0100152000022000", FolderSaves.SLOT)
        assertEquals(File(peanuts.dir.parentFile, "0100152000022000_device"), FolderSaves.sibling(peanuts, FolderSaves.DEVICE))
        val users = "$data/e/files/nand/user/save/0000000000000000"
        val eden = FolderSave(dir("$users/27962C9B5263E0FF19C173FF3E0F9E00/0100152000022000"), "Eden", SaveFormat.SWITCH, "0100152000022000", FolderSaves.SLOT)
        assertEquals(File(tmp.root, "$users/${"0".repeat(32)}/0100152000022000"), FolderSaves.sibling(eden, FolderSaves.DEVICE))
        val gow = FolderSave(dir("$data/a/savedata/BCUS98111-AUTOSAVE"), "ARMSX3", SaveFormat.PS3, "BCUS98111", "BCUS98111-AUTOSAVE")
        assertEquals(File(gow.dir.parentFile, "BCUS98111-SLOT2"), FolderSaves.sibling(gow, "BCUS98111-SLOT2"))
        assertNull("another game's slot isn't this game's", FolderSaves.sibling(gow, "BLUS30061-DATA"))
        assertNull(FolderSaves.sibling(gow, "BCUS98111/../../escape"))
    }

    @Test fun aWorkFolderNamesANupOnlyWhenItsTheOnlyOne() {
        val a = file("ROMs/switch2/A.nup"); dir("ROMs/switch2/0400A3A01EE4C000-work")
        assertEquals("0400A3A01EE4C000", FolderSaves.nupId(a))
        file("ROMs/switch2/B.nup")
        assertNull(FolderSaves.nupId(a))
    }

    @Test fun aSaveNeverGoesToAnUpdatesRom() {
        val update = game("switch", "Mario Kart 8 Deluxe [0100152000022800][UPD].nsp", 77)
        val base = game("switch", "Mario Kart 8 Deluxe.nsp", 76)
        val index = FolderSaves.Index(report(update, base), listOf(tmp.root))
        assertTrue(index.match(save(SaveFormat.SWITCH, "0100152000022000")) is FolderSaves.Match.None)
    }

    @Test fun aGuessThatFitsTwoGamesTiesTheSaveToNeither() {
        file("$data/dev.nxnative.android.peanuts/files/readiness-0100F43008C44000.txt", "Game: Legends Z-A 0100F43008C44000\n")
        val onRomm = game("switch", "Legends Z-A.nsp", 10)
        val local = game("switch", "Legends Z-A.xci", null)
        val index = FolderSaves.Index(report(onRomm, local), listOf(tmp.root))
        assertTrue(index.match(save(SaveFormat.SWITCH, "0100F43008C44000")) is FolderSaves.Match.None)
    }

    @Test fun aLongHashIsntATitleId() {
        assertEquals(emptyList<String>(), FolderSaves.switchIds("Game [0123456789abcdef0123456789abcdef].nsp"))
        assertEquals(listOf("0100152000022000"), FolderSaves.switchIds("Game [0100152000022000].nsp"))
    }

    @Test fun aPercentInArmsx3sListIsntAnError() {
        file("$data/com.armsx3/files/recent_games.json", """[{"path": "/storage/ROMs/ps3/100% Done.iso", "serial": "BLUS30061"}]""")
        assertEquals(mapOf("100% Done.iso" to "BLUS30061"), FolderSaves.armsx3Serials(listOf(tmp.root)))
    }

    @Test fun aRestoreReplacesAFileWhoseNameDiffersOnlyInCase() {
        val src = dir("src"); file("src/userdata.dat", "new")
        val zip = FolderSaves.zip(src, File(tmp.root, "src.zip"))
        val dest = dir("dest"); file("dest/UserData.dat", "old")
        FolderSaves.replaceFrom(zip, dest)
        assertEquals(listOf("userdata.dat"), dest.list()!!.toList())
        assertEquals("new", File(dest, "userdata.dat").readText())
    }

    /** What's in [d] once [FolderSaves.replaceFrom] was cut off after moving [moved] of its files: "a", "b" and "c/d", in place of "a", "old" and "x/old". */
    private fun cutOff(name: String, moved: Int, deleted: Boolean = true): File {
        val d = dir(name)
        file("$name/a", "old a"); if (!deleted) { file("$name/old", "old"); file("$name/x/old", "old") }
        d.walk().filter { it.isFile }.forEach { it.setLastModified(1_000_000_000_000) }
        listOf("a", "b", "c/d").forEachIndexed { i, n ->
            val to = if (i < moved) file("$name/$n", "new $n") else file("$name/.rommsync-$i", "new $n")
            // Another device's clock may be ahead.
            to.setLastModified(1_900_000_000_000)
        }
        file("$name/.rommsync-swap.json", """{"files":["a","b","c/d"],"times":[1900000000000,1900000000000,1900000000000]}""").setLastModified(1_800_000_000_000)
        return d
    }

    @Test fun aReplacementCutOffIsFinished() {
        for ((i, d) in listOf(cutOff("none", 0, deleted = false), cutOff("one", 1), cutOff("all", 3), cutOff("early", 0)).withIndex()) {
            assertTrue(FolderSaves.wasCutOff(d))
            FolderSaves.finish(d)
            assertEquals("$i", mapOf("a" to "new a", "b" to "new b", "c/d" to "new c/d"), FolderSaves.files(d).mapValues { it.value.readText() })
            assertFalse(FolderSaves.wasCutOff(d))
            assertFalse(File(d, "x").exists())
        }
    }

    @Test fun aSavePlayedSinceItsReplacementWasCutOffStays() {
        val d = cutOff("dest", 1)
        file("dest/a", "played").setLastModified(1_800_000_100_000)
        FolderSaves.finish(d)
        assertEquals(mapOf("a" to "played"), FolderSaves.files(d).mapValues { it.value.readText() })
        assertFalse(FolderSaves.wasCutOff(d))
    }

    @Test fun oneCutOffBeforeAnythingWasReplacedIsOnlyClearedAway() {
        for (mark in listOf(null, "", """{"files":["../out"],"times":[1]}""", """{"files":["a","b"],"times":[1]}""")) {
            val d = dir("dest")
            file("dest/a", "old")
            file("dest/.rommsync-0", "new")
            mark?.let { file("dest/.rommsync-swap.json", it) }
            FolderSaves.finish(d)
            assertEquals(listOf("a"), d.list()!!.toList())
            assertEquals("old", File(d, "a").readText())
        }
        assertFalse(File(tmp.root, "out").exists())
    }

    @Test fun aReplacementLeavesNothingOfItsOwn() {
        file("src/a", "new")
        val zip = FolderSaves.zip(dir("src"), File(tmp.root, "src.zip"))
        val d = dir("dest"); file("dest/b", "old")
        var marked = true
        FolderSaves.replaceFrom(zip, d, ready = { marked = File(d, ".rommsync-swap.json").exists() })
        assertFalse("nothing is marked before it may begin", marked)
        assertEquals(listOf("a"), d.list()!!.toList())
    }

    @Test fun anOldFileDatedAheadDoesntCountAsPlayed() {
        val d = cutOff("dest", 1)
        file("dest/b", "old b").setLastModified(1_950_000_000_000)
        val mark = File(d, ".rommsync-swap.json")
        mark.writeText(mark.readText().dropLast(1) + ""","old":{"b":1950000000000}}"""); mark.setLastModified(1_800_000_000_000)
        FolderSaves.finish(d)
        assertEquals("new b", File(d, "b").readText())
    }

    @Test fun aReplacementThatFailsHalfWayCanBeFinished() {
        file("src/a", "new a"); file("src/b/c", "new c")
        val zip = FolderSaves.zip(dir("src"), File(tmp.root, "src.zip"))
        val d = dir("dest"); file("dest/sub/old", "old")
        // What's in a folder that can't be written to can't be removed.
        val sub = File(d, "sub")
        assertTrue(sub.setWritable(false))
        org.junit.Assume.assumeFalse("root can", File(sub, "x").canBeMade())
        try {
            assertTrue(runCatching { FolderSaves.replaceFrom(zip, d) }.exceptionOrNull() is IOException)
            assertTrue(FolderSaves.isHalf(d))
            assertTrue(runCatching { FolderSaves.finish(d) }.exceptionOrNull() is IOException)
            assertTrue(FolderSaves.isHalf(d))
        } finally { sub.setWritable(true) }
        FolderSaves.finish(d)
        assertEquals(mapOf("a" to "new a", "b/c" to "new c"), FolderSaves.files(d).mapValues { it.value.readText() })
        assertFalse(FolderSaves.wasCutOff(d))
    }

    private fun File.canBeMade() = runCatching { createNewFile() }.getOrDefault(false)
}
