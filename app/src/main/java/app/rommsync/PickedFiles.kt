package app.rommsync

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.UUID

/** Files picked with Android's file picker, which may be on a cloud drive and have no path. */
object PickedFiles {
    fun nameOf(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
    }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    /** [name] as [copy] writes it: plain, not hidden, and without the quotes an upload couldn't have in it. */
    fun safeName(name: String): String = name.map { if (it == '/' || it == '\\' || it == '"' || it.code < 0x20) '_' else it }.joinToString("").trimStart('.').ifEmpty { "file" }

    /** Copies [uri] into a folder of its own in [into], under its [name]. Blocks. */
    fun copy(context: Context, uri: Uri, name: String, into: File): File {
        val f = File(File(into, UUID.randomUUID().toString()).apply { mkdirs() }, safeName(name))
        try {
            (context.contentResolver.openInputStream(uri) ?: throw IOException("It couldn't be opened")).use { from -> f.outputStream().use { from.copyTo(it) } }
        } catch (e: Exception) {
            f.parentFile?.deleteRecursively()
            throw if (e is IOException) e else IOException("It couldn't be read: ${e.message}", e)
        }
        return f
    }
}
