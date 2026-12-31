package app.rommsync.data

import app.rommsync.jobs.Jobs
import app.rommsync.jobs.said
import app.rommsync.roms.RomFiles
import app.rommsync.roms.Titles
import app.rommsync.romm.PlatformFolder
import app.rommsync.romm.RemoteReport
import app.rommsync.romm.ByteSteps
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommJobs
import app.rommsync.romm.RommPlatforms
import app.rommsync.romm.RommRom
import app.rommsync.romm.RommRomFile
import app.rommsync.ui.AppJobs
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** What goes with a game rather than being one. */
enum class ExtraKind(
    /** The subfolder of a game's folder RomM keeps them in. */
    val folder: String,
    val label: String,
    /** What one of them is. */
    val one: String,
    /** What a platform's folder for all its games' may be called here. All are names the comparison skips. */
    private val shared: List<String>,
) {
    UPDATE("update", "Updates", "Update", listOf("updates", "update", "tu")),
    DLC("dlc", "DLC", "DLC", listOf("dlc")),
    MOD("mod", "Mods", "Mod", listOf("mods")),
    PATCH("patch", "Patches", "Patch", listOf("patches")),
    /** The game rebuilt for an app that runs it without an emulator (Peanuts' `.nup`), its update and DLC built in. */
    RECOMP("recomp", "Recomps", "Recomp", listOf("recomps", "recomp"));

    companion object {
        /** The kind a platform's folder [name] is for, whatever the game. */
        fun shared(name: String): ExtraKind? = entries.firstOrNull { name.lowercase() in it.shared }
        /** The kind a game's subfolder [name] is for, as RomM tells: also in the plural. */
        fun inGame(name: String): ExtraKind? = name.lowercase().let { n -> entries.firstOrNull { n == it.folder || n == it.folder + "s" || n == it.folder + "es" } }
    }
}

/** A file in one of a platform's folders for updates, DLC, mods or patches. */
data class LocalExtra(
    val file: File,
    val kind: ExtraKind,
    /** The folders it's in below the kind's, outermost first. */
    val within: List<String> = emptyList(),
    /** The game's folder it's in, if it's in one. */
    val owner: String? = null,
    /** Whether it lies among the platform's games, in no folder for its kind. */
    val loose: Boolean = false,
)

/** An extra as a game's page shows it: on RomM ([remote]), on the device ([local]), or both. */
data class ExtraItem(
    val kind: ExtraKind,
    /** Its name; for a mod with the folders it's in, which matter to it. */
    val path: String,
    val remote: RommRomFile?,
    val local: LocalExtra?,
    /** Whether it's this game's only because the user said so. */
    val chosen: Boolean = false,
) {
    /** Tells it from the game's others, of which some may have the same name. */
    val key: String get() = remote?.let { "r${it.id}" } ?: "d${local?.file?.path}"
    val name: String get() = path.substringAfterLast('/')
    /** As of when it was listed: lists show it, and are drawn too often to look at storage each time. */
    val size: Long = local?.file?.length() ?: remote?.size ?: 0
    /** On RomM and not here. */
    val downloadable: Boolean get() = local == null && remote?.missing == false
    /** On both, but not the same file. */
    val differs: Boolean = local != null && remote != null && size != remote.size
}

/** One of the files a game itself is made of, by its [path] in the game's folder. */
data class OwnFile(val path: String, val size: Long, val here: Boolean, val there: Boolean, val differs: Boolean = false)

/**
 * A game's [items], and the platform's files here that no game could be found for. [own] are the files of
 * the game itself where it's a folder of several, here or on RomM; [others] the manuals, cheats and such
 * RomM keeps with it, by the folder they're in.
 */
data class GameExtras(val items: List<ExtraItem>, val unmatched: List<LocalExtra>, val own: List<OwnFile> = emptyList(), val others: List<Pair<String, RommRomFile>> = emptyList())

/**
 * Games' updates, DLC, mods, patches and recomps. RomM keeps them in subfolders of the game's; here they may be
 * in folders for the whole platform, as emulators like them, or in the game's own. Which game a file in
 * a shared folder, or loose among the games, belongs to is told by the title id in its name, else its title, else by the user.
 * Nothing here is moved or written over.
 */
class Extras(
    private val jobs: Jobs,
    private val generation: () -> Int,
    private val client: (Int) -> RommClient,
    private val roots: () -> List<File>,
    /** The Library Root a platform folder is in, or would go in. */
    private val rootFor: (String) -> File,
    /** Files the user said the game of, by path: that game's file name. */
    private val owners: () -> Map<String, String>,
    private val setOwner: (String, String?) -> Unit,
    /** Takes in a ROM as RomM has it now. */
    private val updated: (RommRom, Int) -> Unit,
    /** The ROM of an id as last heard from the RomM connected to. */
    private val known: (Int) -> RommRom?,
    /** Compares with RomM again, as when a recomp came or went (that may be all there is of its game here), or a file among the games. */
    private val compare: () -> Unit = {},
    /** The games' own files being replaced by one of another name ([mark]), kept so that one cut short can be finished. */
    private val replacing: () -> Set<String> = { emptySet() },
    private val setReplacing: (Set<String>) -> Unit = {},
    private val joinPollMs: Long = 10_000L,
    private val joinWaitMs: Long = 20 * 60_000L,
) {
    /** The Job last started for each, by the connection, ROM and [ExtraItem.key]. */
    private val transfers = ConcurrentHashMap<Triple<Int, Int, String>, Long>()

    fun jobOf(romId: Int?, item: ExtraItem): Long? = transfers[Triple(generation(), romId ?: NONE, item.key)]

    /** The Job already at work on the item of [key], as when its button is pressed twice. */
    private fun going(gen: Int, romId: Int, key: String): Long? =
        transfers[Triple(gen, romId, key)]?.takeIf { id -> jobs.list.value.any { it.id == id && it.state in setOf("waiting", "running") } }

    /** Whether [game] is from the RomM connected to now, not one from just before: ids mean other games there. */
    private fun current(game: GameItem): Boolean = known(game.romId!!).let { it != null && it.platformId == game.rom?.platformId && it.name == game.rom?.name }

    /** [game]'s extras, [games] being all of its platform's. Blocks. */
    fun of(game: GameItem, games: List<GameItem>): GameExtras {
        val here = if (!RommPlatforms.validFolder(game.folder)) emptyList() else roots().flatMap { scan(File(it, game.folder)) }
        val said = owners()
        val found = match(here, games, said)
        // The comparison told whose those among the games are.
        val loose = game.loose.map(::File).filter { it.isFile }.mapNotNull(::looseExtra)
        val mine = (here.filter { game.key in found.getValue(it) } + loose).let { m -> m + besideHere(game).filter { b -> m.none { it.file == b.file } } }
        val items = pair(game, mine, said)
        return GameExtras(items, here.filter { found.getValue(it).isEmpty() }, own(game, items), others(game))
    }

    /**
     * Whether a download of [item] goes into a folder for all the platform's games, and not the game's
     * own. Reads storage.
     */
    fun shared(game: GameItem, item: ExtraItem): Boolean = sharedDir(File(root(game), game.folder), game, item) != null

    private fun root(game: GameItem): File = game.path?.let { p -> roots().firstOrNull { File(p).startsWith(File(it, game.folder)) } } ?: rootFor(game.folder)

    private fun sharedDir(platform: File, game: GameItem, item: ExtraItem): File? =
        platform.listFiles().orEmpty().filter { it.isDirectory && ExtraKind.shared(it.name) == item.kind }.minByOrNull { it.name }
            ?: File(platform, item.kind.label).takeIf { game.folder.lowercase() in SHARING }

    /** Says that [extra] is [game]'s, or with null leaves it to be worked out again. */
    fun choose(extra: LocalExtra, game: GameItem?) {
        setOwner(extra.file.path, game?.fileName)
        if (extra.kind == ExtraKind.RECOMP || extra.loose) compare()
    }

    /**
     * The files [report] has as games only here that are another game's update, DLC or recomp, told by their
     * names: by path, the key of that game. One of no game, or of several, stays as it is: a
     * recomp may be all there is of its game.
     */
    fun loose(report: RemoteReport, rom: (Int) -> RommRom?): Map<String, String> {
        val said = owners()
        val out = HashMap<String, String>()
        for (games in Library.of(report, rom = rom).games.groupBy { it.folder }.values) {
            val found = games.filter { it.romId == null && it.path != null && !it.isDir }.mapNotNull { looseExtra(File(it.path!!)) }
            if (found.isEmpty()) continue
            val (recomps, rest) = found.partition { it.kind == ExtraKind.RECOMP }
            val paths = found.map { it.file.path }.toSet()
            fun place(extras: List<LocalExtra>, among: List<GameItem>) {
                val byKey = among.associateBy { it.key }
                for ((e, keys) in match(extras, among, said)) {
                    val whose = keys.mapNotNull(byKey::get)
                    (whose.singleOrNull() ?: whose.singleOrNull { it.path != null })?.let { out[e.file.path] = it.key }
                }
            }
            val own = games.filter { it.path !in paths }
            place(recomps, own)
            // A recomp's name may tell the id of its game, and one that's a game by itself can have DLC.
            val left = recomps.map { it.file.path }.filter { it !in out }.toSet()
            place(rest, own.map { g -> g.copy(loose = recomps.map { it.file.path }.filter { out[it] == g.key }) } + games.filter { it.path in left })
        }
        return out
    }

    /**
     * The recomps here of the games [report] has only on RomM, by ROM id; [rom] looks one up. Not of a
     * game that's here under another of RomM's entries: the recomp goes with that one. Of several entries
     * it could be of, it's the one RomM keeps it with, else none: its save would go to any. Reads storage.
     */
    fun recomps(report: RemoteReport, rom: (Int) -> RommRom?): Map<Int, String> {
        val said = owners()
        val out = HashMap<Int, String>()
        for ((folder, games) in Library.of(report, rom = rom).games.groupBy { it.folder }) {
            for (g in games) if (g.path == null && g.romId != null) g.loose.firstOrNull { looseExtra(File(it))?.kind == ExtraKind.RECOMP }?.let { out[g.romId] = it }
            if (!RommPlatforms.validFolder(folder) || games.none { it.path == null }) continue
            val here = roots().flatMap { scan(File(it, folder), ExtraKind.RECOMP) }
            if (here.isEmpty()) continue
            val byKey = games.associateBy { it.key }
            for ((e, keys) in match(here, games, said)) {
                val whose = keys.mapNotNull(byKey::get)
                if (whose.any { it.path != null }) continue
                val one = whose.singleOrNull() ?: whose.singleOrNull { g -> g.rom?.extras().orEmpty().any { (kind, _, f) -> kind == ExtraKind.RECOMP && f.fileName.equals(e.file.name, true) && f.size == e.file.length() } }
                one?.romId?.let { out.putIfAbsent(it, e.file.path) }
            }
        }
        return out
    }

    /**
     * The recomps here of all of [games], by ROM id, also of those here with their own file: a recomp's app plays
     * from it all the same. Of several entries one could be of, it's the only one that's here. Reads storage.
     */
    fun recompsOf(games: List<GameItem>): Map<Int, List<String>> {
        val said = owners()
        val out = HashMap<Int, MutableList<String>>()
        for ((folder, all) in games.groupBy { it.folder }) {
            if (!RommPlatforms.validFolder(folder)) continue
            val here = roots().flatMap { scan(File(it, folder), ExtraKind.RECOMP) }
            if (here.isEmpty()) continue
            val byKey = all.associateBy { it.key }
            for ((e, keys) in match(here, all, said)) {
                val whose = keys.mapNotNull(byKey::get)
                val one = whose.singleOrNull() ?: whose.singleOrNull { it.hasFile }
                one?.romId?.let { out.getOrPut(it) { mutableListOf() } += e.file.path }
            }
        }
        return out
    }

    /**
     * Where a download of [item] for [game] goes: with the platform's others of its kind if they've a
     * folder, or its emulators look for one, else into the game's own.
     */
    fun target(game: GameItem, item: ExtraItem): Pair<File, File> {
        val root = root(game)
        if (!RommPlatforms.validFolder(game.folder)) throw IOException("pick a folder for this platform first")
        val platform = File(root, game.folder)
        val named = stem(game.fileName)
        if (!RommPlatforms.validName(named)) throw IOException("the game's name on RomM isn't valid on this device")
        val dir = sharedDir(platform, game, item) ?: run {
            val own = if (game.isDir && game.path != null) File(game.path) else File(platform, named)
            own.listFiles().orEmpty().firstOrNull { it.isDirectory && ExtraKind.inGame(it.name) == item.kind } ?: File(own, item.kind.folder)
        }
        // An unpacked mod's folders are the same for every game: in one for this game, then. So is a recomp, for its app to build beside.
        if ((item.kind == ExtraKind.RECOMP || (item.kind == ExtraKind.MOD && '/' in item.path)) && dir.parentFile == platform) {
            val names = Names(game)
            val mine = dir.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith(".") && !built(it.name) && names.has(it.name) }.minByOrNull { it.name }
            return root to File(mine ?: File(dir, names.ids.firstOrNull { it.length == 16 } ?: named), item.path)
        }
        return root to File(dir, item.path)
    }

    /** Downloads [item], which RomM has, for [game]. As a Job. */
    fun download(game: GameItem, item: ExtraItem, games: List<GameItem>): Long {
        val gen = generation()
        going(gen, game.romId!!, item.key)?.let { return it }
        val current = current(game)
        val f = item.remote!!
        return jobs.run(AppJobs.PULL_EXTRA, subject = item.name) {
            each(listOf(item), "pulled", { it.name }, { f.size }) { _, label, at, total ->
                if (!current) throw CancellationException(RommJobs.CONNECTION_CHANGED)
                val api = client(gen)
                if (item.path.split('/').any { !RommPlatforms.validName(it) }) throw IOException("its name on RomM isn't valid on this device")
                val (root, dest) = target(game, item)
                val bytes = ByteSteps(this, label)
                deliver(root, "extra-${f.id}", dest, f.size, still = { client(gen) }) { got, mark ->
                    api.download(game.romId!!, f.fileName, f.id, got, f.size, mark, ::isCancelled, { s -> step(if (s == null) label else "$label: $s") }) { progress(at + it, total); bytes.at(it, f.size) }
                }
                // Its name may not say whose it is, which only RomM's folder did.
                claim(game, games, root, dest)
                if (item.kind == ExtraKind.RECOMP) compare()
            }
        }.also { transfers[Triple(gen, game.romId!!, item.key)] = it }
    }

    /** Where [game]'s [kind] of the name [name] is put here: the Library Root, and the file. */
    fun placeFor(game: GameItem, kind: ExtraKind, name: String): Pair<File, File> = target(game, ExtraItem(kind, name, null, null))

    /**
     * Takes in [dest], just put where [placeFor] says, as [game]'s, of [games] on its platform, and uploads it if RomM has
     * the game but not this. Gives that Job, if there's one. Reads storage.
     */
    fun added(game: GameItem, games: List<GameItem>, kind: ExtraKind, dest: File): Long? {
        claim(game, games, root(game), dest)
        if (kind == ExtraKind.RECOMP) compare()
        if (game.romId == null) return null
        val item = of(game, games).items.firstOrNull { it.local?.file == dest } ?: ExtraItem(kind, dest.name, null, LocalExtra(dest, kind))
        return if (item.remote == null) upload(game, item) else null
    }

    /** Remembers that [dest] is [game]'s, where its name and folder may not say so. */
    private fun claim(game: GameItem, games: List<GameItem>, root: File, dest: File) {
        scan(File(root, game.folder)).firstOrNull { it.file == dest }?.let { got ->
            if (match(listOf(got), games, emptyMap()).getValue(got) != setOf(game.key)) setOwner(dest.path, game.fileName)
        }
    }

    /** Uploads [item], which is here, into [game]'s folder on RomM. As a Job. */
    fun upload(game: GameItem, item: ExtraItem): Long {
        val gen = generation()
        val romId = game.romId!!
        going(gen, romId, item.key)?.let { return it }
        val current = current(game)
        val f = item.local!!.file
        return jobs.run(AppJobs.PUSH_EXTRA, subject = item.name) {
            each(listOf(item), "pushed", { it.name }, { f.length() }) { _, label, at, total ->
                if (!current) throw CancellationException(RommJobs.CONNECTION_CHANGED)
                if (!f.isFile) throw IOException("it isn't there any more")
                // Asked now: the comparison may be old, and the platform is this RomM's.
                val rom = client(gen).rom(romId)
                val folder = listOf(item.kind.folder, item.path.substringBeforeLast('/', "")).filter { it.isNotEmpty() }.joinToString("/")
                val now = send(gen, rom, f, folder, label, at, total) { r -> r.extras().any { it.first == item.kind && it.second.equals(item.path, true) } }
                updated(now, gen)
            }
        }.also { transfers[Triple(gen, romId, item.key)] = it }
    }

    /**
     * Uploads [f] into [folder] of [rom]'s own on RomM, and gives the ROM as RomM has it then. Where RomM
     * takes long to put the file together, that's once [there] says it lists it.
     */
    private fun Jobs.Progress.send(gen: Int, rom: RommRom, f: File, folder: String, label: String, at: Long, total: Long, overwrite: Boolean = false, name: String = f.name, there: (RommRom) -> Boolean): RommRom {
        val bytes = ByteSteps(this, label)
        val size = f.length()
        val whole = client(gen).upload(rom.platformId, f, name, rom.id, folder, ::isCancelled, { s -> step("$label: $s") }, overwrite) { progress(at + it, total); bytes.at(it, size) }
        if (whole) return client(gen).rom(rom.id)
        if (isCancelled()) throw CancellationException("Cancelled")
        // RomM's web server gave up waiting, but RomM is still putting it together. Busy with the file, it may not answer.
        fun tryAsk(fallback: RommRom) = runCatching { client(gen).rom(rom.id) }.getOrElse { if (it is CancellationException) throw it else fallback }
        var now = tryAsk(rom)
        val until = System.currentTimeMillis() + joinWaitMs
        while (!there(now)) {
            if (System.currentTimeMillis() > until) throw IOException("RomM was still assembling it after ${joinWaitMs / 60_000} minutes. Compare again later")
            step("$label: RomM is assembling the file")
            val next = System.currentTimeMillis() + joinPollMs
            while (System.currentTimeMillis() < next) { if (isCancelled()) throw CancellationException("Cancelled"); Thread.sleep(minOf(500L, joinPollMs)) }
            now = tryAsk(now)
        }
        return now
    }

    /**
     * Puts the recomp [item], which is here, in the place of the one RomM has as [game] itself ([replaces]):
     * uploads it beside that one, and only once RomM has all of it deletes the old one and names the
     * game's folder after the new. The ROM stays the same one, with its saves, notes and match. To [keep] the
     * old one as a recomp of the game, the copy of it here is uploaded as that first: RomM can't move a file.
     * That copy may be one of [items], the game's extras. Cut short after an upload, it carries on from there
     * when done again. As a Job.
     */
    fun replace(game: GameItem, item: ExtraItem, keep: Boolean, items: List<ExtraItem> = emptyList()): Long {
        val gen = generation()
        val romId = game.romId!!
        going(gen, romId, item.key)?.let { return it }
        val current = current(game)
        val f = item.local!!.file
        val shown = replaces(game, item)
        val copy = shown?.takeIf { keep }?.let { oldHere(game, it, items) }
        return jobs.run(AppJobs.PUSH_EXTRA, subject = item.name) {
            var note: String? = null
            each(listOf(item), "pushed", { it.name }, { f.length() }) { _, label, _, _ ->
                if (!current) throw CancellationException(RommJobs.CONNECTION_CHANGED)
                if (!f.isFile) throw IOException("it isn't there any more")
                val size = f.length()
                val written = f.lastModified()
                if (size == 0L) throw IOException("the file is empty")
                fun RommRom.top(name: String, size: Long) = files.firstOrNull { it.fileName == name && it.size == size && !it.missing && '/' !in relPath(it) }
                // Asked now: the comparison may be old, and what's deleted there is gone.
                var rom = client(gen).rom(romId)
                val old = replaced(rom, f.name)?.takeIf { it.fileName == shown?.fileName && it.size == shown.size } ?: throw IOException("the game changed on RomM. Compare again")
                // Before gigabytes are sent for nothing.
                if (!client(gen).mayDeleteFiles()) throw IOException("your RomM account can't delete files")
                // What's there from an earlier try isn't sent again.
                val more = if (keep && !keeps(rom, old)) old.size else 0
                val total = more + if (rom.top(f.name, size) == null) size else 0
                if (more > 0) {
                    if (copy == null || !copy.isFile || copy.length() != old.size) throw IOException("the old file isn't on this device any more")
                    step("Uploading ${copy.name}")
                    rom = send(gen, rom, copy, ExtraKind.RECOMP.folder, "Uploading ${copy.name}", 0, total) { keeps(it, old) }
                    updated(rom, gen)
                    if (!keeps(rom, old)) throw IOException("RomM doesn't list the old file as a recomp. Nothing was replaced")
                    step(label)
                }
                // Over one of its name: that's what an earlier try left.
                val now = if (rom.top(f.name, size) != null) rom else send(gen, rom, f, "", label, more, total, overwrite = true) { it.top(f.name, size) != null }
                if (now.top(f.name, size) == null) throw IOException("RomM doesn't list it. The old file was kept")
                // Still being written, only part of it was sent. And a cancel leaves RomM the old one.
                if (f.length() != size || f.lastModified() != written) { compare(); throw IOException("it changed during the upload. The old file was kept") }
                if (isCancelled()) { compare(); throw CancellationException("Cancelled") }
                if (keep && !keeps(now, old)) { compare(); throw IOException("RomM doesn't list the old file as a recomp, so it wasn't deleted") }
                try {
                    // Looked up again: RomM may have moved it into a folder for the upload.
                    now.top(old.fileName, old.size)?.let { client(gen).deleteFile(romId, it.id) }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    compare()
                    throw IOException("uploaded, but the old file couldn't be deleted: ${e.said()}. Try Replace again", e)
                }
                // Else a game alone in its folder isn't known by its file's name, and RomM shows the old version's.
                val named = f.name.dropLast(4)
                if (now.fsName != named) try { client(gen).renameRom(romId, named) } catch (e: CancellationException) { throw e } catch (e: Exception) { note = "RomM couldn't rename the game's folder: ${e.said()}" }
                // It's done by now, whether or not RomM still answers: the comparison asks again.
                runCatching { updated(client(gen).rom(romId), gen) }
                compare()
            } ?: note?.also { warn() }
        }.also { transfers[Triple(gen, romId, item.key)] = it }
    }

    /**
     * RomM's file of [game] that its file here can take the place of: they surely differ, and each is a single
     * file. Also after a replacing cut short, when RomM has both. Null if there's none.
     */
    fun replaceable(game: GameItem): RommRomFile? {
        val rom = game.rom ?: return null
        val name = game.path?.takeIf { !game.isDir && game.pkg == null }?.let { File(it).name } ?: return null
        half(rom, name, game.size)?.let { return it }
        return if (game.differs) single(rom) else null
    }

    /** The old file of [rom], where RomM has the new one, [name], beside it already. Only a replacing begun here says so: they may be two discs. */
    private fun half(rom: RommRom, name: String, size: Long): RommRomFile? {
        val top = rom.files.filter { !it.missing && '/' !in rom.relPath(it) }
        if (top.none { it.fileName == name && it.size == size }) return null
        val begun = replacing()
        return top.firstOrNull { it.fileName != name && mark(rom.id, it, name, size) in begun }
    }

    /** The Job last started to replace RomM's file of [game] with its own here. */
    fun ownJob(game: GameItem): Long? = transfers[Triple(generation(), game.romId ?: NONE, OWN)]

    /**
     * Puts [game]'s file here in the place of the one RomM has ([replaceable]). The ROM stays the same one, with
     * its saves, notes, screenshots and match. RomM puts one of the same name in the old one's place only once it has
     * all of it; for that a lone file has to be in a folder first. One of another name goes beside the old one,
     * which is deleted after. As a Job.
     */
    fun replaceOwn(game: GameItem): Long {
        val gen = generation()
        val romId = game.romId!!
        going(gen, romId, OWN)?.let { return it }
        val current = current(game)
        val f = File(game.path!!)
        val shown = replaceable(game)
        return jobs.run(AppJobs.PUSH_EXTRA, subject = game.title) {
            var note: String? = null
            each(listOf(f), "pushed", { it.name }, { it.length() }) { _, label, _, total ->
                if (!current) throw CancellationException(RommJobs.CONNECTION_CHANGED)
                if (!f.isFile) throw IOException("it isn't there any more")
                val size = f.length()
                val written = f.lastModified()
                if (size == 0L) throw IOException("the file is empty")
                if (size != game.size) throw IOException("it changed. Compare again")
                fun RommRom.top(name: String, size: Long) = files.firstOrNull { it.fileName == name && it.size == size && !it.missing && '/' !in relPath(it) }
                // Asked now: the comparison may be old, and what's replaced there is gone.
                var rom = client(gen).rom(romId)
                val half = half(rom, f.name, size)
                val old = (half ?: single(rom))?.takeIf { it.fileName == shown?.fileName && it.size == shown.size && it.crc == shown.crc && it.sha1 == shown.sha1 } ?: throw IOException("the game changed on RomM. Compare again")
                // A disk that takes no account of case has one file for both.
                val same = old.fileName.equals(f.name, true)
                val name = if (same) old.fileName else f.name
                try {
                    if (same) {
                        if (!rom.isFolder) rom = client(gen).toFolder(romId).also { updated(it, gen) }
                        // Of the same size, only its hashes tell the new one.
                        fun RommRom.new() = top(name, size)?.let { old.size != size || it.crc != old.crc || it.sha1 != old.sha1 } == true
                        val now = send(gen, rom, f, "", label, 0, total, overwrite = true, name = name) { it.new() }
                        if (!now.new()) throw IOException("RomM doesn't list the new file. Compare again")
                        if (f.length() != size || f.lastModified() != written) throw IOException("it changed during the upload. Replace it again")
                    } else {
                        // Before gigabytes are sent for nothing.
                        if (!client(gen).mayDeleteFiles()) throw IOException("your RomM account can't delete files")
                        if (half == null) {
                            if (rom.files.any { it.id != old.id && '/' !in rom.relPath(it) && it.fileName.equals(name, true) }) throw IOException("the game has another file with this name on RomM")
                            setReplacing(replacing().filterNot { it.startsWith("$romId\n") }.toSet() + mark(romId, old, name, size))
                            rom = send(gen, rom, f, "", label, 0, total) { it.top(name, size) != null }
                        }
                        if (rom.top(name, size) == null) throw IOException("RomM doesn't list it. The old file was kept")
                        // Still being written, only part of it was sent. And a cancel leaves RomM the old one.
                        if (f.length() != size || f.lastModified() != written) throw IOException("it changed during the upload. The old file was kept")
                        if (isCancelled()) throw CancellationException("Cancelled")
                        // Looked up again: RomM may have moved it into a folder for the upload.
                        try { rom.top(old.fileName, old.size)?.let { client(gen).deleteFile(romId, it.id) } } catch (e: CancellationException) { throw e } catch (e: Exception) {
                            throw IOException("uploaded, but the old file couldn't be deleted: ${e.said()}. Try Replace again", e)
                        }
                        setReplacing(replacing() - mark(romId, old, name, size))
                        // A folder named for the old file goes by the new one's name, or the game in it isn't known. One of another name stays.
                        if (rom.fsName == stem(old.fileName)) try { client(gen).renameRom(romId, stem(name)) } catch (e: CancellationException) { throw e } catch (e: Exception) { note = "RomM couldn't rename the game's folder: ${e.said()}" }
                    }
                } finally {
                    // Whatever came of it, RomM may have the game otherwise than before.
                    runCatching { updated(client(gen).rom(romId), gen) }
                    compare()
                }
            } ?: note?.also { warn() }
        }.also { transfers[Triple(gen, romId, OWN)] = it }
    }

    /**
     * Deletes [item]'s file here. If RomM is to have it too, it's asked first whether it still does. As a
     * Job. Folders that leaves empty go as well, but not the one for all of its kind.
     */
    fun deleteHere(game: GameItem, item: ExtraItem): Long {
        val gen = generation()
        going(gen, game.romId ?: NONE, item.key)?.let { return it }
        val e = item.local!!
        val size = e.file.length()
        val there = item.remote?.takeIf { !it.missing }
        val current = there == null || current(game)
        return jobs.run(AppJobs.DELETE, subject = item.name) {
            if (!current) throw CancellationException(RommJobs.CONNECTION_CHANGED)
            val f = e.file
            if (!RommPlatforms.validFolder(game.folder) || roots().none { f.canonicalPath.startsWith(File(it, game.folder).canonicalPath + File.separator) }) throw IOException("${f.path} isn't in a platform folder")
            if (!f.isFile) throw IOException("it isn't there any more")
            if (f.length() != size) throw IOException("not deleted: it changed")
            if (there != null && client(gen).rom(game.romId!!).files.none { it.id == there.id && !it.missing && it.size == there.size }) throw IOException("not deleted: it's no longer on RomM")
            if (!f.delete()) throw IOException("${f.path} can't be deleted")
            setOwner(f.path, null)
            var dir = f.parentFile
            // Only goes if it's empty.
            for (i in e.within) { if (dir?.delete() != true) break; dir = dir.parentFile }
            if (e.kind == ExtraKind.RECOMP || e.loose) compare()
            null
        }.also { transfers[Triple(gen, game.romId ?: NONE, item.key)] = it }
    }

    /** Deletes [f], one of [game]'s files on RomM but not the game itself, for everyone who uses that RomM. As a Job. */
    fun deleteThere(game: GameItem, f: RommRomFile): Long {
        val gen = generation()
        val romId = game.romId!!
        going(gen, romId, "r${f.id}")?.let { return it }
        val current = current(game)
        return jobs.run(AppJobs.DELETE_THERE, subject = f.fileName) {
            if (!current) throw CancellationException(RommJobs.CONNECTION_CHANGED)
            val api = client(gen)
            // Asked now: the comparison may be old, and what's deleted there is gone.
            val rom = api.rom(romId)
            val now = rom.files.firstOrNull { it.id == f.id }
            if (now != null) {
                if (now.fullPath != f.fullPath || now.size != f.size) throw IOException("not deleted: it changed on RomM")
                if (!apart(rom, now)) throw IOException("not deleted: it may be part of the game")
                api.deleteFile(romId, f.id)
            }
            updated(client(gen).rom(romId), gen)
            null
        }.also { transfers[Triple(gen, romId, "r${f.id}")] = it }
    }

    /** The Job last started for RomM's file [f]. */
    fun jobOf(romId: Int, f: RommRomFile): Long? = transfers[Triple(generation(), romId, "r${f.id}")]

    companion object {
        /** In place of a ROM's id, for a game RomM doesn't have. */
        private const val NONE = -1
        /** In place of an [ExtraItem.key], for the game's own file. */
        private const val OWN = "own"

        /** The file RomM has as the game [rom], where that's a single one. */
        private fun single(rom: RommRom): RommRomFile? = rom.gameAlone().takeIf { !it.isFolder }?.files?.singleOrNull()?.takeIf { !it.missing }

        /** Tells the replacing of RomM's file [old] of ROM [romId] by [name] of [size] bytes from any other. */
        private fun mark(romId: Int, old: RommRomFile, name: String, size: Long) = listOf(romId, old.fileName, old.size, name, size).joinToString("\n")
        /**
         * Platforms whose emulators read updates and DLC from a folder for all games (Eden, Kenji-NX,
         * Xendroid+), and may not look in a game's own.
         */
        private val SHARING = setOf("switch", "switch2", "xbox360")
        /** Title ids of 16 digits, as Nintendo's are, standing by themselves in a name. */
        private val TITLE_ID = Regex("(?<![0-9A-Za-z])[0-9A-Fa-f]{16}(?![0-9A-Za-z])")
        /** Sony's serials, as in "BLUS30443", "PCSE-00120". */
        private val SERIAL = Regex("(?<![0-9A-Za-z])((?:[BNM][CLP][A-Z]{2})|PCS[A-H]|(?:[SU][CL][A-Z]{2}))[-_ ]?(\\d{5})(?!\\d)")
        private val VERSION = Regex("(?i)(?<![\\p{L}\\p{N}])v\\d+(\\.\\d+)*(?![\\p{L}\\p{N}])")
        /** The folders a Switch title unpacks to. */
        private val UNPACKED = setOf("romfs", "exefs")
        private val KIND_WORDS = setOf("update", "updates", "patch", "dlc", "dlcs", "mod", "mods")

        /** The games [name] says it's for or of, by id. An update's and DLC's ids come down to their game's. */
        fun ids(name: String): Set<String> =
            TITLE_ID.findAll(name).map { base(it.value.uppercase()) }.toSet() + SERIAL.findAll(name).map { it.groupValues[1] + it.groupValues[2] }

        private fun base(id: String): String = when (id.take(4)) {
            // 3DS and Wii U: the first half says what it is, the second which game.
            "0004", "0005" -> id.take(4) + id.takeLast(8)
            // Switch: an update is the game's + 0x800, DLC + 0x1000 and up.
            else -> "%016X".format(java.lang.Long.parseUnsignedLong(id, 16) and 0x1FFFL.inv())
        }

        private fun stem(name: String): String = name.substringAfterLast('.', "").let { if (it.length in 2..4 && it.any(Char::isLetter) && it.all(Char::isLetterOrDigit)) name.dropLast(it.length + 1) else name }

        /** A file's title to compare: without tags, version, apostrophes, spaces, or a last word saying what it is. */
        fun title(name: String): String =
            Titles.title(VERSION.replace(stem(name).replace("'", "").replace("’", ""), " ")).split(' ').dropLastWhile { it in KIND_WORDS }.joinToString("")

        /** Whether the folder [name] beside a recomp is what its app built from it on this device. */
        private fun built(name: String): Boolean = name.equals("pack", true) || name.endsWith("-work", true)

        /** [f], lying among a platform's games, as what its name says it is of a game: a recomp, an update or DLC. Null if it's a game as far as that tells. */
        private fun looseExtra(f: File): LocalExtra? =
            (if (f.extension.equals("nup", true)) ExtraKind.RECOMP else RommRom.extraByName(f.name)?.let(ExtraKind::inGame))?.let { LocalExtra(f, it, loose = true) }

        /** The files in [platform]'s folders for updates and such: its own, and those in games' folders. Those of one kind, if [only] says so. */
        fun scan(platform: File, only: ExtraKind? = null): List<LocalExtra> {
            val out = ArrayList<LocalExtra>()
            val leftovers = PlatformFolder.leftovers(platform)
            fun dirs(d: File) = d.listFiles().orEmpty().filter { it.isDirectory }.sortedBy { it.name }
            // The recomp itself, right there or in a folder for its game. What its app built from it on this device stays out.
            fun recomps(dir: File, owner: String?) = dir.walkTopDown().maxDepth(2).onEnter { it == dir || (!it.name.startsWith(".") && !built(it.name)) }
                .filter { it.isFile && !it.name.startsWith(".") && it.extension.equals("nup", true) }.forEach { f -> out += LocalExtra(f, ExtraKind.RECOMP, f.relativeTo(dir).path.split('/').dropLast(1), owner) }
            fun take(dir: File, kind: ExtraKind, owner: String?) = if (only != null && kind != only) Unit else if (kind == ExtraKind.RECOMP) recomps(dir, owner) else
                // An unpacked title's insides aren't updates or DLC one could install; mods and patches are just such folders.
                dir.walkTopDown().onEnter { it == dir || (!it.name.startsWith(".") && (kind == ExtraKind.MOD || kind == ExtraKind.PATCH || it.name.lowercase() !in UNPACKED)) }.filter { it.isFile && !it.name.startsWith(".") }
                    .forEach { f -> out += LocalExtra(f, kind, f.relativeTo(dir).path.split('/').dropLast(1), owner) }
            fun look(d: File, container: Boolean) {
                for (sub in dirs(d)) {
                    val kind = ExtraKind.shared(sub.name)
                    when {
                        kind != null -> take(sub, kind, null)
                        !container && RomFiles.isContainer(sub.name.removePrefix(".")) -> look(sub, true)
                        sub.name.startsWith(".") || RomFiles.isMediaFolder(sub.name) || sub in leftovers -> {}
                        else -> dirs(sub).forEach { k -> ExtraKind.inGame(k.name)?.let { take(k, it, sub.name) } }
                    }
                }
            }
            look(platform, false)
            return out.sortedBy { it.file.name.lowercase() }
        }

        private class Names(g: GameItem) {
            val names = listOfNotNull(g.fileName, g.path?.let { File(it).name }, g.rom?.fsName, g.rom?.gameFile?.fileName).map { it.lowercase() }.toSet()
            val stems = names + names.map(::stem)
            val ids = (names + g.loose.map { File(it).name }).flatMap { ids(it.uppercase()) }.toSet() + ids(g.rom?.titleId.orEmpty().uppercase())
            fun has(dir: String) = dir.lowercase() in stems || title(dir) in titles || ids(dir.uppercase()).any { it in ids }
            val titles = (names.map(::title) + title(g.rom?.name.orEmpty())).filter { it.isNotEmpty() }.toSet()
        }

        /** Which of [games] (by key) each of [extras] belongs to: none where that isn't clear. [said] is what the user said of some. */
        fun match(extras: List<LocalExtra>, games: List<GameItem>, said: Map<String, String>): Map<LocalExtra, Set<String>> {
            val all = games.map { it.key to Names(it) }
            fun of(e: LocalExtra): Set<String> {
                said[e.file.path]?.lowercase()?.let { name -> return all.filter { name in it.second.names }.map { it.first }.toSet() }
                // In a folder named for the game.
                for (dir in listOfNotNull(e.owner) + e.within) all.filter { dir.lowercase() in it.second.stems }.map { it.first }.toSet().let { if (it.isNotEmpty()) return it }
                // The nearest name with an id says it.
                val ids = (listOf(e.file.name) + e.within.reversed() + listOfNotNull(e.owner)).map { ids(it.uppercase()) }.firstOrNull { it.isNotEmpty() }.orEmpty()
                all.filter { g -> g.second.ids.any { it in ids } }.map { it.first }.toSet().let { if (it.isNotEmpty()) return it }
                // By title only where one game has it, and no id says otherwise.
                for (name in listOf(e.file.name) + e.within.reversed() + listOfNotNull(e.owner)) {
                    val title = title(name)
                    val hits = all.filter { title in it.second.titles }
                    if (hits.isNotEmpty()) return listOfNotNull(hits.singleOrNull()?.takeIf { ids.isEmpty() || it.second.ids.isEmpty() }?.first).toSet()
                }
                return emptySet()
            }
            return extras.associateWith(::of)
        }

        /** RomM's extras of this ROM: each one's kind and [ExtraItem.path]. */
        private fun RommRom.extras(): List<Triple<ExtraKind, String, RommRomFile>> = files.mapNotNull { f ->
            val rel = relPath(f)
            val kind = rel.takeIf { '/' in it }?.let { ExtraKind.inGame(it.substringBefore('/')) } ?: return@mapNotNull null
            Triple(kind, if (kind == ExtraKind.MOD) rel.substringAfter('/') else f.fileName, f)
        }

        /** The updates and DLC RomM has right beside the game, told by their names. */
        private fun RommRom.named(): List<Triple<ExtraKind, String, RommRomFile>> =
            beside.mapNotNull { (folder, f) -> ExtraKind.inGame(folder)?.let { Triple(it, f.fileName, f) } }

        /** All of RomM's files of this ROM that go with the game rather than being it, by id. */
        fun ids(rom: RommRom): Set<Int> = (rom.extras() + rom.named()).map { it.third.id }.toSet()

        /**
         * Whether RomM's file [f] surely goes with the game rather than being part of it: by its folder or its
         * name there. One that only shares its name with a file here may be the game's own.
         */
        fun apart(rom: RommRom, f: RommRomFile): Boolean =
            f.id in ids(rom) || rom.relPath(f).let { '/' in it && RommRom.isExtrasFolder(it.substringBefore('/')) }

        /** What RomM has for a game's entry, in words: "the game, 2 updates and 1 mod". */
        fun told(rom: RommRom): String {
            val kinds = (rom.extras() + rom.named()).distinctBy { it.third.id }
            val rest = rom.files.filter { f -> kinds.none { it.third.id == f.id } }
            val others = rest.count { apart(rom, it) }
            fun n(n: Int, one: String, more: String) = if (n == 0) null else "$n ${if (n == 1) one else more}"
            val parts = listOfNotNull("the game".takeIf { rom.files.isEmpty() || rest.size > others }) + ExtraKind.entries.mapNotNull { k ->
                fun low(s: String) = if (k == ExtraKind.DLC) s else s.lowercase()
                n(kinds.count { it.first == k }, low(k.one), low(k.label))
            } + listOfNotNull(n(others, "other file", "other files"))
            return if (parts.size < 2) parts.joinToString() else parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        }

        /** Whether RomM has more to download of this ROM than the game. */
        fun any(rom: RommRom): Boolean = ids(rom).let { ids -> rom.files.any { it.id in ids && !it.missing } }

        /**
         * The recomp RomM has as the game [rom] itself, where one named [name] may take its place. Null for a
         * game that's anything else, such as a dump. Beside it may be the new one, from a replacing cut short.
         */
        private fun replaced(rom: RommRom, name: String): RommRomFile? {
            val named = rom.beside.map { it.second.id }.toSet()
            // Files in other folders are part of the game.
            if (rom.files.any { f -> rom.relPath(f).let { '/' in it && !RommRom.isExtrasFolder(it.substringBefore('/')) } }) return null
            return rom.files.filter { it.id !in named && '/' !in rom.relPath(it) && !it.fileName.equals(name, true) }.singleOrNull()?.takeIf { it.fileName.endsWith(".nup", true) && !it.missing }
        }

        /** Whether [rom] has [old], the game itself there, among its recomps as well. */
        fun keeps(rom: RommRom, old: RommRomFile): Boolean = rom.extras().any { (kind, _, f) -> kind == ExtraKind.RECOMP && f.fileName == old.fileName && f.size == old.size && !f.missing }

        /** The copy here of [old], the file RomM has as [game] itself. It may be among [items], the game's extras. */
        fun oldHere(game: GameItem, old: RommRomFile, items: List<ExtraItem>): File? = ((listOfNotNull(game.path, game.recomp) + game.loose).map(::File) + items.mapNotNull { it.local?.file }).firstOrNull { it.name == old.fileName && it.isFile && it.length() == old.size }

        /**
         * [game]'s own file here as a recomp to finish replacing with: after a replacing cut short RomM has both
         * files, and a comparison may take the new one for the game. Null if there's nothing to finish.
         */
        fun unfinished(game: GameItem): ExtraItem? {
            val rom = game.rom?.takeIf { it.isFolder && it.gameFile == null } ?: return null
            val f = game.path?.takeIf { !game.isDir && it.endsWith(".nup", true) }?.let(::File) ?: return null
            val there = rom.files.firstOrNull { '/' !in rom.relPath(it) && it.fileName == f.name && it.size == game.size } ?: return null
            return ExtraItem(ExtraKind.RECOMP, f.name, there, LocalExtra(f, ExtraKind.RECOMP, loose = true)).takeIf { replaces(game, it) != null }
        }

        /** What [item] could replace as [game] itself on RomM: a recomp for a recomp. Null if nothing. */
        fun replaces(game: GameItem, item: ExtraItem): RommRomFile? {
            val rom = game.rom ?: return null
            if (item.kind != ExtraKind.RECOMP || item.local == null) return null
            // With both there from a replacing cut short, the folder still goes by the old one, which may be kept already: not that one for the new.
            if (item.remote?.let { '/' in rom.relPath(it) || rom.fsName.equals(it.fileName.dropLast(4), true) || keeps(rom, it) } == true) return null
            return replaced(rom, item.name)
        }

        /** The files RomM has at the top of this ROM's folder, but for the game itself where it tells which that is: an update may be among them. */
        private fun RommRom.loose(): List<RommRomFile> = gameFile?.id.let { own -> files.filter { f -> f.id != own && !f.missing && relPath(f).let { it.isNotEmpty() && '/' !in it } } }

        /** The updates and DLC here right beside the game in its own folder, as a whole folder downloaded from RomM has them. */
        private fun besideHere(game: GameItem): List<LocalExtra> {
            if (!game.isDir || game.path == null) return emptyList()
            val top = File(game.path).listFiles().orEmpty().filter { it.isFile && !it.name.startsWith(".") }
            val named = top.mapNotNull { f -> RommRom.extraByName(f.name)?.let(ExtraKind::inGame)?.let { LocalExtra(f, it, owner = File(game.path).name) } }
            return if (named.size < top.size) named.sortedBy { it.file.name.lowercase() } else emptyList()
        }

        /** What [game] itself is made of, here and on RomM, without its extras, [items]. Empty where it's one file. */
        fun own(game: GameItem, items: List<ExtraItem>): List<OwnFile> {
            val rom = game.rom
            val there = when {
                rom == null || !rom.isFolder || rom.gameFile != null -> emptyList()
                else -> (ids(rom) + items.mapNotNull { it.remote?.id }).let { extras -> rom.files.filter { it.id !in extras } }.map { rom.relPath(it).ifEmpty { it.fileName } to it.size }
            }
            val extras = items.mapNotNull { it.local?.file }.toSet()
            val here = if (!game.isDir || game.path == null) emptyList() else File(game.path).let { d ->
                // A recomp in it is one of the extras, and what was built from it is no part of the game.
                d.walkTopDown().onEnter { it == d || (!it.name.startsWith(".") && !(it.parentFile == d && ExtraKind.inGame(it.name) == ExtraKind.RECOMP)) }.filter { it.isFile && !it.name.startsWith(".") && it !in extras }.map { it.relativeTo(d).path to it.length() }.toList()
            }
            // One side being a single file, such as a zip of the other, there's nothing to compare each with.
            val byPath = there.associateBy { it.first.lowercase() }
            val out = here.map { (path, size) -> byPath[path.lowercase()].let { OwnFile(path, size, true, it != null, it != null && it.second != size) } } +
                here.map { it.first.lowercase() }.toSet().let { h -> there.filter { it.first.lowercase() !in h }.map { (path, size) -> OwnFile(path, size, false, true) } }
            return out.sortedBy { it.path.lowercase() }
        }

        /** The manuals, cheats and such RomM has with [game], which aren't downloaded. Of a game of several files they're part. */
        private fun others(game: GameItem): List<Pair<String, RommRomFile>> = game.rom?.takeIf { it.gameFile != null }?.let { rom ->
            rom.files.mapNotNull { f -> rom.relPath(f).takeIf { '/' in it }?.substringBefore('/')?.takeIf { ExtraKind.inGame(it) == null }?.let { it to f } }
        }.orEmpty()

        /**
         * Which of [items] a download of the game starts with ticked: those not here, but no older
         * updates than the newest, nor mods and patches, which change the game.
         */
        fun suggested(items: List<ExtraItem>): List<ExtraItem> {
            fun version(e: ExtraItem) = VERSION.find(e.name)?.value?.drop(1)?.split('.')?.map { it.toLongOrNull() ?: 0L }
            val order = Comparator<List<Long>> { a, b -> (0 until maxOf(a.size, b.size)).firstNotNullOfOrNull { i -> a.getOrElse(i) { 0L }.compareTo(b.getOrElse(i) { 0L }).takeIf { it != 0 } } ?: 0 }
            val updates = items.filter { it.kind == ExtraKind.UPDATE }
            val offered = updates.filter { it.downloadable }.map(::version)
            // "v65536" and "v1.0.1" can't be compared, nor can one without: then all are.
            val dotted = offered.map { it != null && it.size > 1 }.distinct().singleOrNull()?.takeIf { null !in offered }
            // One here already counts too, if it can be compared; one RomM has lost doesn't.
            val newest = if (dotted == null) null else updates.filter { it.downloadable || it.local != null }.mapNotNull(::version).filter { (it.size > 1) == dotted }.maxWithOrNull(order)
            return items.filter { it.downloadable && (it.kind == ExtraKind.DLC || (it.kind == ExtraKind.UPDATE && (newest == null || order.compare(version(it)!!, newest) == 0))) }
        }

        /** What RomM has for [game] next to [mine], its files here. */
        fun pair(game: GameItem, mine: List<LocalExtra>, said: Map<String, String> = emptyMap()): List<ExtraItem> {
            val names = Names(game)
            // A mod's folders matter to it, but for one that only says whose it is.
            fun path(e: LocalExtra): String {
                if (e.kind != ExtraKind.MOD) return e.file.name
                val whose = e.within.indexOfLast(names::has)
                return (e.within.drop(whose + 1) + e.file.name).joinToString("/")
            }
            val left = mine.map { it to path(it) }.toMutableList()
            val sorted = game.rom?.extras().orEmpty()
            // Right beside the game, and not also in a folder of its own.
            val named = game.rom?.named().orEmpty().filter { (kind, _, f) -> (!f.missing || left.none { it.first.file.name.equals(f.fileName, true) }) && sorted.none { it.first == kind && it.third.fileName.equals(f.fileName, true) && it.third.size == f.size } }
            val byName = named.map { it.third.id }.toSet()
            val there = sorted + named
            fun take(p: (Pair<LocalExtra, String>) -> Boolean) = left.firstOrNull(p)?.also { left.remove(it) }?.first
            // The same file first: of two of one name, that's the one. Then one of its name; last, the same file kept as another kind.
            val paired = HashMap<Int, LocalExtra>()
            for (pass in 0..2) for ((kind, path, f) in there) if (f.id !in paired) take { (e, p) ->
                when (pass) {
                    0 -> (e.kind == kind || f.id in byName) && p.equals(path, true) && e.file.length() == f.size
                    // Of one told by its name alone, the folder here knows better.
                    1 -> (e.kind == kind || f.id in byName) && p.equals(path, true)
                    else -> e.kind != kind && e.file.name.equals(f.fileName, true) && e.file.length() == f.size
                }
            }?.let { paired[f.id] = it }
            // What's here may be right beside the game there. It's of the kind its folder here says.
            val loose = game.rom?.loose().orEmpty().filter { it.id !in byName }.toMutableList()
            // Not a file of an unpacked mod, whose name may be any game's.
            val beside = left.filter { (_, path) -> '/' !in path }.sortedByDescending { (e, _) -> loose.any { it.fileName.equals(e.file.name, true) && it.size == e.file.length() } }.mapNotNull { p ->
                val named = loose.filter { it.fileName.equals(p.first.file.name, true) }
                val f = named.firstOrNull { it.size == p.first.file.length() } ?: named.firstOrNull() ?: return@mapNotNull null
                loose -= f
                left -= p
                ExtraItem(p.first.kind, p.second, f, p.first, p.first.file.path in said)
            }
            return (beside + there.map { (kind, path, f) -> ExtraItem(paired[f.id]?.kind?.takeIf { f.id in byName } ?: kind, path, f, paired[f.id], paired[f.id]?.file?.path in said) } + left.map { (e, p) -> ExtraItem(e.kind, p, null, e, e.file.path in said) })
                .sortedWith(compareBy({ it.kind }, { it.path.lowercase() }))
        }
    }
}
