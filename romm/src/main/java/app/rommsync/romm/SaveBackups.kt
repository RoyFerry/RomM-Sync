package app.rommsync.romm

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The copies made of saves and states before a sync replaces or removes them: a folder per moment
 * and reason (`20261221-181500-before-download/Game.srm`).
 *
 * Each folder notes where its files came from in [NOTE]. Names alone don't tell: two cores or two
 * platforms can each have a `Tetris.srm`, and pruning them together could delete one's only backup.
 */
object SaveBackups {
    internal const val NOTE = ".from.json"
    private val FOLDER = Regex("""\d{8}-\d{6}-.+""")
    private val json = Json { ignoreUnknownKeys = true }

    /** Backup [file] in a folder is of [path], made at [at]. */
    @Serializable
    private data class Origin(val file: String, val path: String, val at: Long)

    /** Copies [file] into [backups], under a folder for the moment [now] and [reason]. */
    @Synchronized
    fun add(backups: File, file: File, reason: String, now: Long): File {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(now))
        val dir = File(backups, "$stamp-$reason")
        // The newest is the last to be pruned, also when the clock was set back since the others.
        val last = folders(backups).flatMap(::origins).filter { it.path == file.path }.maxOfOrNull { it.at }
        val at = if (last != null && last >= now) last + 1 else now
        dir.mkdirs()
        val dest = if (file.isDirectory) {
            // A save folder goes in as one zip, named after its app and game ("dev.nxnative.android.peanuts-0100152000022000.zip").
            val app = Regex("Android/data/([^/]+)/").find(file.invariantSeparatorsPath)?.groupValues?.get(1) ?: file.parentFile?.name
            free(dir, listOfNotNull(app, file.name).joinToString("-"), "zip")
        } else free(dir, file.nameWithoutExtension, file.extension)
        try {
            copy(file, dest)
        } catch (e: Throwable) {
            // Half a backup is none, and would never be pruned.
            dest.delete()
            dir.delete() // only if nothing else is in it
            throw e
        }
        // The backup is good without its note; it's then only never pruned.
        runCatching { write(dir, origins(dir).filterNot { it.file.equals(dest.name, true) } + Origin(dest.name, file.path, at)) }
        return dest
    }

    private fun copy(file: File, dest: File) {
        if (file.isDirectory) {
            FolderSaves.zip(file, dest)
            val h = FolderSaves.hash(file)
            if (h == null || h != SaveSync.contentHash(dest)) throw IOException("backing up ${file.name} failed")
        } else {
            file.copyTo(dest)
            if (dest.length() != file.length()) throw IOException("backing up ${file.name} failed")
        }
    }

    private fun folders(backups: File): List<File> = backups.listFiles()?.filter { it.isDirectory && FOLDER.matches(it.name) && !linked(it) }.orEmpty().sortedBy { it.name }

    private fun free(dir: File, base: String, ext: String): File {
        val end = if (ext.isEmpty()) "" else ".$ext"
        var dest = File(dir, base + end)
        var n = 2
        while (dest.exists()) dest = File(dir, "$base ($n)$end").also { n++ }
        return dest
    }

    /**
     * Deletes all but the newest [keep] backups of each save or state in [backups]; at least one of
     * each always stays. Only files [add] noted are touched: older backups without a note, and
     * anything the user put there, stay. Returns how many were deleted.
     */
    @Synchronized
    fun prune(backups: File, keep: Int): Int {
        val dirs = folders(backups)
        val notes = dirs.associateWith { d ->
            // One note per file (the newest), as shared storage sees names: "a.srm" and "A.srm" are one file there.
            origins(d).asReversed().distinctBy { it.file.lowercase() }.asReversed()
                .filter { RommPlatforms.validName(it.file) && File(d, it.file).let { f -> f.isFile && !linked(f) } }
        }
        val old = notes.flatMap { (d, of) -> of.map { d to it } }.groupBy { it.second.path }.values
            .flatMap { of -> of.sortedBy { it.second.at }.dropLast(keep.coerceAtLeast(1)) }
        var deleted = 0
        for ((dir, gone) in old.groupBy({ it.first }, { it.second })) {
            val done = gone.filter { File(dir, it.file).delete() }
            if (done.isEmpty()) continue
            deleted += done.size
            val left = notes.getValue(dir) - done.toSet()
            runCatching {
                if (left.isNotEmpty()) write(dir, left)
                else {
                    File(dir, NOTE).delete()
                    dir.delete() // only if nothing else is in it
                }
            }
        }
        return deleted
    }

    /** A link could lead outside the backups. */
    private fun linked(f: File) = java.nio.file.Files.isSymbolicLink(f.toPath())

    private fun origins(dir: File): List<Origin> =
        runCatching { json.decodeFromString<List<Origin>>(File(dir, NOTE).readText()) }.getOrDefault(emptyList())

    private fun write(dir: File, origins: List<Origin>) {
        val tmp = File(dir, "$NOTE.tmp")
        try {
            tmp.writeText(json.encodeToString(origins))
            SaveSync.replace(tmp, File(dir, NOTE))
        } finally {
            tmp.delete()
        }
    }
}
