package app.rommsync.romm

import app.rommsync.roms.Titles
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * A save format, shared by every app that writes it. Its [tag] is the "emulator" a save has on
 * RomM, so Eden's and Peanuts' saves of a game are one save there.
 */
enum class SaveFormat(val tag: String, val label: String) {
    /** A Switch or Switch 2 game's save data, the files the game itself wrote. */
    SWITCH("switch-savedata", "Switch"),
    /** Xenia's content folder for one title: its saves and their headers. */
    XBOX360("xenia-content", "Xbox 360"),
    /** One PS3 save folder (PARAM.SFO and its files), as RPCS3 keeps it. */
    PS3("ps3-savedata", "PS3");

    companion object {
        fun ofTag(tag: String?): SaveFormat? = entries.firstOrNull { it.tag.equals(tag, true) }
    }
}

/** One game's save, kept by [app] as the folder [dir]. */
data class FolderSave(
    val dir: File,
    val app: String,
    val format: SaveFormat,
    /** The game's id: a Switch title id (16 hex), an Xbox 360 title id (8 hex) or a PS3 serial, upper case. */
    val id: String,
    /** The RomM slot: [FolderSaves.SLOT], [FolderSaves.DEVICE] (a Switch game's device save) or a PS3 save folder's name. */
    val slot: String,
    /** The app's package (two of its folders for one game are two profiles, not two apps). */
    val owner: String = app,
    /** Why this game's saves are to be left alone for now, if they are. */
    val held: Held? = null,
) {
    /** Its file name on RomM: one zip of the folder. */
    val fileName: String
        get() = when {
            format == SaveFormat.PS3 -> "$slot.zip"
            slot == FolderSaves.DEVICE -> "${id}_device.zip"
            else -> "$id.zip"
        }
}

/** Why a game's saves are left as they are, here and on RomM. */
enum class Held {
    /** Peanuts was stopped while it replaced the save, and finishes when it next opens the game. */
    UNFINISHED,
    /** The folder of an app of this format can't be reached, and what's in another app may be older than what's in it. */
    AWAY,
    /** A sync was cut off while it put RomM's save in place, and that isn't finished yet. */
    HALF,
}

/** Where apps keep their saves, by the app's name: only folders the user picked. A platform with none isn't synced. */
data class AppFolders(val chosen: Map<String, String> = emptyMap()) {
    /** The folders [app]'s saves may be in: its platform's, as the user picks one for all of its apps. Its own is first. */
    fun of(app: FolderApp): List<File> = of(FolderSaves.appsOf(app.platform)).sortedBy { it != chosen[app.name] }.map(::File)

    /** The folders picked for [apps], each once: more than one only if they were picked when each app had its own. */
    fun of(apps: List<FolderApp>): List<String> = apps.mapNotNull { chosen[it.name] }.distinct()

    /** Formats with an app whose folder isn't there, as its SD card is out, say. */
    fun missing(): Map<SaveFormat, Pair<String, File>> =
        FolderSaves.apps.mapNotNull { a -> chosen[a.name]?.let(::File)?.takeIf { !it.isDirectory }?.let { a.format to (a.name to it) } }.toMap()
}

/** An app that keeps a save folder per game, and the platform (its folder's name) it plays. */
data class FolderApp(val name: String, val packages: List<String>, val format: SaveFormat, val platform: String)

/**
 * Saves that apps keep as a folder per game, named by the game's id rather than its file: Switch
 * recompilations (Peanuts, Bananative) and emulators (Eden and its kin), Xenia's Xbox 360 content
 * and RPCS3's PS3 save data. Each is synced as one zip of the folder. Every app of a [SaveFormat]
 * shares one save on RomM, as they write the same files. On one device, they share it only when set to the same folder.
 */
object FolderSaves {
    const val SLOT = "autosave"
    /** A Switch game's device save (shared by all of the console's users), beside the user's. */
    const val DEVICE = "device"
    /** Files of RomM Sync's own, while it writes a save folder. */
    internal const val TEMP = ".rommsync-"
    /** Says what goes where, while the old files make way for the new ones. */
    private const val MARK = "${TEMP}swap.json"
    private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }
    /** The most a save's zip may unpack to, in bytes and files: a small zip can hold a great deal. */
    private const val MAX_UNPACKED = 4L shl 30
    private const val MAX_FILES = 20_000

    /** A title id in a file name: 16 hex digits on their own, not part of a longer hash. */
    private val TID_IN_NAME = Regex("(?<![0-9A-Fa-f])[0-9A-Fa-f]{16}(?![0-9A-Fa-f])")
    private val SERIAL_IN_NAME = Regex("(?<![A-Z0-9])[A-Z]{4}[0-9]{5}(?![0-9])")
    private val USER = Regex("[0-9A-Fa-f]{32}")
    private val XUID = Regex("[0-9A-Fa-f]{16}")
    private val XTITLE = Regex("[0-9A-Fa-f]{8}")
    val SERIAL = Regex("[A-Z]{4}[0-9]{5}")

    /** How an app lays its saves out: under [path] in its own folder, where [find] lists them. */
    private class Layout(val path: String, val find: (File) -> List<Triple<File, String, String>>) {
        /** Where the saves are in [dir], which the user may have picked at any level of [path]. */
        fun within(dir: File): File {
            val steps = path.split('/')
            val places = (0..steps.size).map { i -> steps.drop(i).fold(dir, ::File) }.filter { it.isDirectory }
            return places.firstOrNull { runCatching { find(it) }.getOrDefault(emptyList()).isNotEmpty() } ?: places.firstOrNull() ?: dir
        }
    }

    private class SaveApp(val app: FolderApp, val layout: Layout) {
        constructor(name: String, packages: List<String>, format: SaveFormat, platform: String, layout: Layout) : this(FolderApp(name, packages, format, platform), layout)
        val name get() = app.name
        val packages get() = app.packages
        val format get() = app.format
    }

    /** Peanuts and Bananative: `files/saves/<title id>` and `<title id>_device`, beside `.lock` and `.work` of their own. */
    private val native = Layout("saves", ::titles)

    private val TITLE_DIR = Regex("([0-9A-Fa-f]{16})(_device)?")

    private fun titles(saves: File) = dirs(saves).mapNotNull { d ->
        // All zeros is no game, but the folder Eden and its kin have their users in.
        TITLE_DIR.matchEntire(d.name)?.takeIf { m -> m.groupValues[1].any { it != '0' } }
            ?.let { m -> Triple(d, m.groupValues[1].uppercase(), if (m.groupValues[2].isEmpty() && saves.name != NO_USER) SLOT else DEVICE) }
    }

    /** What Peanuts leaves beside a save it hasn't finished replacing (its SaveStore's markers). */
    private val UNFINISHED = Regex("([0-9A-Fa-f]{16})(?:(?:_device)?\\.pend[12]|\\.restore-set)")

    /** The games with a save in [saves] that Peanuts hasn't finished replacing. */
    private fun unfinished(saves: File): Set<String> =
        saves.list()?.mapNotNull { UNFINISHED.matchEntire(it)?.groupValues?.get(1)?.uppercase() }?.toSet().orEmpty()

    /** The user whose folder holds device saves, in Eden and its kin. */
    private val NO_USER = "0".repeat(32)

    /**
     * Eden and the emulators it comes from: `nand/user/save/0000000000000000/<user>/<title id>`; the all-zero user holds
     * device saves. Peanuts, set to save in a user's folder, has its own there. If that's the folder picked, the device saves are beside it.
     */
    private val nand = Layout("nand/user/save/0000000000000000") { saves ->
        val users = if (USER.matches(saves.name)) listOf(saves, File(saves.parentFile, NO_USER)).distinct() else dirs(saves).filter { USER.matches(it.name) }
        users.flatMap(::titles)
    }

    /** Xenia: `content/<profile>/<title id>`, with the saves in `00000001` and their headers in `Headers`. */
    private val xenia = Layout("compose/content") { content -> dirs(content).filter { XUID.matches(it.name) && !it.name.all { c -> c == '0' } }.flatMap { profile ->
        dirs(profile).filter { XTITLE.matches(it.name) && !it.name.equals(DASHBOARD, true) && File(it, "00000001").isDirectory }
            .map { Triple(it, it.name.uppercase(), SLOT) }
    } }

    /** RPCS3's layout: `dev_hdd0/home/<user>/savedata/<serial><suffix>`, one folder per save of a game. */
    private val rpcs3 = Layout("config/dev_hdd0/home") { home -> dirs(home).flatMap { user ->
        dirs(File(user, "savedata")).mapNotNull { d -> SERIAL.find(d.name)?.takeIf { it.range.first == 0 }?.let { Triple(d, it.value, d.name) } }
    } }

    /** Xbox 360's dashboard: settings of the profile, not a game's save. */
    private const val DASHBOARD = "FFFE07D1"

    private const val PEANUTS = "dev.nxnative.android.peanuts"
    const val PEANUTS_NAME = "Peanuts"

    private val APPS = listOf(
        SaveApp(PEANUTS_NAME, listOf(PEANUTS), SaveFormat.SWITCH, "switch", native),
        SaveApp("Bananative", listOf("dev.bananative.android"), SaveFormat.SWITCH, "switch2", native),
        SaveApp("Eden", listOf("dev.eden.eden_emulator", "dev.eden.eden_emulator.nightly"), SaveFormat.SWITCH, "switch", nand),
        SaveApp("Citron", listOf("org.citron.citron_emu"), SaveFormat.SWITCH, "switch", nand),
        SaveApp("Sudachi", listOf("org.sudachi.sudachi_emu"), SaveFormat.SWITCH, "switch", nand),
        SaveApp("Yuzu", listOf("org.yuzu.yuzu_emu"), SaveFormat.SWITCH, "switch", nand),
        SaveApp("Xendroid", listOf("xendroid.compose", "xendroid.compose.fork"), SaveFormat.XBOX360, "xbox360", xenia),
        SaveApp("ARMSX3", listOf("com.armsx3"), SaveFormat.PS3, "ps3", rpcs3),
    )

    /** The apps whose saves can be synced this way. */
    val apps: List<FolderApp> = APPS.map { it.app }

    /** The apps that play [platform] ([FolderApp.platform]). */
    fun appsOf(platform: String): List<FolderApp> = apps.filter { it.platform == platform }

    /** The Switch apps that leave `readiness-<title id>.txt` reports naming the game. */
    private val NATIVE = APPS.filter { it.layout === native }.flatMap { it.packages }

    private fun dirs(d: File): List<File> = d.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }.orEmpty()

    /** An app's own folder on volume [v]: `Android/data/<package>/files`. */
    private fun filesOf(v: File, pkg: String) = File(v, "Android/data/$pkg/files")

    /** Each way of laying saves out, with each folder to look in for it, and an app that has it: one the folder was picked for, if any. */
    private fun places(apps: AppFolders): List<Pair<SaveApp, File>> =
        APPS.flatMap { a -> apps.of(a.app).map { a to it } }.sortedBy { (a, dir) -> apps.chosen[a.name] != dir.path }.distinctBy { (a, dir) -> a.layout to dir }
            .filter { (_, dir) -> dir.isDirectory }.map { (a, dir) -> a to a.layout.within(dir) }

    /** Every save in the folders the user picked for [apps], empty ones too, each once: any app of a platform may have saved in any of its folders. */
    fun find(apps: AppFolders): List<FolderSave> {
        val missing = apps.missing()
        return places(apps).flatMap { (a, dir) ->
            val owner = a.packages.first()
            val saves = runCatching { a.layout.find(dir) }.getOrDefault(emptyList()).map { (d, id, slot) -> FolderSave(d, a.name, a.format, id, slot, owner) }
            if (a.format == SaveFormat.SWITCH) withUnfinished(if (a.layout === native) dir else null, saves, a.name, owner) else saves
            // The other apps' too: the folder that's missing may have a save of the same game.
        }.distinctBy { runCatching { it.dir.canonicalPath }.getOrDefault(it.dir.path) }.map { if (it.format in missing) it.copy(held = Held.AWAY) else if (it.held == null && isHalf(it.dir)) it.copy(held = Held.HALF) else it }
    }

    /** Every folder within those the user picked for [apps] where a save may change, up to a limit: watching takes some memory for each. */
    fun folders(apps: AppFolders): List<File> = places(apps).flatMap { (a, dir) ->
        val found = runCatching { a.layout.find(dir) }.getOrDefault(emptyList())
        // Nothing saved yet, or not where its saves go: the rest of an app's folder can be huge.
        if (found.isEmpty()) return@flatMap listOf(dir)
        // The device saves may be beside the folder.
        (listOf(dir) + found.mapNotNull { it.first.parentFile }.filter { !it.startsWith(dir) }.distinct()).flatMap { top ->
            top.walkTopDown().maxDepth(8).onEnter { !java.nio.file.Files.isSymbolicLink(it.toPath()) || it == top }.filter { it.isDirectory }.take(1000).toList()
        }
    }.distinctBy { it.path }

    /** The name in [FolderApp.platform] of the platform RomM calls [slug], if apps keep a save folder per game for it. */
    fun platformOf(slug: String): String? = when (formatOf(slug.lowercase())) {
        null -> null
        SaveFormat.SWITCH -> if (slug.endsWith("2")) "switch2" else "switch"
        SaveFormat.XBOX360 -> "xbox360"
        SaveFormat.PS3 -> "ps3"
    }

    /** The platforms ([FolderApp.platform]) with a folder picked for none of their apps. */
    fun unset(apps: AppFolders): Set<String> = APPS.map { it.app.platform }.toSet().filterTo(HashSet()) { apps.of(appsOf(it)).isEmpty() }

    /** [found], with the games Peanuts (or its kin) hasn't finished replacing held, also where the save itself is gone for the moment. [saves] is where its saves are, also if none was found. */
    private fun withUnfinished(saves: File?, found: List<FolderSave>, app: String, owner: String): List<FolderSave> {
        val held = (listOfNotNull(saves) + found.mapNotNull { it.dir.parentFile }).distinct().associateWith(::unfinished).filterValues { it.isNotEmpty() }
        if (held.isEmpty()) return found
        return found.map { if (it.id in held[it.dir.parentFile].orEmpty()) it.copy(held = Held.UNFINISHED) else it } +
            held.flatMap { (dir, ids) -> (ids - found.filter { it.dir.parentFile == dir }.map { it.id }.toSet()).map { FolderSave(File(dir, it), app, SaveFormat.SWITCH, it, SLOT, owner, Held.UNFINISHED) } }
    }

    /** Why a save couldn't be written into [dir], which its app keeps other apps from changing. */
    fun locked(dir: File): String {
        val pkg = Regex("Android/data/([^/]+)/").find(dir.invariantSeparatorsPath)?.groupValues?.get(1)
        if (pkg == PEANUTS) return "Peanuts doesn't let other apps change this save. Set a Saves folder in Peanuts: Settings > Library > Add folder > Saves."
        val app = APPS.firstOrNull { pkg in it.packages }?.name ?: return "No permission to change files in ${dir.path}"
        return "$app doesn't let other apps change this save"
    }

    /**
     * Where [s]'s app keeps the same game's save in [slot], which it has no folder for yet (a
     * Switch device save beside the user's, a new PS3 save). Null when the slot can't be the game's.
     */
    fun sibling(s: FolderSave, slot: String): File? {
        val parent = s.dir.parentFile ?: return null
        return when (s.format) {
            SaveFormat.PS3 -> File(parent, slot).takeIf { slot.startsWith(s.id) && Regex("[A-Za-z0-9_-]+").matches(slot) }
            SaveFormat.XBOX360 -> s.dir.takeIf { slot == SLOT }
            SaveFormat.SWITCH -> when {
                slot != SLOT && slot != DEVICE -> null
                // Eden's kind: a folder per user, the all-zero one holding device saves.
                USER.matches(parent.name) -> {
                    val users = parent.parentFile ?: return null
                    val user = when {
                        slot == DEVICE -> File(users, NO_USER)
                        s.slot == SLOT -> parent
                        else -> dirs(users).filter { USER.matches(it.name) && !it.name.all { c -> c == '0' } }.singleOrNull() ?: return null
                    }
                    File(user, s.id)
                }
                else -> File(parent, if (slot == DEVICE) "${s.id}_device" else s.id)
            }
        }
    }

    /** Game names the Switch apps' readiness reports give their title ids ("Game: Mario Kart 8 Deluxe 0100152000022000"). */
    fun readinessNames(volumes: List<File>): Map<String, String> = volumes.distinctBy { it.path }.flatMap { v ->
        NATIVE.flatMap { p ->
            filesOf(v, p).listFiles()?.filter { it.isFile && it.name.startsWith("readiness-") && it.name.endsWith(".txt") }.orEmpty()
        }
    }.mapNotNull { f ->
        runCatching { f.useLines { lines -> lines.take(40).firstNotNullOfOrNull { Regex("^Game:\\s*(.+?)\\s+([0-9A-Fa-f]{16})\\b").find(it) } } }.getOrNull()
            ?.let { it.groupValues[2].uppercase() to it.groupValues[1].trim() }
    }.toMap()

    // ------------------------------------------------------------------ the folder's files

    /** Deletes [f] and, if it's a folder, what's in it, without following links out of it. */
    private fun deleteTree(f: File) {
        if (f.isDirectory && !java.nio.file.Files.isSymbolicLink(f.toPath())) f.listFiles()?.forEach(::deleteTree)
        f.delete()
    }

    /** A save folder's files, by their path in it ('/'-separated), leaving out RomM Sync's own temporary files. */
    fun files(dir: File): Map<String, File> {
        if (!dir.isDirectory) return emptyMap()
        val base = dir.canonicalFile
        return base.walkTopDown().onEnter { it == base || !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .filter { it.isFile && !it.name.startsWith(TEMP) && !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .associateBy { it.relativeTo(base).invariantSeparatorsPath }
            .toSortedMap()
    }

    /** RomM Sync's hash of a save folder: as [SaveSync.contentHash] gives for its zip. Null for an empty or unreadable folder. */
    fun hash(dir: File): String? = runCatching {
        val fs = files(dir)
        if (fs.isEmpty()) return null
        val lines = fs.map { (name, f) -> "$name:${f.inputStream().use(::md5)}" }
        hex(MessageDigest.getInstance("MD5").digest(lines.joinToString("\n").toByteArray()))
    }.getOrNull()

    /** When the folder's newest file was written. */
    fun modified(dir: File): Long = files(dir).values.maxOfOrNull { it.lastModified() } ?: dir.lastModified()

    fun size(dir: File): Long = files(dir).values.sumOf { it.length() }

    /** Zips [dir]'s files into [dest]. */
    fun zip(dir: File, dest: File, isCancelled: () -> Boolean = { false }): File {
        dest.parentFile?.mkdirs()
        ZipOutputStream(dest.outputStream().buffered()).use { out ->
            for ((name, f) in files(dir)) {
                out.putNextEntry(ZipEntry(name).apply { time = f.lastModified() })
                f.inputStream().use { input ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.closeEntry()
            }
        }
        return dest
    }

    /** A zip entry's path, or null if it would leave the folder it's written into. */
    private fun safe(name: String): String? {
        val n = name.replace('\\', '/').trimEnd('/')
        if (n.isEmpty() || n.startsWith("/") || n.split('/').any { it.isEmpty() || it == "." || it == ".." || it.startsWith(TEMP) }) return null
        return n
    }

    /**
     * Makes [dir] hold exactly what [zip] holds. Every file is first written to a temporary file in
     * the folder, so a bad or unreadable zip changes nothing; only then are files the zip lacks
     * removed and the new ones moved into place; it can't be cancelled from there on. The folder itself stays (it's the app's).
     * [ready] is run right before that, and can still stop it by throwing.
     */
    fun replaceFrom(zip: File, dir: File, maxBytes: Long = MAX_UNPACKED, maxFiles: Int = MAX_FILES, isCancelled: () -> Boolean = { false }, ready: () -> Unit = {}) {
        val new = dir.mkdirs()
        val base = dir.canonicalFile
        try { ZipFile(zip).use { zf ->
            // "sub\" is a folder too, from a zip made on Windows.
            val entries = zf.entries().asSequence().filter { !it.isDirectory && !it.name.endsWith("\\") }.take(maxFiles + 1).toList()
            if (entries.size > maxFiles) throw IOException("The save has too many files (over $maxFiles)")
            val plan = entries.map { e ->
                val name = safe(e.name) ?: throw IOException("The save has a file outside its folder: ${e.name}")
                val target = File(base, name)
                if (!target.canonicalPath.startsWith(base.path + File.separator)) throw IOException("The save has a file outside its folder: ${e.name}")
                Triple(e, name, target)
            }
            if (plan.isEmpty()) throw IOException("The save from RomM is empty")
            // SD cards don't tell "Save.dat" from "save.dat": two such names can't both be written.
            if (plan.map { it.second.lowercase() }.toSet().size < plan.size) throw IOException("The save has two files whose names differ only in case")
            // One left from before would be taken for this one's.
            File(base, MARK).delete()
            val temps = ArrayList<File>()
            var placing = false
            // Counted as they're written: what the zip says of its sizes needn't be true.
            var unpacked = 0L
            var checked = 0L
            val buf = ByteArray(1 shl 16)
            try {
                val written = plan.mapIndexed { i, (e, _, target) ->
                    val tmp = File(base, "$TEMP$i").also { temps += it }
                    zf.getInputStream(e).use { input -> tmp.outputStream().use { out ->
                        while (true) {
                            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                            val n = input.read(buf)
                            if (n < 0) break
                            unpacked += n
                            if (unpacked > maxBytes) throw IOException("The save is too big unpacked (over ${maxBytes shr 20} MB)")
                            if (unpacked - checked >= 16L shl 20) { checked = unpacked; RommClient.needSpace(tmp) }
                            out.write(buf, 0, n)
                        }
                        // What it replaces is gone before a power cut could show this never got to the disk.
                        out.fd.sync()
                    } }
                    if (e.time > 0) tmp.setLastModified(e.time)
                    tmp to target
                }
                ready()
                val names = plan.map { it.second }
                // Closed from here on, the app finds this and finishes the job (see [finish]).
                val mark = File(base, MARK)
                java.io.FileOutputStream(mark).use { out ->
                    out.write(json.encodeToString(Swap.serializer(), Swap(names, written.map { it.first.lastModified() }, files(base).entries.associate { (name, f) -> name.lowercase() to f.lastModified() })).toByteArray())
                    out.fd.sync()
                }
                placing = true
                place(base, names, written)
                placing = false
            } finally {
                // Failed in the middle of it, the rest is needed to finish it. The mark goes first: beside it, a file that's gone counts as put in place.
                val mark = File(base, MARK)
                if (!placing && (!mark.exists() || mark.delete())) temps.forEach { it.delete() }
            }
        } } finally {
            // An app could take an empty folder for a damaged save. This leaves one that isn't empty.
            if (new) dir.delete()
        }
        dropEmpty(base)
    }

    /** What [replaceFrom] was putting in place: files by their path in the folder, each from the temporary file of its number, and when that was dated. [old]: when the files there before were. */
    @kotlinx.serialization.Serializable private data class Swap(val files: List<String>, val times: List<Long>, val old: Map<String, Long> = emptyMap())

    /** Whether [replaceFrom] was cut off in [dir] while it put files in place: half of them may be the old save's. */
    fun isHalf(dir: File): Boolean = File(dir, MARK).exists()

    /** Whether [replaceFrom] was cut off in [dir], as by an empty battery. */
    fun wasCutOff(dir: File): Boolean = dir.list()?.any { it.startsWith(TEMP) } == true

    /**
     * Finishes what [replaceFrom] was cut off in the middle of in [dir], or clears away what it left if nothing was replaced yet.
     * If the save was written since, it stays as it is, half replaced or not: what was played is worth more. Only for when no
     * [replaceFrom] is under way.
     */
    fun finish(dir: File) {
        val base = dir.canonicalFile
        val left = base.listFiles()?.filter { it.isFile && it.name.startsWith(TEMP) }.orEmpty()
        val mark = File(base, MARK)
        val swap = runCatching { json.decodeFromString(Swap.serializer(), mark.readText()) }.getOrNull()
            ?.takeIf { it.files.isNotEmpty() && it.files.size == it.times.size && it.files.all { n -> safe(n) == n } }
        if (swap != null) {
            val at = mark.lastModified()
            val moves = swap.files.mapIndexed { i, name -> File(base, "$TEMP$i") to File(base, name) }
            // Those put in place already have the times they had on RomM. SD cards count in steps of two seconds.
            val placed = moves.withIndex().filter { !it.value.first.exists() }.associate { swap.files[it.index].lowercase() to swap.times[it.index] }
            val here = files(base)
            fun near(f: File, t: Long?) = t != null && kotlin.math.abs(f.lastModified() - t) <= 2_000
            val written = here.any { (name, f) -> name.lowercase().let { n -> f.lastModified() > at + 2_000 && !near(f, placed[n]) && !near(f, swap.old[n]) } }
            val whole = here.keys.map { it.lowercase() }.toSet().containsAll(placed.keys) && moves.all { (_, to) -> to.canonicalPath.startsWith(base.path + File.separator) }
            // Should this fail, the rest is still there for the next time.
            if (whole && !written) { place(base, swap.files, moves.filter { it.first.exists() }); dropEmpty(base) }
        }
        // The mark first: without it the others are only leftovers, and beside it one that's gone counts as put in place.
        if (!mark.delete() && mark.exists()) throw IOException("Couldn't remove ${mark.name}")
        left.filter { it.name != MARK }.forEach { it.delete() }
    }

    /** Makes [base] hold [names] and no others: those there already, and the [written] ones, moved from their temporary files. */
    private fun place(base: File, names: List<String>, written: List<Pair<File, File>>) {
        val wanted = names.map { it.lowercase() }.toSet()
        for ((name, f) in files(base)) if (name.lowercase() !in wanted && !f.delete() && f.exists()) throw IOException("Couldn't remove $name")
        for ((tmp, target) in written) {
            // A folder where a file now goes, or a file where a folder does.
            if (target.isDirectory) deleteTree(target)
            generateSequence(target.parentFile) { it.parentFile }.takeWhile { it.path != base.path }.filter { it.isFile }.forEach { it.delete() }
            target.parentFile?.mkdirs()
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw IOException("Couldn't write ${target.relativeTo(base).path}")
            }
        }
        // On storage that tells case apart, "UserData.dat" is still there beside the new "userdata.dat".
        val exact = names.toSet()
        for ((name, f) in files(base)) {
            if (name in exact) continue
            val twin = File(base, names.firstOrNull { it.equals(name, true) } ?: continue)
            if (!java.nio.file.Files.isSameFile(f.toPath(), twin.toPath()) && !f.delete() && f.exists()) throw IOException("Couldn't remove $name")
        }
    }

    /** Deletes the folders in [base] the save no longer has, deepest first, never following a link out. */
    private fun dropEmpty(base: File) {
        base.walkBottomUp().onEnter { it == base || !java.nio.file.Files.isSymbolicLink(it.toPath()) }
            .filter { it != base && it.isDirectory && it.list()?.isEmpty() == true }.forEach { it.delete() }
    }

    // ------------------------------------------------------------------ game ids

    /** Switch title ids in a name ("Mario Kart 8 Deluxe [0100152000022000][v0].nsp"), upper case. */
    fun switchIds(name: String): List<String> = TID_IN_NAME.findAll(name).map { it.value.uppercase() }.toList()

    /** The game a Switch title id belongs to: an update's (…800) or a DLC's id leads back to its base game's. */
    fun baseTitle(tid: String): String = (tid.toULong(16) and 0x1FFFuL.inv()).toString(16).uppercase().padStart(16, '0')

    /** A recompiled `.nup`'s title id, from the `<title id>-work` folder beside it: only if it's the folder's one `.nup` and one work folder. */
    fun nupId(nup: File): String? {
        val siblings = nup.parentFile?.listFiles() ?: return null
        if (siblings.count { it.isFile && it.extension.equals("nup", true) } != 1) return null
        return siblings.mapNotNull { Regex("([0-9A-Fa-f]{16})-work").matchEntire(it.name)?.groupValues?.get(1)?.uppercase() }.distinct().singleOrNull()
    }

    /** PS3 serials in a name ("God of War III [BCUS98111].iso"). */
    fun serials(name: String): List<String> = SERIAL_IN_NAME.findAll(name.uppercase()).map { it.value }.toList()

    /** A PS3 game folder's serial, from `PS3_GAME/PARAM.SFO`. */
    fun ps3FolderSerial(dir: File): String? =
        listOf(File(dir, "PS3_GAME/PARAM.SFO"), File(dir, "PARAM.SFO")).firstOrNull { it.isFile }?.let { sfo(it)["TITLE_ID"] }

    /** The text values of a PARAM.SFO. */
    fun sfo(f: File): Map<String, String> = runCatching {
        val b = f.readBytes()
        fun u16(o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
        fun u32(o: Int) = u16(o) or (u16(o + 2) shl 16)
        if (b.size < 20 || b[0].toInt() != 0 || b[1] != 'P'.code.toByte() || b[2] != 'S'.code.toByte() || b[3] != 'F'.code.toByte()) return emptyMap()
        val keys = u32(8); val data = u32(12); val n = u32(16)
        (0 until n).associate { i ->
            val e = 20 + i * 16
            val k = keys + u16(e)
            val key = String(b, k, (k until b.size).first { b[it].toInt() == 0 } - k)
            val len = u32(e + 4); val at = data + u32(e + 12)
            key to String(b, at, len, Charsets.UTF_8).trimEnd('\u0000')
        }
    }.getOrDefault(emptyMap())

    /** Serials ARMSX3's `recent_games.json` gives the games it opened, by the game file's name. */
    fun armsx3Serials(volumes: List<File>): Map<String, String> = volumes.distinctBy { it.path }.mapNotNull { v ->
        File(filesOf(v, "com.armsx3"), "recent_games.json").takeIf { it.isFile }
    }.flatMap { f ->
        val text = runCatching { f.readText() }.getOrDefault("")
        // Read loosely: each {...} with a serial and a game path in it.
        // Android's regexes need the last "}" escaped too; Java's, which the tests run on, don't.
        @Suppress("RegExpRedundantEscape")
        Regex("\\{[^{}]*\\}").findAll(text).mapNotNull { m ->
            val obj = m.value
            val serial = Regex("\"([A-Z]{4}[0-9]{5})\"").find(obj)?.groupValues?.get(1) ?: return@mapNotNull null
            // A path that isn't URL-encoded may still have a "%" in it: then it's taken as it is.
            val names = Regex("\"([^\"]*[/%][^\"]*)\"").findAll(obj).map { m2 ->
                val raw = m2.groupValues[1]
                runCatching { java.net.URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8") }.getOrDefault(raw).substringAfterLast('/').substringAfterLast(':')
            }
            names.filter { it.contains('.') }.map { it to serial }.toList()
        }.flatten().toList()
    }.toMap()

    /** The title ids read from disc images, by path, with the size and date they had: a card can hold hundreds, and each takes several reads. */
    private val discIds = java.util.concurrent.ConcurrentHashMap<String, Triple<Long, Long, String?>>()

    private fun discId(iso: File): String? {
        val size = iso.length()
        val date = iso.lastModified()
        discIds[iso.path]?.let { (s, d, id) -> if (s == size && d == date) return id }
        // One that can't be read isn't remembered: it may be another time.
        return RandomAccessFile(iso, "r").use(::isoTitle).also { discIds[iso.path] = Triple(size, date, it) }
    }

    /** An Xbox 360 game's title id: from a folder's name (GOD: `<title id>/00007000/…`) or the `default.xex` of an ISO or folder. */
    fun xbox360Id(game: File): String? = runCatching {
        when {
            game.isDirectory -> {
                XTITLE.matchEntire(game.name)?.let { return it.value.uppercase() }
                dirs(game).firstOrNull { XTITLE.matches(it.name) && (File(it, "00007000").isDirectory || File(it, "00004000").isDirectory) }?.let { return it.name.uppercase() }
                File(game, "default.xex").takeIf { it.isFile }?.let { x -> RandomAccessFile(x, "r").use { xexTitle(it, 0) } }
            }
            game.extension.equals("iso", true) -> discId(game)
            game.extension.equals("xex", true) -> RandomAccessFile(game, "r").use { xexTitle(it, 0) }
            else -> null
        }
    }.getOrNull()

    /** Where an Xbox 360 disc's XDVDFS starts, for each kind of disc image (whole disc, XGD2, XGD3, or the game partition alone). */
    private val PARTITIONS = listOf(0L, 0xFD90000L, 0x2080000L, 0x18300000L)

    private fun isoTitle(f: RandomAccessFile): String? {
        val magic = "MICROSOFT*XBOX*MEDIA".toByteArray()
        for (p in PARTITIONS) {
            val at = p + 32 * 2048L
            if (at + 28 > f.length()) continue
            val head = ByteArray(28).also { f.seek(at); f.readFully(it) }
            if (!head.copyOfRange(0, 20).contentEquals(magic)) continue
            val rootSector = le32(head, 20); val rootSize = le32(head, 24)
            if (rootSize <= 0 || rootSize > 4 * 1024 * 1024) continue
            val table = ByteArray(rootSize.toInt()).also { f.seek(p + rootSector * 2048L); f.readFully(it) }
            val xex = findEntry(table, "default.xex") ?: continue
            return xexTitle(f, p + xex * 2048L)
        }
        return null
    }

    /** The start sector of [name] in an XDVDFS directory table, visiting its whole tree. */
    private fun findEntry(t: ByteArray, name: String): Long? {
        val seen = HashSet<Int>()
        val todo = ArrayDeque(listOf(0))
        while (todo.isNotEmpty()) {
            val o = todo.removeFirst()
            if (o < 0 || o + 14 > t.size || !seen.add(o)) continue
            val left = le16(t, o); val right = le16(t, o + 2)
            if (left == 0xFFFF && right == 0xFFFF) continue // padding
            val len = t[o + 13].toInt() and 0xff
            if (o + 14 + len > t.size) continue
            val n = String(t, o + 14, len, Charsets.ISO_8859_1)
            if (n.equals(name, true)) return le32(t, o + 4)
            if (left != 0) todo += left * 4
            if (right != 0) todo += right * 4
        }
        return null
    }

    /** The title id in an XEX2 header at [at]: its execution info (optional header 0x00040006), 12 bytes in. */
    private fun xexTitle(f: RandomAccessFile, at: Long): String? {
        val h = ByteArray(24).also { f.seek(at); f.readFully(it) }
        if (String(h, 0, 4, Charsets.ISO_8859_1) != "XEX2") return null
        val count = be32(h, 20).toInt()
        if (count !in 1..64) return null
        val list = ByteArray(count * 8).also { f.seek(at + 24); f.readFully(it) }
        for (i in 0 until count) {
            if (be32(list, i * 8) == 0x00040006L) {
                val info = ByteArray(16).also { f.seek(at + be32(list, i * 8 + 4)); f.readFully(it) }
                return "%08X".format(be32(info, 12))
            }
        }
        return null
    }

    private fun le16(b: ByteArray, o: Int) = (b[o].toInt() and 0xff) or ((b[o + 1].toInt() and 0xff) shl 8)
    private fun le32(b: ByteArray, o: Int) = (le16(b, o).toLong()) or (le16(b, o + 2).toLong() shl 16)
    private fun be32(b: ByteArray, o: Int) = ((b[o].toLong() and 0xff) shl 24) or ((b[o + 1].toLong() and 0xff) shl 16) or ((b[o + 2].toLong() and 0xff) shl 8) or (b[o + 3].toLong() and 0xff)

    private fun md5(input: java.io.InputStream): String {
        val d = MessageDigest.getInstance("MD5")
        val buf = ByteArray(64 * 1024)
        while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) }
        return hex(d.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    // ------------------------------------------------------------------ tying saves to games

    /** The save folder formats of the platforms [romId]'s games here are for: none for most. */
    fun formatsOf(report: RemoteReport, romId: Int): Set<SaveFormat> {
        val slugs = report.platforms.filter { it.folder != null }.associate { it.folder!!.lowercase() to it.slug.lowercase() }
        return report.games.filter { it.here != null && it.romId == romId }.mapNotNull { formatOf(slugs[it.folder.lowercase()] ?: it.folder.lowercase()) }.toSet()
    }

    /** The save folder format of the platform RomM calls [slug] (or whose folder that is), if its apps have one. */
    fun formatOf(slug: String): SaveFormat? = when {
        slug.contains("switch") -> SaveFormat.SWITCH
        slug == "xbox360" -> SaveFormat.XBOX360
        slug == "ps3" -> SaveFormat.PS3
        else -> null
    }

    /** Which game a save's id belongs to, or why none. */
    sealed interface Match {
        data class Game(val game: RemoteGame) : Match
        data class None(val reason: String) : Match
    }

    /**
     * Ties folder saves' ids to the Library's games: Switch games by the title id in their names
     * (or a `.nup`'s work folder, or a readiness report's name), Xbox 360 games by the title id in
     * their disc, PS3 games by the serial in their names, folders or ARMSX3's recent games. With
     * [only], just the games such saves are of: reading the others' discs would be for nothing.
     */
    class Index(report: RemoteReport, volumes: List<File>, only: Set<SaveFormat>? = null) {
        private val slugs = report.platforms.filter { it.folder != null }.associate { it.folder!!.lowercase() to it.slug.lowercase() }
        private val games = report.games.filter { it.here != null && !it.name.startsWith(".") && (only == null || formatOf(slug(it)) in only) }
        private fun slug(g: RemoteGame) = slugs[g.folder.lowercase()] ?: g.folder.lowercase()
        private fun names(g: RemoteGame) = listOfNotNull(g.name, g.remoteName, g.here?.let { File(it).name }, g.recomp?.let { File(it).parentFile?.name })

        /** A game a Switch title id leads to: [exact] if it's the base game's own id; [strong] if the id is in its name, not guessed from a work folder or report. */
        private data class Hit(val game: RemoteGame, val exact: Boolean, val strong: Boolean)
        private val switch = HashMap<String, MutableList<Hit>>()
        private val xbox = HashMap<String, MutableList<RemoteGame>>()
        private val ps3 = HashMap<String, MutableList<RemoteGame>>()

        init {
            val byTitle = HashMap<String, MutableList<RemoteGame>>()
            for (g in games) {
                val s = slug(g)
                when {
                    s.contains("switch") -> {
                        val f = File(g.here!!)
                        // Its recomp, update or DLC beside it may tell the id its own name lacks.
                        val named = (names(g).flatMap(::switchIds) + g.loose.flatMap { switchIds(File(it).name) }.map(::baseTitle) + (if (g.isDir) f.listFiles()?.flatMap { switchIds(it.name) }.orEmpty() else emptyList())).distinct()
                        val guessed = listOfNotNull(f.takeIf { it.extension.equals("nup", true) }?.let(::nupId)).filter { it !in named }
                        // Exact: the base game's own id, not one of its updates' or DLC's.
                        for (id in named) switch.getOrPut(baseTitle(id)) { ArrayList() } += Hit(g, id == baseTitle(id), strong = true)
                        for (id in guessed) switch.getOrPut(baseTitle(id)) { ArrayList() } += Hit(g, id == baseTitle(id), strong = false)
                        val ids = named + guessed
                        // Switch extensions (.nsp, .xci, .nup) aren't ones Titles knows to drop.
                        if (ids.isEmpty()) byTitle.getOrPut(Titles.title(if (g.path == null) f.nameWithoutExtension else if (g.isDir) g.name else g.name.substringBeforeLast('.'))) { ArrayList() } += g
                    }
                    s == "xbox360" -> xbox360Id(File(g.here!!))?.let { xbox.getOrPut(it) { ArrayList() } += g }
                    s == "ps3" -> {
                        val ids = names(g).flatMap(::serials) + listOfNotNull(if (g.isDir) ps3FolderSerial(File(g.here!!)) else null)
                        ids.distinct().forEach { ps3.getOrPut(it) { ArrayList() } += g }
                    }
                }
            }
            // A Switch game named without its id: the readiness report of a recompilation of it may name it.
            if (byTitle.isNotEmpty()) for ((tid, name) in readinessNames(volumes)) {
                byTitle[Titles.title(name)]?.forEach { g -> switch.getOrPut(baseTitle(tid)) { ArrayList() } += Hit(g, exact = true, strong = false) }
            }
            val onPs3 = games.filter { slug(it) == "ps3" }
            val recent = if (onPs3.isEmpty()) emptyMap() else armsx3Serials(volumes)
            for (g in onPs3) {
                names(g).firstNotNullOfOrNull { recent[it] }?.let { s -> ps3.getOrPut(s) { ArrayList() }.let { l -> if (g !in l) l += g } }
            }
        }

        fun match(s: FolderSave): Match {
            // Only the base game itself: a save never goes to an update's or a DLC's ROM.
            val exact = switch[s.id].orEmpty().filter { it.exact }
            val strong = exact.filter { it.strong }
            val found: List<RemoteGame> = when (s.format) {
                SaveFormat.SWITCH -> strong.ifEmpty { exact }.map { it.game }
                SaveFormat.XBOX360 -> xbox[s.id].orEmpty()
                SaveFormat.PS3 -> ps3[s.id].orEmpty()
            }.distinctBy { it.romId to it.here }
            val onRomm = found.filter { it.romId != null }
            return when {
                found.isEmpty() -> Match.None("No ${s.format.label} game here has the id ${s.id}")
                // A guess (a work folder, a report's name) must point at one game, whether RomM has it or not.
                s.format == SaveFormat.SWITCH && strong.isEmpty() && found.size > 1 -> Match.None("Fits ${found.size} games: ${found.joinToString { "${it.folder}/${it.name}" }}")
                onRomm.isEmpty() -> Match.None("${found.first().folder}/${found.first().name} isn't on RomM")
                onRomm.map { it.romId }.distinct().size > 1 -> Match.None("Fits ${onRomm.size} games: ${onRomm.joinToString { "${it.folder}/${it.name}" }}")
                else -> Match.Game(onRomm.first())
            }
        }
    }
}
