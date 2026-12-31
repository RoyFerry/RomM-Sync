package app.rommsync.data

import app.rommsync.jobs.Jobs
import app.rommsync.jobs.said
import app.rommsync.roms.Platforms
import app.rommsync.roms.SaveFiles
import app.rommsync.romm.ByteSteps
import app.rommsync.romm.FolderSaves
import app.rommsync.romm.PlatformFolder
import app.rommsync.romm.RemoteReport
import app.rommsync.romm.RommPlatforms
import app.rommsync.romm.RommRom
import app.rommsync.ui.AppJobs
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException

/** What a file the user adds is. */
enum class AddKind(val label: String, val extra: ExtraKind? = null) {
    GAME("Game"),
    UPDATE(ExtraKind.UPDATE.one, ExtraKind.UPDATE), DLC(ExtraKind.DLC.one, ExtraKind.DLC), MOD(ExtraKind.MOD.one, ExtraKind.MOD),
    PATCH(ExtraKind.PATCH.one, ExtraKind.PATCH), RECOMP(ExtraKind.RECOMP.one, ExtraKind.RECOMP),
    SAVE("Save"),
}

/** A file the user picked, wherever it is. [size] is null where that isn't known. */
class PickedFile(val name: String, val size: Long?, val open: () -> InputStream, val delete: () -> Boolean)

/** Where a file would go: one of [places], which the user chooses from if there are several. Or the [problem] that keeps it from being added. [note] is what else to know. */
data class AddPlan(val places: List<File> = emptyList(), val problem: String? = null, val note: String? = null)

/**
 * Files the user picks, from their downloads say, put where they belong on this device and then uploaded to RomM. Each is
 * whole before it shows up there, and nothing is written over but a save, which is backed up.
 */
class AddFiles(
    private val jobs: Jobs,
    private val rootFor: (String) -> File,
    /** The last comparison, and a new one inside a Job. */
    private val report: () -> RemoteReport?,
    private val compare: (Jobs.Progress) -> RemoteReport,
    /** Uploads the game at a path, as a Job. */
    private val push: (String) -> Unit,
    private val extras: Extras,
    /** SaveSync's: where a game's save of a type can go, and putting it there. */
    private val savePlaces: (RemoteReport, Int, String) -> List<File>,
    private val placeSave: (File, (File) -> Unit) -> Unit,
    private val sync: () -> Unit,
    private val warnOfMove: () -> Boolean,
) {
    /** Where [name] would go as [kind], for [platform] and unless it's a game itself [game]. Reads storage. */
    fun plan(name: String, kind: AddKind, platform: PlatformItem?, game: GameItem?): AddPlan {
        if (platform == null) return AddPlan(problem = "Choose a platform.")
        val folder = platform.folder ?: return AddPlan(problem = "Pick a folder on ${platform.name}'s page first.")
        if (!RommPlatforms.validName(name)) return AddPlan(problem = "Its name isn't valid on this device. Rename it first.")
        if (kind != AddKind.GAME && game == null) return AddPlan(problem = "Choose a game.")
        return runCatching {
            when (kind) {
                AddKind.GAME -> free(File(PlatformFolder.gamesDir(File(rootFor(folder), folder)), name))
                AddKind.SAVE -> save(name, platform, game!!)
                else -> free(extras.placeFor(game!!, kind.extra!!, name).second).let {
                    if (it.problem != null) it
                    else if (game.romId == null) it.copy(note = "Won't be uploaded: this game isn't on RomM.")
                    else if (warnOfMove() && game.rom?.isFolder == false) it.copy(note = "RomM will move this game into its own folder to hold extras.")
                    else it
                }
            }
        }.getOrElse { AddPlan(problem = it.said().replaceFirstChar(Char::uppercase).trimEnd('.') + ".") }
    }

    private fun free(dest: File) = if (dest.exists()) AddPlan(problem = "${dest.name} is already in ${dest.parentFile?.name}/.") else AddPlan(listOf(dest))

    private fun save(name: String, platform: PlatformItem, game: GameItem): AddPlan {
        if (FolderSaves.platformOf(platform.slug.orEmpty()) != null) return AddPlan(problem = "${platform.name} saves are folders, which can't be added here.")
        val romId = game.romId ?: return AddPlan(problem = "Upload this game to sync its saves.")
        if (!game.hasFile) return AddPlan(problem = "Download this game to sync its saves.")
        val ext = name.substringAfterLast('.', "")
        if (ext.lowercase() !in SaveFiles.EXTS) return AddPlan(problem = "This isn't a save file. Use ${SaveFiles.EXTS.joinToString(" ") { ".$it" }}")
        val places = savePlaces(report() ?: return AddPlan(problem = "Compare with RomM first."), romId, ext)
        if (places.isEmpty()) return AddPlan(problem = "Pick a save folder for ${platform.name} in Settings first.")
        return AddPlan(places, note = if (places.singleOrNull()?.exists() == true) "Replaces the existing save, backing it up first." else null)
    }

    /** Adds [file] as [kind] at [dest], one of its [plan]'s places. With [remove], it's then deleted from where it was picked. As a Job. */
    fun add(file: PickedFile, kind: AddKind, platform: PlatformItem, game: GameItem?, games: List<GameItem>, dest: File, remove: Boolean): Long = jobs.run(AppJobs.ADD, subject = file.name) {
        val where = "${dest.parentFile?.name}/"
        val label = "Copying to $where"
        step(label)
        if (kind == AddKind.SAVE) withoutSyncs {
            placeSave(dest) {
                copy(file, it, label)
                // Maybe the very file picked, which isn't to be deleted after.
                if (dest.isFile && dest.length() == it.length() && dest.readBytes().contentEquals(it.readBytes())) throw IOException("this save is already there")
            }
        }
        else deliver(rootFor(platform.folder!!), "add-${System.nanoTime()}", dest, file.size ?: 0, still = {}) { got, _ -> copy(file, got, label) }
        // It's all there now, whatever comes of the upload.
        val left = remove && !runCatching { file.delete() }.getOrDefault(false)
        if (left) warn()
        progress(0, -1)
        val had = try {
            when (kind) {
                AddKind.GAME -> {
                    step("Comparing with RomM")
                    val g = compare(this).games.firstOrNull { it.path == dest.path } ?: throw IOException("it isn't recognized as a game")
                    if (g.romId == null) push(dest.path)
                    g.romId != null
                }
                AddKind.SAVE -> { sync(); false }
                else -> extras.added(game!!, games, kind.extra!!, dest) == null && game.romId != null
            }
        } catch (e: CancellationException) { throw CancellationException("It's in $where, but wasn't uploaded") }
        catch (e: Exception) { throw IOException("It's in $where, but wasn't uploaded: ${e.said()}", e) }
        listOfNotNull("RomM already has it".takeIf { had }, "The original couldn't be deleted".takeIf { left }).joinToString(". ").ifEmpty { null }
    }

    private fun Jobs.Progress.copy(file: PickedFile, to: File, label: String) {
        val bytes = ByteSteps(this, label)
        val total = file.size ?: -1
        var done = 0L
        file.open().use { from ->
            to.outputStream().use { out ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    if (isCancelled()) throw CancellationException("Cancelled")
                    val n = from.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    done += n
                    progress(done, total)
                    if (total > 0) bytes.at(done, total)
                }
                out.fd.sync()
            }
        }
        if (file.size != null && done != file.size) throw IOException("only part of it could be read")
    }

    companion object {
        private val PATCHES = setOf("ips", "ups", "bps", "ppf", "rup", "aps", "bdf", "pmsr", "vcdiff", "xdelta")
        /** The systems, by [Platforms.system], whose games alone have files of a type. */
        private val TYPES = mapOf(
            "gb" to "gb", "gbc" to "gbc", "gba" to "gba", "nes" to "nes", "sfc" to "snes", "smc" to "snes", "n64" to "n64", "z64" to "n64", "v64" to "n64", "nds" to "nds",
            "3ds" to "n3ds", "cia" to "n3ds", "cci" to "n3ds", "rvz" to "gc", "gcm" to "gc", "wbfs" to "wii", "wua" to "wiiu", "nsp" to "switch", "xci" to "switch", "nsz" to "switch", "xcz" to "switch",
            "nup" to "switch", "gg" to "gamegear", "sms" to "mastersystem", "md" to "genesis", "gen" to "genesis", "pce" to "pcengine", "cdi" to "dreamcast", "gdi" to "dreamcast", "xex" to "xbox360",
        )

        /** What [name] looks to be. */
        fun kindOf(name: String): AddKind {
            val ext = name.substringAfterLast('.', "").lowercase()
            return when {
                ext == "nup" -> AddKind.RECOMP
                ext in SaveFiles.EXTS -> AddKind.SAVE
                ext in PATCHES -> AddKind.PATCH
                else -> when (RommRom.extraByName(name)?.let(ExtraKind::inGame)) { ExtraKind.UPDATE -> AddKind.UPDATE; ExtraKind.DLC -> AddKind.DLC; else -> AddKind.GAME }
            }
        }

        /** The one of [platforms] whose games are of [name]'s type, if there's just one. */
        fun platformOf(name: String, platforms: List<PlatformItem>): PlatformItem? {
            val system = TYPES[name.substringAfterLast('.', "").lowercase()]?.let(Platforms::system) ?: return null
            return platforms.filter { p -> listOfNotNull(p.folder, p.slug?.let(RommPlatforms::folderOf)).any { Platforms.system(it) == system } }.singleOrNull()
        }

        /** The one of [games] that the file [name] is of or for, going by its name. */
        fun gameOf(name: String, games: List<GameItem>): GameItem? {
            val stem = name.substringBeforeLast('.')
            games.filter { g -> listOfNotNull(g.path?.let { File(it).name }, g.rom?.fsName, g.fileName).any { it.equals(stem, true) || it.substringBeforeLast('.').equals(stem, true) } }.singleOrNull()?.let { return it }
            val file = LocalExtra(File("/$name"), ExtraKind.MOD)
            val key = Extras.match(listOf(file), games, emptyMap()).getValue(file).singleOrNull()
            return games.firstOrNull { it.key == key }
        }
    }
}
