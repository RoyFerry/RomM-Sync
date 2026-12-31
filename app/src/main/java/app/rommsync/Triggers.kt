package app.rommsync

/**
 * Turns L2 and R2 into steps, -1 and 1. Controllers send them as buttons, as how far they're pulled, or as
 * both at once: a pull is one step however it comes.
 */
internal class Triggers(private val onStep: (Int) -> Unit) {
    private class Trigger { var key = false; var pulled = false }
    private val left = Trigger()
    private val right = Trigger()

    fun key(by: Int, down: Boolean) = change(by) { it.key = down }

    /** How far each is pulled, 0 to 1. */
    fun axes(l: Float, r: Float) {
        change(-1) { it.pulled = l > if (it.pulled) RELEASED else PULLED }
        change(1) { it.pulled = r > if (it.pulled) RELEASED else PULLED }
    }

    /** What's let go of in another window isn't told here. */
    fun release() { for (t in listOf(left, right)) { t.key = false; t.pulled = false } }

    private fun change(by: Int, set: (Trigger) -> Unit) {
        val t = if (by < 0) left else right
        val held = t.key || t.pulled
        set(t)
        if (!held && (t.key || t.pulled)) onStep(by)
    }
}

/** Apart, so that one held about halfway doesn't step over and over. */
private const val PULLED = 0.5f
private const val RELEASED = 0.25f
