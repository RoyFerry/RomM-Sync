package app.rommsync.romm

import app.rommsync.roms.RomFiles
import java.io.File

/** Which entries of one Library platform folder are games, as the Remote Library compares them. */
object PlatformFolder {
    /** A Switch title id, as in `0100152000022000`. */
    private val TITLE_ID = Regex("[0-9A-Fa-f]{16}")

    /** A recompiler's working folder, `<title id>-work`, kept beside the game it was built from. */
    private val WORK = Regex("(${TITLE_ID.pattern})-work", RegexOption.IGNORE_CASE)

    /**
     * The games in [dir]: ROM files, and folders holding files. Games sorted into a "ROMs" or
     * "Games" folder count as the platform's own, hidden (`.ROMs`) too, as some frontends hide
     * them. Media, BIOS, update, DLC and mod folders aren't games, nor is a recompiler's
     * `<title id>-work` folder, nor the unpacked title it sits beside (`Name [<title id>]`).
     */
    fun games(dir: File): List<LocalGame> {
        val entries = entries(dir)
        val leftovers = leftovers(entries)
        return entries.filter { f ->
            when {
                f.name.startsWith(".") -> false
                !f.isDirectory -> RomFiles.isRom(f)
                else -> !RomFiles.isMediaFolder(f.name) && f !in leftovers
            }
        }.mapNotNull { f ->
            if (!f.isDirectory) return@mapNotNull LocalGame(f, false, f.length())
            val inside = f.walkTopDown().filter { it.isFile }.toList()
            // An empty folder isn't a game (and couldn't be pushed), nor is one with only a game's DLC, updates and such.
            if (inside.filter { !it.name.startsWith(".") }.all { it.relativeTo(f).invariantSeparatorsPath.let { p -> '/' in p && RommRom.isExtrasFolder(p.substringBefore('/')) } }) null else LocalGame(f, true, inside.sumOf { it.length() })
        }
    }

    /** The folders in [dir] a recompiler made a game from, `<title id>-work` and the unpacked title beside it: nothing in them is a game, an update or such. */
    fun leftovers(dir: File): Set<File> = leftovers(entries(dir))

    private fun leftovers(entries: List<File>): Set<File> {
        val folders = entries.filter { it.isDirectory }
        val built = folders.mapNotNull { WORK.matchEntire(it.name)?.groupValues?.get(1)?.uppercase() }.toSet()
        return folders.filter { f -> WORK.matches(f.name) || built.any { id -> f.name.uppercase().contains("[$id]") } }.toSet()
    }

    /** What's in [dir], and in its "ROMs" or "Games" folder. */
    private fun entries(dir: File): List<File> {
        val (containers, loose) = dir.listFiles().orEmpty().partition { it.isDirectory && isContainer(it.name) }
        return loose + containers.flatMap { it.listFiles().orEmpty().toList() }
    }

    /** Where in [dir] its games are: [dir] itself, or its "ROMs" or "Games" folder if they're all in that one. */
    fun gamesDir(dir: File): File {
        val games = games(dir)
        return games.map { it.file.parentFile }.distinct().singleOrNull() ?: dir
    }

    private fun isContainer(name: String) = RomFiles.isContainer(name.removePrefix("."))
}
