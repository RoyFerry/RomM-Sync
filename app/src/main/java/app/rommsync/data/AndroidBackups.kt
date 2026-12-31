package app.rommsync.data

import app.rommsync.jobs.Jobs
import app.rommsync.jobs.said
import app.rommsync.roms.Sizes
import app.rommsync.romm.ResumeMark
import app.rommsync.romm.ByteSteps
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommPlatform
import app.rommsync.romm.RommRom
import app.rommsync.romm.RommSave
import app.rommsync.romm.SaveSync
import app.rommsync.ui.AppJobs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile

/**
 * Backs up Android games to RomM, and brings them back: the app itself as a game of RomM's Android
 * platform, and its data as that game's save, of which RomM keeps every version.
 *
 * What of the data can be reached depends on the device: a game's folder in Android/data where the
 * device allows it, and its private one only as root. Before data here is replaced it's copied to [backups].
 */
class AndroidBackups(
    private val jobs: Jobs,
    private val generation: () -> Int,
    private val client: (Int) -> RommClient,
    private val device: AndroidDevice,
    /** Root, if the user has turned that on. */
    private val root: () -> RootShell?,
    /** For what's on its way to or from RomM. */
    private val cache: File,
    private val backups: File,
    /** Has the app compare again, so RomM's list is up to date. */
    private val changed: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    /** How often to look for an upload RomM is still putting together, and for how long. */
    private val pollMs: Long = 10_000,
    private val waitMs: Long = 10 * 60_000L,
) {
    /** The last Job about each app, by package. */
    private val _last = MutableStateFlow<Map<String, Long>>(emptyMap())
    val last: StateFlow<Map<String, Long>> get() = _last

    private fun subject(names: List<String>) = names.singleOrNull() ?: "${names.size} Android games"

    /** Backs up apps [pkgs], each with its data. Those RomM has in this version already only have their data sent. As a Job. */
    fun backUp(pkgs: List<String>): Long {
        val gen = generation()
        val names = pkgs.map { device.app(it)?.label ?: it }
        return jobs.run(AppJobs.BACK_UP, subject = subject(names)) { try { backUpNow(pkgs, gen) } finally { cache.deleteRecursively() } }
            .also { id -> pkgs.singleOrNull()?.let { p -> _last.update { it + (p to id) } } }
    }

    private suspend fun Jobs.Progress.backUpNow(pkgs: List<String>, gen: Int): String {
        val problems = LinkedHashMap<String, String>()
        val apps = pkgs.mapNotNull { p -> device.app(p).also { if (it == null) problems[p] = "it isn't installed any more" } }
        // Asked first: hours of uploads shouldn't end in a no.
        val shell = usableRoot()
        val api = client(gen)
        step("Looking at what RomM has")
        val platform = (api.platforms().firstOrNull(::isAndroid) ?: api.addPlatform(ANDROID)).id
        fun listed() = api.roms(::isCancelled, platform).filter { it.hasGame }.mapNotNull(AndroidNames::parse)
        // One sent without the files that belong to it, before they could be reached, doesn't count.
        val whole = apps.associate { it.pkg to Xapk.needed(it, obbOf(it)) }
        fun List<BackedUpApp>.copyOf(a: InstalledApp) = firstOrNull { it.pkg == a.pkg && it.version == AndroidNames.version(a) && (whole[a.pkg] != true || it.rom.gameAlone().fsName.endsWith(".xapk", true)) }

        var there = listed()
        val missing = apps.filter { there.copyOf(it) == null }
        val total = missing.sumOf { it.size }
        var base = 0L
        val sent = ArrayList<InstalledApp>()
        var joining = false
        for (a in missing) {
            stopIfCancelled()
            try {
                if (!send(a, api, platform, base, total)) joining = true
                sent += a
            } catch (e: CancellationException) { throw e } catch (e: Exception) { problems[a.pkg] = e.said() }
            base += a.size
        }
        var note: String? = null
        stopIfCancelled()
        if (sent.isNotEmpty()) {
            progress(0, -1)
            val until = clock() + waitMs
            while (true) {
                step("RomM is scanning for new games")
                note = api.scan(listOf(platform), isCancelled = ::isCancelled)
                stopIfCancelled()
                there = listed()
                // One RomM is still putting together turns up later.
                if (!joining || sent.all { there.copyOf(it) != null } || clock() > until) break
                step("RomM is assembling the files")
                pause()
            }
        }

        if (sent.isNotEmpty()) changed()
        val withData = ArrayList<String>()
        val without = ArrayList<String>()
        val done = ArrayList<String>()
        for (a in apps) {
            if (a.pkg in problems) continue
            stopIfCancelled()
            val rom = there.copyOf(a)?.rom
            if (rom == null) {
                // The data belongs to a game, so there has to be one first.
                problems[a.pkg] = "uploaded, but not listed on RomM yet. Scan there, then back up again to include its save"
                continue
            }
            val zip = File(cache, "${a.pkg}.zip")
            try {
                step("Backing up the save data of ${a.label}")
                progress(0, -1)
                // As in [restoreData].
                val files = withoutSyncs { bundle(a, zip, shell, DataPart.entries.toSet()) }
                if (files > 0) {
                    val size = zip.length()
                    val bytes = ByteSteps(this, "Backing up the save data of ${a.label}")
                    client(gen).uploadSave(rom.id, zip, SaveSync.ANDROID_APP, SLOT, null, null, null, overwrite = true, ::isCancelled) { progress(it, size); bytes.at(it, size) }
                    withData += a.label
                } else without += a.label
                done += a.label
            } catch (e: CancellationException) { throw e } catch (e: Exception) { problems[a.pkg] = "the game is on RomM, but the save backup failed: ${e.said()}" } finally { zip.delete() }
        }
        val names = apps.associate { it.pkg to it.label }
        if (done.isEmpty()) throw IOException(problems.entries.joinToString("; ") { (p, why) -> if (pkgs.size == 1) why else "${names[p] ?: p}: $why" })
        // Android hides these files rather than say there are any.
        val unseen = apps.any { device.obb(it.pkg) == null }
        if (problems.isNotEmpty() || unseen) warn()
        val alone = pkgs.size == 1
        return listOfNotNull(
            if (alone) null else "Backed up ${done.size} ${if (done.size == 1) "game" else "games"}, ${withData.size} with save data",
            if (alone && withData.isNotEmpty()) "With save data" + if (shell == null) ", except private storage (needs root)" else "" else null,
            if (alone && without.isNotEmpty()) "No save data" + (if (shell == null) " backed up (private storage needs root)" else "") else null,
            if (!alone && shell == null) "Private storage not included (needs root)" else null,
            problems.takeIf { it.isNotEmpty() }?.let { p -> "Not backed up: " + p.entries.joinToString("; ") { "${names[it.key] ?: it.key}: ${it.value}" } },
            if (unseen) "Expansion files (OBB) weren't checked. Allow installing apps on the Android games page, then back up again" else null,
            note.takeIf { problems.isNotEmpty() },
        ).joinToString(". ")
    }

    private fun obbOf(a: InstalledApp) = device.obb(a.pkg)?.listFiles().orEmpty().filter { it.isFile && it.name.endsWith(".obb", true) }.sortedBy { it.name }

    /** Uploads the app itself. False if RomM is still putting it together. */
    private fun Jobs.Progress.send(a: InstalledApp, api: RommClient, platform: Int, base: Long, total: Long): Boolean {
        val obb = obbOf(a)
        val packed = Xapk.needed(a, obb)
        val name = AndroidNames.of(a, packed)
        var file = a.apks.first()
        if (packed) {
            val size = a.size + obb.sumOf { it.length() }
            cache.mkdirs()
            val free = cache.usableSpace
            if (free in 1 until size + (64L shl 20)) throw IOException("not enough space to pack it: ${Sizes.format(size)} needed, ${Sizes.format(free)} free")
            step("Packing ${a.label}")
            file = File(cache, "${a.pkg}.xapk")
            Xapk.write(a, obb, file, ::isCancelled)
        }
        step("Uploading ${a.label}")
        try {
            val length = file.length().coerceAtLeast(1)
            val bytes = ByteSteps(this, "Uploading ${a.label}")
            return api.upload(platform, file, name, isCancelled = ::isCancelled, onStatus = { step("${a.label}: $it") }) { d ->
                progress(base + (a.size * (d.toDouble() / length)).toLong(), total)
                bytes.at(d, length)
            }
        } finally { if (packed) file.delete() }
    }

    /** Puts what can be reached of [a]'s data, of [parts], in [zip]. Returns how many files. */
    private fun Jobs.Progress.bundle(a: InstalledApp, zip: File, shell: RootShell?, parts: Set<DataPart>): Int {
        val sources = LinkedHashMap<DataPart, ((DataFile) -> Unit) -> Unit>()
        val shared = device.shared(a.pkg)
        val asRoot = GameFolder.shared(a.pkg)
        if (DataPart.SHARED in parts) {
            if (shared != null) sources[DataPart.SHARED] = SaveBundle.from(shared)
            else if (shell?.exists(asRoot) == true) sources[DataPart.SHARED] = { each -> shell.read(asRoot, each) }
        }
        val private = GameFolder.private(a.pkg)
        if (DataPart.PRIVATE in parts && shell?.exists(private) == true) sources[DataPart.PRIVATE] = { each -> shell.read(private, each) }
        if (sources.isEmpty()) return 0
        // Written while it's read, a save would be half old and half new.
        shell?.stop(a.pkg)
        val info = BundleInfo(a.pkg, a.label, a.version, a.versionCode, clock(), sources.keys.map { it.dir })
        return SaveBundle.write(zip, info, sources, ::isCancelled)
    }

    /** RomM's saves of Android game [copies], newest first. Blocks. */
    fun saves(copies: List<BackedUpApp>): List<RommSave> {
        val api = client(generation())
        return copies.flatMap { api.saves(it.rom.id) }.filter { it.emulator.equals(SaveSync.ANDROID_APP, true) }.sortedByDescending { it.updatedAt }
    }

    /** Installs [install], if given, and puts [save] back, if given. As a Job. */
    fun restore(pkg: String, name: String, install: BackedUpApp?, save: RommSave?): Long {
        val gen = generation()
        return jobs.run(AppJobs.RESTORE, subject = name) {
            try {
                if (install != null) installNow(pkg, name, install.rom, gen)
                save?.let { s ->
                    try { restoreData(pkg, s, gen) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                        throw if (install == null) e else IOException("installed, but the save restore failed: ${e.said()}", e)
                    }
                }
            } finally {
                cache.deleteRecursively()
            }
        }.also { id -> _last.update { it + (pkg to id) } }
    }

    private fun Jobs.Progress.installNow(pkg: String, name: String, rom: RommRom, gen: Int) {
        val own = rom.gameAlone()
        step("Downloading $name")
        cache.mkdirs()
        val file = File(cache, "$pkg.download")
        // It's needed twice while it's installed.
        val free = cache.usableSpace
        if (free in 1 until own.size * 2) throw IOException("not enough space: ${Sizes.format(own.size * 2)} needed, ${Sizes.format(free)} free")
        val bytes = ByteSteps(this, "Downloading $name")
        client(gen).download(rom.id, own.fsName, rom.gameFile?.id, file, own.size, ResumeMark(File(cache, "mark")), ::isCancelled, { s -> step(if (s == null) "Downloading $name" else "$name: $s") }) { progress(it, own.size); bytes.at(it, own.size) }
        progress(0, -1)
        step("Installing $name: confirm in Android")
        if (!own.fsName.endsWith(".xapk", true)) {
            device.install(pkg, listOf(Apk("base.apk", file.length(), open = file::inputStream)), ::isCancelled)
            return
        }
        ZipFile(file).use { z ->
            val (apks, obb) = Xapk.read(z, pkg)
            if ((apks + obb).any { it.size < 0 }) throw IOException("the file on RomM is damaged")
            val size = SaveBundle.size(apks + obb)
            if (cache.usableSpace in 1 until size) throw IOException("not enough space: ${Sizes.format(size)} needed, ${Sizes.format(cache.usableSpace)} free")
            val dir = if (obb.isEmpty()) null else device.obb(pkg) ?: throw IOException("can't write its game files (OBB) on this device")
            device.install(pkg, apks.map { e -> Apk(e.name, e.size) { z.getInputStream(e) } }, ::isCancelled)
            if (dir == null) return
            step("Putting the game files of $name in place")
            dir.mkdirs()
            for (e in obb) {
                val to = File(dir, e.name.substringAfterLast('/'))
                val tmp = File(dir, to.name + ".tmp")
                try {
                    val fits = SaveBundle.limit("the file on RomM is damaged", e.size)
                    try { tmp.outputStream().use { out -> z.getInputStream(e).use { copy(it, out, ::isCancelled, fits) } } }
                    catch (x: java.io.FileNotFoundException) { throw IOException("installed, but its game files couldn't be copied to ${dir.path}") }
                    to.delete()
                    if (!tmp.renameTo(to)) throw IOException("installed, but its game files couldn't be copied to ${dir.path}")
                } finally { tmp.delete() }
            }
        }
    }

    private suspend fun Jobs.Progress.restoreData(pkg: String, save: RommSave, gen: Int): String {
        val app = device.app(pkg) ?: throw IOException("the game isn't installed")
        step("Downloading the save data of ${app.label}")
        val zip = File(cache, "$pkg.zip")
        cache.mkdirs()
        val bytes = ByteSteps(this, "Downloading the save data of ${app.label}")
        client(gen).downloadSave(save.id, null, null, zip, ::isCancelled) { if (save.size > 0) progress(it, save.size); bytes.at(it, save.size) }
        stopIfCancelled()
        progress(0, -1)
        val shell = usableRoot()
        ZipFile(zip).use { z ->
            val (_, parts) = SaveBundle.read(z, pkg)
            val shared = device.shared(pkg)
            fun reach(p: DataPart) = when (p) {
                DataPart.SHARED -> shared != null || shell?.exists(GameFolder.shared(pkg)) == true
                DataPart.PRIVATE -> shell?.exists(GameFolder.private(pkg)) == true
            }
            val (now, not) = parts.keys.partition(::reach)
            val opened = "Open the game once and close it, then restore its save"
            if (now.isEmpty()) throw IOException(
                when {
                    DataPart.SHARED in not -> "Can't reach its Android/data folder. $opened"
                    parts.isEmpty() -> "The save is empty"
                    shell != null -> "No private storage here yet. $opened"
                    else -> "This save needs root"
                },
            )
            step("Backing up the data that's here")
            // Of an emulator, its data may be the very saves a sync is at.
            val kept = File(backups, "Android/$pkg/${SimpleDateFormat("yyyy-MM-dd HH.mm.ss", Locale.ROOT).format(Date(clock()))}.zip")
            val had = withoutSyncs {
                // The game may write what it has in memory over what's restored.
                shell?.stop(pkg)
                val had = try { bundle(app, kept, shell, now.toSet()) } catch (e: Exception) { kept.delete(); throw e }
                if (had == 0) { kept.delete(); kept.parentFile?.delete() }
                step("Restoring the save data of ${app.label}")
                try {
                    for ((n, p) in now.withIndex()) {
                        // With one part replaced the other has to follow, or the game has half a save.
                        val stop = if (n == 0) ::isCancelled else ({ false })
                        val files = parts.getValue(p)
                        if (p == DataPart.SHARED && shared != null) SaveBundle.replace(z, p, files, shared, File(cache, "unpacked"), stop)
                        else shell!!.replace(z, files, if (p == DataPart.SHARED) GameFolder.shared(pkg) else GameFolder.private(pkg), stop)
                    }
                } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    throw IOException(e.said() + if (had > 0) ". What was here is kept in ${kept.path}" else "", e)
                }
                had
            }
            if (not.isNotEmpty()) warn()
            return listOfNotNull(
                "Restored its save data",
                if (DataPart.PRIVATE in not) "Private storage wasn't restored" + (if (shell == null) " (needs root)" else ". $opened") else null,
                if (DataPart.SHARED in not) "Android/data wasn't restored. $opened" else null,
                if (had > 0) "Previous data: ${kept.path}" else null,
            ).joinToString(". ")
        }
    }

    /** Root, if it's on and still given. */
    private fun Jobs.Progress.usableRoot(): RootShell? {
        val r = root() ?: return null
        step("Asking for root")
        if (r.granted()) return r
        throw IOException("root denied. Allow it in your root app, restart a Retroid or AYN device, or turn root off on the Android games page")
    }

    private fun Jobs.Progress.stopIfCancelled() { if (isCancelled()) throw CancellationException("Cancelled") }

    private fun Jobs.Progress.pause() {
        val until = System.currentTimeMillis() + pollMs
        while (System.currentTimeMillis() < until) { stopIfCancelled(); Thread.sleep(minOf(500L, pollMs)) }
    }

    companion object {
        /** RomM's name for the platform, and for its folder. */
        const val ANDROID = "android"
        /** RomM keeps each upload to a slot as a version of it. */
        const val SLOT = "android-data"
        fun isAndroid(p: RommPlatform) = p.slug == ANDROID || p.fsSlug == ANDROID
    }
}
