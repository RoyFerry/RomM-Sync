package app.rommsync.romm

import app.rommsync.jobs.Jobs
import app.rommsync.roms.SaveFiles
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.request.uri
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

class SaveSyncTest {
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

    /** RomM with one GBA game, and whatever sync operations a test sets. */
    private class FakeRomm {
        @Volatile var ops = "[]"
        /** Instead of [ops]: saves RomM has, of which it says what its own negotiation would (see [negotiated]). */
        @Volatile var has: List<RommSave>? = null
        val negotiations = CopyOnWriteArrayList<String>()
        val uploads = CopyOnWriteArrayList<Pair<String, String>>()
        val completed = CopyOnWriteArrayList<String>()
        val devices = CopyOnWriteArrayList<String>()
        var saveContent = "romm save".toByteArray()
        /** Like a token from RomM's device sign-in: it reaches device "dev-token" only. */
        @Volatile var boundTo: String? = null
        /** Answers with [ops] also when it [has] saves. */
        @Volatile var answersOps = false
        @Volatile var listed = """[]"""
        /** Transfers stop part way, saying so by [started], until [go]. */
        @Volatile var hold = false
        /** Downloads stop before their first byte, saying so by [started], until [go]. */
        @Volatile var mute = false
        /** What happens while a save is on its way from here. */
        @Volatile var meanwhile: () -> Unit = {}
        val started = java.util.concurrent.CountDownLatch(1)
        val go = kotlinx.coroutines.CompletableDeferred<Unit>()

        fun start(): EmbeddedServer<*, *> = embeddedServer(CIO, port = 0) {
            routing {
                get("/api/heartbeat") { call.respondText("""{"SYSTEM": {"VERSION": "5.5.2"}}""", ContentType.Application.Json) }
                get("/api/users/me") { call.respondText("""{"id": 1, "username": "tester"}""", ContentType.Application.Json) }
                get("/api/platforms") { call.respondText("""[{"id": 1, "slug": "gba", "fs_slug": "gba", "name": "Game Boy Advance"}]""", ContentType.Application.Json) }
                get("/api/roms") {
                    call.respondText("""{"items": [
                        {"id": 10, "platform_id": 1, "fs_name": "Game.gba", "fs_path": "roms/gba", "fs_size_bytes": 4},
                        {"id": 11, "platform_id": 1, "fs_name": "Other.gba", "fs_path": "roms/gba", "fs_size_bytes": 5}], "total": 2}""", ContentType.Application.Json)
                }
                post("/api/devices") {
                    devices += call.receiveText()
                    call.respondText("""{"device_id": "dev-new"}""", ContentType.Application.Json)
                }
                get("/api/devices") { call.respondText(listed, ContentType.Application.Json) }
                post("/api/sync/negotiate") {
                    val body = call.receiveText()
                    negotiations += body
                    val id = Regex("\"device_id\":\"([^\"]*)\"").find(body)?.groupValues?.get(1)
                    if (boundTo != null && id != null && id != boundTo) return@post call.respondText("""{"detail": "Device with ID $id not found"}""", ContentType.Application.Json, HttpStatusCode.NotFound)
                    if (boundTo == null && id == null) return@post call.respondText("""{"detail": "device_id is required"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                    call.respondText("""{"session_id": ${if (has == null) 7 else negotiations.size}, "operations": ${has?.takeIf { !answersOps }?.let { negotiated(body, it) } ?: ops}, "total_upload": 0, "total_download": 0, "total_conflict": 0, "total_no_op": 0, "total_delete": 0}""", ContentType.Application.Json)
                }
                post("/api/sync/sessions/{id}/complete") {
                    completed += (if (has == null) "" else call.parameters["id"] + " ") + call.receiveText()
                    call.respondText("{}", ContentType.Application.Json)
                }
                post("/api/saves") {
                    if (hold && call.request.queryParameters["rom_id"] == "10") { started.countDown(); go.await() }
                    val body = String(call.receiveChannel().toByteArray())
                    uploads += call.request.uri to body
                    val q = call.request.queryParameters
                    // Dated on the day the tests say it is.
                    val new = RommSave(500 + uploads.size, q["rom_id"]!!.toInt(), "Game.srm", emulator = q["emulator"], slot = q["slot"], contentHash = q["content_hash"], updatedAt = "2027-01-15T08:00:00Z")
                    // As RomM 5.5.2: content it has in the slot, by any emulator, becomes the newest again instead of being added.
                    has?.firstOrNull { q["overwrite"] != "true" && it.romId == new.romId && it.slot == new.slot && it.contentHash == new.contentHash }?.let { old ->
                        val again = old.copy(updatedAt = new.updatedAt)
                        has = has!! - old + again
                        return@post call.respondText(Json.encodeToString(again), ContentType.Application.Json)
                    }
                    if (has != null) { has = has!! + new; return@post call.respondText(Json.encodeToString(new), ContentType.Application.Json) }
                    call.respondText("""{"id": 500, "rom_id": 10, "file_name": "Game.srm"}""", ContentType.Application.Json)
                }
                get("/api/saves") { call.respondText(has?.let { Json.encodeToString(it) } ?: """[{"id": 77, "rom_id": 10, "file_name": "Game.srm", "slot": "autosave", "emulator": "mGBA", "updated_at": "2026-12-01T00:00:00"}]""", ContentType.Application.Json) }
                get("/api/saves/{id}/content") {
                    if (mute) { started.countDown(); go.await() }
                    if (!hold) { meanwhile(); return@get call.respondBytes(saveContent) }
                    call.respondOutputStream(ContentType.Application.OctetStream, contentLength = 8L shl 20) {
                        write(ByteArray(1 shl 20)); flush()
                        started.countDown()
                        go.await()
                        write(ByteArray(7 shl 20))
                    }
                }
                post("/api/saves/{id}/downloaded") { call.respondText("{}", ContentType.Application.Json) }
                put("/api/devices/{id}") { call.respondText("{}", ContentType.Application.Json) }
            }
        }.start()

        /** As RomM 5.5.2 does: the newest save per game and slot, by any of the emulators named, is the one compared. */
        private fun negotiated(body: String, has: List<RommSave>): String {
            val asked = Json.parseToJsonElement(body).jsonObject
            fun JsonObject.text(k: String) = this[k]?.jsonPrimitive?.contentOrNull
            val mine = asked["saves"]!!.jsonArray.map { it.jsonObject }
            val roms = asked["rom_ids"]?.jsonArray?.map { it.jsonPrimitive.int }?.let { l -> l + mine.map { it.text("rom_id")!!.toInt() } }
            val named = asked["emulators"]?.jsonArray?.map { it.jsonPrimitive.content }
            val newest = has.filter { (roms == null || it.romId in roms) && (named == null || it.emulator in named) }.groupBy { it.romId to it.slot }.mapValues { (_, l) -> l.maxBy { it.updatedAt } }
            fun op(action: String, s: RommSave) =
                """{"action": "$action", "rom_id": ${s.romId}, "save_id": ${s.id}, "file_name": "${s.fileName}", "slot": "${s.slot}", "emulator": "${s.emulator}", "server_updated_at": "${s.updatedAt}", "server_content_hash": "${s.contentHash}"}"""
            val compared = mine.map { c ->
                val s = newest[c.text("rom_id")!!.toInt() to c.text("slot")]
                if (s == null) """{"action": "upload", "rom_id": ${c.text("rom_id")}, "file_name": "${c.text("file_name")}", "slot": "${c.text("slot")}", "emulator": ${c["emulator"] ?: "null"}}"""
                else op(if (s.contentHash == c.text("content_hash")) "no_op" else if (c.text("updated_at")!! > s.updatedAt) "upload" else "download", s)
            }
            val here = mine.map { it.text("rom_id")!!.toInt() to it.text("slot") }.toSet()
            return (compared + newest.filterKeys { it !in here }.values.map { op("download", it) }).toString()
        }
    }

    /** A save RomM has. Its content is always "romm save". */
    private fun there(id: Int, emulator: String?, romId: Int = 10, at: String = "2026-12-01T00:00:00Z", name: String = "Game.srm") =
        RommSave(id, romId, name, emulator = emulator, slot = "autosave", contentHash = md5("romm save"), updatedAt = at)

    private val romm = FakeRomm()
    private lateinit var server: EmbeddedServer<*, *>
    private val settings = Settings()
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private lateinit var saves: SaveSync
    private lateinit var savesDir: File
    private var saveFolders = emptyList<File>()
    private var platformFolders = emptyMap<String, List<File>>()
    private lateinit var backups: File
    private var now = 1_800_000_000_000L
    private var ms = 1_000_000L
    private val use = SaveUse { ms }
    private var playing: Int? = null

    @Before fun setUp() {
        server = romm.start()
        val url = "http://127.0.0.1:${runBlocking { server.engine.resolvedConnectors().first().port }}"
        File(tmp.root, "ROMs/gba").mkdirs()
        File(tmp.root, "ROMs/gba/Game.gba").writeText("game")
        File(tmp.root, "ROMs/gba/Other.gba").writeText("other")
        savesDir = File(tmp.root, "RetroArch/saves").apply { mkdirs() }
        File(savesDir, "mGBA").mkdirs()
        backups = File(tmp.root, "backups")
        saveFolders = listOf(savesDir, File(tmp.root, "RetroArch/states").apply { mkdirs() })
        val roots = { listOf(File(tmp.root, "ROMs")) }
        val remote = RemoteLibrary(settings, roots, FolderPullDestination(roots), MemoryHashes(), jobs, tmp.newFolder("cache"), "Nova", "1.0")
        remote.connectWithToken(url, "tok")
        settings.rommDeviceId = "dev1"
        saves = SaveSync(remote, { saveFolders }, settings, MemorySaveStore(), jobs, backups, "Nova", "1.0", clock = { now }, platformFolders = { platformFolders }, use = use, playing = { it == playing })
    }

    @After fun tearDown() { server.stop(0, 0) }

    private fun run(id: Long): String? = runBlocking {
        try {
            withTimeout(10_000) { while (jobs.list.value.first { it.id == id }.state.let { it == "waiting" || it == "running" }) kotlinx.coroutines.delay(20) }
        } catch (e: Exception) { throw AssertionError("job $id: ${jobs.list.value}") }
        val j = jobs.list.value.first { it.id == id }
        assertEquals(j.message, "done", j.state)
        j.message
    }

    private fun save(name: String, text: String, core: String? = "mGBA") =
        File(if (core == null) savesDir else File(savesDir, core), name).apply { parentFile.mkdirs(); writeText(text) }

    private fun op(action: String, slot: String = "autosave", saveId: Int? = 77, serverHash: String? = null, romId: Int = 10) =
        """{"action": "$action", "rom_id": $romId, "save_id": ${saveId ?: "null"}, "file_name": "Game.srm", "slot": "$slot", "emulator": "mGBA", "reason": "", "server_updated_at": "2026-12-01T10:00:00+00:00", "server_content_hash": ${serverHash?.let { "\"$it\"" } ?: "null"}}"""

    private fun md5(s: String) = java.security.MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    @Test fun savesAreTiedToGamesByName() {
        save("Game.srm", "a")
        save("Game.rtc", "clock")
        save("Game.backup-20261127.sav", "old")
        save("Mystery.srm", "?")
        save("Game.srm", "hidden copy", core = ".stversions")
        File(tmp.root, "RetroArch/states/Game.state1").writeText("state")
        val report = run(saves.sync()).let { saves.state.value }
        val sent = romm.negotiations.single()
        assertTrue(sent, sent.contains("\"file_name\":\"Game.srm\"") && sent.contains("\"slot\":\"autosave\"") && sent.contains("\"emulator\":\"mGBA\""))
        assertTrue("a second file of a game gets its own slot", sent.contains("\"slot\":\"autosave.rtc\""))
        assertTrue(sent.contains("\"content_hash\":\"${md5("a")}\""))
        assertTrue(sent, sent.contains("\"rom_ids\":[10,11]") && sent.contains("\"emulators\":[\"mGBA\"]"))
        assertFalse("hidden folders and save states aren't synced", sent.contains("hidden") || sent.contains("state1"))
        assertEquals(setOf("Game.backup-20261127.sav", "Mystery.srm"), report.unmatched.map { File(it.path).name }.toSet())
        assertEquals("""{"operations_completed":0,"operations_failed":0}""", romm.completed.single())
    }

    @Test fun uploadsAndRemembersWhatWasSynced() {
        val f = save("Game.srm", "progress")
        romm.ops = "[${op("upload", saveId = null)}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
        val (uri, body) = romm.uploads.single()
        assertTrue(uri, uri.contains("rom_id=10") && uri.contains("slot=autosave") && uri.contains("emulator=mGBA") && uri.contains("device_id=dev1") && uri.contains("overwrite=false"))
        assertTrue(body, body.contains("filename=\"Game.srm\"") && body.contains("progress"))
        assertEquals(md5("progress"), saves.state.value.records[f.path]!!.hash)
    }

    @Test fun downloadsOverAnUnchangedSaveAfterBackingItUp() {
        val f = save("Game.srm", "old")
        saves.backup(File(tmp.root, "ROMs/gba/Game.gba"), "warmup") // the backups folder may already exist
        // Synced before as "old": only RomM moved on.
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        romm.ops = "[${op("download", serverHash = md5("romm save"))}]"
        assertEquals("1 brought from RomM", run(saves.sync()))
        assertEquals("romm save", f.readText())
        val backup = backups.walkTopDown().single { it.name == "Game.srm" }
        assertEquals("old", backup.readText())
        assertTrue(backup.parentFile.name.endsWith("before-download"))
        assertEquals(SaveSync.parseTime("2026-12-01T10:00:00+00:00"), f.lastModified())
    }

    @Test fun aSaveChangedOnBothSidesBecomesAConflict() {
        val f = save("Game.srm", "old")
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        f.writeText("played here")
        romm.ops = "[${op("download", serverHash = md5("played elsewhere"))}]"
        assertEquals("1 conflict to settle", run(saves.sync()))
        assertEquals("played here", f.readText())
        val c = saves.state.value.conflicts.single()
        assertEquals("Changed on this device and on RomM since the last sync", c.reason)
        assertEquals(f.path, c.localPath)

        // Keep RomM's: this device's goes to the backups.
        run(saves.keepRomm(c.id))
        assertEquals("romm save", f.readText())
        assertTrue(backups.walkTopDown().any { it.name == "Game.srm" && it.readText() == "played here" })
        assertTrue(saves.state.value.conflicts.isEmpty())
    }

    /** Brings RomM's save over "old", which was synced before. */
    private fun bringOver(f: File) {
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        romm.ops = "[${op("download", serverHash = md5("romm save"))}]"
        run(saves.sync())
        assertEquals("romm save", f.readText())
        ms += 60_000
    }

    @Test fun aSaveWrittenWhileRommsIsOnItsWayIsKept() {
        val f = save("Game.srm", "old")
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        romm.ops = "[${op("download", serverHash = md5("romm save"))}]"
        romm.meanwhile = { f.writeText("just played") }
        run(saves.sync())
        assertEquals("just played", f.readText())
        assertTrue(saves.state.value.report!!.errors.single().contains("changed during the sync"))
        romm.meanwhile = {}
        assertEquals("1 conflict to settle", run(saves.sync()))
        assertEquals("just played", f.readText())
    }

    @Test fun whatWasSyncedElsewhereIsntOfThisRomm() {
        save("Game.srm", "mine")
        romm.ops = "[${op("conflict")}]"
        run(saves.sync())
        val s = saves.state.value
        assertEquals(1, saves.ofThisRomm(s).conflicts.size)
        settings.rommUser = "another"
        assertEquals(SaveSyncState(), saves.ofThisRomm(s))
    }

    @Test fun aFirstSaveWrittenWhileRommsIsOnItsWayIsKept() {
        romm.ops = "[${op("download", serverHash = md5("romm save"))}]"
        // The core has saved before, so RomM's goes in its folder.
        val f = File(save("Other.srm", "another").parentFile, "Game.srm")
        romm.meanwhile = { f.writeText("just started") }
        run(saves.sync())
        assertEquals("just started", f.readText())
        assertTrue(saves.state.value.report!!.errors.single().contains("changed during the sync"))
    }

    @Test fun aGameLeftOpenDoesntPutItsOlderSaveOnRomm() {
        val f = save("Game.srm", "old")
        // The game was started, and still is as RomM's save comes.
        use.opened(f.path); use.closed(f.path)
        ms += 60_000
        bringOver(f)
        f.writeText("old and played on")
        use.opened(f.path); use.modified(f.path); use.written(f.path)
        romm.ops = "[${op("upload", serverHash = md5("romm save"))}]"
        val sent = romm.uploads.size
        run(saves.preview())
        assertEquals(listOf("conflict"), saves.state.value.preview!!.map { it.action })
        assertEquals("1 conflict to settle", run(saves.sync()))
        assertEquals(sent, romm.uploads.size)
        assertEquals(SaveSync.OVERWRITTEN, saves.state.value.conflicts.single().reason)
        // Nor once what was seen of it is forgotten.
        use.settled(f)
        run(saves.sync())
        assertEquals(sent, romm.uploads.size)
        run(saves.keepDevice(saves.state.value.conflicts.single().id))
        assertEquals(sent + 1, romm.uploads.size)
        romm.ops = "[${op("upload", serverHash = md5("old and played on"))}]"
        f.writeText("later")
        assertEquals("1 sent to RomM", run(saves.sync()))
    }

    @Test fun aGameStartedOnRommsSaveSendsItsOwn() {
        val f = save("Game.srm", "old")
        use.opened(f.path); use.closed(f.path)
        ms += 60_000
        bringOver(f)
        use.opened(f.path); use.closed(f.path)
        ms += 60_000
        f.writeText("played on from RomM's")
        use.opened(f.path); use.modified(f.path); use.written(f.path)
        romm.ops = "[${op("upload", serverHash = md5("romm save"))}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
    }

    @Test fun theVerySaveRommsReplacedComingBackIsNoProgress() {
        val f = save("Game.srm", "old")
        bringOver(f)
        // Nothing new in between, which doesn't make it forgotten.
        romm.ops = "[${op("no_op", serverHash = md5("romm save"))}]"
        run(saves.sync())
        f.writeText("old")
        romm.ops = "[${op("upload", serverHash = md5("romm save"))}]"
        assertEquals("1 conflict to settle", run(saves.sync()))
    }

    @Test fun aGameBeingPlayedKeepsItsSaveUntilItsLeft() {
        val f = save("Game.srm", "old")
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        romm.ops = "[${op("download", serverHash = md5("romm save"))}]"
        romm.listed = "[]"
        playing = 10
        run(saves.sync(auto = true))
        assertEquals("old", f.readText())
        assertTrue(saves.newOnRomm(RommClient(settings.rommUrl!!, "tok")).isEmpty())
        playing = null
        assertEquals(1, saves.newOnRomm(RommClient(settings.rommUrl!!, "tok")).size)
        run(saves.sync(auto = true))
        assertEquals("romm save", f.readText())
    }

    @Test fun anAndroidGamesDataIsNoEmulatorsSave() {
        val f = save("Game.srm", "mine")
        romm.ops = "[${op("download").replace("mGBA", SaveSync.ANDROID_APP)}, ${op("delete").replace("mGBA", SaveSync.ANDROID_APP)}]"
        assertEquals("Saves are up to date", run(saves.sync()))
        assertEquals("mine", f.readText())
    }

    @Test fun keepingThisDevicesSaveOverwritesRomms() {
        val f = save("Game.srm", "mine")
        romm.ops = "[${op("conflict")}]"
        run(saves.sync())
        run(saves.keepDevice(saves.state.value.conflicts.single().id))
        assertTrue(romm.uploads.last().first.contains("overwrite=true"))
        assertEquals(md5("mine"), saves.state.value.records[f.path]!!.hash)
    }

    @Test fun aConflictWithAnotherAccountIsntSettledOnThisOne() {
        val f = save("Game.srm", "mine")
        romm.ops = "[${op("conflict")}]"
        run(saves.sync())
        val c = saves.state.value.conflicts.single()
        settings.rommUser = "someone else"
        for (id in listOf(saves.keepDevice(c.id), saves.keepRomm(c.id))) {
            runBlocking { withTimeout(10_000) { while (jobs.list.value.first { it.id == id }.state in setOf("waiting", "running")) kotlinx.coroutines.delay(20) } }
            val j = jobs.list.value.first { it.id == id }
            assertEquals("failed", j.state)
            assertTrue(j.message, j.message!!.contains("another server or account"))
        }
        assertTrue(romm.uploads.isEmpty())
        assertEquals("mine", f.readText())
    }

    @Test fun aCoreWithNoFolderGetsOneForItsSave() {
        romm.has = listOf(there(1, "VBA-M"), there(2, "VBA-M", romId = 11, name = "Other.srm"))
        assertEquals("2 brought from RomM", run(saves.sync()))
        assertEquals("romm save", File(savesDir, "VBA-M/Game.srm").readText())
        assertEquals("romm save", File(savesDir, "VBA-M/Other.srm").readText())
        assertEquals(listOf("""1 {"operations_completed":2,"operations_failed":0}"""), romm.completed.toList())
        run(saves.sync())
        assertEquals("then it's asked about as any other", 2, romm.negotiations.size)
        assertEquals(emptyList<SaveConflict>(), saves.state.value.conflicts)
    }

    @Test fun aCoreWithAFolderHereGoesBeforeOneWithout() {
        romm.has = listOf(there(1, "mGBA"), there(2, "VBA-M", at = "2026-12-05T00:00:00Z"))
        run(saves.sync())
        assertTrue(File(savesDir, "mGBA/Game.srm").isFile)
        assertFalse(File(savesDir, "VBA-M").exists())
    }

    @Test fun aPcEmulatorsSaveStaysOnRomm() {
        romm.has = listOf(there(1, "Dolphin"), there(2, "retroarch", romId = 11, name = "Other.srm"), there(3, null, romId = 11, name = "Other.srm"))
        run(saves.sync())
        assertEquals(listOf("mGBA"), savesDir.list()!!.toList())
        assertEquals(1, romm.negotiations.size)
    }

    @Test fun aCoresSaveStillGoesUpWithAnothersNewerOnRomm() {
        // Other's save makes VBA-M a folder here. RomM's newer VBA-M save of Game mustn't be taken for mGBA's.
        val mine = save("Game.srm", "played here")
        romm.has = listOf(there(1, "VBA-M", at = "2027-12-05T00:00:00Z"), there(2, "VBA-M", romId = 11, name = "Other.srm"))
        assertEquals("1 sent, 1 brought from RomM", run(saves.sync()).orEmpty().replace(" to RomM", ""))
        assertFalse("not asked for: the game has a save here", File(savesDir, "VBA-M/Game.srm").exists())
        assertTrue(File(savesDir, "VBA-M/Other.srm").isFile)
        mine.writeText("played on")
        mine.setLastModified(1_800_100_000_000L)
        romm.uploads.clear(); romm.completed.clear()
        run(saves.sync())
        assertEquals("mGBA's went up as mGBA's", listOf("played on"), romm.uploads.filter { it.first.contains("emulator=mGBA") }.map { u -> "played on".takeIf { it in u.second } })
        assertEquals("played on", mine.readText())
        assertEquals("VBA-M's came as its own", "romm save", File(savesDir, "VBA-M/Game.srm").readText())
        assertEquals(emptyList<SaveConflict>(), saves.state.value.conflicts)
        // Of Other, of mGBA's Game and of VBA-M's: what each did is told of in its own.
        assertEquals(listOf(0, 1, 1), romm.completed.sortedBy { it.substringBefore(' ').toInt() }.map { Regex("completed\":(\\d+)").find(it)!!.groupValues[1].toInt() })
        romm.uploads.clear()
        run(saves.sync())
        assertEquals("nothing left to do", emptyList<Any>(), romm.uploads.toList())
    }

    @Test fun aSaveOfNoCoreIsSentOnce() {
        save("Game.srm", "top", core = null)
        save("Game.srm", "mgba")
        romm.has = emptyList()
        run(saves.sync())
        assertEquals(2, romm.uploads.size)
        run(saves.sync())
        assertEquals("not again while it's the same", 2, romm.uploads.size)
        File(savesDir, "Game.srm").writeText("top, played")
        run(saves.sync())
        assertEquals(3, romm.uploads.size)
    }

    private val blank = "\u0000".repeat(64)

    /** Once a blank save of another core brought mGBA's own old one back as its newest, over what was played. */
    @Test fun anotherCoresCopyOfAnOldSaveDoesntBringItBack() {
        val mine = save("Game.srm", "played on")
        mine.setLastModified(1_796_100_000_000L)
        romm.has = listOf(there(1, "mGBA", at = "2026-11-01T00:00:00Z").copy(contentHash = md5("old")), there(2, "mGBA", at = "2026-12-05T00:00:00Z").copy(contentHash = md5("played on")))
        run(saves.sync())
        save("Game.srm", "old", core = "gpSP")
        run(saves.sync())
        run(saves.sync())
        assertEquals("played on", mine.readText())
        assertEquals(emptyList<SaveConflict>(), saves.state.value.conflicts)
        assertEquals("gpSP's is its own", listOf("gpSP"), romm.has!!.filter { it.id > 500 }.map { it.emulator })
        assertEquals("2026-11-01T00:00:00Z", romm.has!!.first { it.id == 1 }.updatedAt)
    }

    @Test fun twoCoresWithTheSameSaveEachSendTheirOwn() {
        save("Game.srm", "same"); save("Game.srm", "same", core = "gpSP"); save("Game.srm", "same", core = null)
        romm.has = emptyList()
        run(saves.sync())
        assertEquals(setOf("mGBA", "gpSP", null), romm.has!!.map { it.emulator }.toSet())
        romm.uploads.clear()
        run(saves.sync())
        assertEquals(emptyList<Any>(), romm.uploads.toList())
    }

    @Test fun aBlankSaveIsNotSent() {
        romm.has = emptyList()
        // Also with a clock after it, which goes on.
        for (b in listOf(blank.toByteArray(), clockOnly(1), clockOnly(2))) {
            save("Game.srm", "").writeBytes(b)
            run(saves.sync())
            assertEquals(emptyList<Any>(), romm.uploads.toList())
        }
        save("Game.srm", "saved")
        run(saves.sync())
        assertEquals(1, romm.uploads.size)
    }

    @Test fun aBlankSaveOnRommDoesntReplaceARealOne() {
        val f = save("Game.srm", "played")
        romm.has = emptyList()
        run(saves.sync())
        // Newer, and the one here is as it was last synced: the case that would be downloaded without asking.
        romm.saveContent = blank.toByteArray()
        romm.has = romm.has!! + there(900, "mGBA", at = "2027-02-01T00:00:00Z").copy(size = 64, contentHash = md5(blank))
        run(saves.sync())
        assertEquals("played", f.readText())
        // Nor where RomM's list doesn't say so: the file itself is looked at.
        romm.has = romm.has!!.map { if (it.id == 900) it.copy(size = 0) else it }
        run(saves.sync())
        assertEquals("played", f.readText())
        val c = saves.state.value.conflicts.single()
        assertEquals(SaveSync.BLANK_ON_ROMM, c.reason)
        run(saves.keepDevice(c.id))
        assertTrue(romm.uploads.last().first.contains("overwrite=true"))
        assertEquals(emptyList<SaveConflict>(), saves.state.value.conflicts)
    }

    @Test fun aSyncedSaveThatTurnedBlankDoesntReplaceRomms() {
        val f = save("Game.srm", "played")
        romm.has = emptyList()
        run(saves.sync())
        romm.uploads.clear()
        // Newer, and RomM's is as it was last synced: the case that would be sent without asking.
        f.writeText(blank)
        f.setLastModified(1_800_100_000_000L)
        run(saves.sync())
        assertEquals(emptyList<Any>(), romm.uploads.toList())
        val c = saves.state.value.conflicts.single()
        assertEquals(SaveSync.BLANK_HERE, c.reason)
        romm.saveContent = "played".toByteArray()
        run(saves.keepRomm(c.id))
        assertEquals("played", f.readText())
    }

    @Test fun aRealSaveStillReplacesABlankOne() {
        val f = save("Game.srm", blank)
        f.setLastModified(1_700_000_000_000L)
        romm.ops = "[${op("no_op", serverHash = md5(blank))}]"
        run(saves.sync())
        romm.ops = "[${op("download", serverHash = md5("romm save"))}]"
        run(saves.sync())
        assertEquals("romm save", f.readText())
    }

    @Test fun blankIsAllOfOneValueNeverWritten() {
        fun file(b: ByteArray) = File(tmp.root, "x.srm").apply { writeBytes(b) }
        for (v in listOf(0, 0xFF)) {
            val b = ByteArray(131072) { v.toByte() }
            assertTrue(SaveFiles.isBlank(file(b)))
            assertTrue(SaveFiles.isBlank(b.size.toLong(), SaveSync.contentHash(file(b))))
            b[131071] = 1
            assertFalse(SaveFiles.isBlank(file(b)))
            assertFalse(SaveFiles.isBlank(b.size.toLong(), SaveSync.contentHash(file(b))))
        }
        assertFalse(SaveFiles.isBlank(file(ByteArray(64) { 1 })))
        assertFalse(SaveFiles.isBlank(64, null))
        assertTrue(SaveFiles.isBlank(0, md5("")))
        assertFalse("a size RomM didn't give", SaveFiles.isBlank(0, md5("played")))
    }

    /** As mGBA makes on starting a game with a clock: nothing saved, and the time after it. */
    private fun clockOnly(time: Int, memory: Int = 131072, clock: Int = 16) = ByteArray(memory + clock) { if (it < memory) 0xFF.toByte() else (time + it).toByte() }

    @Test fun aClockAfterABlankSaveDoesntMakeItAPlayedOne() {
        fun blank(b: ByteArray) = SaveFiles.isBlank(File(tmp.root, "x.srm").apply { writeBytes(b) })
        for ((memory, clock) in listOf(131072 to 16, 65536 to 16, 32768 to 48, 32768 to 44, 512 to 16)) {
            val b = clockOnly(1, memory, clock)
            assertTrue("$memory+$clock", blank(b))
            b[memory - 1] = 1
            assertFalse("$memory+$clock, played", blank(b))
        }
        assertFalse("no clock is that long", blank(clockOnly(1, 131072, 20)))
        assertFalse("no memory is that long", blank(clockOnly(1, 1000, 16)))
        assertFalse("no cartridge's", SaveFiles.hasClock((16L shl 20) + 16))
        assertFalse("part of the memory", blank(clockOnly(1, 131072 - 16, 16)))
    }

    @Test fun aNewerBlankSaveWithAClockDoesntReplaceRommsRealOne() {
        val f = save("Game.srm", "").apply { writeBytes(clockOnly(1)) }
        // RomM's has a clock too: only the file itself tells that it's a real one.
        val real = clockOnly(5).also { it[100] = 1 }
        romm.saveContent = real
        romm.has = listOf(there(77, "mGBA").copy(size = real.size.toLong()))
        romm.ops = "[${op("upload", serverHash = "5".repeat(32))}]"
        run(saves.sync())
        assertEquals(emptyList<Any>(), romm.uploads.toList())
        val c = saves.state.value.conflicts.single()
        assertEquals(SaveSync.BLANK_HERE, c.reason)
        run(saves.keepRomm(c.id))
        assertTrue(real.contentEquals(f.readBytes()))
    }

    @Test fun twoBlankSavesWithAClockAreNoConflict() {
        val f = save("Game.srm", "").apply { writeBytes(clockOnly(1)) }
        romm.saveContent = clockOnly(5)
        romm.has = listOf(there(77, "mGBA", at = "2027-02-01T00:00:00Z").copy(size = romm.saveContent.size.toLong(), contentHash = "5".repeat(32)))
        val has = romm.has
        // RomM's newer, this one newer, and RomM can't tell.
        for (action in listOf("download", "upload", "conflict", "no_op")) {
            romm.has = has
            romm.answersOps = true
            romm.ops = "[${op(action, serverHash = "5".repeat(32))}]"
            run(saves.sync())
            assertEquals(action, emptyList<Any>(), romm.uploads.toList())
            assertEquals(action, emptyList<SaveConflict>(), saves.state.value.conflicts)
            assertTrue(action, clockOnly(1).contentEquals(f.readBytes()))
        }
    }

    @Test fun aBlankSaveWithAClockHereIsSaidToBeSo() {
        val f = save("Game.srm", "").apply { writeBytes(clockOnly(1)) }
        val real = clockOnly(5).also { it[100] = 1 }
        romm.saveContent = real
        romm.has = listOf(there(77, "mGBA", at = "2027-02-01T00:00:00Z").copy(size = real.size.toLong(), contentHash = "5".repeat(32)))
        run(saves.preview())
        assertEquals(SaveSync.BLANK_HERE, saves.state.value.preview!!.single().reason)
        run(saves.sync())
        assertEquals(SaveSync.BLANK_HERE, saves.state.value.conflicts.single().reason)
        assertTrue(clockOnly(1).contentEquals(f.readBytes()))
    }

    @Test fun rommsBlankSaveWithAClockIsSaidToBeSoOverAPlayedOne() {
        val f = save("Game.srm", "played")
        romm.saveContent = clockOnly(5)
        // Never synced here: a conflict anyway, and it has to say which one is blank.
        romm.has = listOf(there(77, "mGBA", at = "2027-02-01T00:00:00Z").copy(size = romm.saveContent.size.toLong(), contentHash = "5".repeat(32)))
        run(saves.preview())
        assertEquals("conflict" to SaveSync.BLANK_ON_ROMM, saves.state.value.preview!!.single().let { it.action to it.reason })
        run(saves.sync())
        assertEquals(SaveSync.BLANK_ON_ROMM, saves.state.value.conflicts.single().reason)
        assertEquals("played", f.readText())
    }

    @Test fun cancelledWhileLookingAtRommsSaveTheSyncStillEndsProperly() {
        save("Game.srm", "").apply { writeBytes(clockOnly(1)) }
        romm.has = listOf(there(77, "mGBA", at = "2027-02-01T00:00:00Z").copy(size = 131088, contentHash = "5".repeat(32)))
        romm.hold = true
        cancelPartWay(saves.sync())
        assertEquals("RomM is told the sync ended", 1, romm.completed.size)
        assertEquals(emptyList<SaveConflict>(), saves.state.value.conflicts)
    }

    @Test fun pokeDaisysBackupsAreNoSaves() {
        save("Game.srm", "a")
        save("Game.backup-20261228-203520.sav", "old", core = "pokedaisy-backups")
        save("Game.backup-20261228-203520.sav", "old", core = null)
        romm.has = emptyList()
        run(saves.sync())
        assertEquals(emptyList<UnmatchedSave>(), saves.state.value.unmatched)
        assertEquals(1, romm.uploads.size)
        assertFalse("asked about as a core", romm.negotiations.any { "pokedaisy" in it })
    }

    @Test fun aSaveRetroArchCantReadDoesntHideAnotherCores() {
        romm.has = listOf(there(1, "VBA-M"), there(2, "gpSP", at = "2026-12-05T00:00:00Z", name = "Game.zip"), there(3, "gpSP", romId = 11, name = "Other.srm"))
        assertEquals("2 brought from RomM", run(saves.sync()))
        assertTrue(File(savesDir, "VBA-M/Game.srm").isFile && File(savesDir, "gpSP/Other.srm").isFile)
    }

    @Test fun deletionsAreBackedUpAndRefusedForSavesPlayedSince() {
        val f = save("Game.srm", "old")
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        f.writeText("played")
        romm.ops = "[${op("delete")}]"
        val id = saves.sync()
        runBlocking { withTimeout(10_000) { while (jobs.list.value.first { it.id == id }.state == "running" || jobs.list.value.first { it.id == id }.state == "waiting") kotlinx.coroutines.delay(20) } }
        assertTrue(f.exists())
        assertTrue(saves.state.value.report!!.errors.single().contains("kept this device's changed save"))
    }

    @Test fun aPreviewChangesNothing() {
        val f = save("Game.srm", "mine")
        romm.ops = "[${op("download", serverHash = md5("theirs"))}, ${op("upload", slot = "autosave.rtc", saveId = null, romId = 11)}]"
        assertEquals("2 saves would change", run(saves.preview()))
        assertEquals("mine", f.readText())
        assertTrue(romm.uploads.isEmpty())
        val p = saves.state.value.preview!!
        assertEquals("never synced, and different: the user decides", "conflict", p[0].action)
        assertEquals("upload", p[1].action)
        assertNull(saves.state.value.report)
    }

    @Test fun aTokenTiedToADeviceUsesThatDevice() {
        romm.boundTo = "dev-token"
        settings.rommDeviceId = "stale"
        run(saves.sync())
        assertEquals("a remembered device RomM can't find is dropped", 2, romm.negotiations.size)
        assertFalse(romm.negotiations[1].contains("device_id"))
        assertTrue("nothing is registered for a bound token", romm.devices.isEmpty())
    }

    @Test fun itsOwnDeviceIsFoundByItsIdentifier() {
        settings.rommDeviceId = null
        romm.boundTo = "dev-token"
        romm.listed = """[{"id": "other", "client_device_identifier": "x"}, {"id": "dev-token", "client_device_identifier": "test-client"}]"""
        run(saves.sync())
        assertEquals("dev-token", settings.rommDeviceId)
        assertTrue(romm.negotiations.single().contains("\"device_id\":\"dev-token\""))
    }

    @Test fun aDeviceIsRegisteredWhenThereIsNone() {
        settings.rommDeviceId = null
        run(saves.sync())
        assertTrue(romm.devices.single(), romm.devices.single().contains("\"client\":\"RomM Sync\""))
        assertEquals("dev-new", settings.rommDeviceId)
        assertTrue(romm.negotiations.last().contains("\"device_id\":\"dev-new\""))
    }

    @Test fun syncthingFoldersAreNoticed() {
        assertTrue(saves.syncthingFolders().isEmpty())
        File(savesDir, ".stfolder").mkdirs()
        assertEquals(listOf(savesDir.path), saves.syncthingFolders())
    }

    /** Cancels Job [id] once its transfer is part way. */
    private fun cancelPartWay(id: Long) = runBlocking {
        withTimeout(10_000) {
            while (!romm.started.await(20, java.util.concurrent.TimeUnit.MILLISECONDS)) kotlinx.coroutines.delay(5)
            val ok = jobs.cancel(id)
            assertTrue("Ended by itself: ${jobs.list.value.firstOrNull { it.id == id }}", ok)
            romm.go.complete(Unit)
            while (jobs.list.value.first { it.id == id }.state == "running") kotlinx.coroutines.delay(5)
        }
        assertEquals("cancelled", jobs.list.value.first { it.id == id }.state)
    }

    @Test fun aDownloadCancelledPartWayLeavesTheSaveAndKeepsWhatWasDone() {
        val f = save("Game.srm", "old")
        val other = save("Other.srm", "mine")
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        romm.hold = true
        romm.ops = "[${op("upload", saveId = null, romId = 11)}, ${op("download", serverHash = "x")}]"
        cancelPartWay(saves.sync())
        assertEquals("old", f.readText())
        assertEquals(listOf("Game.srm", "Other.srm"), f.parentFile!!.list()!!.sorted())
        assertEquals(md5("old"), saves.state.value.records[f.path]!!.hash)
        assertEquals(md5("mine"), saves.state.value.records[other.path]!!.hash)
        assertEquals("""{"operations_completed":1,"operations_failed":0}""", romm.completed.last())
        // It comes the next time.
        romm.hold = false
        romm.ops = "[${op("download", serverHash = md5("romm save"))}]"
        run(saves.sync())
        assertEquals("romm save", f.readText())
    }

    @Test fun anUploadCancelledPartWayIsntTakenForDone() {
        val f = save("Game.srm", "played")
        // More than the connection holds by itself.
        java.io.RandomAccessFile(f, "rw").use { it.setLength(64L shl 20) }
        romm.hold = true
        romm.ops = "[${op("upload", saveId = null)}]"
        cancelPartWay(saves.sync())
        // This one takes note of what's cut off too, where RomM refuses it.
        assertTrue(romm.uploads.all { it.second.length < 64 shl 20 && !it.second.trimEnd().endsWith("--") })
        assertNull(saves.state.value.records[f.path])
        assertEquals(64L shl 20, f.length())
    }

    @Test fun aSyncDoesntWaitForOtherWork() {
        save("Game.srm", "new")
        romm.ops = "[${op("upload")}]"
        val go = java.util.concurrent.CountDownLatch(1)
        val long = jobs.run("Download") { go.await(); null }
        try {
            run(saves.sync())
            assertEquals("running", jobs.stateOf(long))
        } finally { go.countDown() }
        assertEquals(1, saves.state.value.report!!.uploaded)
    }

    /** RomM sends nothing more, so there's nothing to look for a cancel between. */
    @Test fun aStalledTransferIsHungUpOnWhenCancelled() {
        val f = save("Game.srm", "old")
        // Before its first byte: Java's own HTTP, unlike Android's, can't be hung up on in the middle of a file.
        romm.mute = true
        romm.ops = "[${op("download", serverHash = md5("old"))}]"
        val id = saves.sync()
        assertTrue(romm.started.await(10, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(jobs.cancel(id))
        runBlocking { withTimeout(5_000) { while (jobs.list.value.first { it.id == id }.state == "running") kotlinx.coroutines.delay(5) } }
        romm.go.complete(Unit)
        assertEquals("cancelled", jobs.list.value.first { it.id == id }.state)
        assertEquals("""{"operations_completed":0,"operations_failed":0}""", romm.completed.last())
        assertEquals("old", f.readText())
    }

    @Test fun aSyncCutShortKeepsOnlyTheConflictsItDidntGetTo() {
        save("Game.srm", "mine"); save("Other.srm", "mine too")
        romm.ops = "[${op("conflict", romId = 11)}, ${op("conflict")}]"
        run(saves.sync())
        assertEquals(setOf(10, 11), saves.state.value.conflicts.map { it.romId }.toSet())
        // Other's is settled on RomM meanwhile; Game's, being brought, isn't by the time it's cancelled.
        romm.hold = true
        romm.ops = "[${op("no_op", romId = 11)}, ${op("download", serverHash = md5("mine"))}]"
        cancelPartWay(saves.sync())
        assertEquals(listOf(10), saves.state.value.conflicts.map { it.romId })
    }

    @Test fun settlingAConflictCanBeCancelled() {
        val f = save("Game.srm", "mine")
        romm.ops = "[${op("conflict")}]"
        run(saves.sync())
        romm.hold = true
        val c = saves.state.value.conflicts.single()
        cancelPartWay(saves.keepRomm(c.id))
        assertEquals("mine", f.readText())
        assertEquals(listOf(c), saves.state.value.conflicts)
    }

    @Test fun oneGamesSavesAreFoundAsAmongAll() {
        save("Game.srm", "a"); save("Game.rtc", "b"); save("Other.sav", "c"); save("Twin.srm", "d"); save("Mystery.srm", "e")
        // In one slot twice, so neither; and a name two games have.
        save("Other.srm", "f")
        fun game(folder: String, name: String, id: Int?) = RemoteGame(folder, name = name, path = File(tmp.root, "ROMs/$folder/$name").path, romId = id)
        val report = RemoteReport(0, emptyList(), listOf(game("gba", "Game.gba", 10), game("gba", "Other.gba", 11), game("gba", "Twin.gba", 12), game("snes", "Twin.sfc", null)), emptyList())
        val all = saves.scan(report).first
        assertEquals(2, all.size)
        for (id in 10..13) assertEquals(all.filter { it.romId == id }, saves.scanGame(report, id))
    }

    @Test fun aSaveOfTheUsersGoesWhereTheGameHasItsOwn() {
        val old = save("Game.srm", "old")
        val both = setOf("Other.sav", "mGBA/Other.sav")
        val roms = File(tmp.root, "ROMs/gba")
        fun game(name: String, id: Int) = RemoteGame("gba", name = name, path = File(roms, name).path, romId = id)
        val report = RemoteReport(0, emptyList(), listOf(game("Game.gba", 10), game("Other.gba", 11), RemoteGame("gba", name = "There.gba", romId = 12)), emptyList())
        assertEquals(listOf(old), saves.placesFor(report, 10, "SRM"))
        // With none here, under the game's own name. Sorted by core, only the user knows which.
        assertEquals(both, saves.placesFor(report, 11, "sav").map { it.relativeTo(savesDir).path }.toSet())
        assertEquals(emptyList<File>(), saves.placesFor(report, 11, "zip"))
        assertEquals(emptyList<File>(), saves.placesFor(report, 12, "sav"))

        saves.place(old) { it.writeText("new") }
        assertEquals("new", old.readText())
        // Refused half way, the save there stays, and nothing's left of the other.
        assertThrows(java.io.IOException::class.java) { saves.place(old) { it.writeText("half"); throw java.io.IOException("no") } }
        assertEquals("new", old.readText())
        assertEquals(setOf("Game.srm"), old.parentFile!!.list()!!.toSet())
        assertTrue(tmp.root.walkTopDown().any { it.isFile && it != old && it.name.contains("Game") && it.readText() == "old" })
    }

    @Test fun guard() {
        // Unchanged here since the last sync: RomM's choice stands.
        assertFalse(SaveSync.bothChanged("download", true, "a", "a", "b"))
        assertTrue(SaveSync.bothChanged("download", true, "c", "a", "b"))
        assertFalse("already equal", SaveSync.bothChanged("download", true, "b", "a", "b"))
        assertTrue("RomM moved on too", SaveSync.bothChanged("upload", true, "c", "a", "b"))
        assertFalse(SaveSync.bothChanged("upload", true, "c", "a", "a"))
        assertTrue(SaveSync.bothChanged("delete", true, "c", "a", null))
    }

    private fun op2(action: String, emulator: String?, serverHash: String? = null, slot: String? = "autosave", file: String = "Game.srm") =
        """{"action": "$action", "rom_id": 10, "save_id": 77, "file_name": "$file", "slot": ${slot?.let { "\"$it\"" } ?: "null"}, "emulator": ${emulator?.let { "\"$it\"" } ?: "null"}, "reason": "", "server_updated_at": "2026-12-01T10:00:00+00:00", "server_content_hash": ${serverHash?.let { "\"$it\"" } ?: "null"}}"""

    @Test fun aSaveAlreadyThereUnderThatNameIsNotOverwritten() {
        // Tied to nothing (it fits two games), so RomM doesn't know it; RomM's save would land on it.
        File(tmp.root, "ROMs/gb").mkdirs(); File(tmp.root, "ROMs/gb/Game.gb").writeText("gb")
        val f = save("Game.srm", "gb progress")
        romm.ops = "[${op2("download", "mGBA", md5("romm save"))}]"
        run(saves.sync())
        assertEquals("gb progress", f.readText())
        val c = saves.state.value.conflicts.single()
        assertEquals(f.path, c.localPath)
        assertTrue(saves.state.value.unmatched.single().reason.startsWith("Fits 2 games"))
    }

    @Test fun savesAlreadyTheSameAreRemembered() {
        val f = save("Game.srm", "same")
        romm.ops = "[${op2("no_op", "mGBA", md5("same"))}]"
        run(saves.sync())
        assertEquals(md5("same"), saves.state.value.records[f.path]!!.hash)
        // Then only RomM changes: a plain download, not a conflict.
        romm.ops = "[${op2("download", "mGBA", md5("romm save"))}]"
        assertEquals("1 brought from RomM", run(saves.sync()))
    }

    @Test fun aServersEmulatorNameCantLeaveTheSaveFolders() {
        romm.ops = "[${op2("download", "../../ROMs/gba", md5("x"))}]"
        val id = saves.sync()
        runBlocking { withTimeout(10_000) { while (jobs.list.value.first { it.id == id }.state.let { it == "waiting" || it == "running" }) kotlinx.coroutines.delay(20) } }
        assertFalse(File(tmp.root, "ROMs/gba/Game.srm").exists())
        assertTrue(saves.state.value.report!!.errors.single().contains("no Save Folder"))
    }

    @Test fun anotherServerStartsAfresh() {
        save("Game.srm", "x")
        romm.ops = "[${op2("upload", "mGBA")}]"
        run(saves.sync())
        assertTrue(saves.everSynced)
        settings.rommUser = "someone else"
        assertFalse("syncing by itself waits for a first sync with this account", saves.everSynced)
        romm.ops = "[]"
        run(saves.sync())
        assertTrue(saves.state.value.records.isEmpty())
    }

    @Test fun aSyncWithNothingPairedFailsAndArmsNothing() {
        File(tmp.root, "ROMs/gba/Game.gba").delete(); File(tmp.root, "ROMs/gba/Other.gba").delete()
        val id = saves.sync()
        runBlocking { withTimeout(10_000) { while (jobs.list.value.first { it.id == id }.state.let { it == "waiting" || it == "running" }) kotlinx.coroutines.delay(20) } }
        assertEquals("failed", jobs.list.value.first { it.id == id }.state)
        assertFalse(saves.everSynced)
    }

    @Test fun anRtcAloneKeepsItsOwnSlot() {
        save("Game.rtc", "clock")
        run(saves.sync())
        assertTrue(romm.negotiations.single().contains("\"slot\":\"autosave.rtc\""))
    }

    @Test fun aPlatformThatsOffIsLeftAloneOnBothSides() {
        platformFolders = mapOf("gba" to emptyList())
        val f = save("Game.srm", "mine")
        romm.ops = "[${op("download")}]"
        run(saves.sync())
        assertFalse(romm.negotiations.single().contains("Game.srm"))
        assertEquals("mine", f.readText())
        assertEquals(emptyList<String>(), saves.state.value.report!!.errors)
        assertEquals("not listed as unmatched either", emptyList<UnmatchedSave>(), saves.state.value.unmatched)
    }

    @Test fun aPlatformsOwnFolderIsUsedInsteadOfTheSharedOne() {
        val own = tmp.newFolder("GBA saves")
        platformFolders = mapOf("gba" to listOf(own))
        save("Game.srm", "left behind")
        File(own, "Other.srm").writeText("played")
        romm.ops = "[${op("download")}]"
        run(saves.sync())
        assertFalse(romm.negotiations.single().contains("Game.srm"))
        assertTrue(romm.negotiations.single().contains("Other.srm"))
        assertTrue(File(own, "Game.srm").isFile)
        assertEquals("left behind", File(savesDir, "mGBA/Game.srm").readText())
    }

    @Test fun withNoFolderSetSavesOnRommArePassedOver() {
        saveFolders = emptyList()
        romm.ops = "[${op("download")}]"
        run(saves.sync())
        assertEquals(emptyList<String>(), saves.state.value.report!!.errors)
        assertEquals(0, saves.state.value.report!!.failed)
    }

    @Test fun aConflictInAFolderNoLongerPickedIsntSettledThere() {
        val f = save("Game.srm", "mine")
        romm.ops = "[${op("download", serverHash = "bb")}]"
        run(saves.sync())
        val id = saves.state.value.conflicts.single().id
        platformFolders = mapOf("gba" to listOf(tmp.newFolder("GBA saves")))
        val job = saves.keepRomm(id)
        runBlocking { withTimeout(10_000) { while (jobs.list.value.first { it.id == job }.state.let { it == "waiting" || it == "running" }) kotlinx.coroutines.delay(20) } }
        assertTrue(jobs.list.value.first { it.id == job }.message.orEmpty().contains("Sync again"))
        assertEquals("mine", f.readText())
    }

    @Test fun withAFolderMissingItsPlatformsSavesAreLeftAlone() {
        saveFolders = saveFolders + File(tmp.root, "card/saves")
        romm.ops = "[${op("download")}]"
        fun message(job: Long): String = runBlocking {
            withTimeout(10_000) { while (jobs.list.value.first { it.id == job }.state.let { it == "waiting" || it == "running" }) kotlinx.coroutines.delay(20) }
            jobs.list.value.first { it.id == job }.message.orEmpty()
        }
        assertTrue(message(saves.sync()).contains("card/saves"))
        assertFalse("not brought into the other folder", File(savesDir, "mGBA/Game.srm").exists())
        run(saves.preview())
        assertEquals(listOf("keep"), saves.state.value.preview!!.map { it.action })
        // A platform with a folder of its own doesn't wait for the shared ones.
        val own = tmp.newFolder("GBA saves")
        platformFolders = mapOf("gba" to listOf(own))
        run(saves.sync())
        assertTrue(File(own, "Game.srm").isFile)
    }

    @Test fun `watching tells what's synced from what's new`() {
        val f = File(savesDir, "mGBA/Game.srm").apply { writeText("here") }
        assertEquals(setOf(f.path), saves.watchedFiles().keys)
        assertTrue(File(savesDir, "mGBA") in saves.watchedFolders())
        assertFalse(saves.isSynced(f))
        val api = app.rommsync.romm.RommClient(settings.rommUrl!!, "tok")
        assertEquals(1, saves.newOnRomm(api).size)
        romm.ops = """[{"action": "download", "rom_id": 10, "save_id": 77, "file_name": "Game.srm", "slot": "autosave", "emulator": "mGBA", "reason": ""}]"""
        f.delete()
        val id = saves.sync()
        runBlocking { kotlinx.coroutines.withTimeout(20_000) { while (jobs.stateOf(id) in setOf("waiting", "running")) kotlinx.coroutines.delay(20) } }
        assertEquals("romm save", f.readText())
        assertTrue(saves.isSynced(f))
        assertEquals(emptySet<String>(), saves.newOnRomm(api))
        f.writeText("played")
        assertFalse(saves.isSynced(f))
    }

    @Test fun aSaveOnlyChangedHereGoesUpAlsoWithTheClockBehind() {
        val f = save("Game.srm", "old")
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        f.writeText("played here")
        // RomM's is the one last synced, and only newer by the time.
        romm.ops = "[${op("download", saveId = 500, serverHash = md5("old"))}]"
        assertEquals("1 sent to RomM", run(saves.sync()))
        assertEquals("played here", f.readText())
        assertTrue(saves.state.value.conflicts.isEmpty())
    }

    @Test fun anOlderSaveBroughtBackOnRommIsntTakenForAClockBehind() {
        val last = SaveRecord("x", 10, null, "autosave", "h1", 1, saveId = 10, rommHash = "h1")
        val op = SyncOp(action = "download", romId = 10, saveId = 12, fileName = "x", serverContentHash = "h1")
        assertEquals("download", SaveSync.corrected(op, "h2", last).action)
        assertEquals("upload", SaveSync.corrected(op.copy(saveId = 10), "h2", last).action)
        assertEquals("download", SaveSync.corrected(op.copy(saveId = 10, serverContentHash = "h3"), "h2", last).action)
    }

    @Test fun oneOnlyChangedHereGoesUpAlsoIfRommSeesNoDifference() {
        val last = SaveRecord("x", 10, null, "autosave", "h1", 1, saveId = 10)
        val op = SyncOp(action = "no_op", romId = 10, saveId = 10, fileName = "x", serverContentHash = "h1")
        assertEquals("upload", SaveSync.corrected(op, "h2", last).action)
        assertEquals("upload", SaveSync.corrected(op.copy(serverContentHash = "r1"), "h2", last.copy(rommHash = "r1")).action)
        assertEquals("no_op", SaveSync.corrected(op.copy(serverContentHash = "r1"), "h1", last.copy(rommHash = "r1")).action)
        assertEquals("conflict", SaveSync.corrected(op.copy(serverContentHash = "h3"), "h2", last).action)
    }

    @Test fun aSaveSyncedForAnotherRomIsntTakenForSynced() {
        val f = save("Game.srm", "old")
        romm.ops = "[${op("upload", saveId = null)}]"
        run(saves.sync())
        // As if that was for the game's old entry on RomM.
        saves.forTest { s -> s.copy(records = s.records.mapValues { it.value.copy(romId = 99) }) }
        romm.ops = "[${op("download", serverHash = md5("romm save"))}]"
        assertEquals("1 conflict to settle", run(saves.sync()))
        assertEquals(SaveSync.NEVER_SYNCED, saves.state.value.conflicts.single().reason)
        assertEquals("old", f.readText())
    }
}
