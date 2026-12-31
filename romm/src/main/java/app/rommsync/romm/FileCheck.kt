package app.rommsync.romm

import app.rommsync.roms.ArchiveEntry
import app.rommsync.roms.ArchiveIndex
import app.rommsync.roms.RomHashes
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Whether a game's files here hold what RomM's do. UNCHECKED: only reading them would tell, which nobody
 * has asked for yet. UNKNOWN: nothing would, as RomM has no hash of its file or has it in another format.
 */
enum class CheckState { SAME, DIFFERS, UNCHECKED, UNKNOWN }

/**
 * How a game here compares with RomM's. Where they differ, [sizes] says that their sizes do, and [files]
 * names some of the [count] files that differ or are missing here, for a game of several. [mark] tells that
 * difference from another: it changes with either side.
 */
@Serializable
data class FileCheck(val state: CheckState, val sizes: Boolean = false, val files: List<String> = emptyList(), val count: Int = files.size, val mark: String? = null)

/**
 * Compares a game's files with RomM's by what RomM lists of them: size, CRC-32 and SHA-1.
 *
 * RomM doesn't hash every file as it is. Of an archive it hashes what's inside, and lists each file in it;
 * of one inside a game's folder, only the biggest file in it. A CHD has a hash of the disc in its header, the
 * same however it's compressed. Some platforms (Switch, PS3 and others) it doesn't hash at all: only the size
 * tells there.
 */
internal class FileChecker(
    /** A file's hashes, or null if they aren't known and it isn't to be read for them. */
    private val hashOf: (File) -> RomHashes?,
    /** What's in an archive here, or null if that can't be read. */
    private val entriesOf: (File) -> List<ArchiveEntry>?,
    /** Whether files may be read. Without it, only what takes no time is looked at. */
    private val read: Boolean,
    /** What archives looked into before came to. */
    private val kept: CheckStore = CheckStore(),
) {
    fun check(game: LocalGame, rom: RommRom): FileCheck {
        // Gone or changed since it was listed, as when its SD card was taken out: nothing to go by.
        if (if (game.isDir) !game.file.isDirectory else !game.file.isFile || game.file.length() != game.size) return UNCHECKED
        val c = compare(game, rom)
        if (c.state != CheckState.DIFFERS) return c
        // A folder's own size and time change with every save an emulator keeps in it.
        val here = if (game.isDir) "${c.files} ${c.count}" else stamp(game.file)
        return c.copy(mark = "$here ${signature(rom.files.ifEmpty { listOf(whole(rom)) })}")
    }

    private fun compare(game: LocalGame, rom: RommRom): FileCheck {
        if (game.isDir) return folder(game.file, rom)
        val alone = rom.gameAlone()
        if (!alone.isFolder) return file(game.file, whole(alone))
        // One file here, several there: the same only as an archive of them all.
        val own = own(alone).map { it.second }
        val theirs = own.map { f -> RemoteDiff.crc(f.crc)?.let { f.size to it } }
        if (!ArchiveIndex.isArchive(game.file) || theirs.isEmpty() || null in theirs) return UNKNOWN
        return keeping(game.file, own) {
            val mine = entriesOf(game.file)?.map { it.size to it.crc }
            if (mine != null && mine.size == theirs.size && mine.toSet() == theirs.toSet()) SAME else UNKNOWN
        }
    }

    /** What the archive [f] came to against [there] the last time, or else what it [comes] to now. */
    private fun keeping(f: File, there: List<RommRomFile>, comes: () -> FileCheck): FileCheck {
        val here = stamp(f)
        val sign = signature(there)
        return kept.get(f.path, here, sign) ?: comes().also { if (it.state != CheckState.UNCHECKED) kept.put(f.path, here, sign, it) }
    }

    private fun file(f: File, there: RommRomFile): FileCheck =
        if (ArchiveIndex.isArchive(f)) keeping(f, listOf(there)) { told(f, there) } else told(f, there)

    private fun told(f: File, there: RommRomFile): FileCheck {
        if (there.missing) return UNKNOWN
        val sizes = there.size > 0 && f.length() != there.size
        val ext = there.fileName.substringAfterLast('.', "")
        val packedHere = ArchiveIndex.isArchive(f)
        return when {
            // A .zip and a .7z of the same are of different sizes.
            packedHere && ArchiveIndex.isArchive(File(there.fileName)) -> archives(f, there, sizes, sizes && f.extension.equals(ext, true))
            packedHere -> unpackedThere(f, there, ext)
            !f.extension.equals(ext, true) -> if (there.members.isNullOrEmpty()) otherFormat(f, there, sizes) else packedThere(f, there.members)
            else -> alike(f, there, sizes)
        }
    }

    /** Two files of one format, neither a zip nor 7z. */
    private fun alike(f: File, there: RommRomFile, sizes: Boolean): FileCheck {
        if (f.extension.equals("chd", true)) {
            // Older RomMs give the header's hash as the file's, which then has no CRC-32.
            val want = there.chdSha1?.ifBlank { null } ?: there.sha1?.takeIf { there.crc.isNullOrBlank() && it.isNotBlank() }
            val have = want?.let { chdSha1(f) }
            if (have != null) return if (have.equals(want, true)) SAME else differs(sizes)
            // One of an older kind has no such hash; one cut short is another file, whatever is in it.
            if (want != null && sizes) return if (chdCutShort(f)) differs(true) else UNKNOWN
        }
        if (sizes) return differs(true)
        if (f.extension.equals("chd", true) && there.crc.isNullOrBlank()) return UNKNOWN
        // RomM hashes what's in these, which can't be told from out here.
        if (!hashed(there) || f.extension.lowercase() in PACKED) return UNKNOWN
        val h = hashOf(f) ?: return UNCHECKED
        return if (matches(h, there)) SAME else if (looksPacked(f)) UNKNOWN else differs(false)
    }

    /** Files of two formats ("Game.iso", "Game.rvz"): they can be the same, but not be told to differ. */
    private fun otherFormat(f: File, there: RommRomFile, sizes: Boolean): FileCheck {
        if (sizes || !hashed(there)) return UNKNOWN
        val h = hashOf(f) ?: return UNCHECKED
        return if (matches(h, there)) SAME else UNKNOWN
    }

    /** [bySize]: whether their sizes alone, [sizes], make them different. */
    private fun archives(f: File, there: RommRomFile, sizes: Boolean, bySize: Boolean): FileCheck {
        val theirs = there.members.orEmpty().filterNot { leftOut(it.name) }
        val crc = RemoteDiff.crc(there.crc)
        if (!sizes && theirs.isEmpty() && crc == null) return UNKNOWN
        // Most likely the same: not worth opening each archive for, at every comparison.
        if (!sizes && !read) return UNCHECKED
        val mine = entriesOf(f)?.takeIf { l -> l.all { it.crc != null } } ?: return if (bySize) differs(true) else UNKNOWN
        if (theirs.isEmpty()) {
            // RomM's hash is of the biggest file in it, or of them all, or of the archive: only a match says something.
            val match = crc != null && mine.maxByOrNull { it.size }?.crc == crc
            return if (match && (mine.size == 1 || !sizes)) SAME else if (bySize && !match) differs(true) else UNKNOWN
        }
        if (theirs.any { sum(it) == null }) return if (bySize) differs(true) else UNKNOWN
        val counted = mine.filterNot { leftOut(it.name) }
        val left = HashMap<Pair<Long, Long?>, Int>()
        counted.forEach { left.merge(it.size to it.crc, 1, Int::plus) }
        fun take(k: Pair<Long, Long?>): Boolean = (left[k] ?: 0).let { n -> if (n > 0) left[k] = n - 1; n > 0 }
        val lacking = theirs.filterNot { take(it.size to sum(it)) }
        val more = counted.filter { take(it.size to it.crc) }
        // What RomM is set to leave out isn't listed: an archive of the same size has it too, then.
        if (lacking.isEmpty() && (more.isEmpty() || !sizes)) return SAME
        // A disc as an .iso in the one and as a .cue and .bin in the other.
        if (counted.isNotEmpty() && lacking.size == theirs.size && theirs.none { t -> counted.any { ext(it.name) == ext(t.name) } }) return UNKNOWN
        val names = (lacking.map { it.name } + more.map { it.name }).map { it.substringAfterLast('/') }.distinct()
        return if (theirs.size == 1 && counted.size == 1) differs(bySize) else some(names)
    }

    /** An archive here, and a file as it is on RomM. */
    private fun unpackedThere(f: File, there: RommRomFile, ext: String): FileCheck {
        val crc = RemoteDiff.crc(there.crc) ?: return UNKNOWN
        val mine = entriesOf(f)?.filterNot { leftOut(it.name) }?.singleOrNull() ?: return UNKNOWN
        return if (mine.crc == crc && (there.size <= 0 || mine.size == there.size)) SAME else if (mine.crc != null && ext(mine.name) == ext.lowercase()) differs(false) else UNKNOWN
    }

    /** A file as it is here, and in an archive on RomM. */
    private fun packedThere(f: File, members: List<RommArchiveMember>): FileCheck {
        val apart = if (members.size == 1 && ext(members[0].name) == f.extension.lowercase()) differs(false) else UNKNOWN
        val alike = members.filter { it.size == f.length() }
        if (alike.isEmpty()) return apart
        if (alike.any { sum(it) == null }) return UNKNOWN
        val h = hashOf(f) ?: return UNCHECKED
        return if (alike.any { RemoteDiff.crc(it.crc) == h.crc }) SAME else apart
    }

    /** A game that's a folder here. What's in it that RomM doesn't have says nothing: emulators and frontends add files. */
    private fun folder(dir: File, rom: RommRom): FileCheck {
        val theirs = if (rom.isFolder) own(rom) else {
            val f = whole(rom)
            // An upload makes a zip of the folder, with the folder in it.
            f.members?.takeIf { it.isNotEmpty() }?.map { m ->
                val name = m.name.replace('\\', '/')
                val rel = if (name.startsWith("${dir.name}/", true)) name.drop(dir.name.length + 1) else name
                rel to RommRomFile(0, rel.substringAfterLast('/'), size = m.size, crc = m.crc?.ifBlank { null })
            } ?: listOf(f.fileName to f)
        }.filter { (rel, _) -> shown(rel) }
        val (here, lacking) = theirs.map { (rel, f) -> Triple(rel, File(dir, rel), f) }.partition { it.second.isFile }
        // None of them by name: the game in another format, or under other names.
        if (here.isEmpty()) return UNKNOWN
        val checked = here.map { (rel, f, there) -> rel to file(f, there).state }
        val wrong = checked.filter { it.second == CheckState.DIFFERS }.map { it.first } + lacking.map { it.first }
        return when {
            wrong.isNotEmpty() -> some(wrong)
            checked.any { it.second == CheckState.UNCHECKED } -> UNCHECKED
            checked.any { it.second == CheckState.UNKNOWN } -> UNKNOWN
            else -> SAME
        }
    }

    companion object {
        private val SAME = FileCheck(CheckState.SAME)
        private val UNCHECKED = FileCheck(CheckState.UNCHECKED)
        val UNKNOWN = FileCheck(CheckState.UNKNOWN)
        private fun differs(sizes: Boolean) = FileCheck(CheckState.DIFFERS, sizes)
        private fun some(files: List<String>) = FileCheck(CheckState.DIFFERS, files = files.take(3), count = files.size)

        /** What RomM unpacks to hash, and this app can't. */
        private val PACKED = setOf("rar", "tar", "gz", "bz2", "xz", "tgz", "tbz2", "txz")

        /** What RomM leaves out of games unless told otherwise. */
        private val LEFT_OUT = setOf("db", "tmp", "bak", "lock", "log", "cache", "crdownload")
        private fun leftOut(name: String) = name.substringAfterLast('/').let { n -> n.startsWith(".") || ext(n) in LEFT_OUT || n == "gamelist.xml" || n == "metadata.pegasus.txt" }

        private fun ext(name: String) = name.substringAfterLast('/').substringAfterLast('.', "").lowercase()

        /** Whether a download would put [rel] in the game's folder: not a hidden file, nor one outside it. */
        private fun shown(rel: String) = rel.isNotEmpty() && rel.split('/').none { it.startsWith(".") }

        /** RomM's file of a game that is one. */
        private fun whole(rom: RommRom): RommRomFile = rom.files.singleOrNull() ?: RommRomFile(0, rom.fsName, size = rom.size, crc = rom.crc, sha1 = rom.sha1)

        /** The files that are the game [rom], not its updates, DLC and such, by their paths in its folder. */
        private fun own(rom: RommRom): List<Pair<String, RommRomFile>> {
            val beside = rom.beside.map { it.second.id }.toSet()
            return rom.files.filter { it.id !in beside && !it.missing }.map { f -> rom.relPath(f).ifEmpty { f.fileName } to f }
                .filterNot { (rel, _) -> '/' in rel && RommRom.isExtrasFolder(rel.substringBefore('/')) }
        }

        /** The CRC-32 of [m]; an empty file has none worth giving. */
        private fun sum(m: RommArchiveMember): Long? = RemoteDiff.crc(m.crc) ?: 0L.takeIf { m.size == 0L }

        private fun stamp(f: File) = "${f.length()}|${f.lastModified()}"

        private fun hashed(f: RommRomFile) = !f.sha1.isNullOrBlank() || RemoteDiff.crc(f.crc) != null

        private fun matches(h: RomHashes, f: RommRomFile): Boolean =
            if (!f.sha1.isNullOrBlank()) h.sha1.equals(f.sha1, true) else RemoteDiff.crc(f.crc) == h.crc

        private fun start(f: File, n: Int): ByteArray = runCatching { f.inputStream().use { s -> ByteArray(n).let { b -> b.copyOf(s.read(b).coerceAtLeast(0)) } } }.getOrDefault(ByteArray(0))

        /** Whether [f] is an archive under another extension (a .vpk, say): RomM goes by what's in the file, and hashes the biggest file in it. */
        private fun looksPacked(f: File): Boolean {
            val b = start(f, 6)
            fun begins(vararg v: Int) = b.size >= v.size && v.indices.all { b[it] == v[it].toByte() }
            return begins(0x50, 0x4B, 0x03, 0x04) || begins(0x37, 0x7A, 0xBC, 0xAF) || begins(0x52, 0x61, 0x72, 0x21) ||
                begins(0x1F, 0x8B) || begins(0x42, 0x5A, 0x68) || begins(0xFD, 0x37, 0x7A, 0x58, 0x5A)
        }

        private fun number(b: ByteArray, at: Int, n: Int) = (at until at + n).fold(0L) { v, i -> (v shl 8) or (b[i].toLong() and 0xFF) }

        private fun chdHeader(f: File) = start(f, 124).takeIf { it.size == 124 && String(it, 0, 8, Charsets.ISO_8859_1) == "MComprHD" }

        /** Whether [f] isn't all of a CHD: the map of its parts, near its end, is missing then. Only version 5 says where that is. */
        private fun chdCutShort(f: File): Boolean = chdHeader(f)?.let { number(it, 12, 4) == 5L && number(it, 40, 8) >= f.length() } ?: true

        /** The hash of the disc in the header of the CHD [f], or null if it has none or was cut short. */
        fun chdSha1(f: File): String? {
            val b = chdHeader(f)?.takeIf { number(it, 12, 4) == 5L } ?: return null
            if (chdCutShort(f)) return null
            return b.copyOfRange(84, 104).takeIf { s -> s.any { it != 0.toByte() } }?.joinToString("") { "%02x".format(it) }
        }

        /** All that a check goes by of RomM's side: it holds until this changes. */
        fun signature(files: List<RommRomFile>): String {
            val d = MessageDigest.getInstance("MD5")
            fun add(vararg s: Any?) = d.update((s.joinToString("|") + "\n").toByteArray())
            // Of the rules above too: raise it when they change.
            add("1")
            files.forEach { f ->
                add(f.fullPath, f.fileName, f.size, f.crc, f.sha1, f.chdSha1, f.missing)
                f.members?.forEach { add(it.name, it.size, it.crc) }
            }
            return d.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

/** How the archives here compared with RomM's, kept in [file] so that they aren't opened again until they or RomM's change. In memory alone without one. */
class CheckStore(private val file: File? = null) {
    @Serializable private data class Entry(val here: String, val there: String, val check: FileCheck)

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), Entry.serializer())
    private val map: ConcurrentHashMap<String, Entry> by lazy {
        ConcurrentHashMap(file?.let { f -> runCatching { json.decodeFromString(serializer, f.readText()) }.getOrNull() }.orEmpty())
    }
    @Volatile private var dirty = false

    fun get(path: String, here: String, there: String): FileCheck? = map[path]?.takeIf { it.here == here && it.there == there }?.check

    fun put(path: String, here: String, there: String, check: FileCheck) {
        map[path] = Entry(here, there, check)
        dirty = true
    }

    /** Writes what's new since the last time. One at a time: a sync may compare while files are checked. */
    @Synchronized fun save() {
        val file = file?.takeIf { dirty } ?: return
        dirty = false
        // As for hashes: files on an SD card that's out aren't gone.
        map.keys.filter { val f = File(it); !f.exists() && f.parentFile?.isDirectory == true }.forEach { map.remove(it) }
        runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".tmp")
            tmp.writeText(json.encodeToString(serializer, HashMap(map)))
            if (!tmp.renameTo(file)) tmp.delete()
        }
    }
}
