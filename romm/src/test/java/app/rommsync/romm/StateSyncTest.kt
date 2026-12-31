package app.rommsync.romm

import app.rommsync.jobs.Jobs
import app.rommsync.roms.HashCache
import app.rommsync.roms.RomHashes
import io.ktor.http.ContentType
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.utils.io.toByteArray
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

class StateSyncTest {
    @get:Rule val tmp = TemporaryFolder()

    private class Settings : RommSettings {
        override var rommUrl: String? = null
        override var rommToken: String? = null
        override var rommUser: String? = null
        override var rommFolders: Map<String, String> = emptyMap()
        override var rommDeviceId: String? = "dev1"
        override var saveSyncAuto = true
        override val rommClientId = "test-client"
    }

    private object NoCache : HashCache {
        override fun get(path: String, size: Long, modified: Long): RomHashes? = null
        override fun put(path: String, size: Long, modified: Long, hashes: RomHashes) {}
        override fun rename(from: String, to: String) {}
    }

    private object NoPulls : PullDestination {
        override fun refuse(rom: RommRom, folder: String) = "not in this test"
        override fun staging(rom: RommRom, folder: String) = throw UnsupportedOperationException()
        override fun deliver(rom: RommRom, folder: String, got: File) = throw UnsupportedOperationException()
    }

    data class ServerState(val id: Int, val romId: Int, val name: String, val emulator: String?, val bytes: ByteArray, val updatedAt: String, val hashed: Boolean)

    /** RomM with one GBA game (id 10) and the states a test gives it. Keeps one state per ROM and file name, as RomM does. */
    private class FakeRomm {
        val states = ConcurrentHashMap<Int, ServerState>()
        /** While set, transfers wait for ever; [stalled] counts them. */
        @Volatile var stalls = false
        val stalled = java.util.concurrent.Semaphore(0)
        private suspend fun stall() { if (stalls) { stalled.release(); kotlinx.coroutines.awaitCancellation() } }
        var nextId = 100
        /** The game each list of states was asked of; "" for all. */
        val asked = java.util.concurrent.CopyOnWriteArrayList<String>()
        var clock = 0
        /** Run before the second list of a sync is answered with: right before a state goes up. */
        var onRecheck: () -> Unit = {}
            set(v) { field = v; recheck = 0 }
        private var recheck = 0
        /** Like RomM before 5.5: no content_hash on states. */
        @Volatile var hashes = true
        /** How many uploads to take without saying so. */
        @Volatile var dropAnswers = 0
        val screenshots = java.util.concurrent.CopyOnWriteArrayList<String>()

        fun add(romId: Int, name: String, emulator: String?, content: String): ServerState =
            ServerState(nextId++, romId, name, emulator, content.toByteArray(), stamp(), hashes).also { states[it.id] = it }

        fun stamp() = "2026-12-01T00:00:%02d+00:00".format(++clock)

        fun json(s: ServerState) = """{"id": ${s.id}, "rom_id": ${s.romId}, "file_name": "${s.name}", "emulator": ${s.emulator?.let { "\"$it\"" } ?: "null"},
            "file_size_bytes": ${s.bytes.size}, "updated_at": "${s.updatedAt}", "content_hash": ${if (s.hashed) "\"${md5(s.bytes)}\"" else "null"}}"""

        /** The file parts of a multipart body: field name to (file name, bytes). */
        fun parts(body: ByteArray, contentType: String): Map<String, Pair<String, ByteArray>> {
            val boundary = contentType.substringAfter("boundary=")
            val text = String(body, Charsets.ISO_8859_1)
            return text.split("--$boundary").drop(1).filter { !it.startsWith("--") }.associate { part ->
                val head = part.substringBefore("\r\n\r\n")
                val field = Regex("name=\"([^\"]+)\"").find(head)!!.groupValues[1]
                val file = Regex("filename=\"([^\"]+)\"").find(head)!!.groupValues[1]
                field to (file to part.substringAfter("\r\n\r\n").removeSuffix("\r\n").toByteArray(Charsets.ISO_8859_1))
            }
        }

        fun start(): EmbeddedServer<*, *> = embeddedServer(CIO, port = 0) {
            routing {
                get("/api/heartbeat") { call.respondText("""{"SYSTEM": {"VERSION": "5.5.0"}}""", ContentType.Application.Json) }
                get("/api/users/me") { call.respondText("""{"id": 1, "username": "tester"}""", ContentType.Application.Json) }
                get("/api/platforms") { call.respondText("""[{"id": 1, "slug": "gba", "fs_slug": "gba", "name": "Game Boy Advance"}]""", ContentType.Application.Json) }
                get("/api/roms") {
                    call.respondText("""{"items": [{"id": 10, "platform_id": 1, "fs_name": "Game.gba", "fs_path": "roms/gba", "fs_size_bytes": 4}], "total": 1}""", ContentType.Application.Json)
                }
                get("/api/states") {
                    asked += call.request.queryParameters["rom_id"].orEmpty()
                    if (++recheck == 2) onRecheck()
                    call.respondText(states.values.sortedBy { it.id }.joinToString(",", "[", "]") { json(it) }, ContentType.Application.Json)
                }
                post("/api/states") {
                    stall()
                    val p = parts(call.receiveChannel().toByteArray(), call.request.header("Content-Type")!!)
                    val (name, bytes) = p.getValue("stateFile")
                    p["screenshotFile"]?.let { screenshots += it.first }
                    val romId = call.request.queryParameters["rom_id"]!!.toInt()
                    val existing = states.values.firstOrNull { it.romId == romId && StateSync.folded(it.name) == StateSync.folded(name) }
                    val s = ServerState(existing?.id ?: nextId++, romId, existing?.name ?: name, call.request.queryParameters["emulator"], bytes, stamp(), hashes)
                    states[s.id] = s
                    if (dropAnswers-- > 0) return@post call.respondText("", ContentType.Application.Json, io.ktor.http.HttpStatusCode.GatewayTimeout)
                    call.respondText(json(s), ContentType.Application.Json)
                }
                put("/api/states/{id}") {
                    val id = call.parameters["id"]!!.toInt()
                    val (_, bytes) = parts(call.receiveChannel().toByteArray(), call.request.header("Content-Type")!!).also { p -> p["screenshotFile"]?.let { screenshots += it.first } }.getValue("stateFile")
                    val s = states.getValue(id).copy(bytes = bytes, updatedAt = stamp(), hashed = hashes)
                    states[id] = s
                    call.respondText(json(s), ContentType.Application.Json)
                }
                get("/api/states/{id}/content") { stall(); call.respondBytes(states.getValue(call.parameters["id"]!!.toInt()).bytes) }
            }
        }

        companion object {
            fun md5(b: ByteArray) = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }
        }
    }

    private val romm = FakeRomm()
    private var writes = 0
    private val store = object : StateStore {
        private val kept = MemoryStateStore()
        override fun load() = kept.load()
        override fun store(s: StateSyncState) { writes++; kept.store(s) }
    }
    private lateinit var server: EmbeddedServer<*, *>
    private lateinit var sync: StateSync
    private lateinit var settings: Settings
    private lateinit var states: File
    private var moreFolders = emptyList<File>()
    private lateinit var backups: File
    private var keep: Int? = null
    private val jobs = Jobs(keepFinishedMs = 60_000)

    @Before fun setUp() {
        server = romm.start().also { it.start(false) }
        val port = runBlocking { server.engine.resolvedConnectors().first().port }
        val roots = tmp.newFolder("ROMs")
        File(roots, "gba").mkdirs()
        File(roots, "gba/Game.gba").writeText("game")
        states = tmp.newFolder("states")
        backups = tmp.newFolder("backups")
        settings = Settings()
        val remote = RemoteLibrary(settings, { listOf(roots) }, NoPulls, NoCache, jobs, tmp.newFolder("tmp"), "Nova", "1.0")
        remote.connectWithToken("http://127.0.0.1:$port", "tok")
        sync = StateSync(remote, { listOf(states) + moreFolders }, settings, store, jobs, backups, keepBackups = { keep.also { if (it == -1) error("unreadable") } })
    }

    @After fun tearDown() { server.stop(100, 100) }

    private fun finish(id: Long): String = runBlocking {
        withTimeout(20_000) {
            while (true) {
                val j = jobs.list.value.first { it.id == id }
                if (j.state == "done" || j.state == "failed") return@withTimeout "${j.state}: ${j.message}"
                kotlinx.coroutines.delay(20)
            }
            @Suppress("UNREACHABLE_CODE") ""
        }
    }

    private fun local(name: String, content: String, core: String? = "mGBA"): File =
        File(if (core != null) File(states, core) else states, name).apply { parentFile!!.mkdirs(); writeText(content) }

    @Test fun statesThatAreTheSameAreNotWrittenDownAgain() {
        fun writesOfASync(): Int { val before = writes; assertTrue(finish(sync.sync()).startsWith("done")); return writes - before }
        val names = listOf("Game.state", "Game.state1", "Game.state2", "Game.state3")
        local(names[0], "a")
        writesOfASync()
        val one = writesOfASync()
        names.drop(1).forEach { local(it, it) }
        assertTrue(writesOfASync() > one)
        val known = sync.state.value.records.keys
        assertEquals(4, known.size)
        assertEquals(one, writesOfASync())
        assertEquals(known, sync.state.value.records.keys)
    }

    @Test fun aStateBeingWrittenAsItsToBeSentWaits() {
        val f = local("Game.state", "whole")
        assertTrue(finish(sync.sync()).startsWith("done"))
        f.writeText("played on")
        // Listed again right before it replaces RomM's.
        romm.onRecheck = { f.writeText("ha") }
        assertTrue(finish(sync.sync()).startsWith("failed"))
        assertEquals("whole", String(romm.states.values.single().bytes))
        romm.onRecheck = {}
        assertTrue(finish(sync.sync()).startsWith("done"))
        assertEquals("ha", String(romm.states.values.single().bytes))
    }

    @Test fun whatWasTheSameIsStoredTogether() {
        val names = (1..9).map { "Game.state$it" }
        names.forEach { local(it, it) }
        assertTrue(finish(sync.sync()).startsWith("done"))
        val known = sync.state.value.records.mapValues { it.value.copy(syncedAt = 0) }
        sync.forTest { it.copy(records = emptyMap()) }
        val before = writes
        assertTrue(finish(sync.sync()).startsWith("done"))
        assertTrue("${writes - before} writes", writes - before < names.size)
        assertEquals(known, store.load().records.mapValues { it.value.copy(syncedAt = 0) })
    }

    @Test fun oneGamesStatesAreFoundAsAmongAll() {
        local("Game.state1", "a"); local("Game.state.auto", "b"); local("Other.state", "c"); local("Twin.state", "d"); local("Nothing.state", "e")
        fun game(folder: String, name: String, id: Int?) = RemoteGame(folder, name = name, path = File(tmp.root, "ROMs/$folder/$name").path, romId = id)
        val report = RemoteReport(0, emptyList(), listOf(game("gba", "Game.gba", 10), game("gba", "Other.gba", 11), game("gba", "Twin.gba", 12), game("snes", "Twin.sfc", null)), emptyList())
        val all = sync.scan(report).first
        assertEquals(3, all.size)
        for (id in 10..13) assertEquals(all.filter { it.romId == id }, sync.scanGame(report, id))
    }

    @Test fun aTransferCancelledPartWayChangesNothing() {
        fun cancelled(id: Long) = runBlocking {
            assertTrue(romm.stalled.tryAcquire(10, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(jobs.cancel(id))
            withTimeout(5_000) { while (jobs.list.value.first { it.id == id }.state == "running") kotlinx.coroutines.delay(5) }
            assertEquals("cancelled", jobs.list.value.first { it.id == id }.state)
        }
        romm.stalls = true
        // More than the connection holds by itself.
        val f = local("Game.state", "")
        java.io.RandomAccessFile(f, "rw").use { it.setLength(64L shl 20); it.write(1) }
        cancelled(sync.sync())
        assertEquals(0, romm.states.size)
        assertEquals(0, sync.state.value.records.size)
        f.delete()
        romm.add(10, "Game.state1", "mGBA", "theirs")
        cancelled(sync.sync())
        assertEquals(0, File(states, "mGBA").list()!!.size)
        assertEquals(0, sync.state.value.records.size)
    }

    @Test fun anEmptyOrCutOffStateDoesntReplaceRomms() {
        val f = local("Game.state", "all of it, as RetroArch wrote it")
        finish(sync.sync())
        for (broken in listOf("", "all of")) {
            f.writeText(broken)
            finish(sync.sync())
            assertEquals("all of it, as RetroArch wrote it", String(romm.states.values.single().bytes))
            assertEquals(StateSync.BROKEN_HERE, sync.state.value.conflicts.single().reason)
        }
        // RomM's is what's wanted, then.
        finish(sync.keepRomm(sync.state.value.conflicts.single().id))
        assertEquals("all of it, as RetroArch wrote it", f.readText())
        // Another whole one goes up as ever.
        f.writeText("another one that is all there")
        assertTrue(finish(sync.sync()).contains("1 sent to RomM"))
    }

    @Test fun anEmptyStateRommLacksIsntSent() {
        local("Game.state", "")
        finish(sync.sync())
        assertTrue(romm.states.isEmpty())
        assertTrue(sync.state.value.report!!.errors.single().contains("Game.state is empty or cut off"))
    }

    @Test fun rommsCutOffStateDoesntReplaceAWholeOne() {
        val f = local("Game.state", "all of it, as RetroArch wrote it")
        finish(sync.sync())
        val s = romm.states.values.single()
        romm.states[s.id] = s.copy(bytes = ByteArray(0), updatedAt = romm.stamp())
        finish(sync.sync())
        assertEquals("all of it, as RetroArch wrote it", f.readText())
        assertEquals(StateSync.BROKEN_ON_ROMM, sync.state.value.conflicts.single().reason)
    }

    @Test fun aStateDeletedHereComesBackOnceRommHasANewerOne() {
        for (hashes in listOf(true, false)) {
            romm.hashes = hashes
            val f = local("Game.state1", "first $hashes")
            finish(sync.sync())
            f.delete()
            finish(sync.sync())
            assertFalse("deleted here, it stays so", f.exists())
            val s = romm.states.values.single()
            romm.states[s.id] = s.copy(bytes = "played elsewhere $hashes".toByteArray(), updatedAt = romm.stamp())
            finish(sync.sync())
            assertEquals("played elsewhere $hashes", f.readText())
            f.delete()
            finish(sync.sync())
            assertFalse("deleted again, it stays so again", f.exists())
        }
    }

    @Test fun oneGamesStatesAreAskedForAlone() {
        romm.add(10, "Game.state1", "mGBA", "a"); romm.add(11, "Other.state1", "mGBA", "b")
        val api = RommClient("http://127.0.0.1:${runBlocking { server.engine.resolvedConnectors().first().port }}", "tok")
        // This one doesn't know to give only those.
        assertEquals(listOf(10), api.states(listOf(10)).map { it.romId })
        assertEquals(2, api.states(listOf(10, 11)).size)
        assertEquals(listOf("10", ""), romm.asked)
    }

    @Test fun aStateOnlyHereIsUploadedWithItsThumbnail() {
        local("Game.state1", "here")
        File(states, "mGBA/Game.state1.png").writeText("png")
        assertTrue(finish(sync.sync()).startsWith("done"))
        val s = romm.states.values.single()
        assertEquals("Game.state1", s.name)
        assertEquals("mGBA", s.emulator)
        assertEquals("here", String(s.bytes))
        assertEquals(listOf("Game.state1.png"), romm.screenshots.toList())
        // A second sync changes nothing.
        assertTrue(finish(sync.sync()).contains("up to date"))
        assertEquals(1, romm.states.size)
    }

    @Test fun aStateOnlyOnRommIsDownloadedIntoItsCoreFolderUnderThisDevicesName() {
        File(states, "mGBA").mkdirs()
        romm.add(10, "Game (USA).state2", "mGBA", "there")
        assertTrue(finish(sync.sync()).startsWith("done"))
        val f = File(states, "mGBA/Game.state2")
        assertEquals("there", f.readText())
        // RomM's name is remembered: the next sync doesn't upload it again as a state of its own.
        assertTrue(finish(sync.sync()).contains("up to date"))
        assertEquals(1, romm.states.size)
        // A change here goes to RomM's copy.
        f.writeText("played")
        finish(sync.sync())
        assertEquals("played", String(romm.states.values.single().bytes))
    }

    @Test fun aChangeOnOneSideReplacesTheOther() {
        val f = local("Game.state", "v1")
        finish(sync.sync())
        val id = romm.states.values.single().id
        f.writeText("v2 here")
        finish(sync.sync())
        assertEquals("v2 here", String(romm.states.getValue(id).bytes))

        romm.states[id] = romm.states.getValue(id).copy(bytes = "v3 there".toByteArray(), updatedAt = romm.stamp())
        finish(sync.sync())
        assertEquals("v3 there", f.readText())
        assertTrue("the replaced state is backed up", backups.walkTopDown().any { it.isFile && it.readText() == "v2 here" })
    }

    @Test fun aSyncKeepsOnlyTheNewestBackups() {
        val f = local("Game.state", "v0")
        finish(sync.sync())
        val id = romm.states.values.single().id
        fun bringFromRomm(v: String) {
            romm.states[id] = romm.states.getValue(id).copy(bytes = v.toByteArray(), updatedAt = romm.stamp())
            finish(sync.sync())
            assertEquals(v, f.readText())
        }
        fun kept() = backups.walkTopDown().filter { it.name.startsWith("Game") }.map { it.readText() }.toSet()
        for (i in 1..4) bringFromRomm("v$i")
        assertEquals("all are kept without a limit", setOf("v0", "v1", "v2", "v3"), kept())
        keep = 2
        bringFromRomm("v5")
        assertEquals(setOf("v3", "v4"), kept())
        // Trouble with the backups doesn't fail the sync.
        keep = -1
        romm.states[id] = romm.states.getValue(id).copy(bytes = "v6".toByteArray(), updatedAt = romm.stamp())
        assertTrue(finish(sync.sync()).startsWith("done"))
        assertEquals("v6", f.readText())
    }

    @Test fun aChangeOnBothSidesIsAConflictForTheUser() {
        val f = local("Game.state", "v1")
        finish(sync.sync())
        val id = romm.states.values.single().id
        f.writeText("here")
        romm.states[id] = romm.states.getValue(id).copy(bytes = "there".toByteArray(), updatedAt = romm.stamp())
        finish(sync.sync())
        val c = sync.state.value.conflicts.single()
        assertEquals("here", f.readText())
        assertEquals("there", String(romm.states.getValue(id).bytes))

        assertTrue(finish(sync.keepDevice(c.id)).startsWith("done"))
        assertEquals("here", String(romm.states.getValue(id).bytes))
        assertTrue(sync.state.value.conflicts.isEmpty())
    }

    @Test fun aConflictWithAnotherAccountIsntSettledOnThisOne() {
        val f = local("Game.state", "here")
        val s = romm.add(10, "Game.state", "mGBA", "there")
        finish(sync.sync())
        val c = sync.state.value.conflicts.single()
        settings.rommUser = "someone else"
        assertTrue(finish(sync.keepDevice(c.id)).startsWith("failed: This conflict is from another server"))
        assertTrue(finish(sync.keepRomm(c.id)).startsWith("failed: This conflict is from another server"))
        assertEquals("there", String(romm.states.getValue(s.id).bytes))
        assertEquals("here", f.readText())
    }

    @Test fun conflictsAreFoundOnServersThatDontHashStates() {
        romm.hashes = false
        val f = local("Game.state", "v1")
        finish(sync.sync())
        val id = romm.states.values.single().id
        // Unchanged on both sides: nothing to do, even without hashes.
        assertTrue(finish(sync.sync()).contains("up to date"))
        f.writeText("here")
        romm.states[id] = romm.states.getValue(id).copy(bytes = "there".toByteArray(), updatedAt = romm.stamp())
        finish(sync.sync())
        assertEquals(1, sync.state.value.conflicts.size)
        assertTrue(finish(sync.keepRomm(sync.state.value.conflicts.single().id)).startsWith("done"))
        assertEquals("there", f.readText())
    }

    @Test fun aStateDeletedOnEitherSideStaysDeletedThereOnly() {
        val kept = local("Game.state1", "one")
        val gone = local("Game.state2", "two")
        finish(sync.sync())
        assertEquals(2, romm.states.size)
        // Deleted on RomM: not uploaded again while it isn't played, and not deleted here.
        romm.states.values.first { it.name == "Game.state1" }.let { romm.states.remove(it.id) }
        // Deleted here: not downloaded again.
        gone.delete()
        assertTrue(finish(sync.sync()).startsWith("done"))
        assertTrue(kept.exists())
        assertFalse(gone.exists())
        assertEquals(listOf("Game.state2"), romm.states.values.map { it.name })
        // Played again after RomM's copy was deleted: it goes up as new.
        kept.writeText("one again")
        finish(sync.sync())
        assertEquals(setOf("Game.state1", "Game.state2"), romm.states.values.map { it.name }.toSet())
    }

    @Test fun statesOfGamesNotOnRommAreListedAndLeftAlone() {
        local("Other.state", "x")
        finish(sync.sync())
        assertTrue(romm.states.isEmpty())
        assertTrue(sync.state.value.unmatched.single().path.endsWith("Other.state"))
    }

    private fun romms() = romm.states.values.associate { (it.name to it.emulator) to String(it.bytes) }

    @Test fun aStateOfTheSameNameFromAnotherCoreIsAStateOfItsOwn() {
        romm.add(10, "Game.state1", "mGBA", "mgba's")
        val f = local("Game.state1", "gpsp's", core = "gpSP")
        assertTrue(finish(sync.sync()).startsWith("done"))
        assertEquals("gpsp's", f.readText())
        assertEquals("mgba's", File(states, "mGBA/Game.state1").readText())
        assertEquals(mapOf(("Game.state1" to "mGBA") to "mgba's", ("Game [gpSP].state1" to "gpSP") to "gpsp's"), romms())
        assertTrue(sync.state.value.conflicts.isEmpty() && sync.state.value.unmatched.isEmpty())
        assertTrue(finish(sync.sync()).contains("up to date"))
        assertEquals(2, romm.states.size)
    }

    @Test fun twoCoresStatesOfAGameEachSync() {
        val a = local("Game.state.auto", "mgba")
        val b = local("Game.state.auto", "daisy", core = "PokeDaisy")
        File(states, "PokeDaisy/Game.state.auto.png").writeText("png")
        finish(sync.sync())
        assertEquals(mapOf(("Game.state.auto" to "mGBA") to "mgba", ("Game [PokeDaisy].state.auto" to "PokeDaisy") to "daisy"), romms())
        assertEquals("its thumbnail isn't taken for the other's", listOf("Game [PokeDaisy].state.auto.png"), romm.screenshots.toList())
        assertEquals(emptyList<UnmatchedSave>(), sync.state.value.unmatched)
        // Each goes its own way from there, in both directions.
        b.writeText("daisy, played")
        val s = romm.states.values.first { it.emulator == "mGBA" }
        romm.states[s.id] = s.copy(bytes = "mgba, elsewhere".toByteArray(), updatedAt = romm.stamp())
        finish(sync.sync())
        assertEquals("mgba, elsewhere", a.readText())
        assertEquals("daisy, played", b.readText())
        assertEquals("daisy, played", romms()["Game [PokeDaisy].state.auto" to "PokeDaisy"])
        assertTrue(finish(sync.sync()).contains("up to date"))
        assertEquals(2, romm.states.size)
        assertEquals(emptyList<StateConflict>(), sync.state.value.conflicts)
    }

    @Test fun anotherCoresStateComesUnderTheGamesOwnName() {
        File(states, "mGBA").mkdirs()
        romm.add(10, "Game.state", "mGBA", "mgba"); romm.add(10, "Game [PokeDaisy].state", "PokeDaisy", "daisy")
        finish(sync.sync())
        assertEquals("mgba", File(states, "mGBA/Game.state").readText())
        assertEquals("daisy", File(states, "PokeDaisy/Game.state").readText())
        assertTrue(finish(sync.sync()).contains("up to date"))
        assertEquals(2, romm.states.size)
    }

    @Test fun aConflictOfASecondCoresStateIsSettledInItsOwn() {
        romm.add(10, "Game.state", "mGBA", "mgba"); romm.add(10, "Game [gpSP].state", "gpSP", "there")
        local("Game.state", "mgba")
        val f = local("Game.state", "here", core = "gpSP")
        File(states, "gpSP/Game.state.png").writeText("png")
        finish(sync.sync())
        finish(sync.keepDevice(sync.state.value.conflicts.single().id))
        assertEquals(mapOf(("Game.state" to "mGBA") to "mgba", ("Game [gpSP].state" to "gpSP") to "here"), romms())
        assertEquals("Game [gpSP].state.png", romm.screenshots.last())
        assertEquals("here", f.readText())
    }

    @Test fun copiesOfAStateThatCantBeToldApartAreLeftAlone() {
        local("Game.state", "a"); local("Game.state", "b", core = null)
        romm.add(10, "Game.state", "mGBA", "there")
        finish(sync.sync())
        assertEquals(2, sync.state.value.unmatched.size)
        assertEquals("there", String(romm.states.values.single().bytes))
        assertEquals("a", File(states, "mGBA/Game.state").readText())
    }

    @Test fun aStateInNoCoresFolderKeepsToItsOwnOnRomm() {
        // A folder that isn't sorted by core: RomM's comes to its top, under the game's own name.
        val s = romm.add(10, "Game [PokeDaisy].state", "PokeDaisy", "v1")
        finish(sync.sync())
        val f = File(states, "Game.state")
        assertEquals("v1", f.readText())
        for (v in listOf("v2", "v3")) {
            romm.states[s.id] = romm.states.getValue(s.id).copy(bytes = v.toByteArray(), updatedAt = romm.stamp())
            finish(sync.sync())
            assertEquals(v, f.readText())
        }
        f.writeText("played")
        finish(sync.sync())
        assertEquals(mapOf(("Game [PokeDaisy].state" to "PokeDaisy") to "played"), romms())
    }

    @Test fun aStateDeletedOnRommIsntReplacedByAnotherCores() {
        val mine = romm.add(10, "Game.state", "mGBA", "mgba")
        val f = local("Game.state", "mgba", core = null)
        finish(sync.sync())
        romm.states.remove(mine.id)
        romm.add(10, "Game [gpSP].state", "gpSP", "gpsp")
        finish(sync.sync())
        assertEquals("mgba", f.readText())
        f.writeText("played")
        finish(sync.sync())
        assertEquals(emptyList<StateConflict>(), sync.state.value.conflicts)
        assertEquals(mapOf(("Game [gpSP].state" to "gpSP") to "gpsp", ("Game.state" to "mGBA") to "played"), romms())
    }

    @Test fun aSecondCoresStateDeletedOnRommIsntReplacedByOneOfNoCore() {
        romm.add(10, "Game.state", null, "old"); val mine = romm.add(10, "Game [mGBA].state", "mGBA", "mgba")
        val f = local("Game.state", "mgba")
        finish(sync.sync())
        romm.states.remove(mine.id)
        finish(sync.sync())
        assertEquals("mgba", f.readText())
    }

    @Test fun anUploadWhoseAnswerIsLostIsntReplacedByTheOtherCores() {
        local("Game.state", "mgba"); local("Game.state", "gpsp", core = "gpSP")
        romm.dropAnswers = 1
        finish(sync.sync())
        assertEquals("mgba", romms()["Game.state" to "mGBA"] ?: romms()["Game [mGBA].state" to "mGBA"])
        assertEquals("gpsp", romms()["Game [gpSP].state" to "gpSP"] ?: romms()["Game.state" to "gpSP"])
        finish(sync.sync())
        assertEquals(2, romm.states.size)
    }

    /** RomM's database takes "é" for "e": an upload by the one name replaces a state by the other. */
    @Test fun rommsNameForAStateMayDifferByAnAccent() {
        val mine = romm.add(10, "Gamé.state.auto", "mGBA", "mgba")
        local("Game.state.auto", "mgba")
        finish(sync.sync())
        assertEquals("it's the same one", 1, romm.states.size)
        val a = local("Game.state.auto", "mgba, played"); val b = local("Game.state.auto", "daisy", core = "PokeDaisy")
        repeat(3) { finish(sync.sync()) }
        assertEquals("mgba, played", a.readText())
        assertEquals("daisy", b.readText())
        assertEquals(mapOf(("Gamé.state.auto" to "mGBA") to "mgba, played", ("Game [PokeDaisy].state.auto" to "PokeDaisy") to "daisy"), romms())
        assertEquals("mGBA", romm.states.getValue(mine.id).emulator)
    }

    /** As 0.8.2's first try left it: RomM's state went over to the other core. */
    @Test fun aStateWhosePlaceAnotherCoreTookGoesUpAgain() {
        val s = romm.add(10, "Game.state", "mGBA", "mgba")
        val a = local("Game.state", "mgba")
        finish(sync.sync())
        romm.states[s.id] = s.copy(emulator = "PokeDaisy", bytes = "daisy".toByteArray(), updatedAt = romm.stamp())
        finish(sync.sync())
        assertEquals("mgba", a.readText())
        assertEquals("daisy", File(states, "PokeDaisy/Game.state").readText())
        assertEquals(mapOf(("Game.state" to "PokeDaisy") to "daisy", ("Game [mGBA].state" to "mGBA") to "mgba"), romms())
    }

    @Test fun namesThatDifferByCaseAreTheSameState() {
        romm.add(10, "game.state", "mGBA", "same")
        local("Game.state", "same")
        finish(sync.sync())
        assertEquals(1, romm.states.size)
        assertEquals("game.state", sync.state.value.records.values.single().serverName)
    }

    @Test fun nothingIsAddedToCopiesThatCantBeToldApart() {
        local("Game.state", "a", core = null); local("Game.state", "b", core = "gpSP")
        romm.add(10, "Game.state", "mGBA", "there")
        finish(sync.sync())
        assertFalse(File(states, "mGBA/Game.state").exists())
        assertEquals(2, sync.state.value.unmatched.size)
    }

    @Test fun aStateOfNoCoreIsStillAnyCores() {
        romm.add(10, "Game.state", "mGBA", "same"); romm.add(10, "Game [gpSP].state", "gpSP", "other")
        val f = local("Game.state", "same", core = null)
        finish(sync.sync())
        assertEquals("same", f.readText())
        assertFalse("another would leave both unclear", File(states, "gpSP").exists())
        assertEquals(2, romm.states.size)
    }

    @Test fun aStateWithABlankEmulatorIsStillDownloaded() {
        romm.add(10, "Game.state3", "", "there")
        assertTrue(finish(sync.sync()).startsWith("done"))
        assertEquals("there", File(states, "Game.state3").readText())
    }

    @Test fun withAFolderMissingStatesAndConflictsAreLeftAsTheyAre() {
        local("Game.state", "here")
        romm.add(10, "Game.state", "mGBA", "there")
        finish(sync.sync())
        val conflict = sync.state.value.conflicts.single()
        romm.add(11, "Other.state", "mGBA", "other")
        moreFolders = listOf(File(tmp.root, "card/states"))
        val said = finish(sync.sync())
        assertTrue(said, said.contains("card/states"))
        assertFalse("not brought into the other folder", File(states, "mGBA/Other.state").exists())
        assertEquals(listOf(conflict), sync.state.value.conflicts)
    }

    @Test fun aStateAnotherDeviceSentDuringTheSyncIsntReplaced() {
        for (hashes in listOf(true, false)) {
            romm.hashes = hashes
            romm.states.clear()
            val f = local("Game.state", "first $hashes")
            finish(sync.sync())
            f.writeText("played here $hashes")
            val s = romm.states.values.single()
            // After the list of them all, before this one goes up.
            romm.onRecheck = { romm.states[s.id] = s.copy(bytes = "played there".toByteArray(), updatedAt = romm.stamp()) }
            finish(sync.sync())
            assertEquals("played there", String(romm.states.values.single().bytes))
            assertTrue(sync.state.value.report!!.errors.single().contains("changed on RomM during the sync"))
            romm.onRecheck = {}
            finish(sync.sync())
            assertEquals("Changed on this device and on RomM since the last sync", sync.state.value.conflicts.single().reason)
            f.delete()
            finish(sync.sync())
        }
    }

    @Test fun aNewStateDoesntReplaceOneAnotherDeviceJustSent() {
        local("Game.state", "mine")
        romm.onRecheck = { romm.add(10, "Game.state", "mGBA", "theirs") }
        finish(sync.sync())
        assertEquals("theirs", String(romm.states.values.single().bytes))
        romm.onRecheck = {}
        finish(sync.sync())
        assertEquals(SaveSync.NEVER_SYNCED, sync.state.value.conflicts.single().reason)
    }

    @Test fun aStateOfAGameAddedToRommAnewGoesUpAgain() {
        local("Game.state", "mine")
        store.store(StateSyncState())
        finish(sync.sync())
        // As if it had been synced for the game's old entry, which is gone with its states.
        romm.states.clear()
        sync.forTest { s -> s.copy(records = s.records.mapValues { it.value.copy(romId = 9) }) }
        assertTrue(finish(sync.sync()).contains("1 sent to RomM"))
        assertEquals("mine", String(romm.states.values.single().bytes))
    }
}
