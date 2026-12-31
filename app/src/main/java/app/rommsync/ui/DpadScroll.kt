@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.rommsync.ui

import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.onFocusedBoundsChanged
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Lets the D-pad read a scrolling screen to its end. Focus only scrolls as far as the last thing that
 * takes it, which leaves text under that (a game's summary, its files) out of reach. So Down with
 * nothing further to focus scrolls [state], and Up scrolls back until what has the focus shows again.
 * So it is where the next thing to focus is more than a step away, or what's between would fly past.
 * Goes before the modifier that scrolls.
 */
fun Modifier.dpadScroll(state: ScrollableState): Modifier = composed {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val at = remember { FocusedIn() }
    val spots = LocalFocusSpots.current
    // A lazy list doesn't have what's further on yet, so there the focus finds its own way.
    fun far(down: Boolean) = state is ScrollState && spots != null && at.isFar(down, spots.all.values)
    fun scroll(by: Float) { scope.launch { state.animateScrollBy(by) } }
    onPlaced { at.view = it }
        .onFocusedBoundsChanged { at.focused = it }
        .onPreviewKeyEvent { e ->
            if (inLines > 0) return@onPreviewKeyEvent false
            // A press of what's scrolled out of sight only shows it: the user can't see what they'd be pressing.
            val away = if (e.type == KeyEventType.KeyDown && e.key in PRESS) at.outOfSight() else 0f
            if (away != 0f) scroll(away)
            // Both ways are taken before a text field in here can keep them.
            val down = e.type == KeyEventType.KeyDown && e.key == Key.DirectionDown && at.height > 0f && state.canScrollForward
            if (down && (far(down = true) || !focus.moveFocus(FocusDirection.Down))) scroll(at.height * STEP)
            val up = e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp && state.canScrollBackward && (at.isAbove() || far(down = false))
            if (up) scroll(-at.height * STEP)
            away != 0f || down || up
        }
        // Down goes on to a bar under the screen only from its end.
        .focusProperties { onExit = { if (requestedFocusDirection == FocusDirection.Down && state.canScrollForward) cancelFocusChange() } }
        .focusGroup()
}

/**
 * Lets the D-pad read a dialog that's only text over its buttons. The focus is on those, so Up and Down
 * scroll [state] from there. Goes on the dialog itself.
 */
fun Modifier.dialogScroll(state: ScrollState): Modifier = composed {
    val scope = rememberCoroutineScope()
    onPreviewKeyEvent { e ->
        val by = when {
            e.type != KeyEventType.KeyDown -> 0f
            e.key == Key.DirectionDown && state.canScrollForward -> STEP
            e.key == Key.DirectionUp && state.canScrollBackward -> -STEP
            else -> 0f
        }
        if (by != 0f) scope.launch { state.animateScrollBy(by * state.viewportSize) }
        by != 0f
    }
}

/** How many fields of several lines are being typed in: Up and Down are for the cursor then. */
private var inLines = 0

/**
 * A one-line text field, given the modifier to put on it, that the D-pad can pass through. Up and Down
 * go on to what's above and below, where the field would keep them for its cursor; so do Left and Right
 * to the sides, unless the keyboard is up. It comes up on A or a tap, not over the screen each time the
 * field gets the focus; with [open] it does the first time. B puts it away. In one of several [lines], Up and Down move
 * the cursor while the keyboard is up.
 */
@Composable
fun DpadField(open: Boolean = false, enabled: Boolean = true, lines: Boolean = false, field: @Composable (Modifier) -> Unit) {
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val input = LocalInputModeManager.current
    val scope = rememberCoroutineScope()
    var asked by remember { mutableStateOf(open) }
    val typing = WindowInsets.isImeVisible
    var had by remember { mutableStateOf(false) }
    // Shown once the field's input has started, which waits for this.
    fun ask() { asked = true; scope.launch { repeat(3) { withFrameNanos { } }; keyboard?.show() } }
    if (lines) {
        val editing = typing && had
        DisposableEffect(editing) { if (editing) inLines++; onDispose { if (editing) inLines-- } }
    }
    InterceptPlatformTextInput({ request, next ->
        // Not for touch mode by itself: a tap on something else starts that too, with the focus still here.
        snapshotFlow { asked }.first { it }
        next.startInputMethod(request)
    }) {
        // Material places a field's icons by its margin for fingers, which the theme turns off.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 48.dp) { field(
            Modifier.focusSpot(enabled).pointerInput(enabled) {
                if (enabled) awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    if (waitForUpOrCancellation(PointerEventPass.Initial) != null) { if (had) ask() else asked = true }
                }
            }.onFocusChanged {
                if (had && !it.hasFocus) asked = false
                // Given to it while touch is in use: by a tap, or the keyboard's Next.
                if (!had && it.hasFocus && input.inputMode == InputMode.Touch) asked = true
                had = it.hasFocus
            }.onPreviewKeyEvent { e ->
                val down = e.type == KeyEventType.KeyDown
                if (lines && typing && (e.key == Key.DirectionDown || e.key == Key.DirectionUp)) return@onPreviewKeyEvent false
                when (e.key) {
                    Key.DirectionDown -> { if (down) focus.moveFocus(FocusDirection.Down); true }
                    Key.DirectionUp -> { if (down) focus.moveFocus(FocusDirection.Up); true }
                    Key.DirectionLeft -> !typing && down && focus.moveFocus(FocusDirection.Left)
                    Key.DirectionRight -> !typing && down && focus.moveFocus(FocusDirection.Right)
                    Key.DirectionCenter, Key.ButtonA -> {
                        if (down) ask()
                        true
                    }
                    // Android makes no Back of it while the keyboard is up.
                    Key.ButtonB -> { if (typing && down) keyboard?.hide(); typing }
                    else -> false
                }
            },
        ) }
    }
}

/** How much of the view one press scrolls. */
private const val STEP = 0.5f

private val PRESS = setOf(Key.DirectionCenter, Key.Enter, Key.NumPadEnter, Key.ButtonA)

/**
 * Whether going [down], or else up, from [focused] in a view this [height] means scrolling before anything
 * in [others] can have the focus: they're all more than a step out of view, or [focused] is itself out of
 * view that way, scrolled past.
 */
internal fun isFar(down: Boolean, height: Float, focused: Rect, others: List<Rect>): Boolean {
    val step = height * STEP
    return if (down) focused.top >= height || others.none { it.top >= focused.bottom - 1f && it.bottom <= height + step }
    else focused.bottom <= 0f || others.none { it.bottom <= focused.top + 1f && it.top >= -step }
}

/** Where what has the focus is in a scrolling view. */
private class FocusedIn {
    var view: LayoutCoordinates? = null
    var focused: LayoutCoordinates? = null

    val height: Float get() = view?.takeIf { it.isAttached }?.size?.height?.toFloat() ?: 0f

    private fun bounds(): Rect? {
        val v = view?.takeIf { it.isAttached } ?: return null
        val f = focused?.takeIf { it.isAttached } ?: return null
        return v.localBoundingBoxOf(f, clipBounds = false)
    }

    fun isAbove(): Boolean = bounds()?.let { it.top < 0f } ?: false

    /** Whether nothing in [all] that's further [down], or else up, than what has the focus shows, or would after a step. */
    fun isFar(down: Boolean, all: Collection<LayoutCoordinates>): Boolean {
        val v = view?.takeIf { it.isAttached } ?: return false
        val b = bounds() ?: return false
        return isFar(down, height, b, all.filter { it.isAttached }.map { v.localBoundingBoxOf(it, clipBounds = false) })
    }

    /** How far to scroll to bring it to the middle when none of it shows, else 0. */
    fun outOfSight(): Float {
        val b = bounds() ?: return 0f
        return if (b.bottom <= 0f || b.top >= height) b.center.y - height / 2 else 0f
    }
}
