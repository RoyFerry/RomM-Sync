@file:OptIn(ExperimentalSharedTransitionApi::class)

package app.rommsync.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideIn
import androidx.compose.animation.slideOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import app.rommsync.data.Where

/** What a cover needs to fly from the page being left to the one being opened. */
class CoverFlight(val shared: SharedTransitionScope, val page: AnimatedVisibilityScope, val tab: Tab)

/** Null where there are no pages to fly between. */
val LocalCoverFlight = compositionLocalOf<CoverFlight?> { null }

// Over once it's within a pixel: the card's badge is under it until then.
private val Flight = BoundsTransform { _, _ -> spring(dampingRatio = 0.82f, stiffness = 380f, visibilityThreshold = Rect(1f, 1f, 1f, 1f)) }

/**
 * Joins a cover in the list called [place] with the same game's on its page: it grows into the page
 * and shrinks back. By place, as Home can have one game in several rows,
 * and within a tab: the same page can be open in two.
 */
fun Modifier.flyingCover(place: String?, key: String): Modifier = composed {
    val flight = LocalCoverFlight.current
    if (flight == null || place == null) this
    else with(flight.shared) {
        sharedElement(rememberSharedContentState("${flight.tab}/$place/$key"), flight.page, boundsTransform = Flight)
    }
}

/**
 * One page giving way to another: they move the way the user went, [ahead] or back, along the
 * bar the tabs are in or, [sideways], into a page and out of it. Short, and the new page takes input at once.
 */
fun pageChange(ahead: Boolean, sideways: Boolean, distance: Int): ContentTransform {
    val by = if (ahead) distance else -distance
    fun offset(n: Int) = if (sideways) IntOffset(n, 0) else IntOffset(0, n)
    return (fadeIn(tween(200, delayMillis = 30)) + slideIn(spring(dampingRatio = 0.9f, stiffness = 500f)) { offset(by) })
        .togetherWith(fadeOut(tween(120)) + slideOut(tween(160)) { offset(-by / 2) })
}

/** Pops as a game lands: it was only in one place, and is now on RomM and here. Goes before what draws the badge. */
fun Modifier.landingPop(where: Where): Modifier = composed {
    val scale = remember { Animatable(1f) }
    val last = remember { object { var where = where } }
    LaunchedEffect(where) {
        val landed = last.where != where && where == Where.BOTH
        last.where = where
        if (landed) {
            scale.snapTo(0.4f)
            scale.animateTo(1f, spring(dampingRatio = 0.35f, stiffness = 420f))
        } else scale.snapTo(1f)
    }
    graphicsLayer { scaleX = scale.value; scaleY = scale.value }
}

/** Fades out what's scrolled off to the left. Goes before the modifier that scrolls. */
fun Modifier.fadeLeft(state: ScrollableState): Modifier = composed {
    val strength by animateFloatAsState(if (state.canScrollBackward) 1f else 0f, tween(150), label = "fadeLeft")
    graphicsLayer { compositingStrategy = if (strength > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto }.drawWithContent {
        drawContent()
        if (strength > 0f) {
            val w = 24.dp.toPx()
            drawRect(Brush.horizontalGradient(listOf(Color.Black.copy(alpha = 1f - strength), Color.Black), endX = w), size = Size(w, size.height), blendMode = BlendMode.DstIn)
        }
    }
}

/** Fades out what's scrolled off at either end of a dialog's text, which would else look as if it were all there. Goes before the modifier that scrolls. */
fun Modifier.fadeEnds(state: ScrollableState): Modifier = composed {
    val more by animateFloatAsState(if (state.canScrollForward) 1f else 0f, tween(150), label = "fadeEnd")
    fadeTop(state).graphicsLayer { compositingStrategy = if (more > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto }.drawWithContent {
        drawContent()
        if (more > 0f) {
            val h = 28.dp.toPx()
            drawRect(
                Brush.verticalGradient(listOf(Color.Black, Color.Black.copy(alpha = 1f - more)), startY = size.height - h, endY = size.height),
                topLeft = Offset(0f, size.height - h), size = Size(size.width, h), blendMode = BlendMode.DstIn,
            )
        }
    }
}

/** Fades out what's scrolled off under the top bar, rather than cutting it. Goes before the modifier that scrolls. */
fun Modifier.fadeTop(state: ScrollableState): Modifier = composed {
    val strength by animateFloatAsState(if (state.canScrollBackward) 1f else 0f, tween(150), label = "fadeTop")
    // On a layer of its own only while it fades something.
    graphicsLayer { compositingStrategy = if (strength > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto }.drawWithContent {
        drawContent()
        if (strength > 0f) {
            val h = 20.dp.toPx()
            drawRect(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 1f - strength), Color.Black), endY = h), size = Size(size.width, h), blendMode = BlendMode.DstIn)
        }
    }
}
