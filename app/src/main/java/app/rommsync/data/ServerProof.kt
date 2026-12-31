package app.rommsync.data

import app.rommsync.romm.RommUnreachable
import app.rommsync.romm.ServerUnproven
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Makes sure a server reached over plain http is the user's RomM before it gets the sign-in. On another
 * network, whatever has the home address there would otherwise be handed it.
 *
 * RomM gives covers to anyone who knows their address, so while the server is known to be the right one
 * the app remembers a random few by their hash. On each new network it asks for some of them (without the
 * sign-in): only the user's RomM knows which picture belongs to which address. It doesn't help against
 * someone in between who passes everything on: only https does. That's checked by its certificate, so not here.
 */
class ServerProof(
    private val file: File,
    /** Names the networks connected to now: another answer means a server has to prove itself again. */
    private val networks: () -> String,
    /** The cover at a path on the server at an address, without the sign-in. Null if it hasn't got it; throws an IOException if it can't be reached. */
    private val fetch: (url: String, path: String) -> ByteArray?,
    /** Whether a RomM answers at an address. */
    private val answers: (url: String) -> Boolean = { true },
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Serializable private data class Known(val server: String, val at: Long, val covers: Map<String, String>)

    /** Held while covers are fetched to remember, which mustn't keep a check waiting. */
    private val learning = Any()
    @Volatile private var clears = 0
    private val json = Json { ignoreUnknownKeys = true }
    @Volatile private var known: Known? = runCatching { json.decodeFromString<Known>(file.readText()) }.getOrNull()
    /** Addresses found right, each with the networks it was on. */
    private val proven = java.util.concurrent.ConcurrentHashMap.newKeySet<Pair<String, String>>()

    private val _doubted = MutableStateFlow<Set<String>>(emptySet())
    /** Addresses where a RomM answers that couldn't show it's the user's. */
    val doubted: StateFlow<Set<String>> get() = _doubted

    private fun safe(url: String) = url.startsWith("https://", ignoreCase = true)
    private fun isProven(url: String) = safe(url) || (url to networks()) in proven

    /** Returns if the server at [url] is RomM server [server], else throws: a [ServerUnproven], or a [RommUnreachable] if it can't be asked. Blocks. */
    fun check(url: String, server: String?) {
        if (isProven(url)) return
        // One at a time: the others then find it proven.
        synchronized(this) {
            // The network can change while it's asked: then that says nothing about who gets the sign-in.
            repeat(3) { if (isProven(url)) return; prove(url, server) }
            if (!isProven(url)) throw RommUnreachable("The network keeps changing")
        }
    }

    private fun prove(url: String, server: String?) {
        val on = networks()
        val covers = known?.takeIf { it.server == server }?.covers.orEmpty().entries.shuffled()
        val right = HashSet<String>()
        // A few may have changed on RomM since, so some wrong answers are let pass; a stranger gets none right.
        for ((path, hash) in covers.take(ASKED)) {
            val got = try { fetch(url, path) } catch (e: IOException) { undoubt(url); throw RommUnreachable("RomM couldn't be reached at $url", e) }
            if (got != null && hash(got) == hash) right += hash
            if (right.size >= NEEDED) break
        }
        if (right.size < NEEDED) {
            if (covers.isEmpty() && !answers(url)) { undoubt(url); throw RommUnreachable("RomM couldn't be reached at $url") }
            _doubted.update { it + url }
            throw ServerUnproven("Can't verify the server at $url, so your sign-in wasn't sent. Confirm it in Settings.")
        }
        trust(url, on)
    }

    /** Whether there's enough to tell [server] by. */
    fun knows(server: String?): Boolean = known?.let { it.server == server && it.covers.size >= NEEDED } == true

    /** Nothing answers at [url] now, so there's nothing to doubt. */
    fun undoubt(url: String) = _doubted.update { it - url }

    /** Takes the user's word for it that the server at [url] is theirs, on the networks connected to now. */
    fun confirm(url: String) = trust(url, networks())

    private fun trust(url: String, on: String) {
        if (!safe(url)) proven += url to on
        _doubted.update { it - url }
    }

    /**
     * Remembers some of [paths], covers of [server], from its address [url], for later checks. Keeps
     * those it has that are still in use, but for once in a while, as a cover can change in place. Blocks.
     */
    fun learn(url: String, server: String, paths: Collection<String>) = synchronized(learning) {
        val since = clears
        val on = networks()
        check(url, server)
        val all = paths.toSet()
        val old = known?.takeIf { it.server == server && clock() - it.at in 0 until REFRESH_MS }
        val covers = LinkedHashMap(old?.covers.orEmpty().filterKeys { it in all })
        if (covers.size >= NEEDED * 2 && covers.size >= minOf(KEPT, all.size) / 2) return@synchronized
        for (p in (all - covers.keys).shuffled().take(KEPT * 2)) {
            if (covers.size >= KEPT) break
            val got = fetch(url, p) ?: continue
            // Tiny pictures and repeated ones could be guessed.
            if (got.size >= SMALLEST) hash(got).let { h -> if (h !in covers.values) covers[p] = h }
        }
        // Moved to another network meanwhile: some may be from another server.
        if (!safe(url) && networks() != on) return@synchronized
        if (covers.size < NEEDED) return@synchronized
        synchronized(this) {
            // Signed out meanwhile.
            if (clears != since) return@synchronized
            val now = Known(server, old?.at ?: clock(), covers)
            if (runCatching { app.rommsync.romm.writeSynced(file, json.encodeToString(Known.serializer(), now)) }.isFailure) return@synchronized
            known = now
        }
    }

    /** Forgets everything, on signing out. */
    fun clear() = synchronized(this) {
        clears++
        known = null
        file.delete()
        proven.clear()
        _doubted.value = emptySet()
    }

    private fun hash(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }

    companion object {
        const val NEEDED = 3
        const val ASKED = 12
        const val KEPT = 24
        const val SMALLEST = 1024
        private const val REFRESH_MS = 7 * 24 * 60 * 60_000L
    }
}
