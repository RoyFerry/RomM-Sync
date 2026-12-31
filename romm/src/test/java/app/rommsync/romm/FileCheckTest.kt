package app.rommsync.romm

import app.rommsync.roms.ArchiveIndex
import app.rommsync.roms.Hashes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class FileCheckTest {
    @get:Rule val tmp = TemporaryFolder()

    private val reading = FileChecker({ Hashes.of(it) }, { f -> runCatching { ArchiveIndex.entries(f) }.getOrNull() }, read = true)
    private val looking = FileChecker({ null }, { f -> runCatching { ArchiveIndex.entries(f) }.getOrNull() }, read = false)

    private fun file(name: String, bytes: ByteArray) = File(tmp.root, name).apply { parentFile!!.mkdirs(); writeBytes(bytes) }
    private fun game(f: File) = LocalGame(f, f.isDirectory, if (f.isDirectory) f.walk().filter { it.isFile }.sumOf { it.length() } else f.length())
    private fun crc(b: ByteArray) = "%08x".format(CRC32().apply { update(b) }.value)
    private fun sha1(b: ByteArray) = Hashes.of(File.createTempFile("hash", null, tmp.root).apply { writeBytes(b) }).sha1
    private fun zip(name: String, level: Int, vararg inside: Pair<String, ByteArray>) = File(tmp.root, name).apply {
        ZipOutputStream(outputStream()).use { z -> z.setLevel(level); inside.forEach { (n, b) -> z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    }
    private fun rom(name: String, size: Long, sha1: String? = null, crc: String? = null, chd: String? = null, members: List<RommArchiveMember>? = null) =
        RommRom(1, 1, name, size = size, sha1 = sha1, crc = crc, files = listOf(RommRomFile(1, name, "roms/x/$name", size, crc, sha1, chdSha1 = chd, members = members)))
    private fun member(name: String, b: ByteArray) = RommArchiveMember(name, b.size.toLong(), crc(b))
    private fun FileChecker.state(f: File, r: RommRom) = check(game(f), r).state

    private val a = ByteArray(1000) { (it % 7).toByte() }
    private val b = ByteArray(1000) { (it % 5).toByte() }

    @Test fun aPlainFileIsToldBySizeThenByHash() {
        val f = file("Game.gba", a)
        assertEquals(CheckState.SAME, reading.state(f, rom("Game.gba", 1000, sha1(a).uppercase(), crc(a))))
        assertEquals(CheckState.SAME, reading.state(f, rom("Game.gba", 1000, crc = crc(a))))
        assertEquals(FileCheck(CheckState.DIFFERS), reading.check(game(f), rom("Game.gba", 1000, sha1(b), crc(b))).copy(mark = null))
        assertEquals("not read unasked", CheckState.UNCHECKED, looking.state(f, rom("Game.gba", 1000, sha1(b))))
        assertEquals("the size alone tells", FileCheck(CheckState.DIFFERS, sizes = true), looking.check(game(f), rom("Game.gba", 1001, sha1(a))).copy(mark = null))
    }

    @Test fun whatRommHasNoHashOfIsUnknownUnlessItsSizeDiffers() {
        val f = file("Game.nsp", a)
        assertEquals(CheckState.UNKNOWN, reading.state(f, rom("Game.nsp", 1000, "", "")))
        assertEquals(CheckState.DIFFERS, reading.state(f, rom("Game.nsp", 900, "", "")))
    }

    @Test fun anotherFormatIsNoMismatch() {
        assertEquals(CheckState.UNKNOWN, reading.state(file("Game.iso", a), rom("Game.rvz", 500, sha1(b), crc(b))))
        assertEquals(CheckState.UNKNOWN, reading.state(file("Game.iso", a), rom("Game.rvz", 1000, sha1(b), crc(b))))
        assertEquals("the same under another extension", CheckState.SAME, reading.state(file("Game.sfc", a), rom("Game.smc", 1000, sha1(a))))
    }

    @Test fun archivesAreToldByWhatIsInThem() {
        val f = zip("Game.zip", 9, "Game.gba" to a)
        assertEquals("packed another way", CheckState.SAME, looking.state(f, rom("Game.zip", 5000, sha1(a), crc(a), members = listOf(member("game.gba", a)))))
        assertEquals("a .7z of it", CheckState.SAME, looking.state(f, rom("Game.7z", 5000, sha1(a), crc(a), members = listOf(member("Game.gba", a)))))
        assertEquals(FileCheck(CheckState.DIFFERS, sizes = true), looking.check(game(f), rom("Game.zip", 5000, sha1(b), crc(b), members = listOf(member("Game.gba", b)))).copy(mark = null))
        val sameSize = rom("Game.zip", f.length(), sha1(b), crc(b), members = listOf(member("Game.gba", b)))
        assertEquals(CheckState.UNCHECKED, looking.state(f, sameSize))
        assertEquals(CheckState.DIFFERS, reading.state(f, sameSize))
        assertEquals("a disc in another format", CheckState.UNKNOWN, reading.state(f, rom("Game.zip", 5000, members = listOf(member("Game.cue", b), member("Game.bin", b)))))
    }

    @Test fun anArchiveOfSeveralNamesWhatDiffers() {
        val f = zip("set.zip", 9, "1.rom" to a, "2.rom" to b, ".DS_Store" to b)
        assertEquals(CheckState.SAME, reading.state(f, rom("set.zip", 9000, members = listOf(member("2.rom", b), member("1.rom", a)))))
        val c = reading.check(game(f), rom("set.zip", 9000, members = listOf(member("1.rom", a), member("2.rom", a), member("3.rom", b))))
        assertEquals(CheckState.DIFFERS to listOf("2.rom"), c.state to c.files)
        val more = reading.check(game(f), rom("set.zip", 9000, members = listOf(member("1.rom", a))))
        assertEquals("one RomM's lacks", listOf("2.rom"), more.files)
    }

    @Test fun anArchiveOfAnOlderRommOnlyMatchesOrDiffersInSize() {
        val f = zip("Game.zip", 9, "Game.gba" to a)
        assertEquals(CheckState.SAME, reading.state(f, rom("Game.zip", 5000, sha1(a), crc(a))))
        assertEquals(CheckState.DIFFERS, reading.state(f, rom("Game.zip", 5000, sha1(b), crc(b))))
        assertEquals("its hash may be of anything", CheckState.UNKNOWN, reading.state(f, rom("Game.zip", f.length(), sha1(b), crc(b))))
    }

    @Test fun aFileAndTheSameInAnArchiveMatch() {
        val one = rom("Game.zip", 300, sha1(a), crc(a), members = listOf(member("Game.gba", a)))
        assertEquals(CheckState.SAME, reading.state(file("Game.gba", a), one))
        assertEquals(CheckState.UNCHECKED, looking.state(file("Game.gba", a), one))
        assertEquals(CheckState.DIFFERS, reading.state(file("Game.gba", b), one))
        assertEquals(CheckState.SAME, reading.state(zip("Game.zip", 9, "Game.gba" to a), rom("Game.gba", 1000, sha1(a), crc(a))))
        assertEquals(CheckState.DIFFERS, reading.state(zip("Game.zip", 9, "Game.gba" to b), rom("Game.gba", 1000, sha1(a), crc(a))))
    }

    @Test fun aFileThatRommUnpacksToHashIsNotTakenForAnother() {
        val vpk = zip("Game.vpk", 9, "eboot.bin" to a)
        assertEquals(CheckState.UNKNOWN, reading.state(vpk, rom("Game.vpk", vpk.length(), sha1(a), crc(a))))
        assertEquals(CheckState.UNKNOWN, reading.state(file("Game.rar", a), rom("Game.rar", 1000, sha1(b), crc(b))))
    }

    private fun chd(name: String, sha: Int, size: Int, map: Int = 130) = file(name, ByteArray(size).also { h ->
        "MComprHD".toByteArray().copyInto(h)
        h[15] = 5
        h[47] = map.toByte()
        for (i in 84 until 104) h[i] = sha.toByte()
    })

    @Test fun aChdIsToldByTheDiscInIt() {
        val disc = "11".repeat(20)
        val f = chd("Game.chd", 0x11, 200)
        assertEquals("compressed another way", CheckState.SAME, looking.state(f, rom("Game.chd", 999, sha1(b), crc(b), chd = disc)))
        assertEquals(CheckState.DIFFERS, looking.state(f, rom("Game.chd", 200, sha1(b), crc(b), chd = "22".repeat(20))))
        assertEquals("an older RomM's hash of it", CheckState.SAME, looking.state(f, rom("Game.chd", 200, disc, "")))
        assertNull("cut short", FileChecker.chdSha1(chd("Cut.chd", 0x11, 126)))
        assertEquals(CheckState.DIFFERS, looking.state(chd("Cut.chd", 0x11, 126), rom("Cut.chd", 200, sha1(b), crc(b), chd = disc)))
    }

    private fun folderRom(vararg files: Pair<String, ByteArray>) = RommRom(1, 1, "Disc", fsPath = "roms/psx", multipleFiles = true, files = files.mapIndexed { i, (n, x) ->
        RommRomFile(i, n.substringAfterLast('/'), "roms/psx/Disc/$n", x.size.toLong(), crc(x), sha1(x))
    })

    @Test fun aFolderIsToldByRommsFilesInIt() {
        file("Disc/Disc.cue", a)
        file("Disc/Disc.bin", b)
        file("Disc/Disc.sav", a)
        val dir = File(tmp.root, "Disc")
        assertEquals(CheckState.SAME, reading.state(dir, folderRom("Disc.cue" to a, "Disc.bin" to b)))
        assertEquals(CheckState.UNCHECKED, looking.state(dir, folderRom("Disc.cue" to a, "Disc.bin" to b)))
        assertEquals("an update may be left out", CheckState.SAME, reading.state(dir, folderRom("Disc.cue" to a, "Disc.bin" to b, "update/v2.pkg" to b)))
        assertEquals(listOf("Disc.bin", "Disc 2.bin"), reading.check(game(dir), folderRom("Disc.cue" to a, "Disc.bin" to a, "Disc 2.bin" to a)).files)
        assertEquals("in another format", CheckState.UNKNOWN, reading.state(dir, folderRom("Disc.chd" to a)))
    }

    @Test fun aFolderAndTheZipAnUploadMadeOfItMatch() {
        file("Disc/Disc.cue", a)
        file("Disc/Disc.bin", b)
        val dir = File(tmp.root, "Disc")
        assertEquals(CheckState.SAME, reading.state(dir, rom("Disc.zip", 2300, members = listOf(member("Disc/Disc.bin", b), member("Disc/Disc.cue", a)))))
        assertEquals(listOf("Disc.bin"), reading.check(game(dir), rom("Disc.zip", 2300, members = listOf(member("Disc/Disc.bin", a), member("Disc/Disc.cue", a)))).files)
    }

    @Test fun aGameRommKeepsWithItsUpdatesIsToldByItsFile() {
        val r = RommRom(1, 1, "Game", fsPath = "roms/x", multipleFiles = true, files = listOf(
            RommRomFile(1, "Game.gba", "roms/x/Game/Game.gba", 1000, crc(a), sha1(a)), RommRomFile(2, "u.gba", "roms/x/Game/update/u.gba", 5),
        ))
        assertEquals(CheckState.SAME, reading.state(file("Game.gba", a), r))
        assertEquals(CheckState.DIFFERS, reading.state(file("Game.gba", b), r))
    }

    @Test fun checksAreKeptUntilEitherSideChanges() {
        val kept = File(tmp.root, "checks.json")
        val f = file("Game.zip", a)
        CheckStore(kept).apply { put(f.path, "here", "there", FileCheck(CheckState.DIFFERS, files = listOf("x"), count = 4)); save() }
        val again = CheckStore(kept)
        assertEquals(FileCheck(CheckState.DIFFERS, files = listOf("x"), count = 4), again.get(f.path, "here", "there"))
        assertNull(again.get(f.path, "here now", "there"))
        assertNull(again.get(f.path, "here", "there now"))
        val r = rom("Game.zip", 5, members = listOf(member("x", a))).files
        assertEquals(FileChecker.signature(r), FileChecker.signature(r.map { it.copy(id = 9) }))
        assertNotEquals(FileChecker.signature(r), FileChecker.signature(rom("Game.zip", 5, members = listOf(member("x", b))).files))
    }

    @Test fun whatRommSaysTooLittleOfIsNoMismatch() {
        val f = zip("Game.zip", 9, "Game.gba" to a, "scan.log" to b)
        assertEquals("one RomM lists after all", CheckState.SAME, reading.state(f, rom("Game.zip", f.length(), members = listOf(member("Game.gba", a), member("scan.log", b)))))
        assertEquals("a .7z of who knows what", CheckState.UNKNOWN, reading.state(f, rom("Game.7z", 5000)))
        assertEquals("no CRC-32", CheckState.UNKNOWN, reading.state(f, rom("Game.zip", f.length(), members = listOf(RommArchiveMember("Game.gba", 1000)))))
        assertEquals(CheckState.UNKNOWN, reading.state(file("Game.gba", a), rom("Game.zip", 300, members = listOf(RommArchiveMember("Game.gba", 1000)))))
        assertEquals("no size", CheckState.SAME, reading.state(zip("One.zip", 9, "One.gba" to a), rom("One.gba", 0, crc = crc(a))))
        assertEquals("told by contents, not size", false, reading.check(game(zip("One.zip", 9, "One.gba" to a)), rom("One.7z", 5000, members = listOf(member("One.gba", b)))).sizes)
        val v4 = chd("Old.chd", 0x11, 200).apply { writeBytes(readBytes().also { it[15] = 4 }) }
        assertEquals("a CHD with no such hash", CheckState.UNKNOWN, looking.state(v4, rom("Old.chd", 300, sha1(b), crc(b), chd = "11".repeat(20))))
    }

    @Test fun anEmptyArchiveIsAMismatch() {
        val f = zip("Game.zip", 9, ".DS_Store" to a)
        assertEquals(CheckState.DIFFERS, reading.state(f, rom("Game.zip", 5000, members = listOf(member("Game.gba", a)))))
    }

    @Test fun aFileGoneSinceItWasListedIsNotTold() {
        val g = game(file("Game.gba", a))
        g.file.delete()
        assertEquals(CheckState.UNCHECKED, reading.check(g, rom("Game.gba", 900, sha1(a))).state)
        file("Game.gba", a + a)
        assertEquals("nor one changed", CheckState.UNCHECKED, reading.check(g, rom("Game.gba", 900, sha1(a))).state)
    }

    @Test fun archivesInAFolderAreOpenedOnce() {
        File(tmp.root, "Set").mkdirs()
        val disc = zip("Set/disc.zip", 9, "disc.bin" to a)
        val r = RommRom(1, 1, "Set", fsPath = "roms/x", multipleFiles = true, files = listOf(
            RommRomFile(1, "disc.zip", "roms/x/Set/disc.zip", disc.length(), crc(a), sha1(a)), RommRomFile(2, "2.bin", "roms/x/Set/2.bin", 1000, crc(b), sha1(b)),
        ))
        file("Set/2.bin", b)
        val dir = game(File(tmp.root, "Set"))
        val store = CheckStore()
        var opened = 0
        fun checker(read: Boolean) = FileChecker({ Hashes.of(it) }, { f -> opened++; ArchiveIndex.entries(f) }, read, store)
        assertEquals(CheckState.UNCHECKED, checker(false).check(dir, r).state)
        assertEquals(CheckState.SAME, checker(true).check(dir, r).state)
        assertEquals("still known", CheckState.SAME, checker(false).check(dir, r).state)
        assertEquals(1, opened)
    }

    @Test fun aDifferenceIsAnotherOnceEitherSideChanges() {
        val f = file("Game.gba", a)
        val r = rom("Game.gba", 1000, crc = crc(b))
        val mark = reading.check(game(f), r).mark
        assertEquals(mark, reading.check(game(f), r).mark)
        assertNotEquals("on RomM, though of the same size", mark, reading.check(game(f), rom("Game.gba", 1000, crc = "1")).mark)
        f.setLastModified(5_000)
        assertNotEquals("here", mark, reading.check(game(f), r).mark)
        assertNull(reading.check(game(f), rom("Game.gba", 1000, crc = crc(a))).mark)
    }
}
