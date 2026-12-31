package app.rommsync.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.indication
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.BarChart
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.PlatformStats
import app.rommsync.data.StatsOrder
import app.rommsync.data.platformStats
import app.rommsync.data.regionFlag
import app.rommsync.data.shownStats
import app.rommsync.romm.MetadataSources
import app.rommsync.romm.RommAbout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How many regions a platform shows until it's asked for the rest. */
private const val REGIONS = 5

/** RomM's statistics as its web UI has them: what there is in all, then each platform with its share. */
@Composable
internal fun StatsTab(nav: Nav, pad: Dp, busy: Boolean, reload: () -> Unit) {
    val server by App.serverInfo.state.collectAsStateWithLifecycle()
    val library by App.library.collectAsStateWithLifecycle()
    val list = rememberLazyListState()
    ToTopOnLeavingUp { list.animateScrollToItem(0) }
    var search by rememberSaveable { mutableStateOf("") }
    var order by rememberSaveable { mutableStateOf(StatsOrder.NAME) }
    /** The platforms whose regions are all shown. */
    var open by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // RomM's own order of its sources, which the web UI goes by. Without it, they're as they'd be by themselves.
    val sources by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { runCatching { App.remote.client().scanOrder().details }.getOrDefault(emptyList()) } }
    val about = server.about
    val all = remember(library, about, sources) { about?.let { platformStats(library, it, sources) }.orEmpty() }
    val shown = remember(all, search, order) { shownStats(all, search, order) }
    LazyColumn(Modifier.fadeTop(list), state = list, contentPadding = PaddingValues(pad, 8.dp, pad, 32.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        fun Modifier.page() = wrapContentWidth(Alignment.Start).widthIn(max = 960.dp).fillMaxWidth()
        if (about == null || server.error != null) item(key = "state") {
            Column(Modifier.page()) {
                server.error?.let { Muted(it, color = MaterialTheme.colorScheme.error) } ?: Loading()
                if (server.error != null) { Spacer(Modifier.height(8.dp)); Btn("Try again", reload, kind = BtnKind.OUTLINED, icon = Icons.Outlined.Refresh, enabled = !busy) }
            }
        }
        if (about != null) {
            item(key = "summary") { Summary(about, Modifier.page().padding(bottom = 8.dp)) }
            item(key = "tools") {
                SizedBox(Modifier.page().padding(bottom = 4.dp)) {
                    val orders = @Composable { m: Modifier -> Choice(listOf(StatsOrder.NAME to "Name", StatsOrder.SIZE to "Size", StatsOrder.GAMES to "Games"), order, { order = it }, m) }
                    val field = @Composable { m: Modifier -> DpadField { SearchBox(search, { search = it }, "Search platforms", m.then(it)) } }
                    if (maxWidth >= 520.dp * LocalDensity.current.fontScale) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { Box(Modifier.weight(1f)) { field(Modifier.fillMaxWidth()) }; orders(Modifier) }
                    else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { field(Modifier.fillMaxWidth()); orders(Modifier) }
                }
            }
            if (shown.isEmpty()) item(key = "none") {
                EmptyState(if (search.isBlank()) Icons.Outlined.SportsEsports else Icons.Outlined.SearchOff, if (search.isBlank()) "No platforms" else "No matching platforms", if (all.isEmpty()) "Compare with RomM to list them." else "Try another name.")
            }
            items(shown, key = { it.key }) { p ->
                val back = nav.returnKey("stats") { shown.map { it.key } } == p.key
                PlatformRow(p, about.bytes, p.key in open, { open = if (p.key in open) open - p.key else open + p.key }, Modifier.page().returnFocus(nav, back)) {
                    nav.go(Screen.Platform(p.key), Spot("stats", p.key, shown.indexOf(p)))
                }
            }
        }
    }
}

/** What RomM keeps in all, a card for each number. */
@Composable
private fun Summary(about: RommAbout, modifier: Modifier) {
    fun n(v: Int) = "%,d".format(v)
    val cards = listOf(
        Triple(Icons.Outlined.SportsEsports, n(about.platforms), "Platforms"), Triple(Icons.Outlined.Album, n(about.games), "Games"), Triple(Icons.Outlined.Save, n(about.saves), "Saves"),
        Triple(Icons.Outlined.Bookmarks, n(about.states), "States"), Triple(Icons.Outlined.PhotoLibrary, n(about.screenshots), "Screenshots"), Triple(Icons.Outlined.Storage, sizeText(about.bytes), "Size on disk"),
    )
    Column(modifier) {
        PanelTitle("Summary", Icons.Outlined.BarChart)
        Spacer(Modifier.height(12.dp))
        SizedBox(Modifier.fillMaxWidth()) {
            val columns = if (maxWidth >= 480.dp * LocalDensity.current.fontScale) 3 else 2
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                cards.chunked(columns).forEach { row ->
                    Row(Modifier.height(IntrinsicSize.Max), horizontalArrangement = Arrangement.spacedBy(10.dp)) { row.forEach { (icon, value, label) -> Figure(icon, value, label, Modifier.weight(1f).fillMaxHeight()) } }
                }
            }
        }
    }
}

@Composable
private fun Figure(icon: ImageVector, value: String, label: String, modifier: Modifier) {
    Column(modifier.clip(R.radiusMd).background(R.glass).border(1.dp, R.border, R.radiusMd).padding(14.dp).semantics(mergeDescendants = true) { }) {
        Icon(icon, null, tint = R.brand, modifier = Modifier.size(22.dp))
        Spacer(Modifier.height(8.dp))
        Text(value, fontSize = 26.sp, lineHeight = 30.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Eyebrow(label)
    }
}

/** A platform: its games, how many of them each source knew and where they're from, and its share of the disk, which the line under it shows too. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlatformRow(p: PlatformStats, bytes: Long, all: Boolean, toggle: () -> Unit, modifier: Modifier, open: () -> Unit) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val row = remember { FocusRequester() }
    val rest = remember { FocusRequester() }
    val hidden = (p.regions.size - REGIONS).coerceAtLeast(0)
    val share = if (bytes > 0) p.bytes.toDouble() / bytes else 0.0
    // Its own ring, as [focusRing] would show one too while the button in it has the focus. The D-pad wouldn't find that by itself.
    Column(
        modifier.focusRequester(row).focusProperties { if (hidden > 0) right = rest }.ring(focused, R.radiusMd, 3.dp).clip(R.radiusMd).background(R.glass).border(1.dp, R.border, R.radiusMd)
            .focusSpot().clickable(source, ripple(), onClick = open),
    ) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            PlatformIcon(p.slug, p.name, Modifier.size(32.dp), initials = 13.sp)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(p.name, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(3.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                    Small("%,d ${if (p.games == 1) "game" else "games"}".format(p.games))
                    if (p.matches.isNotEmpty()) Small("•")
                    p.matches.forEach { (of, n) -> Matched(of, p.percent(n)) }
                    if (p.regions.isNotEmpty()) Small("•")
                    (if (all) p.regions else p.regions.take(REGIONS)).forEach { (region, n) -> Small("${regionFlag(region)} $n", Modifier.semantics { contentDescription = "$region: $n" }) }
                    if (hidden > 0) {
                        val pill = remember { MutableInteractionSource() }
                        val on by pill.collectIsFocusedAsState()
                        // What's pressed reaches past what's seen, over the lines beside it, or the card would be taller for it.
                        Box(
                            Modifier.overhang(8.dp, 13.dp).focusRequester(rest).focusProperties { left = row }.focusSpot()
                                .clickable(pill, null, onClickLabel = if (all) "Show fewer regions" else "Show more regions", role = Role.Button, onClick = toggle).padding(horizontal = 8.dp, vertical = 13.dp),
                        ) {
                            Box(Modifier.ring(on, R.pill, 1.dp).clip(R.pill).background(R.glassStrong).indication(pill, ripple()).padding(horizontal = 9.dp, vertical = 3.dp)) { Small(if (all) "−" else "+$hidden") }
                        }
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(horizontalAlignment = Alignment.End) {
                Text(sizeText(p.bytes), style = MaterialTheme.typography.titleSmall, color = R.brandLight, maxLines = 1, textAlign = TextAlign.End)
                Small("%.1f%%".format(share * 100))
            }
        }
        Box(Modifier.fillMaxWidth().height(3.dp).background(R.glassStrong)) { Box(Modifier.fillMaxWidth(share.toFloat().coerceIn(0f, 1f)).fillMaxHeight().background(R.brand)) }
    }
}

/** A metadata source's logo with the share of the games it knew; its name until there's a logo. */
@Composable
private fun Matched(source: String, percent: Int) {
    val logo by produceState(Pictures.peek("source|$source"), source) { if (value == null) value = Pictures.sourceLogo(source) }
    val name = MetadataSources.name(source)
    Row(Modifier.semantics(mergeDescendants = true) { contentDescription = "$name $percent%" }, verticalAlignment = Alignment.CenterVertically) {
        logo?.let { Image(it, null, Modifier.size(15.dp).clip(R.radiusChip)) } ?: Small(name)
        Spacer(Modifier.width(4.dp))
        Small("$percent%")
    }
}

@Composable
private fun Small(text: String, modifier: Modifier = Modifier) = Text(text, modifier, style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1)
