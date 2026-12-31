package app.rommsync.data

import app.rommsync.jobs.JobInfo
import app.rommsync.romm.FolderSaves
import app.rommsync.romm.RommEarned
import app.rommsync.romm.SaveFormat
import app.rommsync.romm.RommJobs
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream

/** At most the first [max] bytes. InputStream.readNBytes does this, but Android has it only from 13. */
fun InputStream.readStart(max: Int): ByteArray {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8 * 1024)
    while (out.size() < max) {
        val n = read(buf, 0, minOf(buf.size, max - out.size()))
        if (n < 0) break
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** When a save was last written and its size: for a save folder, of the files in it. Null if there's none, or it can't be read. Reads storage. */
fun saveFacts(save: File): Pair<Long, Long>? = runCatching {
    when {
        save.isDirectory -> FolderSaves.files(save).values.takeIf { it.isNotEmpty() }?.let { fs -> fs.maxOf { it.lastModified() } to fs.sumOf { it.length() } }
        save.isFile -> save.lastModified() to save.length()
        else -> null
    }
}.getOrNull()

/** The date and time RomM puts in the name of a save it's sent, so each version has its own. */
private val savedTag = Regex(""" ?\[\d{4}-\d{2}-\d{2}[ _]\d{2}-\d{2}-\d{2}(-\d+)?]""")

/** What to call a save on RomM named [fileName]: as it's called on a device, without RomM's date, and without the .zip of a save folder (told by its [emulator] tag). */
fun savedName(fileName: String, emulator: String?): String {
    val name = fileName.replace(savedTag, "")
    return (if (SaveFormat.ofTag(emulator) != null) name.removeSuffix(".zip") else name).ifBlank { fileName }
}

/** The emulator a save on RomM is of, unless that's only the tag its save folder's format goes by. */
fun savedBy(emulator: String?): String? = emulator?.takeIf { it.isNotBlank() && SaveFormat.ofTag(it) == null }

/** The day an achievement was earned, as the device writes dates and in its time zone. RetroAchievements gives times in UTC ("2026-05-01 18:30:00"). */
fun earnedOn(e: RommEarned?, zone: java.time.ZoneId = java.time.ZoneId.systemDefault()): String? {
    val at = e?.date?.takeIf { it.isNotBlank() } ?: e?.dateHardcore ?: return null
    return runCatching {
        java.time.LocalDateTime.parse(at.trim().replace(' ', 'T').take(19)).atOffset(java.time.ZoneOffset.UTC).atZoneSameInstant(zone)
            .format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM))
    }.getOrNull()
}

/** Which of a game's saves one in [slot] is, where it can have several: a Switch game's player's and device save, or PS3 save folders. */
fun saveKind(emulator: String?, slot: String?): String = when (SaveFormat.ofTag(emulator)) {
    SaveFormat.SWITCH -> if (slot == FolderSaves.DEVICE) "Device save · shared by all players" else "Player's save"
    SaveFormat.PS3 -> "Save" + (slot?.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
    else -> "Save" + (savedBy(emulator)?.let { " · $it" } ?: "")
}

/**
 * Whether this transfer is over but the library doesn't show what it did yet: that takes the comparison
 * after it, one of [jobs], which leaves them at once when it's done, and the library follows a moment
 * after its report. [libraryAt] and [reportAt] are when each is of. One cancelled before it started did nothing.
 */
fun JobInfo.uncompared(jobs: List<JobInfo>, libraryAt: Long, reportAt: Long): Boolean =
    state !in setOf("waiting", "running") && !(state == "cancelled" && startedAt == 0L) && libraryAt < endedAt &&
        (jobs.any { it.label == RommJobs.COMPARE && it.id > id && it.state in setOf("waiting", "running") } || reportAt >= endedAt)
