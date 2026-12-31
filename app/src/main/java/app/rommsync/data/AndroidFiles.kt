package app.rommsync.data

import app.rommsync.romm.RommPlatforms
import app.rommsync.romm.RommRom
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** An app installed here that could be backed up. [apks] has its base APK first, then the parts it's split into. */
data class InstalledApp(
    val pkg: String, val label: String, val version: String, val versionCode: Long, val apks: List<File>,
    /** Whether it says it's a game. */
    val isGame: Boolean,
) {
    /** As of when it was looked at. */
    val size: Long = apks.sumOf { it.length() }
}

/** An Android game's file on RomM, known by the names this app gives them. */
data class BackedUpApp(val rom: RommRom, val pkg: String, val version: String?)

/** What the files are called on RomM: "Name (v1.2) [com.example.game].apk", so each version is kept and its package is known. */
object AndroidNames {
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z][A-Za-z0-9_]*)+")
    private val NAME = Regex("\\[(${PACKAGE.pattern})]\\.(?:apk|xapk)$", RegexOption.IGNORE_CASE)
    private val VERSION = Regex("\\(v([^()]*)\\) \\[")

    fun validPackage(p: String) = p.length <= 200 && PACKAGE.matches(p)

    private fun clean(s: String, max: Int) =
        s.map { if (it.code < 0x20 || it in "/\\:*?\"<>|[]()") ' ' else it }.joinToString("").replace(Regex("\\s+"), " ").trim(' ', '.').take(max).trim()

    fun version(app: InstalledApp): String = clean(app.version, 40).ifEmpty { app.versionCode.toString() }

    fun of(app: InstalledApp, packed: Boolean): String {
        // File systems count bytes, 255 at most, and a letter can take four.
        var name = clean(app.label, 60).ifEmpty { app.pkg }
        val rest = " (v${version(app)}) [${app.pkg}].${if (packed) "xapk" else "apk"}"
        while ((name + rest).toByteArray().size > 250 && name.isNotEmpty()) name = name.dropLast(1)
        return (name + rest).trim().also { if (!RommPlatforms.validName(it)) throw IOException("couldn't make a valid file name for it") }
    }

    fun parse(rom: RommRom): BackedUpApp? {
        val name = rom.gameAlone().fsName
        val pkg = NAME.find(name)?.groupValues?.get(1)?.takeIf(::validPackage) ?: return null
        return BackedUpApp(rom, pkg, VERSION.find(name)?.groupValues?.get(1))
    }
}

/** An app's APKs and expansion files (OBB) in one file: an XAPK, which other installers read too. */
object Xapk {
    private const val MAX_ENTRIES = 2000

    /** Whether [app] needs one, being more than a single APK. */
    fun needed(app: InstalledApp, obb: List<File>) = app.apks.size > 1 || obb.isNotEmpty()

    fun write(app: InstalledApp, obb: List<File>, dest: File, isCancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {}) {
        val apks = app.apks.mapIndexed { i, f -> (if (i == 0) "${app.pkg}.apk" else f.name) to f }
        val expansions = obb.map { "Android/obb/${app.pkg}/${it.name}" to it }
        fun id(name: String) = name.removeSuffix(".apk").removePrefix("split_")
        val manifest = buildJsonObject {
            put("xapk_version", 2)
            put("package_name", app.pkg)
            put("name", app.label)
            put("version_code", app.versionCode.toString())
            put("version_name", app.version)
            put("total_size", app.size + obb.sumOf { it.length() })
            putJsonArray("split_configs") { apks.drop(1).forEach { add(JsonPrimitive(id(it.first))) } }
            putJsonArray("split_apks") { apks.forEachIndexed { i, (n, _) -> addJsonObject { put("file", n); put("id", if (i == 0) "base" else id(n)) } } }
            putJsonArray("expansions") { expansions.forEach { (p, _) -> addJsonObject { put("file", p); put("install_location", "EXTERNAL_STORAGE"); put("install_path", p) } } }
        }
        dest.parentFile?.mkdirs()
        var done = 0L
        ZipOutputStream(dest.outputStream().buffered(1 shl 20)).use { z ->
            // What's in it is compressed already.
            z.setLevel(Deflater.NO_COMPRESSION)
            z.putNextEntry(ZipEntry("manifest.json")); z.write(manifest.toString().toByteArray()); z.closeEntry()
            for ((n, f) in apks + expansions) {
                z.putNextEntry(ZipEntry(n))
                f.inputStream().use { copy(it, z, isCancelled) { b -> done += b; onBytes(done) } }
                z.closeEntry()
            }
        }
    }

    /** The APKs in [z], and the expansion files for [pkg]. */
    fun read(z: ZipFile, pkg: String): Pair<List<ZipEntry>, List<ZipEntry>> {
        val all = z.entries().asSequence().filter { !it.isDirectory }.take(MAX_ENTRIES + 1).toList()
        if (all.size > MAX_ENTRIES) throw IOException("the file has too many entries")
        val apks = all.filter { it.name.endsWith(".apk", true) && RommPlatforms.validName(it.name) }
        if (apks.isEmpty()) throw IOException("there's no APK in it")
        val dir = "Android/obb/$pkg/"
        return apks to all.filter { it.name.startsWith(dir) && RommPlatforms.validName(it.name.removePrefix(dir)) }
    }
}

/** Copies [from] into [to], stopping when cancelled. */
internal fun copy(from: InputStream, to: OutputStream, isCancelled: () -> Boolean = { false }, onBytes: (Int) -> Unit = {}) {
    val buf = ByteArray(1 shl 18)
    while (true) {
        if (isCancelled()) throw CancellationException("Cancelled")
        val n = from.read(buf)
        if (n < 0) return
        to.write(buf, 0, n)
        onBytes(n)
    }
}

/** What a backup has of a game's data: its folder in shared storage (Android/data), and its private one, which takes root. */
enum class DataPart(val dir: String, private val skipped: Set<String>) {
    SHARED("shared", setOf("cache", "files/UnityCache", "files/il2cpp")),
    PRIVATE("private", setOf("cache", "code_cache", "no_backup", "lib"));

    /** Whether [path] is left out and left alone: caches, and what Android says is for this device only. */
    fun skips(path: String) = skipped.any { path == it || path.startsWith("$it/") }

    /** Those at the top of the folder. */
    val kept: Set<String> get() = skipped.filter { '/' !in it }.toSet()

    /** Those deeper in it, whose folders hold what isn't left out too. */
    val nested: List<String> get() = skipped.filter { '/' in it }
}

/** One file of a game's data: its [path] in its [DataPart]'s folder. [content] is only good until the next one. */
class DataFile(val path: String, val time: Long, val content: InputStream)

@Serializable data class BundleInfo(
    val `package`: String, val name: String, val version: String, val versionCode: Long, val at: Long,
    val parts: List<String>, val format: Int = 1,
)

/** A backup of a game's data: a zip of its files, under "shared/" and "private/", and what they're of. */
object SaveBundle {
    private const val INFO = "backup.json"
    const val MAX_BYTES = 2L shl 30
    private const val MAX_FILES = 50_000
    private const val TOO_BIG = "the save is too big unpacked"
    /** Left free on the device. */
    private const val SPARE = 64L shl 20
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Writes [dest] with what each of [sources] gives. Returns how many files that was. */
    fun write(
        dest: File, info: BundleInfo, sources: Map<DataPart, ((DataFile) -> Unit) -> Unit>,
        isCancelled: () -> Boolean = { false }, maxBytes: Long = MAX_BYTES,
    ): Int {
        dest.parentFile?.mkdirs()
        val count = limit("its data is over the ${maxBytes shr 20} MB limit", maxBytes)
        var files = 0
        ZipOutputStream(dest.outputStream().buffered(1 shl 20)).use { z ->
            z.putNextEntry(ZipEntry(INFO)); z.write(json.encodeToString(BundleInfo.serializer(), info).toByteArray()); z.closeEntry()
            for ((part, each) in sources) each { f ->
                if (part.skips(f.path)) return@each
                if (!safe(f.path)) throw IOException("its data has a file with an invalid name")
                if (++files > MAX_FILES) throw IOException("its data is more than $MAX_FILES files")
                z.putNextEntry(ZipEntry("${part.dir}/${f.path}").apply { if (f.time > 0) time = f.time })
                copy(f.content, z, isCancelled, count)
                z.closeEntry()
            }
        }
        return files
    }

    /** What a backup of [pkg] is of, and its files by part; throws unless all of them belong there. */
    fun read(z: ZipFile, pkg: String): Pair<BundleInfo, Map<DataPart, List<Pair<String, ZipEntry>>>> {
        val e = z.getEntry(INFO) ?: throw IOException("this save isn't a backup of an Android game")
        val info = runCatching { json.decodeFromString<BundleInfo>(java.io.ByteArrayOutputStream().also { out -> z.getInputStream(e).use { copy(it, out, onBytes = limit(max = 65_536)) } }.toString("UTF-8")) }
            .getOrElse { throw IOException("this save doesn't say which game it's for") }
        if (info.`package` != pkg) throw IOException("this save is of ${info.`package`}, not of $pkg")
        if (info.format > 1) throw IOException("this save was made by a newer version of the app")
        val all = z.entries().asSequence().filter { !it.isDirectory && it.name != INFO }.take(MAX_FILES + 1).toList()
        if (all.size > MAX_FILES) throw IOException("the save has too many files")
        val parts = all.map { f ->
            val part = DataPart.entries.firstOrNull { f.name.startsWith("${it.dir}/") }
            val path = f.name.substringAfter('/')
            if (part == null || !safe(path) || part.skips(path)) throw IOException("the save has a file that doesn't belong in it: ${f.name}")
            Triple(part, path, f)
        }
        return info to parts.groupBy({ it.first }, { it.second to it.third })
    }

    /** Counts bytes, and throws [message] past [max]: what a zip says of its sizes needn't be true. */
    internal fun limit(message: String = TOO_BIG, max: Long = MAX_BYTES): (Int) -> Unit {
        var total = 0L
        return { n -> total += n; if (total > max) throw IOException(message) }
    }

    /**
     * What [entries] say they take unpacked, those that don't say left out. A zip can say anything: past any device's storage
     * it stops counting, so that neither this nor a sum with it comes out below zero.
     */
    internal fun size(entries: List<ZipEntry>): Long = entries.fold(0L) { sum, e -> minOf(sum + e.size.coerceIn(0, HUGE), HUGE) }
    private const val HUGE = Long.MAX_VALUE / 8

    private fun safe(path: String): Boolean =
        path.length in 1..1000 && path.none { it.code < 0x20 || it == '\\' } && path.split('/').none { it.isEmpty() || it == "." || it == ".." || it.startsWith(RootShell.TEMP) }

    /** The files under [dir], by their path in it. Links aren't followed. */
    fun filesIn(dir: File): Sequence<Pair<String, File>> = dir.walkTopDown().onEnter { it == dir || !Files.isSymbolicLink(it.toPath()) }
        .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }.map { it.relativeTo(dir).invariantSeparatorsPath to it }

    /** Gives the files under [dir] to a backup. */
    fun from(dir: File): ((DataFile) -> Unit) -> Unit = { each ->
        for ((path, f) in filesIn(dir)) f.inputStream().use { each(DataFile(path, f.lastModified(), it)) }
    }

    /**
     * Makes [target] hold [files] of [z] and nothing else, but for what [part] leaves alone. All of them
     * are unpacked into [staging] first, so a bad zip or a full device changes nothing.
     */
    fun replace(z: ZipFile, part: DataPart, files: List<Pair<String, ZipEntry>>, target: File, staging: File, isCancelled: () -> Boolean = { false }, maxBytes: Long = MAX_BYTES) {
        val count = limit(max = maxBytes)
        val root = target.canonicalPath + File.separator
        staging.deleteRecursively()
        try {
            staging.mkdirs()
            val says = size(files.map { it.second })
            if (says > maxBytes) throw IOException(TOO_BIG)
            if (staging.usableSpace in 1 until says + SPARE) throw IOException("not enough space: ${says shr 20} MB needed, ${staging.usableSpace shr 20} MB free")
            // It may be more than it says.
            var unchecked = 0L
            fun counted(n: Int) {
                count(n)
                unchecked += n
                if (unchecked >= 16L shl 20) { unchecked = 0; if (staging.usableSpace in 1 until SPARE) throw IOException("the device is almost full") }
            }
            for ((path, e) in files) {
                if (!File(target, path).canonicalPath.startsWith(root) || Files.isSymbolicLink(File(target, path).toPath())) throw IOException("$path leads outside the game's folder")
                val f = File(staging, path)
                f.parentFile?.mkdirs()
                f.outputStream().use { out -> z.getInputStream(e).use { copy(it, out, isCancelled, ::counted) } }
            }
            if (isCancelled()) throw CancellationException("Cancelled")
            val size = files.sumOf { (path, _) -> File(staging, path).length() }
            val free = target.usableSpace
            if (free in 1 until size + (16L shl 20)) throw IOException("not enough space: ${size shr 20} MB needed, ${free shr 20} MB free")
            val wanted = files.map { it.first }.toSet()
            // From here on it isn't stopped half way. A leftover journal could spoil the file it's beside, so those go too.
            for ((path, f) in filesIn(target).toList()) if (path !in wanted && !part.skips(path)) f.delete()
            for ((path, e) in files) {
                val to = File(target, path)
                // Only empty folders are left of what isn't wanted.
                if (to.isDirectory) to.walkBottomUp().onEnter { !Files.isSymbolicLink(it.toPath()) }.forEach { it.delete() }
                to.parentFile?.mkdirs()
                // Written into, not moved in: a file that's there stays the game's own.
                File(staging, path).inputStream().use { from -> to.outputStream().use { from.copyTo(it, 1 shl 18) } }
                if (e.time > 0) to.setLastModified(e.time)
            }
        } finally { staging.deleteRecursively() }
    }
}
