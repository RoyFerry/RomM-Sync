package app.rommsync.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.math.abs

/**
 * Shows that a button's work has begun: the button condenses to a ball, which jumps to the top bar and
 * turns into the busy indicator there. [SendOffOverlay] draws it, over everything else.
 */
class SendOff {
    class Flight(val from: Rect, val text: String, val icon: ImageVector, val color: Color, val wasBusy: Boolean)

    /** The one under way. */
    var flight by mutableStateOf<Flight?>(null)
        internal set
    /** Whether the ball has left the button's place. */
    var away by mutableStateOf(true)
        internal set
    /** Where the busy indicator is, in the root. */
    internal var target: Offset? = null
    /** The busy indicator's size: it grows out of the ball as that lands. */
    internal val indicator = Animatable(1f)
    /** Not there until the ball lands, unless it already was. */
    internal val indicatorScale: Float get() = if (flight?.wasBusy == false) 0f else indicator.value

    /** Sends the button at [from] off. [busy] is whether the indicator already showed. */
    fun send(from: Rect, text: String, icon: ImageVector, color: Color, busy: Boolean) {
        away = false
        flight = Flight(from, text, icon, color, busy)
    }
}

val LocalSendOff = staticCompositionLocalOf { SendOff() }

/** Keeps where this is for [SendOff], as of its last layout. */
fun Modifier.sendOffTarget(s: SendOff): Modifier = onGloballyPositioned { s.target = it.boundsUnclipped().center }

/** Where this is in the root, also what's scrolled out of sight. */
fun LayoutCoordinates.boundsUnclipped(): Rect = Rect(positionInRoot(), size.toSize())

/** Off at once, and still fast when it hits. */
private val Leap = CubicBezierEasing(0.25f, 0.1f, 0.7f, 0.8f)

/** How far behind the ball its tail is, at most, as a share of the flight's time. */
private const val TAIL = 0.24f

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SendOffOverlay(s: SendOff) {
    val f = s.flight ?: return
    val condense = remember(f) { Animatable(0f) }
    /** The flight's time: the ball lands at 1, and its tail catches up by 1 + [TAIL]. */
    val time = remember(f) { Animatable(0f) }
    /** How far the ball, stuck where it landed, stretches on the way it was going, in its own widths. */
    val stretch = remember(f) { Animatable(0f) }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val icon = rememberVectorPainter(f.icon)
    val style = MaterialTheme.typography.labelLarge.copy(color = Color.White)
    val measurer = rememberTextMeasurer()
    val label = remember(f, style) { measurer.measure(f.text, style, maxLines = 1) }
    val landed = R.brand
    LaunchedEffect(f) {
        try {
            if (!f.wasBusy) s.indicator.snapTo(0f)
            condense.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
            s.away = true
            if (s.target != null) {
                time.animateTo(1f, tween(FLIGHT, easing = LinearEasing))
                coroutineScope {
                    launch { time.animateTo(1f + TAIL, tween((FLIGHT * TAIL).toInt(), easing = LinearEasing)) }
                    stretch.animateTo(0f, spring(0.32f, 420f, visibilityThreshold = 0.02f), initialVelocity = 26f)
                }
            }
            // The indicator takes over from the ball, at about its size.
            s.indicator.snapTo(if (f.wasBusy) 1.25f else 0.9f)
        } finally {
            // Also when another is sent meanwhile: that one's own state isn't touched.
            if (s.flight === f) { s.away = true; s.flight = null }
        }
    }
    Canvas(Modifier.fillMaxSize().onGloballyPositioned { origin = it.positionInRoot() }) {
        val c = condense.value
        val from = f.from.translate(-origin.x, -origin.y)
        if (c < 1f) {
            val w = lerp(from.width, from.height, c)
            drawRoundRect(f.color, from.center - Offset(w / 2, from.height / 2), Size(w, from.height), CornerRadius(from.height / 2))
            // The words and icon go first, leaving a plain ball.
            val alpha = (1f - c * 3f).coerceIn(0f, 1f)
            if (alpha > 0f) {
                val iconSize = ButtonDefaults.IconSize.toPx()
                val gap = ButtonDefaults.IconSpacing.toPx()
                val left = from.center.x - (iconSize + gap + label.size.width) / 2
                drawText(label, topLeft = Offset(left + iconSize + gap, from.center.y - label.size.height / 2f), alpha = alpha)
                translate(left, from.center.y - iconSize / 2) {
                    with(icon) { draw(Size(iconSize, iconSize), alpha = alpha, colorFilter = ColorFilter.tint(Color.White)) }
                }
            }
            return@Canvas
        }
        val to = (s.target ?: f.from.center) - origin
        // An arc that rises steeply, then comes in from the side.
        val bend = Offset(lerp(from.center.x, to.x, 0.35f), lerp(from.center.y, to.y, 0.8f))
        fun at(u: Float): Offset {
            val t = Leap.transform(u.coerceIn(0f, 1f))
            return lerp(lerp(from.center, bend, t), lerp(bend, to, t), t)
        }
        val now = time.value
        val radius = lerp(from.height, BALL.toPx(), now.coerceAtMost(1f)) / 2
        val color = lerp(f.color, landed, now.coerceAtMost(1f))
        // The tail: ever smaller circles where the ball just was, close enough together to look like one shape.
        // At full speed that would be a streak: it's kept to a few of the ball's widths, so it still looks like the ball.
        val share = (radius * 2 * TAIL_WIDTHS / (at(now) - at(now - TAIL)).getDistance().coerceAtLeast(1f)).coerceAtMost(1f)
        val tail = (0..TAIL_STEPS).map { at(now - TAIL * share * it / TAIL_STEPS) }
        val length = (tail.first() - tail.last()).getDistance()
        // Stretched, it's thinner.
        val thin = 1f / (1f + 0.08f * length / (radius * 2))
        fun blob(from: Offset, to: Offset, r0: Float, r1: Float) {
            val steps = ((to - from).getDistance() / 1.5f).toInt().coerceIn(1, 200)
            for (i in 0..steps) { val k = i / steps.toFloat(); drawCircle(color, lerp(r0, r1, k), lerp(from, to, k)) }
        }
        for (i in 0 until TAIL_STEPS) {
            fun r(n: Int) = radius * thin * lerp(1f, 0.3f, n / TAIL_STEPS.toFloat())
            blob(tail[i], tail[i + 1], r(i), r(i + 1))
        }
        val push = stretch.value
        if (push != 0f) {
            val way = (to - bend).let { it / it.getDistance().coerceAtLeast(1f) }
            blob(to, to + way * (push * radius * 2), radius * (1f - 0.15f * abs(push).coerceAtMost(1f)), radius * (1f - 0.55f * abs(push).coerceAtMost(1f)))
        }
    }
}

private const val FLIGHT = 460
/** The ball as it lands: about as big as the busy indicator looks, whose shapes are 21 to 24dp. */
private val BALL = 22.dp
private const val TAIL_STEPS = 12
private const val TAIL_WIDTHS = 2.4f

/** Settles the busy indicator at its own size, out of the ball or after its kick. */
@Composable
fun SendOffLanding(s: SendOff) {
    LaunchedEffect(s.flight) {
        if (s.flight == null && s.indicator.value != 1f) s.indicator.animateTo(1f, spring(Spring.DampingRatioMediumBouncy, Spring.StiffnessMediumLow))
    }
}
