package app.rommsync

import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommRom
import app.rommsync.data.AndroidBackups
import app.rommsync.data.AndroidDevice
import app.rommsync.data.AndroidNames
import app.rommsync.data.Apk
import app.rommsync.data.BackedUpApp
import app.rommsync.data.BundleInfo
import app.rommsync.data.DataPart
import app.rommsync.data.GameFolder
import app.rommsync.data.InstalledApp
import app.rommsync.data.PServer
import app.rommsync.data.RootRunner
import app.rommsync.data.RootShell
import app.rommsync.data.Su
import app.rommsync.data.SaveBundle
import app.rommsync.data.Xapk
import app.rommsync.data.Ignored
import app.rommsync.data.Library
import app.rommsync.data.Where
import app.rommsync.romm.RemoteGame
import app.rommsync.romm.RemotePlatform
import app.rommsync.romm.RemoteReport
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/** Android games between a stand-in device and a small server standing in for RomM. */
class AndroidBackupsTest {
    @get:Rule val tmp = TemporaryFolder()
    private val pkg = "com.example.game"

    // ------------------------------------------------------------------ RomM

    private val socket = ServerSocket(0)
    private val asked = CopyOnWriteArrayList<String>()
    /** The Android games on RomM: name to id. */
    private val roms = java.util.concurrent.ConcurrentHashMap<String, Int>()
    @Volatile private var upload = ""
    @Volatile private var scanWorks = true
    @Volatile private var onComplete: () -> Unit = {}
    private val chunks = java.io.ByteArrayOutputStream()
    @Volatile private var save: ByteArray? = null

    private fun serve(s: Socket) = s.use {
        val input = s.getInputStream()
        fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()) } }
        val head = generateSequence { line() }.takeWhile { it.isNotEmpty() }.toList()
        val body = input.readNBytes(head.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0)
        val at = head[0].substringBeforeLast(' ')
        asked += at
        var status = "200 OK"
        val answer: ByteArray = when {
            at == "GET /api/platforms" -> """[{"id": 7, "slug": "android", "fs_slug": "android"}]"""
            at.startsWith("GET /api/roms?") -> { assertTrue(at, "platform_ids=7" in at); """{"items": [${roms.entries.joinToString(",") { (n, id) -> """{"id": $id, "platform_id": 7, "fs_name": "$n", "fs_size_bytes": 1}""" }}]}""" }
            at == "POST /api/roms/upload/start" -> { upload = Regex("\"filename\":\"(.*?)\"").find(String(body))!!.groupValues[1]; chunks.reset(); """{"upload_id": "u"}""" }
            at == "PUT /api/roms/upload/u" -> { chunks.write(body); "{}" }
            at == "POST /api/roms/upload/u/complete" -> { sent[upload] = chunks.toByteArray(); onComplete(); "{}" }
            at == "POST /api/tasks/scan" -> if (scanWorks) { sent.keys.forEach { roms.putIfAbsent(it, 40 + roms.size) }; """{"task_id": "t", "status": "finished"}""" } else { status = "403 Forbidden"; "{}" }
            at.startsWith("POST /api/saves?") -> { save = part(body); """{"id": 90, "rom_id": 40, "file_name": "x.zip"}""" }
            at.startsWith("GET /api/saves?") -> """[{"id": 90, "rom_id": 40, "file_name": "x.zip", "emulator": "android-app", "updated_at": "2026-01-01T00:00:00Z"}, {"id": 91, "rom_id": 40, "file_name": "y.srm", "emulator": "mGBA", "updated_at": "2027-01-01T00:00:00Z"}]"""
            at.startsWith("GET /api/saves/90/content") -> save!!
            at.startsWith("GET /api/roms/") -> sent.getValue(java.net.URLDecoder.decode(at.substringAfter("/content/").substringBefore('?').replace("+", "%2B"), "UTF-8"))
            else -> { status = "404 Not Found"; "{}" }
        }.let { it as? ByteArray ?: (it as String).toByteArray() }
        s.getOutputStream().apply { write("HTTP/1.1 $status\r\nContent-Length: ${answer.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(answer); flush() }
    }
    private val sent = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()

    /** The file in a form of one. */
    private fun part(body: ByteArray): ByteArray {
        val text = String(body, Charsets.ISO_8859_1)
        val from = text.indexOf("\r\n\r\n") + 4
        return body.copyOfRange(from, text.lastIndexOf("\r\n--", text.length - 5))
    }

    @Before fun setUp() { thread(isDaemon = true) { while (true) { val s = runCatching { socket.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { serve(s) } } } } }
    @After fun tearDown() { socket.close() }

    // ------------------------------------------------------------------ the device

    private var installed: InstalledApp? = null
    private val shared by lazy { File(tmp.root, "data/$pkg").apply { mkdirs() } }
    private val obbs by lazy { File(tmp.root, "obb/$pkg") }
    private var reachesShared = true
    private var reachesObb = true
    private val installs = ArrayList<List<Pair<String, String>>>()
    private val device = object : AndroidDevice {
        override fun apps() = listOfNotNull(installed)
        override fun app(pkg: String) = installed?.takeIf { it.pkg == pkg }
        override fun shared(pkg: String) = shared.takeIf { reachesShared && it.isDirectory }
        override fun obb(pkg: String) = obbs.takeIf { reachesObb }
        override fun install(pkg: String, apks: List<Apk>, isCancelled: () -> Boolean) {
            installs += apks.map { a -> a.name to a.open().use { it.readBytes().decodeToString().also { t -> assertEquals(a.size, t.length.toLong()) } } }
            installed = game()
        }
    }
    private fun apk(name: String, text: String) = File(tmp.root, "apps/$name").apply { parentFile!!.mkdirs(); writeText(text) }
    private fun game(vararg splits: File, version: String = "1.2") = InstalledApp(pkg, "Game: The (Best)", version, 12, listOf(apk("base.apk", "BASE")) + splits, isGame = true)
    private fun put(dir: File, path: String, text: String) = File(dir, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun tree(dir: File) = SaveBundle.filesIn(dir).associate { (p, f) -> p to f.readText() }

    private val jobs = Jobs(keepFinishedMs = 60_000)
    private var compared = 0
    private val backups by lazy { AndroidBackups(jobs, { 1 }, { RommClient("http://127.0.0.1:${socket.localPort}", "tok", retryWaits = emptyList()) }, device, { null }, File(tmp.root, "cache"), File(tmp.root, "Backups"), { compared++ }, pollMs = 10, waitMs = 50) }
    private fun finish(id: Long): JobInfo = runBlocking { withTimeout(20_000) { jobs.list.first { l -> l.any { it.id == id && it.state !in setOf("waiting", "running") } }.first { it.id == id } } }
    private fun copies() = roms.map { (n, id) -> AndroidNames.parse(RommRom(id, 7, n, size = sent[n]?.size?.toLong() ?: 0))!! }

    // ------------------------------------------------------------------ tests

    @Test fun namesSayWhichAppAndVersion() {
        val name = AndroidNames.of(game(), packed = false)
        assertEquals("Game The Best (v1.2) [com.example.game].apk", name)
        assertEquals(BackedUpApp(RommRom(1, 7, name), pkg, "1.2"), AndroidNames.parse(RommRom(1, 7, name)))
        assertNull(AndroidNames.parse(RommRom(1, 7, "Some Game.apk")))
        assertNull(AndroidNames.parse(RommRom(1, 7, "Some Game [USA].apk")))
        val long = AndroidNames.of(game().copy(label = "ゲ".repeat(300), version = "../../x"), packed = true)
        assertTrue(long, long.toByteArray().size <= 255 && '/' !in long && long.endsWith("[$pkg].xapk"))
        for (bad in listOf("game", "com..game", "com.a'b", "com.a b", "../x.y", "com.a;id", "")) assertFalse(bad, AndroidNames.validPackage(bad))
    }

    @Test fun aGameAndItsSaveGoToRommAndComeBack() {
        installed = game()
        put(shared, "files/save.dat", "progress")
        put(shared, "cache/junk", "x")
        val done = finish(backups.backUp(listOf(pkg)))
        assertEquals(done.message, "done", done.state)
        assertEquals("BASE", String(sent.getValue("Game The Best (v1.2) [com.example.game].apk")))
        assertTrue(asked.any { it.startsWith("POST /api/saves?rom_id=40&emulator=android-app&slot=android-data") })
        assertEquals(1, compared)
        // Again: only its save goes.
        val before = asked.count { "upload/start" in it }
        assertEquals("done", finish(backups.backUp(listOf(pkg))).state)
        assertEquals(before, asked.count { "upload/start" in it })

        // On from there, with a leftover the old save doesn't have.
        put(shared, "files/save.dat", "later")
        put(shared, "files/save.dat-journal", "stale")
        val save = backups.saves(copies()).single()
        val back = finish(backups.restore(pkg, "Game", null, save))
        assertEquals(back.message, "done", back.state)
        assertEquals(mapOf("files/save.dat" to "progress", "cache/junk" to "x"), tree(shared))
        // What was there is kept.
        val kept = File(tmp.root, "Backups/Android/$pkg").listFiles()!!.single()
        ZipFile(kept).use { z -> assertEquals("later", z.getInputStream(z.getEntry("shared/files/save.dat")).use { it.readBytes().decodeToString() }) }
        assertFalse(File(tmp.root, "cache").exists())
    }

    @Test fun aGameOfSeveralFilesIsPackedAndInstalledWhole() {
        installed = game(apk("split_config.arm64_v8a.apk", "ARM"))
        put(obbs, "main.12.$pkg.obb", "OBB")
        assertEquals("done", finish(backups.backUp(listOf(pkg))).state)
        val name = "Game The Best (v1.2) [com.example.game].xapk"
        val xapk = File(tmp.root, "x.xapk").apply { writeBytes(sent.getValue(name)) }
        ZipFile(xapk).use { z -> assertEquals(setOf("manifest.json", "$pkg.apk", "split_config.arm64_v8a.apk", "Android/obb/$pkg/main.12.$pkg.obb"), z.entries().toList().map { it.name }.toSet()) }
        installed = null
        obbs.deleteRecursively()
        val back = finish(backups.restore(pkg, "Game", copies().single(), null))
        assertEquals(back.message, "done", back.state)
        assertEquals(listOf("BASE", "ARM"), installs.single().map { it.second })
        assertEquals(mapOf("main.12.$pkg.obb" to "OBB"), tree(obbs))
    }

    @Test fun withoutAScanTheUserHearsTheSaveIsntThere() {
        installed = game()
        scanWorks = false
        put(shared, "files/save.dat", "progress")
        val j = finish(backups.backUp(listOf(pkg)))
        assertEquals("failed", j.state)
        assertTrue(j.message, "not listed on RomM yet" in j.message!!)
        assertNull(save)
    }

    @Test fun whatCantBeReachedIsSaid() {
        installed = game()
        reachesShared = false
        val j = finish(backups.backUp(listOf(pkg)))
        assertEquals("done", j.state)
        assertTrue(j.message, "No save data" in j.message!!)
        assertNull(save)
    }

    @Test fun hiddenExpansionFilesAreSaidAndSentOnceTheyreSeen() {
        installed = game()
        put(obbs, "main.12.$pkg.obb", "OBB")
        reachesObb = false
        val j = finish(backups.backUp(listOf(pkg)))
        assertTrue(j.message, j.warning && "Expansion files" in j.message!!)
        reachesObb = true
        assertFalse(finish(backups.backUp(listOf(pkg))).warning)
        assertTrue(sent.keys.any { it.endsWith(".xapk") })
    }

    @Test fun oneOfTwoWithTheSameNameFailingLeavesTheOther() {
        val other = game().copy(pkg = "com.example.gone", apks = listOf(File(tmp.root, "none.apk")))
        installed = game()
        val both = object : AndroidDevice by device { override fun app(pkg: String) = if (pkg == other.pkg) other else device.app(pkg) }
        put(shared, "files/save.dat", "progress")
        val two = AndroidBackups(jobs, { 1 }, { RommClient("http://127.0.0.1:${socket.localPort}", "tok", retryWaits = emptyList()) }, both, { null }, File(tmp.root, "cache"), File(tmp.root, "Backups"), {}, pollMs = 10, waitMs = 50)
        val j = finish(two.backUp(listOf(other.pkg, pkg)))
        assertTrue(j.message, j.message!!.startsWith("Backed up 1 game, 1 with save data") && "Not backed up: " in j.message!!)
        assertEquals("Backed up some of 2 Android games", app.rommsync.ui.activityTitle(j))
    }

    @Test fun cancelledWhileRommJoinsTheAppItGoesNoFurther() {
        installed = game()
        val stuck = java.util.concurrent.CountDownLatch(1)
        onComplete = { jobs.list.value.filter { it.state == "running" }.forEach { jobs.cancel(it.id) }; stuck.await() }
        try { assertEquals("cancelled", finish(backups.backUp(listOf(pkg))).state) } finally { stuck.countDown() }
        assertTrue(asked.none { "tasks/scan" in it })
    }

    @Test fun aRestoreDownloadsBesideASyncAndCancelledThereChangesNothing() {
        installed = game()
        put(shared, "files/save.dat", "one")
        assertEquals("done", finish(backups.backUp(listOf(pkg))).state)
        put(shared, "files/save.dat", "two")
        val go = java.util.concurrent.CountDownLatch(1)
        val syncing = java.util.concurrent.CountDownLatch(1)
        jobs.run("Saves", lane = app.rommsync.jobs.Lane.SYNC) { syncing.countDown(); go.await(); null }
        syncing.await()
        try {
            val id = backups.restore(pkg, "Game", null, backups.saves(copies()).first())
            runBlocking { withTimeout(20_000) { jobs.list.first { l -> l.first { it.id == id }.alone } } }
            assertTrue("it has been downloaded", asked.any { "saves/90/content" in it })
            jobs.cancel(id)
            assertEquals("cancelled", finish(id).state)
        } finally { go.countDown() }
        assertEquals("two", File(shared, "files/save.dat").readText())
    }

    @Test fun aFolderMakesWayForAFile() {
        put(shared, "files/slot/old.dat", "x")
        ZipFile(zip(info(), "shared/files/slot" to "file")).use { z ->
            SaveBundle.replace(z, DataPart.SHARED, SaveBundle.read(z, pkg).second.getValue(DataPart.SHARED), shared, File(tmp.root, "s"))
        }
        assertEquals(mapOf("files/slot" to "file"), tree(shared))
    }

    /** A restore as root that was cut off, or can't be finished, gives the old data back. */
    @Test fun rootsOldDataIsNeverLost() = rootsOldDataIsNeverLost { change -> Su { listOf("sh", "-c", change(it)) } }
    @Test fun rootsOldDataIsNeverLostThroughPserver() = rootsOldDataIsNeverLost { change -> pserver(change) }
    private fun rootsOldDataIsNeverLost(runner: ((String) -> String) -> RootRunner) {
        val shell = RootShell(runner { it })
        val dir = File(tmp.root, "game")
        val folder = GameFolder.at(dir, DataPart.PRIVATE)
        // Cut off: part of the new is in, the old is still aside.
        put(dir, ".rommsync-old/files/save", "mine"); put(dir, ".rommsync-old/..odd", "mine too"); put(dir, "files/save", "half"); put(dir, ".rommsync-new/databases/x", "new")
        val seen = HashMap<String, String>()
        shell.read(folder) { seen[it.path] = it.content.readBytes().decodeToString() }
        assertEquals(mapOf("files/save" to "mine", "..odd" to "mine too"), seen)
        assertEquals(seen, tree(dir))
        // Cut off once all of the old was aside, and the game was opened since: what's there now isn't the old.
        put(dir, ".rommsync-old/files/save", "mine"); put(dir, ".rommsync-old/..odd", "mine too"); File(dir, ".rommsync-swap").mkdir()
        put(dir, "files/save", "blank"); put(dir, ".rommsync-new/files/save", "new"); put(dir, "databases/x", "new")
        File(dir, "..odd").delete()
        shell.read(folder) { it.content.readBytes() }
        assertEquals(seen, tree(dir))
        // Can't be finished: a link in the way, where the new has a folder. It makes way too.
        Files.createSymbolicLink(File(dir, "databases").toPath(), File("nowhere").toPath())
        ZipFile(zip(info(), "private/databases/save.db" to "new", "private/..odd" to "newer")).use { z ->
            val files = SaveBundle.read(z, pkg).second.getValue(DataPart.PRIVATE)
            // mv that fails for the new files only.
            val failing = RootShell(runner { "mv() { case \"\$1\" in */.rommsync-new/databases) return 1;; esac; command mv \"\$@\"; }\n$it" })
            assertThrows(IOException::class.java) { failing.replace(z, files, folder) { false } }
            assertEquals(seen, tree(dir))
            // Nor half way through the new: none of it stays.
            val half = RootShell(runner { "mv() { case \"\$1\" in */.rommsync-new/..odd) return 1;; esac; command mv \"\$@\"; }\n$it" })
            assertThrows(IOException::class.java) { half.replace(z, files, folder) { false } }
            assertEquals(seen, tree(dir))
            assertTrue(Files.isSymbolicLink(File(dir, "databases").toPath()))
            shell.replace(z, files, folder) { false }
        }
        assertEquals(mapOf("databases/save.db" to "new", "..odd" to "newer"), tree(dir))
        assertTrue(dir.list()!!.none { it.startsWith(RootShell.TEMP) })
    }

    private fun zip(vararg entries: Pair<String, String>) = File(tmp.root, "bundle.zip").apply {
        ZipOutputStream(outputStream()).use { z -> for ((n, t) in entries) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
    }
    private fun info(of: String = pkg) = "backup.json" to """{"package": "$of", "name": "G", "version": "1", "versionCode": 1, "at": 1, "parts": []}"""

    @Test fun aBadSaveChangesNothing() {
        installed = game()
        put(shared, "files/save.dat", "mine")
        val s = app.rommsync.romm.RommSave(90, 40, "x.zip")
        for (bad in listOf(
            zip(info(), "shared/../../evil" to "x"), zip(info(), "shared//etc/evil" to "x"), zip(info(), "elsewhere/x" to "x"), zip(info(), "shared/cache/x" to "x"),
            zip(info("com.other.game"), "shared/files/save.dat" to "x"), zip("shared/files/save.dat" to "x"), zip(info()),
        ).map { it.readBytes() }) {
            save = bad
            assertEquals("failed", finish(backups.restore(pkg, "Game", null, s)).state)
            assertEquals(mapOf("files/save.dat" to "mine"), tree(shared))
        }
        ZipFile(zip(info(), "shared/files/save.dat" to "x".repeat(100))).use { z ->
            val files = SaveBundle.read(z, pkg).second.getValue(DataPart.SHARED)
            assertThrows(IOException::class.java) { SaveBundle.replace(z, DataPart.SHARED, files, shared, File(tmp.root, "s"), maxBytes = 99) }
        }
        assertEquals(mapOf("files/save.dat" to "mine"), tree(shared))
    }

    @Test fun nothingIsWrittenThroughALink() {
        val outside = tmp.newFolder("outside")
        shared.mkdirs()
        Files.createSymbolicLink(File(shared, "files").toPath(), outside.toPath())
        ZipFile(zip(info(), "shared/files/save.dat" to "x")).use { z ->
            val files = SaveBundle.read(z, pkg).second.getValue(DataPart.SHARED)
            assertThrows(IOException::class.java) { SaveBundle.replace(z, DataPart.SHARED, files, shared, File(tmp.root, "s")) }
        }
        assertEquals(0, outside.list()!!.size)
        // Nor read.
        put(outside, "secret", "x")
        assertEquals(emptyMap<String, String>(), tree(shared))
    }

    @Test fun installedGamesAreOnTheDevice() {
        fun platform(both: Int, only: Int, there: Int) = RemotePlatform(7, "android", "Android", there, null, true, both, only, there)
        val name = AndroidNames.of(game(), packed = false)
        val roms = listOf(RommRom(1, 7, name), RommRom(2, 7, "Other (v1) [com.other.game].apk"), RommRom(3, 7, "Plain.apk"))
        val report = RemoteReport(1, listOf(platform(0, 0, 3)), roms.map { RemoteGame("", 7, it.fsName, romId = it.id) }, emptyList())
        val emulator = game().copy(pkg = "org.emulator", label = "Emulator")
        val apps = listOf(game(), emulator, game().copy(pkg = "org.browser", isGame = false))
        fun library(ignored: Ignored = Ignored(), apps: List<InstalledApp>) = Library.of(report, ignored, apps) { id -> roms.first { it.id == id } }
        val lib = library(apps = apps)
        assertEquals(mapOf("r1" to Where.BOTH, "r2" to Where.ROMM, "r3" to Where.ROMM, "aorg.emulator" to Where.DEVICE), lib.games.associate { it.key to it.where })
        assertEquals(listOf(pkg, "com.other.game", null, "org.emulator"), listOf("r1", "r2", "r3", "aorg.emulator").map { lib.game(it)!!.pkg })
        lib.platforms.single().let { assertEquals(listOf(1, 1, 2), listOf(it.both, it.deviceOnly, it.remoteOnly)) }
        // Uploading all that's only here is for files.
        assertTrue(lib.deviceOnly.isEmpty())
        // Its page stays open once it's backed up.
        assertEquals("r1", lib.game("a$pkg")!!.key)
        assertEquals(2, lib.onDevice)
        // The same name on another platform is a file like any other.
        val elsewhere = Library.of(report.copy(platforms = listOf(RemotePlatform(7, "ouya", "Ouya", 3))), apps = apps) { id -> roms.first { it.id == id } }
        assertTrue(elsewhere.games.all { it.pkg == null && it.where == Where.ROMM })
        // With its file in the ROM folder too, it's still one game.
        val filed = Library.of(report.copy(games = listOf(RemoteGame("android", 7, name, path = "/r/$name", romId = 1)), platforms = listOf(platform(1, 0, 0))), apps = apps) { id -> roms.first { it.id == id } }
        assertEquals(listOf("r1", "aorg.emulator"), filed.games.sortedBy { it.where }.map { it.key })
        assertEquals(1, filed.platforms.single().both)
        // Uninstalled while its page is open.
        assertEquals("r1", library(apps = emptyList()).game("a$pkg")!!.key)
        val without = library(Ignored(games = setOf(lib.game("aorg.emulator")!!.ignoreId!!)), apps)
        assertTrue(without.games.none { it.key == "aorg.emulator" })
        assertEquals(0, without.platforms.single().deviceOnly)
        assertTrue(without.isIgnored(without.game("aorg.emulator")!!))
        assertEquals(3, library(apps = emptyList()).platforms.single().remoteOnly)
    }

    /** One that runs commands as pserver does: what's printed is all that's told. */
    private fun pserver(change: (String) -> String): RootRunner {
        val p = PServer(File(tmp.root, "root's")) { c -> ProcessBuilder("sh", "-c", c).redirectErrorStream(true).start().run { outputStream.close(); inputStream.readBytes().decodeToString().also { waitFor() } } }
        return object : RootRunner by p { override fun <T> run(script: String, input: (java.io.OutputStream) -> Unit, output: (java.io.InputStream) -> T) = p.run(change(script), input, output).also { assertFalse(File(tmp.root, "root's").exists()) } }
    }

    @Test fun aPserverThatStoppedIsNoRoot() {
        assertFalse(PServer(File(tmp.root, "r")) { null }.granted())
        assertFalse(PServer(File(tmp.root, "r")) { throw IOException("dead") }.granted())
        assertThrows(IOException::class.java) { PServer(File(tmp.root, "r")) { null }.run("true", {}) { } }
    }

    /** The scripts root would run, run by this machine's shell in a folder of the test's. */
    @Test fun rootsScriptsReadAndReplaceAFolder() = rootsScriptsReadAndReplaceAFolder { change -> Su { listOf("sh", "-c", change(it)) } }
    @Test fun rootsScriptsReadAndReplaceAFolderThroughPserver() = rootsScriptsReadAndReplaceAFolder { change -> pserver(change) }
    private fun rootsScriptsReadAndReplaceAFolder(runner: ((String) -> String) -> RootRunner) {
        val shell = RootShell(runner { it })
        val dir = File(tmp.root, "it's a game")
        for ((p, t) in listOf("databases/save.db" to "old", "databases/save.db-wal" to "stale", "shared_prefs/a b.xml" to "old", ".hidden" to "h", "cache/c" to "keep", "code_cache/d" to "keep")) put(dir, p, t)
        val deep = "files/" + "long name ".repeat(12).trim() + "/" + "x".repeat(120)
        put(dir, deep, "deep")
        Files.createSymbolicLink(File(dir, "lib").toPath(), tmp.root.toPath())
        Files.createSymbolicLink(File(dir, "files/link").toPath(), File("/etc/passwd").toPath())
        val folder = GameFolder.at(dir, DataPart.PRIVATE)
        assertTrue(shell.exists(folder))
        assertFalse(shell.exists(GameFolder.at(File(tmp.root, "none"), DataPart.PRIVATE)))

        val out = File(tmp.root, "out.zip")
        assertEquals(5, SaveBundle.write(out, BundleInfo(pkg, "G", "1", 1, 1, listOf("private")), mapOf(DataPart.PRIVATE to { each -> shell.read(folder, each) })))
        ZipFile(out).use { z -> assertEquals(setOf("databases/save.db", "databases/save.db-wal", "shared_prefs/a b.xml", ".hidden", deep), SaveBundle.read(z, pkg).second.getValue(DataPart.PRIVATE).map { it.first }.toSet()) }

        ZipFile(zip(info(), "private/databases/save.db" to "restored", "private/$deep" to "deep again", "private/.new" to "n")).use { z ->
            val files = SaveBundle.read(z, pkg).second.getValue(DataPart.PRIVATE)
            val left = mapOf("cache/c" to "keep", "code_cache/d" to "keep")
            // Cancelled part way: as it was.
            val before = tree(dir)
            var n = 0
            assertThrows(java.util.concurrent.CancellationException::class.java) { shell.replace(z, files, folder) { ++n > 2 } }
            assertEquals(before, tree(dir))
            shell.replace(z, files, folder) { false }
            assertEquals(left + mapOf("databases/save.db" to "restored", deep to "deep again", ".new" to "n"), tree(dir))
            assertTrue(Files.isSymbolicLink(File(dir, "lib").toPath()))
            assertTrue(dir.list()!!.none { it.startsWith(RootShell.TEMP) })
        }
        // An empty folder has nothing to give, which is no failure.
        shell.read(GameFolder.at(tmp.newFolder("empty"), DataPart.PRIVATE)) { throw AssertionError() }
        assertThrows(IllegalArgumentException::class.java) { GameFolder.private("com.a/../../b") }
    }

    /** What Unity keeps in "files" can be fetched again, but may be gigabytes: it isn't backed up, and a restore leaves it. */
    @Test fun rootLeavesCachesDeeperInAlone() = rootLeavesCachesDeeperInAlone { Su { listOf("sh", "-c", it) } }
    @Test fun rootLeavesCachesDeeperInAloneThroughPserver() = rootLeavesCachesDeeperInAlone { pserver { it } }
    private fun rootLeavesCachesDeeperInAlone(runner: () -> RootRunner) {
        val shell = RootShell(runner())
        val dir = File(tmp.root, "shared")
        val folder = GameFolder.at(dir, DataPart.SHARED)
        val caches = mapOf("files/UnityCache/a/b" to "big", "files/il2cpp/c" to "big too", "cache/d" to "keep")
        for ((p, t) in caches + mapOf("files/save" to "old", "files/UnityCache.txt" to "not one")) put(dir, p, t)
        val seen = HashSet<String>()
        shell.read(folder) { seen += it.path }
        assertEquals(setOf("files/save", "files/UnityCache.txt"), seen)
        ZipFile(zip(info(), "shared/files/save" to "new")).use { z ->
            shell.replace(z, SaveBundle.read(z, pkg).second.getValue(DataPart.SHARED), folder) { false }
        }
        assertEquals(caches + ("files/save" to "new"), tree(dir))
        // Also where the backup has nothing in that folder.
        ZipFile(zip(info(), "shared/other" to "new")).use { z ->
            shell.replace(z, SaveBundle.read(z, pkg).second.getValue(DataPart.SHARED), folder) { false }
        }
        assertEquals(caches + ("other" to "new"), tree(dir))
        assertTrue(dir.list()!!.none { it.startsWith(RootShell.TEMP) })
        // A link isn't followed out of the game's folder.
        val outside = File(tmp.root, "outside").also { put(it, "UnityCache/x", "theirs") }
        File(dir, "files").deleteRecursively()
        Files.createSymbolicLink(File(dir, "files").toPath(), outside.toPath())
        ZipFile(zip(info(), "shared/files/save" to "new")).use { z ->
            shell.replace(z, SaveBundle.read(z, pkg).second.getValue(DataPart.SHARED), folder) { false }
        }
        assertEquals(mapOf("UnityCache/x" to "theirs"), tree(outside))
    }

    @Test fun anXapkHasOnlyItsOwnFiles() {
        ZipFile(zip("base.apk" to "a", "../evil.apk" to "x", "Android/obb/$pkg/main.obb" to "o", "Android/obb/$pkg/../x/evil.obb" to "x", "Android/obb/com.other/y.obb" to "x")).use { z ->
            val (apks, obb) = Xapk.read(z, pkg)
            assertEquals(listOf("base.apk"), apks.map { it.name })
            assertEquals(listOf("Android/obb/$pkg/main.obb"), obb.map { it.name })
        }
    }

    @Test fun sizesFromAZipDontOverflow() {
        fun of(vararg sizes: Long) = sizes.map { n -> java.util.zip.ZipEntry("x").apply { if (n >= 0) size = n } }
        assertEquals(5L, SaveBundle.size(of(2, 3, -1)))
        val most = SaveBundle.size(of(Long.MAX_VALUE, Long.MAX_VALUE, Long.MAX_VALUE))
        assertTrue(most * 2 + (1L shl 40) > (1L shl 60))
    }

    @Test fun foldersAreThoseOfTheUserTheAppRunsAs() {
        assertEquals(0, GameFolder.userOf(10_234))
        assertEquals(10, GameFolder.userOf(1_010_234))
        assertEquals("/data/user/0/com.a.b", GameFolder.private("com.a.b").path)
    }
}
