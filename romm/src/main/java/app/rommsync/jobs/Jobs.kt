package app.rommsync.jobs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.channels.Channel
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/** Where Jobs queue: those of one lane run one at a time, beside the other lane's. */
@Serializable
enum class Lane {
    /** Transfers, comparisons, file checks and everything else, some of which take hours. */
    MAIN,
    /** Syncing saves and states, which are small and shouldn't wait for those. */
    SYNC,
}

/** A Job as both UIs show it. [total] is -1 while unknown. */
@Serializable
data class JobInfo(
    val id: Long,
    val label: String,
    val state: String, // "waiting", "running", "done", "failed", "cancelled"
    val done: Long = 0,
    val total: Long = -1,
    val message: String? = null,
    /** What a running Job is doing right now ("Uploading X (2 of 3)"); null once it ends. */
    val step: String? = null,
    /** Done, but some of it wasn't: [message] says what. Shown as a warning rather than a success. */
    val warning: Boolean = false,
    /** When it was queued, started and finished (ms since the epoch; 0 if it hasn't yet). */
    val queuedAt: Long = 0,
    val startedAt: Long = 0,
    val endedAt: Long = 0,
    /** What it's about, where [label] doesn't say: a game's name, or "3 games". */
    val subject: String? = null,
    /** Started by the app itself (a sync on opening it, say) rather than by the user. */
    val auto: Boolean = false,
    val lane: Lane = Lane.MAIN,
    /** Nothing runs beside it, in either lane: all through, or for what it's doing now. */
    val alone: Boolean = false,
)

/** What went wrong, for the user: the message, or failing that which error it was. */
fun Throwable.said(): String = if (this is OutOfMemoryError) "The app ran out of memory" else message?.takeIf { it.isNotBlank() } ?: "Something went wrong (${javaClass.simpleName})"

/**
 * The Job queues, one for each [Lane]: long-running work (transfers, hashing) runs here one at a time, and its
 * progress is visible to the app and the Web UI, either of which can cancel it. Finished Jobs stay listed for a short while
 * so both UIs get to show the outcome.
 */
class Jobs(private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO), private val keepFinishedMs: Long = 15_000) {
    companion object {
        /** How many finished Jobs the history keeps. */
        const val HISTORY = 50
        const val CANCELLING = "Cancelling…"
        const val INTERRUPTED = "Interrupted: the app was closed"
        private val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }

        /** The Jobs that waiting Job [j] waits for, among [jobs] in the order they were queued. */
        fun aheadOf(j: JobInfo, jobs: List<JobInfo>): List<JobInfo> =
            jobs.filter { (it.state == "running" || (it.state == "waiting" && it.id < j.id)) && it.id != j.id && (it.lane == j.lane || j.alone || (it.alone && it.state == "running")) }
    }

    interface Progress {
        fun progress(done: Long, total: Long)
        /** Says what the Job is doing now, shown under its name while it runs. */
        fun step(text: String?) {}
        /** Marks the Job as finished with problems (some items failed): it ends as a warning, not a success. */
        fun warn() {}
        /** Whether the user cancelled this Job. Long work checks it and stops, leaving things consistent. */
        fun isCancelled(): Boolean = false
        /**
         * Runs [block] while no sync does: for the part of a main Job that touches files a sync may be at too.
         * Cancelled while it waits for one, the Job ends there.
         */
        suspend fun <T> withoutSyncs(block: suspend () -> T): T = block()
    }

    /** Quiet Jobs in the list: cut short with the app, they aren't worth a word later. */
    private val quietIds: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()
    private val cancelled: MutableSet<Long> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    private val ids = AtomicLong()
    private val _list = MutableStateFlow<List<JobInfo>>(emptyList())
    val list: StateFlow<List<JobInfo>> = _list.asStateFlow()

    private class Queued(val id: Long, val alone: Boolean, val job: suspend () -> Unit)
    /** Within a lane Jobs run one at a time, strictly in the order they were queued. */
    private val queues = Lane.entries.associateWith { Channel<Queued>(Channel.UNLIMITED) }

    /** Held while a Job of that lane runs. Who needs both takes the main one's first. */
    private val running = Lane.entries.associateWith { Mutex() }

    /** Syncs queued from this one on don't start for now. Only set with the main lane's [running] held. */
    private val heldFrom = MutableStateFlow(Long.MAX_VALUE)

    init {
        scope.launch {
            for (q in queues.getValue(Lane.MAIN)) running.getValue(Lane.MAIN).withLock {
                if (!q.alone) return@withLock q.job()
                fun gone(l: List<JobInfo>) = l.none { it.id == q.id && isActive(it) }
                try {
                    // What was queued before it goes first, in the other lane too.
                    withoutSyncs(q.id, { gone(_list.value) }, { _list.first { l -> gone(l) || l.none { it.id < q.id && it.lane != Lane.MAIN && isActive(it) } } }) { q.job() }
                } catch (e: java.util.concurrent.CancellationException) {
                    if (!scope.isActive) throw e
                    // Cancelled while it waited: this only cleans up after it.
                    q.job()
                }
            }
        }
        scope.launch {
            for (q in queues.getValue(Lane.SYNC)) {
                heldFrom.first { q.id < it }
                running.getValue(Lane.SYNC).withLock { q.job() }
            }
        }
    }

    /**
     * Runs [block] while no sync does, after [first] and the one running now; those queued [from] that Job on wait.
     * Ends with a CancellationException if there's a reason to [stop] before it starts. The main lane's [running] has to be held.
     */
    private suspend fun <T> withoutSyncs(from: Long, stop: () -> Boolean, first: suspend () -> Unit = {}, block: suspend () -> T): T {
        val syncs = running.getValue(Lane.SYNC)
        heldFrom.value = from
        try {
            first()
            while (true) {
                if (stop()) throw java.util.concurrent.CancellationException("Cancelled")
                if (syncs.tryLock()) break
                delay(50)
            }
            try { return block() } finally { syncs.unlock() }
        } finally { heldFrom.value = Long.MAX_VALUE }
    }

    /**
     * Runs [block] while no Job is running (waiting for the current one to finish, and keeping
     * the next from starting until it's done). For quick changes made outside the queue that a
     * Job could otherwise pull the files from under. Never call it from inside a Job.
     */
    suspend fun <T> whileIdle(block: () -> T): T = running.getValue(Lane.MAIN).withLock { withoutSyncs(0, { false }) { withContext(Dispatchers.IO) { block() } } }

    private val _history = MutableStateFlow<List<JobInfo>>(emptyList())
    /**
     * Finished Jobs, newest first, so an outcome nobody was watching (a sync overnight) can still
     * be read. Routine Jobs that succeed quietly aren't kept; ones that fail are.
     */
    val history: StateFlow<List<JobInfo>> = _history.asStateFlow()
    /** Set only once the file has been read, so nothing writes over it first. */
    @Volatile private var historyFile: File? = null
    private val saving = Mutex()
    /** Bumped by every clear, so history loaded from before a clear isn't brought back. */
    private val clears = AtomicLong()
    /** Held while finished Jobs go into the history or are cleared, so a clear gets each of them or leaves it whole. */
    private val historyLock = Any()

    /** Keeps the history in [file] from now on, adding what it held before. [finished] says of a Job the app was closed under whether it did what it was for all the same. */
    fun keepHistoryIn(file: File, finished: (JobInfo) -> Boolean = { false }) {
        val generation = clears.get()
        scope.launch {
            saving.withLock {
                val before = runCatching { json.decodeFromString<List<JobInfo>>(file.readText()) }.getOrDefault(emptyList())
                    // Still waiting or running when it was written: the app was closed or killed under it. When
                    // isn't known, so it has no start to work out how long it took from.
                    .map { if (isActive(it)) it.copy(state = if (finished(it)) "done" else "failed", message = if (finished(it)) null else INTERRUPTED, step = null, startedAt = 0, endedAt = maxOf(it.queuedAt, it.startedAt)) else it }
                // Job ids start again at 1 in every process: carry on from the ones already kept.
                before.maxOfOrNull { it.id }?.let { max -> ids.updateAndGet { maxOf(it, max) } }
                synchronized(historyLock) {
                    if (clears.get() == generation) {
                        _history.value = (_history.value + before).distinctBy { it.id to it.queuedAt }.sortedByDescending { it.endedAt }.take(HISTORY)
                    }
                }
                historyFile = file
                write(file)
            }
        }
    }

    /** Forgets every finished Job, including ones that only just ended and are still in [list]. */
    fun clearHistory() {
        synchronized(historyLock) {
            clears.incrementAndGet()
            _list.update { l -> l.filter(::isActive) }
            _history.value = emptyList()
        }
        scope.launch { save() }
    }

    /** Adds Job [id], as it is now, to the top of the history, unless it has been cleared since it ended. */
    private fun remember(id: Long) {
        synchronized(historyLock) {
            val j = _list.value.firstOrNull { it.id == id } ?: return
            _history.value = (listOf(j) + _history.value.filterNot { it.id == j.id && it.queuedAt == j.queuedAt }).take(HISTORY)
        }
        scope.launch { save() }
    }

    private suspend fun save() = saving.withLock { historyFile?.let(::write) }

    /** Writes the history, and the Jobs still to finish (so ones cut short can be told of), to [file] through a synced temporary file, so a crash leaves the old one or the new one. */
    private fun write(file: File) {
        // Both at once, so a Job ending now isn't written as unfinished and as ended.
        val all = synchronized(historyLock) { _list.value.filter { isActive(it) && it.id !in quietIds } + _history.value }
        runCatching { app.rommsync.romm.writeSynced(file, json.encodeToString(kotlinx.serialization.builtins.ListSerializer(JobInfo.serializer()), all)) }
    }

    private fun now() = System.currentTimeMillis()

    /**
     * Queues [block]. Its return value becomes the Job's message when it finishes. A [quiet] Job
     * (a routine recheck) disappears as soon as it succeeds instead of staying listed. [onSkip]
     * runs instead of [block] when the Job is cancelled before it starts (to clean up after it).
     * [subject], [auto], [lane] and [alone] are as in [JobInfo]; only a main Job can be [alone].
     */
    fun run(label: String, quiet: Boolean = false, onSkip: () -> Unit = {}, subject: String? = null, auto: Boolean = false, lane: Lane = Lane.MAIN, alone: Boolean = false, block: suspend Progress.() -> String?): Long = synchronized(queues) {
        // One at a time, so each lane has them in the order of their ids.
        val id = ids.incrementAndGet()
        if (quiet) quietIds += id
        _list.update { it + JobInfo(id, label, "waiting", queuedAt = now(), subject = subject, auto = auto, lane = lane, alone = alone) }
        noteQueue()
        if (!quiet) scope.launch { save() }
        queues.getValue(lane).trySend(Queued(id, alone) {
            // Atomically, so a cancel can't land between the check and the start.
            if (!transition(id, "waiting") { it.copy(state = "running", step = null, startedAt = now()) }) {
                // Cancelled while waiting: it went into the history then.
                cancelled -= id
                quietIds -= id
                runCatching(onSkip)
                return@Queued
            }
            noteQueue()
            val progress = object : Progress {
                override fun isCancelled() = id in cancelled
                private var last = 0L
                override fun progress(done: Long, total: Long) {
                    val now = System.nanoTime()
                    if (done < total && now - last < 200_000_000) return
                    last = now
                    set(id) { it.copy(done = done, total = total) }
                }
                override fun step(text: String?) = set(id) { if (it.state == "running" && id !in cancelled) it.copy(step = text) else it }
                @Volatile var warned = false
                override fun warn() { warned = true }
                @Volatile var holding = alone
                override suspend fun <T> withoutSyncs(block: suspend () -> T): T {
                    check(lane == Lane.MAIN) { "A sync can't wait for syncs" }
                    if (holding) return block()
                    holding = true
                    // Those that wait for it now can say so.
                    set(id) { it.copy(alone = true) }
                    noteQueue()
                    try { return withoutSyncs(0, ::isCancelled, block = block) } finally {
                        holding = false
                        set(id) { it.copy(alone = false) }
                        noteQueue()
                    }
                }
            }
            var keep = true
            try {
                val msg = progress.block()
                // A quiet Job vanishes when it succeeds, but not when some of it didn't.
                if (quiet && !progress.warned) {
                    keep = false
                } else {
                    transition(id, "running") { it.copy(state = "done", message = msg, step = null, warning = progress.warned, done = it.total.coerceAtLeast(it.done), endedAt = now()) }
                }
            } catch (e: java.util.concurrent.CancellationException) {
                if (!scope.isActive) throw e
                transition(id, "running") { it.copy(state = "cancelled", message = e.message?.takeIf(String::isNotBlank) ?: "Cancelled", step = null, endedAt = now()) }
            } catch (e: Throwable) {
                // An Error too, such as too little memory for one file: the app and the Jobs after this one go on.
                transition(id, "running") { it.copy(state = "failed", step = null, message = e.said(), endedAt = now()) }
            }
            // Off the list first: it's still "running" there, and would be taken for unfinished.
            if (!keep) _list.update { l -> l.filterNot { it.id == id } }
            cancelled -= id
            quietIds -= id
            noteQueue()
            if (keep) {
                remember(id)
                forgetLater(id)
            }
        })
        id
    }

    /**
     * Cancels Job [id]: a waiting one never starts, a running one is asked to stop (it stops at its
     * next safe point). False if it isn't waiting or running.
     */
    fun cancel(id: Long): Boolean {
        if (_list.value.none { it.id == id && isActive(it) }) return false
        // Flagged first, so a Job that starts right now already sees it.
        cancelled += id
        val skipped = transition(id, "waiting") { it.copy(state = "cancelled", message = "Cancelled", step = null, endedAt = now()) }
        if (skipped) {
            noteQueue()
            // Into the history now, not once the Jobs ahead of it are done.
            remember(id)
            forgetLater(id)
        }
        val ok = skipped || transition(id, "running") { it.copy(message = CANCELLING, step = null) } ||
            // It saw the flag and stopped already.
            _list.value.any { it.id == id && it.state == "cancelled" }
        if (!ok) cancelled -= id
        return ok
    }

    /** Applies [f] to Job [id] only if it's in state [from], atomically. True if it was. */
    private fun transition(id: Long, from: String, f: (JobInfo) -> JobInfo): Boolean {
        while (true) {
            val l = _list.value
            val j = l.firstOrNull { it.id == id } ?: return false
            if (j.state != from) return false
            if (_list.compareAndSet(l, l.map { if (it.id == id) f(it) else it })) return true
        }
    }

    private fun forgetLater(id: Long) = scope.launch {
        delay(keepFinishedMs)
        _list.update { l -> l.filterNot { it.id == id } }
    }

    fun active(): Boolean = _list.value.any(::isActive)

    private fun isActive(j: JobInfo) = j.state == "waiting" || j.state == "running"

    /** Job [id]'s state ("waiting", "running", "done"...), or null once it has left the list. */
    fun stateOf(id: Long): String? = _list.value.firstOrNull { it.id == id }?.state

    /** Tells each waiting Job what it's queued behind: the running one, and how many more first. */
    private fun noteQueue() = _list.update { l ->
        l.map { j ->
            if (j.state != "waiting") return@map j
            val ahead = aheadOf(j, l)
            j.copy(step = ahead.firstOrNull { it.state == "running" }?.let { "Queued behind ${it.label}" + if (ahead.size > 1) " and ${ahead.size - 1} more" else "" })
        }
    }

    private fun set(id: Long, f: (JobInfo) -> JobInfo) = _list.update { l -> l.map { if (it.id == id) f(it) else it } }
}
