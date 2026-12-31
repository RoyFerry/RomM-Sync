package app.rommsync.romm

import app.rommsync.jobs.Jobs
import app.rommsync.jobs.Lane
import app.rommsync.jobs.said
import app.rommsync.roms.SaveFiles
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

/** What this device last synced for one local save state. [serverGone]: RomM's copy was deleted there, and this one left alone since. */
@Serializable
data class StateRecord(
    val path: String,
    val romId: Int,
    val emulator: String?,
    val hash: String?,
    val stateId: Int?,
    /** RomM's updated_at for the state when it was last synced: how a change there shows on servers that don't hash states. */
    val serverUpdatedAt: String?,
    val syncedAt: Long,
    val serverGone: Boolean = false,
    /** RomM's name for the state, when it isn't this file's (downloaded from another device's naming). */
    val serverName: String? = null,
)

/** A save state changed here and on RomM since the last sync (or different on both with no sync yet). */
@Serializable
data class StateConflict(
    val id: Long,
    val romId: Int,
    val game: String,
    val stateId: Int,
    val localPath: String,
    val emulator: String?,
    val reason: String,
    val serverUpdatedAt: String?,
    val at: Long,
    /** RomM's name for the state. */
    val serverName: String? = null,
)

@Serializable
data class StateSyncState(
    val records: Map<String, StateRecord> = emptyMap(),
    val conflicts: List<StateConflict> = emptyList(),
    val report: SaveReport? = null,
    val at: Long = 0,
    val unmatched: List<UnmatchedSave> = emptyList(),
    /** Which RomM (url|user) this memory is of. */
    val server: String? = null,
)

interface StateStore {
    fun load(): StateSyncState
    fun store(s: StateSyncState)
}

class MemoryStateStore : StateStore {
    @Volatile private var s = StateSyncState()
    override fun load() = s
    override fun store(s: StateSyncState) { this.s = s }
}

/** Kept as JSON in [file], written whole to a temporary file first. */
class FileStateStore(private val file: File) : StateStore {
    private val json = Json { ignoreUnknownKeys = true }
    @Synchronized override fun load(): StateSyncState =
        runCatching { json.decodeFromString<StateSyncState>(file.readText()) }.getOrDefault(StateSyncState())
    @Synchronized override fun store(s: StateSyncState) = writeSynced(file, json.encodeToString(StateSyncState.serializer(), s))
}

/** A save state on the device tied to a RomM ROM. */
data class LocalState(val file: File, val romId: Int, val game: String, val emulator: String?)

/**
 * State Sync: keeps RetroArch's save states (`Game.state`, `Game.state1`, `Game.state.auto`, in
 * the State Folders and their sort-by-core subfolders) and RomM's in agreement. RomM has no sync
 * negotiation for states, so this device decides, from what it remembers of the last sync:
 *
 * - a state only here is uploaded (with RetroArch's thumbnail as its screenshot);
 * - a state only on RomM is downloaded, for a game this device has, into the emulator's folder;
 * - a state changed on one side since the last sync replaces the other side's;
 * - one changed on both (or different on both with no sync yet) is a conflict for the user;
 * - one deleted on either side stays deleted there until the other's changes, and isn't deleted on the other;
 * - one that's empty or cut off doesn't replace another by itself: RomM keeps no older versions of states.
 *
 * A state on both sides is the same state when the ROM, the file name and the core agree: a core's
 * state doesn't load in another. RomM has room for one per ROM and file name, whichever core's (an
 * upload of the same name replaces it), so a second core's goes by a name of its own there, as in
 * `Game [gpSP].state1` (see [nameFor]). Every local state replaced is copied to [backups] first.
 */
class StateSync(
    private val remote: RemoteLibrary,
    /** Folders where emulators keep save states (RetroArch's states/). */
    private val stateFolders: () -> List<File>,
    private val settings: RommSettings,
    private val store: StateStore,
    private val jobs: Jobs,
    private val backups: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /** How many backups of each state to keep, or null for all of them. */
    private val keepBackups: () -> Int? = { null },
    /** Platforms with State Folders of their own, by [app.rommsync.roms.Platforms.system]; none for one that's off. */
    private val platformFolders: () -> Map<String, List<File>> = { emptyMap() },
) : WatchedFiles {
    private val _state = MutableStateFlow(store.load())
    val state: StateFlow<StateSyncState> = _state.asStateFlow()

    /** Whether [state] is ahead of what's stored. */
    private var unstored = false

    /** As in [SaveSync]: with [later], it's stored with the next change that isn't, or by [catchUp]. */
    private fun update(later: Boolean = false, f: (StateSyncState) -> StateSyncState) = synchronized(this) {
        val s = f(_state.value)
        if (later) { if (s !== _state.value) unstored = true } else if (s !== _state.value || unstored) { store.store(s); unstored = false }
        _state.value = s
    }

    private fun catchUp() = update { it }

    /** [update], unless the RomM connection changed since [gen]. */
    private fun update(gen: Int, later: Boolean = false, f: (StateSyncState) -> StateSyncState) = synchronized(this) {
        if (!remote.isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        update(later, f = f)
    }

    /** Changes what's remembered, for tests. */
    internal fun forTest(f: (StateSyncState) -> StateSyncState) = update(f = f)

    private fun roots() = SaveRoots(stateFolders(), platformFolders())

    fun folders(): List<File> = roots().all

    private fun serverKey(): String = "${settings.rommServerId}|${settings.rommUser}"

    val everSynced: Boolean get() = _state.value.at > 0 && _state.value.server == serverKey()

    /** [s], or an empty memory if it's of another RomM (or account): its ids mean other games here. */
    fun ofThisRomm(s: StateSyncState): StateSyncState = if (s.server == serverKey()) s else StateSyncState()

    override fun watchedFiles(): Map<String, FileStamp> = roots().let { r -> r.kept(SaveFiles.states(r.all).map { it.first }) }.associate { it.path to FileStamp(it) }

    override fun watchedFolders(): List<File> = roots().folders()

    override fun isSynced(file: File): Boolean = ofThisRomm(_state.value).records[file.path]?.hash?.let { it == SaveSync.contentHash(file) } == true

    override val syncedAt: Long get() = ofThisRomm(_state.value).at

    override fun newOnRomm(api: RommClient): Set<String> {
        val records = ofThisRomm(_state.value).records.values
        val here = remote.report.value?.games?.filter { it.here != null }?.mapNotNull { it.romId }?.toSet()
        return api.states().filter { here == null || it.romId in here }
            .filterNot { s -> records.any { it.isOf(s) } }
            .map { "${it.id}|${it.updatedAt}|${it.contentHash}" }.toSet()
    }

    /** Whether RomM's [s] is still as it was at this sync of it. */
    private fun StateRecord.isOf(s: RommState) = stateId == s.id && if (s.contentHash != null && hash != null) s.contentHash == hash else s.updatedAt == serverUpdatedAt

    /** States in the State Folders, tied to ROMs by the games in [report] (as Save Sync ties saves). */
    fun scan(report: RemoteReport): Pair<List<LocalState>, List<UnmatchedSave>> = scan(report, null).let { it.first to it.second }

    /** The states of ROM [romId] alone, as [scan] finds them. */
    fun scanGame(report: RemoteReport, romId: Int): List<LocalState> = scan(report, romId).first.filter { it.romId == romId }

    /** With [only], what's found is complete for that ROM and not for others. Last come the [key]s of those there are unclear copies of. */
    private fun scan(report: RemoteReport, only: Int?): Triple<List<LocalState>, List<UnmatchedSave>, Set<String>> {
        val roots = roots()
        val files = roots.kept(SaveFiles.states(roots.all).map { it.first }).let { l -> if (only == null) l else SaveSync.namesOf(report, only).let { names -> l.filter { SaveFiles.stateBase(it.name)?.lowercase() in names } } }
        val index = HashMap<String, MutableList<RemoteGame>>()
        // Every game's, also for one ROM: a state that fits two is neither's.
        if (files.isNotEmpty()) for (g in report.games.filter { it.here != null }) {
            for (b in SaveSync.bases(g)) index.getOrPut(b.lowercase()) { ArrayList() }.let { l -> if (l.none { it.here == g.here }) l += g }
        }
        val found = ArrayList<LocalState>()
        val unmatched = ArrayList<UnmatchedSave>()
        for (f in files) {
            val base = SaveFiles.stateBase(f.name) ?: continue
            val named = index[base.lowercase()].orEmpty()
            val hits = roots.candidates(f, named)
            when {
                // Its game's platform has another folder, or none.
                named.isNotEmpty() && hits.none { roots.takes(it, f) } -> Unit
                hits.isEmpty() -> unmatched += UnmatchedSave(f.path, "No game in the Library is named \"$base\"")
                hits.size > 1 -> unmatched += UnmatchedSave(f.path, "Fits ${hits.size} games: ${hits.joinToString { "${it.folder}/${it.name}" }}")
                hits[0].romId == null -> unmatched += UnmatchedSave(f.path, "${hits[0].folder}/${hits[0].name} isn't on RomM")
                else -> found += LocalState(f, hits[0].romId!!, hits[0].name, roots.core(f.parentFile!!))
            }
        }
        // The same name twice for a core (in two State Folders), or for one that isn't known: which is which would be a guess.
        val (single, several) = found.groupBy { key(it.romId, it.file.name) }.values.partition(::toldApart)
        several.flatten().forEach { s -> unmatched += UnmatchedSave(s.file.path, "Several copies of ${s.file.name} for ${s.game}") }
        return Triple(single.flatten(), unmatched, several.map { l -> key(l[0].romId, l[0].file.name) }.toSet())
    }

    /** Syncs save states with RomM as a Job; one already waiting or running is returned instead. [auto] and [comparedMs] are as in [SaveSync.sync]. */
    @Synchronized
    fun sync(auto: Boolean = false, comparedMs: Long = 60_000): Long {
        jobs.list.value.firstOrNull { it.label == LABEL && (it.state == "waiting" || it.state == "running") }?.let { return it.id }
        return jobs.run(LABEL, auto = auto, lane = Lane.SYNC) {
            val gen = remote.generationNow()
            // Usually queued right behind Save Sync, which has just compared: that one will do.
            val report = remote.recentReport(this, maxAgeMs = comparedMs)
            val r = try { syncNow(this, report, gen) } finally { runCatching { catchUp() } }
            pruneBackups()
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled. Finished changes are kept")
            if (r.failed > 0 && r.uploaded + r.downloaded == 0) {
                update(gen) { it.copy(report = r) }
                throw IOException(r.outcome())
            }
            update(gen) { it.copy(report = r, at = clock()) }
            if (r.failed > 0 || r.conflicts > 0) warn()
            r.outcome().replace("Saves are", "Save states are")
        }
    }

    private fun syncNow(p: Jobs.Progress, report: RemoteReport, gen: Int): SaveReport {
        val isCancelled = p::isCancelled
        p.step("Checking save states on this device")
        // The comparison before this left the bar full.
        p.progress(0, -1)
        val api = remote.client()
        if (_state.value.server != serverKey()) update(gen) { StateSyncState(server = serverKey()) }
        val (locals, unmatched, unclear) = scan(report, null)
        update(gen) { it.copy(unmatched = unmatched) }
        val installed = report.games.filter { it.here != null && it.romId != null }
        if (installed.isEmpty()) throw IllegalStateException("No games in common with RomM yet. Compare first")
        val installedIds = installed.mapNotNull { it.romId }.toSet()
        val server = api.states(installedIds).filter { it.romId in installedIds }
        val deviceId = settings.rommDeviceId
        // A file that's another ROM's now (a game added to RomM anew, say) was never synced for this one.
        val roms = locals.associate { it.file.path to it.romId }
        fun known() = _state.value.records.filter { (path, r) -> roms[path].let { it == null || it == r.romId } }
        val records0 = known()

        val (localApart, localSeveral) = locals.groupBy { l -> key(l.romId, records0[l.file.path]?.let { r -> r.serverName?.let { plainName(it, l.emulator ?: r.emulator) } } ?: l.file.name) }.entries.partition { toldApart(it.value) }
        val notSynced = ArrayList(unmatched)
        localSeveral.flatMap { it.value }.forEach { l -> notSynced += UnmatchedSave(l.file.path, "Several states here are RomM's ${l.file.name} for ${l.game}") }
        val pairs = pairs(localApart.associate { it.toPair() }, unclear + localSeveral.map { it.key }, server, records0)
        /** The names RomM has a state by: another of the same would replace it. */
        val taken = server.map { key(it.romId, it.fileName) }.toHashSet()
        val records = known()
        val conflicts = ArrayList<StateConflict>()
        val visited = HashSet<String>()
        var up = 0; var down = 0; var same = 0; var failed = 0
        val errors = ArrayList<String>()
        val away = roots().away(report)
        for (dir in away.values.distinctBy { it.path }) {
            failed++
            errors += "Some states skipped: ${dir.path} is missing. Check the SD card, or the folder in Settings."
        }
        /** One that says nothing new keeps its time, as most of a sync's are the same as before. With [later], a sync's are stored together. */
        fun remember(r: StateRecord, later: Boolean = false) = update(gen, later) {
            val key = r.path
            if (it.records[key]?.copy(syncedAt = r.syncedAt) == r) it else it.copy(records = it.records + (key to r))
        }
        /** [f] may be being written by now: RomM would get half of it, in place of the only copy it keeps. */
        fun unchanged(f: File, hash: String) { if (SaveSync.contentHash(f) != hash) throw IOException("${f.name} changed here during the sync; it syncs next time") }
        fun conflict(l: LocalState, s: RommState, reason: String) {
            conflicts += StateConflict(clock() * 1000 + conflicts.size, l.romId, l.game, s.id, l.file.path, l.emulator ?: s.emulator, reason, s.updatedAt, clock(), s.fileName)
        }

        for ((i, pair) in pairs.withIndex()) {
            if (isCancelled()) break
            if (pairs.size > 1) p.progress(i.toLong(), pairs.size.toLong())
            val (l, s) = pair
            if ((l?.romId ?: s?.romId) in away) continue
            l?.let { visited += it.file.path }
            val game = l?.game ?: installed.firstOrNull { it.romId == s?.romId }?.name ?: s?.fileName.orEmpty()
            p.step("Syncing $game")
            try {
                if (l != null) {
                    val h = SaveSync.contentHash(l.file) ?: throw IOException("couldn't read ${l.file.name}")
                    val rec = records[l.file.path]
                    /** In no core's folder, it's of the core RomM said when it was last synced. */
                    val core = l.emulator ?: s?.emulator ?: rec?.emulator
                    val localChanged = rec == null || rec.hash != h
                    // One that's another core's now wasn't deleted: this one's place was taken.
                    val gone = rec?.stateId != null && server.none { it.id == rec.stateId }
                    when {
                        s == null -> when {
                            // Deleted on RomM, not played here since: stays deleted there.
                            rec != null && gone && !localChanged -> { remember(rec.copy(serverGone = true), later = true); same++ }
                            rec?.serverGone == true && rec.stateId == null && !localChanged -> same++
                            SaveFiles.isBrokenState(l.file) -> { same++; errors += "$game: ${l.file.name} is empty or cut off, so it wasn't sent" }
                            else -> {
                                val name = nameFor(l.file.name, core) { key(l.romId, it) in taken } ?: throw IOException("RomM has another state named ${l.file.name}")
                                // One another device sent under that name since the list was read would be replaced.
                                if (api.states(listOf(l.romId)).any { t -> t.romId == l.romId && key(t.romId, t.fileName) == key(l.romId, name) }) throw IOException("${l.file.name} changed on RomM during the sync; it syncs next time")
                                unchanged(l.file, h)
                                // Before it's sent: RomM may have got it, also when its answer doesn't come.
                                taken += key(l.romId, name)
                                val dto = api.uploadState(l.romId, l.file, core, deviceId, SaveFiles.stateThumbnail(l.file), name, isCancelled)
                                taken += key(l.romId, dto.fileName)
                                remember(StateRecord(l.file.path, l.romId, core, h.takeIf { SaveSync.contentHash(l.file) == it }, dto.id, dto.updatedAt, clock(), serverName = dto.fileName.takeIf { it != l.file.name }))
                                up++
                            }
                        }
                        s.contentHash != null && s.contentHash == h -> {
                            remember(StateRecord(l.file.path, l.romId, core, h, s.id, s.updatedAt, clock(), serverName = s.fileName.takeIf { it != l.file.name }), later = true); same++
                        }
                        else -> {
                            val serverChanged = rec == null || !rec.isOf(s)
                            when {
                                !localChanged && !serverChanged -> same++
                                !localChanged -> {
                                    download(api, s, l.file, expectHash = h, isCancelled = isCancelled, mayBreak = false)
                                    remember(StateRecord(l.file.path, l.romId, core, SaveSync.contentHash(l.file), s.id, s.updatedAt, clock(), serverName = s.fileName.takeIf { it != l.file.name }))
                                    down++
                                }
                                !serverChanged && SaveFiles.isBrokenState(l.file, s.size) -> conflict(l, s, BROKEN_HERE)
                                !serverChanged -> {
                                    // RomM keeps no older one: what another device sent since the list was read would be gone.
                                    if (api.states(listOf(s.romId)).firstOrNull { it.id == s.id }?.let { it.updatedAt == s.updatedAt && it.contentHash == s.contentHash } != true) throw IOException("${l.file.name} changed on RomM during the sync; it syncs next time")
                                    unchanged(l.file, h)
                                    val dto = api.updateState(s.id, l.file, deviceId, SaveFiles.stateThumbnail(l.file), s.fileName, isCancelled)
                                    remember(StateRecord(l.file.path, l.romId, core, h.takeIf { SaveSync.contentHash(l.file) == it }, dto.id, dto.updatedAt, clock(), serverName = dto.fileName.takeIf { it != l.file.name }))
                                    up++
                                }
                                rec == null -> conflict(l, s, SaveSync.NEVER_SYNCED)
                                else -> conflict(l, s, "Changed on this device and on RomM since the last sync")
                            }
                        }
                    }
                } else if (s != null) {
                    val target = target(s, installed) ?: continue
                    // Synced before and deleted here since: stays deleted here, until it's changed on RomM.
                    if (records.values.any { it.isOf(s) && !File(it.path).exists() }) { same++; continue }
                    if (target.exists()) continue // found by the scan, or not tied to this game: never overwritten here
                    download(api, s, target, expectHash = null, isCancelled = isCancelled, isNew = true)
                    remember(StateRecord(target.path, s.romId, s.emulator, SaveSync.contentHash(target), s.id, s.updatedAt, clock(), serverName = s.fileName.takeIf { it != target.name }))
                    down++
                }
            } catch (e: BrokenState) {
                conflict(l!!, s!!, BROKEN_ON_ROMM)
            } catch (e: java.util.concurrent.CancellationException) {
                // Cancelled part way through one: what was done before it is still kept and told of.
                if (isCancelled()) { l?.let { visited -= it.file.path }; break }
                throw e
            } catch (e: Exception) {
                failed++
                errors += "$game: ${e.said()}"
            }
        }
        update(gen) { st ->
            // A sync stopped part way keeps the conflicts it didn't get to.
            val kept = if (isCancelled()) st.conflicts.filter { it.localPath !in visited && conflicts.none { c -> c.localPath == it.localPath } } else st.conflicts.filter { it.romId in away }
            st.copy(conflicts = kept + conflicts, unmatched = notSynced)
        }
        return SaveReport(up, down, conflicts.size, 0, same, failed, notSynced.size, errors)
    }

    /** Where a state this device lacks goes: in the emulator's (core's) State Folder, named after the game. */
    private fun target(s: RommState, installed: List<RemoteGame>): File? {
        val g = installed.firstOrNull { it.romId == s.romId } ?: return null
        val suffix = SaveFiles.stateBase(s.fileName)?.let { s.fileName.substring(it.length) } ?: return null
        val name = SaveSync.bases(g).first() + suffix
        if (!RommPlatforms.validName(name)) return null
        val roots = roots()
        val named = s.emulator?.takeIf { it.isNotBlank() }
        val emu = named?.takeIf { RommPlatforms.validName(it) }
        if (named != null && emu == null) return null
        val dir = roots.target(g.folder, emu) ?: return null
        val f = File(dir, name)
        if (roots.of(g.folder).none { r -> f.canonicalPath.startsWith(r.canonicalPath + File.separator) }) return null
        return f
    }

    /**
     * Downloads [s] over [target], backing up what's there. With [expectHash], [target] is replaced only
     * if it still has that content, and with [isNew] only if there's none: a state saved while the sync ran isn't written over. Unless it [mayBreak],
     * one that's empty or cut off doesn't replace one that isn't ([BrokenState]).
     */
    private fun download(api: RommClient, s: RommState, target: File, expectHash: String?, isCancelled: () -> Boolean, mayBreak: Boolean = true, isNew: Boolean = false) {
        target.parentFile?.mkdirs()
        val part = File(target.parentFile, ".${target.name}.part")
        try {
            api.downloadState(s.id, part, isCancelled)
            if (!mayBreak && target.exists() && SaveFiles.isBrokenState(part, target.length()) && !SaveFiles.isBrokenState(target)) throw BrokenState()
            if (isNew && target.exists() || expectHash != null && SaveSync.contentHash(target) != expectHash) throw IOException("${target.name} changed here during the sync; it syncs next time")
            if (target.exists()) SaveBackups.add(backups, target, "state-before-download", clock())
            SaveSync.replace(part, target)
        } finally {
            part.delete()
        }
        SaveSync.parseTime(s.updatedAt)?.let { target.setLastModified(it) }
    }

    /** RomM's state turned out empty or cut off, and would have replaced one that isn't. */
    private class BrokenState : IOException(BROKEN_ON_ROMM)

    /** Deletes backups past the limit. A problem doing so waits for the next sync; it never fails this one. */
    private fun pruneBackups() { runCatching { keepBackups()?.let { SaveBackups.prune(backups, it) } } }

    /** Conflict [id], if it's still open and of the RomM connected to now (as it was at [gen]): its ids mean other states on another server. */
    private fun conflict(id: Long, gen: Int): StateConflict {
        if (!remote.isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        if (_state.value.server != serverKey()) throw IOException("This conflict is from another server or account. Sync again")
        val c = _state.value.conflicts.firstOrNull { it.id == id } ?: throw IllegalArgumentException("Already settled")
        if (!roots().stillUsed(File(c.localPath), c.romId, remote.report.value)) throw IOException("The state folder changed. Sync again")
        return c
    }

    /** The game conflict [id] is about, if it's still open. */
    private fun gameOf(id: Long): String? = _state.value.conflicts.firstOrNull { it.id == id }?.game

    /** Settles conflict [id] by sending this device's state to RomM in place of its copy, as a Job. */
    fun keepDevice(id: Long): Long {
        val gen = remote.generationNow()
        return jobs.run(RommJobs.SETTLE_STATE, subject = gameOf(id), lane = Lane.SYNC) { keepDeviceNow(id, gen, ::isCancelled) }
    }

    private fun keepDeviceNow(id: Long, gen: Int, isCancelled: () -> Boolean): String {
        val c = conflict(id, gen)
        val f = File(c.localPath).takeIf { it.isFile } ?: throw IOException("This device has no state of ${c.game} to keep")
        val api = remote.client(gen)
        val h = SaveSync.contentHash(f)
        val dto = api.updateState(c.stateId, f, settings.rommDeviceId, SaveFiles.stateThumbnail(f), c.serverName ?: f.name, isCancelled)
        update(gen) { s -> s.copy(records = s.records + (f.path to StateRecord(f.path, c.romId, c.emulator, h, dto.id, dto.updatedAt, clock(), serverName = dto.fileName.takeIf { it != f.name })), conflicts = s.conflicts.filter { it.id != id }) }
        return "Sent this device's state of ${c.game} to RomM"
    }

    /** Settles conflict [id] by taking RomM's state (backing up this device's), as a Job. */
    fun keepRomm(id: Long): Long {
        val gen = remote.generationNow()
        return jobs.run(RommJobs.SETTLE_STATE, subject = gameOf(id), lane = Lane.SYNC) { keepRommNow(id, gen, ::isCancelled) }
    }

    private fun keepRommNow(id: Long, gen: Int, isCancelled: () -> Boolean): String {
        val c = conflict(id, gen)
        val api = remote.client(gen)
        val s = api.states(listOf(c.romId)).firstOrNull { it.id == c.stateId } ?: throw IOException("RomM has no copy of this state any more")
        val target = File(c.localPath)
        download(api, s, target, expectHash = null, isCancelled = isCancelled)
        update(gen) { st -> st.copy(records = st.records + (target.path to StateRecord(target.path, c.romId, c.emulator, SaveSync.contentHash(target), s.id, s.updatedAt, clock(), serverName = s.fileName.takeIf { it != target.name })), conflicts = st.conflicts.filter { it.id != id }) }
        pruneBackups()
        return "Downloaded RomM's state of ${c.game}. The old one is backed up"
    }

    companion object {
        const val LABEL = "Syncing save states"
        internal const val BROKEN_HERE = "This device's save state is empty or cut off"
        internal const val BROKEN_ON_ROMM = "RomM's save state is empty or cut off, this device's isn't"

        private fun key(romId: Int, fileName: String) = "$romId|${folded(fileName)}"

        private val MARKS = Regex("\\p{M}+")
        /** [name] as RomM's database compares it, to which "Pokémon" is "Pokemon" and "pokemon". */
        internal fun folded(name: String): String =
            java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKD).replace(MARKS, "").lowercase().trimEnd()

        /** Whether states of one name are told apart by their cores: each has one, and no two the same. */
        private fun toldApart(l: List<LocalState>) = l.size == 1 || l.none { it.emulator.isNullOrBlank() } && l.distinctBy { it.emulator!!.lowercase() }.size == l.size

        /** RomM's [fileName] for a state of [emulator] without what [nameFor] added to it. */
        internal fun plainName(fileName: String, emulator: String?): String {
            val base = SaveFiles.stateBase(fileName) ?: return fileName
            val tag = " [${emulator?.takeIf { it.isNotBlank() } ?: return fileName}]"
            return if (base.length > tag.length && base.endsWith(tag, true)) base.dropLast(tag.length) + fileName.substring(base.length) else fileName
        }

        /** What the state [name] of [emulator] is to be called on RomM: the same, or with its core's name if that's [taken]. Null if there's no name for it. */
        internal fun nameFor(name: String, emulator: String?, taken: (String) -> Boolean): String? {
            if (!taken(name)) return name
            val base = SaveFiles.stateBase(name) ?: return null
            val core = emulator?.takeIf { it.isNotBlank() } ?: return null
            return "$base [$core]${name.substring(base.length)}".takeIf { !taken(it) }
        }

        /**
         * The states here, by [key], each with RomM's of the same core if it has one, then those only RomM has. A state in no
         * core's folder, or that RomM knows no core of, could be any core's. RomM's for the games in [unclear] are left out.
         */
        private fun pairs(here: Map<String, List<LocalState>>, unclear: Set<String>, server: List<RommState>, records: Map<String, StateRecord>): List<Pair<LocalState?, RommState?>> {
            val there = server.groupBy { key(it.romId, plainName(it.fileName, it.emulator)) }
                .mapValues { (_, l) -> l.groupBy { it.emulator.orEmpty().trim().lowercase() }.values.map { v -> v.maxBy { it.updatedAt } } }
            return buildList {
                for ((k, locals) in here) {
                    val left = there[k].orEmpty().toMutableList()
                    // RetroArch's own first: of two that are new, that one gets the plain name.
                    for (l in locals.sortedByDescending { it.emulator in RetroArchCores }) {
                        val rec = records[l.file.path]?.takeIf { it.stateId != null }
                        val core = l.emulator?.takeIf { it.isNotBlank() } ?: rec?.emulator?.takeIf { it.isNotBlank() }
                        val name = rec?.serverName ?: l.file.name
                        // One synced before isn't any other's now that RomM's is gone: only one by its name may stand in for it.
                        val s = left.firstOrNull { it.id == rec?.stateId && (l.emulator.isNullOrBlank() || it.emulator.isNullOrBlank() || it.emulator.equals(l.emulator, true)) }
                            ?: core?.let { c -> left.firstOrNull { it.emulator.equals(c, true) } }
                            ?: left.firstOrNull { folded(it.fileName) == folded(name) && (core == null || it.emulator.isNullOrBlank() && locals.size == 1) }
                            ?: left.takeIf { rec == null && core == null }?.maxByOrNull { it.updatedAt }
                        s?.let { left -= it }
                        add(l to s)
                    }
                    // Beside one of an unknown core, another would leave both unclear.
                    if (locals.none { it.emulator.isNullOrBlank() }) left.filter { !it.emulator.isNullOrBlank() }.forEach { add(null to it) }
                }
                for ((k, l) in there) if (k !in here && k !in unclear) {
                    val named = l.filter { !it.emulator.isNullOrBlank() }
                    (named.ifEmpty { l }).forEach { add(null to it) }
                }
            }
        }
    }
}
