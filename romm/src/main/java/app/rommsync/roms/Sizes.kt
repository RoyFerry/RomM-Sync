package app.rommsync.roms

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

object Sizes {
    /** Total size of the files under [f]. Reads each file's attributes once, which matters on SD cards. */
    fun of(f: File): Long {
        var size = 0L
        runCatching {
            Files.walkFileTree(f.toPath(), object : SimpleFileVisitor<Path>() {
                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile) size += attrs.size()
                    return FileVisitResult.CONTINUE
                }
                override fun visitFileFailed(file: Path, exc: IOException) = FileVisitResult.CONTINUE
            })
        }
        return size
    }

    /**
     * [part] of [whole], scaled to [to]: progress through one file as progress through a bigger
     * job. Done in floating point because `part * to` overflows a Long for multi-gigabyte discs
     * (4 GB x 4 GB is past 9.2e18), which once made a PS2 conversion's progress go negative.
     */
    fun scale(part: Long, whole: Long, to: Long): Long =
        if (whole <= 0) 0 else (to * (part.toDouble() / whole)).toLong().coerceIn(0, to)

    /** A byte count for people: "512 B", "3.4 MB", "120 GB". */
    fun format(bytes: Long): String {
        if (bytes < 0) return "?"
        if (bytes < 1024) return "$bytes B"
        val units = arrayOf("KB", "MB", "GB", "TB")
        var v = bytes / 1024.0
        var i = 0
        while (v >= 1024 && i < units.lastIndex) { v /= 1024; i++ }
        return String.format(Locale.US, if (v >= 100) "%.0f %s" else "%.1f %s", v, units[i])
    }
}
