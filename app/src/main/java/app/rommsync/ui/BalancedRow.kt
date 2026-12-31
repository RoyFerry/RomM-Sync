package app.rommsync.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp

/**
 * Chips side by side, going on to as few lines as hold them. Where FlowRow fills each line before the
 * next, which can leave one chip alone under a full line, this keeps the lines about as wide as each other.
 */
@Composable
fun BalancedRow(modifier: Modifier = Modifier, gap: Dp = 8.dp, lineGap: Dp = 6.dp, align: Alignment.Horizontal = Alignment.Start, content: @Composable () -> Unit) {
    Layout(content, modifier) { measurables, constraints ->
        val placeables = measurables.map { it.measure(Constraints(maxWidth = constraints.maxWidth)) }
        val between = gap.roundToPx()
        val max = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        var next = 0
        val lines = balancedLines(placeables.map { it.width }, between, max).map { n -> placeables.subList(next, next + n).also { next += n } }
        fun wide(line: List<Placeable>) = line.sumOf { it.width } + between * (line.size - 1)
        val width = constraints.constrainWidth(lines.maxOfOrNull(::wide) ?: 0)
        val heights = lines.map { line -> line.maxOf { it.height } }
        val height = constraints.constrainHeight(heights.sum() + lineGap.roundToPx() * (lines.size - 1).coerceAtLeast(0))
        layout(width, height) {
            var y = 0
            lines.forEachIndexed { i, line ->
                var x = align.align(wide(line), width, LayoutDirection.Ltr) // placeRelative does the mirroring
                line.forEach { p -> p.placeRelative(x, y); x += p.width + between }
                y += heights[i] + lineGap.roundToPx()
            }
        }
    }
}

/**
 * How many of the things as wide as [widths], [gap] apart and in order, go on each line of at most [max]:
 * no more lines than needed, the widest of them as narrow as can be.
 */
fun balancedLines(widths: List<Int>, gap: Int, max: Int): List<Int> {
    fun fill(room: Int): List<Int> {
        val lines = ArrayList<Int>()
        var used = 0L
        for (w in widths) {
            if (lines.isNotEmpty() && used + gap + w <= room) { lines[lines.lastIndex]++; used += gap + w } else { lines += 1; used = w.toLong() }
        }
        return lines
    }
    val full = fill(max)
    if (full.size <= 1) return full
    // More room never takes more lines, so the least that takes no more than needed can be closed in on.
    var low = 0
    var high = max
    while (low < high) {
        val mid = low + (high - low) / 2
        if (fill(mid).size <= full.size) high = mid else low = mid + 1
    }
    return fill(low)
}
