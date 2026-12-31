package app.rommsync.data

import app.rommsync.jobs.said
import app.rommsync.romm.RommException
import app.rommsync.romm.RommLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import java.time.Instant

/** A line of RomM's log, numbered in the order they came. */
data class LogLine(val id: Long, val log: RommLog) {
    /** Without the colours meant for a terminal, and on one line. */
    val message: String by lazy { log.message.replace(ANSI, "").trimEnd().replace(Regex("\\s*\\n\\s*"), " ⏎ ") }

    /** As it's copied and saved. */
    val text: String get() = "[${Instant.ofEpochMilli(log.ts)}] ${log.level} [${log.module}] $message"

    private companion object { val ANSI = Regex("\u001B\\[[0-9;?]*[A-Za-z]") }
}

/** The log's levels, from the least up. */
val LOG_LEVELS = listOf("DEBUG", "INFO", "WARNING", "ERROR", "CRITICAL")

/** Those of [lines] of at least [level], of [module] and with [search] in the module or the message; null leaves either out. */
fun shownLogs(lines: List<LogLine>, level: String?, module: String?, search: String): List<LogLine> {
    val least = LOG_LEVELS.indexOf(level)
    val q = search.trim()
    return lines.filter { l ->
        (least < 0 || LOG_LEVELS.indexOf(l.log.level.uppercase()) >= least) && (module == null || l.log.module == module) &&
            (q.isEmpty() || l.message.contains(q, ignoreCase = true) || l.log.module.contains(q, ignoreCase = true))
    }
}

data class LogsState(
    /** The oldest first. */
    val lines: List<LogLine> = emptyList(),
    val asked: Boolean = false,
    val error: String? = null,
    /** RomM won't show them to this sign-in. */
    val refused: Boolean = false,
)

/** RomM's log as it grows, for as long as something asks: RomM only gives its last lines, not which are new. */
class ServerLogs(private val ask: (limit: Int) -> List<RommLog>, private val signIn: () -> String?) {
    private val _state = MutableStateFlow(LogsState())
    val state: StateFlow<LogsState> get() = _state
    /** All that came, also what was cleared: what's new is told by it. */
    private var have = emptyList<LogLine>()
    private var clearedTo = -1L
    private var next = 0L

    /** Asks for what's new: a few lines, or everything where that leaves a gap. */
    suspend fun refresh() {
        val by = signIn() ?: return
        val few = synchronized(this) { have.isNotEmpty() }
        val got = withContext(Dispatchers.IO) { runCatching {
            val some = ask(if (few) SOME else ALL)
            if (few && some.size >= SOME && synchronized(this@ServerLogs) { overlap(have, some) } == 0) ask(ALL) else some
        } }
        synchronized(this) {
            if (signIn() != by) return
            got.onSuccess { l ->
                have = (have + l.drop(overlap(have, l)).map { LogLine(next++, it) }).takeLast(KEPT)
                _state.value = LogsState(have.filter { it.id > clearedTo }, asked = true)
            }.onFailure { e ->
                val status = (e as? RommException)?.status
                _state.value = _state.value.copy(
                    asked = true, refused = status == 403,
                    error = if (status == 404) "RomM's log viewer is turned off or missing." else e.said(),
                )
            }
        }
    }

    /** Takes what's there off the page. */
    @Synchronized fun clear() { clearedTo = next - 1; _state.value = _state.value.copy(lines = emptyList()) }

    @Synchronized fun forget() { have = emptyList(); clearedTo = -1; next = 0; _state.value = LogsState() }

    companion object {
        private const val SOME = 200
        private const val ALL = 1000
        /** How many lines the page keeps, as RomM's own does. */
        const val KEPT = 2000

        /** How many of [got]'s first lines are the last of [have]. */
        internal fun overlap(have: List<LogLine>, got: List<RommLog>): Int =
            (minOf(have.size, got.size) downTo 1).firstOrNull { n -> (0 until n).all { have[have.size - n + it].log == got[it] } } ?: 0
    }
}
