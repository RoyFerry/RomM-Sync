package app.rommsync.romm

import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** Writes [text] to [to] by way of a file beside it that's flushed to the disk first, so a crash or a power cut leaves the old one or the new one, never an empty one. */
fun writeSynced(to: File, text: String) {
    to.absoluteFile.parentFile?.mkdirs()
    val tmp = File(to.path + ".tmp")
    try {
        FileOutputStream(tmp).use { out ->
            out.write(text.toByteArray())
            out.fd.sync()
        }
        if (!tmp.renameTo(to)) throw IOException("Couldn't replace ${to.name}")
    } catch (e: IOException) {
        tmp.delete()
        throw e
    }
}
