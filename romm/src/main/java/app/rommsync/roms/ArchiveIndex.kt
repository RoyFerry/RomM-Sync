package app.rommsync.roms

import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.zip.ZipFile
import java.io.File
import java.io.IOException

/** A file inside a .zip or .7z, with the CRC-32 the archive records for it (null if none). */
data class ArchiveEntry(val name: String, val size: Long, val crc: Long?)

/**
 * What an archive holds, read from its directory without unpacking anything. Enough to match
 * against what RomM lists by CRC-32 and size, whatever the archive itself is called.
 */
object ArchiveIndex {
    fun isArchive(f: File) = f.extension.lowercase() in setOf("zip", "7z")

    fun entries(archive: File): List<ArchiveEntry> = when (archive.extension.lowercase()) {
        "zip" -> ZipFile.builder().setFile(archive).get().use { zf ->
            zf.entries.toList().filter { !it.isDirectory }
                .map { ArchiveEntry(normalize(it.name), it.size, it.crc.takeIf { c -> c >= 0 }) }
        }
        "7z" -> {
            val layout = runCatching { SevenZipLayout.read(archive) }.getOrNull()
            if (layout != null) {
                layout.files.map { ArchiveEntry(normalize(it.name ?: archive.nameWithoutExtension), it.size, it.crc) } +
                    layout.emptyFiles.map { ArchiveEntry(normalize(it ?: archive.nameWithoutExtension), 0, 0L) }
            } else {
                sevenZ(archive).use { sz ->
                    sz.entries.filter { !it.isDirectory }.map {
                        ArchiveEntry(
                            normalize(it.name ?: archive.nameWithoutExtension),
                            if (it.hasStream()) it.size else 0,
                            if (it.hasCrc) it.crcValue else null,
                        )
                    }
                }
            }
        }
        else -> throw IOException("Not an archive: ${archive.name}")
    }

    /**
     * An entry's path made relative and tidy: `./` and empty segments are dropped. A path that
     * names nothing (like `./`) or climbs out with `..` is refused.
     */
    private fun normalize(name: String): String {
        val parts = name.replace('\\', '/').split('/').filter { it.isNotEmpty() && it != "." }
        if (parts.isEmpty() || ".." in parts) throw IOException("Blocked unsafe path: $name")
        return parts.joinToString("/")
    }

    /**
     * commons-compress allocates a .7z's dictionary on the Java heap. Past this it throws a
     * MemoryLimitException (an IOException) instead of running out of memory. Only the list of files is read here, which takes little.
     */
    private fun sevenZ(archive: File): SevenZFile {
        val limitKb = (Runtime.getRuntime().maxMemory() / 1024 / 4).coerceAtMost(64L shl 10).toInt()
        return SevenZFile.builder().setFile(archive).setMaxMemoryLimitKb(limitKb).get()
    }
}
