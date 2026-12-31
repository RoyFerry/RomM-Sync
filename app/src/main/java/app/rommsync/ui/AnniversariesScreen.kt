package app.rommsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.Anniversary
import app.rommsync.data.App
import app.rommsync.data.anniversaries
import app.rommsync.data.yearsAgo
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/** A day without its year, as the device's language has it. */
private fun dayText(day: LocalDate): String = day.format(DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), "MMMMd")))

/** The oldest of today's anniversaries, and how many more there are. */
@Composable
internal fun AnniversaryWidget(all: List<Anniversary>, open: () -> Unit, modifier: Modifier) {
    // One with a cover, if there is any.
    val (game, years) = all.firstOrNull { it.game.cover != null } ?: all.first()
    Panel(modifier.pressable(R.radiusCard, onClick = open), padding = 16, glow = R.warning) {
        Eyebrow("On this day", icon = Icons.Outlined.Cake)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Cover(game.cover, game.title, Modifier.flyingCover("anniversaries", game.key).height(88.dp).aspectRatio(CoverShapes.of(game.platformKey)), platformKey = game.platformKey)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(game.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                Text(yearsAgo(years), style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1)
                if (all.size > 1) { Spacer(Modifier.height(6.dp)); Tag("+${all.size - 1} more", R.warning) }
            }
        }
    }
}

/** Every game of RomM's that was first released on this day of an earlier year. */
@Composable
fun AnniversariesScreen(nav: Nav, compact: Boolean) {
    val library by App.library.collectAsStateWithLifecycle()
    val day = LocalDate.ofEpochDay(today())
    val all = remember(library, day) { library.anniversaries(day) }
    LaunchedEffect(all) { Backdrop.path = all.firstOrNull { it.game.cover != null }?.game?.cover }
    if (all.isEmpty()) {
        EmptyPage(Icons.Outlined.Cake, "No anniversaries today", "None of your games came out on ${dayText(day)}.")
        return
    }
    val pad = pagePad(compact)
    val grid = rememberLazyGridState()
    ToTopOnLeavingUp { grid.animateScrollToItem(0) }
    LazyVerticalGrid(
        GridCells.Adaptive(132.dp), modifier = Modifier.fadeTop(grid), state = grid,
        contentPadding = PaddingValues(pad, 12.dp, pad, 24.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) { Muted("${all.size} ${if (all.size == 1) "game" else "games"} released on ${dayText(day)}") }
        itemsIndexed(all, key = { _, a -> a.game.key }) { i, a ->
            val back = nav.returnKey("anniversaries") { all.map { it.game.key } } == a.game.key
            GameCard(a.game, { nav.go(Screen.Game(a.game.key), Spot("anniversaries", a.game.key, i)) }, Modifier.returnFocus(nav, back), place = "anniversaries", detail = yearsAgo(a.years))
        }
    }
}
