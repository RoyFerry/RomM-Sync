package app.rommsync.work

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/** Runs [block], which goes on until it's cancelled, and starts it again should an error end it: soon at first, later each time it does so again right away. */
internal suspend fun keepUp(onError: (Exception) -> Unit, firstMs: Long = 10_000, longestMs: Long = 10 * 60_000L, clock: () -> Long = { System.nanoTime() / 1_000_000 }, block: suspend () -> Unit) {
    var wait = firstMs
    while (true) {
        val began = clock()
        try { return block() } catch (e: CancellationException) { throw e } catch (e: Exception) { onError(e) }
        // It worked for a good while: this is another error.
        if (clock() - began > longestMs) wait = firstMs
        delay(wait)
        wait = (wait * 2).coerceAtMost(longestMs)
    }
}
