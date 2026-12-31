package app.rommsync.roms

import java.io.File

/** Emulator save files and save states in the Save Folders, as Save Sync and the Library browser see them. */
object SaveFiles {
    /** Save files (not save states). */
    val EXTS = setOf("srm", "sav", "rtc", "eep", "sra", "fla", "mpk", "mcd", "mcr", "dsv")

    /**
     * The save files in [folders]: at the top, and one level down (RetroArch's "sort saves by
     * core"), hidden ones left out. Paired with the subfolder's name, if in one.
     */
    fun list(folders: List<File>): List<Pair<File, String?>> = folders.flatMap { root ->
        val top = root.listFiles()?.filter { !it.name.startsWith(".") }.orEmpty()
        top.filter { it.isFile }.map { it to null } +
            top.filter { it.isDirectory && !isBackupFolder(it) }.flatMap { d -> d.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.map { it to d.name }.orEmpty() }
    }.filter { it.first.extension.lowercase() in EXTS && !isBackup(it.first.name) }

    /** PokeDaisy's own copies of a save (`Game.backup-20261228-203520.sav`), and the folder it keeps them in: they're no game's current save. */
    private val BACKUP = Regex("""\.backup-\d{8}-\d{6}\.[^.]+$""", RegexOption.IGNORE_CASE)
    fun isBackup(name: String): Boolean = BACKUP.containsMatchIn(name)
    fun isBackupFolder(dir: File): Boolean = dir.name.equals("pokedaisy-backups", true)

    /** The cartridge clock mGBA and others write after the save memory, in bytes: a GBA's, and a Game Boy's, old and new. It's there without anything saved. */
    private val CLOCKS = longArrayOf(16, 44, 48)

    /** More than any cartridge's save memory. */
    private const val MAX_CARTRIDGE = 1L shl 20

    /** How much of a save of [size] bytes is its memory, always a power of two, without the clock after it. */
    private fun memoryOf(size: Long): Long = CLOCKS.map { size - it }.firstOrNull { it in 512..MAX_CARTRIDGE && it.countOneBits() == 1 } ?: size

    /** Whether a save of [size] bytes has a clock after its memory. */
    fun hasClock(size: Long): Boolean = memoryOf(size) != size

    /** Whether [f] is a save memory nothing was ever saved in, as an emulator makes on starting a game: all FF or all 00, or empty. A clock after it doesn't count. */
    fun isBlank(f: File): Boolean = f.isFile && runCatching {
        var left = memoryOf(f.length())
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            var first: Byte? = null
            while (left > 0) {
                val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                if (n < 0) break
                left -= n
                for (i in 0 until n) {
                    val v = first ?: buf[i].also { first = it }
                    if (buf[i] != v || v != 0.toByte() && v != 0xFF.toByte()) return@use false
                }
            }
            true
        }
    }.getOrDefault(false)

    /** Whether a save of [size] bytes with this MD5 [hash] is blank, as [isBlank] has it, going by those alone. One that [hasClock] can't be told so. */
    fun isBlank(size: Long, hash: String?): Boolean {
        if (hash == null || size !in 0..MAX_BLANK) return false
        return listOf(0xFF.toByte(), 0.toByte()).any { v ->
            val d = java.security.MessageDigest.getInstance("MD5")
            val buf = ByteArray(minOf(size, 64L * 1024).toInt().coerceAtLeast(1)) { v }
            var left = size
            while (left > 0) { val n = minOf(left, buf.size.toLong()).toInt(); d.update(buf, 0, n); left -= n }
            d.digest().joinToString("") { "%02x".format(it) }.equals(hash, true)
        }
    }
    /** More than any one game's save memory; memory cards are written to as they're made. */
    private const val MAX_BLANK = 16L shl 20

    /** Save files by the name they're saved under (a game's ROM name), lowercased. */
    fun byName(folders: List<File>): Map<String, List<File>> = list(folders).map { it.first }.groupBy { it.nameWithoutExtension.lowercase() }

    /** RetroArch's save states: `Game.state`, `Game.state1`..., `Game.state.auto` (not their `.png` thumbnails). */
    private val STATE = Regex("""^(.+)\.state(\d+|\.auto)?$""", RegexOption.IGNORE_CASE)

    /** The game name a save state is named after ("Game" for `Game.state3`), or null if [name] isn't a state's. */
    fun stateBase(name: String): String? = STATE.find(name)?.groupValues?.get(1)

    /** The save states in [folders], at the top and one level down (RetroArch's "sort states by core"), paired with the subfolder's name. */
    fun states(folders: List<File>): List<Pair<File, String?>> = folders.flatMap { root ->
        val top = root.listFiles()?.filter { !it.name.startsWith(".") }.orEmpty()
        top.filter { it.isFile }.map { it to null } +
            top.filter { it.isDirectory && !isBackupFolder(it) }.flatMap { d -> d.listFiles()?.filter { it.isFile && !it.name.startsWith(".") }?.map { it to d.name }.orEmpty() }
    }.filter { stateBase(it.first.name) != null }

    /**
     * Whether state [f] can't be whole, as one is left when the emulator is killed or storage runs full while it's written: empty,
     * nothing but zeros, or shorter than RetroArch's own headers in it say. One without those, which some cores and older
     * versions write, only if it's less than half of [usual] bytes, the size of another copy of it.
     */
    fun isBrokenState(f: File, usual: Long = 0): Boolean = f.isFile && runCatching {
        java.io.RandomAccessFile(f, "r").use { raf ->
            val length = raf.length()
            val head = ByteArray(minOf(length, 20).toInt()).also(raf::readFully)
            fun starts(with: String) = head.size >= with.length && with.indices.all { head[it] == with[it].code.toByte() }
            when {
                starts("#RZIPv") -> !wholeRzip(raf, length, head)
                starts("RASTATE") -> !wholeRastate(raf, length)
                else -> length < usual / 2 || head.all { it == 0.toByte() } && onlyZeros(f)
            }
        }
    }.getOrDefault(false)

    /** RetroArch's compressed file: a header with the size of a chunk and of it all unpacked, then each chunk after its packed size. */
    private fun wholeRzip(raf: java.io.RandomAccessFile, length: Long, head: ByteArray): Boolean {
        if (head.size < 20) return false
        val b = java.nio.ByteBuffer.wrap(head).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val chunk = b.getInt(8).toLong() and 0xFFFFFFFFL
        var left = b.getLong(12)
        // RetroArch writes the size last: with none, it didn't get that far.
        if (chunk == 0L || left <= 0) return false
        var at = 20L
        while (left > 0) {
            if (at + 4 > length) return false
            val packed = uint(raf, at)
            at += 4 + packed
            if (packed == 0L || at > length) return false
            left -= chunk
        }
        return true
    }

    /** RetroArch's state: blocks, each with a name of four letters and its size, filled up to a multiple of 8 bytes. The last is "END ". */
    private fun wholeRastate(raf: java.io.RandomAccessFile, length: Long): Boolean {
        var at = 8L
        while (at + 8 <= length) {
            val name = ByteArray(4).also { raf.seek(at); raf.readFully(it) }
            if (String(name, Charsets.ISO_8859_1) == "END ") return true
            // Nothing was written from here on.
            if (name.all { it == 0.toByte() }) return false
            at += 8 + ((uint(raf, at + 4) + 7) and 7L.inv())
        }
        return false
    }

    private fun uint(raf: java.io.RandomAccessFile, at: Long): Long {
        raf.seek(at)
        return Integer.reverseBytes(raf.readInt()).toLong() and 0xFFFFFFFFL
    }

    private fun onlyZeros(f: File): Boolean = f.inputStream().use { input ->
        val buf = ByteArray(64 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; for (i in 0 until n) if (buf[i] != 0.toByte()) return false }
        true
    }

    /** RetroArch's thumbnail of state [f] (`Game.state1.png`), if it made one. */
    fun stateThumbnail(f: File): File? = File(f.parentFile, f.name + ".png").takeIf { it.isFile }
}
