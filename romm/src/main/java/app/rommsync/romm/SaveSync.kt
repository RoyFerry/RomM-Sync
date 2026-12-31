package app.rommsync.romm

import app.rommsync.jobs.Jobs
import app.rommsync.jobs.Lane
import app.rommsync.jobs.said
import app.rommsync.roms.SaveFiles
import app.rommsync.roms.Titles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.util.zip.ZipFile

/** What this device last synced for one local save file. */
@Serializable
data class SaveRecord(val path: String, val romId: Int, val emulator: String?, val slot: String, val hash: String?, val syncedAt: Long, val saveId: Int? = null,
    /** RomM's hash of its copy at that sync, once known. */
    val rommHash: String? = null,
    /** The hash of what was here before that sync brought RomM's, if it did. */
    val replaced: String? = null,
    /** What was brought was written over by an emulator that had the older save open: it waits for the user. */
    val overwritten: Boolean = false,
)

/** A save that changed on both sides (or that RomM couldn't decide on): waits for the user to pick a side. */
@Serializable
data class SaveConflict(
    val id: Long,
    val romId: Int,
    val game: String,
    val saveId: Int?,
    val slot: String?,
    val emulator: String?,
    val localPath: String?,
    val reason: String,
    val serverUpdatedAt: String?,
    val at: Long,
    /** Whether [localPath] exists (it's where RomM's save would go, for a save this device lacks). */
    val hereExists: Boolean = true,
    /** RomM's hash of its copy. */
    val rommHash: String? = null,
)

@Serializable
data class SaveReport(
    val uploaded: Int = 0,
    val downloaded: Int = 0,
    val conflicts: Int = 0,
    val deleted: Int = 0,
    val unchanged: Int = 0,
    val failed: Int = 0,
    val unmatched: Int = 0,
    val errors: List<String> = emptyList(),
    /** Games whose save on RomM has nowhere to go yet: see [WaitingSave]. */
    val waiting: Int = 0,
    /** Saves of games being played, which RomM has newer: brought once those are left. */
    val held: Int = 0,
) {
    /** What a sync changed, if anything. */
    fun moved(): List<String> = buildList {
        if (uploaded > 0) add("$uploaded sent to RomM")
        if (downloaded > 0) add("$downloaded brought from RomM")
        if (deleted > 0) add("$deleted removed")
    }

    fun summary(): String = buildList {
        addAll(moved())
        if (conflicts > 0) add(if (conflicts == 1) "1 conflict to settle" else "$conflicts conflicts to settle")
        if (failed > 0) add("$failed failed")
        if (waiting > 0) add(if (waiting == 1) "1 game to start once first" else "$waiting games to start once first")
        if (isEmpty()) add("Saves are up to date")
    }.joinToString(", ")

    /** [summary], with what failed and why. */
    fun outcome(): String = summary() + if (failed > 0 && errors.isNotEmpty()) ": " + errors.joinToString("; ") else ""
}

/** Save Sync's memory: what was last synced, open conflicts, and the last report. */
@Serializable
data class SaveSyncState(
    val records: Map<String, SaveRecord> = emptyMap(),
    val conflicts: List<SaveConflict> = emptyList(),
    val report: SaveReport? = null,
    val at: Long = 0,
    /** Saves found that aren't tied to a game RomM has, with why. */
    val unmatched: List<UnmatchedSave> = emptyList(),
    /** Games to start once before their save can come from RomM, as of the last sync or preview. */
    val waiting: List<WaitingSave> = emptyList(),
    /** Which RomM (url|user) this memory is of. */
    val server: String? = null,
    /** The last preview: what a sync would have done. */
    val preview: List<PlannedSave>? = null,
    val previewAt: Long = 0,
)

/** A game here that RomM has a save of (or several: a Switch game's device save is one more), but no app here has a save folder for yet. */
@Serializable data class WaitingSave(val romId: Int, val game: String)

@Serializable data class UnmatchedSave(val path: String, val reason: String)

/** What a sync would do with one save, as a preview shows it. */
@Serializable data class PlannedSave(val action: String, val game: String, val file: String?, val emulator: String?, val reason: String = "")

interface SaveStore {
    fun load(): SaveSyncState
    fun store(s: SaveSyncState)
}

class MemorySaveStore : SaveStore {
    @Volatile private var s = SaveSyncState()
    override fun load() = s
    override fun store(s: SaveSyncState) { this.s = s }
}

/** Kept as JSON in [file], written whole to a temporary file first. */
class FileSaveStore(private val file: File) : SaveStore {
    private val json = Json { ignoreUnknownKeys = true }
    @Synchronized override fun load(): SaveSyncState =
        runCatching { json.decodeFromString<SaveSyncState>(file.readText()) }.getOrDefault(SaveSyncState())
    @Synchronized override fun store(s: SaveSyncState) = writeSynced(file, json.encodeToString(SaveSyncState.serializer(), s))
}

/**
 * A save on the device tied to a RomM ROM: a file, or a [folder] (then [file] is its folder).
 */
data class LocalSave(
    val file: File, val romId: Int, val game: String, val emulator: String?, val slot: String,
    val folder: FolderSave? = null,
)

/** What a scan found: saves tied to games, saves that couldn't be, and the empty save folders ([targets]) RomM's save of a game can go in. */
data class SaveScan(
    val saves: List<LocalSave>, val unmatched: List<UnmatchedSave>, val targets: Map<Triple<Int, String, String>, File>,
    /** Every save folder tied to a game (by its RomM ROM id), full or empty: a save in a slot none has goes beside one of them. */
    val folders: List<Pair<FolderSave, Int>> = emptyList(),
    /** Games whose folder saves are left alone this time. */
    val held: List<HeldSave> = emptyList(),
    /** The folder an app keeps its saves in, if it should be there and isn't, with the app's name. No save of that format is synced then. */
    val away: Map<SaveFormat, Pair<String, File>> = emptyMap(),
    /** Saves (ROM, format and slot) in several folders here: which is the one to sync isn't ours to pick, so RomM's isn't brought either. */
    val several: Set<Triple<Int, String, String>> = emptySet(),
)

/** A game whose saves (all of them in its format) are left as they are, here and on RomM, and why. */
data class HeldSave(val romId: Int, val game: String, val save: FolderSave, val why: Held)

/**
 * Save Sync: keeps emulator saves in the Save Folders (RetroArch's `saves/`, with sort-by-core
 * subfolders, and any added in Library settings) and RomM in agreement, through RomM's sync
 * negotiation. A save belongs to the game whose file it's named after, and that game to the RomM
 * ROM the comparison paired it with.
 *
 * RomM picks a side by time alone, so a save changed here and on RomM since the last sync would
 * lose one side's progress: the app remembers what it last synced and lists such saves as
 * conflicts instead. Every local save is copied to [backups] before it's replaced or removed.
 *
 * The slot, emulator and hash conventions are RomM Sync's, so saves it uploaded line up.
 */
class SaveSync(
    private val remote: RemoteLibrary,
    /** Save Folders: where emulators keep saves (and states) named after ROM files, such as RetroArch's saves/ and states/. */
    private val saveFolders: () -> List<File>,
    private val settings: RommSettings,
    private val store: SaveStore,
    private val jobs: Jobs,
    private val backups: File,
    private val deviceName: String,
    private val version: String,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Internal storage and SD cards: where some apps say which game an id is (see [FolderSaves.Index]). */
    private val volumes: () -> List<File> = { emptyList() },
    /** Where save folders are zipped on their way to and from RomM. */
    private val staging: File = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "romm-save-staging"),
    /** How many backups of each save to keep, or null for all of them. */
    private val keepBackups: () -> Int? = { null },
    /** Platforms with Save Folders of their own, by [app.rommsync.roms.Platforms.system]; none for one that's off. */
    private val platformFolders: () -> Map<String, List<File>> = { emptyMap() },
    /** Where apps with a save folder per game have them. */
    private val appFolders: () -> AppFolders = { AppFolders() },
    /** Knows what emulators did with the saves synced, as far as Android tells. */
    private val use: SaveUse = SaveUse(),
    /** Whether RomM's ROM of this id is being played here right now, as far as that's known. */
    private val playing: (Int) -> Boolean = { false },
) : WatchedFiles {
    private val _state = MutableStateFlow(store.load())
    val state: StateFlow<SaveSyncState> = _state.asStateFlow()

    /** Whether [state] is ahead of what's stored. */
    private var unstored = false

    /** With [later], it's stored with the next change that isn't, or by [catchUp]: each time is a write to the disk that's waited for. */
    private fun update(later: Boolean = false, f: (SaveSyncState) -> SaveSyncState) = synchronized(this) {
        val s = f(_state.value)
        if (later) { if (s !== _state.value) unstored = true } else if (s !== _state.value || unstored) { store.store(s); unstored = false }
        _state.value = s
    }

    /** Stores what was left for [update] to store later. */
    private fun catchUp() = update { it }

    /** Changes what's remembered, for tests. */
    internal fun forTest(f: (SaveSyncState) -> SaveSyncState) = update(f = f)

    /** Save Folders Save Sync looks in: save folders, not save-state ones. */
    fun folders(): List<File> = roots().all

    private fun roots() = SaveRoots(saveFolders().filter { !it.name.equals("states", true) }, platformFolders())

    /** Save Folders that Syncthing also syncs (it would fight Save Sync over the same files). */
    fun syncthingFolders(): List<String> = (folders() + appFolders().let { a -> FolderSaves.apps.flatMap(a::of) }).distinctBy { it.path }.filter { f ->
        generateSequence(f) { it.parentFile }.take(4).any { File(it, ".stfolder").exists() }
    }.map { it.path }

    // ------------------------------------------------------------------ watching for changes

    override fun watchedFiles(): Map<String, FileStamp> {
        val roots = roots()
        val single = roots.kept(SaveFiles.list(roots.all).map { it.first })
        // One its app hasn't finished writing is looked at once it has.
        val inFolders = FolderSaves.find(appFolders()).filter { it.held == null }.mapNotNull { s -> FolderSaves.files(s.dir).values.takeIf { it.isNotEmpty() }?.let { s.dir.path to FileStamp(it) } }
        return single.associate { it.path to FileStamp(it) } + inFolders
    }

    override fun watchedFolders(): List<File> = (roots().folders() + FolderSaves.folders(appFolders())).distinctBy { it.path }

    override fun isSynced(file: File): Boolean {
        val records = ofThisRomm(_state.value).records.values
        val hash = hashOf(file) ?: return false
        return records.any { it.hash == hash && it.path == file.path }
    }

    override val syncedAt: Long get() = ofThisRomm(_state.value).at

    override fun newOnRomm(api: RommClient): Set<String> {
        val records = ofThisRomm(_state.value).records.values
        val here = remote.report.value?.games?.filter { it.here != null }?.mapNotNull { it.romId }?.toSet()
        // Of a save's versions only the newest is synced.
        return api.saves().filter { (here == null || it.romId in here) && !it.emulator.equals(ANDROID_APP, true) }
            // It would only be put off, and is asked about again.
            .filterNot { playing(it.romId) }
            .groupBy { Triple(it.romId, it.slot, it.emulator?.lowercase()) }.values.map { l -> l.maxWith(compareBy({ it.updatedAt }, { it.id })) }
            .filterNot { s -> records.any { r -> r.saveId == s.id && (s.contentHash == null || s.contentHash == r.rommHash || s.contentHash == r.hash) } }
            .map { "${it.id}|${it.updatedAt}|${it.contentHash}" }.toSet()
    }

    // ------------------------------------------------------------------ finding saves

    /** The slot a save file goes in: RomM Sync's, by its extension (".rtc" beside ".srm" is a slot of its own). */
    private fun slotFor(f: File) = if (rank(f.extension) == 0) SLOT else "$SLOT.${f.extension.lowercase()}"

    /**
     * Saves in the Save Folders, tied to ROMs by the games in [report]. Every game in the Library
     * counts, also those RomM lacks, so a save that fits two games (Aladdin for SNES and for
     * Genesis) is left alone rather than tied to the one RomM has.
     */
    fun scan(report: RemoteReport): Pair<List<LocalSave>, List<UnmatchedSave>> = scanAll(report).let { it.saves to it.unmatched }

    /** The saves of ROM [romId] alone, as [scan] finds them, without looking into every other game's. */
    fun scanGame(report: RemoteReport, romId: Int): List<LocalSave> = scanAll(report, romId).saves.filter { it.romId == romId }

    /** [scan], with the save folders of apps such as Eden, Peanuts, Xendroid and ARMSX3 too. */
    fun scanAll(report: RemoteReport): SaveScan = scanAll(report, null)

    /** With [only], what's found is complete for that ROM and not for others. */
    private fun scanAll(report: RemoteReport, only: Int?): SaveScan {
        val roots = roots()
        // Files at the top, and in one level of subfolders (RetroArch's "sort saves by core").
        val files = roots.kept(SaveFiles.list(roots.all).map { it.first }).let { l -> if (only == null) l else namesOf(report, only).let { names -> l.filter { it.nameWithoutExtension.lowercase() in names } } }
        val index = HashMap<String, MutableList<RemoteGame>>()
        // Every game's, also for one ROM: a save that fits two is neither's.
        if (files.isNotEmpty()) for (g in report.games.filter { it.here != null }) {
            for (b in bases(g)) index.getOrPut(b.lowercase()) { ArrayList() }.let { l -> if (l.none { it.here == g.here }) l += g }
        }
        val found = ArrayList<LocalSave>()
        val unmatched = ArrayList<UnmatchedSave>()
        for (f in files) {
            val named = index[f.nameWithoutExtension.lowercase()].orEmpty()
            val hits = roots.candidates(f, named)
            when {
                // Its game's platform has another folder, or none.
                named.isNotEmpty() && hits.none { roots.takes(it, f) } -> Unit
                hits.isEmpty() -> unmatched += UnmatchedSave(f.path, "No game in the Library is named \"${f.nameWithoutExtension}\"")
                hits.size > 1 -> unmatched += UnmatchedSave(f.path, "Fits ${hits.size} games: ${hits.joinToString { "${it.folder}/${it.name}" }}")
                hits[0].romId == null -> unmatched += UnmatchedSave(f.path, "${hits[0].folder}/${hits[0].name} isn't on RomM")
                else -> found += LocalSave(f, hits[0].romId!!, hits[0].name, roots.core(f.parentFile!!), slotFor(f))
            }
        }
        // Two files in one slot (a game's discs each with a save, or the same save in two Save Folders): RomM has room for one.
        val (single, several) = found.groupBy { Triple(it.romId, it.emulator, it.slot) }.values.partition { it.size == 1 }
        several.flatten().forEach { s -> unmatched += UnmatchedSave(s.file.path, "Several saves of ${s.game}${s.emulator?.let { " for $it" } ?: ""} would share one slot on RomM") }
        // Looked at once, so that a card put in meanwhile isn't there for one half of the sync only.
        val apps = appFolders()
        val inFolders = scanFolders(report, unmatched, only, apps)
        return inFolders.copy(saves = single.flatten() + inFolders.saves, unmatched = unmatched, away = apps.missing())
    }

    /**
     * Folder saves tied to games. A save in several folders (two apps' or two profiles') is left
     * alone, as files are. A game with only an empty folder has that as a target instead.
     */
    private fun scanFolders(report: RemoteReport, unmatched: MutableList<UnmatchedSave>, only: Int?, apps: AppFolders): SaveScan {
        val none = SaveScan(emptyList(), unmatched, emptyMap())
        val formats = only?.let { FolderSaves.formatsOf(report, it) }
        if (formats?.isEmpty() == true) return none
        var found = FolderSaves.find(apps).filter { formats == null || it.format in formats }
        if (formats == setOf(SaveFormat.XBOX360) && found.isNotEmpty()) {
            // Its own disc says which save would be its. Only if there's one do the other discs matter, which could say the same.
            val ids = report.games.filter { it.here != null && it.romId == only }.mapNotNull { FolderSaves.xbox360Id(File(it.here!!)) }
            found = found.filter { it.id in ids }
        }
        if (found.isEmpty()) return none
        val index = FolderSaves.Index(report, volumes(), formats)
        val full = LinkedHashMap<Triple<Int, String, String>, MutableList<Pair<FolderSave, RemoteGame>>>()
        val empty = LinkedHashMap<Triple<Int, String, String>, MutableList<FolderSave>>()
        val held = LinkedHashMap<Pair<Int, SaveFormat>, HeldSave>()
        for (s in found) {
            val m = index.match(s)
            if (only != null && (m as? FolderSaves.Match.Game)?.game?.romId != only) continue
            val hasFiles = FolderSaves.files(s.dir).isNotEmpty()
            when (m) {
                is FolderSaves.Match.None -> if (hasFiles) unmatched += UnmatchedSave(s.dir.path, "${s.app}: ${m.reason}")
                is FolderSaves.Match.Game -> {
                    s.held?.let { held.getOrPut(m.game.romId!! to s.format) { HeldSave(m.game.romId, m.game.name, s, it) } }
                    val key = Triple(m.game.romId!!, s.format.tag, s.slot)
                    if (hasFiles) full.getOrPut(key) { ArrayList() } += s to m.game else empty.getOrPut(key) { ArrayList() } += s
                }
            }
        }
        // The whole game waits, in every app: its player's and its device save belong together.
        for (h in held.values) listOf(full, empty).forEach { of -> of.keys.removeAll { it.first == h.romId && it.second == h.save.format.tag } }
        val matched = full.flatMap { (k, l) -> l.map { it.first to k.first } } + empty.flatMap { (k, l) -> l.map { it to k.first } }
        // One app with the game's save in two of its profiles (two users): which is the save isn't ours to pick.
        val profiles = (full.mapValues { (_, l) -> l.map { it.first } }.toList() + empty.toList()).groupBy({ it.first }, { it.second }).mapValues { it.value.flatten() }
            .filter { (_, l) -> l.groupBy { it.owner }.any { it.value.size > 1 } }.keys
        val several = full.filter { (k, l) -> l.size > 1 || k in profiles }.keys.toSet()
        for (k in several) {
            val apps = full.getValue(k).map { it.first.app }.distinct()
            val why = if (apps.size > 1) "Skipped: ${apps.joinToString(" and ")} have separate saves. Set them to save in one folder." else "Skipped: ${apps.single()} has this save in several profiles or folders"
            full.getValue(k).forEach { (s, _) -> unmatched += UnmatchedSave(s.dir.path, why) }
        }
        val saves = full.filterKeys { it !in several }.map { (key, l) -> l.single().let { (s, game) -> LocalSave(s.dir, key.first, game.name, s.format.tag, s.slot, s) } }
        val targets = empty.filterKeys { it !in full && it !in profiles }.mapValues { (_, l) -> l.first().dir }
        return SaveScan(saves, unmatched, targets, matched, held.values.toList(), several = several)
    }

    // ------------------------------------------------------------------ syncing

    /** Which RomM (and account) Save Sync's memory is of. */
    private fun serverKey(): String = "${settings.rommServerId}|${settings.rommUser}"

    /** Whether a sync with this RomM has been run by hand: automatic syncs wait for that first one. */
    val everSynced: Boolean get() = _state.value.at > 0 && _state.value.server == serverKey()

    /** [s], or an empty memory if it's of another RomM (or account): its ids mean other games here. */
    fun ofThisRomm(s: SaveSyncState): SaveSyncState = if (s.server == serverKey()) s else SaveSyncState()

    /** The games [s] has waiting, unless it's the memory of another RomM (or account), whose ids mean other games here. */
    fun waitingIn(s: SaveSyncState): List<WaitingSave> = if (s.server == serverKey()) s.waiting else emptyList()

    /**
     * Syncs saves with RomM as a Job; a sync already waiting or running is returned instead. [auto]: not asked for by the user.
     * A comparison up to [comparedMs] old will do: comparing a big library takes a while.
     */
    @Synchronized
    fun sync(auto: Boolean = false, comparedMs: Long = 0): Long {
        jobs.list.value.firstOrNull { it.label == LABEL && (it.state == "waiting" || it.state == "running") }?.let { return it.id }
        return jobs.run(LABEL, auto = auto, lane = Lane.SYNC) {
            val gen = remote.generationNow()
            val report = if (comparedMs > 0) remote.recentReport(this, comparedMs) else remote.compare(this)
            val r = try { syncNow(this, report, gen, auto = auto) } finally { runCatching { catchUp() } }
            pruneBackups()
            // Only a sync that ran to the end counts (and arms syncing by itself).
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled. Finished changes are kept")
            if (r.failed > 0 && r.uploaded + r.downloaded + r.deleted == 0) {
                update(gen) { it.copy(report = r) }
                throw IOException(r.outcome())
            }
            update(gen) { it.copy(report = r, at = clock()) }
            if (r.failed > 0 || r.conflicts > 0) warn()
            r.outcome()
        }
    }

    /** Asks RomM what a sync would do and lists it, changing nothing, as a Job. */
    fun preview(): Long = jobs.run(RommJobs.PREVIEW_SYNC, lane = Lane.SYNC) {
        val gen = remote.generationNow()
        val report = remote.compare(this)
        val planned = ArrayList<PlannedSave>()
        val r = syncNow(this, report, gen, plan = planned)
        if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
        update(gen) { it.copy(preview = planned, previewAt = clock()) }
        val acting = planned.count { it.action != "no_op" }
        if (acting == 0) { if (r.waiting > 0) r.summary() else "Nothing to do" } else "$acting ${if (acting == 1) "save" else "saves"} would change"
    }

    /** [update], unless the RomM connection changed since [gen] (then this work is of another server). */
    private fun update(gen: Int, later: Boolean = false, f: (SaveSyncState) -> SaveSyncState) = synchronized(this) {
        if (!remote.isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        update(later, f = f)
    }

    /**
     * This device's id in RomM, or null to let RomM use the device the token is tied to. A token
     * from RomM's device sign-in reaches only its own device (registering another wouldn't help),
     * so a device is registered only when RomM asks for one.
     */
    private fun device(api: RommClient? = null): String? {
        settings.rommDeviceId?.let { return it }
        // Signed in before the app kept the id: RomM's device sign-in made the device under the app's own identifier.
        val found = api?.let { a -> runCatching { a.devices() }.getOrNull()?.firstOrNull { it.clientDeviceIdentifier == settings.rommClientId }?.id }
        return found?.also { settings.rommDeviceId = it }
    }

    /** Syncs; with [plan], only lists what it would do there (RomM's session is closed with nothing done). One that's [auto] doesn't replace the save of a game being played. */
    private fun syncNow(p: Jobs.Progress, report: RemoteReport, gen: Int, auto: Boolean = false, plan: MutableList<PlannedSave>? = null): SaveReport {
        val isCancelled = p::isCancelled
        p.step("Checking saves on this device")
        // The comparison before this left the bar full.
        p.progress(0, -1)
        val api = remote.client()
        // Memory of another RomM (or account) says nothing about this one: start afresh.
        if (_state.value.server != serverKey()) update(gen) { SaveSyncState(server = serverKey()) }
        val unfinished = HashMap<Pair<SaveFormat, String>, String>()
        val scanned = scanAll(report).let { found ->
            // One a sync was cut off in the middle of writing is half the old save and half the new.
            val games = found.held.filter { it.why == Held.HALF && !playing(it.romId) }.map { it.save.format to it.save.id }.toSet()
            val halves = if (plan != null) emptyList() else FolderSaves.find(appFolders()).filter { s ->
                // Or it only left some files of its own.
                if (s.held == Held.HALF) s.format to s.id in games else s.held == null && FolderSaves.wasCutOff(s.dir)
            }
            // One that can't be finished yet is still held after it.
            halves.forEach { s -> runCatching { use.ours(s.dir) { writing(s.dir) { FolderSaves.finish(s.dir) } } }.onFailure { unfinished[s.format to s.id] = it.said() } }
            if (halves.isEmpty()) found else scanAll(report)
        }
        val saves = scanned.saves
        val unmatched = scanned.unmatched
        update(gen) { it.copy(unmatched = unmatched) }
        val installed = report.games.filter { it.here != null && it.romId != null }
        if (installed.isEmpty()) update(gen) { it.copy(waiting = emptyList()) }
        if (installed.isEmpty()) throw IllegalStateException("No games in common with RomM yet. Compare first")
        val hashes = saves.associate { it.file.path to hashOf(it.file) }
        val unreadable = saves.filter { hashes[it.file.path] == null }
        val readable = saves - unreadable.toSet()
        val states = readable.map {
            if (it.folder != null) ClientSave(it.romId, it.folder.fileName, it.slot, it.emulator, hashes[it.file.path], Instant.ofEpochMilli(FolderSaves.modified(it.file)).toString(), FolderSaves.size(it.file))
            else ClientSave(it.romId, it.file.name, it.slot, it.emulator, hashes[it.file.path], Instant.ofEpochMilli(it.file.lastModified()).toString(), it.file.length())
        }
        /** This device's save for an operation: same ROM, slot and emulator (if RomM names none, the only one there is, or the one in no core's folder). */
        fun localFor(op: SyncOp): LocalSave? {
            val slot = op.slot ?: SLOT
            val same = readable.filter { it.romId == op.romId && it.slot == slot }
            return if (op.emulator != null) same.firstOrNull { it.emulator.equals(op.emulator, true) } else same.singleOrNull() ?: same.singleOrNull { it.emulator == null }
        }
        val romIds = installed.mapNotNull { it.romId }.distinct().sorted()
        val roots = roots()
        // Platforms with no folder set for any app.
        val appsOff = FolderSaves.unset(appFolders())
        val slugs = report.platforms.filter { it.folder != null }.associate { it.folder!!.lowercase() to it.slug }
        // Saves of the cores (emulators) used here only: another device's PC emulators have no place on a handheld.
        // A core's folder appears the first time RetroArch saves with it.
        val emulators = (readable.mapNotNull { it.emulator } + scanned.targets.keys.map { it.second } +
            roots.cores()).distinct()
            // An app's folder may have no saves yet: RomM's are asked about all the same. With nothing else named, it's asked about all.
            .let { l -> if (l.isEmpty()) l else (l + appFolders().let { a -> FolderSaves.apps.filter { a.of(it).isNotEmpty() }.map { it.format.tag } }).distinct() }
        var deviceId = device(api)
        /** What RomM has, with what's sent to it meanwhile. */
        val romms by lazy { ArrayList(api.saves()) }
        val asks = asks(scanned, states, installed, emulators, roots, if (emulators.isEmpty()) emptyList() else romms)
        // RomM caps the scope at 500 ROMs; beyond that none is sent, and downloads for games not here are skipped.
        fun negotiate(id: String?) = asks.mapNotNull { a ->
            if (isCancelled()) null
            else api.negotiate(id, a.saves, a.romIds.takeIf { it.size in 1..500 }?.sorted(), a.emulators).let { n -> n.copy(operations = n.operations.filter { it.romId in a.romIds }) }
        }
        fun register(): String = api.registerDevice("${RommIdentity.name} on $deviceName", version).also { settings.rommDeviceId = it }
        fun needsDevice(e: RommException) = (e.status == 400 || e.status == 422) && e.detail.orEmpty().contains("device", true)
        val negotiations = try {
            negotiate(deviceId)
        } catch (e: RommException) {
            when {
                e.detail.orEmpty().contains("Sync is disabled", true) && deviceId != null -> { api.enableSync(deviceId); negotiate(deviceId) }
                // A remembered device RomM can't find (deleted, or not this token's): let RomM use the token's,
                // or register one for a token not tied to a device.
                e.status == 404 && deviceId != null -> {
                    settings.rommDeviceId = null
                    deviceId = null
                    try { negotiate(null) } catch (e2: RommException) { if (needsDevice(e2)) { deviceId = register(); negotiate(deviceId) } else throw e2 }
                }
                deviceId == null && needsDevice(e) -> { deviceId = register(); negotiate(deviceId) }
                else -> throw e
            }
        }

        val last = _state.value.records
        /** The last sync of [l], if it was for the same ROM: a file can be another's now, as when a game was added to RomM anew. */
        fun lastOf(l: LocalSave) = last[recordKey(l.file.path, l.romId, l.emulator, l.slot)]?.takeIf { it.romId == l.romId }
        val oldConflicts = _state.value.conflicts
        val newConflicts = ArrayList<SaveConflict>()
        val installedIds = romIds.toSet()
        var up = 0; var down = 0; var del = 0; var same = 0; var failed = 0
        /** Left for once the game is. */
        var left = 0
        val waiting = LinkedHashMap<Int, WaitingSave>()
        /** Games looked at so far: what was known of the others stays when a sync is cut short. */
        val seen = HashSet<Int>()
        /** The saves dealt with so far, as conflicts name them: a sync cut short keeps the conflicts of the others. */
        val dealt = HashSet<Triple<Int, String?, String?>>()
        val errors = ArrayList<String>()
        unreadable.forEach { failed++; errors += "${it.game}: couldn't read ${it.file.name}" }
        for ((format, away) in scanned.away) {
            val (app, dir) = away
            failed++
            errors += "${format.label} saves skipped: $app's save folder ${dir.path} is missing. Check the SD card, or the folder in Settings."
            plan?.add(PlannedSave("keep", "${format.label} games", dir.path, app, "Save folder is missing"))
        }
        val filesAway = roots.away(report)
        for (dir in filesAway.values.distinctBy { it.path }) {
            failed++
            errors += "Some saves skipped: ${dir.path} is missing. Check the SD card, or the folder in Settings."
            plan?.add(PlannedSave("keep", "Saves in ${dir.path}", dir.path, null, "Save folder is missing"))
        }
        // Those of a missing folder were told of above, once for them all.
        for (h in scanned.held.filter { it.why != Held.AWAY }) {
            val problem = unfinished[h.save.format to h.save.id]
            // Tried again by itself: later if it failed, else once the game is left.
            if (h.why == Held.HALF && plan == null) if (problem != null) failed++ else left++
            val why = if (h.why == Held.HALF && plan != null && !playing(h.romId)) "RomM's save is only partly copied. Syncing finishes it."
                else if (h.why == Held.HALF) problem?.let { "RomM's save is only partly copied: $it" } ?: "RomM's save is only partly copied. Close the game, then sync."
                else "${h.save.app} hasn't finished writing this save. Open the game there once, then sync."
            if (plan != null) plan += PlannedSave("keep", h.game, h.save.dir.path, h.save.app, why)
            errors += "${h.game}: $why"
        }
        /** Whether game [romId]'s saves for [emulator] are to be left alone. */
        fun held(romId: Int, emulator: String?) = (SaveFormat.ofTag(emulator)?.let { it in scanned.away } ?: (romId in filesAway)) || scanned.held.any { it.romId == romId && it.save.format.tag.equals(emulator, true) }
        /** One that says nothing new keeps its time, as most of a sync's are the same as before. With [later], a sync's are stored together: for one that was the same on both sides, which the next sync would find again. */
        fun remember(r: SaveRecord, later: Boolean = false) = update(gen, later) {
            val key = recordKey(r.path, r.romId, r.emulator, r.slot)
            if (it.records[key]?.copy(syncedAt = r.syncedAt) == r) it else it.copy(records = it.records + (key to r))
        }
        fun conflict(op: SyncOp, here: File?, game: String, reason: String) {
            newConflicts += SaveConflict(clock() * 1000 + newConflicts.size, op.romId, game, op.saveId, op.slot, op.emulator, here?.path, reason, op.serverUpdatedAt, clock(), here?.exists() == true, op.serverContentHash)
        }
        val operations = negotiations.flatMapIndexed { n, it -> it.operations.map { op -> n to op } }
        /** What was done and what failed before each negotiation's first operation. */
        val before = HashMap<Int, Pair<Int, Int>>().apply { put(0, 0 to 0) }
        /** What's to be done, by what this device remembers too. */
        fun fixed(o: SyncOp) = localFor(o).let { l -> corrected(o, l?.let { hashes[it.file.path] }, l?.let(::lastOf)) }
        // Asked for now, if at all: failing half way would lose what the sync did by then.
        if (operations.any { (_, o) -> fixed(o).action in setOf("upload", "download") }) romms.size
        for ((i, numbered) in operations.withIndex()) {
            if (isCancelled()) break
            val (n, asked) = numbered
            val sessionId = negotiations[n].sessionId
            before.getOrPut(n) { up + down + del to failed }
            // One alone has no share to show.
            if (operations.size > 1) p.progress(i.toLong(), operations.size.toLong())
            // An Android game's data, backed up from its own page: no emulator's save.
            if (asked.emulator.equals(ANDROID_APP, true)) { same++; continue }
            if (held(asked.romId, asked.emulator)) { seen += asked.romId; same++; continue }
            dealt += Triple(asked.romId, asked.slot, asked.emulator)
            val local = localFor(asked)
            // Told of as skipped, by the scan. Nor is there one place for another save of the game, such as its device save.
            if (local == null && SaveFormat.ofTag(asked.emulator)?.let { f -> scanned.several.any { it.first == asked.romId && it.second == f.tag } } == true) { seen += asked.romId; same++; continue }
            // RomM names no save as it wasn't asked about one of no core. It has this one, as it was last synced.
            if (asked.action == "upload" && asked.saveId == null && local != null) {
                val synced = lastOf(local)
                if (synced?.saveId != null && synced.hash == hashes[local.file.path] && romms.any { it.id == synced.saveId }) { seen += asked.romId; same++; continue }
            }
            val op = fixed(asked)
            val game = local?.game ?: installed.firstOrNull { it.romId == op.romId }?.name ?: op.fileName
            if (op.action != "no_op") p.step(if (plan != null) "Checking $game" else "Syncing $game")
            val differ = local != null && op.action in setOf("upload", "download", "conflict")
            val blankHere = differ && use.ours(local!!.file) { SaveFiles.isBlank(local.file) }
            val blankThere = try {
                differ && romms.firstOrNull { it.id == op.saveId }?.let {
                    // A real save going up is all right whatever RomM has.
                    val matters = local!!.folder == null && (blankHere || op.action != "upload")
                    SaveFiles.isBlank(it.size, op.serverContentHash ?: it.contentHash) || matters && SaveFiles.hasClock(it.size) && blankOnRomm(api, it.id, isCancelled)
                } == true
            } catch (e: java.util.concurrent.CancellationException) {
                // As for one cancelled part way, below.
                dealt -= Triple(op.romId, op.slot, op.emulator)
                if (isCancelled()) break
                throw e
            }
            // Nothing was saved in it yet: as the newest on RomM it would take the place of a real one everywhere. Nor is there anything to bring or settle if RomM's is blank too.
            if (blankHere && (blankThere || op.action == "upload" && op.saveId == null)) { seen += op.romId; same++; continue }
            /** One of the two is blank and would replace the other: whichever is newer, that's not for a sync to do. */
            val erases = when {
                blankHere && op.saveId != null && op.action != "download" -> BLANK_HERE
                blankThere && op.action != "upload" -> BLANK_ON_ROMM
                else -> null
            }
            val format = SaveFormat.ofTag(op.emulator)
            // No folder is set for this platform's saves, or they're off, or in another core's folder: RomM's copy stays there.
            val unwanted = local == null && op.action != "no_op" && installed.filter { it.romId == op.romId }.let { gs ->
                gs.isNotEmpty() && if (format != null) gs.all { g -> FolderSaves.platformOf(slugs[g.folder.lowercase()] ?: g.folder) in appsOff }
                else gs.all { g -> roots.off(g.folder) || roots.of(g.folder).isNotEmpty() && roots.target(g.folder, op.emulator) == null }
            }
            if (unwanted) { seen += op.romId; same++; continue }
            val folderTarget = format?.takeIf { local == null }?.let { f ->
                scanned.targets[Triple(op.romId, f.tag, op.slot ?: SLOT)]
                    // A slot no app here has yet (a new PS3 save, a device save): beside the game's other save folder.
                    ?: scanned.folders.firstOrNull { (s, rom) -> rom == op.romId && s.format == f }?.first?.let { FolderSaves.sibling(it, op.slot ?: SLOT) }
            }
            /** A save folder RomM has for a game here that no app here has a save folder for yet: it waits until one does. */
            val nowhere = local == null && format != null && op.action == "download" && op.romId in installedIds && folderTarget == null
            seen += op.romId
            if (nowhere) {
                same++
                // An app that has a folder for the game, just none this save fits, isn't helped by starting it.
                if (scanned.folders.none { (s, rom) -> rom == op.romId && s.format == format }) waiting.getOrPut(op.romId) { WaitingSave(op.romId, game) }
                else errors += "$game: no folder here for RomM's save (${op.slot ?: SLOT})"
                continue
            }
            val localHash = local?.let { hashes[it.file.path] }
            val lastSync = local?.let(::lastOf)
            val lastHash = lastSync?.hash
            val guarded = bothChanged(op.action, local != null, localHash, lastHash, op.serverContentHash, lastSync?.rommHash)
            // Going by time and what was last synced, this is the newer one. But it isn't of RomM's: a game that was open wrote its own back.
            val overwrote = op.action == "upload" && !guarded && local != null && localHash != lastHash && lastSync?.saveId != null &&
                (lastSync.overwritten || lastSync.replaced != null && lastSync.replaced == localHash || use.writtenBlind(local.file)) && romms.any { it.id == (op.saveId ?: lastSync.saveId) }
            // A save RomM sends that this device has under a name it couldn't tie (or in another slot) isn't overwritten.
            val target = if (local == null && op.action == "download" && op.romId in installedIds) folderTarget ?: target(op, installed) else null
            val occupied = target?.takeIf { it.exists() && !emptyFolder(it) }?.let { hashOf(it) != op.serverContentHash || op.serverContentHash == null } == true
            if (plan != null) {
                val action = when {
                    guarded && op.action == "delete" -> "keep"
                    guarded || occupied || erases != null || overwrote -> "conflict"
                    op.action == "download" && op.romId !in installedIds -> "no_op"
                    op.action == "delete" && local == null -> "no_op"
                    op.action == "delete" && local?.folder != null -> "keep"
                    else -> op.action
                }
                val reason = when {
                    erases != null -> erases
                    guarded && blankHere -> BLANK_HERE
                    guarded && lastHash == null && op.action != "delete" -> NEVER_SYNCED
                    guarded -> "Changed here and on RomM since the last sync"
                    overwrote -> OVERWRITTEN
                    occupied -> "A save of that name is already here"
                    op.action == "delete" && local?.folder != null -> "RomM no longer has it; save folders stay"
                    else -> op.reason
                }
                plan += PlannedSave(action, game, local?.file?.path ?: target?.path, local?.folder?.let(::appLabel) ?: op.emulator ?: local?.emulator, reason)
                continue
            }
            try {
                if (erases != null) { conflict(op, local!!.file, game, erases); continue }
                if (guarded) {
                    if (op.action == "delete") {
                        errors += "$game: kept this device's changed save; RomM's was deleted"
                        failed++
                    } else conflict(op, local?.file ?: target, game, if (blankHere) BLANK_HERE else if (lastHash == null) NEVER_SYNCED else "Changed on this device and on RomM since the last sync")
                    continue
                }
                if (overwrote) {
                    // Written down, as what's known of its use is gone once the app is closed.
                    remember(lastSync!!.copy(overwritten = true))
                    // RomM names none where it took this for a save of its own.
                    val there = romms.first { it.id == (op.saveId ?: lastSync.saveId) }
                    conflict(op.copy(saveId = there.id, serverUpdatedAt = op.serverUpdatedAt ?: there.updatedAt, serverContentHash = op.serverContentHash ?: there.contentHash), local!!.file, game, OVERWRITTEN)
                    continue
                }
                if (auto && op.action in setOf("download", "delete") && op.romId in installedIds && playing(op.romId)) {
                    same++
                    left++
                    if (op.action == "download") errors += "$game: RomM's newer save waits until you leave the game"
                    continue
                }
                // The emulator may have written the save since it was read: leave it for the next sync.
                if (local != null && op.action in setOf("upload", "download", "delete") && hashOf(local.file) != localHash) throw ChangedMeanwhile()
                when (op.action) {
                    "upload" -> {
                        if (local == null) { same++; continue }
                        // Sent a save it has in this slot already, RomM makes that one the newest again, whichever core's it is: for
                        // another core that's its old save back. Told to overwrite, RomM adds this one as this core's own.
                        val anothers = romms.any { it.romId == local.romId && it.slot == local.slot && it.contentHash != null && it.contentHash.equals(localHash, true) && it.emulator != local.emulator }
                        val dto = upload(api, local.romId, local.file, local.emulator, local.slot, deviceId, localHash, sessionId, overwrite = anothers, isCancelled)
                        romms += dto
                        remember(SaveRecord(local.file.path, local.romId, local.emulator, local.slot, localHash, clock(), dto.id, dto.contentHash))
                        use.settled(local.file)
                        up++
                    }
                    "download" -> {
                        if (op.romId !in installedIds) { same++; continue }
                        val saveId = op.saveId ?: throw IOException("RomM didn't say which save")
                        val dest = local?.file ?: target ?: throw IOException("no Save Folder to put it in")
                        if (local == null && dest.exists() && !emptyFolder(dest)) {
                            if (!occupied) { remember(SaveRecord(dest.path, op.romId, emulatorOf(dest, op.emulator), op.slot ?: SLOT, op.serverContentHash, clock(), saveId, op.serverContentHash), later = true); same++ }
                            else conflict(op, dest, game, "A save named ${dest.name} is already here, but isn't matched to this game")
                            continue
                        }
                        val h = download(api, saveId, dest, deviceId, sessionId, op.serverUpdatedAt, folder = format != null, isCancelled, mayErase = false, unchangedFrom = Local(localHash))
                        remember(SaveRecord(dest.path, op.romId, emulatorOf(dest, op.emulator), op.slot ?: SLOT, h, clock(), saveId, op.serverContentHash, replaced = localHash))
                        down++
                    }
                    "conflict" -> conflict(op, local?.file ?: target, game, op.reason.ifBlank { "RomM couldn't tell which is newer" })
                    "delete" -> {
                        val f = local?.file
                        if (f == null) { same++; continue }
                        // A save folder is the app's: it stays, whatever RomM did with its copy.
                        if (local.folder != null) { same++; errors += "$game: RomM no longer has this save; kept ${local.folder.app}'s save folder"; continue }
                        backup(f, "removed-on-romm")
                        if (!f.delete()) throw IOException("couldn't remove ${f.name}")
                        update(gen) { it.copy(records = it.records - f.path) }
                        del++
                    }
                    else -> {
                        // Already the same: remember that, so the next change on one side isn't taken for a change on both.
                        if (local != null && (op.serverContentHash == null || op.serverContentHash == localHash)) {
                            remember(SaveRecord(local.file.path, local.romId, local.emulator, local.slot, localHash, clock(), op.saveId, op.serverContentHash, replaced = lastSync?.replaced?.takeIf { lastHash == localHash }), later = true)
                            if (lastHash != localHash) use.settled(local.file)
                        }
                        same++
                    }
                }
            } catch (e: ChangedMeanwhile) {
                same++
                errors += "$game: ${e.message}"
            } catch (e: BlankSave) {
                conflict(op, local?.file ?: target, game, BLANK_ON_ROMM)
            } catch (e: RommException) {
                when {
                    e.status == 409 && op.action == "upload" && local != null -> conflict(op, local.file, game, if (lastHash == null) NEVER_SYNCED else "RomM's copy changed since this device last synced")
                    e.status == 403 && op.action == "upload" -> { failed++; errors += "$game: RomM refused the save. Disconnect and sign in again" }
                    else -> { failed++; errors += "$game: ${e.message}" }
                }
            } catch (e: java.util.concurrent.CancellationException) {
                // Cancelled part way through one: what was done before it is still kept and told of.
                dealt -= Triple(op.romId, op.slot, op.emulator)
                if (isCancelled()) break
                throw e
            } catch (e: Exception) {
                failed++
                errors += "$game: ${e.said()}"
            }
        }
        val cutShort = isCancelled()
        var until = up + down + del to failed
        for (n in negotiations.indices.reversed()) {
            val from = before[n] ?: until
            runCatching { api.completeSession(negotiations[n].sessionId, until.first - from.first, until.second - from.second) }
            until = from
        }
        if (plan != null) {
            // A cancelled preview leaves everything as it was.
            if (!isCancelled()) update(gen) { it.copy(waiting = waiting.values.toList()) }
            return SaveReport(unmatched = unmatched.size, waiting = waiting.size)
        }
        // A sync that ran to the end replaces the conflicts (settled ones don't come back; open ones are found again).
        // A cancelled one leaves those it didn't get to.
        update(gen) { it.copy(waiting = waiting.values + if (cutShort) it.waiting.filter { w -> w.romId !in seen } else emptyList(), conflicts = if (isCancelled()) oldConflicts.filter { c -> Triple(c.romId, c.slot, c.emulator) !in dealt } + newConflicts else newConflicts + oldConflicts.filter { c -> held(c.romId, c.emulator) }) }
        return SaveReport(up, down, newConflicts.size, del, same, failed, unmatched.size, errors, waiting.size, left)
    }

    /** One negotiation with RomM, about the games [romIds] and the saves of [emulators], or of any. */
    private class Ask(val saves: List<ClientSave>, val romIds: Set<Int>, val emulators: List<String>?)

    /**
     * What to ask RomM. It goes by one save per game and slot, the newest by any of the emulators named,
     * so [emulators], those with a folder here, are asked about together but for two kinds of games:
     * - With a save here and another emulator's in the same slot, each emulator is asked about by itself.
     *   RomM would compare the one here with the other's, and it would never go up.
     * - With no save here, nor one among [romms] by an emulator with a folder: the RetroArch core that saved
     *   it last is asked about, and gets its folder here.
     */
    private fun asks(scanned: SaveScan, states: List<ClientSave>, installed: List<RemoteGame>, emulators: List<String>, roots: SaveRoots, romms: List<RommSave>): List<Ask> {
        val games = installed.groupBy { it.romId!! }
        if (emulators.isEmpty()) return listOf(Ask(states, games.keys, null))
        val there = romms.filter { it.romId in games && it.slot != null }
        val slots = states.groupBy({ it.romId to it.slot }, { it.emulator })
        val shared = (slots.filter { (_, l) -> l.distinct().size > 1 }.keys.map { it.first } +
            there.filter { s -> s.emulator in emulators && slots[s.romId to s.slot].orEmpty().any { it != null && it != s.emulator } }.map { it.romId }).toSet()
        // Null: a save in no core's folder. None of those RomM has by an emulator is the same as it.
        val each = (emulators + null).mapNotNull { e ->
            val mine = states.filter { it.romId in shared && it.emulator == e }
            if (mine.isEmpty() && (e == null || there.none { it.romId in shared && it.emulator == e })) null else Ask(mine, shared, listOfNotNull(e))
        }
        val served = (scanned.saves.map { it.romId } + scanned.held.map { it.romId } + scanned.folders.map { it.second } + there.filter { it.emulator in emulators }.map { it.romId }).toSet()
        // Where saves are sorted by core, only a core's own folder will do: at the top of another it would be no core's.
        val sorted = roots.cores().isNotEmpty()
        val lacking = there.filter { it.romId !in served && it.emulator in RetroArchCores }
            // Of a save's versions RomM offers the newest, which has to be a file RetroArch reads.
            .groupBy { Triple(it.romId, it.slot, it.emulator) }.values.map { l -> l.maxWith(compareBy({ it.updatedAt }, { it.id })) }
            .filter { s ->
                s.fileName.substringAfterLast('.', "").lowercase() in SAVE_EXTS &&
                    games.getValue(s.romId).any { g -> roots.target(g.folder, s.emulator)?.let { !sorted || it.name.equals(s.emulator, true) } == true }
            }
            .groupBy { it.romId }.mapValues { (_, l) -> l.maxWith(compareBy({ it.updatedAt }, { it.id })).emulator!! }
        val rest = games.keys - shared - lacking.keys
        return buildList {
            if (rest.isNotEmpty()) add(Ask(states.filter { it.romId in rest }, rest, emulators))
            addAll(each)
            lacking.entries.groupBy({ it.value }, { it.key }).forEach { (core, ids) -> add(Ask(emptyList(), ids.toSet(), listOf(core))) }
        }
    }

    /** The emulator a save at [f] counts as when scanned: its core folder, or none at a Save Folder's top; a save folder's is its format's [tag]. */
    private fun emulatorOf(f: File, tag: String? = null): String? =
        if (f.isDirectory) tag else f.parentFile?.let { roots().core(it) }

    /**
     * Where Save Sync remembers a save: a file by its path; a folder save by its game, format and
     * slot, as its app's folder can be set to another place.
     */
    private fun recordKey(path: String, romId: Int, emulator: String?, slot: String?): String =
        if (SaveFormat.ofTag(emulator) != null) "folder|$romId|${emulator!!.lowercase()}|${slot ?: SLOT}" else path

    /** How a preview names a save folder's app: a Switch game's device save says so. */
    private fun appLabel(f: FolderSave) = if (f.slot == FolderSaves.DEVICE) "${f.app} (device save)" else f.app

    private fun emptyFolder(f: File) = f.isDirectory && FolderSaves.files(f).isEmpty()

    /** RomM Sync's hash of a save file, or of a save folder (as of its zip). */
    private fun hashOf(f: File): String? = use.ours(f) { if (f.isDirectory) FolderSaves.hash(f) else contentHash(f) }

    /** Uploads a save file, or a save folder as a zip of it. */
    private fun upload(api: RommClient, romId: Int, f: File, emulator: String?, slot: String?, deviceId: String?, hash: String?, sessionId: Int?, overwrite: Boolean, isCancelled: () -> Boolean): RommSave = use.ours(f) {
        if (!f.isDirectory) return@ours api.uploadSave(romId, f, emulator, slot, deviceId, hash, sessionId, overwrite, isCancelled)
        val format = SaveFormat.ofTag(emulator) ?: throw IOException("${f.name} is a folder of no known save format")
        val name = FolderSave(f, "", format, f.name.substringBefore('_').uppercase(), slot ?: SLOT).fileName
        val zip = File(File(staging, "up-${System.nanoTime()}"), name)
        try {
            FolderSaves.zip(f, zip, isCancelled)
            api.uploadSave(romId, zip, emulator, slot, deviceId, hash, sessionId, overwrite, isCancelled)
        } finally {
            zip.delete(); zip.parentFile?.delete()
        }
    }

    /** Where a save this device doesn't have goes: the game's name, in the emulator's (core's) Save Folder. */
    private fun target(op: SyncOp, installed: List<RemoteGame>): File? {
        val g = installed.firstOrNull { it.romId == op.romId } ?: return null
        val base = bases(g).first()
        val ext = op.fileName.substringAfterLast('.', "srm").lowercase()
        // Only plain save files: a zipped save (several files) isn't something RetroArch reads.
        if (ext !in SAVE_EXTS) return null
        val roots = roots()
        val emu = op.emulator?.takeIf { RommPlatforms.validName(it) }
        if (op.emulator != null && emu == null) return null
        val dir = roots.target(g.folder, emu) ?: return null
        val name = "$base.$ext"
        if (!RommPlatforms.validName(name)) return null
        val f = File(dir, name)
        // Never outside the Save Folders, whatever RomM's names say.
        if (roots.of(g.folder).none { r -> f.canonicalPath.startsWith(r.canonicalPath + File.separator) }) return null
        return f
    }

    /** RomM's save turned out blank, and would have replaced one that isn't. */
    private class BlankSave : IOException(BLANK_ON_ROMM)

    /** The save here was written while a sync was at it. */
    private class ChangedMeanwhile : IOException("changed during the sync; syncs next time")

    /** Whether RomM's save [saveId] is blank, going by the file itself: a clock in it makes each one's hash its own. No if it can't be read. */
    private fun blankOnRomm(api: RommClient, saveId: Int, isCancelled: () -> Boolean): Boolean {
        staging.mkdirs()
        val f = File(staging, "look-${System.nanoTime()}.sav")
        return try {
            // Without the device's id: RomM isn't to take it for synced here.
            api.downloadSave(saveId, null, null, f, isCancelled)
            SaveFiles.isBlank(f)
        } catch (e: IOException) {
            false
        } finally {
            f.delete()
        }
    }

    /**
     * Downloads save [saveId] over [target], backing up what's there. Unless it [mayErase], a blank one doesn't replace one that
     * isn't ([BlankSave]); nor does it one written here meanwhile, going by [unchangedFrom] ([ChangedMeanwhile]).
     * Returns the new file's hash. Cancelled part way, [target] is as it was.
     */
    private fun download(api: RommClient, saveId: Int, target: File, deviceId: String?, sessionId: Int?, serverUpdatedAt: String?, folder: Boolean, isCancelled: () -> Boolean, mayErase: Boolean = true, unchangedFrom: Local? = null): String? {
        /** The last thing before it's replaced: the download can take long, and so can the backup of a big folder. */
        fun makeWay() {
            fun there() = if (target.isDirectory) !emptyFolder(target) else target.exists()
            fun check() { if (unchangedFrom != null && (if (there()) hashOf(target) ?: "" else null) != unchangedFrom.hash) throw ChangedMeanwhile() }
            check()
            if (there()) { backup(target, "before-download"); check() }
        }
        if (folder) {
            // A save folder: RomM's zip of it replaces what's in it, after a backup.
            staging.mkdirs()
            val zip = File(staging, "down-${System.nanoTime()}.zip")
            try {
                api.downloadSave(saveId, deviceId, sessionId, zip, isCancelled)
                if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                use.ours(target) {
                    writing(target) { FolderSaves.replaceFrom(zip, target, isCancelled = isCancelled, ready = ::makeWay) }
                    // Dated now, not as the zip had them: it's this device's newest copy.
                    val now = clock()
                    FolderSaves.files(target).values.forEach { it.setLastModified(now) }
                }
            } finally {
                zip.delete()
            }
        } else {
            target.parentFile?.mkdirs()
            val part = File(target.parentFile, ".${target.name}.part")
            try {
                api.downloadSave(saveId, deviceId, sessionId, part, isCancelled)
                use.ours(target) {
                    if (target.exists() && !mayErase && SaveFiles.isBlank(part) && !SaveFiles.isBlank(target)) throw BlankSave()
                    makeWay()
                    replace(part, target)
                    serverUpdatedAt?.let(::parseTime)?.let { target.setLastModified(it) }
                }
            } finally {
                part.delete()
            }
        }
        use.replaced(target)
        val h = hashOf(target)
        if (deviceId != null) runCatching { api.confirmDownloaded(saveId, deviceId, h) }
        return h
    }

    /** What was here when the sync looked: a save of this [hash], or with null none. */
    private class Local(val hash: String?)

    /** Runs [write] on the save folder [dir]; if its app keeps others from changing it, the error says so in words. */
    private fun writing(dir: File, write: () -> Unit) = try {
        write()
    } catch (e: IOException) {
        // A folder that isn't there yet couldn't be made.
        val within = if (dir.isDirectory) dir else dir.parentFile
        val kept = Regex("EACCES|EPERM|Permission denied|Operation not permitted").containsMatchIn(e.message.orEmpty()) || within?.isDirectory == true && !within.canWrite()
        throw if (kept) IOException(FolderSaves.locked(dir), e) else e
    }

    /**
     * Where a save the user has as a file of type [ext] can go for ROM [romId], as its emulators read it: over the
     * newest one of that type here, else in the platform's Save Folder. Where saves are sorted by core that may be
     * any core's folder, which only the user knows. Empty if the game isn't here or its platform has no folder. Reads storage.
     */
    fun placesFor(report: RemoteReport, romId: Int, ext: String): List<File> {
        if (ext.lowercase() !in SAVE_EXTS) return emptyList()
        val g = report.games.firstOrNull { it.romId == romId && it.here != null } ?: return emptyList()
        scanGame(report, romId).filter { it.folder == null && it.file.extension.equals(ext, true) }.maxByOrNull { it.file.lastModified() }?.let { return listOf(it.file) }
        val name = "${bases(g).first()}.${ext.lowercase()}"
        if (!RommPlatforms.validName(name)) return emptyList()
        val own = roots().of(g.folder)
        val within = own.map { it.path }.toSet()
        return roots().folders().filter { d -> d.path in within || d.parent in within && roots().core(d.parentFile!!) == null }.map { File(it, name) }
    }

    /** Puts what [write] writes at [target], one of [placesFor], as a save. One that's there is backed up first. No sync may be running. */
    fun place(target: File, write: (File) -> Unit) = use.ours(target) {
        val dir = target.parentFile!!
        writing(dir) {
            val part = File(dir, "${FolderSaves.TEMP}add-${target.name}")
            try {
                write(part)
                if (target.exists()) backup(target, "replaced by an added file")
                replace(part, target)
            } finally { part.delete() }
        }
        use.replaced(target)
    }

    /** Copies [file] into the backups folder, under a folder for this moment and reason. */
    fun backup(file: File, reason: String): File = use.ours(file) { SaveBackups.add(backups, file, reason, clock()) }

    /** Deletes backups past the limit. A problem doing so waits for the next sync; it never fails this one. */
    private fun pruneBackups() { runCatching { keepBackups()?.let { SaveBackups.prune(backups, it) } } }


    // ------------------------------------------------------------------ conflicts

    /** Conflict [id], if it's still open and of the RomM connected to now (as it was at [gen]): its ids mean other games on another server. */
    private fun conflict(id: Long, gen: Int): SaveConflict {
        if (!remote.isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        if (_state.value.server != serverKey()) throw IOException("This conflict is from another server or account. Sync again")
        return _state.value.conflicts.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Already settled")
    }

    /** The game conflict [id] is about, if it's still open. */
    private fun gameOf(id: Long): String? = _state.value.conflicts.firstOrNull { it.id == id }?.game

    /** Settles conflict [id] by sending this device's save to RomM (as its newest version), as a Job. */
    fun keepDevice(id: Long): Long {
        val gen = remote.generationNow()
        return jobs.run(RommJobs.SETTLE_SAVE, subject = gameOf(id), lane = Lane.SYNC) { keepDeviceNow(id, gen, ::isCancelled) }
    }

    /** Checks that conflict [c] can be settled now: that its save is still where an app plays from, and none is in the middle of writing it. */
    private fun checkSettles(c: SaveConflict) {
        val dir = c.localPath?.let(::File) ?: return
        val format = SaveFormat.ofTag(c.emulator)
        if (format == null) {
            if (!roots().stillUsed(dir, c.romId, remote.report.value)) throw IOException("The save folder changed. Sync again")
            return
        }
        val apps = appFolders()
        val now = FolderSaves.find(apps).filter { it.format == format && dir.name.uppercase().startsWith(it.id) }
        // It may be one the game doesn't have yet, beside another of its saves.
        val here = now.any { s -> s.dir.path == dir.path || listOf(SLOT, FolderSaves.DEVICE, c.slot ?: SLOT).any { FolderSaves.sibling(s, it)?.path == dir.path } }
        if (now.count { it.slot == (c.slot ?: SLOT) && !emptyFolder(it.dir) } > 1) throw IOException("This game has separate saves. Set your emulators to save in one folder.")
        if (!here || format in apps.missing() || now.any { it.held != null }) throw IOException("The save folder changed or can't be checked. Sync again")
    }

    private fun keepDeviceNow(id: Long, gen: Int, isCancelled: () -> Boolean): String {
        val c = conflict(id, gen)
        checkSettles(c)
        if (c.saveId == null && c.localPath == null) throw IOException("Nothing to send")
        val f = c.localPath?.let(::File)?.takeIf { it.isFile || (it.isDirectory && !emptyFolder(it)) } ?: throw IOException("This device has no save of ${c.game} to keep")
        val api = remote.client(gen)
        val h = hashOf(f)
        val emu = emulatorOf(f, c.emulator)
        val dto = upload(api, c.romId, f, emu, c.slot, device(api), h, null, overwrite = true, isCancelled)
        update(gen) { s -> s.copy(records = s.records + (recordKey(f.path, c.romId, emu, c.slot) to SaveRecord(f.path, c.romId, emu, c.slot ?: SLOT, h, clock(), dto.id, dto.contentHash)), conflicts = s.conflicts.filter { it.id != id }) }
        use.settled(f)
        return "Sent this device's save of ${c.game} to RomM"
    }

    /** Settles conflict [id] by taking RomM's save (backing up this device's), as a Job. */
    fun keepRomm(id: Long): Long {
        val gen = remote.generationNow()
        return jobs.run(RommJobs.SETTLE_SAVE, subject = gameOf(id), lane = Lane.SYNC) { keepRommNow(id, gen, ::isCancelled) }
    }

    private fun keepRommNow(id: Long, gen: Int, isCancelled: () -> Boolean): String {
        val c = conflict(id, gen)
        checkSettles(c)
        val api = remote.client(gen)
        val found = if (c.saveId != null) null else api.saves(c.romId).filter { it.slot == c.slot && (c.emulator == null || it.emulator == c.emulator) }.maxByOrNull { it.updatedAt }
        val saveId = c.saveId ?: found?.id ?: throw IOException("RomM has no copy of this save")
        val target = c.localPath?.let(::File) ?: throw IOException("Nowhere to put it on this device")
        val before = target.takeIf { it.exists() }?.let(::hashOf)
        val h = download(api, saveId, target, device(api), null, c.serverUpdatedAt, folder = SaveFormat.ofTag(c.emulator) != null, isCancelled)
        val emu = emulatorOf(target, c.emulator)
        update(gen) { s -> s.copy(records = s.records + (recordKey(target.path, c.romId, emu, c.slot) to SaveRecord(target.path, c.romId, emu, c.slot ?: SLOT, h, clock(), saveId, c.rommHash ?: found?.contentHash, replaced = before?.takeIf { it != h })), conflicts = s.conflicts.filter { it.id != id }) }
        pruneBackups()
        return "Downloaded RomM's save of ${c.game}. The old one is backed up"
    }

    companion object {
        /** What the saves of Android games themselves have for an emulator on RomM. Save Sync leaves them alone. */
        const val ANDROID_APP = "android-app"

        /** Moves [part] over [target] in one step where the storage can, so being stopped midway doesn't leave the game with no save. */
        internal fun replace(part: File, target: File) {
            if (part.renameTo(target)) return
            if (target.exists() && !target.delete()) throw IOException("couldn't replace ${target.name}")
            if (!part.renameTo(target)) throw IOException("couldn't write ${target.name}")
        }

        /** The names, in lower case, that saves of ROM [romId]'s games here go by. */
        internal fun namesOf(report: RemoteReport, romId: Int): Set<String> =
            report.games.filter { it.here != null && it.romId == romId }.flatMap(::bases).map { it.lowercase() }.toSet()

        /** Base names a game's saves take: RetroArch names them after the content it opened. */
        internal fun bases(g: RemoteGame): Set<String> {
            val out = LinkedHashSet<String>()
            if (g.isDir) {
                out += g.name.removeSuffix(".m3u").removeSuffix(".M3U")
                File(g.path!!).listFiles()?.filter { it.isFile && it.extension.lowercase() in setOf("m3u", "cue", "gdi", "chd", "ccd") }?.forEach { out += it.nameWithoutExtension }
            } else out += if (g.path != null) g.name.substringBeforeLast('.') else Titles.stripExtension(g.name)
            // Only a known extension comes off RomM's name: "Dr. Mario" is a folder, not "Dr" + ".Mario".
            g.remoteName?.let { out += Titles.stripExtension(it) }
            return out
        }

        const val LABEL = "Syncing saves"
        /** Why a save (or state) waits that this device has no sync of to compare with. */
        internal const val NEVER_SYNCED = "Different here and on RomM, and never synced before"
        internal const val BLANK_ON_ROMM = "RomM's save is blank, this device's isn't"
        internal const val OVERWRITTEN = "The game was open when RomM's save came, and saved over it"
        internal const val BLANK_HERE = "This device's save is blank, RomM's isn't"
        /** RomM Sync's slot name, so its uploads line up. */
        const val SLOT = "autosave"
        /** Save files (not save states, which aren't synced). */
        val SAVE_EXTS = SaveFiles.EXTS

        private fun rank(ext: String) = when (ext.lowercase()) {
            "srm", "sav", "dsv", "mcr", "mcd", "eep", "fla", "sra" -> 0
            "rtc" -> 2
            else -> 1
        }

        /**
         * Whether following RomM's [action] would lose progress made on the other side: RomM picks
         * by time alone, so this device remembers the hash it last synced. If both sides moved away
         * from it, the user decides. [rommHash] is RomM's own hash of what was last synced, which
         * can differ from this app's of the same files.
         */
        fun bothChanged(action: String, hasLocal: Boolean, localHash: String?, lastHash: String?, serverHash: String?, rommHash: String? = null): Boolean {
            // An unreadable save (no hash) counts as changed: nothing is overwritten on a guess.
            val localChanged = hasLocal && (localHash == null || localHash != lastHash)
            return when (action) {
                // Would overwrite the local file: safe only if it's still what was last synced (or equal anyway).
                "download" -> localChanged && localHash != serverHash
                // Would replace RomM's latest: safe only if that's still what was last synced.
                "upload" -> serverHash != null && serverHash != localHash && serverHash != lastHash && serverHash != rommHash
                // Would delete the local file: safe only if it wasn't played since.
                "delete" -> localChanged
                else -> false
            }
        }

        /**
         * [op], unless what RomM asks for rests on this device having a save it never got: RomM took
         * a download for done once it had begun, also when it then failed. RomM's copy differing from
         * one here that wasn't touched since [last] is one to bring here; with no sync of it to go
         * by, the user decides. A copy of RomM's already dealt with (its hash is remembered) isn't.
         *
         * Nor is RomM's copy newer if it's still the one last synced and only the save here changed: this
         * device's clock is behind then, or RomM goes by a time that didn't change.
         */
        internal fun corrected(op: SyncOp, localHash: String?, last: SaveRecord?): SyncOp {
            val romms = op.serverContentHash
            if (op.action in setOf("download", "no_op") && last?.hash != null && localHash != null && localHash != last.hash && (last.saveId == null || op.saveId == null || op.saveId == last.saveId) && romms != null && romms != localHash && (romms == last.hash || romms == last.rommHash))
                return op.copy(action = "upload", reason = "This device's copy is newer than RomM's")
            if (op.action !in setOf("no_op", "upload") || localHash == null || romms == null || op.saveId == null || romms == localHash || romms == last?.rommHash) return op
            return when {
                last?.hash == localHash -> op.copy(action = "download", reason = "RomM's copy is newer than this device's")
                op.action == "no_op" -> op.copy(action = "conflict", reason = if (last?.hash == null) NEVER_SYNCED else "Changed on this device and on RomM since the last sync")
                else -> op
            }
        }

        /** RomM Sync's save hash: MD5 of the file, or of a zip's sorted entry names and MD5s. */
        fun contentHash(file: File): String? = runCatching {
            if (file.extension.equals("zip", true)) {
                ZipFile(file).use { zf ->
                    val names = zf.entries().asSequence().map { it.name }.filter { !it.endsWith("/") }.sorted().toList()
                    val lines = names.map { n -> "$n:${md5(zf.getInputStream(zf.getEntry(n)))}" }
                    hex(MessageDigest.getInstance("MD5").digest(lines.joinToString("\n").toByteArray()))
                }
            } else file.inputStream().use(::md5)
        }.getOrNull()

        private fun md5(input: java.io.InputStream): String {
            val d = MessageDigest.getInstance("MD5")
            val buf = ByteArray(64 * 1024)
            while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) }
            return hex(d.digest())
        }

        private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

        fun parseTime(s: String): Long? = runCatching { OffsetDateTime.parse(s).toInstant().toEpochMilli() }
            .recoverCatching { Instant.parse(s).toEpochMilli() }
            .recoverCatching { Instant.parse(s + "Z").toEpochMilli() }
            .getOrNull()
    }
}
