package app.rommsync.data

import java.nio.file.StandardCopyOption
import app.rommsync.romm.FolderPullDestination
import app.rommsync.jobs.Jobs
import app.rommsync.jobs.said
import app.rommsync.roms.Sizes
import app.rommsync.romm.ResumeMark
import app.rommsync.romm.RommException
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.util.concurrent.CancellationException

/** Does [work] for each of [items] in turn, given its label and the bytes before it and in all, and sums up how it went. */
internal fun <T> Jobs.Progress.each(items: List<T>, did: String, name: (T) -> String, size: (T) -> Long, work: Jobs.Progress.(T, String, Long, Long) -> Unit): String? {
    val doing = if (did == "pulled") "Downloading" else "Uploading"
    val total = items.sumOf(size)
    val problems = ArrayList<String>()
    var base = 0L
    for ((i, item) in items.withIndex()) {
        val label = "$doing ${name(item)}" + if (items.size > 1) " (${i + 1} of ${items.size})" else ""
        step(label)
        try {
            if (isCancelled()) throw CancellationException("Cancelled")
            work(item, label, base, total)
        } catch (e: CancellationException) {
            val done = i - problems.size
            throw CancellationException(if (done == 0) e.said() else "${e.said()} after $done $did")
        } catch (e: Exception) {
            // Refused one, it refuses them all.
            if ((e as? RommException)?.status in setOf(401, 403)) throw e
            problems += if (items.size == 1) e.said() else "${name(item)}: ${e.said()}"
        }
        base += size(item)
    }
    if (problems.isEmpty()) return null
    if (problems.size == items.size) throw IOException(problems.joinToString("; "))
    warn()
    return "Not $did: ${problems.joinToString("; ")}"
}

/**
 * Downloads a file of [size] bytes to [dest], in Library Root [root], with [fetch]: into the hidden
 * staging folder there (as [id]) first, so it's whole before it shows up, and on the same volume, so
 * moving it is quick. Over a file already there only to [replace] it, which stays until then. [still] throws if it's not to be put there after all.
 */
internal fun Jobs.Progress.deliver(root: File, id: String, dest: File, size: Long, still: () -> Unit, replace: Boolean = false, fetch: (File, ResumeMark) -> Unit) {
    fun taken() = IOException("something of that name is already in ${dest.parentFile?.name}/")
    if (dest.exists() && !(replace && dest.isFile)) throw taken()
    dest.parentFile?.mkdirs()
    if (dest.parentFile?.isDirectory != true) throw IOException("the folder ${dest.parent} can't be made")
    val staging = File(File(root, FolderPullDestination.STAGING), id)
    try {
        staging.deleteRecursively()
        if (!staging.mkdirs()) throw IOException("${staging.parentFile?.parent} can't be written to")
        val free = staging.usableSpace
        if (free in 1 until size) throw IOException("not enough space: ${Sizes.format(size)} needed, ${Sizes.format(free)} free")
        val got = File(staging, "file")
        fetch(got, ResumeMark(File(staging, "mark")))
        // Cancelled, or connected elsewhere, just as the last of it came.
        if (isCancelled()) throw CancellationException("Cancelled")
        still()
        try { if (replace) Files.move(got.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING) else Files.move(got.toPath(), dest.toPath()) } catch (e: FileAlreadyExistsException) { throw taken() }
    } finally {
        staging.deleteRecursively()
        // Only goes if it's empty.
        staging.parentFile?.delete()
    }
}
