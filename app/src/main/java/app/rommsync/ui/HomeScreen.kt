package app.rommsync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.outlined.Tune
import app.rommsync.data.HomeWidget
import app.rommsync.data.anniversaries
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import app.rommsync.romm.RommJobs
import app.rommsync.data.Library
import app.rommsync.data.GameItem
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.Icon
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.LockOpen
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.Where
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.rommsync.data.PlatformItem
import kotlinx.coroutines.delay
import java.time.LocalDate

@Composable
fun HomeScreen(nav: Nav, compact: Boolean) {
    val library by App.library.collectAsStateWithLifecycle()
    // Not all of the list, which changes several times a second while something is on its way.
    val comparing by remember { App.jobs.list.map { l -> l.any { it.label == RommJobs.COMPARE && it.active() } }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val syncing by remember { App.jobs.list.map { l -> l.any { (it.label == RommJobs.SYNC_SAVES || it.label == RommJobs.SYNC_STATES) && it.active() } }.distinctUntilChanged() }.collectAsStateWithLifecycle(false)
    val saves by App.saves.state.collectAsStateWithLifecycle()
    val states by App.states.state.collectAsStateWithLifecycle()
    var confirmUpload by remember { mutableStateOf(false) }
    LaunchedEffect(library) { Backdrop.path = library.recent.firstOrNull { it.cover != null }?.cover }
    val pad = pagePad(compact)
    val randomFrom by App.settings.randomFrom.collectAsStateWithLifecycle()
    val day = today()

    if (library.at == 0L) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
            NothingYet(nav, Icons.Outlined.SportsEsports, "Nothing compared yet", "Compare RomM with this device to see your games.")
        }
        return
    }

    val list = rememberLazyListState()
    ToTopOnLeavingUp { list.animateScrollToItem(0) }
    val aside = remember { Aside() }
    val review = remember { FocusRequester() }
    val uploadAll = remember { FocusRequester() }
    val allPlatforms = remember { FocusRequester() }
    val update = updateToTell()
    LazyColumn(Modifier.asideKeys(aside).fadeTop(list), state = list, contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        update?.let { r -> item("update") { UpdateNotice(r, Modifier.padding(horizontal = pad)) } }
        item {
            val chosen by App.settings.widgets.collectAsStateWithLifecycle()
            val pick = remember(library, day, randomFrom) { library.randomPick(day, randomFrom) }
            val anniversaries = remember(library, day) { library.anniversaries(LocalDate.ofEpochDay(day)) }
            val mine = App.saves.ofThisRomm(saves)
            val mineStates = App.states.ofThisRomm(states)
            val settle = remember(mine, mineStates) { mine.conflicts.map { it.romId to it.game } + mineStates.conflicts.map { it.romId to it.game } }
            val start = remember(mine, library) { mine.waiting.filter { library.game("r${it.romId}")?.hasFile == true }.map { it.romId to it.game } }
            val kept = remember(mine) { mine.records.values.sortedByDescending { it.syncedAt }.map { it.romId }.distinct() }
            fun named(l: List<Pair<Int, String>>) = l.map { (id, name) -> library.game("r$id")?.title ?: name }
            val failed = (mine.report?.failed ?: 0) + if (App.settings.stateSyncOn) mineStates.report?.failed ?: 0 else 0
            val glance = savesGlance(named(settle), named(start), syncing, mine.at, failed, mine.report?.moved().orEmpty(), kept.size)
            val about = remember(library, settle, start, kept, glance.mood) {
                when (glance.mood) {
                    SavesMood.SETTLE -> settle.map { it.first }
                    SavesMood.START -> start.map { it.first }
                    else -> kept
                }.asSequence().distinct().mapNotNull { library.game("r$it") }.filter { it.cover != null }.take(3).toList()
            }
            // Also while it syncs again, so it doesn't go to and fro. On a small screen the last widget is out of sight.
            val savesFirst = settle.isNotEmpty() || failed > 0
            // Bigger text needs more room.
            val text = LocalDensity.current.fontScale.coerceAtLeast(1f)
            WidgetBar(
                pad,
                chosen.shown(savesFirst).mapNotNull { w ->
                    when (w) {
                        HomeWidget.SAVES -> Widget("saves", 190.dp * text) { SavesWidget(glance, about, { nav.jump(Tab.SAVES) }, it) }
                        HomeWidget.RANDOM -> pick?.let { g ->
                            Widget("random", 224.dp * text) { m ->
                                val back = nav.returnKey("random") { listOf(g.key) } == g.key
                                // Keyed, as a cover already showing stays when the game under it changes.
                                key(g.key) { RandomWidget(g, library.platform(g.platformKey), { nav.go(Screen.Game(g.key), Spot("random", g.key)) }, m.returnFocus(nav, back)) }
                            }
                        }
                        HomeWidget.ANNIVERSARIES -> anniversaries.takeIf { it.isNotEmpty() }?.let { all ->
                            Widget("anniversaries", 224.dp * text) { m ->
                                // With only the one there's no list to show.
                                val open = { nav.go(all.singleOrNull()?.let { Screen.Game(it.game.key) } ?: Screen.Anniversaries, Spot("anniversaries", all.first().game.key)) }
                                key(all.first().game.key) { AnniversaryWidget(all, open, m.returnFocus(nav, nav.returnKey("anniversaries") { listOf("") } != null)) }
                            }
                        }
                        HomeWidget.LIBRARY -> Widget("library", 248.dp * text) { LibraryWidget(library, comparing, nav, it) }
                        HomeWidget.SERVER -> Widget("server", 190.dp * text) { m ->
                            ServerWidget(library, { nav.go(Screen.Server, Spot("server")) }, m.returnFocus(nav, nav.returnKey("server") { listOf("") } != null))
                        }
                    }
                } + Widget("edit", 48.dp) { m -> EditWidgets({ nav.go(Screen.Widgets, Spot("widgets")) }, m.returnFocus(nav, nav.returnKey("widgets") { listOf("") } != null)) },
            )
        }
        val differ = library.mismatched
        if (differ.isNotEmpty()) item {
            Row(Modifier.padding(horizontal = pad)) {
                SectionTitle(DIFFERS, icon = Icons.Outlined.WarningAmber, count = differ.size) {
                    val back = nav.returnKey("check") { listOf("") } != null
                    Btn("Review", { nav.go(Screen.Check, Spot("check")) }, Modifier.returnFocus(nav, back).aside(aside, always = back).focusRequester(review), icon = Icons.AutoMirrored.Outlined.FactCheck)
                }
            }
            GameRow("differ", differ.take(30), pad, nav, past = review)
        }
        val deviceOnly = library.deviceOnly
        if (deviceOnly.isNotEmpty()) item {
            Row(Modifier.padding(horizontal = pad)) {
                SectionTitle("Only on this device", icon = Where.DEVICE.look().icon, count = deviceOnly.size) {
                    Btn("Upload all", { confirmUpload = true }, Modifier.aside(aside).focusRequester(uploadAll), kind = BtnKind.PRIMARY, icon = Icons.Outlined.FileUpload)
                }
            }
            GameRow("device only", deviceOnly.take(30), pad, nav, past = uploadAll)
        }
        val recent = library.recent
        if (recent.isNotEmpty()) item {
            Row(Modifier.padding(horizontal = pad)) { SectionTitle("Recently added to RomM", icon = Icons.Outlined.NewReleases) }
            GameRow("recent", recent.take(30), pad, nav)
        }
        val missing = library.missing
        if (missing.isNotEmpty()) item {
            Row(Modifier.padding(horizontal = pad)) { SectionTitle("On RomM, not here", icon = Where.ROMM.look().icon) }
            GameRow("missing", missing, pad, nav)
        }
        val tiles = library.top
        if (tiles.isNotEmpty()) item {
            Row(Modifier.padding(horizontal = pad)) {
                SectionTitle("Platforms", icon = Icons.Outlined.SportsEsports, count = library.platforms.size) { Btn("All", { nav.jump(Tab.PLATFORMS) }, Modifier.aside(aside).focusRequester(allPlatforms), icon = Icons.Outlined.GridView) }
            }
            LazyRow(contentPadding = PaddingValues(pad, 10.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                itemsIndexed(tiles, key = { _, p -> p.key }) { i, p ->
                    val back = nav.returnKey("platforms") { tiles.map { it.key } } == p.key
                    PlatformTile(p, { nav.go(Screen.Platform(p.key), Spot("platforms", p.key, i)) }, Modifier.width(150.dp).thenTo(allPlatforms.takeIf { i == tiles.lastIndex }).returnFocus(nav, back))
                }
            }
        }
    }

    val scanning = rememberAskingToScan()
    if (confirmUpload) {
        val n = library.deviceOnly.size
        Confirm(
            "Upload $n ${if (n == 1) "game" else "games"} to RomM?",
            "Each goes to its folder's platform. Folder games are zipped.",
            "Upload", { val paths = library.deviceOnly.mapNotNull { it.path }; scanning { App.remote.push(paths) } }, { confirmUpload = false },
        )
    }
}

/** What's coming while the app connects to RomM and compares; only when neither is under way, [title] and the offer to compare. */
@Composable
private fun NothingYet(nav: Nav, icon: ImageVector, title: String, hint: String) {
    val connecting by App.connecting.collectAsStateWithLifecycle()
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val library by App.library.collectAsStateWithLifecycle()
    val report by App.remote.report.collectAsStateWithLifecycle()
    val active = jobs.filter { it.active() }
    val comparing = active.firstOrNull { it.label == RommJobs.COMPARE }
    val httpBlocked by App.httpBlocked.collectAsStateWithLifecycle()
    val doubtful by App.doubtful.collectAsStateWithLifecycle()
    val address by App.address.collectAsStateWithLifecycle()
    when {
        doubtful && comparing == null && connecting == 0 -> EmptyState(
            Icons.Outlined.LockOpen, "Is this your server?",
            "Can't verify the server at $address, so your sign-in wasn't sent. Continue only on a network you trust.",
        ) { Btn("It's my server", { App.trustServer() }, kind = BtnKind.PRIMARY) }
        httpBlocked && connecting == 0 -> EmptyState(Icons.Outlined.LockOpen, "HTTP is turned off", "Your server uses HTTP. Allow it in Settings, or use an https address.") {
            val back = nav.returnKey("http") { listOf("") } != null
            Btn("Open Settings", { nav.go(Screen.Settings, Spot("http")) }, Modifier.returnFocus(nav, back), kind = BtnKind.PRIMARY, icon = Icons.Outlined.Settings)
        }
        comparing != null -> EmptyState(Icons.Outlined.CloudSync, "Comparing with RomM", comparing.step ?: "Checking RomM and this device…") {
            Progress(if (comparing.total > 0) comparing.done.toFloat() / comparing.total else null, Modifier.width(240.dp))
        }
        connecting > 0 -> EmptyState(Icons.Outlined.CloudSync, "Connecting to RomM", "Looking for your server…") { Progress(null, Modifier.width(240.dp)) }
        // A sync compares first, and the library follows a moment after its report.
        library.at == 0L && (report != null || active.any { it.label == RommJobs.SYNC_SAVES || it.label == RommJobs.SYNC_STATES }) ->
            EmptyState(Icons.Outlined.CloudSync, "Loading your library", "Checking RomM and this device…") { Progress(null, Modifier.width(240.dp)) }
        else -> EmptyState(icon, title, hint) { Btn("Compare with RomM", { App.compare() }, kind = BtnKind.PRIMARY, icon = Icons.Outlined.Refresh) }
    }
}

/**
 * Whether the buttons beside the headings are passed over. Up and Down go from row to row; left to
 * Compose they'd stop at such a button or not by how far along a row they set out from. Left and Right
 * reach it, past a row's end. Not a state: it's only read as a move looks for where to go.
 */
private class Aside { var skipped = true }

/** Notes which way the D-pad is going, for the [aside] buttons in here. */
private fun Modifier.asideKeys(aside: Aside): Modifier = onFocusChanged { if (!it.hasFocus) aside.skipped = true }.onPreviewKeyEvent { e ->
    if (e.type == KeyEventType.KeyDown) when (e.key) {
        Key.DirectionUp, Key.DirectionDown -> aside.skipped = true
        Key.DirectionLeft, Key.DirectionRight -> aside.skipped = false
    }
    false
}

/** Right goes from this to [next]. Compose wouldn't find a button that ends level with the row's end. */
private fun Modifier.thenTo(next: FocusRequester?): Modifier = if (next == null) this else focusProperties { right = next }

/** A button beside a heading, which only Left and Right go to, unless it's to have the focus back. */
private fun Modifier.aside(aside: Aside, always: Boolean = false): Modifier = composed {
    val focused = remember { object { var now = false } }
    // One that has the focus keeps it until the move is made.
    onFocusChanged { focused.now = it.hasFocus }.focusProperties { canFocus = always || !aside.skipped || focused.now }
}

/** Covers side by side, all one height; Right goes on from the last to [past]. The room above and below is for a focused card's growth and ring. */
@Composable
private fun GameRow(place: String, games: List<GameItem>, pad: Dp, nav: Nav, past: FocusRequester? = null) {
    val height = rowCoverHeight()
    LazyRow(contentPadding = PaddingValues(pad, 10.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        itemsIndexed(games, key = { _, g -> g.key }) { i, g ->
            val back = nav.returnKey(place) { games.map { it.key } } == g.key
            GameCard(g, { nav.go(Screen.Game(g.key), Spot(place, g.key, i)) }, Modifier.thenTo(past.takeIf { i == games.lastIndex }).returnFocus(nav, back), coverHeight = height, place = place)
        }
    }
}

/** A widget and the least width it needs. */
private class Widget(val name: String, val width: Dp, val content: @Composable (Modifier) -> Unit)

/**
 * RomM's home opens with a bar of widgets. They share the screen's width where they all fit. Where they don't they scroll
 * sideways, as wide as shows some of them whole and the edge of the next.
 * The D-pad comes in to the one it was last on, else the first, not whichever is nearest.
 */
@Composable
private fun WidgetBar(pad: Dp, widgets: List<Widget>) {
    val gap = 12.dp
    val scroll = rememberScrollState()
    var last by rememberSaveable { mutableStateOf<String?>(null) }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    // Only the D-pad's moves: focus asked for on one widget (on coming back to Home, say) goes there.
    val enter = Modifier.focusProperties {
        onEnter = {
            if (requestedFocusDirection in setOf(FocusDirection.Up, FocusDirection.Down, FocusDirection.Right)) {
                (widgets.firstOrNull { it.name == last } ?: widgets.firstOrNull())?.let { requesters[it.name]?.requestFocus() }
            }
        }
    }.focusGroup()
    SizedBox(enter) {
        val needed = widgets.fold(pad * 2 + gap * (widgets.size - 1)) { sum, w -> sum + w.width }
        val fits = maxWidth >= needed
        val whole = widgets.runningFold(pad + PEEK) { sum, w -> sum + w.width + gap }.drop(1).takeWhile { it <= maxWidth }.size.coerceAtLeast(1)
        val scale = ((maxWidth - pad - PEEK - gap * whole) / widgets.take(whole).fold(0.dp) { sum, w -> sum + w.width }).coerceIn(1f, 1.2f)
        Row(
            (if (fits) Modifier.fillMaxWidth() else Modifier.horizontalScroll(scroll)).height(IntrinsicSize.Max).padding(horizontal = pad),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            widgets.forEach { w ->
                val place = if (fits) Modifier.weight(w.width.value) else Modifier.width(w.width * scale)
                // By name: they can change places.
                key(w.name) { w.content(place.fillMaxHeight().focusRequester(remember(requesters) { requesters.getOrPut(w.name) { FocusRequester() } }).onFocusChanged { if (it.hasFocus) last = w.name }) }
            }
        }
    }
}

/** The way to choose the widgets, at the end of them: slim beside others, and all there is of the bar without any. */
@Composable
private fun EditWidgets(open: () -> Unit, modifier: Modifier) {
    Box(modifier.heightIn(min = 48.dp).pressable(R.radiusCard, onClick = open).background(R.glass).border(1.dp, R.border, R.radiusCard), contentAlignment = Alignment.Center) {
        Icon(Icons.Outlined.Tune, "Edit widgets", tint = Tone.muted, modifier = Modifier.size(22.dp))
    }
}

/** How much shows of the next widget past the screen's edge. */
private val PEEK = 24.dp

/** Today, in days since 1970; follows midnight passing while the app is open or away. */
@Composable
internal fun today(): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val day by produceState(LocalDate.now().toEpochDay(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { value = LocalDate.now().toEpochDay(); delay(30_000) }
        }
    }
    return day
}

/** RomM's random pick: a game to go to, another each day. */
@Composable
private fun RandomWidget(game: GameItem, platform: PlatformItem?, open: () -> Unit, modifier: Modifier) {
    Panel(modifier.pressable(R.radiusCard, onClick = open), padding = 16, glow = R.pink) {
        Eyebrow("Random pick", icon = Icons.Outlined.Casino)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Cover(game.cover, game.title, Modifier.flyingCover("random", game.key).height(88.dp).aspectRatio(CoverShapes.of(game.platformKey)), platformKey = game.platformKey)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(game.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                platform?.let { p ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        PlatformIcon(p.slug, p.name, Modifier.size(with(LocalDensity.current) { 16.sp.toDp() }), initials = 8.sp)
                        Spacer(Modifier.width(6.dp))
                        Text(p.name, style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                val about = listOfNotNull(game.rom?.metadatum?.firstReleaseDate?.let { year(it) }, game.rom?.regions?.firstOrNull())
                if (about.isNotEmpty()) Text(about.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * How many games are where, and what RomM could compress. That one leads to a page of its own, so it lies over the
 * panel, not in it: only one of them has the focus ring then. The panel keeps its room free with an unseen copy.
 */
@Composable
private fun LibraryWidget(library: Library, comparing: Boolean, nav: Nav, modifier: Modifier) = Box(modifier) {
    val compress = compressChip(short = true)
    val inFull = compressChip()
    val panel = remember { FocusRequester() }
    val chip = remember { FocusRequester() }
    val back = nav.returnKey("compress") { listOf("") } != null
    // Also with no warning left to go back to.
    val home = library.mismatched.isEmpty() && (nav.returnKey("check") { listOf("") } ?: nav.returnKey("differ") { listOf("") }) != null
    val openCompression = { nav.go(Screen.Compression, Spot("compress")) }
    // The D-pad wouldn't find the one within the other's bounds. Coming back with nothing left to compress, the panel has the focus.
    Panel(
        Modifier.fillMaxHeight().returnFocus(nav, (back && compress == null) || home).focusRequester(panel).focusProperties { if (compress != null) down = chip }
            .pressable(R.radiusCard) { nav.jump(Tab.PLATFORMS) },
        padding = 16, glow = R.brandLight,
    ) {
        // On the one line, so that there's room for the chip without the widgets growing.
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow("Library", icon = Icons.Outlined.SportsEsports)
            Spacer(Modifier.width(8.dp))
            Text(if (comparing) "Comparing again…" else "Compared ${agoText(library.at)}", style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        // Thousands take more room than their labels, so they're set smaller.
        val big = maxOf(library.onRomm, library.onDevice) >= 1000
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Stat(library.onRomm, "on RomM", Where.ROMM, big)
            Stat(library.onDevice, "here", Where.BOTH, big)
            Stat(library.deviceOnly.size, "only here", Where.DEVICE, big)
        }
        compress?.let {
            Spacer(Modifier.height(10.dp))
            Spacer(Modifier.weight(1f))
            TagContent(it, Color.Transparent, Icons.Outlined.Compress, Modifier.clearAndSetSemantics { })
        }
    }
    // A finger just beside so small a chip means it too, not the panel.
    if (compress != null) Box(Modifier.align(Alignment.BottomStart).pointerInput(nav) { detectTapGestures { openCompression() } }.padding(16.dp)) {
        Tag(
            compress, R.info, Icons.Outlined.Compress,
            Modifier.returnFocus(nav, back).focusRequester(chip).focusProperties { up = panel }.semantics { contentDescription = inFull ?: compress }
                .pressable(R.radiusChip) { openCompression() },
        )
    }
}

@Composable
private fun Stat(n: Int, label: String, where: Where, big: Boolean) {
    val look = where.look()
    Column {
        Text("$n", style = if (big) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(look.icon, null, tint = look.color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(5.dp))
            Text(label, style = MaterialTheme.typography.labelMedium, color = Tone.muted, maxLines = 1)
        }
    }
}

/** RomM's platform index: every platform, with how much of it is on this device. */
@Composable
fun PlatformsScreen(nav: Nav, compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val library by App.library.collectAsStateWithLifecycle()
    val pad = pagePad(compact)
    if (library.platforms.isEmpty()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
            NothingYet(nav, Icons.Outlined.CloudDownload, "No platforms yet", "Compare with RomM to list them.")
        }
        return
    }
    val grid = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
    ToTopOnLeavingUp { grid.animateScrollToItem(0) }
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
        androidx.compose.foundation.lazy.grid.GridCells.Adaptive(142.dp),
        modifier = Modifier.fadeTop(grid),
        state = grid,
        contentPadding = PaddingValues(pad, 12.dp, pad, 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
            Muted("${library.platforms.count { it.id != null }} on RomM · ${library.platforms.count { it.onDevice > 0 }} with games here")
        }
        items(library.platforms.size, key = { library.platforms[it].key }) { i ->
            val p = library.platforms[i]
            val back = nav.returnKey("platforms") { library.platforms.map { it.key } } == p.key
            PlatformTile(p, { nav.go(Screen.Platform(p.key), Spot("platforms", p.key, i)) }, Modifier.returnFocus(nav, back))
        }
    }
}
