package app.rommsync.romm

import app.rommsync.jobs.Jobs
import io.ktor.http.ContentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.request.uri
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Save Sync of save folders (Eden, Peanuts and the like): zipped up and down. */
class FolderSaveSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Settings : RommSettings {
        override var rommUrl: String? = null
        override var rommToken: String? = null
        override var rommUser: String? = null
        override var rommFolders: Map<String, String> = emptyMap()
        override var rommDeviceId: String? = null
        override var saveSyncAuto = true
        override val rommClientId = "test-client"
    }

    private class FakeRomm {
        @Volatile var ops = "[]"
        @Volatile var has = "[]"
        val negotiations = CopyOnWriteArrayList<String>()
        val uploads = CopyOnWriteArrayList<Pair<String, String>>()
        @Volatile var saveContent = ByteArray(0)
        /** What was asked of saves' content, and which were confirmed as in place. */
        val downloads = CopyOnWriteArrayList<String>()
        val confirmed = CopyOnWriteArrayList<String>()

        fun start(): EmbeddedServer<*, *> = embeddedServer(CIO, port = 0) {
            routing {
                get("/api/heartbeat") { call.respondText("""{"SYSTEM": {"VERSION": "5.5.2"}}""", ContentType.Application.Json) }
                get("/api/users/me") { call.respondText("""{"id": 1, "username": "tester"}""", ContentType.Application.Json) }
                get("/api/platforms") { call.respondText("""[{"id": 8, "slug": "switch", "fs_slug": "switch", "name": "Nintendo Switch"}, {"id": 1, "slug": "gba", "fs_slug": "gba", "name": "Game Boy Advance"}]""", ContentType.Application.Json) }
                get("/api/roms") {
                    call.respondText("""{"items": [
                        {"id": 76, "platform_id": 8, "fs_name": "Mario Kart 8 Deluxe [0100152000022000][v0].nsp", "fs_path": "roms/switch", "fs_size_bytes": 3},
                        {"id": 10, "platform_id": 1, "fs_name": "Game.gba", "fs_path": "roms/gba", "fs_size_bytes": 4}], "total": 2}""", ContentType.Application.Json)
                }
                get("/api/devices") { call.respondText("[]", ContentType.Application.Json) }
                post("/api/sync/negotiate") {
                    negotiations += call.receiveText()
                    call.respondText("""{"session_id": 7, "operations": $ops, "total_upload": 0, "total_download": 0, "total_conflict": 0, "total_no_op": 0, "total_delete": 0}""", ContentType.Application.Json)
                }
                post("/api/sync/sessions/{id}/complete") { call.respondText("{}", ContentType.Application.Json) }
                post("/api/saves") {
                    uploads += call.request.uri to String(call.receiveChannel().toByteArray(), Charsets.ISO_8859_1)
                    call.respondText("""{"id": 500, "rom_id": 76, "file_name": "0100152000022000.zip"}""", ContentType.Application.Json)
                }
                get("/api/saves") { call.respondText(has, ContentType.Application.Json) }
                get("/api/saves/{id}/content") { downloads += call.request.uri; call.respondBytes(saveContent) }
                post("/api/saves/{id}/downloaded") { confirmed += call.parameters["id"]!!; call.respondText("{}", ContentType.Application.Json) }
                put("/api/devices/{id}") { call.respondText("{}", ContentType.Application.Json) }
            }
        }.start()
    }

    private val romm = FakeRomm()
    private lateinit var server: EmbeddedServer<*, *>
    private val settings = Settings()
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private lateinit var saves: SaveSync
    private var playing: Int? = null
    private lateinit var backups: File
    private var saveFolders = emptyList<File>()
    private var recomps = emptyMap<Int, String>()
    /** The folders picked. */
    private var apps = emptyMap<String, String>()
    private fun files(pkg: String) = File(tmp.root, "Android/data/$pkg/files").apply { mkdirs() }.path
    /** Peanuts' folder set to its Saves folder, or to [to]. */
    private fun useShared(to: File = shared.parentFile) { apps = apps + ("Peanuts" to to.path) }
    private val shared get() = File(tmp.root, "ROMs/switch/Saves/$tid")
    private val tid = "0100152000022000"
    private val peanuts get() = File(tmp.root, "Android/data/dev.nxnative.android.peanuts/files/saves/$tid")
    private val eden get() = File(tmp.root, "Android/data/dev.eden.eden_emulator.nightly/files/nand/user/save/0000000000000000/27962C9B5263E0FF19C173FF3E0F9E00/$tid")

    @Before fun setUp() {
        server = romm.start()
        val url = "http://127.0.0.1:${runBlocking { server.engine.resolvedConnectors().first().port }}"
        File(tmp.root, "ROMs/switch").mkdirs()
        File(tmp.root, "ROMs/switch/Mario Kart 8 Deluxe [0100152000022000][v0].nsp").writeText("nsp")
        backups = File(tmp.root, "backups")
        apps = mapOf("Peanuts" to files("dev.nxnative.android.peanuts"), "Eden" to files("dev.eden.eden_emulator.nightly"))
        val roots = { listOf(File(tmp.root, "ROMs")) }
        val remote = RemoteLibrary(settings, roots, FolderPullDestination(roots), MemoryHashes(), jobs, tmp.newFolder("cache"), "Nova", "1.0", recomps = { _, _ -> recomps })
        remote.connectWithToken(url, "tok")
        settings.rommDeviceId = "dev1"
        saves = SaveSync(remote, { saveFolders }, settings, MemorySaveStore(), jobs, backups, "Nova", "1.0",
            volumes = { listOf(tmp.root) }, staging = tmp.newFolder("staging"), appFolders = { AppFolders(apps) }, playing = { it == playing })
    }

    @After fun tearDown() { server.stop(0, 0) }

    private fun run(id: Long): String? = runBlocking {
        withTimeout(10_000) { while (jobs.list.value.first { it.id == id }.state.let { it == "waiting" || it == "running" }) kotlinx.coroutines.delay(20) }
        val j = jobs.list.value.first { it.id == id }
        assertEquals(j.message, "done", j.state)
        j.message
    }

    private fun write(dir: File, name: String, text: String, at: Long) = File(dir, name).apply { parentFile.mkdirs(); writeText(text); setLastModified(at) }

    private fun op(action: String, saveId: Int? = 77, slot: String = "autosave", serverHash: String? = null) =
        """{"action": "$action", "rom_id": 76, "save_id": ${saveId ?: "null"}, "file_name": "$tid.zip", "slot": "$slot", "emulator": "switch-savedata", "reason": "", "server_updated_at": "2026-12-01T10:00:00+00:00", "server_content_hash": ${serverHash?.let { "\"$it\"" } ?: "null"}}"""

    private fun zipOf(vararg files: Pair<String, String>) = ByteArrayOutputStream().also { b ->
        ZipOutputStream(b).use { z -> for ((n, t) in files) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }.toByteArray()

    @Test fun aSaveGoesUpAsAZip() {
        write(peanuts, "userdata.dat", "played today", 1_800_000_000_000)
        romm.ops = "[${op("upload", saveId = null)}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
        val sent = romm.negotiations.single()
        assertTrue(sent, sent.contains("\"file_name\":\"$tid.zip\"") && sent.contains("\"emulator\":\"switch-savedata\"") && sent.contains("\"rom_ids\":[76]"))
        val (uri, body) = romm.uploads.single()
        assertTrue(uri, uri.contains("rom_id=76") && uri.contains("emulator=switch-savedata") && uri.contains("slot=autosave"))
        // The zip's file names are stored plainly; their contents are compressed.
        assertTrue(body.contains("filename=\"$tid.zip\"") && body.contains("userdata.dat"))
    }

    @Test fun separateSavesOfTwoAppsAreLeftAlone() {
        write(eden, "userdata.dat", "in eden", 1_700_000_000_000)
        write(peanuts, "userdata.dat", "in peanuts", 1_800_000_000_000)
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        // RomM isn't told of either, so it offers its own.
        romm.ops = "[${op("download", serverHash = "bb")}]"
        run(saves.preview())
        assertEquals(emptyList<PlannedSave>(), saves.state.value.preview)
        assertEquals("Saves are up to date", run(saves.sync()))
        assertTrue(!romm.negotiations.last().contains("$tid.zip") && romm.downloads.isEmpty() && romm.uploads.isEmpty())
        assertEquals(emptyList<SaveConflict>(), saves.state.value.conflicts)
        assertEquals(setOf(eden.path, peanuts.path), saves.state.value.unmatched.filter { it.reason.contains("Peanuts and Eden have separate saves") }.map { it.path }.toSet())
        assertEquals("in eden", File(eden, "userdata.dat").readText())
        assertEquals("in peanuts", File(peanuts, "userdata.dat").readText())
    }

    @Test fun aConflictIsntSettledOnceAnotherAppHasASaveToo() {
        write(peanuts, "userdata.dat", "in peanuts", 1_800_000_000_000)
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download", serverHash = "bb")}]"
        run(saves.sync())
        val id = saves.state.value.conflicts.single().id
        write(eden, "userdata.dat", "in eden", 1_700_000_000_000)
        assertTrue(failed(saves.keepRomm(id)).contains("separate saves"))
        assertTrue(failed(saves.keepDevice(id)).contains("separate saves"))
        assertTrue(romm.uploads.isEmpty() && romm.downloads.isEmpty())
        assertEquals("in peanuts", File(peanuts, "userdata.dat").readText())
        run(saves.sync())
        assertEquals(emptyList<SaveConflict>(), saves.state.value.conflicts)
    }

    @Test fun aDeviceSaveIsntPutBesideOneOfTwoSeparateSaves() {
        write(eden, "userdata.dat", "in eden", 1_700_000_000_000)
        write(peanuts, "userdata.dat", "in peanuts", 1_800_000_000_000)
        romm.saveContent = zipOf("rp.dat" to "device data")
        romm.ops = "[${op("download", slot = "device")}]"
        assertEquals("Saves are up to date", run(saves.sync()))
        assertTrue(romm.downloads.isEmpty() && !File(peanuts.parentFile, "${tid}_device").exists())
    }

    @Test fun anEmptyFolderInAnotherAppDoesntMatter() {
        write(peanuts, "userdata.dat", "in peanuts", 1_800_000_000_000)
        eden.mkdirs()
        romm.ops = "[${op("upload", saveId = null)}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
        assertEquals(emptyList<UnmatchedSave>(), saves.state.value.unmatched)
        assertTrue(eden.list()!!.isEmpty())
    }

    @Test fun twoAppsSetToTheSameFolderShareItsSave() {
        // Peanuts' Saves folder is the one Eden's user has its saves in.
        useShared(eden.parentFile)
        write(eden, "userdata.dat", "shared", 1_800_000_000_000)
        romm.ops = "[${op("upload", saveId = null)}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
        assertEquals(1, Regex("\"file_name\"").findAll(romm.negotiations.single()).count())
        assertEquals(emptyList<UnmatchedSave>(), saves.state.value.unmatched)
        assertTrue(saves.isSynced(eden))
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download", serverHash = "bb")}]"
        assertEquals("1 brought from RomM", run(saves.sync()))
        assertEquals("from romm", File(eden, "userdata.dat").readText())
    }

    @Test fun rommsSaveFillsAnEmptySaveFolder() {
        peanuts.mkdirs()
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download")}]"
        assertEquals("1 brought from RomM", run(saves.sync()))
        assertEquals("from romm", File(peanuts, "userdata.dat").readText())
        assertTrue("nothing to back up in empty folders", !backups.exists() || backups.walkTopDown().none { it.isFile })
    }

    @Test fun aSwitchSaveDoesntKeepRetroArchsFromANewDevice() {
        write(peanuts, "userdata.dat", "mine", 1_800_000_000_000)
        File(tmp.root, "ROMs/gba").mkdirs(); File(tmp.root, "ROMs/gba/Game.gba").writeText("game")
        saveFolders = listOf(File(tmp.root, "RetroArch/saves").apply { mkdirs() })
        romm.has = """[{"id": 5, "rom_id": 10, "file_name": "Game.srm", "slot": "autosave", "emulator": "mGBA", "content_hash": "x", "updated_at": "2026-12-01T00:00:00Z"}]"""
        romm.ops = """[{"action": "download", "rom_id": 10, "save_id": 5, "file_name": "Game.srm", "slot": "autosave", "emulator": "mGBA", "server_content_hash": "x"}]"""
        romm.saveContent = "from romm".toByteArray()
        assertEquals("1 brought from RomM", run(saves.sync()))
        assertEquals("from romm", File(saveFolders.single(), "Game.srm").readText())
        assertTrue(romm.negotiations.toString(), romm.negotiations.any { it.contains("\"emulators\":[\"mGBA\"]") && it.contains("\"rom_ids\":[10]") })
        // It's in no core's folder, and RomM isn't sent back what it gave.
        romm.ops = """[{"action": "upload", "rom_id": 10, "file_name": "Game.srm", "slot": "autosave"}]"""
        run(saves.sync())
        assertEquals(emptyList<Any>(), romm.uploads.toList())
    }

    @Test fun aSaveFolderStaysWhenRommDeletedItsCopy() {
        write(peanuts, "userdata.dat", "mine", 1_800_000_000_000)
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        romm.ops = "[${op("delete")}]"
        run(saves.sync())
        assertEquals("mine", File(peanuts, "userdata.dat").readText())
    }

    @Test fun watchingKnowsASyncedFolder() {
        write(peanuts, "userdata.dat", "new", 1_800_000_000_000)
        write(peanuts, "more.dat", "more", 1_800_000_000_000)
        assertEquals(setOf(peanuts.path), saves.watchedFiles().keys)
        assertTrue(peanuts in saves.watchedFolders())
        assertTrue(!saves.isSynced(peanuts))
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        assertTrue(saves.isSynced(peanuts))
        val before = saves.watchedFiles()
        File(peanuts, "more.dat").delete()
        assertTrue("a file deleted in it is a change", saves.watchedFiles()[peanuts.path] != before[peanuts.path])
        assertTrue(!saves.isSynced(peanuts))
    }

    @Test fun aGamePlayedBeforeItsSaveCameHasTwoConflictsThatSayWhy() {
        // Its own save and its device save, played here before RomM's ever came. The newest is here, or on RomM.
        write(peanuts, "userdata.dat", "played here", 1_800_000_000_000)
        write(File(peanuts.parentFile, "${tid}_device"), "rp.dat", "ghost here", 1_800_000_000_000)
        romm.ops = "[${op("upload", serverHash = "aa")}, ${op("download", saveId = 78, slot = "device", serverHash = "bb")}]"
        run(saves.preview())
        assertEquals(List(2) { "conflict" to SaveSync.NEVER_SYNCED }, saves.state.value.preview!!.map { it.action to it.reason })
        assertEquals("2 conflicts to settle", run(saves.sync()))
        val cs = saves.state.value.conflicts
        assertEquals(listOf(SaveSync.NEVER_SYNCED, SaveSync.NEVER_SYNCED), cs.map { it.reason })
        assertEquals(listOf("autosave", "device"), cs.map { it.slot })
        assertEquals("played here", File(peanuts, "userdata.dat").readText())
        assertTrue(romm.uploads.isEmpty())
    }

    @Test fun aSaveInASlotNoFolderHasYetGoesBesideTheGame() {
        write(peanuts, "userdata.dat", "mine", 1_800_000_000_000)
        romm.saveContent = zipOf("rp.dat" to "device data")
        romm.ops = "[${op("upload", saveId = null)}, ${op("download", slot = "device")}]"
        assertEquals("1 sent to RomM, 1 brought from RomM", run(saves.sync()))
        assertEquals("device data", File(peanuts.parentFile, "${tid}_device/rp.dat").readText())
    }

    @Test fun aGameWithOnlyItsRecompHereSyncsItsSaveToo() {
        File(tmp.root, "ROMs/switch/Mario Kart 8 Deluxe [0100152000022000][v0].nsp").delete()
        val nup = File(tmp.root, "ROMs/switch/Recomps/$tid/Mario Kart 8 Deluxe.nup").apply { parentFile!!.mkdirs(); writeText("nup") }
        write(peanuts, "userdata.dat", "mine", 1_800_000_000_000)
        romm.ops = "[${op("upload", saveId = null)}]"
        // Without knowing of it, there's no game here to sync.
        val id = saves.sync()
        assertEquals("failed", runBlocking { withTimeout(10_000) { jobs.list.first { l -> l.any { it.id == id && it.state !in setOf("waiting", "running") } } } }.first { it.id == id }.state)
        recomps = mapOf(76 to nup.path)
        assertEquals("1 sent to RomM", run(saves.sync()))
    }

    @Test fun aSaveForAGameNoAppHasStartedWaits() {
        // Its save and its device save: one game to start, not two.
        romm.ops = "[${op("download")}, ${op("download", slot = "device")}]"
        File(tmp.root, "Android/data/dev.nxnative.android.peanuts/files/saves").mkdirs()
        // Eden has a save of another game, so RomM is asked about Switch saves at all.
        write(File(eden.parentFile, "01001F5010DFA000"), "x.dat", "other", 1_800_000_000_000)
        // A preview says so already.
        run(saves.preview())
        assertEquals(listOf(76), saves.state.value.waiting.map { it.romId })
        assertEquals("1 game to start once first", run(saves.sync()))
        assertEquals(listOf(76), saves.state.value.waiting.map { it.romId })
        assertEquals(0, saves.state.value.report!!.failed)
        assertEquals(emptyList<String>(), saves.state.value.report!!.errors)
        assertTrue(!peanuts.exists())
        // Started since: its save folder is there, and gets the save.
        peanuts.mkdirs()
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download")}]"
        assertEquals("1 brought from RomM", run(saves.sync()))
        assertEquals(emptyList<WaitingSave>(), saves.state.value.waiting)
    }

    @Test fun waitingGamesAreOfTheRommTheyWereFoundOn() {
        File(tmp.root, "Android/data/dev.nxnative.android.peanuts/files/saves").mkdirs()
        write(File(eden.parentFile, "01001F5010DFA000"), "x.dat", "other", 1_800_000_000_000)
        romm.ops = "[${op("download")}]"
        run(saves.sync())
        assertEquals(1, saves.waitingIn(saves.state.value).size)
        settings.rommUser = "someone else"
        assertEquals(0, saves.waitingIn(saves.state.value).size)
    }

    @Test fun aSaveThatFitsNoFolderOfAStartedGameIsntWaiting() {
        write(peanuts, "userdata.dat", "mine", 1_800_000_000_000)
        romm.ops = "[${op("download", slot = "slot9")}]"
        run(saves.sync())
        assertEquals(emptyList<WaitingSave>(), saves.state.value.waiting)
        assertTrue(saves.state.value.report!!.errors.single().contains("no folder here for RomM's save"))
    }

    @Test fun oneGamesSaveFoldersAreFoundAsAmongAll() {
        write(eden, "userdata.dat", "eden's", 1_800_000_000_000)
        File(peanuts.parentFile, "0100F2C0115B6000").mkdirs()
        apps = apps + ("ARMSX3" to files("com.armsx3"))
        val god = File(tmp.root, "ROMs/xbox360/4D5307E6").apply { mkdirs() }
        write(File(tmp.root, "Android/data/com.armsx3/files/config/dev_hdd0/home/00000001/savedata/BCUS98111-AUTOSAVE"), "SAVE", "x", 1_700_000_000_000)
        fun game(folder: String, name: String, id: Int?, dir: Boolean = false) = RemoteGame(folder, name = name, path = File(tmp.root, "ROMs/$folder/$name").path, isDir = dir, romId = id)
        val report = RemoteReport(
            0,
            listOf(RemotePlatform(8, "switch", "Nintendo Switch", 0, "switch"), RemotePlatform(9, "xbox360", "Xbox 360", 0, "xbox360"), RemotePlatform(10, "ps3", "PlayStation 3", 0, "ps3")),
            listOf(game("switch", "Mario Kart 8 Deluxe [$tid][v0].nsp", 76), game("xbox360", god.name, 40, dir = true), game("ps3", "God of War III [BCUS98111].iso", 30), game("gba", "Game.gba", 10)), emptyList(),
        )
        val all = saves.scan(report).first
        assertEquals(setOf(76, 30), all.map { it.romId }.toSet())
        for (id in listOf(76, 40, 30, 10, 99)) assertEquals(all.filter { it.romId == id }, saves.scanGame(report, id))
    }

    @Test fun twoProfilesOfOneAppAreLeftAlone() {
        write(eden, "userdata.dat", "user one", 1_700_000_000_000)
        write(File(eden.parentFile.parentFile, "11111111111111111111111111111111/$tid"), "userdata.dat", "user two", 1_800_000_000_000)
        romm.ops = "[]"
        run(saves.sync())
        assertTrue(romm.negotiations.single().let { !it.contains("$tid.zip") })
        assertEquals(2, saves.state.value.unmatched.count { it.reason.contains("several profiles") })
        assertEquals("user one", File(eden, "userdata.dat").readText())
    }

    // ------------------------------------------------------------------ Peanuts' Saves folder

    private fun failed(id: Long): String = runBlocking {
        withTimeout(10_000) { jobs.list.first { l -> l.any { it.id == id && it.state !in setOf("waiting", "running") } } }.first { it.id == id }.also { assertEquals(it.message, "failed", it.state) }.message.orEmpty()
    }

    @Test fun peanutsSavesFolderIsSyncedInPlaceOfItsOldCopy() {
        write(peanuts, "userdata.dat", "left behind", 1_700_000_000_000)
        write(File(peanuts.parentFile, "${tid}_device"), "rp.dat", "left behind", 1_700_000_000_000)
        useShared()
        write(shared, "userdata.dat", "played", 1_800_000_000_000)
        write(File(shared.parentFile, "${tid}_user_00000000000000000000000000000001"), "userdata.dat", "another user", 1_900_000_000_000)
        File(shared.parentFile, "$tid.lock").writeText("")
        File(shared.parentFile, "$tid.work").mkdirs()
        romm.saveContent = zipOf("rp.dat" to "from romm")
        romm.ops = "[${op("upload", saveId = null)}, ${op("download", saveId = 78, slot = "device")}]"
        assertEquals("1 sent to RomM, 1 brought from RomM", run(saves.sync()))
        assertEquals(1, Regex("\"file_name\"").findAll(romm.negotiations.single()).count())
        assertEquals("from romm", File(shared.parentFile, "${tid}_device/rp.dat").readText())
        assertEquals("left behind", File(peanuts, "userdata.dat").readText())
        assertEquals("left behind", File(peanuts.parentFile, "${tid}_device/rp.dat").readText())
        assertEquals(emptyList<UnmatchedSave>(), saves.state.value.unmatched)
    }

    @Test fun anUnfinishedPeanutsSaveWaitsWithAllOfItsGame() {
        useShared()
        write(shared, "userdata.dat", "half", 1_800_000_000_000)
        write(eden, "userdata.dat", "eden's", 1_700_000_000_000)
        val marker = File(shared.parentFile, "${tid}_device.pend1").apply { writeText("x") }
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download")}, ${op("download", saveId = 78, slot = "device")}]"
        run(saves.sync())
        assertEquals("half", File(shared, "userdata.dat").readText())
        assertEquals("eden's", File(eden, "userdata.dat").readText())
        assertTrue(romm.downloads.isEmpty() && !File(shared.parentFile, "${tid}_device").exists())
        assertEquals(emptyList<WaitingSave>(), saves.state.value.waiting)
        assertTrue(saves.state.value.report!!.errors.single().contains("hasn't finished writing"))
        // Also while the save itself is gone, between the two halves of the swap.
        shared.deleteRecursively()
        run(saves.sync())
        assertTrue(romm.downloads.isEmpty() && !shared.exists())
        marker.delete()
        write(shared, "userdata.dat", "whole", 1_800_000_000_000)
        eden.deleteRecursively()
        romm.ops = "[${op("upload", saveId = null)}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
    }

    @Test fun aMissingSavesFolderLeavesPeanutsAlone() {
        write(peanuts, "userdata.dat", "maybe old", 1_800_000_000_000)
        useShared(File(tmp.root, "card/Saves"))
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download")}]"
        assertTrue(failed(saves.sync()).contains("card/Saves"))
        assertEquals("maybe old", File(peanuts, "userdata.dat").readText())
        assertTrue(romm.downloads.isEmpty())
        // Without an old copy, there's no telling which games have a save there: none is said to need starting.
        peanuts.deleteRecursively()
        // Nor is another app's save synced: the one in the folder may be newer.
        write(eden, "userdata.dat", "old in eden", 1_700_000_000_000)
        failed(saves.sync())
        assertEquals(emptyList<WaitingSave>(), saves.state.value.waiting)
        assertEquals("old in eden", File(eden, "userdata.dat").readText())
        assertTrue(!romm.negotiations.last().contains("$tid.zip") && romm.downloads.isEmpty())
        run(saves.preview())
        assertEquals(listOf("keep"), saves.state.value.preview!!.map { it.action })
    }

    @Test fun aConflictFromBeforeTheSavesFolderIsntSettledOnTheOldCopy() {
        write(peanuts, "userdata.dat", "old", 1_700_000_000_000)
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download", serverHash = "bb")}]"
        run(saves.sync())
        write(shared, "userdata.dat", "old", 1_700_000_000_000)
        useShared()
        assertTrue(failed(saves.keepRomm(saves.state.value.conflicts.single().id)).contains("Sync again"))
        run(saves.sync())
        assertEquals(shared.path, saves.state.value.conflicts.single().localPath)
        run(saves.keepRomm(saves.state.value.conflicts.single().id))
        assertEquals("from romm", File(shared, "userdata.dat").readText())
        assertEquals("old", File(peanuts, "userdata.dat").readText())
    }

    @Test fun aConflictInASavesFolderNoLongerUsedIsntSettledThere() {
        useShared()
        write(shared, "userdata.dat", "in the folder", 1_800_000_000_000)
        write(peanuts, "userdata.dat", "own", 1_700_000_000_000)
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download", serverHash = "bb")}]"
        run(saves.sync())
        val id = saves.state.value.conflicts.single().id
        for (now in listOf(null, File(tmp.root, "gone"))) {
            if (now == null) apps = apps - "Peanuts" else useShared(now)
            failed(saves.keepRomm(id))
            failed(saves.keepDevice(id))
        }
        // With the folder out of reach, the conflict stays for when it's back.
        failed(saves.sync())
        assertEquals(id, saves.state.value.conflicts.single().id)
        assertTrue(romm.uploads.isEmpty() && romm.downloads.isEmpty())
        useShared()
        run(saves.keepRomm(id))
        assertEquals("from romm", File(shared, "userdata.dat").readText())
        // RomM's own hash of it is remembered: it isn't brought again, and playing on isn't a conflict.
        romm.ops = "[${op("no_op", serverHash = "bb")}]"
        assertEquals("Saves are up to date", run(saves.sync()))
        write(shared, "userdata.dat", "played on", 1_900_000_000_000)
        romm.ops = "[${op("upload", serverHash = "bb")}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
    }

    // ------------------------------------------------------------------ saves RomM thinks are here

    @Test fun aSaveThatCouldntBeWrittenIsntConfirmedAndSaysWhatToDo() {
        write(peanuts, "userdata.dat", "old", 1_700_000_000_000)
        romm.ops = "[${op("no_op", serverHash = FolderSaves.hash(peanuts))}]"
        run(saves.sync())
        romm.saveContent = zipOf("userdata.dat" to "from romm")
        romm.ops = "[${op("download", serverHash = "bb")}]"
        peanuts.setWritable(false)
        try {
            assertTrue(failed(saves.sync()).contains("Set a Saves folder in Peanuts: Settings > Library > Add folder > Saves."))
        } finally { peanuts.setWritable(true) }
        // Nor can a save the game doesn't have yet be made there.
        romm.ops = "[${op("download", slot = "device", serverHash = "cc")}]"
        peanuts.parentFile.setWritable(false)
        try { assertTrue(failed(saves.sync()).contains("Set a Saves folder in Peanuts")) } finally { peanuts.parentFile.setWritable(true) }
        romm.downloads.removeAt(1)
        romm.ops = "[${op("download", serverHash = "bb")}]"
        assertTrue(romm.downloads.single(), romm.downloads.single().contains("device_id=dev1") && romm.downloads.single().contains("optimistic=false"))
        assertTrue(romm.confirmed.isEmpty())
        assertEquals("old", File(peanuts, "userdata.dat").readText())
        assertEquals("1 brought from RomM", run(saves.sync()))
        assertEquals(listOf("77"), romm.confirmed.toList())
    }

    @Test fun aSaveRommWronglyThinksIsHereIsBroughtOnce() {
        write(peanuts, "userdata.dat", "old", 1_700_000_000_000)
        romm.ops = "[${op("no_op", serverHash = FolderSaves.hash(peanuts))}]"
        run(saves.sync())
        romm.saveContent = zipOf("userdata.dat" to "missed")
        romm.ops = "[${op("no_op", serverHash = "bb")}]"
        assertEquals("1 brought from RomM", run(saves.sync()))
        assertEquals("missed", File(peanuts, "userdata.dat").readText())
        // RomM's hash is one this app doesn't get: it isn't brought again and again.
        assertEquals("Saves are up to date", run(saves.sync()))
        assertEquals(1, romm.downloads.size)
    }

    @Test fun aDifferentSaveNeverSyncedIsntCalledUpToDate() {
        write(peanuts, "userdata.dat", "mine", 1_700_000_000_000)
        romm.ops = "[${op("no_op", serverHash = "bb")}]"
        assertEquals("1 conflict to settle", run(saves.sync()))
        assertEquals("mine", File(peanuts, "userdata.dat").readText())
    }

    @Test fun aPickedFolderIsUsedAtAnyLevelAndOneThatsMissingHoldsTheOthers() {
        val picked = File(tmp.root, "Eden")
        val user = "nand/user/save/0000000000000000/27962C9B5263E0FF19C173FF3E0F9E00"
        write(File(picked, "$user/$tid"), "userdata.dat", "picked", 1_800_000_000_000)
        for (level in listOf("", "nand", "nand/user/save", "nand/user/save/0000000000000000")) {
            val found = FolderSaves.find(AppFolders(mapOf("Eden" to File(picked, level).path)))
            assertEquals(level, listOf(File(picked, "$user/$tid").path), found.map { it.dir.path })
        }
        write(peanuts, "userdata.dat", "older", 1_700_000_000_000)
        val gone = FolderSaves.find(AppFolders(apps + ("Eden" to File(tmp.root, "gone").path)))
        assertEquals(listOf(Held.AWAY), gone.map { it.held })
    }

    @Test fun aPlatformsFolderIsUsedForAllItsApps() {
        val picked = File(tmp.root, "Picked")
        val user = "nand/user/save/0000000000000000/27962C9B5263E0FF19C173FF3E0F9E00"
        // Set when only Citron was here: Peanuts' layout is looked for too, and a save Eden could also have written stays Citron's.
        val set = AppFolders(mapOf("Citron" to picked.path))
        write(File(picked, "$user/$tid"), "userdata.dat", "citron's", 1_800_000_000_000)
        assertEquals(listOf("Citron"), FolderSaves.find(set).map { it.app })
        File(picked, "nand").deleteRecursively()
        write(File(picked, "saves/$tid"), "userdata.dat", "peanuts'", 1_800_000_000_000)
        assertEquals(listOf("Peanuts"), FolderSaves.find(set).map { it.app })
        // Picked when each app had its own: each is looked in, for the saves of either.
        val other = File(tmp.root, "Other")
        write(File(other, "$user/$tid"), "userdata.dat", "eden's", 1_800_000_000_000)
        val two = FolderSaves.find(AppFolders(mapOf("Citron" to picked.path, "Peanuts" to other.path)))
        assertEquals(setOf(File(picked, "saves/$tid"), File(other, "$user/$tid")), two.map { it.dir }.toSet())
        assertEquals("another platform's isn't", emptyList<File>(), set.of(FolderSaves.apps.first { it.name == "Bananative" }))
    }

    @Test fun edensFolderIsReadTheSameAtAnyLevelAlsoWithPeanutsSavingInIt() {
        val picked = File(tmp.root, "Eden")
        val users = "nand/user/save/0000000000000000"
        val user = "$users/27962C9B5263E0FF19C173FF3E0F9E00"
        val device = "$users/${"0".repeat(32)}"
        write(File(picked, "$user/$tid"), "userdata.dat", "player's", 1_800_000_000_000)
        write(File(picked, "$device/$tid"), "rp.dat", "device's", 1_800_000_000_000)
        write(File(picked, "$user/0100000000010000_device"), "rp.dat", "peanuts' device save", 1_800_000_000_000)
        val all = setOf("$user/$tid autosave", "$device/$tid device", "$user/0100000000010000_device device")
        fun found(level: String) = FolderSaves.find(AppFolders(mapOf("Eden" to File(picked, level).path)))
        fun List<FolderSave>.named() = map { "${it.dir.relativeTo(picked).invariantSeparatorsPath} ${it.slot}" }
        for (level in listOf("", users, user)) {
            assertEquals(level, all, found(level).named().toSet())
            assertTrue(level, FolderSaves.folders(AppFolders(mapOf("Eden" to File(picked, level).path))).contains(File(picked, "$device/$tid")))
        }
        assertEquals("the device saves' own folder has no player's", listOf("$device/$tid device"), found(device).named())
        // Peanuts was stopped while replacing the save.
        File(picked, "$user/$tid.pend1").writeText("")
        for (level in listOf("", users, user)) assertEquals(level, Held.UNFINISHED, found(level).first { it.dir == File(picked, "$user/$tid") }.held)
    }

    @Test fun onlyFoldersThatWerePickedAreLookedIn() {
        write(eden, "userdata.dat", "eden's", 1_800_000_000_000)
        write(peanuts, "userdata.dat", "peanuts'", 1_700_000_000_000)
        write(shared, "userdata.dat", "in a Saves folder", 1_900_000_000_000)
        apps = apps - "Eden"
        romm.ops = "[${op("upload", saveId = null)}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
        assertEquals("eden's", File(eden, "userdata.dat").readText())
        assertEquals("in a Saves folder", File(shared, "userdata.dat").readText())
        // With none at all, nothing is sent or brought, and no game is said to need starting.
        apps = emptyMap()
        romm.ops = "[${op("download")}]"
        run(saves.sync())
        assertTrue(!romm.negotiations.last().contains("$tid.zip") && romm.downloads.isEmpty())
        assertEquals("peanuts'", File(peanuts, "userdata.dat").readText())
        assertEquals(emptyList<WaitingSave>(), saves.state.value.waiting)
        assertEquals(emptyList<String>(), saves.state.value.report!!.errors)
        assertEquals("Switch 2 is set apart", setOf("switch2", "xbox360", "ps3"), FolderSaves.unset(AppFolders(mapOf("Eden" to "/x"))))
        assertEquals("switch2", FolderSaves.platformOf("switch-2"))
    }

    @Test fun aSaveFolderThatCantBeFinishedYetFailsSoItsTriedAgain() {
        write(peanuts, "new.dat", "from romm", 1_700_000_000_000)
        write(peanuts, "sub/old.dat", "old", 1_700_000_000_000)
        write(peanuts, ".rommsync-swap.json", """{"files":["new.dat"],"times":[1700000000000]}""", 1_750_000_000_000)
        val sub = File(peanuts, "sub")
        sub.setWritable(false)
        org.junit.Assume.assumeFalse("root can", runCatching { File(sub, "x").createNewFile() }.getOrDefault(false))
        try {
            val id = saves.sync()
            runBlocking { withTimeout(10_000) { while (jobs.list.value.first { it.id == id }.state.let { it == "waiting" || it == "running" }) kotlinx.coroutines.delay(20) } }
            val j = jobs.list.value.first { it.id == id }
            assertEquals("failed", j.state)
            assertTrue(j.message, j.message!!.contains("only partly copied"))
        } finally { sub.setWritable(true) }
        run(saves.sync())
        assertEquals(listOf("new.dat"), peanuts.list()!!.toList())
    }

    @Test fun aSaveFolderCutOffHalfWayIsFinishedBeforeItsSynced() {
        write(peanuts, "new.dat", "from romm", 1_700_000_000_000)
        write(peanuts, "old.dat", "old", 1_700_000_000_000)
        write(peanuts, ".rommsync-1", "from romm too", 1_700_000_000_000)
        write(peanuts, ".rommsync-swap.json", """{"files":["new.dat","new2.dat"],"times":[1700000000000,1700000000000]}""", 1_750_000_000_000)
        run(saves.preview())
        assertTrue("a preview changes nothing", File(peanuts, ".rommsync-1").exists())
        assertTrue(saves.state.value.preview!!.single().reason.endsWith("Syncing finishes it."))
        // Half a save isn't sent, nor is anything done to it under an open game.
        playing = 76
        romm.ops = "[${op("upload")}]"
        run(saves.sync())
        assertTrue(File(peanuts, ".rommsync-1").exists())
        assertEquals(0, romm.uploads.size)
        assertTrue(saves.state.value.report!!.errors.single().contains("only partly copied"))
        playing = null
        romm.ops = "[]"
        run(saves.sync())
        assertEquals(setOf("new.dat", "new2.dat"), peanuts.list()!!.toSet())
        assertTrue(romm.negotiations.last().contains(FolderSaves.hash(peanuts)!!))
    }
}
