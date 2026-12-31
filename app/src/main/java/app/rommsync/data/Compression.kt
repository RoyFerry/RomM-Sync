package app.rommsync.data

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import app.rommsync.jobs.Jobs
import app.rommsync.jobs.said
import app.rommsync.roms.Sizes
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommConversion
import app.rommsync.romm.RommException
import app.rommsync.romm.RomFormats
import app.rommsync.romm.RommRom
import app.rommsync.romm.RommTask
import app.rommsync.ui.AppJobs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException

/** One of RomM's platforms whose games it can compress. */
data class CompressPlan(
    val id: Int,
    val slug: String,
    val name: String,
    /** The format RomM keeps its games in, if one is chosen. It can be one that doesn't compress, chosen in RomM. */
    val format: String?,
    /** The compressed format that suits most of its games. */
    val suggested: String,
    /** The compressed formats it can have. */
    val options: List<String>,
    /** The games that would become smaller in [format], or without one in [suggested]. */
    val games: List<RommRom>,
    /** Games RomM tried to compress to [format] and couldn't. */
    val failed: List<RommRom> = emptyList(),
    /** Games it won't compress until they're matched: it wouldn't know them afterwards. */
    val unmatched: Int = 0,
) {
    /** Whether RomM compresses [games] when asked. */
    val ready: Boolean get() = format in options && games.isNotEmpty()
    val bytes: Long get() = games.sumOf { it.bytes() }
    /** How many games RomM goes at: it tries those it couldn't compress again. */
    val toTry: Int get() = games.size + failed.size
}

/** What's being compressed: which platform, how many of its games RomM has been through ([total] is -1 while unknown), what holds it up, and how many platforms come after it. */
data class Compressing(val platformId: Int, val platform: String, val done: Int = 0, val total: Int = -1, val waiting: String? = null, val queued: Int = 0)

private fun RommRom.bytes(): Long = files.sumOf { it.size }.takeIf { it > 0 } ?: size

/** RomM, as far as compressing goes. */
interface Converter {
    fun conversion(): RommConversion?
    fun roms(platformId: Int): List<RommRom>
    fun convert(platformId: Int): RommTask
    fun task(id: String): RommTask

    class Of(private val api: RommClient) : Converter {
        override fun conversion() = api.conversion()
        override fun roms(platformId: Int) = api.roms(platformId = platformId)
        override fun convert(platformId: Int) = api.convert(platformId)
        override fun task(id: String) = api.task(id)
    }
}

/**
 * Has RomM compress games it keeps, with its own "Convert library" task: on the server, a platform at a
 * time, replacing the originals. That can take hours, so it isn't a [Jobs] Job, which downloads and syncs
 * would wait for. It's only followed here, also after the app was closed; how it ended is listed as a Job.
 */
class Compression(
    private val jobs: Jobs,
    private val file: File,
    /** Which RomM is connected to. */
    private val server: () -> String?,
    private val romm: () -> Converter,
    /** Whether uploads are to be compressed. */
    private val auto: () -> Boolean,
    private val compare: () -> Unit,
    private val scope: CoroutineScope,
    private val pollMs: Long = 5_000,
    private val waitMs: Long = 60_000,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Whether the app is in view: out of it, RomM is asked less often. */
    private val visible: StateFlow<Boolean> = MutableStateFlow(true),
) {
    @Serializable private data class Target(val id: Int, val slug: String, val name: String, val auto: Boolean = false)
    /** RomM's task on a platform, and how big the games it's to compress were, by id. */
    @Serializable private data class Running(val target: Target, val format: String, val task: String, val before: Map<Int, Long>)
    @Serializable private data class Upload(val platform: Int, val name: String, val at: Long)
    @Serializable private data class Kept(
        val server: String? = null, val running: Running? = null, val queue: List<Target> = emptyList(),
        val uploads: List<Upload> = emptyList(), val tried: Set<String> = emptySet(),
    )

    private var kept: Kept = runCatching { json.decodeFromString<Kept>(file.readText()) }.getOrDefault(Kept())
    private val _tried = MutableStateFlow(kept.tried)
    /** What RomM tried to compress and couldn't, by [mark]. */
    val tried: StateFlow<Set<String>> get() = _tried
    private val _conversion = MutableStateFlow<RommConversion?>(null)
    /** How RomM is set up for it, as last heard; null while unknown and for a RomM that can't. */
    val conversion: StateFlow<RommConversion?> get() = _conversion
    private val _now = MutableStateFlow<Compressing?>(null)
    /** What's being compressed now. */
    val now: StateFlow<Compressing?> get() = _now
    private var worker: Job? = null
    /** Goes up with each sign-out: what was asked of RomM before one has nothing more to say. */
    @Volatile private var signOuts = 0

    /** Changes what's kept, for the RomM connected to now: another's is forgotten. */
    @Synchronized private fun keep(change: (Kept) -> Kept): Kept {
        val here = server()
        val was = if (kept.server == here) kept else Kept(here)
        val now = change(was)
        if (now != kept) {
            kept = now
            _tried.value = now.tried
            runCatching { app.rommsync.romm.writeSynced(file, json.encodeToString(Kept.serializer(), now)) }
        }
        return now
    }

    /** [keep], for work begun when there had been [since] sign-outs: null, changing nothing, if there's been one since. */
    @Synchronized private fun keep(since: Int, change: (Kept) -> Kept): Kept? = if (signOuts == since) keep(change) else null

    @Synchronized private fun show(since: Int, now: Compressing) { if (signOuts == since) _now.value = now }

    /** Asks RomM again how it's set up. Blocks. */
    fun refresh(): RommConversion? {
        val since = signOuts
        val from = server()
        val got = romm().conversion()
        synchronized(this) { if (signOuts == since && server() == from) _conversion.value = got }
        return got
    }

    /** Signed out: RomM works on by itself, but nothing here is of use any more. */
    @Synchronized fun forget() {
        signOuts++
        worker?.cancel()
        worker = null
        _now.value = null
        _conversion.value = null
        keep { Kept(server()) }
    }

    /** A game was sent to RomM's platform [platformId] as [name]: compressed once RomM lists and has matched it, if that's on. */
    fun uploaded(platformId: Int, name: String) { if (auto()) keep { it.copy(uploads = it.uploads + Upload(platformId, name, clock())) } }

    /** After a comparison that found [platforms] and [roms]: has the uploads among them compressed. Blocks. */
    fun compared(platforms: List<PlatformItem>, roms: List<RommRom>) {
        val c = runCatching { refresh() }.getOrNull() ?: return
        if (!auto()) { keep { it.copy(uploads = emptyList()) }; return }
        if (!c.enabled) return
        val byName = roms.groupBy { it.platformId }.mapValues { (_, l) -> l.flatMap { r -> listOf(r.fsName, r.gameAlone().fsName).distinct().map { it.lowercase() to r } }.toMap() }
        val wanted = ArrayList<Target>()
        keep { k ->
            k.copy(uploads = k.uploads.filter { u ->
                // Not listed or matched yet: later, if it comes to that.
                val rom = byName[u.platform]?.get(u.name.lowercase())?.takeIf { it.identified } ?: return@filter clock() - u.at < KEEP_UPLOADS
                val p = platforms.firstOrNull { it.id == u.platform } ?: return@filter false
                val slug = p.slug ?: return@filter false
                val format = c.formats[slug]
                if (format != null && compressible(slug, format, rom) && mark(rom, format) !in k.tried) wanted += Target(u.platform, slug, p.name, auto = true)
                false
            }, queue = (k.queue + wanted).distinctBy { it.id })
        }
        resume()
    }

    /** Has RomM compress the games of [plans], one platform after another. */
    fun compress(plans: List<CompressPlan>) {
        // Asked for by hand, those that failed get another go.
        val again = plans.flatMap { p -> p.failed.map { mark(it, p.format!!) } }.toSet()
        keep { k -> k.copy(tried = k.tried - again, queue = (k.queue + plans.map { Target(it.id, it.slug, it.name) }).distinctBy { it.id }) }
        resume()
    }

    /** Doesn't start on the platforms still waiting. What RomM is at now can't be stopped from here. */
    @Synchronized fun stopAfterThis() {
        // The first may be about to start, or waiting to: that's the one shown.
        keep { it.copy(queue = if (it.running == null) it.queue.take(1) else emptyList()) }
        _now.value = _now.value?.copy(queued = 0)
    }

    /** Goes on following what RomM was at, as when the app was closed meanwhile. */
    @Synchronized fun resume() {
        if (worker?.isActive == true || (kept.running == null && kept.queue.isEmpty())) return
        val since = signOuts
        worker = scope.launch { work(since) }
    }

    /** What's left to do, or null, and with it the end of the worker: one step, so that [resume] can't miss it. */
    @Synchronized private fun left(since: Int): Kept? {
        if (signOuts != since) return null
        val k = keep { it }
        if (k.running != null || k.queue.isNotEmpty()) return k
        worker = null
        _now.value = null
        return null
    }

    /** Waits [ms], or longer while nobody is looking: RomM can take hours, and each question wakes the Wi-Fi. */
    private suspend fun pause(ms: Long) {
        if (visible.value) delay(ms) else withTimeoutOrNull(maxOf(ms, UNSEEN_MS)) { visible.first { it } }
    }

    private suspend fun work(since: Int) {
        while (true) {
            val k = left(since) ?: return
            val t = (k.running?.target ?: k.queue.first())
            val queued = if (k.running != null) k.queue.size else k.queue.size - 1
            fun waiting(why: String) = show(since, _now.value?.takeIf { it.platformId == t.id }?.copy(waiting = why, queued = queued) ?: Compressing(t.id, t.name, waiting = why, queued = queued))
            try {
                // One client for all of a step, so that what it asks is asked of one RomM.
                val api = romm()
                val at = k.running
                if (at == null) { show(since, Compressing(t.id, t.name, queued = queued)); begin(api, t, since); continue }
                val task = try { api.task(at.task) } catch (e: RommException) { if (e.status == 404) null else throw e }
                if (task == null || task.ended) { end(api, at, task, since); continue }
                show(since, Compressing(t.id, t.name, task.processed, task.total, queued = queued))
                pause(pollMs)
            } catch (e: RommException) {
                when {
                    // A proxy says these of its own accord; RomM gives a reason with its own.
                    e.status in 502..504 && e.detail == null -> { waiting("RomM is busy or down"); pause(waitMs) }
                    e.status == 409 -> { waiting("RomM is busy with another conversion"); pause(waitMs) }
                    else -> fail(e, since)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                waiting(e.said())
                pause(waitMs)
            } catch (e: Exception) { fail(e, since) }
        }
    }

    /** Has RomM start on [t], if there's something for it to do. */
    private fun begin(api: Converter, t: Target, since: Int) {
        val c = api.conversion() ?: throw IllegalStateException("This RomM can't compress games")
        if (!c.enabled) throw IllegalStateException(TURNED_OFF)
        // Looked at now, not as it was when asked: a format chosen since could be one that unpacks the games.
        val format = c.formats[t.slug]?.takeIf { it in RomFormats.COMPRESSED }
        val before = if (format == null) emptyMap() else api.roms(t.id).filter { it.identified && compressible(t.slug, format, it) }.associate { it.id to it.bytes() }
        // Signed out or taken off the queue meanwhile.
        val still = keep(since) { if (before.isEmpty()) it.copy(queue = it.queue - t) else it } ?: return
        if (t !in still.queue) return
        val task = api.convert(t.id)
        keep(since) { k -> k.copy(running = Running(t, format!!, task.id, before), queue = k.queue - t) }
    }

    /** RomM is done with [r]: sees what came of it. [task] is null if RomM has forgotten it. */
    private fun end(api: Converter, r: Running, task: RommTask?, since: Int) {
        val t = r.target
        val now = api.roms(t.id).associateBy { it.id }
        val (left, done) = r.before.keys.mapNotNull(now::get).partition { compressible(t.slug, r.format, it) }
        val saved = done.sumOf { r.before.getValue(it.id) - it.bytes() }
        // Cut short, it may not have come to them.
        val whole = task?.finished == true
        keep(since) { it.copy(running = null, tried = if (whole) it.tried + left.map { g -> mark(g, r.format) } else it.tried) } ?: return
        jobs.run(AppJobs.COMPRESS, subject = t.name, auto = t.auto) {
            val names = left.map { it.fsName }.let { l -> l.take(3).joinToString() + if (l.size > 3) " and ${l.size - 3} more" else "" }
            // Where to look comes before the names, which can be long enough to be cut off.
            val problem = when {
                left.isEmpty() -> null
                whole -> "RomM couldn't compress ${left.size} ${if (left.size == 1) "game" else "games"}. Check the server's log for why: $names"
                else -> "RomM stopped before it was done; ${left.size} ${if (left.size == 1) "game is" else "games are"} left"
            }
            if (done.isEmpty() && problem != null) throw IOException(problem)
            if (problem != null) warn()
            listOfNotNull("${done.size} ${if (done.size == 1) "game" else "games"} compressed" + if (saved > 0) ", ${Sizes.format(saved)} smaller" else "", problem).joinToString(". ")
        }
        compare()
    }

    /** Gives up on all of it: what's wrong would be so for the next platform too. */
    private fun fail(e: Exception, since: Int) {
        var of: Target? = null
        keep(since) { of = it.running?.target ?: it.queue.firstOrNull(); it.copy(running = null, queue = emptyList()) } ?: return
        of?.let { t -> jobs.run(AppJobs.COMPRESS, subject = t.name, auto = t.auto) { throw IOException(e.said()) } }
    }

    companion object {
        const val TURNED_OFF = "Compression is turned off on this RomM"
        private const val UNSEEN_MS = 5 * 60_000L
        private const val KEEP_UPLOADS = 7L * 24 * 3600 * 1000
        private val json = Json { ignoreUnknownKeys = true }

        /** What [rom] is remembered by when RomM couldn't compress it to [format]: a new match or name doesn't change that, other files do. */
        fun mark(rom: RommRom, format: String): String = "${rom.id}/${rom.bytes()}/$format"

        /** Whether RomM can compress a file of the game [rom] itself to [format]; with [fresh], one that isn't compressed in some way already. */
        fun compressible(slug: String, format: String, rom: RommRom, fresh: Boolean = false): Boolean = rom.files.any { f ->
            !f.missing && '/' !in rom.relPath(f) && (f.category == null || f.category.equals("game", true)) &&
                RomFormats.converted(slug, format, f.fileName) != null && !(fresh && RomFormats.isCompressed(f.fileName))
        }

        /** What RomM could compress: its [platforms] that can be, those with the most to gain first. [tried] is by [mark]. */
        fun plans(c: RommConversion, platforms: List<PlatformItem>, roms: List<RommRom>, tried: Set<String> = emptySet()): List<CompressPlan> {
            val of = roms.filter { !it.missingFromFs }.groupBy { it.platformId }
            return platforms.mapNotNull { p ->
                val id = p.id ?: return@mapNotNull null
                val slug = p.slug ?: return@mapNotNull null
                val options = RomFormats.COMPRESSED.filter { it in c.targets[slug].orEmpty() }
                if (options.isEmpty()) return@mapNotNull null
                val here = of[id].orEmpty()
                val format = c.formats[slug]
                val suggested = options.maxBy { o -> here.count { compressible(slug, o, it, fresh = true) } }
                val able = when (format) {
                    null -> here.filter { compressible(slug, suggested, it, fresh = true) }
                    // RomM converts what's in another compressed format too.
                    in options -> here.filter { compressible(slug, format, it) }
                    else -> emptyList()
                }
                val (matched, unmatched) = able.partition { it.identified }
                val (failed, games) = matched.partition { format != null && mark(it, format) in tried }
                CompressPlan(id, slug, p.name, format, suggested, options, games, failed, unmatched.size)
            }.sortedByDescending { it.bytes }
        }
    }
}
