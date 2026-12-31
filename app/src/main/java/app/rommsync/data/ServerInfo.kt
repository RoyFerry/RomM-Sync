package app.rommsync.data

import app.rommsync.jobs.said
import app.rommsync.romm.RommAbout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

/** What RomM said of itself when it last answered, at [at], and why it hasn't since, if it was asked and didn't. */
data class ServerState(val about: RommAbout? = null, val at: Long = 0, val error: String? = null)

/** What RomM says of itself, kept for the widget and the page that show it. */
class ServerInfo(
    /** Asks RomM, also for what each metadata source knew if that's wanted. Blocks. */
    private val ask: (matches: Boolean) -> RommAbout,
    /** Tells one sign-in from another. */
    private val signIn: () -> String?,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private val _state = MutableStateFlow(ServerState())
    val state: StateFlow<ServerState> get() = _state
    /** Counts the askings, so that only the latest's answer is kept: an earlier one may still wait on an address that's gone. */
    private var askings = 0
    /** What the last answer was asked [of][refresh]. */
    private var last: Any? = null

    /**
     * Asks again, unless it answered [lately][RECENT_MS] for the same [of], which is what the answer depends
     * on (the address and the last comparison); for the page, which shows it [all], always.
     */
    suspend fun refresh(all: Boolean, of: Any?) {
        val by = signIn() ?: return
        val mine = synchronized(this) {
            val was = _state.value
            if (!all && last == of && was.error == null && clock() - was.at in 0 until RECENT_MS) return
            ++askings
        }
        val got = withContext(Dispatchers.IO) { runCatching { ask(all) } }
        synchronized(this) {
            // Of a RomM that has been left since, or overtaken.
            if (signIn() != by || mine != askings) return
            val was = _state.value
            last = of
            _state.value = got.fold(
                { ServerState(if (it.matches != null) it else it.copy(matches = was.about?.matches, matchesOf = was.about?.matchesOf, regionsOf = was.about?.regionsOf), clock()) },
                { was.copy(error = it.said()) },
            )
        }
    }

    @Synchronized fun forget() { askings++; _state.value = ServerState() }

    private companion object { const val RECENT_MS = 60_000L }
}
