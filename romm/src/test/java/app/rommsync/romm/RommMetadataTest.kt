package app.rommsync.romm

import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.roms.HashCache
import app.rommsync.roms.RomHashes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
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
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Notes, matches, the order of sources and patches, against a small server standing in for RomM. */
class RommMetadataTest {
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

    private object NoCache : HashCache {
        override fun get(path: String, size: Long, modified: Long): RomHashes? = null
        override fun put(path: String, size: Long, modified: Long, hashes: RomHashes) {}
        override fun rename(from: String, to: String) {}
    }

    private class Folder(val root: File) : PullDestination {
        override fun refuse(rom: RommRom, folder: String): String? = "already here".takeIf { File(root, "$folder/${rom.fsName}").exists() }
        override fun staging(rom: RommRom, folder: String) = File(root, ".staging/${rom.id}")
        override fun deliver(rom: RommRom, folder: String, got: File) = File(root, "$folder/${rom.fsName}").also { check(got.renameTo(it)) }
    }

    private class Asked(val line: String, val body: String)
    private val asked = CopyOnWriteArrayList<Asked>()
    /** Answers by the start of the request line, tried in order: status, extra headers, body. */
    private val answers = CopyOnWriteArrayList<Pair<String, () -> Triple<String, String, String>>>()
    private fun on(request: String, body: String, status: String = "200 OK", headers: String = "") { answers.add(0, request to { Triple(status, headers, body) }) }

    private val socket = ServerSocket(0)
    private val url get() = "http://127.0.0.1:${socket.localPort}"
    private val client get() = RommClient(url, "tok", retryWaits = listOf(10L))

    private fun serve(s: Socket) { s.use {
        val input = s.getInputStream()
        fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()) } }
        val head = generateSequence { line() }.takeWhile { it.isNotEmpty() }.toList()
        val length = head.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0
        val req = Asked(head.firstOrNull() ?: return, String(input.readNBytes(length)))
        asked += req
        val (status, headers, body) = answers.firstOrNull { req.line.startsWith(it.first) }?.second?.invoke() ?: Triple("404 Not Found", "", "{}")
        val bytes = body.toByteArray()
        s.getOutputStream().apply { write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n$headers\r\n".toByteArray()); write(bytes); flush() }
    }
    }

    private val rom = """{"id": 10, "platform_id": 1, "fs_name": "Game.gba", "fs_size_bytes": 4, "name": "NAME", "files": [{"id": 100, "file_name": "Game.gba", "full_path": "roms/gba/Game.gba", "file_size_bytes": 4}]}"""
    private val config = """{"CONFIG_FILE_WRITABLE": true, "SCAN_METADATA_PRIORITY": ["igdb", "moby", "ss"], "SCAN_ARTWORK_PRIORITY": ["sgdb", "igdb"],
        "SCAN_ARTWORK_PRIORITY_OVERRIDES": {"url_cover": ["ss"]}, "SCAN_REGION_PRIORITY": ["us", "eu"], "SCAN_LANGUAGE_PRIORITY": ["en"], "SCAN_MEDIA": ["box2d"],
        "GAMELIST_AUTO_EXPORT_ON_SCAN": true, "GAMELIST_MEDIA_THUMBNAIL": "box2d", "GAMELIST_MEDIA_IMAGE": "screenshot", "PEGASUS_AUTO_EXPORT_ON_SCAN": false}"""

    @Before fun setUp() {
        thread(isDaemon = true) { while (true) { val s = runCatching { socket.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { serve(s) } } } }
        on("GET /api/heartbeat", """{"SYSTEM": {"VERSION": "5.5.2"}, "METADATA_SOURCES": {"IGDB_API_ENABLED": true, "MOBY_API_ENABLED": false, "STEAMGRIDDB_API_ENABLED": true}, "ROM_PATCHER": {"SUPPORTED_EXTENSIONS": [".ips", ".bps"]}}""")
        on("GET /api/users/me", """{"id": 1, "username": "tester"}""")
        on("GET /api/platforms", """[{"id": 1, "slug": "gba", "fs_slug": "gba"}]""")
        on("GET /api/roms?", """{"items": [$rom], "total": 1}""")
        on("GET /api/config", config)
    }

    @After fun tearDown() { socket.close() }

    @Test fun theServerSaysWhatItHasSetUp() {
        val s = client.server()
        assertEquals(setOf("igdb", "sgdb", "gamelist"), s.sources)
        assertEquals(listOf(".ips", ".bps"), s.patchTypes)
    }

    @Test fun theServerTellsOfItsLibrary() {
        on("GET /api/heartbeat", """{"SYSTEM": {"VERSION": "5.5.2"}, "CONVERTO": {"ENABLED": true}, "METADATA_SOURCES": {"IGDB_API_ENABLED": true}, "TASKS": {"ENABLE_SCHEDULED_RESCAN": true, "SCHEDULED_RESCAN_CRON": "0 3 * * *"}}""")
        val stats = """"PLATFORMS": 2, "ROMS": 30, "SAVES": 4, "STATES": 5, "SCREENSHOTS": 6, "TOTAL_FILESIZE_BYTES": 5000000000"""
        on("GET /api/stats", "{$stats}")
        on("GET /api/stats?include_platform_stats=true", """{$stats, "METADATA_COVERAGE": {"1": [{"source": "igdb", "matched": 10}], "2": [{"source": "igdb", "matched": 5}, {"source": "ss", "matched": 1}]}, "REGION_BREAKDOWN": {"1": [{"region": "USA", "count": 3}]}}""")
        val a = client.about()
        assertEquals(listOf(2, 30, 4, 5, 6), listOf(a.platforms, a.games, a.saves, a.states, a.screenshots))
        assertEquals(5_000_000_000, a.bytes)
        assertEquals("0 3 * * *", a.rescan)
        assertTrue(a.compresses)
        assertNull(a.matches)
        client.about(matches = true).let {
            assertEquals(mapOf("igdb" to 15, "ss" to 1), it.matches)
            assertEquals(mapOf(1 to listOf("igdb" to 10), 2 to listOf("igdb" to 5, "ss" to 1)), it.matchesOf)
            assertEquals(mapOf(1 to listOf("USA" to 3)), it.regionsOf)
        }
        // An older one says less.
        on("GET /api/heartbeat", """{"SYSTEM": {"VERSION": "5.0.0"}, "TASKS": {"ENABLE_SCHEDULED_RESCAN": false, "SCHEDULED_RESCAN_CRON": "0 3 * * *"}}""")
        on("GET /api/stats", """{"ROMS": 1}""")
        assertNull(client.about().rescan)
        assertEquals(1, client.about(matches = true).games)
    }

    @Test fun logsAndEventsAreRead() {
        on("GET /api/logs?limit=5", """[{"ts": 1000, "level": "INFO", "module": "scan", "message": "Found 1"}]""")
        assertEquals(listOf(RommLog(1000, "INFO", "scan", "Found 1")), client.logs(5))
        on("GET /api/audit-events?limit=200&offset=0&actor_id=2&category=library&search=a%20b&since=2026-12-01T00%3A00%3A00Z", """{"items": [{"id": 9, "action": "rom.edit", "category": "library", "occurred_at": "2026-12-28T10:00:00Z", "actor_kind": "user", "actor": {"id": 2, "username": "tester"}, "actor_name": "tester", "target_type": "rom", "target_id": "10", "target_name": "Game", "ip_address": null, "device_id": null, "device_name": null, "data": {"changed": ["name"]}}], "total": 1, "max_id": 9}""")
        val page = client.events(EventFilter(2, "library", " a b ", "2026-12-01T00:00:00Z"))
        assertEquals(listOf("rom.edit" to "tester"), page.items.map { it.action to it.actor?.username })
        assertEquals(9L, page.maxId)
    }

    @Test fun aGamesScreenshotsAreListedNewestFirst() {
        on("GET /api/roms/10 ", """{"id": 10, "user_screenshots": [{"id": 9}], "all_user_screenshots": [
            {"id": 1, "created_at": "2026-12-01T10:00:00+00:00", "username": "tester"}, {"id": 2, "created_at": "2026-12-03T10:00:00+00:00", "username": "other"},
            {"id": 3, "created_at": "2026-12-04T10:00:00+00:00", "missing_from_fs": true}]}""")
        assertEquals(listOf(2 to "other", 1 to "tester"), client.screenshots(10).map { it.id to it.username })
        on("GET /api/roms/11 ", """{"id": 11}""")
        assertEquals("a RomM that has none", emptyList<RommScreenshot>(), client.screenshots(11))
        // What's served for one has to be a picture.
        on("GET /api/screenshots/1/content", "{}")
        assertThrows(NotAPicture::class.java) { client.screenshot(1) }
    }

    @Test fun screenshotsAreSharedAndDeleted() {
        on("GET /api/roms/10 ", """{"id": 10, "all_user_screenshots": [{"id": 1, "file_name": "a.png", "file_size_bytes": 5, "is_public": true}, {"id": 2}]}""")
        assertEquals(listOf(Triple(true, "a.png", 5L), Triple(false, "", 0L)), client.screenshots(10).map { Triple(it.public, it.fileName, it.size) })
        on("PUT /api/screenshots/1", """{"id": 1}""")
        client.shareScreenshot(1, false)
        assertEquals("""{"is_public":false}""", asked.last().body)
        on("DELETE /api/screenshots/1", "", "204 No Content")
        client.deleteScreenshot(1)
        on("DELETE /api/screenshots/2", """{"detail": "Forbidden"}""", "403 Forbidden")
        assertEquals(403, assertThrows(RommException::class.java) { client.deleteScreenshot(2) }.status)
    }

    @Test fun playsAndScreenshotsAreSent() {
        on("POST /api/play-sessions", """{"results": [{"index": 0, "status": "created", "id": 1, "detail": null}, {"index": 1, "status": "error", "detail": "no"}], "created_count": 1, "skipped_count": 1}""", "201 Created")
        val play = RommPlay(10, "2026-12-28T10:00:00Z", "2026-12-28T10:30:00Z", 1_700_000)
        assertEquals(listOf("created", "error"), client.addPlays(listOf(play, play), "dev").map { it.status })
        assertTrue(asked.last().body.startsWith("""{"device_id":"dev","sessions":[{"rom_id":10,"start_time":"2026-12-28T10:00:00Z","end_time":"2026-12-28T10:30:00Z","duration_ms":1700000}"""))
        on("POST /api/screenshots?rom_id=10", """{"id": 1}""")
        client.addScreenshot(10, tmp.newFile("Screenshot_1.png").apply { writeText("png") })
        assertTrue(asked.last().body.contains("name=\"screenshotFile\"; filename=\"Screenshot_1.png\""))
    }

    @Test fun notesAreReadWrittenAndRemoved() {
        on("GET /api/roms/10/notes", """[{"id": 3, "title": "Codes", "content": "Up up", "is_public": true, "tags": null, "updated_at": "2026-12-01T10:00:00Z", "user_id": 1, "username": "tester"}]""")
        on("PUT /api/roms/10/notes/3", """{"id": 3, "title": "T"}""")
        on("DELETE /api/roms/10/notes/3", """{"message": "ok"}""")
        on("POST /api/roms/10/notes", """{"detail": "Forbidden"}""", "403 Forbidden")
        assertEquals(RommNote(3, "Codes", "Up up", true, "2026-12-01T10:00:00Z", "tester"), client.notes(10).single())
        client.updateNote(10, 3, "T", "", false)
        assertEquals("""{"title":"T","content":"","is_public":false}""", asked.last().body)
        client.deleteNote(10, 3)
        assertEquals(403, assertThrows(RommException::class.java) { client.addNote(10, "T", "x", false) }.status)
    }

    @Test fun theTokenWaitsForTheServerToBeProven() {
        val api = RommClient(url, "tok", retryWaits = listOf(10L), beforeToken = { throw ServerUnproven("not it") })
        assertEquals("5.5.2", api.heartbeat())
        val before = asked.size
        assertThrows(ServerUnproven::class.java) { api.me() }
        assertThrows(ServerUnproven::class.java) { api.upload(1, tmp.newFile("rom.gba").apply { writeText("rom") }, "rom.gba") }
        // The token's gate comes first.
        assertThrows(ServerUnproven::class.java) { api.download(10, "Game.gba", null, File(tmp.root, "got"), 4, ResumeMark(File(tmp.root, "mark"))) }
        assertEquals("nothing was sent", before, asked.size)
    }

    @Test fun signingOutDeletesOnlyThisDevicesOwnToken() {
        on("GET /api/client-tokens", """[{"id": 4, "scopes": ["me.read"], "device_id": "dev"}, {"id": 5, "scopes": ["me.read"], "device_id": "dev"}]""")
        on("DELETE /api/client-tokens/4", "{}", "403 Forbidden")
        on("DELETE /api/client-tokens/5", "null")
        assertTrue(client.revokeSignIn("dev"))
        // One the user made: it sees others' too, or may delete them.
        fun left(list: String) { on("GET /api/client-tokens", list); val n = asked.size; assertFalse(client.revokeSignIn("dev")); assertEquals(n + 1, asked.size) }
        left("""[{"id": 5, "scopes": ["me.read"], "device_id": "dev"}, {"id": 6, "scopes": ["me.read"], "device_id": null}]""")
        left("""[{"id": 5, "scopes": ["me.read", "me.write"], "device_id": "dev"}]""")
        assertFalse(client.revokeSignIn(null))
    }

    @Test fun aSaveTooBigIsRefused() {
        on("GET /api/saves/1/content", "x".repeat(50))
        val dest = File(tmp.root, "save.srm")
        assertThrows(IOException::class.java) { RommClient(url, "tok", maxSave = 49).downloadSave(1, null, null, dest) }
        RommClient(url, "tok", maxSave = 50).downloadSave(1, null, null, dest)
        assertEquals(50, dest.length())
    }

    @Test fun onePlatformsGamesAreAskedForAlone() {
        on("GET /api/roms?", """{"items": [{"id": 1, "platform_id": 7, "fs_name": "a.apk"}], "total": 1}""")
        assertEquals(listOf(1), client.roms(platformId = 7).map { it.id })
        assertTrue("platform_ids=7" in asked.last().line)
        client.roms()
        assertFalse("platform_ids" in asked.last().line)
    }

    @Test fun aServerRepeatingItselfIsLeft() {
        val page = (1..250).joinToString(",") { """{"id": $it, "platform_id": 1, "fs_name": "$it.gba"}""" }
        on("GET /api/roms?", """{"items": [$page]}""")
        assertThrows(IOException::class.java) { client.roms() }
    }

    @Test fun firmwareIsListedDownloadedAndUploaded() {
        on("GET /api/firmware?platform_id=1 ", """[{"id": 5, "platform_id": 1, "file_name": "gba bios.bin", "file_size_bytes": 4, "sha1_hash": "ab", "is_verified": true, "missing_from_fs": false}]""")
        on("GET /api/firmware/5/content/gba%20bios.bin ", "BIOS")
        on("POST /api/firmware?platform_id=1 ", """{"uploaded": 1, "firmware": []}""")
        val f = client.firmware(1).single()
        assertEquals(RommFirmware(5, "gba bios.bin", 4, "ab", verified = true), f)
        val got = File(tmp.root, "got.bin")
        client.downloadFirmware(f, got, ResumeMark(File(tmp.root, "mark")))
        assertEquals("BIOS", got.readText())
        // Not what RomM lists: refused.
        assertThrows(IOException::class.java) { client.downloadFirmware(f.copy(size = 5), got, ResumeMark(File(tmp.root, "mark2"))) }
        val sent = ArrayList<Long>()
        client.uploadFirmware(1, got.also { it.writeText("BIOS") }, onBytes = { sent += it })
        assertTrue(asked.last().body, "name=\"files\"; filename=\"got.bin\"" in asked.last().body && "\r\n\r\nBIOS\r\n--" in asked.last().body)
        assertEquals(listOf(4L), sent)
        assertThrows(java.util.concurrent.CancellationException::class.java) { client.uploadFirmware(1, got, isCancelled = { true }) }
        on("POST /api/firmware", """{"uploaded": 0, "firmware": []}""")
        assertThrows(IOException::class.java) { client.uploadFirmware(1, got) }
    }

    @Test fun anExtraGoesIntoItsGamesFolder() {
        on("GET /api/heartbeat", """{"SYSTEM": {"VERSION": "5.5.2"}}""")
        on("POST /api/roms/upload/start", """{"upload_id": "u1"}""")
        on("PUT /api/roms/upload/u1", "{}")
        on("POST /api/roms/upload/u1/complete", "{}")
        val f = tmp.newFile("Up.nsp").apply { writeText("data") }
        assertTrue(client.upload(1, f, f.name, 10, "update"))
        assertEquals("""{"filename":"Up.nsp","rom_id":10,"folder":"update"}""", asked.first { it.line.startsWith("POST /api/roms/upload/start") }.body)
        client.upload(1, f, f.name)
        assertEquals("""{"filename":"Up.nsp"}""", asked.last { it.line.startsWith("POST /api/roms/upload/start") }.body)
        on("POST /api/roms/upload/start", """{"detail": "File Up.nsp already exists in the game folder"}""", "409 Conflict")
        assertEquals(409, assertThrows(RommException::class.java) { client.upload(1, f, f.name, 10, "update") }.status)
        // An older one would add it as a game: nothing is sent.
        on("GET /api/heartbeat", """{"SYSTEM": {"VERSION": "5.2.9"}}""")
        val before = asked.count { it.line.startsWith("POST") }
        assertThrows(java.io.IOException::class.java) { client.upload(1, f, f.name, 10, "update") }
        assertEquals(before, asked.count { it.line.startsWith("POST") })
    }

    @Test fun onlyTheGameItselfIsPulledFromAFolderWithItsDlc() {
        val both = """{"id": 10, "platform_id": 1, "fs_name": "Game", "fs_size_bytes": 13, "has_nested_single_file": true, "files": [
            {"id": 100, "file_name": "Game.gba", "full_path": "roms/gba/Game/Game.gba", "file_size_bytes": 4}, {"id": 101, "file_name": "Up.gba", "full_path": "roms/gba/Game/update/Up.gba", "file_size_bytes": 9, "category": "update"}]}"""
        on("GET /api/roms?", """{"items": [$both], "total": 1}""")
        on("GET /api/roms/10/content/Game.gba?file_ids=100 ", "GAME")
        val jobs = Jobs(keepFinishedMs = 60_000)
        val dest = Folder(tmp.newFolder("ROMs"))
        File(dest.root, "gba").mkdirs()
        val r = RemoteLibrary(Settings(), { listOf(dest.root) }, dest, NoCache, jobs, tmp.root.resolve("cache"), "Nova", "1.0", client = { u, t -> RommClient(u, t, retryWaits = listOf(10L)) }, gamesAlone = true)
        r.connectWithToken(url, "tok")
        finish(jobs, r.refresh())
        assertEquals(listOf("Game.gba" to 4L), r.report.value!!.games.map { it.remoteName to it.remoteSize })
        assertEquals("done", finish(jobs, r.pull(listOf(10))).state)
        assertEquals("GAME", File(dest.root, "gba/Game.gba").readText())
        finish(jobs, r.refresh())
        assertEquals("name", r.report.value!!.games.single().pairedBy)
        // What RomM has beside it is still known.
        assertEquals("update", r.rom(10)!!.files[1].category)
    }

    @Test fun filesLeftOutOfAFolderGameArentPulled() {
        val both = """{"id": 10, "platform_id": 1, "fs_name": "Game", "fs_size_bytes": 17, "has_multiple_files": true, "files": [
            {"id": 100, "file_name": "a.cue", "full_path": "roms/gba/Game/a.cue", "file_size_bytes": 4}, {"id": 101, "file_name": "a.bin", "full_path": "roms/gba/Game/a.bin", "file_size_bytes": 4}, {"id": 102, "file_name": "Up.bin", "full_path": "roms/gba/Game/update/Up.bin", "file_size_bytes": 9}]}"""
        on("GET /api/roms?", """{"items": [$both], "total": 1}""")
        on("GET /api/roms/10/content/a.cue?file_ids=100 ", "CUE!")
        on("GET /api/roms/10/content/a.bin?file_ids=101 ", "BIN!")
        val jobs = Jobs(keepFinishedMs = 60_000)
        val dest = Folder(tmp.newFolder("ROMs"))
        File(dest.root, "gba").mkdirs()
        val r = RemoteLibrary(Settings(), { listOf(dest.root) }, dest, NoCache, jobs, tmp.root.resolve("cache"), "Nova", "1.0", client = { u, t -> RommClient(u, t, retryWaits = listOf(10L)) }, gamesAlone = true)
        r.connectWithToken(url, "tok")
        finish(jobs, r.refresh())
        assertEquals("done", finish(jobs, r.pull(listOf(10), leaveOut = setOf(102))).state)
        assertEquals(listOf("a.bin", "a.cue"), File(dest.root, "gba/Game").list()!!.sorted())
        assertTrue(asked.none { "Up.bin" in it.line })
    }

    @Test fun aMatchSetsItsSourcesAndClearsTheOthers() {
        on("GET /api/search/roms", """[{"platform_id": 1, "name": "Zelda", "summary": "", "igdb_id": 7, "moby_id": null, "flashpoint_id": "", "igdb_url_cover": "https://i/t_cover_big/a.jpg", "sgdb_url_cover": "https://s/b.png", "is_identified": true, "is_unidentified": false}]""")
        on("PUT /api/roms/10", rom)
        val m = client.searchMatches(10, "Zelda & co", byId = false).single()
        assertTrue(asked.last().line, "rom_id=10&search_term=Zelda%20%26%20co&search_by=name" in asked.last().line)
        assertEquals(listOf("igdb"), m.sources)
        assertEquals(listOf("igdb", "sgdb"), m.covers.map { it.first })
        client.matchRom(10, m, m.covers[0].second)
        val sent = asked.last().body
        fun field(n: String) = sent.substringAfter("name=\"$n\"\r\n\r\n", "absent").substringBefore("\r\n")
        assertEquals(listOf("Zelda", "7", "", "", "https://i/t_1080p/a.jpg"), listOf("name", "igdb_id", "moby_id", "flashpoint_id", "url_cover").map(::field))
        // Sources a search doesn't ask, a missing summary and the file's name are left to RomM.
        for (n in listOf("ra_id", "hasheous_id", "summary", "fs_name")) assertEquals(n, "absent", field(n))
    }

    @Test fun changingTheOrderKeepsTheOtherScanSettings() {
        on("PUT /api/config/scan", "null")
        val was = client.scanOrder()
        client.setScanOrder(was, listOf("ss", "igdb", "moby"), was.artwork)
        val sent = Json.parseToJsonElement(asked.last { it.line.startsWith("PUT") }.body).jsonObject
        assertEquals("""["ss","igdb","moby"]""", sent["metadata_priority"].toString())
        assertEquals("""["ss"]""", sent["cover_priority"].toString())
        assertEquals(JsonNull, sent["manual_priority"])
        assertEquals("""["us","eu"]""", sent["region_priority"].toString())
        assertEquals("true", sent["gamelist_export"].toString())
        assertEquals(12, sent.size)
        // Changed in the web UI since: not overwritten.
        on("GET /api/config", config.replace("\"igdb\", \"moby\", \"ss\"", "\"moby\", \"igdb\", \"ss\""))
        val before = asked.count { it.line.startsWith("PUT") }
        assertThrows(IOException::class.java) { client.setScanOrder(was, listOf("ss"), was.artwork) }
        on("GET /api/config", config.replace("\"CONFIG_FILE_WRITABLE\": true", "\"CONFIG_FILE_WRITABLE\": false"))
        assertThrows(IOException::class.java) { client.setScanOrder(was, listOf("ss"), was.artwork) }
        assertEquals(before, asked.count { it.line.startsWith("PUT") })
    }

    @Test fun sourcesNotSetUpKeepTheirPlaces() {
        val order = listOf("igdb", "moby", "ss", "ra")
        val shown = ScanOrder.shown(order, setOf("igdb", "ss", "ra", "libretro"))
        assertEquals(listOf("igdb", "ss", "ra", "libretro"), shown)
        assertEquals(listOf("libretro", "moby", "ra", "igdb", "ss"), ScanOrder.merged(order, listOf("libretro", "ra", "igdb", "ss")))
        assertEquals(order + "libretro", ScanOrder.merged(order, shown))
    }

    private fun library(): Triple<RemoteLibrary, Jobs, Folder> {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val dest = Folder(tmp.newFolder("ROMs"))
        File(dest.root, "gba").mkdirs()
        val r = RemoteLibrary(Settings(), { listOf(dest.root) }, dest, NoCache, jobs, tmp.root.resolve("cache"), "Nova", "1.0", client = { u, t -> RommClient(u, t, retryWaits = listOf(10L)) })
        r.connectWithToken(url, "tok")
        finish(jobs, r.refresh())
        return Triple(r, jobs, dest)
    }

    private fun finish(jobs: Jobs, id: Long): JobInfo = runBlocking {
        withTimeout(20_000) { jobs.list.first { l -> l.any { it.id == id && it.state !in setOf("waiting", "running") } }.first { it.id == id } }
    }

    @Test fun aMatchedRomIsTakenInWithoutComparing() {
        val (r, _, _) = library()
        val gen = r.generationNow()
        assertEquals("NAME", r.rom(10)?.name)
        r.updated(r.rom(10)!!.copy(name = "New"), gen + 1)
        assertEquals("another connection's", "NAME", r.rom(10)?.name)
        r.updated(r.rom(10)!!.copy(name = "New"), gen)
        assertEquals("New", r.rom(10)?.name)
        assertEquals(1, r.details.value)
    }

    @Test fun approvingAgainKeepsWhatWasCompared() {
        val (r, _, _) = library()
        on("POST /api/auth/device/init", """{"device_code": "d", "user_code": "AB", "verification_path_complete": "/pair", "expires_in": 60, "interval": 0}""")
        on("POST /api/auth/device/token", """{"access_token": "tok2", "device_id": "dev", "scopes": ["roms.read", "tasks.run"]}""")
        r.startPairing(url)
        runBlocking { withTimeout(20_000) { r.connection.first { it.pairing == null } } }
        assertEquals(setOf("roms.read", "tasks.run"), r.granted)
        assertEquals("NAME", r.rom(10)?.name)
        assertEquals(1, r.report.value?.games?.size)
    }

    @Test fun aPatchedGameLandsBesideTheOriginal() {
        val (r, jobs, dest) = library()
        val patch = tmp.newFile("Hack.ips").apply { writeText("PATCH") }
        val order = PatchOrder(10, PatchFile(100, "Game.gba", 4), null, PatchSource(patch.name, patch), "Game (Hack).gba", toDevice = true, toRomm = false)
        on("POST /api/roms/100/patch", "patched!", headers = "X-Patch-Validated: true\r\n")
        val done = finish(jobs, r.patch(order))
        assertEquals("done", done.state)
        assertFalse(done.warning)
        assertEquals("patched!", File(dest.root, "gba/Game (Hack).gba").readText())
        assertTrue(asked.last { "/patch" in it.line }.body.contains("name=\"patch_file\"; filename=\"Hack.ips\""))
        assertFalse(File(dest.root, ".staging/-10").exists())
        // Never over what's there.
        assertEquals("failed", finish(jobs, r.patch(order)).state)
        // A patch for another version still applies, with a word about it.
        on("POST /api/roms/100/patch", "odd", headers = "X-Patch-Validated: false\r\n")
        assertTrue(finish(jobs, r.patch(order.copy(name = "Odd.gba"))).warning)
        on("POST /api/roms/100/patch", """{"detail": "Uploaded patch file is empty"}""", "400 Bad Request")
        val failed = finish(jobs, r.patch(order.copy(name = "Bad.gba")))
        assertTrue(failed.message!!, "Uploaded patch file is empty" in failed.message!!)
        assertFalse(File(dest.root, "gba/Bad.gba").exists())
    }

    @Test fun aPatchedGameCanGoToRommAlone() {
        val (r, jobs, dest) = library()
        on("POST /api/roms/100/patch", "patched!")
        on("POST /api/roms/upload/start", """{"upload_id": "u1"}""")
        on("PUT /api/roms/upload/u1", "{}")
        on("POST /api/roms/upload/u1/complete", "{}")
        on("POST /api/tasks/scan", """{"task_id": "t", "status": "finished"}""")
        val order = PatchOrder(10, PatchFile(100, "Game.zip", 4), "Game.gba", PatchSource("Hack.ips", fileId = 101), "Hack.gba", toDevice = false, toRomm = true)
        val done = finish(jobs, r.patch(order))
        assertEquals(done.message, "done", done.state)
        assertEquals("patched!", asked.single { it.line.startsWith("PUT /api/roms/upload/u1") }.body)
        val sent = asked.single { "/patch" in it.line }.body
        assertTrue(sent, "name=\"patch_file_id\"\r\n\r\n101" in sent && "name=\"archive_member_name\"\r\n\r\nGame.gba" in sent)
        assertEquals(emptyList<String>(), File(dest.root, "gba").list()!!.toList())
        assertNull(tmp.root.resolve("cache/patched").listFiles())
        // RomM's own file isn't uploaded over.
        assertEquals("failed", finish(jobs, r.patch(order.copy(name = "game.gba"))).state)
    }

    private val converto = """{"CONFIG_FILE_WRITABLE": true, "CONVERTO": {"download_conversion_enabled": true, "scan_metadata": true, "cache_ttl_hours": 24, "cache_max_size_gb": 7, "platform_formats": {"psx": "chd"}},
        "CONVERTO_LIBRARY_TARGETS": {"ngc": ["iso", "rvz"], "psx": ["chd"]}}"""

    @Test fun aRommThatCantConvertSaysNothingOfIt() {
        assertNull(client.conversion())
        on("GET /api/config", converto)
        assertFalse("off unless the server says it's on", client.conversion()!!.enabled)
        on("GET /api/heartbeat", """{"SYSTEM": {"VERSION": "5.5.2"}, "CONVERTO": {"ENABLED": true}}""")
        assertEquals(RommConversion(true, true, mapOf("psx" to "chd"), mapOf("ngc" to listOf("iso", "rvz"), "psx" to listOf("chd"))), client.conversion())
    }

    @Test fun choosingAFormatKeepsTheOthersAndTheirSettings() {
        on("GET /api/config", converto)
        on("PUT /api/config/converto_settings", "null")
        client.setFormats(mapOf("ngc" to "rvz"))
        assertEquals("""{"download_conversion_enabled":true,"cache_max_size_gb":7,"platform_formats":{"psx":"chd","ngc":"rvz"}}""", asked.last().body)
        client.setFormats(mapOf("psx" to null))
        assertEquals("""{"download_conversion_enabled":true,"cache_max_size_gb":7,"platform_formats":{}}""", asked.last().body)
        on("GET /api/config", converto.replace("\"CONFIG_FILE_WRITABLE\": true", "\"CONFIG_FILE_WRITABLE\": false"))
        val before = asked.count { it.line.startsWith("PUT") }
        assertThrows(IOException::class.java) { client.setFormats(mapOf("ngc" to null)) }
        assertEquals(before, asked.count { it.line.startsWith("PUT") })
    }

    @Test fun aConversionIsOfOnePlatformAndSaysHowFarItIs() {
        on("POST /api/tasks/run/convert_library", """{"task_key": "convert_library", "task_name": "Convert library", "task_id": "t1", "status": "queued", "created_at": "x", "enqueued_at": null}""")
        on("GET /api/tasks/t1", """{"task_id": "t1", "status": "started", "task_type": "conversion", "meta": {"conversion_stats": {"processed": 3, "errors": 1, "total": 9}}}""")
        assertEquals(RommTask("t1", "queued"), client.convert(4))
        // Without the platform RomM would go through all of them, also those kept in a bigger format.
        assertEquals("""{"platform_id":4}""", asked.last().body)
        assertEquals(RommTask("t1", "started", 3, 9), client.task("t1"))
        on("GET /api/tasks/t1", """{"task_id": "t1", "status": "queued", "meta": {"conversion_stats": null}}""")
        assertEquals(-1, client.task("t1").total)
    }
}
