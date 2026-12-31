package app.rommsync.data

import app.rommsync.jobs.Jobs
import app.rommsync.roms.Hashes
import app.rommsync.romm.ByteSteps
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommFirmware
import app.rommsync.romm.RommPlatforms
import app.rommsync.ui.AppJobs
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A firmware file as the platform's Firmware page shows it: on RomM ([remote]), on the device ([file]), or both. */
data class FirmwareItem(
    val name: String,
    val remote: RommFirmware?,
    val file: File?,
    /** On both, but not the same file. */
    val differs: Boolean = false,
) {
    /** As of when it was listed. */
    val size: Long = file?.length() ?: remote?.size ?: 0
}

/**
 * Platforms' firmware (BIOS files and such). On the device it's in a folder of its own inside the
 * platform's, which the comparison with RomM doesn't take for a game. Nothing there is written over.
 */
class Firmware(
    private val jobs: Jobs,
    /** The connection now, and a client for it only while it's still that one (RemoteLibrary's). */
    private val generation: () -> Int,
    private val client: (Int) -> RommClient,
    /** The Library Root a platform folder is in, or would go in. */
    private val rootFor: (String) -> File,
) {
    /** The Job last started for each file, by the connection, RomM platform and name. */
    private val transfers = ConcurrentHashMap<Triple<Int, Int, String>, Long>()

    fun jobOf(platformId: Int, name: String): Long? = transfers[Triple(generation(), platformId, name)]

    /** Where platform folder [folder]'s firmware is: the folder for it that's there, else `bios`. */
    fun folder(folder: String): File = folderIn(rootFor(folder), folder)

    private fun folderIn(root: File, folder: String): File {
        val dir = File(root, folder)
        val there = dir.listFiles().orEmpty().filter { it.isDirectory }
        return NAMES.firstNotNullOfOrNull { n -> there.firstOrNull { it.name.equals(n, true) } } ?: File(dir, NAMES.first())
    }

    /** When the user last approved this device again, for firmware: a refusal from before that is settled. */
    @Volatile var approvedAt = 0L

    /** RomM's firmware for platform [platformId] next to what's in [dir], its [folder] here if there's one. Blocks. */
    fun list(platformId: Int, dir: File?): List<FirmwareItem> = pair(client(generation()).firmware(platformId), dir)

    /** Downloads [wanted] into [folder]'s firmware folder, over the files there of their names only to [replace] them. As a Job. */
    fun download(platformId: Int, folder: String, wanted: List<RommFirmware>, replace: Boolean = false): Long {
        val gen = generation()
        return jobs.run(AppJobs.PULL_FIRMWARE, subject = subject(wanted.map { it.fileName })) {
            each(wanted, "pulled", { it.fileName }, { it.size }) { f, label, at, total ->
                val api = client(gen)
                if (!RommPlatforms.validName(f.fileName)) throw IOException("its name on RomM isn't valid on this device")
                // Found once, so both are on one volume.
                val root = rootFor(folder)
                val dest = File(folderIn(root, folder), f.fileName)
                val bytes = ByteSteps(this, label)
                deliver(root, "firmware-${f.id}", dest, f.size, still = { client(gen) }, replace = replace) { got, mark ->
                    api.downloadFirmware(f, got, mark, ::isCancelled, { s -> step(if (s == null) label else "$label: $s") }) { progress(at + it, total); bytes.at(it, f.size) }
                }
            }
        }.also { id -> wanted.forEach { transfers[Triple(gen, platformId, it.fileName)] = id } }
    }

    /**
     * Uploads [files] to RomM as firmware of platform [platformId]. Of those RomM has something of the
     * name of, only the ones named in [replace] are sent. [after] runs when it's over, or never began. As a Job.
     */
    fun upload(platformId: Int, files: List<File>, replace: Set<String> = emptySet(), gen: Int = generation(), after: () -> Unit = {}): Long =
        jobs.run(AppJobs.PUSH_FIRMWARE, onSkip = after, subject = subject(files.map { it.name })) {
            try {
                // Asked now: the page may have been open a while, and RomM replaces unasked.
                val there = client(gen).firmware(platformId).map { it.fileName }.toSet()
                each(files, "pushed", { it.name }, { it.length() }) { f, label, at, total ->
                    if (!f.isFile) throw IOException("it isn't there any more")
                    // The upload would send another name than the one looked for.
                    if ('"' in f.name || '\\' in f.name) throw IOException("its name has an unsupported character. Rename it first")
                    if (f.name in there && f.name !in replace) throw IOException("RomM already has firmware of that name")
                    val bytes = ByteSteps(this, label)
                    val size = f.length()
                    client(gen).uploadFirmware(platformId, f, ::isCancelled) { progress(at + it, total); bytes.at(it, size) }
                }
            } finally { after() }
        }.also { id -> files.forEach { transfers[Triple(gen, platformId, it.name)] = id } }

    companion object {
        /** What the folder for it may be called, the first being what it's made as. All are names the comparison skips. */
        private val NAMES = listOf("bios", "firmware")
        /** Bigger files on both sides with the same size are taken for the same, as reading them takes too long. */
        private const val MAX_HASH = 64L shl 20

        private fun subject(names: List<String>) = names.singleOrNull() ?: "${names.size} firmware files"

        /** What RomM has next to the files in [dir], by name. */
        fun pair(remote: List<RommFirmware>, dir: File?): List<FirmwareItem> {
            val here = dir?.listFiles().orEmpty().filter { it.isFile && !it.name.startsWith(".") }.associateBy { it.name }
            val there = remote.map { r ->
                // Asked of the storage too: Android's doesn't tell capitals apart, and neither would a download.
                val f = here[r.fileName] ?: dir?.takeIf { RommPlatforms.validName(r.fileName) }?.let { d -> File(d, r.fileName).takeIf { it.isFile } }
                FirmwareItem(r.fileName, r, f, differs = f != null && !same(r, f))
            }
            val paired = there.mapNotNull { it.file?.name?.lowercase() }.toSet()
            return (there + here.values.filter { it.name.lowercase() !in paired }.map { FirmwareItem(it.name, null, it) }).sortedBy { it.name.lowercase() }
        }

        private fun same(r: RommFirmware, f: File): Boolean {
            if (f.length() != r.size) return false
            val sha1 = r.sha1?.takeIf { it.isNotBlank() } ?: return true
            return f.length() > MAX_HASH || runCatching { Hashes.of(f).sha1.equals(sha1, true) }.getOrDefault(true)
        }
    }
}
