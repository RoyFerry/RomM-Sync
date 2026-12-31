package app.rommsync

import app.rommsync.data.AddFiles
import app.rommsync.data.AddKind
import app.rommsync.data.Extras
import app.rommsync.data.ExtraKind
import app.rommsync.data.GameItem
import app.rommsync.data.PickedFile
import app.rommsync.data.PlatformItem
import app.rommsync.data.Where
import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.romm.RemoteGame
import app.rommsync.romm.RemoteReport
import app.rommsync.romm.RommRom
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

/** Files the user picks, put where they belong. */
class AddFilesTest {
    @get:Rule val tmp = TemporaryFolder()
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private val root by lazy { tmp.newFolder("ROMs") }
    private val saveDir by lazy { tmp.newFolder("saves") }
    private val pushed = ArrayList<String>()
    private var synced = 0
    private var romOf: (String) -> Int? = { null }
    private var offline = false
    private val extras by lazy { Extras(jobs, { 1 }, { throw IOException("offline") }, { listOf(root) }, { root }, { emptyMap() }, { _, _ -> }, { _, _ -> }, { null }) }
    private val adds by lazy {
        AddFiles(
            jobs, { root }, { RemoteReport(1, emptyList(), emptyList(), emptyList()) },
            {
                if (offline) throw IOException("RomM didn't answer")
                RemoteReport(2, emptyList(), root.walkTopDown().filter { it.isFile }.map { RemoteGame(it.parentFile!!.name, 9, it.name, it.path, romId = romOf(it.name)) }.toList(), emptyList())
            },
            { pushed += it }, extras, { _, _, ext -> listOf(File(saveDir, "Game.$ext")) },
            { to, write -> val part = File(saveDir, "part"); try { write(part); part.copyTo(to, overwrite = true) } finally { part.delete() } }, { synced++ }, { true },
        )
    }
    private val gba = PlatformItem("p9", 9, "gba", "Game Boy Advance", "gba", 0, 0, 0)
    private val switch = PlatformItem("p8", 8, "switch", "Nintendo Switch", "switch", 0, 0, 0)
    private fun game(id: Int?, name: String, folder: String = "gba", path: String? = "/x/$name", rom: RommRom? = id?.let { RommRom(it, 9, name) }) =
        GameItem(id?.let { "r$it" } ?: "d$path", name, "p9", folder, Where.BOTH, id, path, false, 1, name, rom)
    private val downloads by lazy { tmp.newFolder("Download") }
    private fun picked(name: String, text: String = "DATA", size: Long? = text.length.toLong()) = File(downloads, name).apply { writeText(text) }.let { f -> PickedFile(name, size, f::inputStream, f::delete) }
    private fun finish(id: Long): JobInfo = runBlocking { withTimeout(20_000) { jobs.list.first { l -> l.any { it.id == id && it.state !in setOf("waiting", "running") } }.first { it.id == id } } }
    private fun add(f: PickedFile, kind: AddKind, p: PlatformItem, g: GameItem? = null, remove: Boolean = false) =
        finish(adds.add(f, kind, p, g, listOfNotNull(g), adds.plan(f.name, kind, p, g).places.single(), remove))

    @Test fun aGameIsFiledAndUploaded() {
        val done = add(picked("New.gba"), AddKind.GAME, gba, remove = true)
        assertEquals(done.message, "done", done.state)
        val there = File(root, "gba/New.gba")
        assertEquals("DATA", there.readText())
        assertEquals(listOf(there.path), pushed)
        assertFalse(File(downloads, "New.gba").exists())
        // Never over one that's there.
        assertTrue(adds.plan("New.gba", AddKind.GAME, gba, null).problem!!.contains("already"))
    }

    @Test fun aGameRommHasIsOnlyFiled() {
        romOf = { 5 }
        assertEquals("RomM already has it", add(picked("Had.gba"), AddKind.GAME, gba).message)
        assertTrue(pushed.isEmpty())
        assertTrue(File(downloads, "Had.gba").exists())
    }

    @Test fun cutShortNothingIsFiledAndTheOriginalStays() {
        val dest = adds.plan("Half.gba", AddKind.GAME, gba, null).places.single()
        assertEquals("failed", finish(adds.add(picked("Half.gba", size = 100), AddKind.GAME, gba, null, emptyList(), dest, true)).state)
        assertFalse(dest.exists())
        assertTrue(File(downloads, "Half.gba").exists())
        // Filed but not uploaded, it says so.
        offline = true
        assertTrue(add(picked("Off.gba"), AddKind.GAME, gba).message!!.startsWith("It's in gba/, but wasn't uploaded"))
        assertTrue(File(root, "gba/Off.gba").exists())
    }

    @Test fun anUpdateGoesWithTheGame() {
        val g = game(null, "Kart [0100152000022000][v0].nsp", "switch", File(root, "switch/Kart [0100152000022000][v0].nsp").path)
        val plan = adds.plan("Up [0100152000022800][v1].nsp", AddKind.UPDATE, switch, g)
        assertEquals(File(root, "switch/${ExtraKind.UPDATE.label}/Up [0100152000022800][v1].nsp"), plan.places.single())
        assertEquals("done", add(picked("Up [0100152000022800][v1].nsp"), AddKind.UPDATE, switch, g).state)
        assertTrue(plan.places.single().isFile)
        assertTrue(adds.plan("Up.nsp", AddKind.UPDATE, switch, null).problem != null)
    }

    @Test fun aSaveIsPlacedAndSynced() {
        val g = game(1, "Game.gba")
        assertEquals("done", add(picked("mine.sav", "SAVE"), AddKind.SAVE, gba, g, remove = true).state)
        assertEquals("SAVE", File(saveDir, "Game.sav").readText())
        assertEquals(1, synced)
        // The one that's there already may be the very file picked: it isn't deleted.
        val same = File(saveDir, "Game.sav")
        assertEquals("failed", add(PickedFile("Game.sav", 4, same::inputStream, same::delete), AddKind.SAVE, gba, g, remove = true).state)
        assertEquals("SAVE", same.readText())
        assertTrue(adds.plan("mine.zip", AddKind.SAVE, gba, g).problem != null)
        assertTrue(adds.plan("mine.sav", AddKind.SAVE, switch, g).problem != null)
    }

    @Test fun whatAFileIsIsToldByItsName() {
        assertEquals(AddKind.GAME, AddFiles.kindOf("Kart [0100152000022000][v0].nsp"))
        assertEquals(AddKind.UPDATE, AddFiles.kindOf("Kart [0100152000022800][v131072].nsp"))
        assertEquals(AddKind.DLC, AddFiles.kindOf("Kart [0100152000023001][v0].nsp"))
        assertEquals(AddKind.RECOMP, AddFiles.kindOf("Kart.nup"))
        assertEquals(AddKind.SAVE, AddFiles.kindOf("Game.SAV"))
        assertEquals(AddKind.PATCH, AddFiles.kindOf("Hack.bps"))
        assertEquals(gba, AddFiles.platformOf("Game.gba", listOf(switch, gba)))
        assertNull(AddFiles.platformOf("Game.zip", listOf(switch, gba)))
        val games = listOf(game(1, "Game (USA).gba"), game(2, "Other (USA).gba"))
        assertEquals(games[0], AddFiles.gameOf("Game (USA).sav", games))
        assertNull(AddFiles.gameOf("Nothing.sav", games))
    }
}
