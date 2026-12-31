package app.rommsync.data

import kotlinx.serialization.Serializable

/** An app coming to the front ([front]) or leaving it, by its screen [screen]; without a [pkg], the display went off. */
data class AppEvent(val at: Long, val pkg: String?, val screen: String? = null, val front: Boolean = false)

/** A time a game was played: from [start] to [end], of which [ms] with it in front. Times are Unix ones, in milliseconds. */
@Serializable data class Play(val romId: Int, val start: Long, val end: Long, val ms: Long)

/** A game being played in [pkg], as far as it's known to [last]. [spans] are when it was in front, up to now or to when it last left. */
@Serializable data class OpenPlay(val romId: Int, val pkg: String, val start: Long, val last: Long, val spans: List<Pair<Long, Long>>) {
    val ms: Long get() = spans.sumOf { it.second - it.first }

    /** Whether it was in front at [at], or had only just left: a screenshot takes a moment to save. */
    fun covers(at: Long): Boolean = spans.any { (from, to) -> at in from..to + LATE_MS }

    private companion object { const val LATE_MS = 2_000L }
}

/**
 * Tells which game is being played, and for how long, from two things Android lets an app see: which app is in front, with
 * exact times, and that a file is opened or closed, though not by whom. A ROM opened while an emulator is in front is
 * taken to be the game it's running. An emulator that lists its games opens many in passing, so what counts is the
 * one it keeps open, or else the last it opened if that was on its own: some read a game whole and close it.
 *
 * The time counts while the emulator is in front, until another game is opened, it has been left for another app for [AWAY_MS]
 * or till the display goes off, or the device has slept in it for [GAP_MS]. Quitting to the emulator's own menu can't be told
 * apart from playing on.
 */
class PlayTracker(
    /** Whether an app runs games from ROMs. */
    private val emulator: (pkg: String) -> Boolean,
    /** RomM's game that is app [pkg] itself. */
    private val gameOf: (pkg: String) -> Int?,
    /** What was going on when the app was last closed: it may be going on still. */
    restored: OpenPlay? = null,
    /** What the device slept in then ([resting]). */
    rested: OpenPlay? = null,
) {
    /**
     * A ROM, the times it was opened, each a [first] and last one closely together, which of its files are [open], and the
     * app it was found to run in. A file is open if it was opened since it was last closed: the openings can't be counted, as
     * Android's shared storage tells of each twice and of its closing once.
     */
    private class Rom(var pkg: String? = null) {
        var times: List<Pair<Long, Long>> = emptyList()
        val open = HashSet<String>()
        val held: Boolean get() = open.isNotEmpty()
        val last: Long get() = times.lastOrNull()?.second ?: Long.MIN_VALUE / 2
    }

    /** A ROM as an app has to do with it: the [times] it was opened with that app in front. */
    private class Seen(val romId: Int, val held: Boolean, val times: List<Pair<Long, Long>>) { val last: Long get() = times.last().second }

    private val roms = HashMap<Int, Rom>().also { m -> (restored ?: rested)?.let { m[it.romId] = Rom(it.pkg).apply { times = listOf(it.start to it.start) } } }
    /** Those that ended last, also ones too short to count: a screenshot of theirs may still turn up. */
    var ended: List<OpenPlay> = emptyList()
        private set
    /** What was in front as the display went off. It's still running if that's what's there when it's on again. */
    private var asleep: String? = null
    var current: OpenPlay? = restored
        private set
    /** The play that ended as the device slept in its game. The game still runs, though its time is told: its save isn't to be replaced. */
    var resting: OpenPlay? = rested
        private set
    /** Whether the display went off, and nothing has come to the front since. */
    private var off = false
    /** The game that's running and in front, or was as the display went off; null if it isn't known of any. */
    val running: Int? get() = synchronized(this) { found()?.romId ?: woken?.first }
    private fun found() = current?.takeIf { it.pkg == (front ?: asleep) } ?: resting?.takeIf { front == null && it.pkg == asleep }
    /** The game that was running as the display went on, its app, and until when that's taken to be so still. */
    private var woken: Triple<Int, String, Long>? = null

    /** The display went on at [at]. What's in front is only known a moment later, and what runs there after a while. */
    @Synchronized fun woke(at: Long) { woken = found()?.let { Triple(it.romId, it.pkg, at + WAKE_MS) } ?: woken }
    private var front: String? = null
    private var screen: String? = null
    /** Since when [front] has been, and since when it has been used without a long break. */
    private var since = 0L
    private var runs = restored?.let { mapOf(it.pkg to Run(it.start, it.last)) }.orEmpty().toMutableMap()

    /** An app used without a long break, and the [stretches] of that it was in front. */
    private class Run(from: Long, to: Long) {
        val stretches = mutableListOf(from to to)
        var to: Long
            get() = stretches.last().second
            set(at) { stretches[stretches.lastIndex] = stretches.last().first to at }

        /** Whether what happened at [time] did with the app in front, or just coming there. */
        fun covers(time: Pair<Long, Long>) = stretches.any { (from, to) -> time.first <= to && time.second >= from - EARLY_MS }
    }

    /** File [path] of game [romId] was opened. */
    @Synchronized fun opened(romId: Int, at: Long, path: String = "") {
        val r = roms.getOrPut(romId) { Rom() }
        // Many at once are the emulator starting it; one long after another is it being started again, and perhaps by another app.
        val again = at - r.last > ALONE_MS
        if (again && !r.held) r.pkg = null
        r.times = if (again) (r.times + (at to at)).takeLast(TIMES) else r.times.dropLast(1) + (r.times.last().first to at)
        r.open += path
    }

    @Synchronized fun closed(romId: Int, path: String = "") { roms[romId]?.open?.remove(path) }

    /** Takes in what apps did since the last time, up to [now]. Returns the plays that ended. */
    @Synchronized fun update(events: List<AppEvent>, now: Long): List<Play> {
        val done = mutableListOf<Play>()
        for (e in events) { look(e.at, done); follow(e) }
        look(now, done)
        woken?.let { (_, pkg, until) -> if (now > until || found() != null || (front ?: asleep ?: pkg) != pkg) woken = null }
        // Long gone, and not to be taken for open now.
        roms.values.removeAll { now - it.last > FORGET_MS && !it.held }
        runs.values.removeAll { now - it.to > FORGET_MS }
        return done
    }

    /** Learns from what apps did [before][now] anything was watched which one is in front. Its time counts from now. */
    @Synchronized fun begin(before: List<AppEvent>, now: Long) {
        // What was in front ahead of the game doesn't tell it was left.
        val slept = resting
        before.forEach(::follow)
        resting = slept?.takeIf { it.pkg == (front ?: asleep) }
        since = now
    }

    private fun follow(e: AppEvent) {
        when {
            e.front -> {
                screen = e.screen
                off = false
                if (resting?.pkg != e.pkg) resting = null
                if (front != e.pkg) {
                    leave(e.at)
                    front = e.pkg
                    since = e.at
                    e.pkg?.let { p ->
                        val run = runs[p]?.takeIf { e.at - it.to <= GAP_MS || asleep == p }
                        if (run != null) run.stretches += e.at to e.at else runs[p] = Run(e.at, e.at)
                    }
                }
                asleep = null
            }
            // One screen of an app gives way to another: the first says it left after the second came.
            e.pkg == null -> { asleep = front ?: asleep; off = true; leave(e.at) }
            e.pkg == front && e.screen == screen -> { asleep = front; leave(e.at) }
        }
    }

    private fun leave(at: Long) {
        front?.let { runs[it]?.to = at }
        front = null
    }

    /** Ends what's going on, as nothing is watched any more. */
    @Synchronized fun stop(): List<Play> = mutableListOf<Play>().also { end(it) }

    /** Brings things up to [at], over which the app in front stayed the same. */
    private fun look(at: Long, done: MutableList<Play>) {
        val pkg = front
        if (pkg != null) {
            runs[pkg]?.to = at
            val before = current?.last ?: since
            current?.takeIf { it.pkg == pkg }?.let { p ->
                val from = maxOf(since, p.start)
                // It goes on in the same stretch, or in a new one after a time away.
                current = p.copy(last = at, spans = p.spans.filter { it.first < from && it.second <= from } + (from to at))
            }
            val going = current
            val found = playing(pkg, at)
            if (found != null && (going?.pkg != pkg || going.romId != found.first)) {
                // It was already on by the time it's sure which it is.
                var from = maxOf(found.second, since)
                if (going?.pkg == pkg) {
                    // One that was open all along took over when the other closed, some time since the last look.
                    if (from <= going.start) from = maxOf(before, since)
                    current = going.upTo(from)
                }
                end(done)
                roms[found.first]?.pkg = pkg
                current = OpenPlay(found.first, pkg, from, at, listOf(from to at))
                resting = null
            }
        }
        current?.let { p ->
            val inIt = (front ?: asleep) == p.pkg
            // Left, and then the display went off: that was it. RomM may be out of reach for long from here on.
            if (at - p.last > (if (inIt) GAP_MS else AWAY_MS) || (off && !inIt)) {
                end(done)
                if (off && inIt) resting = p
            }
        }
    }

    private fun OpenPlay.upTo(at: Long) = copy(last = maxOf(start, minOf(last, at)), spans = spans.mapNotNull { (from, to) -> if (from >= at) null else from to minOf(to, at) })

    /** The game [pkg] is running at [at], and since when; null if none is known to have been started. */
    private fun playing(pkg: String, at: Long): Pair<Int, Long>? {
        if (emulator(pkg)) {
            val run = runs[pkg]
            val here = roms.mapNotNull { (id, r) ->
                // Opened with another app in front, it's that one's. One this app still holds open is its game however long it was away.
                val times = r.times.filter { run?.covers(it) == true }.ifEmpty { if (r.held && r.pkg == pkg) r.times.takeLast(1) else emptyList() }
                if (times.isEmpty()) null else Seen(id, r.held, times)
            }
            val last = here.maxByOrNull { it.last }
            val rom = here.filter { it.held }.maxByOrNull { it.last } ?: last?.takeIf { l -> here.none { it !== l && l.times.last().first - it.last < ALONE_MS } }
            if (rom != null) {
                // On since it was first opened with no other opened after. A game of many files opens some all the time.
                val others = here.filter { it !== rom }.maxOfOrNull { it.last }
                val from = (rom.times.firstOrNull { others == null || it.first > others } ?: rom.times.last()).first
                return if (at - from >= SETTLE_MS) rom.romId to from else null
            }
        }
        return gameOf(pkg)?.let { it to since }
    }

    private fun end(done: MutableList<Play>) {
        val p = current ?: return
        current = null
        ended = (ended + p).takeLast(8)
        if (p.ms >= LEAST_MS) done += Play(p.romId, p.start, p.last, p.ms)
    }

    companion object {
        /** The device asleep in a game for longer than this, or an app not used, what follows is a play of its own. */
        const val GAP_MS = 5 * 60_000L
        /** The same for one left for another app. */
        const val AWAY_MS = 60_000L
        /** How long after a ROM is opened it's sure that's the one. */
        const val SETTLE_MS = 20_000L
        /** For how long after the device wakes a game is taken to be running as before. */
        const val WAKE_MS = 40_000L
        /** ROMs opened closer together than this are being looked through. */
        const val ALONE_MS = 5_000L
        /** A shorter one is a look at a game, not a play. */
        const val LEAST_MS = 60_000L
        /** How many times one was opened are kept. */
        private const val TIMES = 20
        private const val EARLY_MS = 3_000L
        private const val FORGET_MS = 12 * 3600_000L
    }
}
