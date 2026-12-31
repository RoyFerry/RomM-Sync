package app.rommsync.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import kotlinx.coroutines.launch
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.onPlaced
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

/** What opened a screen: one thing, or the one with [key], number [index], of a list called [place]. */
data class Spot(val place: String, val key: String = "", val index: Int = 0)

/**
 * The key in the list called [place] that gets the focus on coming back, or null when that's not in it.
 * When what was opened has left the list (a game downloaded since isn't "not here" any more), it's
 * what has taken its place.
 */
inline fun Nav.returnKey(place: String, list: () -> List<String>): String? {
    val spot = returning?.takeIf { it.place == place } ?: return null
    val keys = list()
    return if (spot.key in keys) spot.key else keys.getOrNull(spot.index.coerceIn(0, keys.lastIndex.coerceAtLeast(0)))
}

/** Takes the focus back when [here], on coming back to a screen. Does nothing in touch mode, where nothing has it. */
fun Modifier.returnFocus(nav: Nav, here: Boolean): Modifier = composed {
    val requester = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    var focused by remember { mutableStateOf(false) }
    if (here) LaunchedEffect(Unit) {
        if (input.inputMode == InputMode.Touch) { nav.returned(); return@LaunchedEffect }
        // The back button going away sends the focus looking for a new home, so ask until it has settled.
        var held = 0
        repeat(30) {
            withFrameNanos { }
            if (focused) held++ else { held = 0; requester.requestFocus() }
            if (held == 4) { nav.returned(); return@LaunchedEffect }
        }
        nav.returned()
    }
    focusRequester(requester).onFocusChanged { focused = it.hasFocus }
}

/**
 * Sends the D-pad's first press, in whatever direction, to [first]. With nothing focused (the app just
 * opened or come back to, or used by touch until now), Compose would go to what's nearest an edge.
 */
fun Modifier.firstFocus(nav: Nav, first: FocusRequester): Modifier = composed {
    val input = LocalInputModeManager.current
    val window = LocalWindowInfo.current
    val scope = rememberCoroutineScope()
    val state = remember { object { var fresh = true; var focused = false } }
    LaunchedEffect(input.inputMode) {
        if (input.inputMode == InputMode.Touch) state.fresh = true
        // A press in a menu or dialog, or with a text field in use, isn't the first one here.
        else if (state.focused || !window.isWindowFocused) state.fresh = false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { state.fresh = true }
    onFocusChanged {
        val gained = it.hasFocus && !state.focused
        state.focused = it.hasFocus
        if (gained && state.fresh && input.inputMode != InputMode.Touch) {
            state.fresh = false
            if (nav.returning == null) scope.launch { first.requestFocus() }
        }
    }
}

/** What can take the focus in the screen in view, and where it is: everything with a [focusSpot]. */
class FocusSpots {
    /** Whether something in the screen has the focus, not the bars around it. */
    internal var focused = false
    internal val all = mutableMapOf<FocusRequester, LayoutCoordinates>()
    /** What a screen just opened gives the focus to, where that isn't the first thing there. */
    var first: FocusRequester? = null
    /** Focuses what's nearest to [to] and takes it: a disabled button doesn't. */
    internal fun focusNearest(to: Offset): Boolean =
        all.entries.filter { it.value.isAttached }.sortedBy { (it.value.boundsInRoot().center - to).getDistanceSquared() }.map { it.key }.any { it.requestFocus() }
}

/** Null in a dialog, which is a window of its own, and in a screen on its way out. */
val LocalFocusSpots = staticCompositionLocalOf<FocusSpots?> { null }

/** Marks what [keepFocus] can move the focus to. Goes before what makes it focusable; [focusRing] includes it. Not while it isn't [enabled], as nothing can. */
fun Modifier.focusSpot(enabled: Boolean = true): Modifier = composed {
    val spots = LocalFocusSpots.current
    val requester = remember { FocusRequester() }
    val at = remember { object { var placed: LayoutCoordinates? = null } }
    DisposableEffect(spots, enabled) {
        if (enabled) at.placed?.let { spots?.all?.set(requester, it) }
        onDispose { spots?.all?.remove(requester) }
    }
    onPlaced { at.placed = it; if (enabled) spots?.all?.set(requester, it) }.focusRequester(requester)
}

/**
 * Keeps the focus in the screen when what had it goes away. Left alone it would land on the back button
 * or the side rail. It goes to what's nearest to where that was (the next conflict once one is settled,
 * the next folder once one is removed). [leave] says whether the D-pad may leave in a direction.
 */
fun Modifier.keepFocus(nav: Nav, spots: FocusSpots, leave: (FocusDirection) -> Boolean): Modifier = composed {
    val requester = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    val scope = rememberCoroutineScope()
    val was = remember { object { var here = false; var left = false; var at: Offset? = null } }
    // Only the press under way can take the focus out: one toward an edge with nothing past it doesn't count later.
    onPreviewKeyEvent { was.left = false; false }
        .focusRequester(requester)
        .onFocusedBoundsChanged { c -> if (c != null && c.isAttached) { was.at = c.boundsInRoot().center; nav.focusAt = was.at } }
        .onFocusChanged {
            val lost = was.here && !it.hasFocus && !was.left
            was.here = it.hasFocus
            spots.focused = it.hasFocus
            if (it.hasFocus) was.left = false
            if (lost && nav.returning == null && input.inputMode != InputMode.Touch) scope.launch {
                // The focus is given a new home elsewhere meanwhile, so ask until it has settled here.
                var held = 0
                repeat(20) {
                    withFrameNanos { }
                    if (held == 3 || was.left || nav.returning != null || input.inputMode == InputMode.Touch) return@launch
                    if (was.here) held++
                    else {
                        held = 0
                        if (was.at?.let(spots::focusNearest) != true) requester.requestFocus()
                    }
                }
            }
        }
        .focusProperties { onExit = { if (leave(requestedFocusDirection)) was.left = true else cancelFocusChange() } }
        .focusGroup()
}

/**
 * Gives a screen opened from the one before it (not from the bars, which keep the focus) the focus, on
 * the first thing there, without waiting for the old one to animate out. In a tab shown again, that's
 * what's where the focus was when it was left. Coming back, [returnFocus] does it.
 */
fun Modifier.openFocus(nav: Nav, spots: FocusSpots): Modifier = composed {
    val requester = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    var inside by remember { mutableStateOf(false) }
    val wanted = remember { spots.focused && nav.returning == null && input.inputMode != InputMode.Touch }
    val at = remember { nav.landing }
    if (wanted) LaunchedEffect(Unit) {
        var tries = 0
        while (!inside && tries++ < 10) { withFrameNanos { }; if (!inside && at?.let(spots::focusNearest) != true && spots.first?.requestFocus() != true) requester.requestFocus() }
    }
    focusRequester(requester).onFocusChanged { inside = it.hasFocus }.focusGroup()
}
