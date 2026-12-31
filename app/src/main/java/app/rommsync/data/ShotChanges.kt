package app.rommsync.data

import androidx.compose.runtime.mutableStateMapOf
import app.rommsync.jobs.said
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommException
import app.rommsync.romm.RommScreenshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * What the user has done to games' screenshots on RomM, by ROM id. Kept outside the page, as it goes on when its tab
 * or page is left.
 */
object ShotChanges {
    /** One at work: what it says it's doing. */
    val busy = mutableStateMapOf<Int, String>()
    /** Why the last one failed, or part of it. */
    val failed = mutableStateMapOf<Int, String>()
    /** How many have ended: the screenshots are asked for again then. */
    val ended = mutableStateMapOf<Int, Int>()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** On signing out: they were for that RomM's games. */
    fun forget() { busy.clear(); failed.clear(); ended.clear() }

    /** Does [change] for each of [items] on game [romId], saying it's [doing] that. One at a time for each game. */
    fun <T> start(romId: Int, items: List<T>, doing: String, change: (RommClient, T) -> Unit) {
        if (items.isEmpty() || romId in busy) return
        busy[romId] = doing
        failed.remove(romId)
        // The ids are this RomM's.
        val gen = App.remote.generationNow()
        scope.launch {
            val problem = withContext(Dispatchers.IO) { runCatching { App.remote.client(gen) }.mapCatching { api -> each(items) { change(api, it) } }.getOrElse { it.said() } }
            if (gen != App.remote.generationNow()) return@launch
            problem?.let { failed[romId] = it }
            busy.remove(romId)
            ended[romId] = (ended[romId] ?: 0) + 1
        }
    }

    /** Does [change] for each of [items]; what went wrong, or null. RomM refusing one doesn't keep it from the rest, but being out of reach does. */
    fun <T> each(items: List<T>, change: (T) -> Unit): String? {
        var done = 0
        var first: Exception? = null
        for (item in items) try { change(item); done++ } catch (e: Exception) {
            if (first == null) first = e
            if (e !is RommException && e !is Refused) break
        }
        val e = first ?: return null
        return if (items.size == 1) e.said() else "$done of ${items.size} done. ${e.said()}"
    }

    /** One picture that can't be added, whatever becomes of the others. */
    class Refused(message: String) : IOException(message)

    /** Deletes [s] on RomM. One that's gone already is as good as deleted. */
    fun delete(api: RommClient, s: RommScreenshot) {
        try { api.deleteScreenshot(s.id) } catch (e: RommException) { if (e.status != 404) throw e }
    }

    /**
     * The name to add [picture], called [name], under to a game whose own screenshots are [there]: RomM would put one of the
     * same name in the other's place. Null if it's there already.
     */
    fun nameFor(name: String, picture: File, there: List<RommScreenshot>): String? {
        if (picture.extension.lowercase() !in TYPES) throw Refused("$name isn't a PNG, JPEG, WebP or GIF.")
        if (there.any { it.fileName.equals(name, true) && it.size == picture.length() }) return null
        val taken = there.map { it.fileName.lowercase() }.toSet()
        val stem = name.substringBeforeLast('.')
        val end = name.substringAfterLast('.')
        return generateSequence(1) { it + 1 }.map { if (it == 1) name else "$stem ($it).$end" }.first { it.lowercase() !in taken }
    }

    private val TYPES = setOf("png", "jpg", "jpeg", "webp", "gif")
}
