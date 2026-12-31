package app.rommsync

import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommFirmware
import app.rommsync.data.Firmware
import kotlinx.coroutines.flow.first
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
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** Firmware between the device and a small server standing in for RomM. */
class FirmwareTest {
    @get:Rule val tmp = TemporaryFolder()
    private val socket = ServerSocket(0)
    private val posts = CopyOnWriteArrayList<String>()
    @Volatile private var generation = 1
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private val root by lazy { tmp.newFolder("ROMs") }
    private val firmware by lazy {
        Firmware(jobs, { generation }, { gen -> if (gen != generation) throw java.util.concurrent.CancellationException("changed"); RommClient("http://127.0.0.1:${socket.localPort}", "tok", retryWaits = emptyList()) }, { root })
    }
    // SHA-1 of "BIOS".
    private val sha1 = java.security.MessageDigest.getInstance("SHA-1").digest("BIOS".toByteArray()).joinToString("") { "%02x".format(it) }
    private fun remote(name: String, id: Int = 5, size: Long = 4) = RommFirmware(id, name, size, sha1)

    private fun serve(s: Socket) = s.use {
        val input = s.getInputStream()
        fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()) } }
        val head = generateSequence { line() }.takeWhile { it.isNotEmpty() }.toList()
        val body = String(input.readNBytes(head.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0))
        val answer = when {
            head[0].startsWith("GET /api/firmware?platform_id=1 ") -> """[{"id": 5, "file_name": "a.bin", "file_size_bytes": 4, "sha1_hash": "$sha1"}]"""
            head[0].startsWith("GET /api/firmware/") -> "BIOS"
            else -> { posts += body; """{"uploaded": 1, "firmware": []}""" }
        }
        s.getOutputStream().apply { write("HTTP/1.1 200 OK\r\nContent-Length: ${answer.length}\r\nConnection: close\r\n\r\n$answer".toByteArray()); flush() }
    }

    @Before fun setUp() { thread(isDaemon = true) { while (true) { val s = runCatching { socket.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { serve(s) } } } } }
    @After fun tearDown() { socket.close() }

    private fun finish(id: Long): JobInfo = runBlocking { withTimeout(20_000) { jobs.list.first { l -> l.any { it.id == id && it.state !in setOf("waiting", "running") } }.first { it.id == id } } }

    @Test fun rommsFilesArePairedWithThoseHere() {
        val dir = tmp.newFolder("bios")
        File(dir, "same.bin").writeText("BIOS")
        File(dir, "other.bin").writeText("SOIB")
        File(dir, "here.bin").writeText("x")
        File(dir, ".hidden").writeText("x")
        val all = Firmware.pair(listOf(remote("same.bin"), remote("other.bin"), remote("there.bin"), remote("../here.bin")), dir).associateBy { it.name }
        assertEquals(setOf("same.bin", "other.bin", "here.bin", "there.bin", "../here.bin"), all.keys)
        assertFalse(all.getValue("same.bin").differs)
        assertTrue(all.getValue("other.bin").differs)
        assertEquals(null, all.getValue("here.bin").remote)
        assertEquals(null, all.getValue("there.bin").file)
        assertEquals(null, all.getValue("../here.bin").file)
        assertEquals(listOf("same.bin"), Firmware.pair(listOf(remote("same.bin")), null).map { it.name })
    }

    @Test fun downloadsGoInTheFirmwareFolderAndOverNothing() {
        assertEquals("done", finish(firmware.download(1, "psx", listOf(remote("a.bin")))).state)
        val got = File(root, "psx/bios/a.bin")
        assertEquals("BIOS", got.readText())
        assertFalse(File(root, ".rommsync").exists())
        got.writeText("mine")
        val some = finish(firmware.download(1, "psx", listOf(remote("a.bin"), remote("b.bin", 6))))
        assertTrue(some.warning)
        assertEquals("Not pulled: a.bin: something of that name is already in bios/", some.message)
        assertEquals("mine", got.readText())
        assertTrue(File(root, "psx/bios/b.bin").exists())
        assertEquals("failed", finish(firmware.download(1, "psx", listOf(remote("../../c.bin")))).state)
        assertFalse(File(root, "c.bin").exists())
        // No room for the folder: nothing is left behind.
        File(root, "gba").mkdirs()
        File(root, "gba/bios").writeText("a file")
        assertEquals("failed", finish(firmware.download(1, "gba", listOf(remote("a.bin")))).state)
        assertEquals("a file", File(root, "gba/bios").readText())
        assertFalse(File(root, ".rommsync").exists())
        // One that's there already is used.
        File(root, "ps2/Firmware").mkdirs()
        assertEquals("Firmware", firmware.folder("ps2").name)
    }

    @Test fun uploadsReplaceOnlyWhatWasAgreedTo() {
        val a = tmp.newFile("a.bin").apply { writeText("NEW") }
        val b = tmp.newFile("b.bin").apply { writeText("BEE") }
        var over = 0
        val some = finish(firmware.upload(1, listOf(a, b)) { over++ })
        assertEquals("Not pushed: a.bin: RomM already has firmware of that name", some.message)
        assertEquals(1, posts.size)
        assertTrue("BEE" in posts[0])
        assertEquals("done", finish(firmware.upload(1, listOf(a), replace = setOf("a.bin")) { over++ }).state)
        assertTrue("NEW" in posts[1])
        // Would go up under another name than was looked for.
        val quoted = tmp.newFile("a\"b.bin")
        assertEquals("failed", finish(firmware.upload(1, listOf(quoted))).state)
        assertEquals("a_b.bin", PickedFiles.safeName(".a\"b.bin"))
        // Queued for one RomM, not sent to the next.
        val gen = generation++
        assertEquals("cancelled", finish(firmware.upload(1, listOf(b), gen = gen) { over++ }).state)
        assertEquals(2, posts.size)
        assertEquals(3, over)
    }

    @Test fun aFileHereIsReplacedOnlyWhenAskedAndOnlyByAWholeOne() {
        val here = File(root, "psx/bios/a.bin").apply { parentFile!!.mkdirs(); writeText("OLD") }
        assertEquals("failed", finish(firmware.download(1, "psx", listOf(remote("a.bin")))).state)
        assertEquals("OLD", here.readText())
        // Cut short: RomM says it's bigger than what comes.
        assertEquals("failed", finish(firmware.download(1, "psx", listOf(remote("a.bin", size = 9)), replace = true)).state)
        assertEquals("OLD", here.readText())
        assertEquals("done", finish(firmware.download(1, "psx", listOf(remote("a.bin")), replace = true)).state)
        assertEquals("BIOS", here.readText())
        assertEquals(listOf("a.bin"), here.parentFile!!.list()!!.toList())
    }
}
