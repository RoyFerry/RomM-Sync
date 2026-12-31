package app.rommsync.data

import app.rommsync.jobs.said
import app.rommsync.romm.EventFilter
import app.rommsync.romm.RommEvent
import app.rommsync.romm.RommEvents
import app.rommsync.romm.RommException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

data class EventsState(
    val filter: EventFilter = EventFilter(),
    /** The newest first. */
    val events: List<RommEvent> = emptyList(),
    val more: Boolean = false,
    val busy: Boolean = false,
    val asked: Boolean = false,
    val error: String? = null,
    /** Who did something, of all seen so far: RomM doesn't tell a paired device who its users are. */
    val actors: Map<Int, String> = emptyMap(),
)

/** RomM's audit log, a page at a time. */
class EventLog(private val ask: (EventFilter, limit: Int, offset: Int, maxId: Long?) -> RommEvents, private val signIn: () -> String?) {
    private val _state = MutableStateFlow(EventsState())
    val state: StateFlow<EventsState> get() = _state
    /** Counts the askings: only the latest's answer is kept. */
    private var askings = 0
    private var maxId: Long? = null

    /** The first page of what [filter] lets through. What's shown stays until it's there. */
    suspend fun load(filter: EventFilter) = page(filter, first = true)

    /** The next page, if there's one and none is on its way. */
    suspend fun more() = page(null, first = false)

    /** Of [wanted], or on with what's shown. */
    private suspend fun page(wanted: EventFilter?, first: Boolean) {
        val by = signIn() ?: return
        val mine: Int
        val from: Int
        val upTo: Long?
        val filter: EventFilter
        synchronized(this) {
            if (!first && _state.value.run { !more || busy }) return
            filter = wanted ?: _state.value.filter
            upTo = if (first) null else maxId
            mine = ++askings
            from = if (first) 0 else _state.value.events.size
            _state.value = _state.value.copy(filter = filter, busy = true, error = null)
        }
        val got = try { withContext(Dispatchers.IO) { runCatching { ask(filter, PAGE, from, upTo) } } } catch (e: CancellationException) {
            synchronized(this) { if (mine == askings) _state.value = _state.value.copy(busy = false) }
            throw e
        }
        synchronized(this) {
            if (mine != askings || signIn() != by) return
            val was = _state.value
            _state.value = got.fold({ p ->
                if (first) maxId = p.maxId
                val all = (if (first) p.items else was.events + p.items).distinctBy { it.id }
                was.copy(events = all, actors = was.actors + p.items.mapNotNull { it.actor }.associate { it.id to it.username }, more = p.items.isNotEmpty() && all.size < p.total, busy = false, asked = true)
            }, { e ->
                val gone = (e as? RommException)?.status == 404
                // Shown for another filter, they'd pass for what this one found.
                was.copy(events = if (first && was.asked) emptyList() else was.events, more = !first && was.more, busy = false, asked = true, error = if (gone) "This RomM doesn't keep an event log." else e.said())
            })
        }
    }

    @Synchronized fun forget() { askings++; maxId = null; _state.value = EventsState() }

    private companion object { const val PAGE = 200 }
}
