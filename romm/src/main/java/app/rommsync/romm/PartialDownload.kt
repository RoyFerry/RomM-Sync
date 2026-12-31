package app.rommsync.romm

import java.io.File
import java.io.IOException

/**
 * How much of one file's download is safely on the disk, and which version of it on the server
 * ([Mark.validator], its ETag or date): kept in [file] so a later try can carry on from there.
 */
class ResumeMark(private val file: File) {
    data class Mark(val bytes: Long, val validator: String)

    fun load(): Mark? = runCatching {
        val (bytes, validator) = file.readText().split('\n', limit = 2)
        Mark(bytes.toLong(), validator).takeIf { it.bytes > 0 && it.validator.isNotBlank() }
    }.getOrNull()

    fun save(m: Mark) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeText("${m.bytes}\n${m.validator}")
        if (!tmp.renameTo(file)) { tmp.delete(); throw IOException("couldn't note how far the download got") }
    }

    fun clear() { file.delete() }
}

/**
 * The folder one ROM is downloaded into before it's delivered. What an interrupted pull got stays
 * in it, with a [ResumeMark] per file under [MARKS], for the next pull of the same ROM.
 */
internal class PullStaging(val dir: File) {
    private val marks = File(dir, MARKS)
    private val of = File(marks, "rom")

    /** Makes the folder ready for the ROM [signature] describes: empty, unless it holds part of that very ROM. Returns the bytes it has. */
    fun open(signature: String): Long {
        if (runCatching { of.readText() }.getOrNull() != signature) {
            dir.deleteRecursively()
            marks.mkdirs()
            of.writeText(signature)
        }
        return kept()
    }

    fun mark(fileId: Int?) = ResumeMark(File(marks, "file-${fileId ?: 0}"))

    /** Bytes a next try needn't download again. */
    fun kept(): Long = marks.listFiles { f -> f.name.startsWith("file-") && !f.name.endsWith(".tmp") }.orEmpty().sumOf { ResumeMark(it).load()?.bytes ?: 0 }

    companion object {
        /** Hidden, as no ROM's name is, so it never clashes with one. */
        const val MARKS = ".resume"
    }
}

/** What interrupted pulls leave in a [PullDestination]'s staging folder. */
object InterruptedPulls {
    /** How long part of a ROM waits to be carried on with. */
    const val KEEP_MS = 7 * 24 * 60 * 60_000L

    /** Clears out staging folder [staging] (a folder per ROM), except parts of ROMs from the last [KEEP_MS] that a pull can carry on with. */
    fun sweep(staging: File, now: Long = System.currentTimeMillis()) {
        staging.listFiles()?.forEach { rom ->
            val last = File(rom, PullStaging.MARKS).walkTopDown().maxOfOrNull { it.lastModified() } ?: 0L
            if (now - last > KEEP_MS || PullStaging(rom).kept() == 0L) rom.deleteRecursively()
        }
        // Only goes if it's empty.
        staging.delete()
    }
}
