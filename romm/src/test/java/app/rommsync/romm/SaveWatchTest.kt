package app.rommsync.romm

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SaveWatchTest {
    private var now = 1_000_000_000L
    private val here = HashMap<String, FileStamp>()
    private val synced = HashSet<String>()
    private var romm: Set<String>? = emptySet()
    private var busy = false
    private var outcome = WatchOutcome.DONE
    private var syncs = 0
    private var asked = 0
    private var during: () -> Unit = {}

    private val files = object : WatchedFiles {
        override fun watchedFiles() = here.toMap()
        override fun watchedFolders() = emptyList<File>()
        override fun isSynced(file: File) = file.path in synced
        override val syncedAt = 1_000_000_000L
        override fun newOnRomm(api: RommClient) = emptySet<String>()
    }
    private val watch = SaveWatch(files, { asked++; romm }, { busy }, { syncs++; during(); outcome }, { now })

    private fun step(awake: Boolean = true) = runBlocking { watch.step(awake) }
    private fun after(ms: Long, awake: Boolean = true): Long { now += ms; return step(awake) }
    private fun write(name: String = "/s/Game.srm") { here[name] = FileStamp(now, 1) }

    @Test fun `a changed save is synced once it is left alone`() {
        write(); step()
        assertEquals("unchanged since the last sync", 0, after(60_000).let { syncs })
        write(); step()
        assertEquals(0, syncs)
        after(5_000); write(); step()
        after(9_000); assertEquals("still being written", 0, syncs)
        after(1_000); assertEquals(1, syncs)
        after(600_000); assertEquals("dealt with", 1, syncs)
    }

    @Test fun `one changed while the app was closed is synced`() {
        now += 5_000; write()
        step(); after(10_000)
        assertEquals(1, syncs)
    }

    @Test fun `a game that saves all the time syncs now and then`() {
        step()
        repeat(120) { now += 5_000; write(); step() }
        assertTrue("$syncs", syncs in 3..5)
    }

    @Test fun `going to sleep doesn't wait for the next turn`() {
        step(); now += 1; write(); step(); after(10_000)
        assertEquals(1, syncs)
        now += 1_000; write(); step(); after(10_000)
        assertEquals("too soon after the last", 1, syncs)
        step(awake = false)
        assertEquals(2, syncs)
    }

    @Test fun `what a sync brought isn't sent back`() {
        step(); now += 1; write(); synced += "/s/Game.srm"
        step(); after(10_000)
        assertEquals(0, syncs)
    }

    @Test fun `one held back for a game is brought once it is left`() {
        step()
        romm = setOf("1|new"); outcome = WatchOutcome.HELD
        after(SaveWatch.ASK_MS); assertEquals(1, syncs)
        after(1_000); assertEquals("not at once again", 1, syncs)
        outcome = WatchOutcome.DONE
        after(SaveWatch.ASK_MS); assertEquals(2, syncs)
        after(SaveWatch.ASK_MS); assertEquals(2, syncs)
    }

    @Test fun `one that can't be settled isn't synced over and over beside one held back`() {
        step()
        // The one held back isn't listed while its game is played: this is another, a conflict say.
        romm = setOf("2|conflict"); outcome = WatchOutcome.HELD
        repeat(5) { after(SaveWatch.ASK_MS) }
        assertEquals(2, syncs)
        romm = setOf("1|held", "2|conflict"); outcome = WatchOutcome.DONE
        after(SaveWatch.ASK_MS); assertEquals("its game was left", 3, syncs)
        after(SaveWatch.ASK_MS); assertEquals(3, syncs)
    }

    @Test fun `one written during a sync is synced after it`() {
        step(); now += 1; write(); step()
        during = { now += 1; write(); during = {} }
        after(10_000); assertEquals(1, syncs)
        step(); after(SaveWatch.GAP_MS); assertEquals(2, syncs)
    }

    @Test fun `a new save on RomM is synced at once, and only once`() {
        step(); romm = setOf("7|a")
        after(30_000); assertEquals("not asked again yet", 0, syncs)
        after(30_000); assertEquals(1, syncs)
        after(60_000); assertEquals(1, syncs)
        romm = setOf("7|b"); after(60_000); assertEquals(2, syncs)
    }

    @Test fun `one on RomM waits for a save being written here`() {
        step(); romm = setOf("7|a"); now += 59_000; write(); step()
        after(1_000); assertEquals(0, syncs)
        after(9_000); assertEquals(1, syncs)
    }

    @Test fun `a new change is synced also after one that failed`() {
        step(); now += 1; write(); step(); outcome = WatchOutcome.FAILED
        repeat(6) { after(3_600_000) }
        val before = syncs; outcome = WatchOutcome.DONE
        now += 1; write(); step(); after(SaveWatch.GAP_MS)
        assertEquals(before + 1, syncs)
    }

    @Test fun `RomM is asked only while awake, and as it wakes`() {
        step(); assertEquals(1, asked)
        assertEquals(SaveWatch.IDLE_MS, after(3_600_000, awake = false))
        assertEquals(1, asked)
        step(); after(1_000); assertEquals(2, asked)
        watch.woke(); after(1_000); assertEquals(3, asked)
    }

    @Test fun `a sync that failed is tried again, later each time`() {
        step(); now += 1; write(); step()
        outcome = WatchOutcome.FAILED
        after(10_000); assertEquals(1, syncs)
        after(119_000); assertEquals(1, syncs)
        after(1_000); assertEquals(2, syncs)
        after(200_000); assertEquals(2, syncs)
        after(40_000); assertEquals(3, syncs)
        outcome = WatchOutcome.DONE
        after(8 * 60_000); after(8 * 60_000); assertEquals(4, syncs)
    }

    @Test fun `it syncs as the network comes back`() {
        step(); now += 1; write(); step()
        outcome = WatchOutcome.OFFLINE
        after(10_000); after(60_000); assertEquals(1, syncs)
        outcome = WatchOutcome.DONE; watch.networkChanged()
        after(60_000); assertEquals(2, syncs)
    }

    @Test fun `it waits for a sync under way`() {
        step(); now += 1; write(); step(); busy = true
        assertEquals(SaveWatch.BUSY_MS, after(10_000)); assertEquals(0, syncs)
        busy = false; synced += "/s/Game.srm"
        after(5_000); assertEquals("that one sent it", 0, syncs)
    }

    @Test fun `RomM is asked less often the longer it has nothing new`() {
        fun wait(): Long { val before = asked; var ms = 0L; while (asked == before) { after(10_000); ms += 10_000 }; return ms }
        step()
        val waits = List(12) { wait() }
        assertEquals(List(5) { 60_000L } + List(5) { 120_000L } + List(2) { 300_000L }, waits)
        romm = setOf("7|a")
        assertEquals(300_000, wait())
        assertEquals(1, syncs)
        assertEquals("something new", 60_000, wait())
    }

    @Test fun `RomM that isn't in reach is asked less often too, until the network changes`() {
        romm = null
        step()
        repeat(30) { after(300_000) }
        val before = asked
        after(240_000); assertEquals(before, asked)
        watch.networkChanged(); after(1_000); assertEquals(before + 1, asked)
        after(60_000); assertEquals(before + 2, asked)
    }

    @Test fun `woken while RomM answers, it's asked again right after`() {
        var wake = true
        val w = SaveWatch(files, { asked++; if (wake) { wake = false; woke() }; emptySet() }, { false }, { WatchOutcome.DONE }, { now })
        woke = { w.woke() }
        assertEquals(SaveWatch.SHORTEST_MS, runBlocking { w.step(true) })
        now += SaveWatch.SHORTEST_MS
        runBlocking { w.step(true) }
        assertEquals(2, asked)
    }
    private var woke: () -> Unit = {}
}
