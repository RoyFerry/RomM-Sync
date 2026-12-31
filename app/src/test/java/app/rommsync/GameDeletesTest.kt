package app.rommsync

import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommRom
import app.rommsync.romm.RommRomFile
import app.rommsync.data.Extras
import app.rommsync.data.GameDeletes
import app.rommsync.data.GameItem
import app.rommsync.data.Where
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

class GameDeletesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private val root by lazy { tmp.newFolder("ROMs") }
    private val sent = CopyOnWriteArrayList<String>()
    /** What RomM says of ROM 1; null if it hasn't got it. */
    @Volatile private var there: String? = null
    @Volatile private var answer = """{"successful_items": 1, "failed_ids": [], "errors": []}"""
    @Volatile private var compared = 0
    private var known: RommRom? = null
    private val socket = ServerSocket(0)

    private fun serve(s: Socket) = s.use {
        val input = s.getInputStream()
        fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()) } }
        val head = generateSequence { line() }.takeWhile { it.isNotEmpty() }.toList()
        val body = String(input.readNBytes(head.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0))
        val (status, text) = if (head[0].startsWith("GET")) (there?.let { "200 OK" to it } ?: ("404 Not Found" to "{}")) else { sent += "${head[0].split(' ')[1]} $body"; "200 OK" to answer }
        s.getOutputStream().apply { write("HTTP/1.1 $status\r\nContent-Length: ${text.length}\r\nConnection: close\r\n\r\n$text".toByteArray()); flush() }
    }

    private val deletes by lazy { GameDeletes(jobs, { 1 }, { RommClient("http://127.0.0.1:${socket.localPort}", "tok", retryWaits = emptyList()) }, { listOf(root) }, { known }) { compared++ } }

    @Before fun setUp() { thread(isDaemon = true) { while (true) { val s = runCatching { socket.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { serve(s) } } } } }
    @After fun tearDown() { socket.close() }

    private fun finish(id: Long): JobInfo = runBlocking { withTimeout(20_000) { jobs.list.first { l -> l.any { it.id == id && it.state !in setOf("waiting", "running") } }.first { it.id == id } } }
    private val rom = RommRom(1, 9, "Kart", fsPath = "roms/switch", multipleFiles = true, files = listOf("Kart.nsp", "update/a.nsp", "update/b.nsp", "mod/m.zip", "manual/m.pdf").mapIndexed { i, f -> RommRomFile(50 + i, f.substringAfterLast('/'), "roms/switch/Kart/$f", 4) })
    private fun json(r: RommRom) = """{"id": 1, "platform_id": 9, "fs_name": "${r.fsName}", "fs_path": "roms/switch", "has_multiple_files": true, "files": [${r.files.joinToString { """{"id": ${it.id}, "file_name": "${it.fileName}", "full_path": "${it.fullPath}", "file_size_bytes": ${it.size}}""" }}]}"""
    private fun game(rom: RommRom?, f: File?, size: Long = f?.length() ?: 0, folder: String = "switch") =
        GameItem(if (rom != null) "r1" else "d${f?.path}", "Kart", "p9", folder, if (rom == null) Where.DEVICE else if (f == null) Where.ROMM else Where.BOTH, rom?.id, f?.path, f?.isDirectory == true, size, "Kart.nsp", rom)
    private fun file(path: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText("DATA") }

    @Test fun rommsEntryGoesWholeButOnlyAsItWasShown() {
        known = rom
        val f = file("switch/Kart.nsp")
        there = json(rom.copy(files = rom.files + RommRomFile(60, "new.nsp", "roms/switch/Kart/dlc/new.nsp", 4)))
        assertEquals("failed", finish(deletes.fromRomm(game(rom, f))).state)
        assertEquals(0, sent.size)
        there = json(rom).replace(""""fs_name"""", """"fs_size_bytes": 99, "fs_name"""")
        assertEquals("failed", finish(deletes.fromRomm(game(rom, f))).state)
        assertEquals(0, sent.size)
        there = json(rom)
        val job = deletes.fromRomm(game(rom, f))
        assertEquals(job, deletes.jobOf(game(rom, f)))
        assertEquals("done", finish(job).state)
        assertEquals(listOf("""/api/roms/delete {"roms":[1],"delete_from_fs":[1]}"""), sent)
        assertEquals(1, compared)
        assertTrue(f.isFile)
        // It says 200 also when it couldn't.
        answer = """{"successful_items": 0, "failed_ids": [1], "errors": ["Failed to delete ROM 1: busy"]}"""
        finish(deletes.fromRomm(game(rom, f))).let { assertEquals("failed", it.state); assertTrue(it.message!!.contains("busy")) }
        // Another server's game of that id.
        known = rom.copy(platformId = 3)
        assertEquals("cancelled", finish(deletes.fromRomm(game(rom, f))).state)
        assertEquals(2, sent.size)
    }

    @Test fun oneRommHasIsDeletedHereOnlyWhileItDoes() {
        val f = file("switch/Kart.nsp")
        // Not known on the RomM connected to now.
        there = json(rom)
        assertEquals("cancelled", finish(deletes.fromDevice(game(rom, f))).state)
        known = rom
        there = json(rom.copy(fsName = "Other"))
        assertEquals("failed", finish(deletes.fromDevice(game(rom, f))).state)
        assertTrue(f.isFile)
        there = null
        assertEquals("failed", finish(deletes.fromDevice(game(rom, f))).state)
        there = json(rom.copy(files = rom.files.drop(1)))
        assertEquals("failed", finish(deletes.fromDevice(game(rom, f))).state)
        assertTrue(f.isFile)
        there = json(rom)
        assertEquals("done", finish(deletes.fromDevice(game(rom, f))).state)
        assertFalse(f.exists())
    }

    @Test fun aLinkInAGameGoesButNotWhatItLeadsTo() {
        val theirs = tmp.newFolder("elsewhere").let { File(it, "theirs").apply { writeText("DATA") } }
        val f = file("switch/Kart/Kart.nsp").parentFile!!
        java.nio.file.Files.createSymbolicLink(File(f, "link").toPath(), theirs.parentFile!!.toPath())
        assertEquals("done", finish(deletes.fromDevice(game(null, f, size = 8))).state)
        assertFalse(f.exists())
        assertTrue(theirs.isFile)
    }

    @Test fun oneOnlyHereIsDeletedAsItWasShownAndNothingElse() {
        val f = file("switch/Kart.nsp")
        assertEquals("failed", finish(deletes.fromDevice(game(null, f, size = 9))).state)
        assertTrue(f.isFile)
        assertEquals("done", finish(deletes.fromDevice(game(null, f))).state)
        assertFalse(f.exists())
        val dir = file("switch/Folder/a.bin").parentFile!!.also { file("switch/Folder/sub/b.bin") }
        assertEquals("done", finish(deletes.fromDevice(game(null, dir, size = 8))).state)
        assertFalse(dir.exists())
        val other = file("gba/x.gba")
        for (g in listOf(game(null, other), game(null, File(root, "gba"), size = 4, folder = "gba"), game(null, other, folder = ""))) assertEquals("failed", finish(deletes.fromDevice(g)).state)
        assertTrue(other.isFile)
        assertTrue(sent.isEmpty())
    }

    @Test fun theEntryIsToldInWords() {
        assertEquals("the game, 2 updates, 1 mod and 1 other file", Extras.told(rom))
        assertEquals("the game", Extras.told(rom.copy(files = rom.files.take(1))))
        assertEquals("the game", Extras.told(rom.copy(files = emptyList())))
        assertEquals("2 updates", Extras.told(rom.copy(files = rom.files.subList(1, 3))))
    }
}
