package app.rommsync.roms

import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CancellationException
import java.util.zip.CRC32

/** The hashes DATs list for a file. [sha1] is lowercase hex. */
data class RomHashes(val size: Long, val crc: Long, val sha1: String)

object Hashes {
    /**
     * CRC-32 and SHA-1 of [file] in one read. [onProgress] gets bytes read so far.
     * Throws [CancellationException] as soon as [isCancelled] says so.
     */
    fun of(file: File, isCancelled: () -> Boolean = { false }, onProgress: (Long) -> Unit = {}): RomHashes {
        val crc = CRC32()
        val sha1 = MessageDigest.getInstance("SHA-1")
        val buf = ByteArray(1 shl 20)
        var done = 0L
        file.inputStream().use { input ->
            while (true) {
                if (isCancelled()) throw CancellationException("Hashing cancelled")
                val n = input.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
                sha1.update(buf, 0, n)
                done += n
                onProgress(done)
            }
        }
        return RomHashes(done, crc.value, sha1.digest().joinToString("") { "%02x".format(it) })
    }
}
