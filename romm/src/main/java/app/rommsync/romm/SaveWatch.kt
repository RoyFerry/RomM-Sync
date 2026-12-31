package app.rommsync.romm

import java.io.File

/** How a save is now, as far as can be told without reading it: when its newest file was written, and the size and number of all. */
data class FileStamp(val modified: Long, val size: Long, val files: Int = 1) {
    constructor(f: File) : this(f.lastModified(), f.length())
    constructor(fs: Collection<File>) : this(fs.maxOf { it.lastModified() }, fs.sumOf { it.length() }, fs.size)
}

/** What [SaveWatch] follows: Save Sync's files or State Sync's. All of it reads storage. */
interface WatchedFiles {
    /** Every file that's synced, by path; a save that's a folder is one, by the folder's. */
    fun watchedFiles(): Map<String, FileStamp>
    /** The folders those are in, for Android to report changes in. */
    fun watchedFolders(): List<File>
    /** Whether [file], one of [watchedFiles], is as it was last synced, by its content. */
    fun isSynced(file: File): Boolean
    /** When the last sync ended, or 0. */
    val syncedAt: Long
    /** What RomM has for the games here that this device didn't last sync, each named as that version. Asks RomM. */
    fun newOnRomm(api: RommClient): Set<String>
}

enum class WatchOutcome {
    DONE,
    /** Done, but for what waits for a game to be left. */
    HELD,
    FAILED, OFFLINE,
}

/**
 * Decides when to sync because something changed: a save here, once it's no longer being written, or
 * one on RomM. RomM doesn't tell of new saves, so it's asked, while the device is in use.
 *
 * What a sync dealt with isn't a reason for another, also where it couldn't settle it (a conflict waits
 * for the user). A sync that failed is tried again, later each time.
 */
class SaveWatch(
    private val files: WatchedFiles,
    /** [WatchedFiles.newOnRomm], or null if RomM can't be asked now. */
    private val ask: () -> Set<String>?,
    /** Whether a sync is under way already. */
    private val busy: () -> Boolean,
    /** Syncs, given the paths of what changed here. */
    private val sync: suspend (Set<String>) -> WatchOutcome,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** The files as they were when last dealt with. */
    private var dealt: MutableMap<String, FileStamp>? = null
    private var pending: Map<String, FileStamp> = emptyMap()
    private var firstAt = 0L
    private var touchedAt = 0L
    private var ranAt = 0L
    private var seen: Set<String> = emptySet()
    private var fresh: Set<String> = emptySet()
    /** What the last sync that held something back was for. */
    private var again: Set<String> = emptySet()
    private var failures = 0
    @Volatile private var askAt = 0L
    /** How often in a row RomM had nothing new, or couldn't be asked. */
    private var quiet = 0
    /** [woke] was called since the last [step], maybe while RomM was being asked. */
    @Volatile private var woken = false
    @Volatile private var retryAt = 0L

    /** The device was just woken, or a game left: RomM is asked at the next [step]. */
    fun woke() { woken = true }

    /** The network changed: RomM may be in reach again. */
    fun networkChanged() { woken = true; retryAt = 0 }

    /** Looks at what changed, and syncs if it's time. [awake]: the screen is on. Returns how long to wait before the next, unless something happens. */
    suspend fun step(awake: Boolean): Long {
        val now = clock()
        val here = files.watchedFiles()
        // Those changed since the last sync count, also if the app wasn't running then.
        val dealt = dealt ?: files.syncedAt.let { at -> here.filterValues { it.modified <= at } }.toMutableMap().also { dealt = it }
        val changed = here.filter { (path, stamp) -> dealt[path] != stamp }
        if (changed != pending) {
            if (pending.isEmpty()) firstAt = now
            touchedAt = now
            // What kept an earlier one from syncing needn't keep this one.
            if (!pending.entries.containsAll(changed.entries)) retryAt = 0
            pending = changed
        }
        if (woken) { woken = false; quiet = 0; askAt = 0 }
        if (awake && now >= askAt) {
            val all = ask()
            // From when it answered, which can take a while.
            if (all != null && !seen.containsAll(all)) quiet = 0 else quiet++
            askAt = clock() + askEvery()
            if (all != null) {
                seen = seen intersect all
                if (!fresh.containsAll(all - seen)) retryAt = 0
                fresh = all - seen
            }
        }
        val settled = pending.isNotEmpty() && now >= settlesAt(awake)
        // Not over one that's being written here: half of it would go to RomM.
        val brought = fresh.isNotEmpty() && (pending.isEmpty() || now >= quietAt())
        if ((settled || brought) && now >= retryAt) {
            // It may have read the files already, so what it leaves is looked at after it.
            if (busy()) return BUSY_MS
            // What a sync brought here, or one started otherwise has sent.
            pending.filterKeys { files.isSynced(File(it)) }.let { known -> dealt += known; pending = pending - known.keys }
            if (pending.isNotEmpty() || fresh.isNotEmpty()) run()
        }
        return waitFrom(clock(), awake)
    }

    private suspend fun run() {
        val mine = pending
        val theirs = fresh
        val outcome = sync(mine.keys)
        val now = clock()
        ranAt = now
        when (outcome) {
            WatchOutcome.DONE, WatchOutcome.HELD -> {
                // As they were before it: one written since is changed again.
                dealt!! += mine
                pending = emptyMap()
                // Which was held back isn't known: what RomM still has new when it's asked again is looked at once more.
                // Not again after that: one held back isn't asked about while its game is played, so it's another that can't be settled.
                seen = seen + if (outcome == WatchOutcome.DONE) theirs else theirs intersect again
                again = if (outcome == WatchOutcome.HELD) theirs else emptySet()
                fresh = emptySet()
                failures = 0
                retryAt = 0
            }
            WatchOutcome.FAILED -> retryAt = now + (RETRY_MS shl failures++.coerceAtMost(5))
            WatchOutcome.OFFLINE -> retryAt = now + OFFLINE_MS
        }
    }

    /** Less often the longer there's nothing new: a list of all of RomM's saves is a lot to send for that. */
    private fun askEvery() = when { quiet <= OFTEN -> ASK_MS; quiet <= OFTEN * 2 -> ASK_MS * 2; else -> ASK_MS * 5 }

    /** When the files changed are to be synced: once they've been left alone, but not put off for ever, nor too often in a long game. */
    private fun settlesAt(awake: Boolean): Long =
        // About to sleep: there may be no later.
        if (awake) maxOf(quietAt(), ranAt + GAP_MS) else quietAt()

    private fun quietAt() = minOf(touchedAt + QUIET_MS, firstAt + LONGEST_MS)

    private fun waitFrom(now: Long, awake: Boolean): Long {
        val next = listOfNotNull(
            (if (woken) now else askAt).takeIf { awake },
            maxOf(settlesAt(awake), retryAt).takeIf { pending.isNotEmpty() },
            (if (pending.isEmpty()) retryAt else maxOf(retryAt, quietAt())).takeIf { fresh.isNotEmpty() },
        ).minOrNull() ?: return IDLE_MS
        return (next - now).coerceIn(SHORTEST_MS, IDLE_MS)
    }

    companion object {
        /** How often RomM is asked for new saves while the device is in use, at first. */
        const val ASK_MS = 60_000L
        /** How many times in a row it may have nothing new before it's asked less often. */
        const val OFTEN = 5
        /** A save is synced once it hasn't changed for this long. */
        const val QUIET_MS = 10_000L
        /** One that keeps changing is synced after this long all the same. */
        const val LONGEST_MS = 2 * 60_000L
        /** RomM keeps each upload as a version, so a game that saves all the time isn't sent each time. */
        const val GAP_MS = 2 * 60_000L
        const val RETRY_MS = 2 * 60_000L
        const val OFFLINE_MS = 5 * 60_000L
        const val BUSY_MS = 5_000L
        const val SHORTEST_MS = 1_000L
        const val IDLE_MS = 60 * 60_000L
    }
}
