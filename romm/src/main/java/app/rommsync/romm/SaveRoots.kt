package app.rommsync.romm

import app.rommsync.roms.Platforms
import app.rommsync.roms.SaveFiles
import java.io.File

/**
 * The folders with saves (or save states) named after their games: [shared] ones for every platform,
 * but for those with folders of their [own], by [Platforms.system]. None there means that platform's
 * aren't synced. A platform's own folder that's missing isn't stood in for by the shared ones.
 */
class SaveRoots(shared: List<File>, private val own: Map<String, List<File>> = emptyMap()) {
    private val noneShared = shared.isEmpty()
    private val sharedGone = shared.firstOrNull { !it.isDirectory }
    private val shared = shared.filter { it.isDirectory }
    private val ownPaths = own.values.flatten().map { it.path }.toSet()
    private val sharedPaths = this.shared.map { it.path }.toSet()

    /** Every folder that's there. */
    val all: List<File> = (this.shared + own.values.flatten().filter { it.isDirectory }).distinctBy { it.path }

    /** Where the games in platform folder [folder] have theirs, of the folders that are there. */
    fun of(folder: String): List<File> = own[Platforms.system(folder)]?.filter { it.isDirectory } ?: shared

    /** Whether the platform in [folder] has no folder set, or is turned off. One that's set but missing is neither. */
    fun off(folder: String): Boolean = own[Platforms.system(folder)]?.isEmpty() ?: noneShared

    /**
     * A folder set for the platform in [folder] that isn't there, as its SD card is out, say. Its files are left
     * alone then, also those in its other folders: what's missing there may be in this one.
     */
    fun missing(folder: String): File? = own[Platforms.system(folder)].let { l -> if (l == null) sharedGone else l.firstOrNull { !it.isDirectory } }

    /** The games of [report] here (by RomM's id) whose platform has a folder [missing], with that folder. */
    fun away(report: RemoteReport): Map<Int, File> =
        report.games.filter { it.here != null && it.romId != null }.mapNotNull { g -> missing(g.folder)?.let { g.romId!! to it } }.toMap()

    /** Whether [f], of ROM [romId], is still where its platform has its files: the folders may have been changed since it was found. */
    fun stillUsed(f: File, romId: Int, report: RemoteReport?): Boolean {
        val games = report?.games.orEmpty().filter { it.romId == romId && it.here != null }
        // Without a comparison there's no telling its platform, which matters once one has its own setting.
        return if (games.isEmpty()) own.isEmpty() && kept(listOf(f)).isNotEmpty() else games.any { takes(it, f) }
    }

    /** At the top of a folder in [paths], or one level down where it's sorted by core. A core's own folder isn't. */
    private fun within(f: File, paths: Set<String>) = f.parent in paths || f.parentFile?.parentFile?.let { it.path in paths && core(it) == null } == true

    /** Those of [files], listed one level into every folder, that are looked at. */
    fun kept(files: List<File>): List<File> = files.distinctBy { it.path }.filter { f -> within(f, sharedPaths) || within(f, ownPaths) }

    /**
     * Which of [hits], the games [f] is named after, it can be of. In the shared folders a file is as
     * likely that of a game whose platform has since got another folder (or none), so those count too.
     */
    fun candidates(f: File, hits: List<RemoteGame>): List<RemoteGame> {
        if (own.isEmpty()) return hits
        val named = hits.filter { g -> own[Platforms.system(g.folder)]?.let { l -> within(f, l.map { it.path }.toSet()) } == true }
        if (named.isEmpty()) return if (within(f, sharedPaths)) hits else emptyList()
        return named + if (within(f, sharedPaths)) hits.filter { Platforms.system(it.folder) !in own } else emptyList()
    }

    /** Whether [f] is where [g]'s platform has its files. */
    fun takes(g: RemoteGame, f: File): Boolean = within(f, of(g.folder).map { it.path }.toSet())

    /** The core a folder of a platform's own is of: RetroArch's `saves/mGBA` stays mGBA's when it's picked itself. */
    private fun coreOfRoot(dir: File): String? {
        val parent = dir.parentFile ?: return null
        val sorted = parent.path in sharedPaths || parent.path in ownPaths || (parent.name.lowercase() in setOf("saves", "states") && parent.parentFile?.name.equals("RetroArch", true))
        return dir.name.takeIf { sorted }
    }

    /** The emulator (core) a file in [dir] counts as: the subfolder's name, or none at the top. */
    fun core(dir: File): String? = when (dir.path) {
        in sharedPaths -> null
        in ownPaths -> coreOfRoot(dir)
        else -> dir.name
    }

    /** Every folder a file that's synced can be in. */
    fun folders(): List<File> = (all + all.filter { core(it) == null }.flatMap(::subfolders)).distinctBy { it.path }

    /** Every core with a folder here. */
    fun cores(): List<String> = (all.mapNotNull { core(it) } + all.filter { core(it) == null }.flatMap { r -> subfolders(r).map { it.name } }).distinct()

    /** The folder a save of [emulator] goes in for the platform in [folder], or null if none here is for it. */
    fun target(folder: String, emulator: String?): File? {
        val roots = of(folder)
        // A core's own folder isn't for another's, nor for one of no known core: it would go back up as that core's.
        val open = roots.filter { core(it) == null }
        if (emulator == null) return open.firstOrNull()
        open.firstNotNullOfOrNull { r -> subfolders(r).firstOrNull { it.name.equals(emulator, true) } }?.let { return it }
        roots.firstOrNull { core(it).equals(emulator, true) }?.let { return it }
        // Saves sorted by core somewhere: a new core gets its folder there.
        return open.firstOrNull { subfolders(it).isNotEmpty() }?.let { File(it, emulator) } ?: open.firstOrNull()
    }

    private fun subfolders(r: File) = r.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") && !SaveFiles.isBackupFolder(it) }.orEmpty()
}
