package app.rommsync.data

import app.rommsync.jobs.Jobs
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommException
import app.rommsync.romm.RommJobs
import app.rommsync.romm.RommPlatforms
import app.rommsync.romm.RommRom
import app.rommsync.ui.AppJobs
import java.io.File
import java.io.IOException
import java.util.concurrent.CancellationException
import java.util.concurrent.ConcurrentHashMap

/** Deletes games: from the device, or from RomM with all RomM has of them. As Jobs, comparing again after. */
class GameDeletes(
    private val jobs: Jobs,
    private val generation: () -> Int,
    private val client: (Int) -> RommClient,
    private val roots: () -> List<File>,
    /** The ROM of an id as last heard from the RomM connected to. */
    private val known: (Int) -> RommRom?,
    private val compare: () -> Unit,
) {
    /** The Job last started for each, by the connection and [GameItem.key]. */
    private val started = ConcurrentHashMap<Pair<Int, String>, Long>()

    fun jobOf(game: GameItem): Long? = started[generation() to game.key]

    /** Starts [work], unless the game is being deleted already, as when the button is pressed twice. */
    private fun run(game: GameItem, label: String, work: suspend Jobs.Progress.(Int) -> String?): Long = synchronized(started) {
        val gen = generation()
        started[gen to game.key]?.takeIf { jobs.stateOf(it) in setOf("waiting", "running") }?.let { return it }
        jobs.run(label, subject = game.title) { work(gen) }.also { started[gen to game.key] = it }
    }

    /** Deletes [game] from the device: if RomM is to have it too, only while it does, else the only copy there may be. */
    fun fromDevice(game: GameItem): Long {
        val current = current(game)
        return run(game, AppJobs.DELETE) { gen -> deleteHere(game, gen, current) }
    }

    /** Whether [game]'s ROM is from the RomM connected to now, not one from just before: ids mean other games there. */
    private fun current(game: GameItem): Boolean = game.romId == null || known(game.romId).let { it != null && it.platformId == game.rom?.platformId && it.name == game.rom?.name }

    /** Deletes [f] and what's in it. A link goes itself, not what it leads to, which may be anywhere. */
    private fun deleteTree(f: File): Boolean {
        if (f.isDirectory && !java.nio.file.Files.isSymbolicLink(f.toPath())) f.listFiles()?.forEach(::deleteTree)
        return f.delete()
    }

    private fun deleteHere(game: GameItem, gen: Int, current: Boolean): String {
        val path = game.path ?: throw IOException("It isn't on this device")
        if (game.romId != null) {
            if (!current) throw CancellationException(RommJobs.CONNECTION_CHANGED)
            // The comparison may be old: RomM is asked now whether it still has the game.
            val rom = client(gen).romOrNull(game.romId) ?: throw IOException("Not deleted: ${game.title} is no longer on RomM")
            if (rom.platformId != game.rom?.platformId || rom.fsName != game.rom?.fsName) throw IOException("Not deleted: RomM has a different game in place of ${game.title}. Compare again")
            if (!rom.hasGame) throw IOException("Not deleted: RomM has lost the files of ${game.title}")
        }
        val f = File(path)
        // Only inside a platform folder of a Library Root, never a root or platform folder itself.
        val inside = RommPlatforms.validFolder(game.folder) && roots().any { r -> f.canonicalPath.startsWith(File(r, game.folder).canonicalPath + File.separator) }
        if (!inside) throw IOException("$path isn't in a platform folder")
        if (!f.exists()) throw IOException("$path isn't there any more")
        // Nothing can bring back one RomM doesn't have, so it has to be just what was shown.
        if (game.romId == null && f.walkTopDown().filter { it.isFile }.sumOf { it.length() } != game.size) throw IOException("not deleted: it changed since the last comparison. Compare again")
        if (!deleteTree(f)) { compare(); throw IOException("Couldn't delete all of $path") }
        compare()
        return if (game.romId != null) "Deleted ${f.name}; RomM still has it" else "Deleted ${f.name}"
    }

    /** Deletes [game]'s whole entry from RomM with all its files there, for everyone who uses that RomM. */
    fun fromRomm(game: GameItem): Long {
        val shown = game.rom!!
        val current = current(game)
        return run(game, AppJobs.DELETE_THERE) { gen ->
            if (!current) throw CancellationException(RommJobs.CONNECTION_CHANGED)
            val api = client(gen)
            // Asked now, as it's all gone after: another device may have added to it.
            val now = api.romOrNull(shown.id)
            if (now != null) {
                fun RommRom.what() = listOf(platformId, fsName, size, files.map { it.fullPath to it.size }.toSet())
                if (now.what() != shown.what()) throw IOException("not deleted: it changed on RomM. Compare again")
                api.deleteRom(shown.id)
            }
            compare()
            null
        }
    }

    private fun RommClient.romOrNull(id: Int): RommRom? = try { rom(id) } catch (e: RommException) { if (e.status == 404) null else throw e }
}
