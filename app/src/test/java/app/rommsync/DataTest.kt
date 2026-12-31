package app.rommsync

import app.rommsync.romm.FolderPullDestination
import app.rommsync.jobs.JobInfo
import app.rommsync.roms.RomHashes
import app.rommsync.romm.CheckState
import app.rommsync.romm.FileCheck
import app.rommsync.romm.RemoteGame
import app.rommsync.romm.RemotePlatform
import app.rommsync.romm.RemoteReport
import app.rommsync.romm.RommJobs
import app.rommsync.romm.RommRom
import app.rommsync.romm.UnpairedFolder
import app.rommsync.data.FileHashCache
import app.rommsync.data.Ignored
import app.rommsync.data.GameItem
import app.rommsync.data.Library
import app.rommsync.data.Where
import app.rommsync.data.readStart
import app.rommsync.data.saveFacts
import app.rommsync.data.uncompared
import app.rommsync.ui.GameStep
import app.rommsync.ui.balancedLines
import app.rommsync.ui.gameStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class DataTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun rom(id: Int, name: String, platform: Int = 1, title: String? = null, created: String? = null) =
        RommRom(id, platform, name, name = title, createdAt = created)

    @Test fun theLibraryGroupsGamesByPlatformAndPlace() {
        val roms = listOf(rom(10, "Both.gba", title = "Both Game", created = "2026-01-01"), rom(11, "Remote.gba", created = "2026-03-01"))
        val report = RemoteReport(
            1L,
            listOf(RemotePlatform(1, "gba", "Game Boy Advance", 2, "gba", both = 1, deviceOnly = 1, remoteOnly = 1)),
            listOf(
                RemoteGame("gba", 1, "Both.gba", "/r/gba/Both.gba", 4, romId = 10, remoteName = "Both.gba"),
                RemoteGame("gba", 1, "Here.gba", "/r/gba/Here.gba", 5),
                RemoteGame("gba", 1, "Remote.gba", romId = 11, remoteName = "Remote.gba", remoteSize = 6),
                RemoteGame("wii", null, "Wii Game.iso", "/r/wii/Wii Game.iso", 7),
            ),
            listOf(UnpairedFolder("wii", 1)),
        )
        val lib = Library.of(report) { id -> roms.firstOrNull { it.id == id } }
        assertEquals(listOf("Both Game", "Here", "Remote"), lib.gamesOf("p1").map { it.title })
        assertEquals(Where.BOTH, lib.game("r10")!!.where)
        assertEquals(Where.DEVICE, lib.game("d/r/gba/Here.gba")!!.where)
        assertEquals(Where.ROMM, lib.game("r11")!!.where)
        assertEquals(6, lib.game("r11")!!.size)
        // Only games RomM has a platform for can be uploaded.
        assertEquals(listOf("Here"), lib.deviceOnly.map { it.title })
        assertEquals(listOf("Wii Game"), lib.gamesOf("fwii").map { it.title })
        assertNull(lib.platform("fwii")!!.id)
        assertEquals(listOf(11, 10), lib.recent.map { it.romId })
    }

    @Test fun aCopyOnRommThatMayBeAnotherFileIsKnown() {
        val roms = listOf(rom(1, "A.gba").copy(size = 4), rom(2, "B.gba").copy(size = 9), rom(3, "C.zip").copy(size = 5), rom(4, "D.zip").copy(size = 2))
        val games = listOf(
            RemoteGame("gba", 1, "A.gba", "/r/A.gba", 4, romId = 1, pairedBy = "name"),
            RemoteGame("gba", 1, "B.gba", "/r/B.gba", 4, romId = 2, pairedBy = "name"),
            RemoteGame("gba", 1, "C.gba", "/r/C.gba", 5, romId = 3, pairedBy = "title"),
            RemoteGame("gba", 1, "D.gba", "/r/D.gba", 4, romId = 4, pairedBy = "hash"),
        )
        val lib = Library.of(RemoteReport(1L, emptyList(), games, emptyList())) { id -> roms.firstOrNull { it.id == id } }
        assertEquals(listOf(false, true, true, false), (1..4).map { lib.game("r$it")!!.copyMayDiffer })
    }

    @Test fun aGameThatDiffersIsWarnedOfUntilAccepted() {
        val roms = listOf(rom(1, "A.gba").copy(size = 4, sha1 = "x"), rom(2, "B.zip").copy(size = 9))
        fun lib(mark: String = "x", accepted: Set<String> = emptySet()) = Library.of(RemoteReport(1L, emptyList(), listOf(
            RemoteGame("gba", 1, "A.gba", "/r/A.gba", 4, romId = 1, pairedBy = "name", check = FileCheck(CheckState.DIFFERS, mark = mark)),
            RemoteGame("gba", 1, "B.zip", "/r/B.zip", 5, romId = 2, pairedBy = "name", check = FileCheck(CheckState.SAME)),
        ), emptyList()), accepted = accepted) { id -> roms.first { it.id == id } }
        val a = lib().game("r1")!!
        assertEquals(listOf(a), lib().mismatched)
        assertTrue("though its size is the same", a.copyMayDiffer)
        assertFalse("though its size isn't", lib().game("r2")!!.copyMayDiffer)
        val accepted = setOf(a.differenceId!!)
        assertEquals(emptyList<GameItem>(), lib(accepted = accepted).mismatched)
        assertEquals(listOf("r1"), lib(accepted = accepted).accepted.map { it.key })
        assertTrue("still told before it's deleted", lib(accepted = accepted).game("r1")!!.copyMayDiffer)
        assertEquals("another difference", listOf("r1"), lib("y", accepted).mismatched.map { it.key })
    }

    @Test fun aFolderOrArchiveRommMayHoldOnlyPartOfIsKnown() {
        fun differs(name: String, size: Long, by: String, rom: RommRom, dir: Boolean = false) =
            Library.of(RemoteReport(1L, emptyList(), listOf(RemoteGame("psx", 1, name, "/r/$name", size, dir, romId = 1, pairedBy = by)), emptyList())) { rom }.game("r1")!!.copyMayDiffer
        val mb = 1L shl 20
        val folder = rom(1, "Game").copy(size = 300 * mb, multipleFiles = true)
        assertFalse(differs("Game", 300 * mb, "name", folder, dir = true))
        assertTrue(differs("Game", 700 * mb, "name", folder, dir = true))
        assertTrue(differs("Game", 700 * mb, "hash", folder, dir = true))
        // The zip an upload makes of a folder is a little bigger than it; one lacking some of it is smaller.
        assertFalse(differs("Game", 300 * mb, "name", rom(1, "Game.zip").copy(size = 300 * mb + 5000), dir = true))
        assertTrue(differs("Game", mb / 10, "name", rom(1, "Game.zip").copy(size = 9 * mb / 10), dir = true))
        assertTrue(differs("Game", 300 * mb, "name", rom(1, "Game.zip").copy(size = 290 * mb), dir = true))
        // An archive matched by what's in it can hold more.
        assertTrue(differs("Set.zip", 9 * mb, "hash", rom(1, "One.gba").copy(size = 4 * mb)))
        assertFalse(differs("Set.zip", 9 * mb, "hash", rom(1, "Renamed.zip").copy(size = 9 * mb)))
    }

    @Test fun aTransferIsUncomparedUntilTheLibraryShowsIt() {
        val pull = JobInfo(1, RommJobs.PULL, "done", endedAt = 100)
        val compare = JobInfo(2, RommJobs.COMPARE, "waiting")
        assertFalse(pull.copy(state = "running", endedAt = 0).uncompared(listOf(compare), 50, 50))
        assertTrue(pull.uncompared(listOf(compare), 50, 50))
        // Some of several may have come before the rest failed, or it was cancelled.
        assertTrue(pull.copy(warning = true).uncompared(listOf(compare), 50, 50))
        assertTrue(pull.copy(state = "cancelled", startedAt = 60).uncompared(listOf(compare), 50, 50))
        // Cancelled while it waited, it brought nothing.
        assertFalse(pull.copy(state = "cancelled").uncompared(listOf(compare), 50, 50))
        // The report is there, the library not yet; then both are.
        assertTrue(pull.uncompared(emptyList(), 50, 120))
        assertFalse(pull.uncompared(emptyList(), 120, 120))
        // No comparison is coming, such as after one that failed: it can be tried again.
        assertFalse(pull.uncompared(emptyList(), 50, 50))
    }

    @Test fun onlyTheStartOfAnAnswerIsRead() {
        val bytes = ByteArray(20_000) { it.toByte() }
        assertTrue(bytes.copyOf(9_000).contentEquals(bytes.inputStream().readStart(9_000)))
        assertTrue(bytes.contentEquals(bytes.inputStream().readStart(64 * 1024)))
        assertEquals(0, ByteArray(0).inputStream().readStart(10).size)
    }

    @Test fun aSaveFolderIsAsNewAndBigAsItsFiles() {
        val dir = tmp.newFolder("0100152000022000")
        assertNull(saveFacts(dir))
        assertNull(saveFacts(File(dir, "gone.srm")))
        File(dir, "sub").mkdirs()
        val old = File(dir, "a.dat").apply { writeText("abc"); setLastModified(1_000_000_000_000) }
        File(dir, "sub/b.dat").apply { writeText("defgh"); setLastModified(1_700_000_000_000) }
        dir.setLastModified(1_500_000_000_000)
        assertEquals(1_700_000_000_000 to 8L, saveFacts(dir))
        assertEquals(1_000_000_000_000 to 3L, saveFacts(old))
    }

    @Test fun hashesOfAnSdCardThatIsOutAreKept() {
        val card = tmp.newFolder("card")
        val rom = File(card, "gba/Big.gba").apply { parentFile!!.mkdirs(); writeText("big") }
        val gone = File(tmp.newFolder("internal"), "Gone.gba")
        val json = File(tmp.root, "hashes.json")
        val cache = FileHashCache(json)
        val h = RomHashes(3, 1, "aa")
        cache.put(rom.path, 3, 1, h)
        cache.put(gone.path, 3, 1, h)
        card.deleteRecursively()
        val until = System.currentTimeMillis() + 10_000
        while (!json.exists() && System.currentTimeMillis() < until) Thread.sleep(50)
        val again = FileHashCache(json)
        assertEquals(h, again.get(rom.path, 3, 1))
        assertNull(again.get(gone.path, 3, 1))
    }

    @Test fun whatArchivesHoldIsRemembered() {
        val zip = tmp.newFile("Game.zip")
        val json = File(tmp.root, "kept/hashes.json")
        FileHashCache(json).putCrcs(zip.path, 5, 1, setOf(1, 0xffffffff))
        val until = System.currentTimeMillis() + 10_000
        while (!File(json.parentFile, "hashes-archives.json").exists() && System.currentTimeMillis() < until) Thread.sleep(50)
        val again = FileHashCache(json)
        assertEquals(setOf(1L, 0xffffffff), again.crcs(zip.path, 5, 1))
        assertNull(again.crcs(zip.path, 6, 1))
        assertNull(again.crcs(zip.path, 5, 2))
    }

    @Test fun releaseDatesAreInUtc() {
        val was = java.util.TimeZone.getDefault()
        try {
            java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("America/New_York"))
            assertEquals("1996", app.rommsync.ui.year(java.time.Instant.parse("1996-01-01T00:00:00Z").toEpochMilli()))
        } finally { java.util.TimeZone.setDefault(was) }
    }

    @Test fun aWatcherThatFailsIsStartedAgainEachTimeLater() = kotlinx.coroutines.runBlocking {
        var now = 0L
        val starts = ArrayList<Long>()
        var errors = 0
        app.rommsync.work.keepUp({ errors++ }, firstMs = 1, longestMs = 4, clock = { now }) {
            starts += now
            // The fourth time it works for a while first.
            if (starts.size == 4) now += 100
            if (starts.size < 6) error("not now")
        }
        assertEquals(6, starts.size)
        assertEquals(5, errors)
    }

    @Test fun pullsGoIntoTheRootThatHasThePlatformFolder() {
        val a = tmp.newFolder("a")
        val b = tmp.newFolder("b")
        File(b, "snes").mkdirs()
        val d = FolderPullDestination { listOf(a, b) }
        val r = rom(5, "Game.sfc")
        assertEquals(b, d.rootFor("snes"))
        assertEquals(a, d.rootFor("gba"))
        val stage = d.staging(r, "snes").apply { mkdirs() }
        assertTrue(stage.path.startsWith(File(b, FolderPullDestination.STAGING).path))
        File(stage, "Game.sfc").writeText("rom")
        val placed = d.deliver(r, "snes", File(stage, "Game.sfc"))
        assertEquals(File(b, "snes/Game.sfc"), placed)
        assertNotNull(d.refuse(r, "snes"))
        // Never over what's there.
        File(stage, "Game.sfc").writeText("other")
        assertThrows(IOException::class.java) { d.deliver(r, "snes", File(stage, "Game.sfc")) }
        assertEquals("rom", placed.readText())
        stage.deleteRecursively()
        d.delivered(listOf(placed))
        assertFalse(File(b, FolderPullDestination.STAGING).exists())
    }

    @Test fun aDownloadIsDeliveredOnTheVolumeItWasStagedOn() {
        val a = tmp.newFolder("a2")
        val b = tmp.newFolder("b2")
        var roots = listOf(a, b)
        val d = FolderPullDestination { roots }
        val r = rom(7, "Game.gba")
        val stage = d.staging(r, "gba").apply { mkdirs() }
        File(stage, "Game.gba").writeText("rom")
        // The platform folder turns up on the other root meanwhile.
        File(b, "gba").mkdirs()
        roots = listOf(b, a)
        assertEquals(File(a, "gba/Game.gba"), d.deliver(r, "gba", File(stage, "Game.gba")))
    }

    @Test fun pullsWithNoRomFolderSaySo() {
        val d = FolderPullDestination { emptyList() }
        assertThrows(IOException::class.java) { d.staging(rom(1, "x.gba"), "gba") }
    }

    @Test fun aTransfersStepIsTakenApart() {
        assertEquals(GameStep("Zelda (USA).zip", "Uploading · 4.0 MB of 9.1 MB · 2.0 MB/s"), gameStep("Uploading Zelda (USA).zip: 4.0 MB of 9.1 MB · 2.0 MB/s"))
        assertEquals(GameStep("Zelda.gba", "Uploading 2 of 3 · 512 KB of 9 MB"), gameStep("Uploading Zelda.gba (2 of 3): 512 KB of 9 MB"))
        assertEquals(GameStep("Zelda.gba", "Uploading"), gameStep("Uploading Zelda.gba"))
        assertEquals(GameStep("Zelda.gba", "Downloading · 4.0 MB · 2.0 MB/s"), gameStep("Downloading Zelda.gba: 4.0 MB · 2.0 MB/s"))
        assertEquals(GameStep("Zelda: Two.gba", "Downloading, carrying on from 3 MB"), gameStep("Downloading Zelda: Two.gba, carrying on from 3 MB"))
        assertEquals(GameStep("Zelda.gba", "1 of 2 · RomM is assembling the file"), gameStep("Zelda.gba (1 of 2): RomM is assembling the file"))
        assertEquals(GameStep("Zelda.gba", "the connection dropped; trying again in 5 s (1 of 4)"), gameStep("Zelda.gba: the connection dropped; trying again in 5 s (1 of 4)"))
        assertEquals(GameStep("Zelda: Two.gba", "1 of 2 · the connection dropped; trying again in 5 s (1 of 4)"), gameStep("Zelda: Two.gba (1 of 2): the connection dropped; trying again in 5 s (1 of 4)"))
        assertEquals(GameStep("Zelda.gba", "Downloading 2 of 3, carrying on from 3 MB · 4 MB of 9 MB · 2 MB/s"), gameStep("Downloading Zelda.gba (2 of 3), carrying on from 3 MB: 4 MB of 9 MB · 2 MB/s"))
        assertEquals(GameStep("Backing up the save data of Zelda", "4.0 MB of 9.1 MB · 2.0 MB/s"), gameStep("Backing up the save data of Zelda: 4.0 MB of 9.1 MB · 2.0 MB/s"))
        assertNull(gameStep("Syncing Zelda: Two.gba"))
        assertNull(gameStep("RomM is scanning for new games"))
    }

    @Test fun aGameUploadedSinceIsFoundByItsOldKey() {
        val report = RemoteReport(
            1L, listOf(RemotePlatform(1, "gba", "Game Boy Advance", 1, "gba", both = 1, deviceOnly = 0, remoteOnly = 0)),
            listOf(RemoteGame("gba", 1, "Here.gba", "/r/gba/Here.gba", 5, romId = 10, remoteName = "Here.gba")), emptyList(),
        )
        assertEquals("r10", Library.of(report) { null }.game("d/r/gba/Here.gba")?.key)
    }

    @Test fun theRandomPickChangesDailyAndKeepsToThePlatformsChosen() {
        fun library(ids: IntRange) = Library.of(
            RemoteReport(
                1L,
                listOf(RemotePlatform(1, "gba", "Game Boy Advance", 9, "gba", both = 0, deviceOnly = 0, remoteOnly = 9), RemotePlatform(2, "psx", "PlayStation", 9, "psx", both = 0, deviceOnly = 0, remoteOnly = 9)),
                ids.map { RemoteGame("x", 1 + it % 2, "$it.zip", romId = it, remoteName = "$it.zip") } + RemoteGame("gba", 1, "Here.gba", "/r/gba/Here.gba", 5),
                emptyList(),
            ),
        ) { rom(it, "$it.zip", 1 + it % 2) }
        val lib = library(1..40)
        val days = 20_000L..20_200L
        val picks = days.map { lib.randomPick(it)!!.romId!! }
        assertEquals(picks, days.map { lib.randomPick(it)!!.romId!! })
        assertTrue(picks.toSet().size > 30)
        // Never the same one two days running, however few there are.
        for (n in listOf(2, 3, 5, 40)) library(1..n).let { l -> assertTrue("$n games", days.map { l.randomPick(it)!!.romId }.zipWithNext().all { (a, b) -> a != b }) }
        // A game added changes the pick only on the days it wins itself, or sat out for the day before.
        val more = library(1..41)
        assertTrue(days.count { lib.randomPick(it)!!.romId != more.randomPick(it)!!.romId } < 25)
        assertTrue(days.all { lib.randomPick(it, setOf("psx"))!!.platformKey == "p2" })
        // A platform RomM doesn't have (any more) leaves all of them.
        assertEquals(picks, days.map { lib.randomPick(it, setOf("gone"))!!.romId!! })
        assertEquals(1, library(1..1).randomPick(20_000)!!.romId)
        assertNull(library(1..0).randomPick(20_000))
    }

    @Test fun whatsIgnoredIsLeftOutUntilRommHasIt() {
        val report = RemoteReport(
            1L, listOf(RemotePlatform(1, "gba", "Game Boy Advance", 1, "gba", both = 1, deviceOnly = 2, remoteOnly = 0)),
            listOf(
                RemoteGame("gba", 1, "Both.gba", "/r/gba/Both.gba", 4, romId = 10, remoteName = "Both.gba"),
                RemoteGame("gba", 1, "Here.gba", "/r/gba/Here.gba", 5),
                RemoteGame("gba", 1, "Mod.zip", "/r/gba/Mod.zip", 5),
                RemoteGame("steam", null, "Portal", "/r/steam/Portal", 7, isDir = true),
                RemoteGame("mods", null, "Pack.zip", "/r/mods/Pack.zip", 7),
            ),
            listOf(UnpairedFolder("steam", 1), UnpairedFolder("mods", 1)),
        )
        val lib = Library.of(report, Ignored(setOf("steam", "gba"), setOf("/r/gba/Mod.zip", "/r/gba/Both.gba"))) { null }
        assertEquals(listOf("p1", "fmods"), lib.platforms.map { it.key })
        // A folder RomM has a platform for isn't ignored, nor is a game it has.
        assertEquals(listOf("Both", "Here"), lib.gamesOf("p1").map { it.title })
        assertEquals(1, lib.platform("p1")!!.deviceOnly)
        assertEquals(1, lib.ignoredOf("p1"))
        assertEquals(listOf("Here"), lib.deviceOnly.map { it.title })
        assertEquals(3, lib.onDevice)
        // Still found by their pages, where they can be brought back.
        assertTrue(lib.isIgnored("fsteam"))
        assertEquals(listOf("Portal"), lib.gamesOf("fsteam").map { it.title })
        assertTrue(lib.isIgnored(lib.game("d/r/gba/Mod.zip")!!))
        assertFalse(lib.isIgnored(lib.game("d/r/gba/Here.gba")!!))
    }

    @Test fun aFolderRommHasNoPlatformForGoesByItsSystemsName() {
        val report = RemoteReport(1L, emptyList(), emptyList(), listOf(UnpairedFolder("gc", 2), UnpairedFolder("My Stuff", 1)))
        val lib = Library.of(report) { null }
        assertEquals("GameCube", lib.platform("fgc")!!.name)
        assertEquals("gc", lib.platform("fgc")!!.folder)
        assertEquals("My Stuff", lib.platform("fMy Stuff")!!.name)
    }

    @Test fun theTopPlatformsHaveMostOnTheDeviceThenOnRomm() {
        // P1 to P12 have 1 to 12 games on RomM, and P2 and P3 all of theirs here too.
        val rows = (1..12).map { val here = if (it in 2..3) it else 0; RemotePlatform(it, "s$it", "P$it", it, null, both = here, deviceOnly = 0, remoteOnly = it - here) }
        val report = RemoteReport(1L, rows, emptyList(), listOf(UnpairedFolder("steam", 5)))
        assertEquals(listOf("fsteam", "p3", "p2") + (12 downTo 6).map { "p$it" }, Library.of(report) { null }.top.map { it.key })
    }

    @Test fun chipsWrapIntoEvenLines() {
        // Four then one, left to fill each line.
        assertEquals(listOf(3, 2), balancedLines(listOf(90, 126, 98, 113, 109), 8, 455))
        assertEquals(listOf(4), balancedLines(listOf(90, 126, 98, 113), 8, 455))
        assertEquals(listOf(2, 2, 2), balancedLines(List(6) { 100 }, 10, 215))
        // One wider than the line has it to itself.
        assertEquals(listOf(1, 1, 1), balancedLines(listOf(50, 300, 50), 8, 200))
        assertEquals(listOf(1, 1, 1), balancedLines(listOf(100, 100, 300), 8, 200))
        assertEquals(emptyList<Int>(), balancedLines(emptyList(), 8, 200))
    }

    @Test fun httpIsUsedOnlyWhenAllowed() {
        for (u in listOf("http://192.168.1.20:8080/", "HTTP://romm.local/", " http://romm.local", "romm.local", "")) {
            assertFalse(u, app.rommsync.data.mayUse(u, allowHttp = false))
            assertTrue(u, app.rommsync.data.mayUse(u, allowHttp = true))
        }
        assertTrue(app.rommsync.data.mayUse("https://romm.example.com/", allowHttp = false))
        assertTrue(app.rommsync.data.mayUse("HTTPS://romm.example.com/", allowHttp = false))
    }

    @Test fun aSaveOnRommGoesByItsNameOnADevice() {
        fun name(f: String, e: String?) = app.rommsync.data.savedName(f, e)
        assertEquals("BCUS98111-AUTOSAVE", name("BCUS98111-AUTOSAVE [2026-12-23_13-15-22-450].zip", "ps3-savedata"))
        assertEquals("0100152000022000_device", name("0100152000022000_device [2026-12-23_13-15-22].zip", "switch-savedata"))
        assertEquals("Metroid Fusion (USA).srm", name("Metroid Fusion (USA) [2026-12-23 13-15-22].srm", "mGBA"))
        // Tags that aren't RomM's date stay, as does a zip that isn't a save folder's.
        assertEquals("Game [v1.2] [2026].zip", name("Game [v1.2] [2026].zip", null))
        assertEquals("[2026-12-23_13-15-22-450]", name("[2026-12-23_13-15-22-450]", null))
        assertEquals(null, app.rommsync.data.savedBy("ps3-savedata"))
        assertEquals("mGBA", app.rommsync.data.savedBy("mGBA"))
        assertEquals("Save · mGBA", app.rommsync.data.saveKind("mGBA", "autosave"))
        assertEquals("Save", app.rommsync.data.saveKind(null, null))
        assertEquals("Player's save", app.rommsync.data.saveKind("switch-savedata", "autosave"))
        assertEquals("Device save · shared by all players", app.rommsync.data.saveKind("switch-savedata", "device"))
        assertEquals("Save · BCUS98111-AUTOSAVE", app.rommsync.data.saveKind("ps3-savedata", "BCUS98111-AUTOSAVE"))
    }

    @Test fun cardsAreUprightUnlessNearlyAllCoversAreNot() {
        val kept = HashMap<String, Float>()
        fun run() = app.rommsync.ui.LearnedShapes(read = kept::get) { k, v -> kept[k] = v }
        val upright = 2f / 3f
        assertEquals(upright, run().of("snes"))
        // It takes many covers, and shows from the next run on.
        run().let { r ->
            repeat(11) { r.saw("snes", "w$it", 800, 580) }
            r.saw("snes", "w0", 800, 580)
            assertEquals("too few, one of them twice", null, kept["snes"])
            r.saw("snes", "w11", 800, 580)
            assertEquals("not while cards are on the screen", upright, r.of("snes"))
        }
        assertEquals(1.38f, run().of("snes"))
        run().let { r -> repeat(12) { r.saw("psx", "s$it", 800, 800) } }
        assertEquals(1f, run().of("psx"))
        // Boxes a little wider than square.
        run().let { r -> repeat(12) { r.saw("nds", "s$it", 890, 800) } }
        assertEquals(1f, run().of("nds"))
        // A mix stays upright, and so do upright covers of other proportions.
        run().let { r -> repeat(10) { r.saw("gba", "s$it", 800, 800) }; repeat(2) { r.saw("gba", "u$it", 600, 900) } }
        run().let { r -> repeat(20) { r.saw("ps3", "u$it", 870, 1000) } }
        run().let { r -> repeat(20) { r.saw("wii", "u$it", 264, 374) } }
        listOf("gba", "ps3", "wii").forEach { assertEquals(it, null, kept[it]) }
        // Once the covers are upright, so are the cards.
        run().let { r -> repeat(12) { r.saw("psx", "u$it", 600, 900) }; assertEquals(1f, r.of("psx")) }
        assertEquals(upright, run().of("psx"))
    }

    @Test fun aCoverIsOnlyCroppedWhereNextToNothingIsLost() {
        fun fits(w: Int, h: Int, shape: Float) = app.rommsync.ui.fits(w, h, shape)
        assertTrue(fits(800, 800, 1f))
        assertTrue(fits(137, 125, 1f))
        assertTrue(fits(264, 374, 2f / 3f))
        assertTrue("IGDB's", fits(600, 800, 2f / 3f))
        assertFalse(fits(600, 900, 1f))
        assertFalse(fits(800, 800, 5f / 7f))
        assertFalse(fits(800, 580, 1f))
    }

    @Test fun theSavesWidgetSaysWhatMattersMost() {
        fun of(settle: List<String> = emptyList(), start: List<String> = emptyList(), syncing: Boolean = false, at: Long = System.currentTimeMillis(), failed: Int = 0, moved: List<String> = emptyList()) =
            app.rommsync.ui.savesGlance(settle, start, syncing, at, failed, moved, 3).let { listOfNotNull(it.count, it.title, it.detail, it.action).joinToString("|") }
        assertEquals("2|to settle|Kart|Choose what to keep", of(settle = listOf("Kart", "Kart"), start = listOf("Zelda"), failed = 1))
        assertEquals("3|to settle|Kart +1|Choose what to keep", of(settle = listOf("Kart", "Kart", "Zelda"), at = 0))
        assertEquals("Syncing now", of(settle = listOf("Kart"), syncing = true))
        assertEquals("1|didn't sync|See why", of(failed = 1))
        assertEquals("a first sync that failed", "2|didn't sync|See why", of(failed = 2, at = 0))
        assertEquals("1|to start once|Zelda|Then sync again", of(start = listOf("Zelda")))
        assertEquals("as a preview before the first sync finds", "1|to start once|Zelda|Then sync again", of(start = listOf("Zelda"), at = 0))
        assertEquals("Up to date|Synced just now|3 games", of())
        // Settled since: the report still counts it, but only what moved is told.
        assertEquals("Up to date|Synced just now: 1 sent to RomM|3 games", of(moved = app.rommsync.romm.SaveReport(uploaded = 1, conflicts = 1, waiting = 1).moved()))
        assertEquals("Not synced yet|Set it up", of(at = 0))
    }

    @Test fun anAchievementsDayIsTheDevicesOwn() {
        val was = java.util.Locale.getDefault()
        java.util.Locale.setDefault(java.util.Locale.US)
        try {
            fun on(date: String?, hardcore: String? = null) = app.rommsync.data.earnedOn(app.rommsync.romm.RommEarned(date = date, dateHardcore = hardcore), java.time.ZoneId.of("America/New_York"))
            assertEquals("May 1, 2026", on("2026-05-02 01:30:00"))
            assertEquals("May 2, 2026", on(null, "2026-05-02 12:30:00"))
            assertEquals(null, on("soon"))
            assertEquals(null, on(null))
        } finally { java.util.Locale.setDefault(was) }
    }
}
