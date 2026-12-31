package app.rommsync.ui

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp

/** A [SizedBox]'s content, which can go by how much room there is. */
class SizedScope(box: BoxScope, val maxWidth: Dp, val maxHeight: Dp) : BoxScope by box

/**
 * Compose's BoxWithConstraints, for an activity that stays through a change of the display's density. That
 * one's sizes in dp are left at the old density when the size in pixels stays the same.
 */
@Composable
fun SizedBox(modifier: Modifier = Modifier, content: @Composable SizedScope.() -> Unit) = BoxWithConstraints(modifier) {
    val density = LocalDensity.current
    fun dp(px: Int, bounded: Boolean) = if (bounded) with(density) { px.toDp() } else Dp.Infinity
    SizedScope(this, dp(constraints.maxWidth, constraints.hasBoundedWidth), dp(constraints.maxHeight, constraints.hasBoundedHeight)).content()
}
