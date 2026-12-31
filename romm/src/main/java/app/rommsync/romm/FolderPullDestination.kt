package app.rommsync.romm

import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

/**
 * Downloads go straight into the platform folder their RomM platform is paired with, under
 * RomM's name: in the Library Root that already has that folder, else the first one, and in its
 * "ROMs" folder if that's where its games are. They're
 * downloaded into a hidden `.rommsync` folder on the same volume first, so a game never shows up
 * half-written, and moved into place only when whole, never over anything already there.
 */
class FolderPullDestination(private val roots: () -> List<File>) : PullDestination {
    /** The root a platform folder is in (or would go in). */
    fun rootFor(folder: String): File {
        val rs = roots().filter { it.isDirectory }
        if (rs.isEmpty()) throw IOException("add a ROM folder in Settings first")
        return rs.firstOrNull { File(it, folder).isDirectory } ?: rs.first()
    }

    override fun refuse(rom: RommRom, folder: String): String? =
        File(rootFor(folder), folder).let { dir -> listOf(dir, PlatformFolder.gamesDir(dir)) }.firstOrNull { d -> File(d, rom.fsName).let { it.exists() && !(rom.isFolder && onlyExtras(it)) } }?.let { "something named ${rom.fsName} is already in $folder/" }

    override fun staging(rom: RommRom, folder: String): File = File(File(rootFor(folder), STAGING), rom.id.toString())

    override fun deliver(rom: RommRom, folder: String, got: File): File {
        // Into the root it was downloaded in (`<root>/.rommsync/<id>/<name>`), so the move stays on one
        // volume even if the roots changed meanwhile: a move across volumes is a slow copy that can be cut short.
        val root = got.parentFile?.parentFile?.takeIf { it.name == STAGING }?.parentFile ?: rootFor(folder)
        val dest = File(PlatformFolder.gamesDir(File(root, folder)), rom.fsName)
        dest.parentFile?.mkdirs()
        // Its updates or DLC were downloaded before it: it joins them, over none of them.
        if (got.isDirectory && onlyExtras(dest)) return join(got, dest, folder)
        try {
            Files.move(got.toPath(), dest.toPath())
        } catch (e: FileAlreadyExistsException) {
            throw IOException("something named ${rom.fsName} arrived in $folder/ meanwhile")
        } catch (e: Exception) {
            throw IOException("couldn't move it into $folder/: ${e.message}")
        }
        return dest
    }

    /** Whether [dir] is a game's folder with no more in it than its updates, DLC and such. */
    private fun onlyExtras(dir: File): Boolean = dir.isDirectory && dir.walkTopDown().filter { it.isFile }.all { f ->
        f.relativeTo(dir).invariantSeparatorsPath.let { '/' in it && RommRom.isExtrasFolder(it.substringBefore('/')) }
    }

    private fun join(got: File, dest: File, folder: String): File {
        val files = got.walkTopDown().filter { it.isFile }.map { it to File(dest, it.relativeTo(got).path) }.toList()
        files.firstOrNull { it.second.exists() }?.let { throw IOException("something named ${it.second.name} is already in $folder/${dest.name}/") }
        try {
            for ((from, to) in files) { to.parentFile?.mkdirs(); Files.move(from.toPath(), to.toPath()) }
        } catch (e: Exception) {
            throw IOException("couldn't move all of it into $folder/${dest.name}/: ${e.message}")
        }
        return dest
    }

    override fun delivered(files: List<File>) {
        roots().forEach { File(it, STAGING).delete() }
    }

    override fun sweep() {
        roots().forEach { InterruptedPulls.sweep(File(it, STAGING)) }
    }

    companion object {
        const val STAGING = ".rommsync"
    }
}
