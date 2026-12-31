package app.rommsync

import app.rommsync.romm.FolderPullDestination
import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.romm.CheckState
import app.rommsync.romm.FileCheck
import app.rommsync.romm.RemoteGame
import app.rommsync.romm.RemotePlatform
import app.rommsync.romm.RemoteReport
import app.rommsync.data.Library
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommRom
import app.rommsync.romm.RommRomFile
import app.rommsync.data.ExtraItem
import app.rommsync.data.ExtraKind
import app.rommsync.data.Extras
import app.rommsync.data.GameItem
import app.rommsync.data.LocalExtra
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
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Games' updates, DLC and mods, between a device sorted like a Switch folder and a small server standing in for RomM. */
class ExtrasTest {
    @get:Rule val tmp = TemporaryFolder()
    private val socket = ServerSocket(0)
    private val asked = CopyOnWriteArrayList<Pair<String, String>>()
    private val jobs = Jobs(keepFinishedMs = 60_000)
    private val root by lazy { tmp.newFolder("ROMs") }
    /** RomM's web server gives up on it while it joins an upload. */
    @Volatile private var busy = false
    @Volatile private var polls = 0
    /** Holds every part of an upload after the first until it's opened. */
    private val rest = CountDownLatch(1)
    /** What RomM says of the game, if a test does. */
    @Volatile private var onServer: String? = null
    /** Answers in place of what's below, by the request's first line and body, where it isn't null. */
    @Volatile private var answers: (String, String) -> Pair<Int, String>? = { _, _ -> null }
    private val owners = HashMap<String, String>()
    private val updated = ArrayList<RommRom>()
    @Volatile private var compared = 0
    @Volatile private var replacing = emptySet<String>()
    private var known: (Int) -> RommRom? = { id -> kart.rom?.takeIf { it.id == id } }
    private val extras by lazy {
        Extras(jobs, { 1 }, { RommClient("http://127.0.0.1:${socket.localPort}", "tok", retryWaits = emptyList()) }, { listOf(root) }, { root }, { owners }, { p, g -> if (g == null) owners -= p else owners[p] = g }, { r, _ -> updated += r }, { id -> known(id) }, compare = { compared++ }, replacing = { replacing }, setReplacing = { replacing = it }, joinPollMs = 10L)
    }

    private fun serve(s: Socket) = s.use {
        val input = s.getInputStream()
        fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()) } }
        val head = generateSequence { line() }.takeWhile { it.isNotEmpty() }.toList()
        val body = String(input.readNBytes(head.firstOrNull { it.startsWith("Content-Length:", true) }?.substringAfter(':')?.trim()?.toInt() ?: 0))
        asked += head[0] to body
        if (head.any { it.startsWith("x-chunk-index:", true) && it.substringAfter(':').trim() != "0" }) rest.await(20, TimeUnit.SECONDS)
        answers(head[0].substringBefore(" HTTP/"), body)?.let { (status, text) ->
            s.getOutputStream().apply { write("HTTP/1.1 $status X\r\nContent-Length: ${text.toByteArray().size}\r\nConnection: close\r\n\r\n$text".toByteArray()); flush() }
            return@use
        }
        val answer = when {
            head[0].startsWith("GET /api/heartbeat") -> """{"SYSTEM": {"VERSION": "5.5.2"}}"""
            head[0].startsWith("GET /api/roms/1/content/") -> "DATA"
            head[0].startsWith("GET /api/roms/1 ") && onServer != null -> onServer!!
            head[0].startsWith("GET /api/roms/1 ") && busy -> { val sent = asked.any { "/complete" in it.first }; if (!sent) """{"id": 1, "platform_id": 9, "fs_name": "Kart.nsp"}""" else if (++polls < 3) "not json" else """{"id": 1, "platform_id": 9, "fs_name": "Kart", "files": [{"id": 70, "file_name": "Up [0100152000022800].nsp", "full_path": "roms/switch/Kart/update/Up [0100152000022800].nsp"}]}""" }
            head[0].startsWith("GET /api/roms/1 ") -> """{"id": 1, "platform_id": 9, "fs_name": "Kart"}"""
            head[0].startsWith("POST /api/roms/upload/start") -> """{"upload_id": "u"}"""
            else -> "{}"
        }
        s.getOutputStream().apply { write("HTTP/1.1 ${if (busy && "/complete" in head[0]) "504 Gateway Timeout" else "200 OK"}\r\nContent-Length: ${answer.length}\r\nConnection: close\r\n\r\n$answer".toByteArray()); flush() }
    }

    @Before fun setUp() { thread(isDaemon = true) { while (true) { val s = runCatching { socket.accept() }.getOrNull() ?: break; thread(isDaemon = true) { runCatching { serve(s) } } } } }
    @After fun tearDown() { socket.close() }

    private fun finish(id: Long): JobInfo = runBlocking { withTimeout(20_000) { jobs.list.first { l -> l.any { it.id == id && it.state !in setOf("waiting", "running") } }.first { it.id == id } } }
    private fun file(path: String, text: String = "DATA") = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }
    private fun game(id: Int, name: String, rom: RommRom? = RommRom(id, 9, name), path: String? = null, isDir: Boolean = false) =
        GameItem("r$id", name, "p9", "switch", if (path == null) Where.ROMM else Where.BOTH, id, path, isDir, 1, name, rom)
    private fun rom(vararg files: String) = RommRom(1, 9, "Kart", multipleFiles = true, files = files.mapIndexed { i, f -> RommRomFile(50 + i, f.substringAfterLast('/'), "roms/switch/Kart/$f", 4) })

    private val kart = game(1, "Mario Kart 8 Deluxe [0100152000022000][v0].nsp")
    private val za = game(2, "Pokemon Legends Z-A [0100F43008C44000][v0].nsp")
    private val sword = game(3, "Pokemon Sword [0100ABF008968000][USA][v0].nsp")
    private val civ = game(4, "Sid Meier's Civilization VII [01007EF00011E000].nsp")
    private val all = listOf(kart, za, sword, civ)
    private fun whose(path: String, games: List<GameItem> = all): Set<String> {
        file("switch/$path")
        val e = Extras.scan(File(root, "switch")).single { it.file == File(root, "switch/$path") }
        return Extras.match(listOf(e), games, owners).getValue(e)
    }

    @Test fun aRecompIsItsGamesAndWhatWasBuiltFromItIsLeftOut() {
        val nup = file("switch/Recomps/0100152000022000/Mario Kart 8 Deluxe.nup")
        for (f in listOf("pack/main.patched.bin", "pack/shaders/v-1/x.lib", "0100152000022000-work/ondevice/job.json", "mod-85/pack/a.bin", "mod-85/b.bin", "main.bin", "log.zip", "readme.txt")) file("switch/Recomps/0100152000022000/$f")
        file("switch/Recomps/pack/sdk.bin")
        val e = Extras.scan(File(root, "switch")).single()
        assertEquals(nup, e.file)
        assertEquals(ExtraKind.RECOMP, e.kind)
        assertEquals(setOf("r1"), Extras.match(listOf(e), all, owners).getValue(e))
    }

    @Test fun aGameWithOnlyItsRecompHereCountsAsHere() {
        val nup = file("switch/Recomps/0100152000022000/Mario Kart 8 Deluxe.nup")
        file("switch/Recomps/0100ABF008968000/Pokémon Sword.nup")
        val base = file("switch/.ROMs/Pokemon Sword [0100ABF008968000][USA][v0].nsp")
        // An update alone doesn't make its game one that's here.
        file("switch/Updates/Pokemon Legends Z-A [0100F43008C44800][v327680].nsp")
        val roms = listOf(kart, za, sword).associate { it.romId!! to it.rom!! } + (5 to RommRom(5, 9, "Pokemon Sword [0100ABF008968000][EUR].xci"))
        val report = RemoteReport(
            1L, listOf(RemotePlatform(9, "switch", "Switch", 4, "switch", both = 1, remoteOnly = 3)),
            listOf(
                RemoteGame("switch", 9, kart.fileName, romId = 1, remoteName = kart.fileName, remoteSize = 7),
                RemoteGame("switch", 9, za.fileName, romId = 2, remoteName = za.fileName),
                RemoteGame("switch", 9, base.name, base.path, 4, romId = 3, remoteName = base.name, pairedBy = "name"),
                RemoteGame("switch", 9, "Pokemon Sword [0100ABF008968000][EUR].xci", romId = 5),
            ), emptyList(),
        )
        // Sword's goes with the file here, not also with RomM's other entry for it.
        assertEquals(mapOf(1 to nup.path), extras.recomps(report, roms::get))
        // Of two it could be of, it's the one RomM keeps it with, else neither.
        val again = RommRom(6, 9, "Kart 8 [0100152000022000].xci")
        val two = report.copy(games = report.games + RemoteGame("switch", 9, again.fsName, romId = 6))
        assertEquals(emptyMap<Int, String>(), extras.recomps(two, (roms + (6 to again))::get))
        val with = RommRom(6, 9, "Kart 8 [0100152000022000]", fsPath = "roms/switch", multipleFiles = true, files = listOf(RommRomFile(60, nup.name, "roms/switch/Kart 8 [0100152000022000]/recomp/${nup.name}", 4)))
        assertEquals(mapOf(6 to nup.path), extras.recomps(two, (roms + (6 to with))::get))
        // One the user said the game of counts for that one.
        owners[nup.path] = za.fileName
        assertEquals(mapOf(2 to nup.path), extras.recomps(report, roms::get))
        val lib = Library.of(report.copy(games = report.games.map { if (it.romId == 1) it.copy(recomp = nup.path) else it }), rom = roms::get)
        val g = lib.game("r1")!!
        assertEquals(Where.BOTH, g.where)
        assertEquals(null, g.path)
        assertTrue(g.hasFile)
        assertEquals(false, g.copyMayDiffer)
        assertEquals(2, lib.onDevice)
        assertTrue(lib.missing.none { it.key == "r1" })
        assertEquals(emptyList<GameItem>(), lib.deviceOnly)
    }

    @Test fun whatLiesLooseAmongTheGamesGoesWithItsGame() {
        val old = file("switch2/Pokemon Pokopia (Game + v2.0.1).nup")
        val new = file("switch2/Pokémon Pokopia [0400A3A01EE4C000][v0][v3.0.0][DLC].nup")
        val dlc = file("switch2/Pokemon Pokopia [DLC][0400A3A01EE4D001].nsp")
        val other = file("switch2/Other [DLC][0400B00000001001].nsp")
        val rom = RommRom(1, 9, old.name, name = "Pokémon Pokopia")
        fun here(f: File) = RemoteGame("switch2", 9, f.name, f.path, 4)
        val there = here(old).copy(romId = 1, remoteName = old.name, pairedBy = "name")
        fun report(vararg games: RemoteGame) = RemoteReport(1L, listOf(RemotePlatform(9, "switch-2", "Switch 2", 1, "switch2")), games.toList(), emptyList())
        // DLC of no game here or there stays by itself.
        val got = extras.loose(report(there, here(new), here(dlc), here(other))) { rom }
        assertEquals(mapOf(new.path to "r1", dlc.path to "r1"), got)
        val g = Library.of(report(there.copy(loose = got.keys.toList()), here(other))) { rom }.game("r1")!!
        val items = extras.of(g, listOf(g)).items
        assertEquals(listOf(ExtraKind.DLC to dlc, ExtraKind.RECOMP to new), items.map { it.kind to it.local?.file })
        // Gone, the library is to be told.
        assertEquals("done", finish(extras.deleteHere(g, items[0])).state)
        assertEquals(1, compared)
        assertTrue(new.isFile)
        // With no other file of it here, the recomp is what it's played from.
        val away = RemoteGame("switch2", 9, old.name, romId = 1, remoteName = old.name)
        assertEquals(mapOf(new.path to "r1"), extras.loose(report(away, here(new))) { rom })
        assertEquals(mapOf(1 to new.path), extras.recomps(report(away.copy(loose = listOf(new.path)))) { rom })
        // One RomM lacks is a game, which its DLC goes with.
        assertEquals(mapOf(dlc.path to "d${new.path}"), extras.loose(report(here(new), here(dlc))) { null })
        // Beside the game's own file, both go with that, on RomM or not.
        val base = file("switch2/Pokemon Pokopia [0400A3A01EE4C000].nsp")
        assertEquals(mapOf(new.path to "d${base.path}", dlc.path to "d${base.path}"), extras.loose(report(here(base), here(new), here(dlc))) { null })
        // Not any of two games it could be of.
        assertEquals(emptyMap<String, String>(), extras.loose(report(away, away.copy(romId = 2), here(new))) { rom.copy(id = it) })
    }

    @Test fun recompsAreFoundAlsoOfGamesHereWithTheirOwnFile() {
        val nup = file("switch/Recomps/0100152000022000/Mario Kart 8 Deluxe.nup")
        file("switch/Recomps/0100152000022000/pack/x.nup")
        file("switch/Recomps/Unknown.nup")
        val own = kart.copy(path = file("switch/ROMs/${kart.fileName}").path, where = Where.BOTH)
        assertEquals(mapOf(kart.romId to listOf(nup.path)), extras.recompsOf(listOf(own)))
        assertEquals(mapOf(kart.romId to listOf(nup.path)), extras.recompsOf(listOf(kart.copy(path = null, where = Where.ROMM))))
        // Of two entries of the same game, it's the one that's here.
        val other = own.copy(key = "r77", romId = 77, path = null, where = Where.ROMM)
        assertEquals(mapOf(kart.romId to listOf(nup.path)), extras.recompsOf(listOf(other, own)))
        assertTrue(extras.recompsOf(listOf(other, own.copy(path = null))).isEmpty())
    }

    @Test fun aRecompGoingOrComingComparesAgain() {
        file("switch/Recomps/0100152000022000/Mario Kart 8 Deluxe.nup")
        file("switch/Mods/0100152000022000/a.bin")
        fun item(n: String) = extras.of(kart.copy(rom = null, romId = null), listOf(kart.copy(rom = null, romId = null))).items.single { it.name == n }
        assertEquals("done", finish(extras.deleteHere(kart.copy(rom = null, romId = null), item("a.bin"))).state)
        assertEquals(0, compared)
        assertEquals("done", finish(extras.deleteHere(kart.copy(rom = null, romId = null), item("Mario Kart 8 Deluxe.nup"))).state)
        assertEquals(1, compared)
    }

    @Test fun aRecompOnRommPairsWithTheOneHereAndIsNoPartOfTheGame() {
        val name = "Mario Kart 8 Deluxe [0100152000022000][v0].nsp"
        val base = "roms/switch/Kart"
        val rom = RommRom(1, 9, "Kart", fsPath = "roms/switch", multipleFiles = true, files = listOf(RommRomFile(50, name, "$base/$name", 4), RommRomFile(51, "Mario Kart 8 Deluxe.nup", "$base/recomp/Mario Kart 8 Deluxe.nup", 4)))
        assertEquals(50, rom.gameFile?.id)
        assertEquals("the game and 1 recomp", Extras.told(rom))
        val g = kart.copy(rom = rom)
        val e = LocalExtra(file("switch/Recomps/0100152000022000/Mario Kart 8 Deluxe.nup"), ExtraKind.RECOMP, listOf("0100152000022000"))
        val here = Extras.pair(g, listOf(e)).single()
        assertEquals(51, here.remote?.id)
        assertEquals(e, here.local)
        // Not ticked unasked, big as it is.
        val away = Extras.pair(g, emptyList())
        assertTrue(away.single().downloadable)
        assertEquals(emptyList<ExtraItem>(), Extras.suggested(away))
        // Beside what its app builds, in the folder there is or a new one of the game's id.
        assertEquals(e.file, extras.target(g, away.single()).second)
        File(root, "switch/Recomps").deleteRecursively()
        assertEquals(e.file, extras.target(g, away.single()).second)
        // Never into what was built from one, whose name has the id too.
        file("switch/Recomps/0100152000022000-work/ondevice/job.json")
        assertEquals(e.file, extras.target(g, away.single()).second)
        // Nor is that part of a game that is a folder.
        for (f in listOf("a.bin", "b.bin", "recomp/Kart.nup", "recomp/pack/main.bin")) file("gba/Kart/$f")
        val folder = game(1, "Kart", rom = null, path = File(root, "gba/Kart").path, isDir = true)
        assertEquals(listOf("a.bin", "b.bin"), Extras.own(folder, emptyList()).map { it.path })
    }

    @Test fun whatARecompilerLeftBesideAGameIsNoneOfItsExtras() {
        file("switch2/Pokopia (Game + v2.0.1).nup")
        file("switch2/0400A3A01EE4C000-work/ondevice/job.json")
        file("switch2/Pokopia [0400A3A01EE4C000]/updates/327680/romfs/0x00011c54.fdata")
        file("switch2/Pokopia [0400A3A01EE4C000]/updates/note.txt")
        // Without its work folder an unpacked title is as any game's folder, but its insides still aren't updates.
        file("switch2/Other [0400A3A01EE4E000]/updates/65536/exefs/main")
        file("switch2/Other [0400A3A01EE4E000]/updates/Other [0400A3A01EE4E800][v65536].nsp")
        file("switch2/Mods/Other [0400A3A01EE4E000]/60fps/exefs/main.pchtxt")
        file("switch2/Patches/Other [0400A3A01EE4E000]/exefs/fix.ips")
        assertEquals(listOf("fix.ips", "main.pchtxt", "Other [0400A3A01EE4E800][v65536].nsp"), Extras.scan(File(root, "switch2")).map { it.file.name })
    }

    @Test fun filesAreMatchedByTitleIdThenByTitle() {
        assertEquals(setOf("r1"), whose("Updates/Whatever [0100152000022800][v1441792].nsp"))
        assertEquals(setOf("r2"), whose("DLC/Pokmon Legends ZA [0100F43008C45002].nsp"))
        assertEquals(setOf("r4"), whose("DLC/CIVVII/Pack [01007EF00011F001].nsp"))
        assertEquals(setOf("r1"), whose("Mods/0100152000022000-Textures-1.0.zip"))
        // No id, or one mistyped: its title.
        assertEquals(setOf("r3"), whose("Updates/Pokemon Sword [100ABF008968800][v1].nsp"))
        assertEquals(setOf("r4"), whose("DLC/CIVVII/Sid Meiers Civilization VII [Tides DLC][US].nsp"))
        assertEquals(setOf("r1"), whose("DLC/Mario Kart 8 Deluxe [010015200002300x].nsp"))
        // Another game's id, a longer title, or two games of the title: not guessed at.
        assertEquals(emptySet<String>(), whose("Updates/Pokemon Sword [0100000011D90800].nsp"))
        assertEquals(emptySet<String>(), whose("Updates/Pokemon Sword and Friends.nsp"))
        assertEquals(emptySet<String>(), whose("Updates/Twin.nsp", listOf(game(5, "Twin (USA).nsp"), game(6, "Twin (Europe).nsp"))))
        // In a folder of the game's, by that.
        assertEquals(setOf("r5"), whose("Odd Game/update/v2.nsp", listOf(game(5, "Odd Game.nsp"))))
        // RomM knows the id though the name has none. 3DS updates differ in the first half.
        assertEquals(setOf("r7"), whose("Updates/x [0004000E00055D00].cia", listOf(game(7, "Zelda.cia", RommRom(7, 9, "Zelda.cia", titleId = "0004000000055D00")))))
        // What the user said goes before all that.
        owners[File(root, "switch/Updates/Whatever [0100152000022800][v1441792].nsp").path] = za.fileName
        assertEquals(setOf("r2"), whose("Updates/Whatever [0100152000022800][v1441792].nsp"))
    }

    @Test fun bothSidesArePairedWhateverFoldersTheyAreIn() {
        val g = kart.copy(rom = rom("Kart.nsp", "update/a.nsp", "updates/b.nsp", "dlc/pack/c.nsp", "mod/x/main.bin", "mod/y/main.bin", "patch/p.zip"))
        file("switch/Updates/Mario Kart 8 Deluxe/a.nsp")
        file("switch/Updates/0100152000022800/b.nsp", "another")
        file("switch/DLC/c [0100152000023001].nsp")
        file("switch/Mods/0100152000022000/y/main.bin")
        file("switch/Mods/0100152000022000/p.zip")
        file("switch/Mods/.hidden/0100152000022000.zip")
        file("switch/Updates/stray.nsp")
        val got = extras.of(g, listOf(g, za))
        fun at(k: String) = got.items.single { "${it.kind.folder}/${it.path}" == k }
        assertEquals(setOf("update/a.nsp", "update/b.nsp", "dlc/c.nsp", "dlc/c [0100152000023001].nsp", "mod/x/main.bin", "mod/y/main.bin", "patch/p.zip"), got.items.map { "${it.kind.folder}/${it.path}" }.toSet())
        assertTrue(at("update/a.nsp").run { local != null && !differs })
        assertTrue(at("update/b.nsp").differs)
        assertEquals(null, at("dlc/c.nsp").local)
        assertEquals(null, at("mod/x/main.bin").local)
        assertEquals("y", at("mod/y/main.bin").local?.file?.parentFile?.name)
        assertEquals(ExtraKind.MOD, at("patch/p.zip").local?.kind)
        assertEquals(listOf("stray.nsp"), got.unmatched.map { it.file.name })
        extras.choose(got.unmatched.single(), g)
        assertTrue(extras.of(g, listOf(g, za)).items.single { it.name == "stray.nsp" }.chosen)
    }

    @Test fun whatRommHasRightBesideTheGameIsThere() {
        val base = "Mario Kart 8 Deluxe [0100152000022000][v0].nsp"
        val update = "Mario Kart 8 Deluxe [0100152000022800][v1441792].nsp"
        val dlc = "Mario Kart 8 Deluxe [Wave 1-6][010015200002300x].nsp"
        val other = "Mario Kart 8 Deluxe [0100152000022800][v1].nsp"
        file("switch/Updates/$update"); file("switch/Updates/$other"); file("switch/DLC/$dlc", "another")
        val items = extras.of(kart.copy(rom = rom(base, update, dlc)), all).items.associateBy { it.name }
        // Only what's here or in its own folder there is listed: what else is beside the game may be part of it.
        assertEquals(setOf(update, dlc, other), items.keys)
        assertEquals(51, items.getValue(update).remote?.id)
        assertFalse(items.getValue(update).differs)
        assertEquals(ExtraKind.UPDATE, items.getValue(update).kind)
        assertEquals(ExtraKind.DLC, items.getValue(dlc).kind)
        assertTrue(items.getValue(dlc).differs)
        assertEquals(null, items.getValue(other).remote)
        // One in its own folder there goes first.
        val both = extras.of(kart.copy(rom = rom(base, update, "update/$update")), all).items.filter { it.name == update }
        assertEquals(listOf(52), both.map { it.remote?.id })
        // One RomM has lost can be uploaded again.
        val lost = rom(base, update).let { r -> r.copy(files = r.files.map { if (it.fileName == update) it.copy(missing = true) else it }) }
        assertEquals(null, extras.of(kart.copy(rom = lost), all).items.single { it.name == update }.remote)
        // A file of an unpacked mod isn't the game's of that name.
        file("switch/Mods/0100152000022000/romfs/config.json")
        val mod = extras.of(kart.copy(rom = rom(base, "config.json", "data/config.json")), all).items.single { it.name == "config.json" }
        assertEquals("romfs/config.json", mod.path)
        assertEquals(null, mod.remote)
        // The game's own file isn't an update, whatever it's called.
        assertEquals(null, extras.of(kart.copy(rom = rom(update, "dlc/x.nsp")), all).items.single { it.name == update }.remote)
    }

    @Test fun updatesOnlyRommHasBesideTheGameAreListedOnceAndSuggestedByVersion() {
        val base = "Mario Kart 8 Deluxe [0100152000022000][v0].nsp"
        val old = "Mario Kart 8 Deluxe [0100152000022800][v1441792][US][Up v4.0.0].nsp"
        val new = "Mario Kart 8 Deluxe [0100152000022800][v1507328][US][Up v4.0.1].nsp"
        val dlc = "Mario Kart 8 Deluxe [Wave 1-6 DLC Unlocker][010015200002300x][USA][v1114112].nsp"
        val g = kart.copy(rom = rom(base, old, new, dlc, "manual/m.pdf", "mod/a.zip"))
        file("switch/Updates/$old")
        val got = extras.of(g, all)
        assertEquals(listOf(old, new, dlc, "a.zip"), got.items.map { it.name })
        assertEquals(listOf(false, true, true, true), got.items.map { it.downloadable })
        assertEquals(emptyList<Any>(), got.own)
        assertEquals(listOf("manual" to "m.pdf"), got.others.map { it.first to it.second.fileName })
        assertEquals(listOf(new, dlc), Extras.suggested(got.items).map { it.name })
        assertEquals(setOf(51, 52, 53, 55), Extras.ids(g.rom!!))
        assertEquals("done", finish(extras.download(g, got.items[1], all)).state)
        assertTrue(File(root, "switch/Updates/$new").isFile)
    }

    @Test fun whatOnlyTheFolderHereTellsIsNotTheGamesToo() {
        val base = "Mario Kart 8 Deluxe [0100152000022000][v0].nsp"
        val dlc = "Mario Kart 8 Deluxe [Wave 1-6][010015200002300x].nsp"
        file("switch/DLC/$dlc")
        val got = extras.of(kart.copy(rom = rom(base, dlc)), all)
        assertEquals(listOf(dlc), got.items.map { it.name })
        assertEquals(listOf(base), got.own.map { it.path })
    }

    @Test fun lostUpdatesAreShownButNotSuggested() {
        fun names(vararg f: String, lost: String? = null) = rom("Kart.nsp", *f).let { r -> kart.copy(rom = r.copy(files = r.files.map { it.copy(missing = it.fileName == lost) })) }
        fun suggested(g: GameItem) = Extras.suggested(extras.of(g, all).items).map { it.name }
        val g = names("K [Update v1.0].nsp", "K [Update v2.0].nsp", lost = "K [Update v2.0].nsp")
        assertEquals(2, extras.of(g, all).items.size)
        assertEquals(listOf("K [Update v1.0].nsp"), suggested(g))
        assertFalse(Extras.any(names("K [Update v1.0].nsp", lost = "K [Update v1.0].nsp").rom!!))
        // One here without a version doesn't bring back the older ones.
        file("switch/Updates/Mario Kart 8 Deluxe Update.nsp")
        assertEquals(listOf("K [Update v2.0].nsp"), suggested(names("K [Update v1.0].nsp", "K [Update v2.0].nsp")))
        assertEquals(2, suggested(names("K [Update v1.0].nsp", "K [Update].nsp")).size)
    }

    @Test fun aFileIsDeletedHereOnlyWhileRommHasItOrIfItNeverDid() {
        val g = kart.copy(rom = rom("Kart.nsp", "update/a.nsp"))
        fun item(n: String) = extras.of(g, listOf(g)).items.single { it.name == n }
        val a = file("switch/Updates/Mario Kart 8 Deluxe/a.nsp")
        val b = file("switch/Updates/Mario Kart 8 Deluxe [0100152000022800].nsp")
        onServer = """{"id": 1, "platform_id": 9, "fs_name": "Kart", "files": []}"""
        assertEquals("failed", finish(extras.deleteHere(g, item("a.nsp"))).state)
        assertTrue(a.isFile)
        onServer = """{"id": 1, "platform_id": 9, "fs_name": "Kart", "files": [{"id": 51, "file_name": "a.nsp", "file_size_bytes": 4}]}"""
        assertEquals("done", finish(extras.deleteHere(g, item("a.nsp"))).state)
        // Its own folder, now empty, goes too; the one for all games' stays.
        assertFalse(a.parentFile!!.exists())
        assertTrue(b.isFile)
        val before = asked.size
        assertEquals("done", finish(extras.deleteHere(g, item(b.name))).state)
        assertFalse(b.exists())
        assertEquals(before, asked.size)
        assertTrue(File(root, "switch/Updates").isDirectory)
        // Nothing outside the platform's folder.
        val out = File(root, "out.nsp").apply { writeText("x") }
        assertEquals("failed", finish(extras.deleteHere(g, ExtraItem(ExtraKind.UPDATE, "out.nsp", null, app.rommsync.data.LocalExtra(out, ExtraKind.UPDATE)))).state)
        assertTrue(out.isFile)
    }

    @Test fun onlyWhatWasShownIsDeletedFromRommAndNeverTheGame() {
        val g = kart.copy(rom = rom("Kart.nsp", "update/a.nsp"))
        val (game, up) = g.rom!!.files
        fun server(size: Int) { onServer = """{"id": 1, "platform_id": 9, "fs_name": "Kart", "has_nested_single_file": true, "files": [{"id": 50, "file_name": "Kart.nsp", "full_path": "roms/switch/Kart/Kart.nsp", "file_size_bytes": 4}, {"id": 51, "file_name": "a.nsp", "full_path": "roms/switch/Kart/update/a.nsp", "file_size_bytes": $size}]}""" }
        fun deletes() = asked.map { it.first }.filter { it.startsWith("DELETE") }
        server(9)
        assertEquals("failed", finish(extras.deleteThere(g, up)).state)
        server(4)
        assertEquals("failed", finish(extras.deleteThere(g, game)).state)
        assertEquals(emptyList<String>(), deletes())
        assertEquals("done", finish(extras.deleteThere(g, up)).state)
        assertEquals(listOf("DELETE /api/roms/1/files/51 HTTP/1.1"), deletes())
        assertEquals(1, updated.size)
        known = { null }
        assertEquals("cancelled", finish(extras.deleteThere(g, up)).state)
        assertEquals(1, deletes().size)
    }

    @Test fun aGamesOwnFileOnRommIsNotDeletedForOneOfItsNameHere() {
        file("switch/Mods/0100152000022000/a.bin")
        val g = kart.copy(rom = rom("a.cue", "a.bin", "update/u.bin"))
        val item = extras.of(g, listOf(g)).items.single { it.name == "a.bin" }
        assertEquals(51, item.remote?.id)
        assertFalse(Extras.apart(g.rom!!, item.remote!!))
        assertTrue(Extras.apart(g.rom!!, g.rom!!.files[2]))
        onServer = """{"id": 1, "platform_id": 9, "fs_name": "Kart", "has_multiple_files": true, "files": [{"id": 50, "file_name": "a.cue", "full_path": "roms/switch/Kart/a.cue", "file_size_bytes": 4}, {"id": 51, "file_name": "a.bin", "full_path": "roms/switch/Kart/a.bin", "file_size_bytes": 4}]}"""
        assertEquals("failed", finish(extras.deleteThere(g, item.remote!!)).state)
        assertTrue(asked.none { it.first.startsWith("DELETE") })
    }

    @Test fun aFolderGameJoinsItsUpdatesDownloadedBefore() {
        val dest = FolderPullDestination { listOf(root) }
        val rom = RommRom(5, 9, "Kart", multipleFiles = true)
        val up = file("psx/Kart/update/v1.bin", "mine")
        fun got(vararg f: String) = File(dest.staging(rom, "psx"), "Kart").also { d -> f.forEach { File(d, it).apply { parentFile!!.mkdirs(); writeText("x") } } }
        assertEquals(null, dest.refuse(rom, "psx"))
        assertTrue(runCatching { dest.deliver(rom, "psx", got("a.cue", "update/v1.bin")) }.isFailure)
        assertFalse(File(root, "psx/Kart/a.cue").exists())
        dest.staging(rom, "psx").deleteRecursively()
        dest.deliver(rom, "psx", got("a.cue", "update/v2.bin"))
        assertEquals("mine", up.readText())
        assertTrue(File(root, "psx/Kart/a.cue").isFile && File(root, "psx/Kart/update/v2.bin").isFile)
        // Now the game is there.
        assertTrue(dest.refuse(rom, "psx") != null)
    }

    @Test fun aFolderGamesOwnFilesAreListedOnceWithoutItsExtras() {
        val dir = File(root, "psx/Kart")
        file("psx/Kart/a.cue"); file("psx/Kart/a.bin", "longer"); file("psx/Kart/Kart [Update 1.1].bin"); file("psx/Kart/dlc/d.bin")
        val g = GameItem("r1", "Kart", "p9", "psx", Where.BOTH, 1, dir.path, true, 1, "Kart", rom("a.cue", "a.bin", "b.bin", "Kart [Update 1.1].bin", "dlc/d.bin"))
        val got = extras.of(g, listOf(g))
        assertEquals(listOf("a.bin", "a.cue", "b.bin"), got.own.map { it.path })
        assertEquals(listOf(true, false, false), got.own.map { it.differs })
        assertEquals(listOf(true, true, false), got.own.map { it.here })
        assertEquals(listOf("Kart [Update 1.1].bin" to true, "d.bin" to true), got.items.map { it.name to (it.local != null && it.remote != null) })
        assertFalse(extras.shared(g, got.items[0]))
        assertTrue(extras.shared(kart, got.items[0]))
    }

    @Test fun downloadsGoWithThePlatformsOthersElseWithTheGame() {
        val g = kart.copy(rom = rom("Kart.nsp", "update/v2.nsp", "dlc/d.nsp"))
        fun item(name: String) = extras.of(g, listOf(g)).items.single { it.name == name }
        File(root, "switch/Updates").mkdirs()
        assertEquals("done", finish(extras.download(g, item("v2.nsp"), listOf(g))).state)
        assertEquals("DATA", File(root, "switch/Updates/v2.nsp").readText())
        // Its name says nothing, so whose it is is kept.
        assertTrue(item("v2.nsp").run { local != null && chosen })
        // Switch emulators look for DLC in one folder: it's made. Elsewhere it goes with the game.
        assertEquals(File(root, "switch/DLC/d.nsp"), extras.target(g, item("d.nsp")).second)
        assertEquals(File(root, "ps3/Mario Kart 8 Deluxe [0100152000022000][v0]/dlc/d.nsp"), extras.target(g.copy(folder = "ps3"), item("d.nsp")).second)
        val own = File(root, "switch/Mario Kart 8 Deluxe [0100152000022000][v0]/dlc/d.nsp")
        own.parentFile!!.mkdirs()
        own.writeText("DATA")
        assertTrue(item("d.nsp").run { local != null && !chosen })
        assertFalse(File(root, ".rommsync").exists())
        assertTrue(asked.any { it.first.startsWith("GET /api/roms/1/content/v2.nsp?file_ids=51 ") })
        // Over nothing, and nowhere else.
        val there = file("switch/Updates/v2.nsp", "mine")
        assertEquals("failed", finish(extras.download(g, item("v2.nsp"), listOf(g))).state)
        assertEquals("mine", there.readText())
        val bad = ExtraItem(ExtraKind.MOD, "../../../out.bin", RommRomFile(60, "out.bin", size = 4), null)
        assertEquals("failed", finish(extras.download(g, bad, listOf(g))).state)
        assertFalse(File(root, "out.bin").exists())
        // A game that is a folder here has its own inside.
        val dir = File(root, "ps3/Folder").apply { mkdirs() }
        assertEquals(File(dir, "dlc/d.nsp"), extras.target(g.copy(folder = "ps3", path = dir.path, isDir = true), item("d.nsp")).second)
    }

    @Test fun aGameGoesWhereThePlatformsOthersAre() {
        file("switch/.ROMs/Kart.nsp")
        file("switch/Updates/a.nsp")
        val dest = FolderPullDestination { listOf(root) }
        val rom = RommRom(5, 9, "New.nsp")
        val got = File(dest.staging(rom, "switch"), "New.nsp").apply { parentFile!!.mkdirs(); writeText("x") }
        assertEquals(File(root, "switch/.ROMs/New.nsp"), dest.deliver(rom, "switch", got))
        assertTrue(dest.refuse(rom, "switch") != null)
        assertEquals(null, dest.refuse(rom.copy(fsName = "Other.nsp"), "switch"))
    }

    @Test fun uploadsGoIntoTheGamesSubfolder() {
        file("switch/Mods/0100152000022000/romfs/a.bin")
        val f = file("switch/Updates/Up [0100152000022800].nsp")
        val got = extras.of(kart, all).items
        got.forEach { assertEquals("done", finish(extras.upload(kart, it)).state) }
        assertEquals(
            listOf("""{"filename":"Up [0100152000022800].nsp","rom_id":1,"folder":"update"}""", """{"filename":"a.bin","rom_id":1,"folder":"mod/romfs"}"""),
            asked.filter { it.first.startsWith("POST /api/roms/upload/start") }.map { it.second },
        )
        assertEquals(listOf("Kart", "Kart"), updated.map { it.fsName })
        assertTrue(f.isFile)
        f.delete()
        assertEquals("failed", finish(extras.upload(kart, got[0])).state)
    }

    @Test fun anUploadRommIsStillJoiningIsWaitedFor() {
        file("switch/Updates/Up [0100152000022800].nsp")
        busy = true
        assertEquals("done", finish(extras.upload(kart, extras.of(kart, all).items.single())).state)
        assertEquals(3, polls)
        assertEquals("Kart", updated.single().fsName)
    }

    @Test fun anUploadSaysHowMuchOfTheFileIsThrough() {
        val f = file("switch/Updates/Up [0100152000022800].nsp")
        RandomAccessFile(f, "rw").use { it.setLength(9L shl 20) }
        val id = extras.upload(kart, extras.of(kart, all).items.single())
        val said = try {
            runBlocking { withTimeout(20_000) { jobs.list.first { l -> l.any { it.id == id && it.done > 0 && " of " in it.step.orEmpty() } }.first { it.id == id }.step } }
        } finally { rest.countDown() }
        assertEquals("Uploading ${f.name}: 4.5 MB of 9.0 MB", said)
        assertEquals("done", finish(id).state)
    }

    /** RomM with [files] (name to size) as game 1, taking uploads, deletes and renames. */
    private inner class Romm(var name: String, vararg files: Pair<String, Int>) {
        val files = files.withIndex().associateTo(LinkedHashMap()) { (i, f) -> 50 + i to f }
        var folder = files.size > 1
        var may = true; var lists = true; var renames = true; var deletes = true
        val did = CopyOnWriteArrayList<String>()
        private var next = 90
        private var coming = ""
        private var size = 0
        /** Done as RomM puts an upload together. */
        var meanwhile: () -> Unit = {}
        fun json() = """{"id": 1, "platform_id": 9, "fs_name": "$name", "fs_path": "roms/switch2", "has_multiple_files": ${files.size > 1}, "has_nested_single_file": ${folder && files.size == 1}, "files": [${files.entries.joinToString { (id, f) -> """{"id": $id, "file_name": "${f.first.substringAfterLast('/')}", "full_path": "roms/switch2/${if (folder) "$name/" else ""}${f.first}", "file_size_bytes": ${f.second}, "crc_hash": "$id"}""" }}]}"""
        fun rom(): RommRom = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(json())
        fun answer(line: String, body: String): Pair<Int, String>? = when {
            line == "GET /api/roms/1" -> 200 to json()
            line == "GET /api/permissions/me" -> 200 to """{"is_admin": false, "grants": [{"action": "rom.upload", "scope": {"kind": "global"}}${if (may) """, {"action": "rom.delete"}""" else ""}]}"""
            line == "POST /api/roms/1/convert-to-folder" -> { did += "folder"; if (!folder) { folder = true; name = name.substringBeforeLast('.') }; 200 to json() }
            line.endsWith("/upload/start") -> { did += "start $body"; coming = (Regex("\"folder\":\"([^\"]*)").find(body)!!.groupValues[1] + "/").trimStart('/') + Regex("\"filename\":\"([^\"]*)").find(body)!!.groupValues[1]; size = 0; null }
            line.startsWith("PUT /api/roms/upload/") -> { size += body.length; null }
            line.endsWith("/complete") -> {
                did += "complete"
                meanwhile()
                // As RomM does: a lone file moves into a folder of its name.
                if (!folder) { folder = true; name = name.substringBeforeLast('.') }
                files.entries.removeIf { it.value.first == coming }
                if (lists) files[next++] = coming to size
                201 to ""
            }
            line.startsWith("DELETE") -> { did += line; if (deletes) { files.remove(line.substringAfterLast('/').toInt()); 200 to "" } else 500 to """{"detail": "disk trouble"}""" }
            line == "PUT /api/roms/1" -> { did += "rename"; if (renames) { name = Regex("name=\"fs_name\"\r\n\r\n(.*)\r\n").find(body)!!.groupValues[1]; 200 to json() } else 409 to """{"detail": "already exists"}""" }
            else -> null
        }
    }
    private fun pokopia(r: Romm): Pair<GameItem, ExtraItem> {
        answers = r::answer
        val old = file("switch2/Pokopia (Game + v2.0.1).nup", "OLD")
        val new = "Pokopia [0400A3A01EE4C000][v3.0.0].nup"
        file("switch2/$new")
        val g = GameItem("r1", "Pokopia", "p9", "switch2", Where.BOTH, 1, old.path, false, 3, old.name, r.rom(), loose = listOf(File(root, "switch2/$new").path))
        known = { r.rom() }
        return g to extras.of(g, listOf(g)).items.single { it.name == new }
    }
    private val old = "Pokopia (Game + v2.0.1).nup"

    @Test fun aRecompReplacesTheOneThatIsTheGameOnRomm() {
        val r = Romm(old, old to 3)
        val (g, item) = pokopia(r)
        assertEquals(50, Extras.replaces(g, item)?.id)
        val job = finish(extras.replace(g, item, keep = false))
        assertEquals("done", job.state)
        assertFalse(job.warning)
        assertEquals(listOf("""start {"filename":"${item.name}","rom_id":1,"folder":"","overwrite":true}""", "complete", "DELETE /api/roms/1/files/50", "rename"), r.did.toList())
        assertEquals(listOf(item.name to 4), r.files.values.toList())
        // The game goes by its file's name again, also with no extras in the folder.
        assertEquals(item.name, r.rom().gameAlone().fsName)
        assertEquals(1, compared)
        // Both files here are left alone.
        assertTrue(File(root, "switch2/$old").isFile && item.local!!.file.isFile)
    }

    @Test fun theGameOnRommStaysUntilItsReplacementIsThere() {
        fun replace(r: Romm): JobInfo = pokopia(r).let { (g, item) -> finish(extras.replace(g, item, keep = false)) }
        // Not allowed to delete: nothing is even sent.
        Romm(old, old to 3).also { it.may = false }.let { r -> assertEquals("failed", replace(r).state); assertEquals(emptyList<String>(), r.did.toList()) }
        // Uploaded, but not listed.
        Romm(old, old to 3).also { it.lists = false }.let { r -> assertEquals("failed", replace(r).state); assertEquals(listOf(old to 3), r.files.values.toList()) }
        // Another file by now.
        Romm(old, old to 3).let { r ->
            val (g, item) = pokopia(r)
            r.files[50] = old to 5
            assertEquals("failed", finish(extras.replace(g, item, keep = false)).state)
            assertEquals(emptyList<String>(), r.did.toList())
        }
        // Empty, or still being written.
        Romm(old, old to 3).let { r ->
            val (g, item) = pokopia(r)
            item.local!!.file.writeText("")
            assertEquals("failed", finish(extras.replace(g, item, keep = false)).state)
            assertEquals(emptyList<String>(), r.did.toList())
        }
        Romm(old, old to 3).let { r ->
            val (g, item) = pokopia(r)
            r.meanwhile = { item.local!!.file.appendText("more") }
            assertTrue(finish(extras.replace(g, item, keep = false)).message!!.contains("changed during the upload"))
            assertTrue(r.files.values.any { it.first == old })
            // Whole by then, it goes over the part that was sent.
            r.meanwhile = {}
            item.local!!.file.writeText("DATA")
            r.files.entries.single { it.value.first == item.name }.setValue(item.name to 2)
            assertEquals("done", finish(extras.replace(g, item, keep = false)).state)
            assertEquals(listOf(item.name to 4), r.files.values.toList())
        }
        // Cancelled as RomM puts it together.
        Romm(old, old to 3).let { r ->
            r.meanwhile = { jobs.cancel(jobs.list.value.single { it.state == "running" }.id) }
            assertEquals("cancelled", replace(r).state)
            assertTrue(r.files.values.any { it.first == old })
        }
        // Renaming is only for looks.
        Romm(old, old to 3).also { it.renames = false }.let { r -> replace(r).let { assertEquals("done", it.state); assertTrue(it.warning) }; assertEquals(1, r.files.size) }
    }

    @Test fun theOldRecompCanBeKeptAsOne() {
        val r = Romm(old, old to 3)
        val (g, item) = pokopia(r)
        assertEquals("done", finish(extras.replace(g, item, keep = true)).state)
        assertEquals(listOf("""start {"filename":"$old","rom_id":1,"folder":"recomp"}""", "complete", """start {"filename":"${item.name}","rom_id":1,"folder":"","overwrite":true}""", "complete", "DELETE /api/roms/1/files/50", "rename"), r.did.toList())
        assertEquals(setOf("recomp/$old" to 3, item.name to 4), r.files.values.toSet())
        assertEquals(item.name, r.rom().gameAlone().fsName)
        // Kept already by a try that was cut short, it isn't sent again.
        val again = Romm("Pokopia", old to 3, "recomp/$old" to 3)
        val (g2, item2) = pokopia(again)
        assertTrue(Extras.keeps(g2.rom!!, Extras.replaces(g2, item2)!!))
        assertEquals("done", finish(extras.replace(g2, item2, keep = true)).state)
        assertEquals(1, again.did.count { it.startsWith("start") })
        assertEquals(setOf("recomp/$old" to 3, item.name to 4), again.files.values.toSet())
    }

    @Test fun theOldRecompCanStillBeKeptOnceTheNewOneIsThere() {
        val r = Romm(old, old to 3).also { it.deletes = false }
        val (g, item) = pokopia(r)
        assertEquals("failed", finish(extras.replace(g, item, keep = false)).state)
        r.deletes = true
        r.did.clear()
        val (again, same) = pokopia(r)
        val job = finish(extras.replace(again, same, keep = true))
        assertEquals("done", job.state)
        assertEquals(1, r.did.count { it.startsWith("start") })
        assertEquals(setOf("recomp/$old" to 3, item.name to 4), r.files.values.toSet())
    }

    @Test fun theOldRecompIsFoundAmongTheGamesExtras() {
        val r = Romm(old, old to 3)
        val (g, item) = pokopia(r)
        val moved = file("switch2/Recomps/$old", "OLD")
        val only = g.copy(path = null, where = Where.ROMM)
        val there = Extras.replaces(only, item)!!
        assertEquals(null, Extras.oldHere(only, there, listOf(item)))
        val items = listOf(item, ExtraItem(ExtraKind.RECOMP, old, null, LocalExtra(moved, ExtraKind.RECOMP)))
        assertEquals(moved, Extras.oldHere(only, there, items))
        assertEquals("done", finish(extras.replace(only, item, keep = true, items)).state)
        assertTrue("recomp/$old" to 3 in r.files.values)
    }

    @Test fun nothingIsReplacedIfTheOldRecompCantBeKept() {
        // Not the file RomM has.
        Romm(old, old to 5).let { r ->
            val (g, item) = pokopia(r)
            assertEquals(null, Extras.oldHere(g, Extras.replaces(g, item)!!, emptyList()))
            assertEquals("failed", finish(extras.replace(g, item, keep = true)).state)
            assertEquals(emptyList<String>(), r.did.toList())
        }
        // Uploaded, but not listed.
        Romm(old, old to 3).also { it.lists = false }.let { r ->
            val (g, item) = pokopia(r)
            assertEquals("failed", finish(extras.replace(g, item, keep = true)).state)
            assertEquals(1, r.did.count { it.startsWith("start") })
            assertEquals(listOf(old to 3), r.files.values.toList())
        }
    }

    @Test fun aReplacingCutShortCarriesOn() {
        val r = Romm(old, old to 3).also { it.deletes = false }
        val (g, item) = pokopia(r)
        assertTrue(finish(extras.replace(g, item, keep = false)).message!!.contains("the old file couldn't be deleted: RomM had a problem (error 500): disk trouble"))
        assertEquals(2, r.files.size)
        // The comparison may take the new one for the game: it can be finished from there as well.
        val taken = g.copy(path = item.local!!.file.path, size = 4, fileName = item.name, loose = listOf(g.path!!), rom = r.rom())
        assertEquals(item.name to old, Extras.unfinished(taken)!!.let { it.name to Extras.replaces(taken, it)?.fileName })
        // But not the other way round, from the old one's.
        assertEquals(null, Extras.unfinished(g.copy(rom = r.rom())))
        val oldItem = ExtraItem(ExtraKind.RECOMP, old, r.rom().files.single { it.fileName == old }, LocalExtra(File(g.path!!), ExtraKind.RECOMP, loose = true))
        assertEquals(null, Extras.replaces(taken, oldItem))
        r.deletes = true
        r.did.clear()
        val (again, same) = pokopia(r)
        assertEquals(old, Extras.replaces(again, same)?.fileName)
        assertEquals("done", finish(extras.replace(again, same, keep = false)).state)
        assertEquals(listOf("DELETE /api/roms/1/files/50", "rename"), r.did.toList())
        assertEquals(listOf(item.name), r.files.values.map { it.first })
    }

    @Test fun onlyARecompOnRommIsReplaced() {
        fun of(name: String, vararg files: Pair<String, Int>) = pokopia(Romm(name, *files)).let { (g, item) -> Extras.replaces(g, item)?.fileName }
        assertEquals(old, of("Pokopia", old to 3, "dlc/a.nsp" to 1, "recomp/b.nup" to 1))
        // A dump, a game of several files, or one RomM already keeps as a recomp of the game.
        assertEquals(null, of("Pokopia.nsp", "Pokopia.nsp" to 3))
        assertEquals(null, of("Pokopia", old to 3, "main.bin" to 1))
        assertEquals(null, of("Pokopia", old to 3, "data/main.bin" to 1))
        assertEquals(null, of("Pokopia", old to 3, "recomp/Pokopia [0400A3A01EE4C000][v3.0.0].nup" to 4))
    }

    /** A game whose file here, [name], isn't the one RomM has. */
    private fun hack(r: Romm, name: String, text: String = "DATA"): GameItem {
        answers = r::answer
        known = { r.rom() }
        return GameItem("r1", "Hack", "p9", "gba", Where.BOTH, 1, file("gba/$name", text).path, false, text.length.toLong(), name, r.rom(), pairedBy = "title", check = FileCheck(CheckState.DIFFERS))
    }

    @Test fun aGamesFileReplacesRommsOfTheSameName() {
        // Of the same size too: only the hashes tell. RomM takes one over a lone file only once that's in a folder.
        for (was in listOf(9, 4)) {
            val r = Romm("Hack.gba", "Hack.gba" to was)
            val g = hack(r, "Hack.gba")
            assertEquals("done", finish(extras.replaceOwn(g)).state)
            assertEquals(listOf("folder", """start {"filename":"Hack.gba","rom_id":1,"folder":"","overwrite":true}""", "complete"), r.did.toList())
            assertEquals(listOf("Hack.gba" to 4), r.files.values.toList())
            assertEquals("Hack.gba", r.rom().gameAlone().fsName)
        }
        // In a folder already, with an update: that stays. Its name's case is RomM's.
        val r = Romm("Hack", "Hack.gba" to 9, "update/u.gba" to 2)
        assertEquals("done", finish(extras.replaceOwn(hack(r, "hack.GBA"))).state)
        assertEquals(setOf("Hack.gba" to 4, "update/u.gba" to 2), r.files.values.toSet())
        assertFalse("folder" in r.did)
        assertTrue(File(root, "gba/hack.GBA").isFile)
    }

    @Test fun aGamesFileReplacesRommsOfAnotherName() {
        val r = Romm("Hack v1.zip", "Hack v1.zip" to 9)
        assertEquals("done", finish(extras.replaceOwn(hack(r, "Hack v2.gba"))).state)
        assertEquals(listOf("""start {"filename":"Hack v2.gba","rom_id":1,"folder":""}""", "complete", "DELETE /api/roms/1/files/50", "rename"), r.did.toList())
        assertEquals("Hack v2.gba", r.rom().gameAlone().fsName)
        assertEquals(emptySet<String>(), replacing)
        // A folder with a name of its own keeps it.
        val named = Romm("My hack", "Hack v1.gba" to 9, "update/u.gba" to 2)
        assertEquals("done", finish(extras.replaceOwn(hack(named, "Hack v2.gba"))).state)
        assertEquals("My hack", named.name)
    }

    @Test fun rommsFileStaysIfItCantBeReplaced() {
        // Another file by now.
        Romm("Hack.gba", "Hack.gba" to 9).let { r ->
            val g = hack(r, "Hack.gba")
            r.files[50] = "Hack.gba" to 5
            assertEquals("failed", finish(extras.replaceOwn(g)).state)
            assertEquals(emptyList<String>(), r.did.toList())
        }
        // Changed here since it was compared.
        Romm("Hack.gba", "Hack.gba" to 9).let { r ->
            val g = hack(r, "Hack.gba")
            File(g.path!!).writeText("longer")
            assertEquals("failed", finish(extras.replaceOwn(g)).state)
            assertEquals(emptyList<String>(), r.did.toList())
        }
        // Not allowed to delete: nothing is sent.
        Romm("Hack v1.gba", "Hack v1.gba" to 9).also { it.may = false }.let { r ->
            assertEquals("failed", finish(extras.replaceOwn(hack(r, "Hack v2.gba"))).state)
            assertEquals(emptyList<String>(), r.did.toList())
        }
        // An update there has its name.
        Romm("Hack", "Hack.gba" to 9, "Hack (Update).gba" to 2).let { r ->
            assertEquals("failed", finish(extras.replaceOwn(hack(r, "Hack (Update).gba"))).state)
            assertEquals(emptyList<String>(), r.did.toList())
        }
        // Uploaded, but not listed; and cancelled as RomM puts it together.
        Romm("Hack v1.gba", "Hack v1.gba" to 9).also { it.lists = false }.let { r ->
            assertEquals("failed", finish(extras.replaceOwn(hack(r, "Hack v2.gba"))).state)
            assertEquals(listOf("Hack v1.gba" to 9), r.files.values.toList())
        }
        Romm("Hack v1.gba", "Hack v1.gba" to 9).let { r ->
            r.meanwhile = { jobs.cancel(jobs.list.value.single { it.state == "running" }.id) }
            assertEquals("cancelled", finish(extras.replaceOwn(hack(r, "Hack v2.gba"))).state)
            assertTrue("Hack v1.gba" to 9 in r.files.values)
        }
    }

    @Test fun replacingAGamesFileCutShortCarriesOn() {
        val r = Romm("Hack v1.gba", "Hack v1.gba" to 9).also { it.deletes = false }
        assertTrue(finish(extras.replaceOwn(hack(r, "Hack v2.gba"))).message!!.contains("Try Replace again"))
        assertEquals(2, r.files.size)
        r.deletes = true
        r.did.clear()
        // With both there, a comparison can't tell any more.
        val again = hack(r, "Hack v2.gba").copy(check = FileCheck(CheckState.UNKNOWN))
        assertEquals("Hack v1.gba", extras.replaceable(again)?.fileName)
        assertEquals("done", finish(extras.replaceOwn(again)).state)
        assertEquals(listOf("DELETE /api/roms/1/files/50", "rename"), r.did.toList())
        assertEquals(listOf("Hack v2.gba" to 4), r.files.values.toList())
    }

    @Test fun onlyASingleFileThatDiffersIsReplaced() {
        fun of(r: Romm, change: (GameItem) -> GameItem = { it }) = extras.replaceable(change(hack(r, "Hack.gba")))?.fileName
        val one = Romm("Hack.gba", "Hack.gba" to 9)
        assertEquals("Hack.gba", of(one))
        // Also with the warning hidden.
        assertEquals("Hack.gba", of(one) { it.copy(accepted = true) })
        assertEquals(null, of(one) { it.copy(check = FileCheck(CheckState.SAME)) })
        assertEquals(null, of(one) { it.copy(check = null) })
        assertEquals(null, of(one) { it.copy(isDir = true) })
        assertEquals(null, of(one) { it.copy(path = null) })
        assertEquals(null, of(one) { it.copy(pkg = "a.b") })
        // Two discs on RomM, one of them here.
        assertEquals(null, of(Romm("Hack", "Hack.gba" to 4, "Hack 2.gba" to 9)) { it.copy(check = FileCheck(CheckState.UNKNOWN)) })
    }

    @Test fun nothingGoesToAnotherRommsGame() {
        file("switch/Updates/Up [0100152000022800].nsp")
        val item = extras.of(kart, all).items.single()
        known = { null }
        assertEquals("cancelled", finish(extras.upload(kart, item)).state)
        known = { RommRom(1, 3, "Other", name = "Other") }
        assertEquals("cancelled", finish(extras.upload(kart, item)).state)
        assertEquals(0, asked.size)
    }

    @Test fun badNamesFromRommStayInsideAndUnpackedModsGoUnderTheirGame() {
        val item = ExtraItem(ExtraKind.UPDATE, "p.bin", RommRomFile(60, "p.bin", size = 4), null)
        for (name in listOf("../../x.nsp", "...nsp")) assertTrue(runCatching { extras.target(game(5, name).copy(folder = "ps3"), item) }.isFailure)
        assertTrue(runCatching { extras.target(kart.copy(folder = ""), item) }.isFailure)
        val mod = ExtraItem(ExtraKind.MOD, "romfs/a.bin", RommRomFile(61, "a.bin", size = 4), null)
        assertEquals(File(root, "switch/Mods/0100152000022000/romfs/a.bin"), extras.target(kart, mod).second)
        File(root, "switch/Mods/Mario Kart 8 Deluxe").mkdirs()
        assertEquals(File(root, "switch/Mods/Mario Kart 8 Deluxe/romfs/a.bin"), extras.target(kart, mod).second)
        assertEquals(File(root, "switch/Mods/a.zip"), extras.target(kart, mod.copy(path = "a.zip")).second)
        // Two of a title, one with another id: still not clear whose.
        assertEquals(emptySet<String>(), whose("DLC/Mario Kart 8 Deluxe [0100999999999800].nsp", listOf(kart, game(8, "Mario Kart 8 Deluxe (JP).nsp"))))
    }
}
