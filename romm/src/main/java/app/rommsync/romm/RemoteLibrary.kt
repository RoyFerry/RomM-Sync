package app.rommsync.romm

import app.rommsync.jobs.Jobs
import app.rommsync.jobs.said
import app.rommsync.roms.ArchiveIndex
import app.rommsync.roms.HashCache
import app.rommsync.roms.RomFiles
import app.rommsync.roms.Sizes
import app.rommsync.roms.Hashes
import app.rommsync.roms.RomHashes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.io.File
import java.io.IOException
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Where the app keeps its RomM connection. The token is a long-lived RomM client token. */
interface RommSettings {
    var rommUrl: String?
    var rommToken: String?
    var rommUser: String?
    /** RomM platform slug to Library platform folder, where the user changed it ("" = leave it out). */
    var rommFolders: Map<String, String>
    /** This device's id in RomM (from device authorization, or registered for Save Sync). */
    var rommDeviceId: String?
    /** Whether saves sync by themselves (when the app starts, and every few hours). */
    var saveSyncAuto: Boolean
    /** A stable id for this device in RomM's device authorization. */
    val rommClientId: String

    /**
     * Whether [a] and [b] are addresses of the same RomM server (one at home, one over a VPN, say):
     * connecting at the other then keeps the platform pairings, the device and Save Sync's memory.
     */
    fun sameServer(a: String?, b: String?): Boolean = a == b

    /** Which server Save Sync's memory is of: the same whichever of its addresses is in use. */
    val rommServerId: String? get() = rommUrl
}

/** The connection as both UIs show it. */
@Serializable
data class RommConnection(
    val url: String? = null,
    val user: String? = null,
    val connected: Boolean = false,
    /** While waiting for the user to approve this device in RomM. */
    val pairing: RommPairing? = null,
    val error: String? = null,
)

@Serializable data class RommPairing(val code: String, val verifyUrl: String, val expiresAt: Long)

/** A RomM platform and the Library folder it's paired with. */
@Serializable
data class RemotePlatform(
    val id: Int,
    val slug: String,
    val name: String,
    val roms: Int,
    val folder: String? = null,
    /** False when the user chose [folder]. */
    val guessed: Boolean = true,
    val both: Int = 0,
    val deviceOnly: Int = 0,
    val remoteOnly: Int = 0,
    /** Whether RetroAchievements has it. */
    val achievements: Boolean = false,
)

/**
 * One game in the comparison: on both sides ([path] and [romId]), only on the device, or only
 * on RomM. [path] is the file or folder's full path; [pairedBy] says how the two were matched.
 * [recomp] is the copy of it rebuilt to run by itself, where that's all of it on the device: it's
 * played here then, and has its saves here, but there's no file of the game itself. [loose] are the
 * paths of its updates, DLC and recomps lying among the platform's games here.
 */
@Serializable
data class RemoteGame(
    val folder: String,
    val platformId: Int? = null,
    val name: String,
    val path: String? = null,
    val size: Long = 0,
    val isDir: Boolean = false,
    val romId: Int? = null,
    val remoteName: String? = null,
    val remoteSize: Long = 0,
    val pairedBy: String? = null,
    val recomp: String? = null,
    val loose: List<String> = emptyList(),
    /** Whether its files here are the same as RomM's, for one with files on both sides. */
    val check: FileCheck? = null,
) {
    /** What tells it from the others: its ROM's id, else its path. */
    val key: String get() = if (romId != null) "r$romId" else "d$path"

    /** What the game is played from on the device, if it's there. */
    val here: String? get() = path ?: recomp
}

/** A Library platform folder with no RomM platform to push to. */
@Serializable data class UnpairedFolder(
    val folder: String,
    val games: Int,
    /** Whether RomM can be given a platform for it under its own name (no spaces or punctuation). */
    val addable: Boolean = true,
)

@Serializable
data class RemoteReport(
    val at: Long,
    val platforms: List<RemotePlatform>,
    val games: List<RemoteGame>,
    val unpairedFolders: List<UnpairedFolder>,
)

/** This with the games only on RomM that [recomps] (by ROM id) has a recomp of counted as on both sides. */
internal fun RemoteReport.withRecomps(recomps: Map<Int, String>): RemoteReport {
    fun of(g: RemoteGame) = if (g.path == null) recomps[g.romId] else null
    val more = games.filter { of(it) != null }.groupingBy { it.platformId }.eachCount()
    if (more.isEmpty()) return this
    return copy(
        platforms = platforms.map { p -> (more[p.id] ?: 0).let { p.copy(both = p.both + it, remoteOnly = p.remoteOnly - it) } },
        games = games.map { g -> of(g)?.let { g.copy(recomp = it) } ?: g },
    )
}

/** This with the files [loose] names (by path) no longer games of their own, but with the game whose [RemoteGame.key] it gives. */
internal fun RemoteReport.withLoose(loose: Map<String, String>): RemoteReport {
    val keys = games.map { it.key }.toSet()
    // Only what's on the device alone, and goes with a game that stays.
    val gone = games.filter { g -> g.romId == null && g.path != null && loose[g.path].let { it != null && it in keys && it.removePrefix("d") !in loose } }
    if (gone.isEmpty()) return this
    val paths = gone.map { it.path!! }.toSet()
    val of = paths.groupBy { loose.getValue(it) }
    val fewer = gone.groupingBy { it.platformId }.eachCount()
    val unpaired = gone.filter { it.platformId == null }.groupingBy { it.folder }.eachCount()
    return copy(
        platforms = platforms.map { p -> p.copy(deviceOnly = p.deviceOnly - (fewer[p.id] ?: 0)) },
        games = games.filter { it.path == null || it.path !in paths }.map { g -> of[g.key]?.let { g.copy(loose = it) } ?: g },
        unpairedFolders = unpairedFolders.map { u -> u.copy(games = u.games - (unpaired[u.folder] ?: 0)) },
    )
}

/**
 * Where pulled ROMs go: see [FolderPullDestination]. Tests have their own.
 */
interface PullDestination {
    /** Why ROM [rom] can't be pulled for [folder] (something of its name is there already), or null. */
    fun refuse(rom: RommRom, folder: String): String?
    /**
     * A folder of its own to download [rom] into first, on the volume it ends up on so moving it
     * into place is quick. It's removed after the pull, unless the connection dropped part way:
     * then the next pull carries on with what's in it.
     */
    fun staging(rom: RommRom, folder: String): File
    /**
     * Moves [got] (a file, or a folder of a ROM's files, named as RomM names the ROM) into
     * place, never over something already there. Returns where it went; throws an IOException
     * saying why it couldn't.
     */
    fun deliver(rom: RommRom, folder: String, got: File): File
    /** After a pull, with everything it delivered. */
    fun delivered(files: List<File>) {}
    /** Removes what pulls the app was stopped in the middle of left behind, but not what can be carried on with ([InterruptedPulls.sweep]). */
    fun sweep() {}
}

/**
 * The RomM Remote Library: connects to the user's RomM server, compares its ROMs with the
 * Library platform by platform, pulls ROMs to the device (to a [PullDestination]) and pushes
 * games RomM lacks to it. Long work runs as Jobs.
 */
class RemoteLibrary(
    private val settings: RommSettings,
    /** Library Roots: folders holding a platform folder per platform. */
    private val roots: () -> List<File>,
    private val destination: PullDestination,
    private val cache: HashCache,
    private val jobs: Jobs,
    /** Where folder games are zipped before they're pushed. */
    private val tempDir: File,
    private val deviceName: String,
    private val version: String,
    private val client: (String, String?) -> RommClient = { url, token -> RommClient(url, token) },
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val clock: () -> Long = System::currentTimeMillis,
    /** Plain files bigger than this aren't hashed just to compare with RomM. */
    private val maxHashBytes: Long = 4L shl 30,
    /** How long a push waits for RomM to finish joining an upload its web server gave up on, checking every [joinPollMs]. */
    private val joinWaitMs: Long = 20 * 60_000L,
    private val joinPollMs: Long = 30_000L,
    /** Whether a game RomM keeps in a folder with its DLC, updates and such is pulled without them, as just its file. */
    private val gamesAlone: Boolean = false,
    /** The recomps on the device of games a comparison found only on RomM, by ROM id. It's also given how to look up a ROM. Reads storage. */
    private val recomps: (RemoteReport, (Int) -> RommRom?) -> Map<Int, String> = { _, _ -> emptyMap() },
    /** The files a comparison took for games that are another's update, DLC or recomp: by path, the [RemoteGame.key] of that game. */
    private val loose: (RemoteReport, (Int) -> RommRom?) -> Map<String, String> = { _, _ -> emptyMap() },
    /** Told of each game sent to RomM: the platform's id and the file's name there. It may not be listed there yet. */
    private val pushed: (Int, String) -> Unit = { _, _ -> },
    private val checks: CheckStore = CheckStore(),
) {
    /** [rom] as it's listed and pulled here. */
    private fun shown(rom: RommRom) = if (gamesAlone) rom.gameAlone() else rom

    private val _connection = MutableStateFlow(stored())
    val connection: StateFlow<RommConnection> = _connection.asStateFlow()
    private val _report = MutableStateFlow<RemoteReport?>(null)
    val report: StateFlow<RemoteReport?> = _report.asStateFlow()

    /** What the last comparison fetched, for pulls (only ROMs it listed can be pulled). */
    @Volatile private var remote: Map<Int, RommRom> = emptyMap()
    /** Local game path to the ROM it's paired with, from the last comparison. */
    @Volatile private var byPath: Map<String, RommRom> = emptyMap()
    /** When a platform pairing last changed: a comparison from before it is out of date. */
    @Volatile private var pairingsChangedAt = 0L
    @Volatile private var platforms: List<RommPlatform> = emptyList()
    @Volatile private var pairingRun: kotlinx.coroutines.Job? = null
    /**
     * Bumped whenever the connection changes (connected, disconnected, a new pairing started).
     * Work begun under an older one (a pairing poll, a comparison) mustn't publish its result.
     */
    private val generation = java.util.concurrent.atomic.AtomicInteger()
    /** Bumped by each pairing started or stopped: a pairing waiting for approval acts only while it's the latest. */
    private val pairings = java.util.concurrent.atomic.AtomicInteger()

    private fun stored() = RommConnection(settings.rommUrl, settings.rommUser, connected = !settings.rommToken.isNullOrBlank() && settings.rommUrl != null)

    private fun api(): RommClient {
        val url = settings.rommUrl ?: throw IllegalStateException("Connect to RomM first")
        val token = settings.rommToken?.takeIf { it.isNotBlank() } ?: throw IllegalStateException("Connect to RomM first")
        return client(url, token)
    }

    /** Leftovers of a pull or push the app was stopped in the middle of. */
    fun sweep() {
        destination.sweep()
        tempDir.listFiles { f -> f.name.startsWith("push") && f.name.endsWith(".zip") }?.forEach { it.delete() }
        File(tempDir, PATCHED).deleteRecursively()
    }

    // ------------------------------------------------------------------ connecting

    /**
     * Starts RomM's device authorization at [url]: RomM shows the user a code to approve in its
     * web UI. Waits for it in the background; [connection] follows along.
     */
    fun startPairing(url: String): RommConnection {
        val was = _connection.value.connected
        val c = reachable(url)
        val init = c.deviceAuthInit(settings.rommClientId, "${RommIdentity.name} on $deviceName", version)
        val verify = c.base.trimEnd('/') + "/" + init.verificationPathComplete.trimStart('/')
        val expires = clock() + init.expiresIn * 1000L
        pairingRun?.cancel()
        // Not the connection's generation: the one there is keeps working (and comparing) meanwhile.
        val gen = synchronized(generation) {
            // The sign-in there was has turned up meanwhile: see [lookAgain].
            val now = stored()
            if (!was && now.connected) return now.also { _connection.value = it }
            pairings.incrementAndGet().also { _connection.value = now.copy(pairing = RommPairing(init.userCode, verify, expires), error = null) }
        }
        // A blocking call in flight isn't interrupted by a cancel: check before acting on it.
        fun current() = pairings.get() == gen
        pairingRun = scope.launch {
            var interval = init.interval.coerceAtLeast(2) * 1000L
            while (clock() < expires) {
                delay(interval)
                val r = runCatching { c.deviceAuthToken(init.deviceCode) }.getOrDefault(DeviceAuthResult.Pending)
                if (!current()) return@launch
                when (r) {
                    is DeviceAuthResult.Approved -> {
                        val user = runCatching { client(c.base, r.token).me().username }.getOrNull()
                        synchronized(generation) { if (current()) save(c.base, r.token, user, r.deviceId, r.scopes) }
                        return@launch
                    }
                    DeviceAuthResult.Pending -> Unit
                    DeviceAuthResult.SlowDown -> interval += 5000
                    is DeviceAuthResult.Failed -> { publishIf(gen, stored().copy(error = r.message)); return@launch }
                }
            }
            publishIf(gen, stored().copy(error = "The code expired; start again"))
        }
        return _connection.value
    }

    private fun publishIf(gen: Int, c: RommConnection) = synchronized(generation) { if (pairings.get() == gen) _connection.value = c }

    /**
     * A client for [url] once RomM answers there (no token is sent for that). An address without
     * a scheme is tried over https first, so a token never goes in the clear to a server that
     * has https; plain http is the fallback, as home servers often have no certificate.
     */
    private fun reachable(url: String, token: String? = null): RommClient {
        if (url.contains("://")) return client(url, token).also { it.heartbeat() }
        val secure = client("https://${url.trim()}", token)
        if (runCatching { secure.heartbeat() }.isSuccess) return secure
        return client("http://${url.trim()}", token).also { it.heartbeat() }
    }

    /** Connects with a client API token made in RomM (Profile, Client API tokens). */
    fun connectWithToken(url: String, token: String): RommConnection {
        val t = token.trim()
        require(t.isNotEmpty()) { "Paste a RomM API token" }
        val c = reachable(url, t)
        val user = c.me().username
        pairingRun?.cancel()
        save(c.base, t, user)
        return _connection.value
    }

    /** What the last approval allowed, where RomM said. */
    @Volatile var granted: Set<String>? = null
        private set

    private fun save(url: String, token: String, user: String?, deviceId: String? = null, scopes: Set<String>? = null) = synchronized(generation) {
        granted = scopes
        pairings.incrementAndGet()
        // Approved again by the same user on the same server (for a new permission): what was
        // compared still holds, and work under way carries on.
        val sameServer = settings.sameServer(settings.rommUrl, url)
        val sameUser = sameServer && !settings.rommToken.isNullOrBlank() && user != null && settings.rommUser == user
        // As another device (one signed in with a token until now), work under way for the old one stops.
        // One that was only found while this was being approved wasn't in use, so nothing is under way for it.
        val same = sameUser && _connection.value.connected && (deviceId == null || deviceId == settings.rommDeviceId)
        if (!same) generation.incrementAndGet()
        if (!sameServer) settings.rommFolders = emptyMap()
        // A device id belongs to one user of one server; a token connection registers one when Save Sync needs it.
        if (deviceId != null || !sameServer || user == null || settings.rommUser != user) settings.rommDeviceId = deviceId
        settings.rommUrl = url
        settings.rommToken = token
        settings.rommUser = user
        if (!sameUser) {
            remote = emptyMap()
            byPath = emptyMap()
            _report.value = null
        }
        _connection.value = stored()
    }

    /**
     * Looks for the sign-in again if there seemed to be none: the Keystore, which it's read with, may
     * not be ready as the app starts. True if there is one. Leaves a pairing under way alone.
     */
    fun lookAgain(): Boolean = synchronized(generation) {
        val c = _connection.value
        if (!c.connected && c.pairing == null) stored().takeIf { it.connected }?.let { _connection.value = it }
        _connection.value.connected
    }

    /** Stops waiting for a pairing code to be approved, keeping the connection there was before it. */
    fun cancelPairing() = synchronized(generation) {
        pairings.incrementAndGet()
        pairingRun?.cancel()
        _connection.value = stored()
    }

    fun disconnect() = synchronized(generation) {
        generation.incrementAndGet()
        pairings.incrementAndGet()
        pairingRun?.cancel()
        settings.rommToken = null
        settings.rommUser = null
        remote = emptyMap()
        byPath = emptyMap()
        _report.value = null
        _connection.value = stored()
    }

    /** Pairs RomM platform [slug] with Library folder [folder] (null to go back to the guess, "" to leave it out). */
    fun setFolder(slug: String, folder: String?) {
        require(folder == null || folder.isEmpty() || RommPlatforms.validFolder(folder)) { "Not a folder name: $folder" }
        settings.rommFolders = if (folder == null) settings.rommFolders - slug else settings.rommFolders + (slug to folder)
        pairingsChangedAt = clock()
    }

    // ------------------------------------------------------------------ comparing

    /** Library platform folders (in any root) and the games in each. */
    private fun localGames(): Map<String, List<LocalGame>> {
        val out = LinkedHashMap<String, MutableList<LocalGame>>()
        for (root in roots().filter { it.isDirectory }) {
            for (dir in root.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") && !RomFiles.isMediaFolder(it.name) }.orEmpty().sortedBy { it.name }) {
                out.getOrPut(dir.name) { ArrayList() } += PlatformFolder.games(dir)
            }
        }
        return out
    }

    /**
     * Adds a RomM platform for the Library folder [folder], which RomM has none for, as RomM's
     * folder [fsSlug] (the folder's own name unless the user gives another), pairs it with
     * [folder], and compares again so the folder's games can be pushed. As a Job.
     */
    fun addPlatform(folder: String, fsSlug: String = folder): Long {
        val slug = fsSlug.trim().lowercase()
        require(RommPlatforms.validFolder(folder)) { "Not a folder name: $folder" }
        require(RommPlatforms.validSlug(slug)) { "Not a RomM folder name: $fsSlug (letters, digits, - and _ only)" }
        val report = _report.value ?: throw IllegalStateException("Compare with RomM first")
        require(report.unpairedFolders.any { it.folder == folder }) { "RomM already has a platform for $folder/" }
        val known = report.platforms.associateBy { it.id }
        val gen = generation.get()
        return jobs.run(RommJobs.ADD_PLATFORM, subject = folder) {
            // Queued behind other work while the user connected elsewhere: not on that server.
            val api = synchronized(generation) {
                if (generation.get() != gen) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
                api()
            }
            val p = try {
                api.addPlatform(slug)
            } catch (e: RommException) {
                if (e.status == 403) throw IOException("RomM refused to add the platform. Sign in again with an admin's approval.")
                throw e
            }
            // One RomM had already (it found the folder under another name): not taken from the
            // folder it's paired with; that's the user's call, above.
            known[p.id]?.let { k ->
                throw IOException("RomM already has ${k.name}" + (k.folder?.let { " (paired with $it/)" } ?: "") + ". If that's the platform for $folder/, pair it with $folder/ instead.")
            }
            // Paired with the folder by name, whatever RomM made of it ("switch2" may get its own slug).
            synchronized(generation) {
                if (generation.get() != gen) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
                setFolder(p.slug, folder)
            }
            val r = compare(this)
            "Added ${p.label} to RomM. " + summary(r)
        }
    }

    /**
     * Fetches RomM's platforms and ROMs and compares them with the Library, as a Job. A [quiet] one,
     * which the user didn't ask for, is listed afterwards only if it failed.
     */
    fun refresh(quiet: Boolean = false): Long = jobs.run(RommJobs.COMPARE, quiet = quiet) { summary(compare(this)) }

    private fun summary(r: RemoteReport): String {
        val both = r.games.count { it.here != null && it.romId != null }
        val here = r.games.count { it.romId == null && it.platformId != null }
        val there = r.games.count { it.here == null }
        return "$both on both, $here only here, $there only on RomM"
    }

    /** The connection's generation now: work begun under it publishes only while [isCurrent] says so. */
    fun generationNow(): Int = generation.get()
    fun isCurrent(gen: Int): Boolean = generation.get() == gen

    /** Whether the app is connected to a RomM server. */
    fun connected(): Boolean = !settings.rommToken.isNullOrBlank() && settings.rommUrl != null

    /**
     * The last comparison, or a new one if there's none or it's older than [maxAgeMs]: for use
     * inside a Job that needs to know which local game is which ROM (art, game info).
     */
    fun recentReport(p: Jobs.Progress, maxAgeMs: Long = 5 * 60_000L): RemoteReport {
        val r = _report.value
        return if (r != null && clock() - r.at < maxAgeMs && r.at >= pairingsChangedAt) r else compare(p)
    }

    /** The RomM ROM the last comparison paired with the game at [path] (a file or folder), if any. */
    fun romFor(path: String): RommRom? {
        return byPath[path]
    }

    /** RomM's ROM [id] as the last comparison fetched it (with its files, cover and metadata). */
    fun rom(id: Int): RommRom? = remote[id]

    private val _details = MutableStateFlow(0)
    /** Goes up whenever what [rom] gives changes without a comparison ([updated]). */
    val details: StateFlow<Int> = _details.asStateFlow()

    /** Takes in ROM [rom] as RomM has it now, after a change made under connection [gen] (a new match, say). */
    fun updated(rom: RommRom, gen: Int) = synchronized(generation) {
        if (generation.get() != gen || rom.id !in remote) return@synchronized
        remote = remote + (rom.id to rom)
        byPath = byPath.mapValues { (_, r) -> if (r.id == rom.id) rom else r }
        _details.value++
    }

    /** RomM's platforms as the last comparison fetched them. */
    fun platformsNow(): List<RommPlatform> = platforms

    /** The client for the connection, for Save Sync. */
    fun client(): RommClient = api()

    /** [client], only while the connection is still the one it was at [gen]: checked and made as one step, so it can't be another server's. */
    fun client(gen: Int): RommClient = synchronized(generation) {
        if (generation.get() != gen) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        api()
    }

    /**
     * Compares RomM with the Library and publishes the result: for use inside a Job (the
     * comparison Job, or Save Sync's, which needs to know which local game is which ROM). One at a
     * time: syncs run beside the other Jobs, and one may be comparing already.
     */
    fun compare(p: Jobs.Progress): RemoteReport {
        val gen = generation.get()
        p.step("Reading RomM's library")
        while (!comparing.tryLock(200, java.util.concurrent.TimeUnit.MILLISECONDS)) if (p.isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
        try { return p.compareNow(gen) } finally { comparing.unlock() }
    }

    private val comparing = java.util.concurrent.locks.ReentrantLock()

    private fun Jobs.Progress.compareNow(gen: Int): RemoteReport {
        val api = client(gen)
        // Of when it began: a download that ends meanwhile, beside a sync's comparison, may not be in it.
        val began = clock()
        val ps = api.platforms()
        val roms = api.roms(::isCancelled) { n -> progress(n.toLong(), -1) }.filter { !it.missingFromFs }
        val local = localGames()
        val overrides = settings.rommFolders
        val folderOf = ps.associate { it.id to RommPlatforms.folderFor(it, overrides, local.keys) }
        val byPlatform = roms.groupBy { it.platformId }

        val games = ArrayList<RemoteGame>()
        val rows = ArrayList<RemotePlatform>()
        val usedFolders = HashSet<String>()
        // Several RomM platforms can share a folder (RomM's "snes" and "sfam"); compare them together.
        val groups = ps.filter { folderOf[it.id] != null }.groupBy { folderOf[it.id]!! }
        var done = 0L
        val total = groups.size.toLong()
        val looking = FileChecker(::knownHash, ::entriesOf, read = false, checks)
        for ((folder, group) in groups) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
            usedFolders += folder
            step("Checking ${group.first().label}")
            val d = RemoteDiff.diff(
                local[folder].orEmpty(), group.flatMap { byPlatform[it.id].orEmpty() },
                hashOf = ::hashOf, knownHash = ::knownHash, archiveCrcs = ::archiveCrcs, isCancelled = ::isCancelled,
            )
            // Pushes go to the platform RomM keeps under the folder's own name, else the first.
            val pushTo = group.firstOrNull { it.fsSlug.equals(folder, true) } ?: group.first()
            d.both.forEach { p ->
                if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                games += RemoteGame(folder, p.rom.platformId, p.local.name, p.local.file.path, p.local.size, p.local.isDir, p.rom.id, shown(p.rom).fsName, shown(p.rom).size, p.by.name.lowercase(), check = checkOf(p.local, p.rom, looking))
            }
            d.deviceOnly.forEach { g -> games += RemoteGame(folder, pushTo.id, g.name, g.file.path, g.size, g.isDir) }
            d.remoteOnly.map(::shown).forEach { r -> games += RemoteGame(folder, r.platformId, r.fsName, romId = r.id, remoteName = r.fsName, remoteSize = r.size) }
            for (p in group) {
                val mine = byPlatform[p.id].orEmpty().map { it.id }.toSet()
                rows += RemotePlatform(
                    p.id, p.slug, p.label, mine.size, folder, guessed = p.slug !in overrides,
                    both = d.both.count { it.rom.id in mine },
                    deviceOnly = if (p == pushTo) d.deviceOnly.size else 0,
                    remoteOnly = d.remoteOnly.count { it.id in mine }, achievements = p.raId != null,
                )
            }
            progress(++done, total)
        }
        ps.filter { folderOf[it.id] == null }.forEach { p ->
            rows += RemotePlatform(p.id, p.slug, p.label, byPlatform[p.id].orEmpty().size, null, guessed = p.slug !in overrides, remoteOnly = byPlatform[p.id].orEmpty().size, achievements = p.raId != null)
            byPlatform[p.id].orEmpty().map(::shown).forEach { r -> games += RemoteGame("", r.platformId, r.fsName, romId = r.id, remoteName = r.fsName, remoteSize = r.size) }
        }
        val unpaired = local.filter { (f, g) -> f !in usedFolders && g.isNotEmpty() }.map { (f, g) -> UnpairedFolder(f, g.size, RommPlatforms.validSlug(f.lowercase())) }
        // Their games too (with no platform to push to): Save Sync must know every game a save could be of.
        local.filter { (f, _) -> f !in usedFolders }.forEach { (f, gs) -> gs.forEach { g -> games += RemoteGame(f, null, g.name, g.file.path, g.size, g.isDir) } }
        val byId = roms.associateBy { it.id }
        val made = RemoteReport(began, rows.sortedBy { it.name.lowercase() }, games, unpaired).let { it.withLoose(loose(it, byId::get)) }.let { it.withRecomps(recomps(it, byId::get)) }
        synchronized(generation) {
            // Connected elsewhere (or disconnected) meanwhile: this comparison is of the wrong server.
            if (generation.get() != gen) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
            platforms = ps
            remote = byId
            // One map from path to ROM, so a lookup never mixes two comparisons.
            byPath = games.mapNotNull { g -> if (g.path != null && g.romId != null) byId[g.romId]?.let { g.path to it } else null }.toMap()
            _report.value = made
        }
        checks.save()
        // The Job may go on to other work, which this isn't a step of.
        step(null)
        return made
    }

    /** Whether [g] is the same as RomM's [rom], as far as [checker] can tell. */
    private fun checkOf(g: LocalGame, rom: RommRom, checker: FileChecker): FileCheck =
        try { checker.check(g, rom) } catch (e: java.util.concurrent.CancellationException) { throw e } catch (_: Exception) { FileChecker.UNKNOWN }

    private fun entriesOf(f: File) = runCatching { ArchiveIndex.entries(f) }.getOrNull()

    /**
     * Reads the games the last comparison couldn't tell to be the same as RomM's without that, and notes in
     * its report which are, as a Job. Cancelled, it keeps what it has found: the next one goes on from there.
     */
    fun check(): Long = check {}

    /** [check], for tests: [onRead] runs once all is read, before it's noted. */
    internal fun check(onRead: () -> Unit): Long {
        val gen = generation.get()
        return jobs.run(RommJobs.CHECK) { checkNow(gen, onRead) }
    }

    private fun Jobs.Progress.checkNow(gen: Int, onRead: () -> Unit): String {
        val report = _report.value ?: throw IllegalStateException("Compare with RomM first")
        if (generation.get() != gen) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        val todo = report.games.filter { it.check?.state == CheckState.UNCHECKED && it.path != null && it.romId != null }
        val total = todo.sumOf { it.size }
        val found = HashMap<String, FileCheck>()
        var base = 0L
        // Of the game being read, which may be of several files.
        var read = 0L
        val reading = FileChecker({ f ->
            val at = read
            read += f.length()
            knownHash(f) ?: try {
                val size = f.length()
                val modified = f.lastModified()
                Hashes.of(f, ::isCancelled) { d -> progress(base + at + d, total) }.also { cache.put(f.absolutePath, size, modified, it) }
            } catch (e: java.util.concurrent.CancellationException) { throw e } catch (_: Exception) { null }
        }, ::entriesOf, read = true, checks)
        try {
            for ((i, g) in todo.withIndex()) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                if (generation.get() != gen) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
                step("Checking ${g.name} (${i + 1} of ${todo.size})")
                progress(base, total)
                read = 0
                remote[g.romId]?.let { rom -> found[g.key] = checkOf(LocalGame(File(g.path!!), g.isDir, g.size), rom, reading) }
                base += g.size
            }
            onRead()
        } finally {
            checks.save()
            note(found, report.at, gen)
        }
        val differ = found.values.count { it.state == CheckState.DIFFERS }
        val unread = found.values.count { it.state == CheckState.UNCHECKED }
        if (unread > 0) warn()
        return listOfNotNull(
            if (todo.isEmpty()) "Nothing left to check" else if (differ == 0) "No differences found" else "$differ of ${todo.size} ${if (differ == 1) "differs" else "differ"} from RomM",
            if (unread > 0) "$unread couldn't be read" else null,
        ).joinToString(". ")
    }

    /** Notes in the report what a check [found], going by the comparison of [at]. */
    private fun note(found: Map<String, FileCheck>, at: Long, gen: Int) {
        while (true) {
            val (r, there) = synchronized(generation) { if (generation.get() != gen) return; (_report.value ?: return) to remote }
            fun open(g: RemoteGame) = g.check?.state == CheckState.UNCHECKED && g.key in found
            // Compared again meanwhile, a game or RomM's may have changed since it was read: what's known of it as it is now counts.
            val known = FileChecker(::knownHash, ::entriesOf, read = false, checks)
            val told = if (r.at == at) found else r.games.filter { open(it) && it.path != null }.mapNotNull { g -> there[g.romId]?.let { g.key to checkOf(LocalGame(File(g.path!!), g.isDir, g.size), it, known) } }.toMap()
            synchronized(generation) {
                if (generation.get() != gen) return
                if (_report.value === r) {
                    _report.value = r.copy(games = r.games.map { g -> if (open(g)) told[g.key]?.let { g.copy(check = it) } ?: g else g })
                    return
                }
            }
        }
    }

    private fun hashOf(f: File): RomHashes? {
        if (f.length() > maxHashBytes) return null
        cache.get(f.absolutePath, f.length(), f.lastModified())?.let { return it }
        return runCatching { Hashes.of(f) }.getOrNull()?.also { cache.put(f.absolutePath, f.length(), f.lastModified(), it) }
    }

    private fun knownHash(f: File): RomHashes? = cache.get(f.absolutePath, f.length(), f.lastModified())

    private fun archiveCrcs(f: File): Set<Long> =
        if (!ArchiveIndex.isArchive(f)) emptySet() else {
            val size = f.length()
            val modified = f.lastModified()
            cache.crcs(f.absolutePath, size, modified)
                ?: runCatching { ArchiveIndex.entries(f).mapNotNull { it.crc }.toSet() }.getOrNull()?.also { cache.putCrcs(f.absolutePath, size, modified, it) }
                ?: emptySet()
        }

    // ------------------------------------------------------------------ pulling

    /**
     * Downloads the RomM ROMs [romIds] (a ROM of several files as a folder of them) and hands each
     * to the [PullDestination], then compares again. Only ROMs the last comparison listed, of a
     * platform paired with a folder. Of a ROM of several files, those in [leaveOut] (by id) aren't fetched.
     */
    fun pull(romIds: List<Int>, leaveOut: Set<Int> = emptySet()): Long {
        // Ids are the server's: one queued before a switch to another RomM would fetch other games.
        val gen = generation.get()
        return jobs.run(RommJobs.PULL, subject = subject(romIds.distinct().map { id -> remote[id]?.let { shown(it).fsName } })) { pullNow(romIds, gen, leaveOut) }
    }

    /** What a Job over games [names] is about: the game's name, or how many there are. */
    private fun subject(names: List<String?>): String? = names.singleOrNull() ?: names.size.takeIf { it > 1 }?.let { "$it games" }

    private suspend fun Jobs.Progress.pullNow(romIds: List<Int>, gen: Int, leaveOut: Set<Int>): String? {
        if (generation.get() != gen) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        val api = api()
        val folders = folderMap()
        val wanted = romIds.distinct().map { id -> shown(remote[id] ?: throw IllegalArgumentException("Compare with RomM again first")).without(leaveOut) }
        val total = wanted.sumOf { r -> r.files.sumOf { it.size }.takeIf { it > 0 } ?: r.size }
        val pulled = ArrayList<File>()
        val problems = ArrayList<String>()
        var base = 0L
        for ((i, r) in wanted.withIndex()) {
            if (isCancelled()) break
            val folder = folders[r.platformId]
            val size = r.files.sumOf { it.size }.takeIf { it > 0 } ?: r.size
            var tmp: File? = null
            try {
                if (folder == null) throw IOException("pick a folder for this platform first")
                if (!RommPlatforms.validName(r.fsName)) throw IOException("its name on RomM isn't valid on this device")
                destination.refuse(r, folder)?.let { throw IOException(it) }
                val dir = destination.staging(r, folder).also { tmp = it }
                val staged = PullStaging(dir)
                val had = staged.open(signature(r))
                val need = size - had
                val free = dir.usableSpace
                if (free in 1 until need) {
                    // Part of it is kept for when there's room.
                    if (had > 0) tmp = null
                    throw IOException("not enough space: ${Sizes.format(need)} needed, ${Sizes.format(free)} free")
                }
                val label = "Downloading ${r.fsName}" + (if (wanted.size > 1) " (${i + 1} of ${wanted.size})" else "") + if (had > 0) ", carrying on from ${Sizes.format(had)}" else ""
                step(label)
                val at = base
                val bytes = ByteSteps(this, label)
                fetch(api, r, staged, ::isCancelled, { s -> step(if (s == null) label else "$label: $s") }) { d ->
                    progress(at + d, total)
                    bytes.at(d, size)
                }
                pulled += destination.deliver(r, folder, File(dir, r.fsName))
            } catch (e: java.util.concurrent.CancellationException) {
                break
            } catch (e: RommUnreachable) {
                val kept = tmp?.let { PullStaging(it).kept() } ?: 0
                problems += "${r.fsName}: ${e.message}" + if (kept > 0) ". ${Sizes.format(kept)} of it is kept: download it again to carry on" else ""
                if (kept > 0) tmp = null
                // The rest would only wait for the same server, each in turn.
                (wanted.size - i - 1).takeIf { it > 0 }?.let { problems += if (it == 1) "1 more wasn't tried" else "$it more weren't tried" }
                break
            } catch (e: Exception) {
                problems += "${r.fsName}: ${e.said()}"
            } finally {
                tmp?.deleteRecursively()
            }
            base += size
        }
        if (pulled.isNotEmpty()) {
            destination.delivered(pulled)
            refresh(quiet = true)
        }
        if (isCancelled()) throw java.util.concurrent.CancellationException(if (pulled.isEmpty()) "Cancelled" else "Cancelled after ${pulled.size} pulled")
        val head = if (pulled.size == 1) "Pulled 1 game" else "Pulled ${pulled.size} games"
        return if (problems.isEmpty()) head else if (pulled.isEmpty()) throw IOException("Nothing pulled. ${problems.joinToString("; ")}") else { warn(); "$head. Not pulled: ${problems.joinToString("; ")}" }
    }

    /** This ROM but for its files in [ids]; still a folder, if it was one. */
    private fun RommRom.without(ids: Set<Int>): RommRom {
        val left = files.filterNot { it.id in ids }
        if (left.size == files.size) return this
        if (left.isEmpty()) throw IllegalArgumentException("$fsName: RomM only has extras, not the game")
        return copy(files = left, size = left.sumOf { it.size }, multipleFiles = isFolder)
    }

    /** What ROM [r] is made of, on which server: part of a download goes on only into the same. */
    private fun signature(r: RommRom) =
        (listOf("${settings.rommServerId}", "${r.id}", r.fsName, "${r.size}") + r.files.map { "${it.id} ${it.size} ${r.relPath(it)}" }).joinToString("\n")

    /** Downloads ROM [r] into `<staged>/<fsName>` (a file, or a folder of its files). */
    private fun fetch(api: RommClient, r: RommRom, staged: PullStaging, isCancelled: () -> Boolean, onStatus: (String?) -> Unit, onBytes: (Long) -> Unit) {
        val into = staged.dir
        if (!r.isFolder) {
            val f = r.files.singleOrNull()
            api.download(r.id, r.fsName, f?.id, File(into, r.fsName), f?.size ?: r.size, staged.mark(f?.id), isCancelled, onStatus, onBytes)
            return
        }
        val dir = File(into, r.fsName)
        val canon = dir.canonicalPath
        var base = 0L
        for (f in r.files) {
            val rel = r.relPath(f)
            val target = if (rel.isEmpty()) File(dir, f.fileName) else File(dir, rel)
            // RomM's paths come from its server; nothing may land outside the ROM's folder.
            if (!target.canonicalPath.startsWith("$canon${File.separator}")) throw IOException("unsafe path in RomM's file list: $rel")
            // Hidden files and folders aren't games'.
            if (target.relativeTo(dir).invariantSeparatorsPath.split('/').any { it.startsWith(".") }) continue
            val at = base
            api.download(r.id, f.fileName, f.id, target, f.size, staged.mark(f.id), isCancelled, onStatus) { d -> onBytes(at + d) }
            base += f.size
        }
    }

    private fun folderMap(): Map<Int, String> {
        val existing = roots().flatMap { r -> r.listFiles()?.filter { it.isDirectory }?.map { it.name }.orEmpty() }.toSet()
        return platforms.mapNotNull { p -> RommPlatforms.folderFor(p, settings.rommFolders, existing)?.let { p.id to it } }.toMap()
    }

    // ------------------------------------------------------------------ patching

    /**
     * Has RomM patch one of its files, and puts the result in the platform's folder here, on RomM as a
     * game of its own, or both. Neither the original nor anything else already there is changed.
     */
    fun patch(o: PatchOrder): Long {
        val gen = generation.get()
        return jobs.run(RommJobs.PATCH, subject = remote[o.romId]?.fsName ?: o.base.name) { patchNow(o, gen) }
    }

    private fun Jobs.Progress.patchNow(o: PatchOrder, gen: Int): String {
        require(o.toDevice || o.toRomm) { "Choose where the patched game goes" }
        val api = client(gen)
        val rom = remote[o.romId] ?: throw IllegalArgumentException("Compare with RomM again first")
        if (!RommPlatforms.validName(o.name)) throw IOException("${o.name} can't be a file name")
        // Under an id no ROM has, so it can't get in the way of an interrupted download of the original.
        val made = RommRom(-rom.id, rom.platformId, o.name)
        val folder = if (!o.toDevice) "" else folderMap()[rom.platformId] ?: throw IOException("Pick a folder for this platform first")
        if (o.toDevice) destination.refuse(made, folder)?.let { throw IOException(it) }
        if (o.toRomm && remote.values.any { it.platformId == rom.platformId && (it.fsName.equals(o.name, true) || it.gameAlone().fsName.equals(o.name, true)) }) throw IOException("RomM already has something named ${o.name}")
        val dir = if (o.toDevice) destination.staging(made, folder) else File(tempDir, PATCHED)
        var file = File(dir, o.name)
        val problems = ArrayList<String>()
        try {
            dir.deleteRecursively()
            dir.mkdirs()
            step("RomM is patching ${o.base.name}")
            var size = -1L
            val got = ByteSteps(this, "Downloading ${o.name}")
            val fits = api.patch(o.base.id, o.patch, o.member, file, ::isCancelled, { total ->
                size = total
                val free = dir.usableSpace
                if (free in 1 until total) throw IOException("not enough space: ${Sizes.format(total)} needed, ${Sizes.format(free)} free")
            }) { d ->
                progress(d, size)
                got.at(d, size)
            }
            if (!fits) problems += "The patch is for a different version, so it may not work"
            if (generation.get() != gen) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
            if (o.toDevice) {
                file = destination.deliver(made, folder, file)
                dir.deleteRecursively()
                destination.delivered(listOf(file))
            }
            if (o.toRomm) try {
                step("Uploading ${o.name}")
                val len = file.length()
                val sent = ByteSteps(this, "Uploading ${o.name}")
                val whole = api.upload(rom.platformId, file, o.name, isCancelled = ::isCancelled, onStatus = { step("${o.name}: $it") }) { d ->
                    progress(d, len)
                    sent.at(d, len)
                }
                pushed(rom.platformId, o.name)
                progress(0, -1)
                if (!whole) problems += "RomM is still assembling ${o.name}. Compare again later"
                else {
                    step("RomM is scanning for new games")
                    api.scan(listOf(rom.platformId), isCancelled = ::isCancelled)?.let { problems += it }
                }
                if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
            } catch (e: IOException) {
                if (!o.toDevice) throw e
                problems += "Saved on this device, but the upload failed: ${e.said()}"
            }
        } finally {
            dir.deleteRecursively()
            // Also when it was cancelled during the upload: what's here already is worth listing.
            if (o.toDevice && file.parentFile != dir) refresh(quiet = true)
        }
        if (!o.toDevice) refresh(quiet = true)
        if (problems.isNotEmpty()) warn()
        return (listOf("Made ${o.name}") + problems).joinToString(". ")
    }

    // ------------------------------------------------------------------ pushing

    /**
     * Uploads the games at [paths] (only games the last comparison found only on the device) to
     * the RomM platform their folder is paired with. A folder game goes up as an uncompressed
     * zip of the folder, since RomM's upload takes single files. Then asks RomM to scan.
     */
    fun push(paths: List<String>): Long {
        // Queued before a switch to another RomM, it's not for that one.
        val gen = generation.get()
        return jobs.run(RommJobs.PUSH, subject = subject(paths.distinct().map { File(it).name })) { pushNow(paths, gen) }
    }

    private suspend fun Jobs.Progress.pushNow(paths: List<String>, gen: Int): String {
        val api = client(gen)
        val report = _report.value ?: throw IllegalStateException("Compare with RomM first")
        val byPath = report.games.filter { it.romId == null && it.path != null && it.platformId != null }.associateBy { it.path!! }
        val chosen = paths.distinct().map { p -> byPath[p] ?: throw IllegalArgumentException("${File(p).name}: already on RomM, or moved. Compare again.") }
        val total = chosen.sumOf { it.size }
        var base = 0L
        val pushed = ArrayList<RemoteGame>()
        val problems = ArrayList<String>()
        // Sent whole, but RomM was still joining the chunks when its web server stopped waiting.
        val joining = ArrayList<RemoteGame>()
        val shown = Throttle()
        for ((i, g) in chosen.withIndex()) {
            if (isCancelled()) break
            val src = File(g.path!!)
            val of = if (chosen.size > 1) " (${i + 1} of ${chosen.size})" else ""
            var zip: File? = null
            try {
                if (!isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
                if (!src.exists()) throw IOException("it isn't there any more")
                val at = base
                // A folder's packing counts as the first quarter of its share.
                val packShare = if (src.isDirectory) g.size / 4 else 0L
                val (file, name) = if (src.isDirectory) {
                    step("Packing ${g.name}$of")
                    zip = zipFolder(src, ::isCancelled) { d, work ->
                        progress(at + (packShare * (d.toDouble() / work)).toLong(), total)
                        shown.run { step("Packing ${g.name}$of: ${Sizes.format(d / 2)} of ${Sizes.format(work / 2)}") }
                    }
                    zip to "${src.name}.zip"
                } else src to src.name
                val len = file.length().coerceAtLeast(1)
                step("Uploading ${g.name}$of")
                val bytes = ByteSteps(this, "Uploading ${g.name}$of")
                val whole = api.upload(g.platformId!!, file, name, isCancelled = ::isCancelled, onStatus = { step("${g.name}$of: $it") }) { d ->
                    progress(at + packShare + ((g.size - packShare) * (d.toDouble() / len)).toLong(), total)
                    bytes.at(d, len)
                }
                if (whole) pushed += g else joining += g
                this@RemoteLibrary.pushed(g.platformId, name)
            } catch (e: java.util.concurrent.CancellationException) {
                if (!isCancelled()) throw e
                break
            } catch (e: Exception) {
                problems += "${g.name}: ${e.said()}"
            } finally {
                zip?.delete()
            }
            base += g.size
        }
        if (!isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        // How long RomM takes over the rest isn't known.
        if (!isCancelled()) progress(0, -1)
        if (pushed.isNotEmpty() && !isCancelled()) step("RomM is scanning for new games")
        val note = if (pushed.isNotEmpty() && !isCancelled()) api.scan(pushed.map { it.platformId!! }.toSet(), isCancelled = { isCancelled() || !isCurrent(gen) }) else null
        if (joining.isNotEmpty() && !isCancelled()) {
            val (arrived, late) = awaitJoined(api, joining, gen, this)
            pushed += arrived
            late.forEach { problems += "${it.name}: RomM was still assembling it after ${joinWaitMs / 60_000} minutes. Compare again later" }
        }
        if (!isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
        if (pushed.isNotEmpty() && !isCancelled()) refresh(quiet = true)
        if (isCancelled()) throw java.util.concurrent.CancellationException(if (pushed.isEmpty()) "Cancelled" else "Cancelled after ${pushed.size} pushed")
        val head = if (pushed.size == 1) "Pushed 1 game" else "Pushed ${pushed.size} games"
        val parts = listOfNotNull(head, problems.takeIf { it.isNotEmpty() }?.let { "Not pushed: ${it.joinToString("; ")}" }, note)
        if (pushed.isEmpty() && problems.isNotEmpty()) throw IOException("Nothing pushed. ${problems.joinToString("; ")}")
        // Without a scan the games aren't in RomM's library yet. One still going gets there by itself.
        if (problems.isNotEmpty() || (note != null && note != RommClient.STILL_SCANNING)) warn()
        return parts.joinToString(". ")
    }

    /**
     * Waits for RomM to finish joining [games] (uploads whose `/complete` its web server gave up
     * on): every half minute asks RomM to scan their platforms, then compares, until each is on
     * RomM or [joinWaitMs] has passed. Returns those that arrived and those that didn't.
     */
    private fun awaitJoined(api: RommClient, games: List<RemoteGame>, gen: Int, p: Jobs.Progress): Pair<List<RemoteGame>, List<RemoteGame>> {
        var left = games.toList()
        val arrived = ArrayList<RemoteGame>()
        // compare() reports its own progress: kept off the push's bar.
        val quiet = object : Jobs.Progress {
            override fun progress(done: Long, total: Long) {}
            override fun isCancelled() = p.isCancelled()
        }
        val until = clock() + joinWaitMs
        while (left.isNotEmpty() && !p.isCancelled() && clock() < until) {
            p.step(if (left.size == 1) "RomM is still assembling ${left[0].name}" else "RomM is still assembling ${left.size} games")
            val next = clock() + joinPollMs
            while (clock() < next && !p.isCancelled() && isCurrent(gen)) Thread.sleep(minOf(500L, (next - clock()).coerceAtLeast(1)))
            if (p.isCancelled()) break
            if (!isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
            api.scan(left.map { it.platformId!! }.toSet(), maxWaitMs = 60_000, isCancelled = { p.isCancelled() || !isCurrent(gen) })
            if (!isCurrent(gen)) throw java.util.concurrent.CancellationException(RommJobs.CONNECTION_CHANGED)
            val onRomm = runCatching { compare(quiet) }.getOrNull()?.games?.filter { it.romId != null }?.mapNotNull { it.path }?.toSet() ?: continue
            val (here, still) = left.partition { it.path in onRomm }
            arrived += here
            left = still
        }
        return arrived to left
    }

    /**
     * An uncompressed zip of [dir], entries under `<dir name>/`, in [tempDir]. Each file is read
     * twice (its CRC first, since a stored entry needs it up front, then the copy), so [onBytes]
     * gets the bytes read so far out of twice the folder's size, as the work goes.
     */
    private fun zipFolder(dir: File, isCancelled: () -> Boolean, onBytes: (done: Long, work: Long) -> Unit): File {
        val files = dir.walkTopDown().filter { it.isFile }.toList()
        val bytes = files.sumOf { it.length() }
        val need = bytes + (1L shl 20)
        val work = (bytes * 2).coerceAtLeast(1)
        tempDir.mkdirs()
        if (tempDir.usableSpace in 1 until need) throw IOException("not enough space to pack the folder (${need shr 20} MB needed)")
        val out = File.createTempFile("push", ".zip", tempDir)
        try {
            var done = 0L
            val b = ByteArray(1 shl 20)
            ZipOutputStream(out.outputStream().buffered(1 shl 20)).use { zos ->
                zos.setLevel(0)
                for (f in files) {
                    // Stored entries need their size and CRC up front; game data rarely compresses anyway.
                    val crc = CRC32()
                    f.inputStream().use { s ->
                        while (true) {
                            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                            val n = s.read(b); if (n < 0) break
                            crc.update(b, 0, n); done += n; onBytes(done, work)
                        }
                    }
                    zos.putNextEntry(ZipEntry(dir.name + "/" + f.relativeTo(dir).invariantSeparatorsPath).apply {
                        method = ZipEntry.STORED; size = f.length(); compressedSize = f.length(); this.crc = crc.value; time = f.lastModified()
                    })
                    f.inputStream().use { s ->
                        while (true) {
                            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                            val n = s.read(b); if (n < 0) break
                            zos.write(b, 0, n); done += n; onBytes(done, work)
                        }
                    }
                    zos.closeEntry()
                }
            }
            return out
        } catch (e: Throwable) {
            out.delete()
            throw e
        }
    }

    private companion object {
        /** In [tempDir]: a patched game on its way to RomM alone. */
        const val PATCHED = "patched"
    }
}
