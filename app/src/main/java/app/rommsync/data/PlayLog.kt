package app.rommsync.data

import app.rommsync.romm.RommClient
import app.rommsync.romm.RommException
import app.rommsync.romm.RommPlay
import app.rommsync.romm.writeSynced
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant

/** Where something that's for RomM stands. */
@Serializable enum class Sent { NOT_YET, YES, REFUSED }

@Serializable data class LoggedPlay(val play: Play, val sent: Sent = Sent.NOT_YET)

/** A screenshot taken at [at] in game [romId]. */
@Serializable data class LoggedShot(val path: String, val romId: Int, val at: Long, val sent: Sent = Sent.NOT_YET)

/** What was played here and the screenshots taken meanwhile, the oldest first, of RomM [server]. [open] is what's being played, [resting] what the device sleeps in ([PlayTracker.resting]). */
@Serializable data class Plays(val server: String? = null, val plays: List<LoggedPlay> = emptyList(), val shots: List<LoggedShot> = emptyList(), val open: OpenPlay? = null, val resting: OpenPlay? = null, val error: String? = null) {
    /** How much RomM hasn't got yet, of the screenshots too if those go there. */
    fun waiting(pictures: Boolean): Int = plays.count { it.sent == Sent.NOT_YET } + if (pictures) shots.count { it.sent == Sent.NOT_YET } else 0

    /** How long game [romId] was played here in all, and when last; null if it wasn't. */
    fun of(romId: Int): Pair<Long, Long>? {
        val own = plays.map { it.play }.filter { it.romId == romId }
        val now = open?.takeIf { it.romId == romId }
        return if (own.isEmpty() && now == null) null else own.sumOf { it.ms } + (now?.ms ?: 0) to (now?.last ?: own.maxOf { it.end })
    }
}

/** Where RomM's games are here, by RomM's number: files, folders that are one, and installed apps. */
@Serializable data class GamePlaces(val server: String? = null, val files: Map<String, Int> = emptyMap(), val folders: Map<String, Int> = emptyMap(), val apps: Map<String, Int> = emptyMap())

/** Keeps [Plays] in [file], and brings RomM what it lacks of them. */
class PlayLog(private val file: File, /** Whose games these are; null while signed in to none, when nothing is noted. */ private val server: () -> String?) {
    private val json = Json { ignoreUnknownKeys = true }
    private val _state = MutableStateFlow(runCatching { json.decodeFromString<Plays>(file.readText()) }.getOrDefault(Plays()))
    val state: StateFlow<Plays> get() = _state

    private val placesFile = File(file.path + ".games")
    /** Null until it's first asked for, which is off the main thread: it lists every game here. */
    @Volatile private var loaded: GamePlaces? = null
    private var _places: GamePlaces
        get() = loaded ?: synchronized(this) { loaded ?: runCatching { json.decodeFromString<GamePlaces>(placesFile.readText()) }.getOrDefault(GamePlaces()).also { loaded = it } }
        set(v) { loaded = v }
    /** The games as of the last comparison: after a restart there's none until the app is opened with RomM in reach. */
    val places: GamePlaces get() = _places.takeIf { it.server == server() } ?: GamePlaces()

    @Synchronized fun setPlaces(files: Map<String, Int>, folders: Map<String, Int>, apps: Map<String, Int>) {
        val new = GamePlaces(server() ?: return, files, folders, apps)
        if (new == _places) return
        _places = new
        write(placesFile, json.encodeToString(GamePlaces.serializer(), new))
    }

    private fun write(to: File, text: String) {
        runCatching { writeSynced(to, text) }
    }

    /** What's known of the RomM signed in to now; another's games have other numbers. */
    fun now(): Plays = _state.value.takeIf { it.server == server() } ?: Plays(server())

    @Synchronized private fun change(f: (Plays) -> Plays) {
        if (server() == null) return
        val new = f(now())
        if (new == _state.value) return
        _state.value = new
        write(file, json.encodeToString(Plays.serializer(), new))
    }

    private val sending = Any()

    /** Drops it all, sent or not. */
    @Synchronized fun forget() { _state.value = Plays(); _places = GamePlaces(); file.delete(); placesFile.delete() }

    fun add(done: List<Play>, open: OpenPlay?, resting: OpenPlay? = null) = change { it.copy(plays = (it.plays + done.map(::LoggedPlay)).takeLast(KEPT), open = open, resting = resting) }

    /** Notes [found] as taken in game [romId], unless they are already. Whether any was new. */
    @Synchronized fun addShots(romId: Int, found: List<File>): Boolean {
        if (found.isEmpty()) return false
        val before = now().shots
        change { p -> p.shots.map { it.path to it.at }.toSet().let { known -> p.copy(shots = (p.shots + found.map { LoggedShot(it.path, romId, it.lastModified()) }.filter { (it.path to it.at) !in known }).takeLast(KEPT)) } }
        return now().shots != before
    }

    /** Sends what waits, and [pictures] too if that's wanted. Throws if RomM can't take any now: they wait on. Blocks. */
    fun send(client: RommClient, deviceId: String?, pictures: Boolean) = synchronized(sending) {
        // Not in the way of what's noted meanwhile, which can be much later.
        val of = server()
        var refused: RommException? = null
        try {
            try { now().plays.filter { it.sent == Sent.NOT_YET }.chunked(100).forEach { some ->
                val taken = client.addPlays(some.map { (p) -> RommPlay(p.romId, "${Instant.ofEpochMilli(p.start)}", "${Instant.ofEpochMilli(p.end)}", p.ms) }, deviceId).associateBy { it.index }
                val outcome = some.mapIndexed { i, p -> p.play to when (taken[i]?.status) { null -> Sent.NOT_YET; "error" -> Sent.REFUSED; else -> Sent.YES } }.toMap()
                if (server() != of) return@synchronized
                change { l -> l.copy(plays = l.plays.map { p -> if (p.sent == Sent.NOT_YET) p.copy(sent = outcome[p.play] ?: p.sent) else p }) }
            } } catch (e: RommException) {
                // An older RomM keeps no play time, or this user may not add any: it can still take the pictures.
                if (e.status == 403 || e.status == 404) refused = e else throw e
            }
            if (pictures) now().shots.filter { it.sent == Sent.NOT_YET }.forEach { s ->
                val f = File(s.path)
                // Deleted since, or it's another by now.
                val outcome = if (!f.isFile || f.lastModified() != s.at) Sent.REFUSED else try { client.addScreenshot(s.romId, f); Sent.YES } catch (e: RommException) {
                    // The game is gone, or RomM doesn't take such a picture: it wouldn't later either.
                    if (e.status in setOf(400, 404, 413, 422)) Sent.REFUSED else throw e
                }
                if (server() != of) return@synchronized
                change { l -> l.copy(shots = l.shots.map { if (it == s) it.copy(sent = outcome) else it }) }
            }
            refused?.let { throw it }
            if (server() == of) change { it.copy(error = null) }
        } catch (e: RommException) {
            if (server() == of) change { it.copy(error = if (e.status == 404) "This RomM doesn't keep play time." else e.message) }
            throw e
        }
    }

    private companion object { const val KEPT = 5_000 }
}

/**
 * The screenshots in [folders] taken while [play] was in front, as of [now]. While it's going on they wait until it's sure
 * the game is still the same; once it's [over] that won't be known any better, and they only have to be written.
 */
fun screenshotsOf(play: OpenPlay, over: Boolean, folders: List<File>, now: Long): List<File> = folders.flatMap { it.listFiles().orEmpty().toList() }
    .filter { f -> f.extension.lowercase() in PICTURES && !f.name.startsWith('.') && f.lastModified().let { play.covers(it) && now - it > if (over) WRITTEN_MS else PlayTracker.SETTLE_MS + 7_000 } && f.length() > 0 }
    .sortedBy { it.lastModified() }

private val PICTURES = setOf("png", "jpg", "jpeg", "webp")
private const val WRITTEN_MS = 2_000L

/** Apps that run games from ROMs, told by their names: few say they're games. */
object Emulators {
    private val NAMES = listOf(
        "com.retroarch", "org.dolphinemu", "org.ppsspp", "xendroid.", "aenu.", "com.armsx", "xyz.aethersx2", "net.aethersx2", "com.github.stenzek.duckstation", "com.flycast", "org.flycast",
        "dev.bananative.", "dev.nxnative.", "org.yuzu.", "dev.eden.", "dev.legacy.eden", "org.sudachi.", "org.citron.", "org.uzuy.", "skyline.", "org.kenjinx", "org.ryujinx",
        "org.citra", "org.azahar", "io.github.lime3ds", "io.github.borked3ds", "me.magnum.melonds", "com.dsemu.drastic", "org.mupen64plusae", "com.explusalpha.", "com.fastemulator.",
        "it.dbtecno.pizzaboy", "org.vita3k", "net.rpcsx", "net.rpcs3", "com.swordfish.lemuroid", "org.scummvm", "com.seleuco.mame4", "org.devmiyax.yabasanshiro", "info.cemu.cemu", "com.izzy2lost.", "com.sbro.", "com.nostalgiaemulators.",
        "com.johnemulators", "org.openbor", "com.epsxe", "org.redream", "io.recompiled.redream", "com.reicast", "com.androidemu.", "com.hydra.",
    )
    fun known(pkg: String): Boolean = NAMES.any { pkg.startsWith(it, ignoreCase = true) }
}
