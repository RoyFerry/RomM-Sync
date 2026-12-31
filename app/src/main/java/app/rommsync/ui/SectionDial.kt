package app.rommsync.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.CollectionInfo
import androidx.compose.ui.semantics.CollectionItemInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.collectionInfo
import androidx.compose.ui.semantics.collectionItemInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

/** One of a [SectionDial]'s. */
internal interface Section {
    val label: String
    /** What it's called where there isn't room for [label]. */
    val short: String
}

/**
 * The parts of a page, however many: the open one in the middle and its neighbours at its sides, always in the
 * same three places, with a dot for each. To the D-pad it's one thing, which Left and Right turn. At the first,
 * Left goes on to what's beside it.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun <T : Section> SectionDial(sections: List<T>, open: T, focus: FocusRequester, onTurn: (T) -> Unit) {
    val index = sections.indexOf(open).coerceAtLeast(0)
    val pos by animateFloatAsState(index.toFloat(), MaterialTheme.motionScheme.defaultSpatialSpec(), label = "dial")
    val turn by rememberUpdatedState { by: Int -> sections.getOrNull(index + by)?.let(onTurn); Unit }
    val outer = RoundedCornerShape(24.dp)
    val inner = RoundedCornerShape(20.dp)
    val on = MaterialTheme.colorScheme.onSecondaryContainer
    val off = MaterialTheme.colorScheme.onSurfaceVariant
    val style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    // Grows with the system's font size, as the labels do.
    val height = with(density) { 36.dp + 20.sp.toDp() }
    val touch = LocalInputModeManager.current.inputMode == InputMode.Touch
    Row(
        Modifier.widthIn(max = 600.dp).fillMaxWidth().height(height).focusRequester(focus).focusRing(outer).clip(outer).background(R.glass).border(1.dp, R.borderStrong, outer)
            .onPreviewKeyEvent { e ->
                val by = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> return@onPreviewKeyEvent false }
                val first = by < 0 && index == 0
                // Held down, it stops at the first; pressed again, it leaves.
                if (first && e.nativeKeyEvent.repeatCount == 0) return@onPreviewKeyEvent false
                if (e.type == KeyEventType.KeyDown) turn(by)
                true
            }
            .semantics { collectionInfo = CollectionInfo(1, sections.size) }
            .focusable()
            .pointerInput(Unit) {
                var by = 0f
                detectHorizontalDragGestures(onDragStart = { by = 0f }, onDragEnd = { if (abs(by) > 32.dp.toPx()) turn(if (by < 0) 1 else -1) }) { change, x -> change.consume(); by += x }
            }.padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        End(-1, touch, index > 0) { turn(-1) }
        SizedBox(Modifier.weight(1f).fillMaxHeight().clipToBounds()) {
            val slot = maxWidth / 3
            Box(Modifier.align(Alignment.Center).size(slot, maxHeight).clip(inner).background(MaterialTheme.colorScheme.secondaryContainer))
            sections.forEachIndexed { i, s ->
                val fits = remember(s, slot, density, style) { with(density) { measurer.measure(s.label, style, maxLines = 1).size.width <= (slot - 8.dp).roundToPx() } }
                val beside = abs(i - index) == 1
                Box(
                    Modifier.align(Alignment.Center).offset { IntOffset(((i - pos) * slot.toPx()).roundToInt(), 0) }.size(slot, maxHeight)
                        // Not a stop of its own for the D-pad.
                        .focusProperties { canFocus = false }
                        .then(if (beside) Modifier.clip(inner).clickable(role = Role.Tab) { onTurn(s) } else Modifier)
                        .then(
                            if (beside || i == index) Modifier.semantics(mergeDescendants = true) {
                                contentDescription = s.label
                                role = Role.Tab
                                selected = i == index
                                collectionItemInfo = CollectionItemInfo(0, 1, i, 1)
                            } else Modifier.clearAndSetSemantics { },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        if (fits) s.label else s.short,
                        // Over the dots in the middle, and level with the rest at the sides.
                        Modifier.graphicsLayer { translationY = -DOTS.toPx() * (1f - abs(i - pos)).coerceIn(0f, 1f) }.clearAndSetSemantics { },
                        color = if (i == index) on else off, style = style, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).size(slot, 5.dp).drawBehind {
                val dot = size.height
                val long = dot * 2.4f
                val gap = dot * 0.9f
                // The spring overshoots a little: kept to the dots there are.
                val at = pos.coerceIn(0f, sections.lastIndex.toFloat())
                var x = (size.width - (dot + gap) * sections.lastIndex - long) / 2
                sections.indices.forEach { i ->
                    val near = (1f - abs(i - at)).coerceIn(0f, 1f)
                    val w = dot + (long - dot) * near
                    drawRoundRect(on, Offset(x, 0f), Size(w, dot), CornerRadius(dot / 2), alpha = 0.35f + 0.65f * near)
                    x += w + gap
                }
            })
        }
        End(1, touch, index < sections.lastIndex) { turn(1) }
    }
}

/** Which button turns the dial that way, or an arrow while touch is in use. */
@Composable
private fun End(by: Int, touch: Boolean, more: Boolean, onClick: () -> Unit) {
    Box(
        // The names beside it say the same to a screen reader.
        Modifier.width(36.dp).fillMaxHeight().alpha(if (more) 1f else 0.35f).focusProperties { canFocus = false }.clip(RoundedCornerShape(20.dp)).clickable(enabled = more, onClick = onClick).clearAndSetSemantics { },
        contentAlignment = Alignment.Center,
    ) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        if (touch) Icon(if (by < 0) Icons.AutoMirrored.Outlined.KeyboardArrowLeft else Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, tint = color)
        else TriggerCap(by)
    }
}

/** The name of the button that goes that way, as it's marked on a controller. */
@Composable
internal fun TriggerCap(by: Int, modifier: Modifier = Modifier) {
    Text(
        if (by < 0) "L2" else "R2", modifier.border(1.dp, R.borderStrong, RoundedCornerShape(6.dp)).padding(horizontal = 5.dp, vertical = 2.dp),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false,
    )
}

/** How far the open one's name is above the middle. */
private val DOTS = 6.dp
