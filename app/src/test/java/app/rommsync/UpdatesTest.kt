package app.rommsync

import app.rommsync.data.UpdateMemory
import app.rommsync.data.Updates
import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.ui.AppJobs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.security.MessageDigest
import kotlin.concurrent.thread

class UpdatesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val apk = ByteArray(200_000) { (it % 251).toByte() }
    private val sha = MessageDigest.getInstance("SHA-256").digest(apk).joinToString("") { "%02x".format(it) }
    private lateinit var socket: ServerSocket
    private var status = 200
    private var answer = ""
    private var file = apk
    private val memory = object : UpdateMemory { override var updatesCheckedAt = 0L; override var updateFound: String? = null }
    private val jobs = Jobs()
    private val installs = mutableListOf<ByteArray>()
    private val profiles = mutableListOf<ByteArray?>()
    private var profile = apk
    private var refuse: String? = null

    @Before fun serve() {
        socket = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
                s.use {
                    val lines = it.getInputStream().bufferedReader().let { r -> generateSequence { r.readLine()?.takeIf(String::isNotEmpty) }.toList() }
                    val (code, body) = if ("/latest" in lines.first()) status to answer.toByteArray() else 200 to if (".dm" in lines.first()) profile else file
                    it.getOutputStream().apply { write("HTTP/1.1 $code X\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }
                }
            }
        }
    }

    @After fun stop() = socket.close()

    private fun release(tag: String, digest: String? = "sha256:$sha", more: String = "", files: List<String> = listOf("RomM-Sync.apk", "RomM-Sync.apk.sha256")) =
        """{"tag_name":"$tag","body":"## New\n- Things","draft":false,$more "assets":[${files.joinToString { """{"name":"$it","size":${apk.size},"state":"uploaded","digest":${digest?.let { d -> "\"$d\"" }},"browser_download_url":"http://127.0.0.1:${socket.localPort}/$it"}""" }}]}"""

    private fun updates(version: String = "0.6.0") = Updates(
        "http://127.0.0.1:${socket.localPort}/latest", "app.rommsync", version, jobs, File(tmp.root, "update"), memory,
        check = { _, _ -> refuse?.let { throw IOException(it) } }, install = { _, a, _ -> installs += a.single().open().use { it.readBytes() }; profiles += a.single().profile?.readBytes() }, now = { 1_000_000_000 },
    )

    private fun ended(label: String): JobInfo {
        val until = System.currentTimeMillis() + 5000
        while (System.currentTimeMillis() < until) { jobs.history.value.firstOrNull { it.label == label }?.let { return it }; Thread.sleep(10) }
        throw AssertionError("$label didn't end: ${jobs.list.value}")
    }

    @Test fun versionsCompareByNumber() {
        assertTrue(Updates.newer("0.10.0", "0.9.9"))
        assertTrue(Updates.newer("1.0", "0.6.0"))
        assertFalse(Updates.newer("0.6", "0.6.0"))
        assertFalse(Updates.newer("0.5.9", "0.6.0"))
        assertEquals("0.7.0", Updates.versionOf("v0.7.0"))
        assertNull(Updates.versionOf("v0.7.0-beta"))
        assertNull(Updates.versionOf("nightly"))
    }

    @Test fun aNewerReleaseIsFoundAndRemembered() {
        answer = release("v0.7.0")
        val u = updates()
        assertTrue(u.due())
        u.look()
        assertEquals("0.7.0", u.state.value.newer?.version)
        assertEquals(sha, u.state.value.newer?.sha256)
        assertFalse(u.due())
        assertEquals("0.7.0", updates().state.value.newer?.version)
        // Until it's what runs.
        assertNull(updates("0.7.0").state.value.newer)
    }

    @Test fun nothingNewSaysSoOnlyWhenAsked() {
        answer = release("v0.6.0")
        val u = updates()
        u.look()
        assertNull(u.state.value.newer)
        assertEquals("You have the newest version.", u.state.value.note)
        status = 404
        u.look()
        assertEquals("No releases yet.", u.state.value.note)
        assertFalse(u.state.value.failed)
        status = 403
        memory.updatesCheckedAt = 0
        updates().apply { look(quiet = true) }.let { assertNull(it.state.value.note); assertFalse(it.state.value.failed) }
        u.look()
        assertTrue(u.state.value.failed)
    }

    @Test fun aReleaseThatCantBeInstalledIsNotOffered() {
        val u = updates()
        for (a in listOf(release("v0.7.0", digest = null), release("v0.7.0", files = listOf("notes.txt")), release("v0.7.0", files = listOf("a.apk", "b.apk")), release("nightly"), "<html>")) {
            answer = a
            u.look()
            assertNull(u.state.value.newer)
            assertTrue(u.state.value.failed)
        }
        answer = release("v0.7.0", more = "\"prerelease\":true,")
        u.look()
        assertNull(u.state.value.newer)
        assertFalse(u.state.value.failed)
    }

    @Test fun itsDownloadedAndInstalled() {
        answer = release("v0.7.0")
        val u = updates()
        u.look()
        u.update(u.state.value.newer!!)
        assertEquals("Installed RomM Sync 0.7.0", app.rommsync.ui.activityTitle(ended(AppJobs.UPDATE)))
        assertTrue(installs.single().contentEquals(apk))
        assertTrue(File(tmp.root, "update").list().orEmpty().isEmpty())
    }

    @Test fun itsProfileGoesWithItButIsNotNeeded() {
        answer = release("v0.7.0", files = listOf("RomM-Sync.apk", "RomM-Sync.dm"))
        val u = updates()
        u.look()
        u.update(u.state.value.newer!!)
        assertEquals("done", ended(AppJobs.UPDATE).state)
        assertTrue(profiles.single()!!.contentEquals(apk))
        assertTrue(File(tmp.root, "update").list().orEmpty().isEmpty())
        jobs.clearHistory()
        profile = apk.copyOf().also { it[5] = 9 }
        u.update(u.state.value.newer!!)
        assertEquals("done", ended(AppJobs.UPDATE).state)
        assertNull(profiles.last())
        assertTrue(installs.last().contentEquals(apk))
    }

    @Test fun aDamagedOrForeignDownloadIsNotInstalled() {
        answer = release("v0.7.0")
        val u = updates()
        u.look()
        val r = u.state.value.newer!!
        file = apk.copyOf().also { it[5] = 9 }
        u.update(r)
        assertTrue("damaged" in ended(AppJobs.GET_UPDATE).message!!)
        // Its release is looked at again next time.
        assertTrue(u.due())
        jobs.clearHistory()
        file = apk.copyOf(1000)
        u.update(r)
        assertTrue("size" in ended(AppJobs.GET_UPDATE).message!!)
        jobs.clearHistory()
        file = apk
        refuse = "it isn't signed with the same key"
        u.update(r)
        assertTrue("signed" in ended(AppJobs.GET_UPDATE).message!!)
        assertTrue(installs.isEmpty())
    }

    @Test fun theUpdateTheAppWasClosedForIsDone() {
        val cut = JobInfo(1, AppJobs.UPDATE, "running", subject = Updates.subject("0.7.0"))
        assertTrue(Updates.installed(cut, "0.7.0"))
        assertFalse(Updates.installed(cut, "0.6.0"))
        assertFalse(Updates.installed(cut.copy(label = AppJobs.GET_UPDATE), "0.7.0"))
    }
}
