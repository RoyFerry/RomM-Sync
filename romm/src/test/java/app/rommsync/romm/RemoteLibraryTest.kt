package app.rommsync.romm

import app.rommsync.jobs.Jobs
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.header
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.utils.io.toByteArray
import io.ktor.http.ContentType
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipInputStream

class RemoteLibraryTest {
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

    /** A pretend RomM: two platforms, a few ROMs, and a record of what was uploaded. */
    private class FakeRomm {
        val uploads = CopyOnWriteArrayList<Pair<String, ByteArray>>()
        val scans = CopyOnWriteArrayList<String>()
        var tokenPolls = 0
        /** Platforms added through the API (their fs_slug), and whether adding is refused. */
        val added = CopyOnWriteArrayList<String>()
        var refuseAdding = false
        /** Answer an add with a platform RomM already has (it found the folder under another name). */
        var answerExisting = false
        /** Serve ROM 10 cut short, as a dropped connection would leave it. */
        var truncate = false
        /** How many upload starts get a 504 first (a server busy joining another upload). */
        var busyStarts = 0
        var onDeviceInit: () -> Unit = {}
        /** /complete's answer: a 504 is the web server giving up while RomM still joins the chunks. */
        var completeStatus = HttpStatusCode.OK
        /** gba ROMs that turned up after the comparison (as an upload RomM finished joining). */
        val arrived = CopyOnWriteArrayList<String>()
        /** Whether an upload whose /complete timed out shows up later at all. */
        var joins = true
        private val chunks = HashMap<String, MutableList<ByteArray>>()
        private val names = HashMap<String, String>()
        val content = mapOf(
            100 to "remote gba".toByteArray(),
            101 to "FILE \"Disc Game (USA).bin\" BINARY".toByteArray(),
            102 to ByteArray(2352) { 7 },
        )

        private val roms = """
            {"items": [
              {"id": 10, "platform_id": 1, "fs_name": "Remote Game.gba", "fs_path": "roms/gba", "fs_size_bytes": 10,
               "files": [{"id": 100, "file_name": "Remote Game.gba", "full_path": "roms/gba/Remote Game.gba", "file_size_bytes": 10}]},
              {"id": 11, "platform_id": 2, "fs_name": "Disc Game (USA)", "fs_path": "roms/psx", "fs_size_bytes": 2385, "has_multiple_files": true,
               "files": [
                 {"id": 101, "file_name": "Disc Game (USA).cue", "full_path": "roms/psx/Disc Game (USA)/Disc Game (USA).cue", "file_size_bytes": 33},
                 {"id": 102, "file_name": "Disc Game (USA).bin", "full_path": "roms/psx/Disc Game (USA)/Disc Game (USA).bin", "file_size_bytes": 2352}]},
              {"id": 12, "platform_id": 1, "fs_name": "Both.gba", "fs_path": "roms/gba", "fs_size_bytes": 4, "crc_hash": "00000001"},
              {"id": 13, "platform_id": 3, "fs_name": "Thing.bin", "fs_path": "roms/mystery", "fs_size_bytes": 4},
              {"id": 14, "platform_id": 1, "fs_name": "Gone.gba", "fs_path": "roms/gba", "fs_size_bytes": 4, "missing_from_fs": true}
            ], "total": 5}
        """

        fun start(): EmbeddedServer<*, *> = embeddedServer(CIO, port = 0) {
            routing {
                get("/api/heartbeat") { call.respondText("""{"SYSTEM": {"VERSION": "5.4.0"}}""", ContentType.Application.Json) }
                get("/api/users/me") {
                    if (call.request.header("Authorization") != "Bearer tok") return@get call.respondText("""{"detail":"nope"}""", ContentType.Application.Json, HttpStatusCode.Unauthorized)
                    call.respondText("""{"id": 1, "username": "tester"}""", ContentType.Application.Json)
                }
                get("/api/platforms") {
                    val more = added.mapIndexed { i, f -> """,{"id": ${4 + i}, "slug": "nintendo-ds", "fs_slug": "$f", "name": "Nintendo DS"}""" }.joinToString("")
                    call.respondText("""[{"id": 1, "slug": "gba", "fs_slug": "gba", "name": "Game Boy Advance", "rom_count": 3},
                        {"id": 2, "slug": "psx", "fs_slug": "psx", "name": "PlayStation"},
                        {"id": 3, "slug": "mystery", "fs_slug": "mystery", "name": "Mystery"}$more]""", ContentType.Application.Json)
                }
                post("/api/platforms") {
                    if (refuseAdding) return@post call.respondText("""{"detail": "Forbidden"}""", ContentType.Application.Json, HttpStatusCode.Forbidden)
                    if (answerExisting) return@post call.respondText("""{"id": 1, "slug": "gba", "fs_slug": "gba", "name": "Game Boy Advance"}""", ContentType.Application.Json, HttpStatusCode.Created)
                    val slug = Regex("\"fs_slug\":\"([^\"]*)\"").find(call.receiveText())!!.groupValues[1]
                    added += slug
                    call.respondText("""{"id": ${3 + added.size}, "slug": "nintendo-ds", "fs_slug": "$slug", "name": "Nintendo DS"}""", ContentType.Application.Json, HttpStatusCode.Created)
                }
                get("/api/roms") {
                    val more = arrived.mapIndexed { i, n -> """,{"id": ${50 + i}, "platform_id": 1, "fs_name": "$n", "fs_path": "roms/gba", "fs_size_bytes": 4}""" }.joinToString("")
                    call.respondText(roms.replace("\n            ], \"total\"", "$more], \"total\""), ContentType.Application.Json)
                }
                get("/api/roms/{id}/content/{name}") {
                    val id = call.request.queryParameters["file_ids"]?.toInt() ?: call.parameters["id"]!!.toInt()
                    val bytes = content[id] ?: return@get call.respondText("", status = HttpStatusCode.NotFound)
                    call.respondBytes(if (truncate && id == 100) bytes.copyOf(4) else bytes)
                }
                post("/api/roms/upload/start") {
                    if (busyStarts > 0) { busyStarts--; return@post call.respondText("", status = HttpStatusCode.GatewayTimeout) }
                    val body = call.receiveText()
                    val id = "u${names.size}"
                    names[id] = Regex("\"filename\":\"([^\"]*)\"").find(body)!!.groupValues[1]
                    assertEquals(call.request.header("x-upload-total-chunks"), "1")
                    chunks[id] = ArrayList()
                    call.respondText("""{"upload_id": "$id"}""", ContentType.Application.Json)
                }
                put("/api/roms/upload/{id}") {
                    chunks[call.parameters["id"]!!]!! += call.receiveChannel().toByteArray()
                    call.respondText("{}", ContentType.Application.Json)
                }
                post("/api/roms/upload/{id}/complete") {
                    val id = call.parameters["id"]!!
                    uploads += names[id]!! to chunks[id]!!.fold(ByteArray(0)) { a, b -> a + b }
                    if (completeStatus != HttpStatusCode.OK && joins) arrived += names[id]!!
                    call.respondText("{}", ContentType.Application.Json, completeStatus)
                }
                post("/api/tasks/scan") {
                    scans += call.receiveText()
                    call.respondText("""{"task_id": "t1", "status": "finished"}""", ContentType.Application.Json, HttpStatusCode.Accepted)
                }
                post("/api/auth/device/init") {
                    onDeviceInit()
                    call.respondText("""{"device_code": "dc", "user_code": "ABCD-1234", "verification_path": "/device", "verification_path_complete": "/device?code=ABCD-1234", "expires_in": 60, "interval": 0}""", ContentType.Application.Json)
                }
                post("/api/auth/device/token") {
                    if (++tokenPolls < 2) return@post call.respondText("""{"detail": "authorization_pending"}""", ContentType.Application.Json, HttpStatusCode.BadRequest)
                    call.respondText("""{"access_token": "tok", "device_id": "dev1"}""", ContentType.Application.Json)
                }
            }
        }.start()
    }

    private val romm = FakeRomm()
    private lateinit var server: EmbeddedServer<*, *>
    private lateinit var url: String
    private val settings = Settings()
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private val hashes = MemoryHashes()
    private lateinit var remote: RemoteLibrary
    private lateinit var roms: File

    @Before fun setUp() {
        server = romm.start()
        url = "http://127.0.0.1:${runBlocking { server.engine.resolvedConnectors().first().port }}"
        roms = File(tmp.root, "ROMs")
        File(roms, "gba").mkdirs()
        File(roms, "gba/Both.gba").writeText("both")
        File(roms, "gba/Local Only.gba").writeText("local only")
        File(roms, "psx/Folder Game (USA)").mkdirs()
        File(roms, "psx/Folder Game (USA)/Folder Game (USA).cue").writeText("FILE \"Folder Game (USA).bin\" BINARY")
        File(roms, "psx/Folder Game (USA)/Folder Game (USA).bin").writeBytes(ByteArray(2352))
        File(roms, "gba/media").mkdirs()
        File(roms, "gba/ROMs").mkdirs()
        File(roms, "gba/ROMs/Sorted.gba").writeText("sorted")
        File(roms, "gba/Updates").mkdirs()
        File(roms, "gba/Updates/patch.gba").writeText("p")
        File(roms, "nds").mkdirs()
        File(roms, "nds/Unpaired.nds").writeText("x")
        remote = RemoteLibrary(
            settings, { listOf(roms) }, FolderPullDestination { listOf(roms) }, hashes, jobs, tmp.newFolder("cache"), "Test Device", "1.0",
            client = { u, t -> RommClient(u, t, retryWaits = listOf(10L, 10L)) }, joinPollMs = 50, joinWaitMs = 1_000,
        )
    }

    @After fun tearDown() { server.stop(0, 0) }

    private fun await(what: String, cond: () -> Boolean) = runBlocking {
        try {
            withTimeout(10_000) { while (!cond()) kotlinx.coroutines.delay(20) }
        } catch (e: Exception) {
            throw AssertionError("$what; jobs: ${jobs.list.value}")
        }
    }

    private fun finish(id: Long): String? {
        await("job $id finishes") { jobs.list.value.firstOrNull { it.id == id }?.state.let { it == "done" || it == "failed" } }
        val j = jobs.list.value.first { it.id == id }
        assertEquals(j.message, "done", j.state)
        return j.message
    }

    @Test fun comparesPullsAndPushes() {
        val c = remote.connectWithToken(url, "tok")
        assertTrue(c.connected)
        assertEquals("tester", c.user)

        finish(remote.refresh())
        val r = remote.report.value!!
        val games = r.games.associateBy { it.name }
        assertEquals(12, games["Both.gba"]!!.romId)
        assertEquals("name", games["Both.gba"]!!.pairedBy)
        assertEquals(null, games["Local Only.gba"]!!.romId)
        assertEquals("games in a ROMs folder count", null, games["Sorted.gba"]!!.romId)
        assertEquals(null, games["ROMs"])
        assertEquals("updates aren't games", null, games["Updates"])
        assertEquals(1, games["Local Only.gba"]!!.platformId)
        assertEquals(null, games["Remote Game.gba"]!!.path)
        assertEquals(true, games["Folder Game (USA)"]!!.isDir)
        assertEquals("a ROM missing from RomM's disk isn't offered", null, games["Gone.gba"])
        assertEquals(null, r.platforms.single { it.slug == "mystery" }.folder)
        assertEquals(listOf(app.rommsync.romm.UnpairedFolder("nds", 1, addable = true)), r.unpairedFolders)
        val gba = r.platforms.single { it.slug == "gba" }
        assertEquals(listOf(1, 2, 1), listOf(gba.both, gba.deviceOnly, gba.remoteOnly))

        // Downloaded into their platform folders, under RomM's names.
        finish(remote.pull(listOf(10, 11)))
        val single = File(roms, "gba/Remote Game.gba")
        val cue = File(roms, "psx/Disc Game (USA)/Disc Game (USA).cue")
        assertEquals("remote gba", single.readText())
        assertEquals(2352L, File(cue.parentFile, "Disc Game (USA).bin").length())
        assertTrue("nothing is left of the download", !File(roms, ".rommsync").exists())

        // Pushed: a file as it is, a folder as a stored zip; then RomM is asked to scan.
        finish(remote.push(listOf(File(roms, "gba/Local Only.gba").path, File(roms, "psx/Folder Game (USA)").path)))
        val up = romm.uploads.associate { it.first to it.second }
        assertEquals("local only", String(up["Local Only.gba"]!!))
        val entries = ZipInputStream(up["Folder Game (USA).zip"]!!.inputStream()).use { z ->
            generateSequence { z.nextEntry }.map { it.name to z.readBytes().size }.toList()
        }
        assertEquals(setOf("Folder Game (USA)/Folder Game (USA).cue" to 35, "Folder Game (USA)/Folder Game (USA).bin" to 2352), entries.toSet())
        assertTrue(romm.scans.single(), romm.scans.single().contains("\"platforms\":[1,2]") || romm.scans.single().contains("\"platforms\":[2,1]"))
        assertTrue("the zip is cleaned up", tmp.root.resolve("cache").listFiles()!!.isEmpty())
    }

    @Test fun aSignInThatCouldntBeReadAtFirstIsFoundLater() {
        assertEquals("there's none", false, remote.lookAgain())
        // As one is that the Keystore wasn't ready for when the app started.
        settings.rommUrl = url
        settings.rommToken = "tok"
        settings.rommUser = "tester"
        assertEquals(false, remote.connection.value.connected)
        assertTrue(remote.lookAgain())
        assertEquals(RommConnection(url, "tester", connected = true), remote.connection.value)
        // One being paired anew is left to go on.
        remote.disconnect()
        remote.startPairing(url)
        settings.rommToken = "tok"
        assertEquals(false, remote.lookAgain())
        assertTrue(remote.connection.value.pairing != null)
        // Signed out for good, it isn't brought back.
        remote.disconnect()
        assertEquals(false, remote.lookAgain())
        assertEquals(false, remote.connection.value.connected)
    }

    @Test fun anApprovalCountsAlsoWhereTheOldSignInTurnedUpMeanwhile() {
        settings.rommUrl = url
        settings.rommUser = "tester"
        settings.rommDeviceId = "dev1"
        val before = remote.generationNow()
        remote.startPairing(url)
        settings.rommToken = "old"
        assertEquals(false, remote.lookAgain())
        await("approved") { remote.connection.value.connected }
        assertEquals("tok", settings.rommToken)
        assertTrue("it's told from the one there was", remote.generationNow() != before)
    }

    @Test fun aSignInFoundWhileACodeIsAskedForEndsThePairing() {
        // Also where it's been read, but not looked at again yet.
        for (looked in listOf(true, false)) {
            romm.onDeviceInit = { settings.rommUrl = url; settings.rommToken = "tok"; settings.rommUser = "tester"; if (looked) assertTrue(remote.lookAgain()) }
            val c = remote.startPairing(url)
            assertTrue(c.connected)
            assertEquals(null, c.pairing)
            assertEquals(c, remote.connection.value)
            remote.disconnect()
        }
    }

    @Test fun aCheckDoesntSpeakOfAFileChangedAndComparedMeanwhile() {
        remote.connectWithToken(url, "tok")
        finish(remote.refresh())
        val both = File(roms, "gba/Both.gba")
        // Compared from the other lane, as a sync does, once the check has read the file.
        val check = remote.check(onRead = {
            both.writeText(both.readText().reversed())
            both.setLastModified(both.lastModified() + 5_000)
            finish(jobs.run("Saves", lane = app.rommsync.jobs.Lane.SYNC) { remote.compare(this); null })
        })
        finish(check)
        assertEquals("it was read before it changed", CheckState.UNCHECKED, remote.report.value!!.games.single { it.name == "Both.gba" }.check!!.state)
    }

    @Test fun aCheckReadsWhatTheComparisonCouldNotTell() {
        remote.connectWithToken(url, "tok")
        finish(remote.refresh())
        fun both() = remote.report.value!!.games.single { it.name == "Both.gba" }
        assertEquals(CheckState.UNCHECKED, both().check!!.state)
        assertEquals("nothing on one side alone is checked", listOf("Both.gba"), remote.report.value!!.games.filter { it.check != null }.map { it.name })
        assertEquals("1 of 1 differs from RomM", finish(remote.check()))
        assertEquals(FileCheck(CheckState.DIFFERS), both().check!!.copy(mark = null))
        // Known from then on, until the file changes.
        finish(remote.refresh())
        assertEquals(CheckState.DIFFERS, both().check!!.state)
        assertEquals("Nothing left to check", finish(remote.check()))
        File(roms, "gba/Both.gba").writeText("other")
        finish(remote.refresh())
        assertEquals(FileCheck(CheckState.DIFFERS, sizes = true), both().check!!.copy(mark = null))
    }

    @Test fun aBusyRommAndAJoinThatOutlastsItsWebServerStillPush() {
        remote.connectWithToken(url, "tok")
        finish(remote.refresh())
        romm.busyStarts = 1
        romm.completeStatus = HttpStatusCode.GatewayTimeout
        val msg = finish(remote.push(listOf(File(roms, "gba/Local Only.gba").path)))
        assertEquals("Pushed 1 game", msg)
        assertEquals(listOf("Local Only.gba"), romm.uploads.map { it.first })
        assertEquals("found on RomM once it had joined it", 50, remote.report.value!!.games.single { it.name == "Local Only.gba" }.romId)
    }

    @Test fun aJoinThatNeverArrivesIsReported() {
        remote.connectWithToken(url, "tok")
        finish(remote.refresh())
        romm.completeStatus = HttpStatusCode.GatewayTimeout
        romm.joins = false
        val msg = failed(remote.push(listOf(File(roms, "gba/Local Only.gba").path)))
        assertTrue(msg, msg.contains("Local Only.gba: RomM was still assembling it"))
    }

    private fun failed(id: Long): String {
        await("job $id fails") { jobs.list.value.firstOrNull { it.id == id }?.state == "failed" }
        return jobs.list.value.first { it.id == id }.message!!
    }

    @Test fun aDownloadCutShortIsNotKept() {
        remote.connectWithToken(url, "tok")
        finish(remote.refresh())
        romm.truncate = true
        val msg = failed(remote.pull(listOf(10)))
        assertTrue(msg, msg.contains("expected 10"))
        assertTrue(!File(roms, "gba/Remote Game.gba").exists())
        assertTrue("nothing is left of it", File(roms, ".rommsync").listFiles().isNullOrEmpty())
    }

    @Test fun pullsAreRefusedForUnknownRoms() {
        remote.connectWithToken(url, "tok")
        val id = remote.pull(listOf(10))
        await("fails") { jobs.list.value.single { it.id == id }.state == "failed" }
        assertEquals("Compare with RomM again first", jobs.list.value.single { it.id == id }.message)
    }

    @Test fun aWrongTokenIsRefused() {
        val e = org.junit.Assert.assertThrows(RommException::class.java) { remote.connectWithToken(url, "bad") }
        assertEquals(401, e.status)
        assertEquals(false, remote.connection.value.connected)
    }

    @Test fun devicePairingWaitsForApproval() {
        val c = remote.startPairing(url)
        assertEquals("ABCD-1234", c.pairing!!.code)
        assertEquals("$url/device?code=ABCD-1234", c.pairing!!.verifyUrl)
        await("approved") { remote.connection.value.connected }
        assertEquals("tok", settings.rommToken)
        assertEquals("the device id RomM gave is kept for Save Sync", "dev1", settings.rommDeviceId)
        assertEquals("tester", remote.connection.value.user)
        assertEquals(null, remote.connection.value.pairing)
    }

    @Test fun cancellingAPairingKeepsTheConnection() {
        remote.connectWithToken(url, "tok")
        val c = remote.startPairing(url)
        assertTrue("connected while the new code waits", c.connected)
        assertEquals("ABCD-1234", c.pairing!!.code)
        remote.cancelPairing()
        val after = remote.connection.value
        assertTrue(after.connected)
        assertEquals(null, after.pairing)
        assertEquals("tok", settings.rommToken)
    }

    @Test fun platformFoldersCanBeChanged() {
        remote.connectWithToken(url, "tok")
        remote.setFolder("mystery", "nds")
        finish(remote.refresh())
        val r = remote.report.value!!
        assertEquals("nds", r.platforms.single { it.slug == "mystery" }.folder)
        assertEquals(false, r.platforms.single { it.slug == "mystery" }.guessed)
        assertEquals(emptyList<UnpairedFolder>(), r.unpairedFolders)
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { remote.setFolder("gba", "../etc") }
    }

    @Test fun aFolderRomMLacksCanBeAddedAsAPlatform() {
        remote.connectWithToken(url, "tok")
        finish(remote.refresh())
        romm.refuseAdding = true
        assertTrue(failed(remote.addPlatform("nds")).contains("Sign in again"))
        romm.refuseAdding = false
        romm.answerExisting = true
        assertTrue("a platform RomM had isn't taken from its folder", failed(remote.addPlatform("nds")).contains("already has"))
        assertEquals(emptyMap<String, String>(), settings.rommFolders)
        romm.answerExisting = false
        finish(remote.addPlatform("nds"))
        assertEquals(listOf("nds"), romm.added)
        val r = remote.report.value!!
        assertEquals(emptyList<UnpairedFolder>(), r.unpairedFolders)
        assertEquals("its games can be pushed now", 4, r.games.single { it.name == "Unpaired.nds" }.platformId)
        assertEquals("nds", r.platforms.single { it.id == 4 }.folder)
        org.junit.Assert.assertThrows("only a folder RomM lacks", IllegalArgumentException::class.java) { remote.addPlatform("gba") }
        org.junit.Assert.assertThrows(IllegalArgumentException::class.java) { remote.addPlatform("nds", "../x") }
    }

    @Test fun aDeviceIdIsntKeptForAnotherUser() {
        remote.connectWithToken(url, "tok")
        settings.rommDeviceId = "dev1"
        remote.connectWithToken(url, "tok")
        assertEquals("the same user's", "dev1", settings.rommDeviceId)
        settings.rommUser = "someone else"
        remote.connectWithToken(url, "tok")
        assertEquals(null, settings.rommDeviceId)
        settings.rommDeviceId = "dev1"
        remote.disconnect()
        remote.connectWithToken(url, "tok")
        assertEquals(null, settings.rommDeviceId)
    }

    @Test fun aPushQueuedBeforeSigningInElsewhereSendsNothing() {
        remote.connectWithToken(url, "tok")
        finish(remote.refresh())
        val go = java.util.concurrent.CountDownLatch(1)
        jobs.run("busy") { go.await(); null }
        val push = remote.push(listOf(File(roms, "gba/Local Only.gba").path))
        remote.disconnect()
        remote.connectWithToken(url, "tok")
        go.countDown()
        await("it's cancelled") { jobs.list.value.first { it.id == push }.state == "cancelled" }
        assertEquals(RommJobs.CONNECTION_CHANGED, jobs.list.value.first { it.id == push }.message)
        assertEquals(0, romm.uploads.size)
    }

    @Test fun aPushUnderWayAsTheConnectionChangesIsCancelled() {
        remote.connectWithToken(url, "tok")
        finish(remote.refresh())
        romm.completeStatus = HttpStatusCode.GatewayTimeout
        romm.joins = false
        val path = File(roms, "gba/Local Only.gba").path
        val go = java.util.concurrent.CountDownLatch(1)
        val push = jobs.run("busy") { go.await(); null }.let { remote.push(listOf(path)) }
        go.countDown()
        await("it's sent") { romm.uploads.size == 1 }
        settings.rommUser = "someone else"
        remote.connectWithToken(url, "tok")
        await("it ends") { jobs.list.value.first { it.id == push }.state == "cancelled" }
        assertEquals(RommJobs.CONNECTION_CHANGED, jobs.list.value.first { it.id == push }.message)
    }

    @Test fun anArchiveIsReadOnceUntilItChanges() {
        remote.connectWithToken(url, "tok")
        val zip = File(roms, "gba/Mine.zip")
        fun write(text: String) = java.util.zip.ZipOutputStream(zip.outputStream()).use { z -> z.putNextEntry(java.util.zip.ZipEntry("a")); z.write(text.toByteArray()); z.closeEntry() }
        write("one")
        finish(remote.refresh())
        val first = hashes.archives[zip.absolutePath]!!
        finish(remote.refresh())
        assertEquals(1, hashes.archivesRead)
        write("another")
        finish(remote.refresh())
        assertEquals(2, hashes.archivesRead)
        assertTrue(first != hashes.archives[zip.absolutePath])
    }
}
