package app.rommsync.data

import app.rommsync.roms.Platforms
import app.rommsync.roms.ArchiveIndex
import app.rommsync.roms.Titles
import app.rommsync.romm.CheckState
import app.rommsync.romm.FileCheck
import app.rommsync.romm.RemoteGame
import app.rommsync.romm.RemoteReport
import app.rommsync.romm.RommRom
import java.io.File
import java.util.SplittableRandom

/** Where a game is. */
enum class Where { BOTH, DEVICE, ROMM }

/** A game as the screens show it: one RomM ROM, one game folder or file on the device, or both paired. An Android game is on the device as an app. */
data class GameItem(
    /** "r<rom id>" for a game RomM has, "d<path>" for one only on the device, "a<package>" for an app only on it. */
    val key: String,
    val title: String,
    val platformKey: String,
    val folder: String,
    val where: Where,
    val romId: Int?,
    val path: String?,
    val isDir: Boolean,
    /** Size on the device, else on RomM. */
    val size: Long,
    val fileName: String,
    val rom: RommRom?,
    /** How the two sides were matched when it's on both: "name", "hash" or "title". */
    val pairedBy: String? = null,
    /** The app it's installed as, for an Android game. */
    val installed: InstalledApp? = null,
    /** The package of an Android game that's installed, or that RomM has under the name backing it up gives. */
    val pkg: String? = null,
    /** Its recomp here, where that's all of it on the device: it counts as here, but its file can still be downloaded. */
    val recomp: String? = null,
    /** The paths of its updates, DLC and recomps lying among the platform's games here. */
    val loose: List<String> = emptyList(),
    /** Whether its files here are the same as RomM's, for one with files on both sides. */
    val check: FileCheck? = null,
    /** Whether the user has said not to warn that they differ. */
    val accepted: Boolean = false,
) {
    /** Whether its files here surely aren't those RomM has. */
    val differs: Boolean get() = check?.state == CheckState.DIFFERS

    /** Whether to warn of that. */
    val mismatch: Boolean get() = differs && !accepted

    /** What the user accepts a difference by: another version of the game, here or on RomM, is warned of again. */
    val differenceId: String? get() = path?.let { p -> check?.mark?.let { "$p\n$it" } }

    /** Whether it can be played here from a file: the game's own, or a recomp of it. */
    val hasFile: Boolean get() = path != null || recomp != null

    /** What it's ignored by: its path, or its package. */
    val ignoreId: String? get() = path ?: installed?.let { APP + it.pkg }

    val cover: String? get() = rom?.coverSmallPath ?: rom?.coverPath

    /**
     * Whether RomM's copy may not be, or not hold, all that's here: matched by title alone, by name with
     * another size, or by contents where only part of them need match (a folder, or what's in an archive).
     */
    val copyMayDiffer: Boolean get() = where == Where.BOTH && recomp == null && when {
        differs -> true
        // Of a folder, that says only that all of RomM's files are here.
        !isDir && check?.state == CheckState.SAME -> false
        pairedBy == "title" || pairedBy == "format" -> true
        rom == null -> false
        isDir -> !holdsFolder(rom)
        // Its updates and DLC on RomM aren't part of the file here.
        rom.gameFile != null -> copy(rom = rom.gameAlone()).copyMayDiffer
        pairedBy == "hash" -> ArchiveIndex.isArchive(File(fileName)) && rom.size != size && rom.files.none { it.size == size }
        else -> rom.size > 0 && rom.size != size
    }

    companion object {
        /** What an app's package has before it among what's ignored, where the rest are paths. */
        const val APP = "app:"
    }

    /** Whether [rom] is as big as this folder, or is the uncompressed zip of it that an upload makes: that's a little bigger. */
    private fun holdsFolder(rom: RommRom): Boolean =
        rom.size == size || (rom.isFolder && Extras.ids(rom).let { ids -> rom.files.filter { it.id !in ids }.sumOf { it.size } } == size) || (!rom.isFolder && rom.fsName.endsWith(".zip", true) && rom.size - size in 0..(64L shl 10) + size / 1000)
}

/** A platform: a RomM platform (and the folder paired with it), or a device folder RomM has no platform for. */
data class PlatformItem(
    /** "p<RomM platform id>" or "f<folder>". */
    val key: String,
    val id: Int?,
    val slug: String?,
    val name: String,
    val folder: String?,
    val both: Int,
    val deviceOnly: Int,
    val remoteOnly: Int,
    /** True when the user chose the folder rather than it being guessed. */
    val chosen: Boolean = false,
    /** A device folder RomM could get a platform for under its own name. */
    val addable: Boolean = false,
    /** Whether RetroAchievements has it. */
    val achievements: Boolean = false,
) {
    val total: Int get() = both + deviceOnly + remoteOnly
    val onDevice: Int get() = both + deviceOnly
    val onRomm: Int get() = both + remoteOnly
}

/** What on the device the user doesn't want to see: whole folders RomM has no platform for (by name), and games it doesn't have (by [GameItem.ignoreId]). */
data class Ignored(val folders: Set<String> = emptySet(), val games: Set<String> = emptySet())

/** Keeps the last thing worked out, and what it was worked out from. */
internal class Last<K, V> {
    @Volatile private var kept: Pair<K, V>? = null
    fun of(key: K, find: () -> V): V = kept?.takeIf { it.first == key }?.second ?: find().also { kept = key to it }
}

/** [platforms] and [games] are without what's ignored, which only looking it up by its key finds. */
class Library(
    val at: Long, val platforms: List<PlatformItem>, val games: List<GameItem>,
    private val ignoredPlatforms: List<PlatformItem> = emptyList(), private val ignoredGames: List<GameItem> = emptyList(),
) {
    private val byKey = (games + ignoredGames).associateBy { it.key }
    private val byPlatform = games.groupBy { it.platformKey }
    private val ignoredByPlatform = ignoredGames.groupBy { it.platformKey }

    /** The game with [key]. One only on the device gets another key once RomM has it: it's then found by its path. */
    fun game(key: String): GameItem? = byKey[key] ?: key.takeIf { it.startsWith("d") }?.drop(1)?.let { path -> games.firstOrNull { it.path == path } }
        ?: key.takeIf { it.startsWith("a") }?.drop(1)?.let { pkg -> games.filter { it.pkg == pkg }.maxByOrNull { it.romId ?: 0 } }
    fun platform(key: String): PlatformItem? = platforms.firstOrNull { it.key == key } ?: ignoredPlatforms.firstOrNull { it.key == key }
    /** A platform's games, without the ignored ones; all of them for an ignored folder. */
    fun gamesOf(platformKey: String): List<GameItem> = (if (isIgnored(platformKey)) ignoredByPlatform else byPlatform)[platformKey].orEmpty()
    /** A platform's games, the ignored ones too. */
    fun everyGameOf(platformKey: String): List<GameItem> = byPlatform[platformKey].orEmpty() + ignoredByPlatform[platformKey].orEmpty()
    /** How many of a platform's games are ignored. */
    fun ignoredOf(platformKey: String): Int = ignoredByPlatform[platformKey].orEmpty().size
    /** Whether the folder shown as [platformKey] is ignored as a whole. */
    fun isIgnored(platformKey: String): Boolean = ignoredPlatforms.any { it.key == platformKey }
    fun isIgnored(game: GameItem): Boolean = ignoredByPlatform[game.platformKey].orEmpty().any { it.key == game.key }

    // Kept once worked out: screens read these on every redraw, which a running Job causes several times a second.
    /** The files to upload. Not apps: those say they're games when they're emulators and such too, so it's up to the user which to back up. */
    val deviceOnly: List<GameItem> by lazy { games.filter { it.where == Where.DEVICE && it.path != null && it.romId == null && it.platformKey.startsWith("p") } }
    /** The games whose files here aren't the ones RomM has, and those of them the user said not to warn of. */
    val mismatched: List<GameItem> by lazy { games.filter { it.mismatch } }
    val accepted: List<GameItem> by lazy { games.filter { it.differs && it.accepted } }
    /** Those that only reading them would tell of, and those nothing would. */
    val unchecked: List<GameItem> by lazy { games.filter { it.check?.state == CheckState.UNCHECKED } }
    val uncheckable: List<GameItem> by lazy { games.filter { it.check?.state == CheckState.UNKNOWN } }
    /** RomM's newest games first, by when RomM added them (else by id). */
    val recent: List<GameItem> by lazy { games.filter { it.romId != null }.sortedWith(compareByDescending<GameItem> { it.rom?.createdAt.orEmpty() }.thenByDescending { it.romId }) }
    /** Some of the games on RomM and not here, with covers to show. */
    val missing: List<GameItem> by lazy { games.filter { it.where == Where.ROMM && it.cover != null }.take(30) }
    /** The ten platforms with the most games on the device, made up to ten by those with the most on RomM. */
    val top: List<PlatformItem> by lazy { platforms.filter { it.total > 0 }.sortedWith(compareByDescending<PlatformItem> { it.onDevice }.thenByDescending { it.onRomm }).take(10) }

    /** The platforms the Random widget can be kept to: RomM's, with games. */
    val pickable: List<PlatformItem> by lazy { platforms.filter { it.slug != null && it.onRomm > 0 } }

    /** Which of the platforms [chosen] (by slug) the Random widget is kept to; none means it picks from all. */
    fun pickedFrom(chosen: Set<String>): Set<String> = pickable.mapNotNull { it.slug }.filter { it in chosen }.toSet()

    /**
     * The game of the day [day] (days since 1970) among RomM's, from the platforms [chosen]. Each game
     * draws a number for the day and the lowest wins, so games coming and going seldom change the pick,
     * and every device shows the same one. Yesterday's pick sits out, if there's another game.
     */
    fun randomPick(day: Long, chosen: Set<String> = emptySet()): GameItem? = picks.of(day to chosen) { findPick(day, chosen) }
    private val picks = Last<Pair<Long, Set<String>>, GameItem?>()
    internal val remembered = Last<java.time.LocalDate, List<Anniversary>>()

    private fun findPick(day: Long, chosen: Set<String>): GameItem? {
        val slugs = pickedFrom(chosen)
        val keys = pickable.filter { slugs.isEmpty() || it.slug in slugs }.map { it.key }.toSet()
        val pool = games.filter { it.romId != null && it.platformKey in keys && it.rom?.missingFromFs != true }
        if (pool.size <= 2) return pool.sortedBy { it.romId }.getOrNull(if (pool.size == 2) (day and 1L).toInt() else 0)
        // The day's lowest two.
        fun best(on: Long) = pool.map { it to SplittableRandom((on shl 32) + it.romId!!).nextLong() }.sortedBy { it.second }.take(2).map { it.first }
        fun pick(on: Long): GameItem {
            val (first, second) = best(on)
            // What the day before showed matters only if it could be [first]; going back ends as soon as it can't.
            return if (first in best(on - 1) && pick(on - 1) === first) second else first
        }
        return pick(day)
    }

    /** Every ROM RomM listed. */
    val roms: List<RommRom> by lazy { games.mapNotNull { it.rom }.distinctBy { it.id } }

    val onRomm: Int by lazy { games.count { it.romId != null } }
    val onDevice: Int by lazy { games.count { it.where != Where.ROMM } }

    companion object {
        val EMPTY = Library(0, emptyList(), emptyList())

        /** The screens' view of a comparison, without what's [ignored]; [rom] gives RomM's details of a ROM it listed; [apps] are those installed; [accepted] the differences not to warn of ([GameItem.differenceId]). */
        fun of(report: RemoteReport, ignored: Ignored = Ignored(), apps: List<InstalledApp> = emptyList(), accepted: Set<String> = emptySet(), rom: (Int) -> RommRom?): Library {
            val ids = report.platforms.map { it.id }.toSet()
            fun platformKey(g: RemoteGame) = if (g.platformId != null && g.platformId in ids) "p${g.platformId}" else "f${g.folder}"
            val android = report.platforms.firstOrNull { it.slug == AndroidBackups.ANDROID }?.let { "p${it.id}" }
            val byPackage = if (android == null) emptyMap() else apps.associateBy { it.pkg }
            val files = report.games.map { g ->
                val r = g.romId?.let(rom)
                val where = when {
                    g.here != null && g.romId != null -> Where.BOTH
                    g.path != null -> Where.DEVICE
                    else -> Where.ROMM
                }
                val file = if (g.path != null) g.name else g.remoteName ?: g.name
                GameItem(
                    key = g.key,
                    title = r?.name?.takeIf { it.isNotBlank() } ?: Titles.stripExtension(file),
                    platformKey = platformKey(g),
                    folder = g.folder,
                    where = where,
                    romId = g.romId,
                    path = g.path,
                    isDir = g.isDir,
                    size = if (g.path != null) g.size else g.remoteSize,
                    fileName = file,
                    rom = r,
                    pairedBy = g.pairedBy,
                    recomp = g.recomp,
                    loose = g.loose,
                    check = g.check,
                ).let { if (it.differs && it.differenceId in accepted) it.copy(accepted = true) else it }
            }.map { g ->
                val pkg = if (g.platformKey == android) g.rom?.takeIf { it.hasGame }?.let(AndroidNames::parse)?.pkg else null
                val app = pkg?.let(byPackage::get)
                // A copy of its file in the ROM folder doesn't make it an app here.
                if (app != null) g.copy(where = Where.BOTH, installed = app, pkg = pkg) else if (g.path == null) g.copy(pkg = pkg) else g
            }
            val backedUp = files.mapNotNull { it.installed?.pkg }.toSet()
            val onlyHere = byPackage.values.filter { it.isGame && it.pkg !in backedUp }.map { a ->
                GameItem("a${a.pkg}", a.label, android!!, "", Where.DEVICE, null, null, isDir = false, size = a.size, fileName = a.pkg, rom = null, installed = a, pkg = a.pkg)
            }
            val paired = files.count { it.installed != null && it.path == null }
            val all = (files + onlyHere).sortedBy { it.title.lowercase() }
            // Only while RomM lacks them: a game or folder it has since got shows again.
            val folders = report.unpairedFolders.map { it.folder }.filter { it in ignored.folders }.map { "f$it" }.toSet()
            val (left, games) = all.partition { it.where == Where.DEVICE && (it.platformKey in folders || it.ignoreId in ignored.games) }
            val leftOf = left.groupingBy { it.platformKey }.eachCount()
            val platforms = report.platforms.map { p ->
                val key = "p${p.id}"
                val (more, moved) = if (key == android) onlyHere.size to paired else 0 to 0
                PlatformItem(key, p.id, p.slug, p.name, p.folder, p.both + moved, (p.deviceOnly + more - (leftOf[key] ?: 0)).coerceAtLeast(0), (p.remoteOnly - moved).coerceAtLeast(0), chosen = !p.guessed, achievements = p.achievements)
            } + report.unpairedFolders.map { u ->
                val key = "f${u.folder}"
                PlatformItem(key, null, null, Platforms.byFolder(u.folder)?.name ?: u.folder, u.folder, 0, if (key in folders) u.games else (u.games - (leftOf[key] ?: 0)).coerceAtLeast(0), 0, addable = u.addable)
            }
            val (gone, shown) = platforms.partition { it.key in folders }
            return Library(report.at, shown.sortedWith(compareBy({ it.onDevice == 0 }, { it.total == 0 }, { it.name.lowercase() })), games, gone, left)
        }
    }
}
