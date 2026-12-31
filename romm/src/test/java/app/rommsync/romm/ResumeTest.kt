package app.rommsync.romm

import app.rommsync.jobs.Jobs
import app.rommsync.roms.HashCache
import app.rommsync.roms.RomHashes
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Pulls whose connection drops, against a small server that serves files as nginx does and hangs up when told to. */
class ResumeTest {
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
        val staging = File(root, ".staging")
        override fun refuse(rom: RommRom, folder: String): String? = null
        override fun staging(rom: RommRom, folder: String) = File(staging, "${rom.id}")
        override fun deliver(rom: RommRom, folder: String, got: File) = File(root, "$folder/${rom.fsName}").also { check(got.renameTo(it)) }
        override fun sweep() = InterruptedPulls.sweep(staging)
    }

    private val big = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val files = mutableMapOf(100 to big, 101 to "cue".toByteArray(), 102 to big.reversedArray())
    /** Bytes sent before each next answer is cut off; answers after these are whole. */
    private val cuts = java.util.concurrent.ConcurrentLinkedQueue<Int>()
    @Volatile private var down = false
    @Volatile private var version = 1
    @Volatile private var validators = true
    /** Like a proxy that knows Range but not If-Range. */
    @Volatile private var ignoresIfRange = false
    @Volatile private var weak = false
    @Volatile private var onContent: () -> Unit = {}
    @Volatile private var onDown: () -> Unit = {}
    /** The file and Range of each download asked for. */
    private val asked = CopyOnWriteArrayList<Pair<Int, String?>>()

    private val socket = ServerSocket(0)
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private val settings = Settings()
    private lateinit var dest: Folder
    private lateinit var remote: RemoteLibrary

    private fun serve(s: Socket) = s.use {
        val lines = generateSequence { s.getInputStream().readLineRaw() }.takeWhile { it.isNotEmpty() }.toList()
        val path = lines.firstOrNull()?.split(' ')?.getOrNull(1) ?: return
        fun header(n: String) = lines.firstOrNull { it.startsWith("$n:", true) }?.substringAfter(':')?.trim()
        val out = s.getOutputStream()
        fun answer(status: String, body: ByteArray, extra: String = "", upTo: Int = body.size) {
            out.write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${body.size}\r\nConnection: close\r\n$extra\r\n".toByteArray())
            out.write(body, 0, upTo)
            out.flush()
        }
        when {
            path.startsWith("/api/heartbeat") -> answer("200 OK", """{"SYSTEM": {"VERSION": "5.5.2"}}""".toByteArray())
            path.startsWith("/api/users/me") -> answer("200 OK", """{"id": 1, "username": "tester"}""".toByteArray())
            path.startsWith("/api/platforms") -> answer("200 OK", """[{"id": 1, "slug": "gba", "fs_slug": "gba"}]""".toByteArray())
            path.startsWith("/api/roms?") -> answer("200 OK", """{"items": [
                {"id": 10, "platform_id": 1, "fs_name": "Big.gba", "fs_size_bytes": ${big.size}, "files": [{"id": 100, "file_name": "Big.gba", "full_path": "roms/gba/Big.gba", "file_size_bytes": ${big.size}}]},
                {"id": 11, "platform_id": 1, "fs_name": "Disc", "fs_size_bytes": ${big.size + 3}, "has_multiple_files": true, "files": [
                  {"id": 101, "file_name": "Disc.cue", "full_path": "roms/gba/Disc/Disc.cue", "file_size_bytes": 3},
                  {"id": 102, "file_name": "Disc.bin", "full_path": "roms/gba/Disc/Disc.bin", "file_size_bytes": ${big.size}}]}], "total": 2}""".toByteArray())
            down -> onDown()
            else -> {
                val id = path.substringAfter("file_ids=").toInt()
                val bytes = files.getValue(id)
                val etag = (if (weak) "W/" else "") + "\"v$version-$id\""
                asked += id to header("Range")
                onContent()
                val from = header("Range")?.takeIf { ignoresIfRange || header("If-Range") == etag }?.removePrefix("bytes=")?.removeSuffix("-")?.toInt()
                val body = if (from == null) bytes else bytes.copyOfRange(from, bytes.size)
                val extra = (if (validators) "ETag: $etag\r\n" else "") + if (from != null) "Content-Range: bytes $from-${bytes.size - 1}/${bytes.size}\r\n" else ""
                answer(if (from == null) "200 OK" else "206 Partial Content", body, extra, minOf(cuts.poll() ?: body.size, body.size))
            }
        }
    }

    private fun java.io.InputStream.readLineRaw(): String {
        val b = StringBuilder()
        while (true) { val c = read(); if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()) }
    }

    /** As the app is after it starts: nothing remembered but the files. */
    private fun startApp() {
        remote = RemoteLibrary(
            settings, { listOf(dest.root) }, dest, NoCache, jobs, tmp.root.resolve("cache"), "Nova", "1.0",
            client = { u, t -> RommClient(u, t, retryWaits = listOf(10L, 10L)) },
        )
        remote.sweep()
        remote.connectWithToken("http://127.0.0.1:${socket.localPort}", "tok")
        finish(remote.refresh())
    }

    @Before fun setUp() {
        thread(isDaemon = true) { while (true) { val s = runCatching { socket.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { serve(s) } } } }
        dest = Folder(tmp.newFolder("ROMs"))
        File(dest.root, "gba").mkdirs()
        startApp()
    }

    @After fun tearDown() { socket.close() }

    private fun finish(id: Long): String = runBlocking {
        withTimeout(20_000) {
            while (jobs.stateOf(id) in setOf("waiting", "running")) kotlinx.coroutines.delay(10)
            jobs.list.value.first { it.id == id }.let { "${it.state}: ${it.message}" }
        }
    }

    @Test fun aDroppedConnectionCarriesOnInTheSamePull() {
        // More drops than there are retries, but each brings some more.
        cuts += listOf(70_000, 50_000, 60_000, 40_000)
        assertEquals("done: Pulled 1 game", finish(remote.pull(listOf(10))))
        assertArrayEquals(big, File(dest.root, "gba/Big.gba").readBytes())
        assertEquals(listOf(null, "bytes=70000-", "bytes=120000-", "bytes=180000-", "bytes=220000-"), asked.map { it.second })
        assertFalse(File(dest.staging, "10").exists())
    }

    @Test fun aPullCarriesOnAfterTheAppRestarts() {
        cuts += 100_000
        onContent = { down = true }
        val msg = finish(remote.pull(listOf(10, 11)))
        assertTrue(msg, msg.startsWith("failed") && msg.contains("kept: download it again to carry on") && msg.contains("1 more wasn't tried"))
        assertFalse(File(dest.root, "gba/Big.gba").exists())
        onContent = {}
        down = false
        startApp()
        assertEquals("done: Pulled 1 game", finish(remote.pull(listOf(10))))
        assertArrayEquals(big, File(dest.root, "gba/Big.gba").readBytes())
        assertEquals(listOf(null, "bytes=100000-"), asked.map { it.second })
    }

    @Test fun aFileChangedOnRommMeanwhileStartsOver() {
        cuts += 100_000
        val newer = big.map { (it + 1).toByte() }.toByteArray()
        onContent = { down = true }
        finish(remote.pull(listOf(10)))
        onContent = {}
        down = false
        files[100] = newer
        version = 2
        assertEquals("done: Pulled 1 game", finish(remote.pull(listOf(10))))
        assertArrayEquals(newer, File(dest.root, "gba/Big.gba").readBytes())
    }

    @Test fun partOfAnotherVersionIsNeverJoinedOn() {
        ignoresIfRange = true
        val newer = big.map { (it + 1).toByte() }.toByteArray()
        cuts += 100_000
        onContent = { onContent = {}; files[100] = newer; version = 2 }
        assertEquals("done: Pulled 1 game", finish(remote.pull(listOf(10))))
        assertArrayEquals(newer, File(dest.root, "gba/Big.gba").readBytes())
        assertEquals(listOf(null, "bytes=100000-", null), asked.map { it.second })
    }

    @Test fun aWeakETagIsNoPromise() {
        weak = true
        cuts += 100_000
        assertEquals("done: Pulled 1 game", finish(remote.pull(listOf(10))))
        assertArrayEquals(big, File(dest.root, "gba/Big.gba").readBytes())
        assertEquals(listOf<String?>(null, null), asked.map { it.second })
    }

    @Test fun cancellingDuringTheLastRetryKeepsNothing() {
        cuts += 100_000
        var tries = 0
        onContent = { down = true }
        onDown = { if (++tries == 2) jobs.list.value.filter { it.state == "running" }.forEach { jobs.cancel(it.id) } }
        assertTrue(finish(remote.pull(listOf(10))).startsWith("cancelled"))
        assertEquals(2, tries)
        assertFalse(File(dest.staging, "10").exists())
    }

    @Test fun aServerThatCantSayWhetherAFileChangedStartsOver() {
        validators = false
        cuts += 100_000
        assertEquals("done: Pulled 1 game", finish(remote.pull(listOf(10))))
        assertArrayEquals(big, File(dest.root, "gba/Big.gba").readBytes())
        assertEquals(listOf<String?>(null, null), asked.map { it.second })
    }

    @Test fun aFolderGameKeepsItsFinishedFiles() {
        cuts += listOf(3, 100_000)
        onContent = { if (asked.last().first == 102) down = true }
        finish(remote.pull(listOf(11)))
        onContent = {}
        down = false
        assertEquals("done: Pulled 1 game", finish(remote.pull(listOf(11))))
        assertEquals("cue", File(dest.root, "gba/Disc/Disc.cue").readText())
        assertArrayEquals(files[102], File(dest.root, "gba/Disc/Disc.bin").readBytes())
        assertEquals("only what the game is made of", 2, File(dest.root, "gba/Disc").listFiles()!!.size)
        // Of the finished one, just its last byte: that says it's still the same.
        assertEquals(listOf(101 to null, 102 to null, 101 to "bytes=2-", 102 to "bytes=100000-"), asked.toList())
    }

    @Test fun cancellingKeepsNothing() {
        cuts += 100_000
        onContent = { jobs.list.value.filter { it.state == "running" }.forEach { jobs.cancel(it.id) } }
        assertTrue(finish(remote.pull(listOf(10))).startsWith("cancelled"))
        assertFalse(File(dest.staging, "10").exists())
    }

    @Test fun aStalledPullIsHungUpOnWhenCancelled() {
        val asking = java.util.concurrent.CountDownLatch(1)
        val stuck = java.util.concurrent.CountDownLatch(1)
        // Before its first byte: Java's own HTTP, unlike Android's, can't be hung up on in the middle of a file.
        onContent = { asking.countDown(); stuck.await() }
        val id = remote.pull(listOf(10))
        try {
            assertTrue(asking.await(10, java.util.concurrent.TimeUnit.SECONDS))
            assertTrue(jobs.cancel(id))
            runBlocking { withTimeout(5_000) { while (jobs.stateOf(id) == "running") kotlinx.coroutines.delay(10) } }
        } finally { stuck.countDown() }
        assertEquals("cancelled", jobs.stateOf(id))
        assertFalse(File(dest.staging, "10").exists())
    }

    @Test fun oldAndUselessLeftoversAreSwept() {
        val staging = tmp.newFolder("staging")
        fun rom(id: String, marked: Boolean) = File(staging, id).apply {
            mkdirs(); File(this, "x.gba").writeText("part")
            if (marked) ResumeMark(File(this, ".resume/file-1")).save(ResumeMark.Mark(4, "\"e\""))
        }
        val fresh = rom("1", marked = true)
        val unmarked = rom("2", marked = false)
        InterruptedPulls.sweep(staging)
        assertTrue(fresh.exists())
        assertFalse(unmarked.exists())
        InterruptedPulls.sweep(staging, System.currentTimeMillis() + InterruptedPulls.KEEP_MS + 60_000)
        assertFalse(staging.exists())
    }
}
