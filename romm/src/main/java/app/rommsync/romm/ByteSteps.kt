package app.rommsync.romm

import app.rommsync.jobs.Jobs
import app.rommsync.roms.Sizes

/** Has [job] say how much of one file is through and how fast it goes, after [label]: "Uploading X: 4 MB of 9 MB · 2 MB/s". */
class ByteSteps(private val job: Jobs.Progress, private val label: String) {
    private val rate = Rate()
    private val shown = Throttle()

    /** [done] bytes of [size] are through; [size] is 0 or less while unknown. */
    fun at(done: Long, size: Long) {
        val speed = rate.add(done)?.let { " · ${Sizes.format(it)}/s" }.orEmpty()
        shown.run { job.step("$label: ${Sizes.format(done)}" + (if (size > 0) " of ${Sizes.format(size)}" else "") + speed) }
    }
}

/** Bytes a second over the last few seconds: steady enough to read, quick to follow a change. */
internal class Rate(private val windowNs: Long = 5_000_000_000L, private val now: () -> Long = System::nanoTime) {
    private val samples = ArrayDeque<Pair<Long, Long>>()

    /** Records that [bytes] are done so far; the rate, or null until a second has passed. */
    fun add(bytes: Long): Long? {
        val t = now()
        // Started over: what came before says nothing about the speed now.
        if (samples.isNotEmpty() && bytes < samples.last().second) samples.clear()
        samples.addLast(t to bytes)
        while (samples.size > 2 && t - samples.first().first > windowNs) samples.removeFirst()
        val (t0, b0) = samples.first()
        val dt = t - t0
        return if (dt < 1_000_000_000L) null else ((bytes - b0) * 1e9 / dt).toLong()
    }
}

/** Lets a step through at most four times a second: byte counts change with every MB. */
internal class Throttle {
    private var last = 0L
    fun run(show: () -> Unit) {
        val now = System.nanoTime()
        if (now - last >= 250_000_000) { last = now; show() }
    }
}
