package app.rommsync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.rommsync.data.GameItem

/** What the Saves widget is about, the most pressing first. None has the color of another of Home's widgets. */
enum class SavesMood(val icon: ImageVector, private val of: Palette.() -> Color) {
    SETTLE(Icons.Outlined.WarningAmber, { warning }),
    SYNCING(Icons.Outlined.CloudSync, { info }),
    FAILED(Icons.Outlined.ErrorOutline, { danger }),
    START(Icons.Outlined.PlayArrow, { info }),
    IN_STEP(Icons.Outlined.CheckCircle, { success }),
    NEVER(Icons.Outlined.Save, { info });

    val color: Color get() = R.palette.of()
}

/** The Saves widget's words: [count] is set large before [title], [action] is what to do or how much there is, on a chip. */
data class SavesGlance(val mood: SavesMood, val count: Int?, val title: String, val detail: String?, val action: String?)

/** What there is to say of the saves. [settle] and [start] are the names of the games to settle and to start once, one per save; [failed] is how many saves the last sync couldn't do and [moved] what it did; [kept] is how many games are kept in step. */
fun savesGlance(settle: List<String>, start: List<String>, syncing: Boolean, at: Long, failed: Int, moved: List<String>, kept: Int): SavesGlance {
    fun names(l: List<String>) = l.distinct().let { if (it.size > 1) "${it[0]} +${it.size - 1}" else it.firstOrNull() }
    return when {
        syncing -> SavesGlance(SavesMood.SYNCING, null, "Syncing now", null, null)
        settle.isNotEmpty() -> SavesGlance(SavesMood.SETTLE, settle.size, "to settle", names(settle), "Choose what to keep")
        // Before whether there ever was one: a first sync of which nothing worked doesn't count as one.
        failed > 0 -> SavesGlance(SavesMood.FAILED, failed, "didn't sync", null, "See why")
        start.isNotEmpty() -> SavesGlance(SavesMood.START, start.size, "to start once", names(start), "Then sync again")
        at == 0L -> SavesGlance(SavesMood.NEVER, null, "Not synced yet", null, "Set it up")
        else -> SavesGlance(
            SavesMood.IN_STEP, null, "Up to date", "Synced ${agoText(at)}" + if (moved.isEmpty()) "" else moved.joinToString(", ", ": "),
            if (kept > 0) "$kept ${if (kept == 1) "game" else "games"}" else null,
        )
    }
}

/** How the saves stand, before the covers of the [games] it's about. */
@Composable
internal fun SavesWidget(glance: SavesGlance, games: List<GameItem>, open: () -> Unit, modifier: Modifier) {
    val color = glance.mood.color
    // Keeps words readable where a cover reaches under them.
    val shade = Shadow(R.bg, blurRadius = 14f)
    // Only what needs the user stands out from the other widgets.
    val asks = glance.mood == SavesMood.SETTLE || glance.mood == SavesMood.FAILED
    Box(
        modifier.pressable(R.radiusCard, onClick = open).fillMaxWidth().clip(R.radiusCard).background(R.glass)
            // Over the glass, not in its place, or it looks darker than the others.
            .background(if (asks) color.copy(alpha = 0.09f) else Color.Transparent)
            .then(if (asks) Modifier.glow(color, 0.7f) else Modifier.glow(color))
            .border(if (asks) 2.5.dp else 1.dp, if (asks) color.copy(alpha = 0.45f) else R.border, R.radiusCard),
    ) {
        if (games.isNotEmpty()) CoverFan(games.take(3), Modifier.matchParentSize())
        Column(Modifier.fillMaxSize().padding(16.dp)) {
            Eyebrow("Saves", icon = Icons.Outlined.Save)
            Spacer(Modifier.height(10.dp))
            Row {
                if (glance.count != null) Text("${glance.count}", style = MaterialTheme.typography.headlineMedium.copy(shadow = shade), color = color, maxLines = 1, modifier = Modifier.alignByBaseline())
                else Icon(glance.mood.icon, null, tint = color, modifier = Modifier.size(22.dp).align(Alignment.CenterVertically))
                Spacer(Modifier.width(7.dp))
                Text(
                    glance.title, style = MaterialTheme.typography.titleMedium.copy(shadow = shade), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = if (glance.count != null) Modifier.alignByBaseline() else Modifier.align(Alignment.CenterVertically),
                )
            }
            glance.detail?.let {
                Spacer(Modifier.height(2.dp))
                Text(it, style = MaterialTheme.typography.bodySmall.copy(shadow = shade), color = Tone.muted, maxLines = if (glance.count == null) 2 else 1, overflow = TextOverflow.Ellipsis)
            }
            if (glance.mood == SavesMood.SYNCING) { Spacer(Modifier.height(14.dp)); Progress(null) }
            glance.action?.let {
                Spacer(Modifier.height(8.dp))
                Spacer(Modifier.weight(1f))
                Box(Modifier.clip(R.radiusChip).background(R.bg.copy(alpha = 0.72f))) { Tag(it, color, if (glance.mood == SavesMood.SETTLE) Icons.Outlined.TouchApp else null) }
            }
        }
    }
}

/** Covers fanned out at the end of a widget, fading toward its text. Only for looks: the text says which games. */
@Composable
private fun CoverFan(games: List<GameItem>, modifier: Modifier) {
    Box(
        modifier.clearAndSetSemantics { }.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen; alpha = 0.9f }.drawWithContent {
            drawContent()
            drawRect(Brush.horizontalGradient(0.4f to Color.Transparent, 0.85f to Color.Black), blendMode = BlendMode.DstIn)
        },
        contentAlignment = Alignment.CenterEnd,
    ) {
        // At their own size however wide: what doesn't fit runs out under the text, where they've faded.
        Row(Modifier.wrapContentWidth(Alignment.End, unbounded = true).padding(end = 12.dp), horizontalArrangement = Arrangement.spacedBy((-48).dp), verticalAlignment = Alignment.CenterVertically) {
            // The first game's on top, at the end.
            games.asReversed().forEachIndexed { i, g ->
                val turn = 6f - (games.lastIndex - i) * 8f
                // By game, so one that stays keeps its picture as others come and go.
                key(g.key) { Cover(g.cover, "", Modifier.graphicsLayer { rotationZ = turn; shadowElevation = 8.dp.toPx(); shape = R.radiusArt }.height(104.dp).aspectRatio(CoverShapes.of(g.platformKey)), platformKey = g.platformKey) }
            }
        }
    }
}
