package app.rommsync.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.toSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import kotlin.math.roundToInt

/**
 * A [Tag] that opens into a menu of its own colour: one choice of several.
 */
@Composable
fun <T> TagMenu(text: String, color: Color, icon: ImageVector, items: List<Triple<T, String, ImageVector>>, selected: T, onSelect: (T) -> Unit) {
    GrowingMenu(
        width = { 104.dp + 74.sp.toDp() }, corner = 8.dp, line = color.copy(alpha = 0.32f), shape = R.radiusChip,
        // The app's own background, just as it is behind here, under the tag's tint: so the menu is the
        // tag's colour, whatever cover the page glows with, and hides what's on the page.
        surface = { place, window, _ ->
            Box(Modifier.matchParentSize().layout { m, c ->
                val art = m.measure(Constraints.fixed(window.width, window.height))
                layout(c.maxWidth, c.maxHeight) { art.place(c.maxWidth - place.right.roundToInt(), -place.top.roundToInt()) }
            }) { BackdropArt(Backdrop.image) }
            Box(Modifier.matchParentSize().background(color.copy(alpha = 0.12f)))
        },
        button = { Tag(text, color, icon, it.clearAndSetSemantics { contentDescription = "$text, change" }) },
        copy = { TagContent(text, color, icon) },
    ) { first, pick ->
        items.forEach { (value, label, itemIcon) ->
            val on = value == selected
            DropdownMenuItem(
                { Text(label) }, { pick { onSelect(value) } },
                Modifier.then(if (on) Modifier.focusRequester(first) else Modifier).focusRing(R.radiusMd, gap = (-4).dp).semantics { this.selected = on },
                leadingIcon = { Icon(itemIcon, null, tint = if (on) color else Tone.muted) },
                trailingIcon = if (on) ({ Icon(Icons.Outlined.Check, null, tint = color) }) else null,
            )
        }
    }
}

/** The user's [Avatar], which opens into a menu of its own purple, headed [title]. */
@Composable
fun AvatarMenu(name: String?, title: String, items: List<Triple<String, ImageVector, () -> Unit>>, modifier: Modifier = Modifier) {
    GrowingMenu(
        width = { 72.dp + 152.sp.toDp() }, corner = 18.dp, line = Color.Transparent, shape = CircleShape, modifier = modifier,
        surface = { place, _, grown ->
            Box(Modifier.matchParentSize().drawBehind {
                // One gradient over it all. It starts as the avatar's own, corner to corner, and is drawn out
                // and round as the menu grows: light at the avatar, darker down and to the left, under the text.
                val p = grown().coerceIn(0f, 1f)
                val side = place.height
                val left = size.width - place.width
                val from = lerp(Offset(left, 0f), Offset(left + side / 2, 0f), p)
                val to = lerp(Offset(left + side, side), Offset(left - side * 1.7f, side * 2.8f), p)
                drawRect(Brush.linearGradient(listOf(R.brandSolid, R.brandDark), from, to))
            })
        },
        button = { Avatar(name, it.clearAndSetSemantics { contentDescription = "Account menu" }) },
        copy = { AvatarInitial(name) },
    ) { first, pick ->
        Text(title, color = Color.White, style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        val colors = MenuDefaults.itemColors(textColor = Color.White, leadingIconColor = Color.White)
        items.forEachIndexed { i, (label, icon, act) ->
            DropdownMenuItem(
                { Text(label) }, { pick(act) }, (if (i == 0) Modifier.focusRequester(first) else Modifier).focusRing(R.radiusMd, gap = (-4).dp, color = Color.White),
                leadingIcon = { Icon(icon, null) }, colors = colors,
            )
        }
    }
}

/**
 * A button that opens into a menu: it stays where it is and a panel flows out of its lower edge, the
 * two in one outline, their right sides in line. Closing draws the panel back in. [surface] fills the
 * outline, given the button's place in the app's window, that window's size and how far it has grown; it's to look like the
 * button where the button is, and [copy] is what's on it. [items] gets what to focus first, and how to
 * close and do something.
 */
@Composable
private fun GrowingMenu(
    width: Density.() -> Dp, corner: Dp, line: Color, shape: Shape,
    surface: @Composable BoxScope.(place: Rect, window: IntSize, grown: () -> Float) -> Unit,
    button: @Composable (Modifier) -> Unit, copy: @Composable () -> Unit, modifier: Modifier = Modifier,
    items: @Composable (first: FocusRequester, pick: (() -> Unit) -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    /** Until the panel is drawn back in, too. */
    var showing by remember { mutableStateOf(false) }
    val grown = remember { Animatable(0f) }
    var place by remember { mutableStateOf(Rect.Zero) }
    var window by remember { mutableStateOf(IntSize.Zero) }
    LaunchedEffect(open) {
        if (open) {
            showing = true
            // The menu is a window of its own, which takes a moment to come up: it grows once it has.
            repeat(3) { withFrameNanos { } }
            grown.animateTo(1f, spring(dampingRatio = 0.72f, stiffness = 420f))
        } else { grown.animateTo(0f, tween(180, easing = FastOutSlowInEasing)); showing = false }
    }
    Box {
        // The menu's own copy covers it. Once that's surely there it goes, with its focus ring.
        button(Modifier.touchTarget().then(modifier).graphicsLayer { alpha = if (showing && grown.value > 0.5f) 0f else 1f }
            .onGloballyPositioned { place = Rect(it.positionInRoot(), it.size.toSize()); window = it.findRootCoordinates().size }
            // No highlight when pressed or focused, which the menu's copy would lose: the ring and the menu itself show it.
            .focusRing(shape).clip(shape).clickable(remember { MutableInteractionSource() }, null, role = Role.Button) { open = true })
        if (showing) Popup(remember(place.size) { OverButton(place.size) }, { open = false }, PopupProperties(focusable = true)) {
            val density = LocalDensity.current
            val first = remember { FocusRequester() }
            val input = LocalInputModeManager.current
            var focused by remember { mutableStateOf(false) }
            // The window may not have the focus to give at first, so ask until it has.
            LaunchedEffect(Unit) { if (input.inputMode != InputMode.Touch) { var tries = 0; while (!focused && tries++ < 10) { withFrameNanos { }; if (!focused) runCatching { first.requestFocus() } } } }
            val outline = remember { Path() }
            // The room at the bottom is for the spring to overshoot into.
            Box(Modifier.onFocusChanged { focused = it.hasFocus }.width(with(density) { width() }).drawWithContent {
                val drop = (size.height - 12.dp.toPx() - place.height) * grown.value
                outline.outline(size, place.size, grown.value, drop, corner.toPx(), 8.dp.toPx(), 18.dp.toPx())
                clipPath(outline) {
                    this@drawWithContent.drawContent()
                    // Its outer half is cut off, which leaves a line just inside the edge, as the button's border is.
                    drawPath(outline, line, style = Stroke(2.dp.toPx()))
                }
            }) {
                surface(place, window) { grown.value }
                Column {
                    // For a tap on the button, or beside it, where the page shows but this window is over it. The D-pad
                    // closes with B, and would show nothing for being here.
                    val close = Modifier.focusProperties { canFocus = false }.clickable(remember { MutableInteractionSource() }, null) { open = false }
                    Box(Modifier.fillMaxWidth().then(close), contentAlignment = Alignment.TopEnd) {
                        Box(Modifier.size(with(density) { place.width.toDp() }, with(density) { place.height.toDp() }), contentAlignment = Alignment.Center) { copy() }
                    }
                    Column(Modifier.graphicsLayer { alpha = ((grown.value - 0.25f) / 0.75f).coerceIn(0f, 1f) }.padding(top = 6.dp, bottom = 6.dp)) {
                        items(first) { act -> if (open) { open = false; act() } }
                    }
                    Box(Modifier.fillMaxWidth().height(12.dp).then(close))
                }
            }
        }
    }
}

/** Over the [button] that opened it, the right and upper edges in line. That's in the middle of its [touchTarget], which is what it's anchored to. */
private class OverButton(private val button: Size) : PopupPositionProvider {
    override fun calculatePosition(anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize): IntOffset {
        val w = button.width.roundToInt()
        val h = button.height.roundToInt()
        return IntOffset(anchorBounds.left + (anchorBounds.width - w) / 2 + w - popupContentSize.width, anchorBounds.top + (anchorBounds.height - h) / 2)
    }
}

/**
 * The [tab] at the top right, its corners [small], with a panel [drop] tall under it, [p] of the way to
 * full width and its corners then [big]. The panel meets the tab in a [curve] the other way, as if poured from it.
 */
private fun Path.outline(all: Size, tab: Size, p: Float, drop: Float, small: Float, curve: Float, big: Float) {
    reset()
    val right = all.width
    val top = 0f
    val tabLeft = all.width - tab.width
    // Down first, then out: with room under the tab for its round lower corners, they never turn square.
    val left = lerp(tabLeft, 0f, ((p - 0.1f) / 0.9f).coerceIn(0f, 1f))
    val join = tab.height
    val bottom = join + drop.coerceAtLeast(0f)
    val out = tabLeft - left
    // The curves share what width and height there is while it's still small.
    val bend = minOf(curve, out / 2, join - top - small).coerceAtLeast(0f)
    val shoulder = minOf(big, out - bend, drop / 2).coerceAtLeast(0f)
    val foot = lerp(small, big, p.coerceIn(0f, 1f)).coerceAtMost(((bottom - top) / 2).coerceAtLeast(0f))
    fun corner(x: Float, y: Float, r: Float, start: Float, sweep: Float) = arcTo(Rect(x - r, y - r, x + r, y + r), start, sweep, false)
    moveTo(tabLeft + small, top)
    lineTo(right - small, top)
    corner(right - small, top + small, small, -90f, 90f)
    lineTo(right, bottom - foot)
    corner(right - foot, bottom - foot, foot, 0f, 90f)
    val low = foot.coerceAtMost((drop - shoulder).coerceAtLeast(if (out < 1f) foot else 0f))
    lineTo(left + low, bottom)
    corner(left + low, bottom - low, low, 90f, 90f)
    if (out >= 1f) {
        lineTo(left, join + shoulder)
        corner(left + shoulder, join + shoulder, shoulder, 180f, 90f)
        lineTo(tabLeft - bend, join)
        corner(tabLeft - bend, join - bend, bend, 90f, -90f)
    }
    lineTo(tabLeft, top + small)
    corner(tabLeft + small, top + small, small, 180f, 90f)
    close()
}
