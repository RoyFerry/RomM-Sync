package app.rommsync.romm

import java.io.File

/**
 * Tells whether an emulator wrote a save without having read what a sync put there. A game that's open keeps its save in
 * memory: one RomM sent meanwhile isn't seen, and is written over with the older one and what was played since.
 *
 * Android tells that a file was opened, written to and closed, though not by whom. What this app does with a save is told
 * by [ours], so the rest is taken to be the emulator's. Its shared storage may tell of an opening twice and of a closing
 * late or never, so it goes by the openings: one that's closed unwritten, or that comes well before the writing, read the
 * save. Only where one was seen before is there being none now worth anything: there may be ways to read that Android
 * doesn't tell of. In doubt it's taken to have been read, as it would be without this.
 */
class SaveUse(private val clock: () -> Long = { System.nanoTime() / 1_000_000 }) {
    /** When each file was last opened to be read, by its path. */
    private val read = HashMap<String, Long>()
    /** When each was last opened, where it isn't known yet what for. */
    private val opened = HashMap<String, Long>()
    /** Files written to and not closed yet. */
    private val modified = HashSet<String>()
    /** When a sync last replaced a save, by its path (a file's, or a save folder's), until it's written. */
    private val replaced = HashMap<String, Long>()
    private val blind = HashSet<String>()
    /** The saves this app itself is at: how many times over, and until when it was. */
    private val busy = HashMap<String, Int>()
    private val until = HashMap<String, Long>()

    /** Runs [block], in which this app reads or writes [save]. */
    fun <T> ours(save: File, block: () -> T): T {
        val key = save.path
        synchronized(this) { busy[key] = (busy[key] ?: 0) + 1 }
        try { return block() } finally {
            synchronized(this) {
                val left = busy.getValue(key) - 1
                if (left > 0) busy[key] = left else busy -= key
                val now = clock()
                until.values.removeAll { now - it > LATE_MS }
                until[key] = now
            }
        }
    }

    /** A sync put another save at [save]. */
    @Synchronized fun replaced(save: File) { replaced[save.path] = clock(); blind -= save.path }

    /** What's at [save] now is known on RomM, or the user chose it. */
    @Synchronized fun settled(save: File) { replaced -= save.path; blind -= save.path }

    /** Whether [save] was written over by something that hadn't read it since it was replaced. */
    @Synchronized fun writtenBlind(save: File): Boolean = save.path in blind

    /** The file at [path] was opened. */
    @Synchronized fun opened(path: String) {
        // Not for longer after this app was at it: a game started just then has to be seen reading it.
        if (isTemp(path) || isOurs(path, SOON_MS)) return
        val now = clock()
        settle(path, now)
        opened[path] = now
    }

    /** The file at [path] was closed by something that only read it. One not seen being opened was opened by this app. */
    @Synchronized fun closed(path: String) { opened.remove(path)?.let { wasRead(path, it) } }

    /** Something was written to the file at [path]. */
    @Synchronized fun modified(path: String) { if (!isTemp(path) && (!isOurs(path, LATE_MS) || openedSince(path))) modified += path }

    /** The file at [path] was closed by something that could have written to it, or with [moved] another was put in its place. */
    @Synchronized fun written(path: String, moved: Boolean = false) {
        val wrote = modified.remove(path)
        // Some open a save for both and only read it.
        if (!wrote && !moved) return closed(path)
        // Of one just replaced, this may well be that.
        if (isOurs(path, LATE_MS) && (moved || !openedSince(path))) return
        val now = clock()
        settle(path, now)
        opened -= path
        val (save, at) = replaced.entries.firstOrNull { within(path, it.key) } ?: return
        // In a folder one file may be written while another is still being read.
        val others = opened.filterKeys { within(it, save) }
        val (held, fresh) = others.keys.partition { now - others.getValue(it) >= HELD_MS }
        val last = (read.filterKeys { within(it, save) }.values + held.map(others::getValue)).maxOrNull()
        // One only just opened since may be to read it or to write it too: what's done with it tells.
        if (last == null || last < at && fresh.any { it !in modified && others.getValue(it) >= at }) return
        if (last < at) blind += save
        replaced -= save
    }

    /** An opening well before [now] wasn't for a writing now: opened to be written, a save is closed at once. */
    private fun settle(path: String, now: Long) { opened[path]?.takeIf { now - it >= HELD_MS }?.let { wasRead(path, it) } }

    private fun wasRead(path: String, at: Long) { read[path] = maxOf(at, read[path] ?: at) }

    private fun isOurs(path: String, late: Long): Boolean {
        if (busy.keys.any { within(path, it) }) return true
        val now = clock()
        return until.any { (save, at) -> now - at <= late && within(path, save) }
    }

    /** Whether [path] was opened after this app was done with it, so by something else: it doesn't write to a save in place, but puts another there. */
    private fun openedSince(path: String): Boolean {
        val at = opened[path] ?: return false
        return busy.keys.none { within(path, it) } && until.all { (save, end) -> !within(path, save) || at > end }
    }

    /** Whether [path] is what this app writes in a save folder before it's put in place there. */
    private fun isTemp(path: String) = File(path).name.startsWith(FolderSaves.TEMP)

    private fun within(path: String, save: String) = path.startsWith(save) && (path.length == save.length || path[save.length] == File.separatorChar)

    companion object {
        /** Open for longer than this, a file isn't just being written. */
        const val HELD_MS = 1_000L
        /** How late Android may tell of what this app wrote, and of what it opened. */
        const val LATE_MS = 2_000L
        const val SOON_MS = 500L
    }
}
