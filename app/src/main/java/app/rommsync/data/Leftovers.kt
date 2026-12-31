package app.rommsync.data

import java.io.File

/**
 * Folders of an earlier run that nothing needs any more. Deleting one can take a while, so as the app starts it's only
 * moved out of the way, into [trash], and what this run puts in its place is safe from [delete].
 */
class Leftovers(private val trash: File) {
    /** Moves [folders] out of the way, or deletes one that can't be moved. */
    fun setAside(folders: List<File>) {
        val there = folders.filter { it.exists() }
        if (there.isEmpty()) return
        trash.mkdirs()
        // Those of a run that ended before it got to them may be there still.
        there.forEach { f -> if (!f.renameTo(File(trash, "${f.name}-${java.util.UUID.randomUUID()}"))) f.deleteRecursively() }
    }

    /** Blocks. */
    fun delete() { trash.deleteRecursively() }
}
