package app.rommsync

import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.romm.RommConversion
import app.rommsync.romm.RommException
import app.rommsync.romm.RommRom
import app.rommsync.romm.RommRomFile
import app.rommsync.romm.RommTask
import app.rommsync.data.Compression
import app.rommsync.data.Converter
import app.rommsync.data.PlatformItem
import app.rommsync.ui.AppJobs
import app.rommsync.ui.activityTitle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

class CompressionTest {
    @get:Rule val tmp = TemporaryFolder()
    private val scopes = ArrayList<CoroutineScope>()
    @After fun stop() = scopes.forEach { it.cancel() }

    private fun rom(id: Int, name: String, platform: Int = 1, size: Long = 100, matched: Boolean = true) =
        RommRom(id, platform, name, size = size, identified = matched, files = listOf(RommRomFile(id * 10, name, "roms/p/$name", size)))
    private fun platform(id: Int, slug: String, name: String) = PlatformItem("p$id", id, slug, name, slug, 0, 0, 0)
    private val ngc = platform(1, "ngc", "GameCube")
    private val psp = platform(2, "psp", "PSP")
    private val gba = platform(3, "gba", "Game Boy Advance")
    private val all = listOf(ngc, psp, gba)
    private val targets = mapOf("ngc" to listOf("iso", "rvz"), "psp" to listOf("chd", "cso", "iso", "zso"))

    /** RomM: converts a platform as its task is first asked about, but for games whose name has "Bad" in it. */
    private inner class Romm(var formats: Map<String, String>, vararg roms: RommRom) : Converter {
        @Volatile var enabled = true
        @Volatile var roms = roms.toList()
        val asked = CopyOnWriteArrayList<Int>()
        @Volatile var status = "finished"
        @Volatile var refuse: Exception? = null
        @Volatile var lost: Exception? = null
        override fun conversion() = RommConversion(enabled, true, formats, targets)
        override fun roms(platformId: Int) = roms.filter { it.platformId == platformId }
        override fun convert(platformId: Int): RommTask { asked += platformId; refuse?.let { refuse = null; throw it }; return RommTask("t$platformId", "queued") }
        override fun task(id: String): RommTask {
            lost?.let { lost = null; throw it }
            if (status == "finished") roms = roms.map { r ->
                if ("t${r.platformId}" != id || "Bad" in r.fsName || !r.identified) r else rom(r.id, r.fsName.replace(".iso", if (r.platformId == 1) ".rvz" else ".chd"), r.platformId, 40)
            }
            return RommTask(id, status, 1, 2)
        }
    }

    @Volatile private var server = "home"
    @Volatile private var auto = false
    @Volatile private var time = 0L
    private val compares = CopyOnWriteArrayList<Unit>()
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private fun compression(romm: Romm) = Compression(
        jobs, File(tmp.root, "compression.json"), { server }, { romm }, { auto }, { compares += Unit },
        CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }, pollMs = 5, waitMs = 5, clock = { time },
    )
    private fun Compression.plans(romm: Romm) = Compression.plans(romm.conversion(), all, romm.roms, tried.value)

    private fun until(what: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!ok()) { if (System.currentTimeMillis() > end) throw AssertionError("Never: $what"); Thread.sleep(5) }
    }
    private fun ended(n: Int): List<JobInfo> { until("$n ended") { jobs.history.value.count { it.label == AppJobs.COMPRESS } == n }; return jobs.history.value.sortedBy { it.id } }

    @Test fun plansCountWhatWouldGetSmaller() {
        val roms = listOf(rom(1, "A.iso"), rom(2, "B.rvz"), rom(3, "C.iso", matched = false), rom(4, "D.cso", 2), rom(5, "E.iso", 2), rom(6, "F.gba", 3))
        fun plans(formats: Map<String, String>) = Compression.plans(RommConversion(true, true, formats, targets), all, roms).associateBy { it.slug }
        val none = plans(emptyMap())
        assertEquals("not Game Boy Advance's", setOf("ngc", "psp"), none.keys)
        assertEquals(listOf(1) to 1, none.getValue("ngc").let { p -> p.games.map { it.id } to p.unmatched })
        assertEquals("rvz" to listOf("rvz"), none.getValue("ngc").let { it.suggested to it.options })
        assertEquals("a CSO is small already", listOf(5), none.getValue("psp").games.map { it.id })
        assertFalse(none.values.any { it.ready })
        val set = plans(mapOf("psp" to "chd", "ngc" to "iso"))
        assertEquals("but RomM converts it once told to", listOf(4, 5), set.getValue("psp").games.map { it.id })
        assertTrue(set.getValue("psp").ready)
        assertFalse("RomM would unpack them", set.getValue("ngc").ready)
        assertEquals(0, set.getValue("ngc").games.size)
    }

    @Test fun onlyTheGameItselfCounts() {
        fun game(vararg paths: String) = RommRom(1, 1, "Game", multipleFiles = true, identified = true, files = paths.mapIndexed { i, p -> RommRomFile(i, p.substringAfterLast('/'), "roms/ngc/Game/$p", 5) })
        assertTrue(Compression.compressible("ngc", "rvz", game("Disc 1.rvz", "Disc 2.iso")))
        assertFalse(Compression.compressible("ngc", "rvz", game("Disc 1.rvz", "mod/Disc 2.iso")))
    }

    @Test fun platformsAreCompressedOneAfterAnother() {
        val romm = Romm(mapOf("ngc" to "rvz", "psp" to "chd"), rom(1, "A.iso"), rom(2, "Bad.iso"), rom(3, "C.iso", 2))
        val c = compression(romm)
        c.compress(c.plans(romm).filter { it.ready })
        val (first, second) = ended(2)
        assertEquals(setOf(1, 2), romm.asked.toSet())
        val (gc, sony) = listOf(first, second).sortedBy { it.subject }
        assertEquals("Compressed GameCube games on RomM, with problems", activityTitle(gc))
        assertEquals("1 game compressed, 60 B smaller. RomM couldn't compress 1 game. Check the server's log for why: Bad.iso", gc.message)
        assertEquals("Compressed PSP games on RomM", activityTitle(sony))
        until("compared") { compares.size == 2 }
        until("idle") { c.now.value == null }
        // Not offered over and over, until it's asked for.
        val left = c.plans(romm).first { it.slug == "ngc" }
        assertEquals(listOf("Bad.iso") to 0, left.failed.map { it.fsName } to left.games.size)
        c.compress(listOf(left))
        assertEquals("failed", ended(3).last().state)
        assertEquals(3, romm.asked.size)
    }

    @Test fun aFormatThatWouldUnpackIsNeverStarted() {
        val romm = Romm(mapOf("ngc" to "rvz"), rom(1, "A.iso"))
        val c = compression(romm)
        val plans = c.plans(romm)
        romm.formats = mapOf("ngc" to "iso")
        c.compress(plans)
        until("idle") { c.now.value == null }
        assertEquals(emptyList<Int>(), romm.asked)
    }

    @Test fun waitsOutAnotherConversionAndADroppedConnection() {
        val romm = Romm(mapOf("ngc" to "rvz"), rom(1, "A.iso"))
        romm.refuse = RommException(409, "Convert library is already queued or running")
        romm.lost = IOException("the connection dropped")
        val c = compression(romm)
        c.compress(c.plans(romm))
        assertEquals("done", ended(1).single().state)
        assertEquals(2, romm.asked.size)
    }

    @Test fun aRefusalEndsIt() {
        val romm = Romm(mapOf("ngc" to "rvz", "psp" to "chd"), rom(1, "A.iso"), rom(2, "B.iso", 2))
        romm.refuse = RommException(403, null)
        val c = compression(romm)
        c.compress(c.plans(romm))
        val job = ended(1).single()
        assertEquals("failed", job.state)
        assertTrue(job.message, "lacks permission" in job.message!!)
        until("idle") { c.now.value == null }
        assertEquals(1, romm.asked.size)
    }

    @Test fun itsFollowedAgainAfterTheAppWasClosed() {
        val romm = Romm(mapOf("ngc" to "rvz"), rom(1, "A.iso")).apply { status = "started" }
        val c = compression(romm)
        c.compress(c.plans(romm))
        until("under way") { c.now.value?.total == 2 }
        scopes.removeAt(0).cancel()
        romm.status = "finished"
        compression(romm).resume()
        assertEquals("done", ended(1).single().state)
        assertEquals("not started twice", listOf(1), romm.asked)
        // Nor is it another RomM's.
        server = "elsewhere"
        assertNull(compression(romm).now.value)
    }

    @Test fun uploadsAreCompressedOnceMatched() {
        val romm = Romm(mapOf("ngc" to "rvz"))
        val c = compression(romm)
        c.uploaded(1, "A.iso")
        romm.roms = listOf(rom(1, "A.iso"))
        c.compared(all, romm.roms)
        assertEquals("it's off", emptyList<Int>(), romm.asked)
        auto = true
        c.uploaded(1, "A.iso")
        c.uploaded(2, "P.iso")
        romm.roms = listOf(rom(1, "A.iso", matched = false), rom(2, "P.iso", 2))
        c.compared(all, romm.roms)
        assertEquals("not matched, or no format chosen", emptyList<Int>(), romm.asked)
        romm.roms = listOf(rom(1, "A.iso"), rom(2, "P.iso", 2))
        c.compared(all, romm.roms)
        assertEquals("Compressed GameCube games on RomM automatically", activityTitle(ended(1).single()))
        c.compared(all, romm.roms)
        assertEquals(listOf(1), romm.asked)
    }

    @Test fun anUploadThatCantBeCompressedIsntTriedAgainAndAgain() {
        auto = true
        val romm = Romm(mapOf("ngc" to "rvz"), rom(1, "Bad.iso"))
        val c = compression(romm)
        c.uploaded(1, "Bad.iso")
        c.compared(all, romm.roms)
        assertEquals("failed", ended(1).single().state)
        until("idle") { c.now.value == null }
        c.uploaded(1, "Bad.iso")
        c.compared(all, romm.roms)
        assertNull(c.now.value)
        assertEquals(listOf(1), romm.asked)
    }

    @Test fun signingOutPartWayStartsNothing() {
        val romm = Romm(mapOf("ngc" to "rvz"), rom(1, "A.iso"))
        val inside = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        val slow = object : Converter by romm { override fun roms(platformId: Int) = romm.roms(platformId).also { inside.countDown(); go.await() } }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val c = Compression(jobs, File(tmp.root, "compression.json"), { server }, { slow }, { auto }, { compares += Unit }, scope, pollMs = 5, waitMs = 5)
        c.compress(c.plans(romm))
        inside.await()
        c.forget()
        assertNull(c.now.value)
        go.countDown()
        Thread.sleep(100)
        assertEquals(emptyList<Int>(), romm.asked)
        assertEquals(emptyList<JobInfo>(), jobs.history.value)
        // The next sign-in isn't held up by it.
        c.compress(c.plans(romm))
        assertEquals("done", ended(1).single().state)
    }

    @Test fun stoppingKeepsTheOneThatWaitsToStart() {
        val romm = Romm(mapOf("ngc" to "rvz", "psp" to "chd"), rom(1, "A.iso"), rom(2, "B.iso", 2, size = 50))
        val busy = java.util.concurrent.atomic.AtomicBoolean(true)
        val api = object : Converter by romm { override fun convert(platformId: Int) = if (busy.get()) throw RommException(409, "busy") else romm.convert(platformId) }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val c = Compression(jobs, File(tmp.root, "compression.json"), { server }, { api }, { auto }, { compares += Unit }, scope, pollMs = 5, waitMs = 5)
        c.compress(c.plans(romm).filter { it.ready })
        until("waiting") { c.now.value?.waiting != null }
        c.stopAfterThis()
        busy.set(false)
        assertEquals("GameCube", ended(1).single().subject)
        until("idle") { c.now.value == null }
        assertEquals(listOf(1), romm.asked)
    }

    @Test fun outOfViewRommIsAskedLessOften() {
        val romm = Romm(mapOf("ngc" to "rvz"), rom(1, "A.iso"))
        val asked = java.util.concurrent.atomic.AtomicInteger()
        val api = object : Converter by romm { override fun task(id: String): app.rommsync.romm.RommTask = if (asked.incrementAndGet() < 3) throw java.io.IOException("away") else romm.task(id) }
        val visible = kotlinx.coroutines.flow.MutableStateFlow(false)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scopes += it }
        val c = Compression(jobs, File(tmp.root, "compression.json"), { server }, { api }, { auto }, { compares += Unit }, scope, pollMs = 5, waitMs = 5, visible = visible)
        c.compress(c.plans(romm).filter { it.ready }.take(1))
        until("asked") { asked.get() == 1 }
        Thread.sleep(100)
        assertEquals(1, asked.get())
        // At once when it's back.
        visible.value = true
        assertEquals("done", ended(1).single().state)
    }
}
