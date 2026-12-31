package app.rommsync.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SaveBackupsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val backups by lazy { File(tmp.root, "backups") }
    private val start = 1_790_000_000_000L

    private fun save(path: String, content: String) = File(tmp.root, path).apply { parentFile!!.mkdirs(); writeText(content) }
    private fun add(path: String, content: String, at: Long) = SaveBackups.add(backups, save(path, content), "before-download", at)
    private fun kept() = backups.walkTopDown().filter { it.isFile && it.name != SaveBackups.NOTE }.map { it.readText() }.toSet()

    @Test fun theNewestOfEachSaveStayAndEmptiedFoldersGo() {
        val first = add("saves/A.srm", "a0", start)
        for (i in 1..4) add("saves/A.srm", "a$i", start + i * 60_000)
        add("saves/B.srm", "b0", start - 60_000)
        assertEquals(3, SaveBackups.prune(backups, 2))
        assertEquals(setOf("a3", "a4", "b0"), kept())
        assertFalse(first.parentFile!!.exists())
        assertEquals(0, SaveBackups.prune(backups, 2))
    }

    @Test fun savesOfTheSameNameInTwoCoresAreCountedApart() {
        add("saves/Gambatte/Tetris.srm", "gb", start)
        for (i in 1..3) add("saves/Nestopia/Tetris.srm", "nes$i", start + i * 1000)
        SaveBackups.prune(backups, 1)
        assertEquals(setOf("gb", "nes3"), kept())
    }

    @Test fun backupsOfTheSameMomentShareAFolderAndAreToldApart() {
        add("saves/x/Game.srm", "x", start)
        add("saves/y/Game.srm", "y1", start)
        add("saves/y/Game.srm", "y2", start)
        assertEquals(1, SaveBackups.prune(backups, 1))
        assertEquals(setOf("x", "y2"), kept())
    }

    @Test fun whatItDidntNoteStays() {
        val b = add("saves/A.srm", "a0", start)
        add("saves/A.srm", "a1", start + 1000)
        File(b.parentFile, "mine.txt").writeText("mine")
        File(backups, "20260101-000000-before-download").mkdirs()
        File(backups, "20260101-000000-before-download/A.srm").writeText("from before notes")
        File(backups, "My copies").mkdirs()
        File(backups, "My copies/A.srm").writeText("my copy")
        // A note naming a file elsewhere deletes nothing.
        val outside = save("outside.srm", "outside")
        File(backups, "20260102-000000-x").mkdirs()
        File(backups, "20260102-000000-x/.from.json").writeText("""[{"file":"../../outside.srm","path":"${File(tmp.root, "saves/A.srm").path}","at":1}]""")
        assertEquals(1, SaveBackups.prune(backups, 1))
        assertEquals(setOf("a1", "mine", "from before notes", "my copy"), kept())
        assertTrue(outside.exists())
    }

    @Test fun oneFileNotedTwiceCountsOnce() {
        val dir = add("saves/A.srm", "a0", start).parentFile!!
        val path = File(tmp.root, "saves/A.srm").path
        File(dir, SaveBackups.NOTE).writeText("""[{"file":"A.srm","path":"$path","at":1},{"file":"A.srm","path":"$path","at":2}]""")
        assertEquals(0, SaveBackups.prune(backups, 1))
        assertEquals(setOf("a0"), kept())
    }

    @Test fun linksOutOfTheBackupsAreLeftAlone() {
        val elsewhere = File(tmp.root, "elsewhere")
        for (i in 0..1) SaveBackups.add(elsewhere, save("saves/A.srm", "a$i"), "x", start + i * 1000)
        backups.mkdirs()
        elsewhere.listFiles()!!.forEach { java.nio.file.Files.createSymbolicLink(File(backups, it.name).toPath(), it.toPath()) }
        assertEquals(0, SaveBackups.prune(backups, 1))
        assertEquals(2, elsewhere.walkTopDown().count { it.name == "A.srm" })
    }

    @Test fun aFolderWhoseOtherBackupsWereRemovedByHandGoes() {
        val dir = add("saves/A.srm", "a0", start).parentFile!!
        add("saves/B.srm", "b0", start).delete()
        add("saves/A.srm", "a1", start + 1000)
        assertEquals(1, SaveBackups.prune(backups, 1))
        assertFalse(dir.exists())
    }

    @Test fun oneAlwaysStays() {
        add("saves/A.srm", "a0", start)
        SaveBackups.prune(backups, 0)
        assertEquals(setOf("a0"), kept())
    }

    @Test fun saveFoldersAreCountedByFolder() {
        val dir = File(tmp.root, "Android/data/app.emu/0100")
        for (i in 0..2) {
            save("Android/data/app.emu/0100/save.bin", "v$i")
            SaveBackups.add(backups, dir, "before-copy", start + i * 1000)
        }
        assertEquals(2, SaveBackups.prune(backups, 1))
        assertEquals(listOf("app.emu-0100.zip"), backups.walkTopDown().filter { it.name.endsWith(".zip") }.map { it.name }.toList())
    }

    @Test fun aBackupMadeWhileTheClockWasSetBackIsStillTheNewest() {
        for (i in 0..2) add("saves/A.srm", "a$i", start + i * 60_000)
        // Reset, as by an empty battery; more than once.
        add("saves/A.srm", "a3", 1_000)
        add("saves/A.srm", "a4", 500_000)
        add("saves/A.srm", "a5", 2_000)
        assertEquals(4, SaveBackups.prune(backups, 2))
        assertEquals(setOf("a4", "a5"), kept())
    }

    @Test fun aBackupThatFailsLeavesNothing() {
        val gone = File(tmp.root, "saves/Gone.srm")
        assertTrue(runCatching { SaveBackups.add(backups, gone, "x", start) }.isFailure)
        // A folder with nothing in it has no save: that's found once its zip is written.
        assertTrue(runCatching { SaveBackups.add(backups, File(tmp.root, "empty").apply { mkdirs() }, "x", start) }.isFailure)
        assertEquals(emptyList<File>(), backups.listFiles()!!.toList())
        // Others of the same moment stay.
        add("saves/A.srm", "a", start)
        assertTrue(runCatching { SaveBackups.add(backups, gone, "before-download", start) }.isFailure)
        assertEquals(setOf("a"), kept())
    }

    @Test fun theNewestStaysAlsoOnceThoseFromBeforeTheClockWasSetBackAreGone() {
        add("saves/A.srm", "a0", start)
        add("saves/A.srm", "a1", 500_000)
        SaveBackups.prune(backups, 1)
        add("saves/A.srm", "a2", 505_000)
        SaveBackups.prune(backups, 1)
        assertEquals(setOf("a2"), kept())
    }
}
