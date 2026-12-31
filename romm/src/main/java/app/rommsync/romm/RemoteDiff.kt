package app.rommsync.romm

import app.rommsync.roms.Titles
import app.rommsync.roms.RomHashes
import java.io.File

/**
 * One game in a Library platform folder as the Remote Library sees it: a ROM file directly in the
 * folder, or a folder of files (a disc's cue sheet and tracks, a `<Game>.m3u` folder, a folder
 * game). That's also how RomM sees a platform folder, one ROM per entry.
 */
data class LocalGame(val file: File, val isDir: Boolean, val size: Long) {
    val name: String get() = file.name
}

/** How a local game and a RomM ROM were found to be the same. */
enum class PairedBy { NAME, HASH, FORMAT, TITLE }

data class Paired(val local: LocalGame, val rom: RommRom, val by: PairedBy)

data class PlatformDiff(val both: List<Paired>, val deviceOnly: List<LocalGame>, val remoteOnly: List<RommRom>)

/**
 * Pairs the games in one Library platform folder (from every Library Root) with the ROMs of the
 * RomM platform mapped to it:
 *
 * 1. **Name**: the same file or folder name, ignoring case, a game RomM keeps in a folder with its DLC
 *    and updates going by its file's name as well ([RommRom.gameFile]); a folder also pairs with `<folder>.zip`,
 *    which is how a folder game is pushed.
 * 2. **Contents**: a file whose SHA-1, or CRC-32 and size, equals a ROM's or one of its files';
 *    a zip whose entries' CRC-32s include all of a ROM's files'; a folder holding a file whose
 *    remembered SHA-1 equals one of a ROM's files'. Files are hashed only when their size equals
 *    an unpaired ROM file's ([hashOf] decides whether to hash or use a remembered hash).
 * 3. **Format**: the same name but for the extension, both being formats of one kind of dump (`Game.iso`
 *    here, `Game.rvz` on RomM, which may have converted it), when only one on each side has it.
 * 4. **Title**: the same title once tags and the extension are set aside, the disc numbers
 *    agreeing, when only one game on each side has it (a CHD here, a zip on the server).
 */
object RemoteDiff {
    fun diff(
        local: List<LocalGame>,
        remote: List<RommRom>,
        /** Hashes of a plain file, or null to skip it (too big, unreadable). */
        hashOf: (File) -> RomHashes?,
        /** Remembered hashes only (no hashing), for files inside folders. */
        knownHash: (File) -> RomHashes? = { null },
        /** CRC-32s of a zip's or 7z's entries. */
        archiveCrcs: (File) -> Set<Long> = { emptySet() },
        isCancelled: () -> Boolean = { false },
    ): PlatformDiff {
        val whole = remote.associateBy { it.id }
        // DLC, updates and such beside a game on RomM say nothing about which game it is.
        val roms = remote.map { it.gameAlone() }
        val both = ArrayList<Paired>()
        val taken = HashSet<Int>()
        // By the folder's name too: a game's folder here may be just like RomM's.
        val byName = (roms.map { it.fsName.lowercase() to it } + roms.mapNotNull { r -> whole.getValue(r.id).fsName.lowercase().takeIf { it != r.fsName.lowercase() }?.let { it to r } })
            .groupBy({ it.first }, { it.second })
        var left = ArrayList<LocalGame>()
        for (g in local) {
            val key = g.name.lowercase()
            val rom = (byName[key].orEmpty() + if (g.isDir) byName["$key.zip"].orEmpty() else emptyList()).firstOrNull { it.id !in taken }
            if (rom != null) { taken += rom.id; both += Paired(g, rom, PairedBy.NAME) } else left += g
        }

        // Contents.
        fun free() = roms.filter { it.id !in taken }
        val index = ContentIndex(free())
        val sizes = free().flatMap { r -> listOf(r.size) + r.files.map { it.size } }.toSet()
        val stillLeft = ArrayList<LocalGame>()
        for (g in left) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
            val hit = when {
                g.isDir -> {
                    val shas = g.file.listFiles()?.filter { it.isFile }?.mapNotNull { knownHash(it)?.sha1?.lowercase() }?.toSet().orEmpty()
                    if (shas.isEmpty()) null else index.first(shas.flatMap(index::filesBySha), taken)
                }
                else -> {
                    val h = if (g.size in sizes) hashOf(g.file) else null
                    h?.let { index.first(index.bySha(it.sha1), taken) ?: index.first(index.byCrc(it.crc, it.size), taken) }
                        ?: archiveCrcs(g.file).takeIf { it.isNotEmpty() }?.let { index.first(index.within(it), taken) }
                }
            }
            if (hit != null) { taken += hit.id; both += Paired(g, hit, PairedBy.HASH) } else stillLeft += g
        }
        left = stillLeft

        // Formats.
        val localByStem = left.filter { !it.isDir }.groupBy { RomFormats.stem(it.name) }
        val romsByStem = free().filter { !it.isFolder }.groupBy { RomFormats.stem(it.fsName) }
        left = left.filterTo(ArrayList()) { g ->
            val stem = if (g.isDir || tracksBeside(g, left)) null else RomFormats.stem(g.name)
            val r = stem?.takeIf { localByStem[it]?.size == 1 }?.let { romsByStem[it]?.singleOrNull() } ?: return@filterTo true
            taken += r.id
            both += Paired(g, r, PairedBy.FORMAT)
            false
        }

        // Titles, only where one game on each side has the title. A game patched with RomM ("Game (USA)
        // (patched-Hack)") is another game than the original, and than one patched with something else.
        // Nor is an update or DLC, by its title id, the game: it has the same title.
        fun key(name: String) = Triple(Titles.title(name), RommRom.extraById(name), Titles.tags(name).firstOrNull { it.startsWith("patched-") })
        // One that only its tags call an update or DLC may be the whole game with it, but not beside another file of the game.
        val localByTitle = left.groupBy { key(it.name) }.mapValues { (_, l) -> l.filter { RommRom.extraByName(it.name) == null }.ifEmpty { l } }
        val romsByTitle = free().groupBy { key(it.fsName) }
        val unpaired = ArrayList<LocalGame>()
        for (g in left) {
            val t = key(g.name)
            val rs = romsByTitle[t]
            val r = rs?.singleOrNull()
            if (t.first.isNotEmpty() && r != null && localByTitle[t]?.singleOrNull() == g && Titles.score(g.name, r.fsName) != null) {
                taken += r.id
                both += Paired(g, r, PairedBy.TITLE)
            } else unpaired += g
        }
        return PlatformDiff(both.map { it.copy(rom = whole.getValue(it.rom.id)) }, unpaired, remote.filter { it.id !in taken })
    }

    /** Whether [g] is a cue sheet with its tracks beside it among [games]: it's only a small part of the game, and the tracks would be left over. */
    private fun tracksBeside(g: LocalGame, games: List<LocalGame>): Boolean = g.name.endsWith(".cue", true) &&
        games.any { !it.isDir && it.name.endsWith(".bin", true) && it.name.startsWith(g.name.dropLast(4), true) }

    /** Finds [roms] by what's in them without going through all of them for each game here. ROMs are given by their place in the list. */
    private class ContentIndex(private val roms: List<RommRom>) {
        private val shas = HashMap<String, MutableList<Int>>()
        private val fileShas = HashMap<String, MutableList<Int>>()
        private val crcs = HashMap<Pair<Long, Long>, MutableList<Int>>()
        /** The CRC-32s an archive has to have to be that ROM, by the first of them. */
        private val wanted = HashMap<Long, MutableList<Pair<Int, List<Long>>>>()

        init {
            for ((i, r) in roms.withIndex()) {
                fun <K> HashMap<K, MutableList<Int>>.add(key: K) { getOrPut(key) { ArrayList(1) }.let { if (it.lastOrNull() != i) it += i } }
                r.sha1?.let { shas.add(it.lowercase()) }
                crc(r.crc)?.let { crcs.add(it to r.size) }
                val fileCrcs = r.files.map { crc(it.crc) }
                for ((f, c) in r.files zip fileCrcs) {
                    f.sha1?.lowercase()?.let { shas.add(it); fileShas.add(it) }
                    c?.let { crcs.add(it to f.size) }
                }
                // Every file's CRC must be known: one small file's alone would pair too much.
                val want = if (r.files.isNotEmpty()) fileCrcs.takeIf { l -> l.all { it != null } }?.filterNotNull().orEmpty() else listOfNotNull(crc(r.crc))
                want.firstOrNull()?.let { wanted.getOrPut(it) { ArrayList(1) } += i to want }
            }
        }

        fun bySha(sha1: String): List<Int> = shas[sha1.lowercase()].orEmpty()
        fun filesBySha(sha1: String): List<Int> = fileShas[sha1.lowercase()].orEmpty()
        fun byCrc(crc: Long, size: Long): List<Int> = crcs[crc to size].orEmpty()
        /** Those an archive with files of these [crcs] holds all of. */
        fun within(crcs: Set<Long>): List<Int> = crcs.flatMap { c -> wanted[c].orEmpty().filter { (_, want) -> crcs.containsAll(want) }.map { it.first } }

        /** The first in RomM's order of [found] that isn't [taken]. */
        fun first(found: List<Int>, taken: Set<Int>): RommRom? = found.filter { roms[it].id !in taken }.minOrNull()?.let(roms::get)
    }

    /** RomM sends CRC-32s as hex strings. */
    fun crc(s: String?): Long? = s?.trim()?.takeIf { it.isNotEmpty() }?.toLongOrNull(16)
}
