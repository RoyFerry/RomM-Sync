@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package app.rommsync.ui

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Deselect
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import app.rommsync.PickedFiles
import app.rommsync.data.ShotChanges
import app.rommsync.romm.RommClient
import java.io.File
import java.io.IOException
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.GameItem
import app.rommsync.data.Sent
import app.rommsync.jobs.said
import app.rommsync.romm.RommScreenshot
import app.rommsync.romm.SaveSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** How big a screenshot is decoded for the grid, at least. */
private const val TILE_PX = 480

/** The game's screenshots on RomM: the user's own, which can be added to, shared and deleted here, and those others there made public. */
@Composable
internal fun Screenshots(g: GameItem, host: AppActions) {
    val romId = g.romId
    if (romId == null) {
        NotePanel("Screenshots", Icons.Outlined.PhotoLibrary, "Upload this game to see its screenshots.")
        return
    }
    val plays by App.plays.state.collectAsStateWithLifecycle()
    // Looked for again as one taken here gets there, or some were changed.
    val sent = remember(plays, romId) { plays.shots.count { it.romId == romId && it.sent == Sent.YES } }
    val changed = ShotChanges.ended[romId]
    var got by remember(romId) { mutableStateOf<List<RommScreenshot>?>(null) }
    var error by remember(romId) { mutableStateOf<String?>(null) }
    var loads by remember { mutableIntStateOf(0) }
    LaunchedEffect(romId, loads, sent, changed) {
        error = null
        try { got = withContext(Dispatchers.IO) { App.remote.client().screenshots(romId) } } catch (e: CancellationException) { throw e } catch (e: Exception) { error = e.said() }
    }
    error?.let {
        NotePanel("Screenshots", Icons.Outlined.PhotoLibrary, it) { loads++ }
        if (got == null) return
        Spacer(Modifier.height(12.dp))
    }
    val shots = got ?: return Loading()
    val user = App.settings.rommUser
    val own = remember(shots, user) { shots.filter { it.username == user } }
    val doing = ShotChanges.busy[romId]
    /** The ids of those selected; null while it's not about that. */
    var selected by remember(romId) { mutableStateOf<Set<Int>?>(null) }
    var viewing by remember(romId) { mutableStateOf<Int?>(null) }
    var deleting by remember(romId) { mutableStateOf<List<RommScreenshot>?>(null) }
    fun share(some: List<RommScreenshot>, public: Boolean) =
        ShotChanges.start(romId, some.filter { it.public != public }, if (public) "Making public…" else "Making private…") { api, s -> api.shareScreenshot(s.id, public) }
    fun delete(some: List<RommScreenshot>) = ShotChanges.start(romId, some, "Deleting…", ShotChanges::delete)
    fun add() = host.pickFiles("image/*") { uris -> ShotChanges.start(romId, uris, "Uploading…") { api, uri -> addPicked(api, romId, uri, user) } }

    val problem = ShotChanges.failed[romId]
    // Not to open again once there's one.
    if (shots.isEmpty()) SideEffect { viewing = null; selected = null }
    val chosen = selected?.let { ids -> own.filter { it.id in ids } }
    /** The button that starts and ends selecting, which stays as the others come and go. */
    val select = remember { FocusRequester() }
    val adder = remember { FocusRequester() }
    fun done() { runCatching { select.requestFocus() }; selected = null }
    var onButtons by remember { mutableStateOf(false) }
    BackHandler(enabled = chosen != null) { if (onButtons) done() else selected = null }
    Panel(padding = 12) {
        PanelHead(doing ?: chosen?.let { "${it.size} selected" } ?: "Screenshots", Icons.Outlined.PhotoLibrary, Modifier.padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 12.dp).onFocusChanged { onButtons = it.hasFocus }) {
            if (chosen != null) {
                val all = chosen.size == own.size
                IconBtn(if (all) Icons.Outlined.Deselect else Icons.Outlined.SelectAll, if (all) "Select none" else "Select all", { selected = if (all) emptySet() else own.map { it.id }.toSet() })
                if (chosen.any { !it.public }) IconBtn(Icons.Outlined.Public, "Make public", { share(chosen, true); done() })
                if (chosen.any { it.public }) IconBtn(Icons.Outlined.Lock, "Make private", { share(chosen, false); done() })
                if (chosen.isNotEmpty()) IconBtn(Icons.Outlined.DeleteOutline, "Delete", { deleting = chosen }, danger = true)
            }
            if (own.isNotEmpty()) IconBtn(
                if (chosen == null) Icons.Outlined.Checklist else Icons.Outlined.Close, if (chosen == null) "Select" else "Done",
                { selected = if (chosen == null) emptySet() else null }, Modifier.focusRequester(select), enabled = doing == null, filled = chosen != null,
            )
            if (chosen == null) IconBtn(Icons.Outlined.Add, "Add pictures", ::add, Modifier.focusRequester(adder), enabled = doing == null)
        }
        problem?.let { Muted(it, Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp), color = MaterialTheme.colorScheme.error) }
        if (shots.isEmpty()) {
            val track by App.settings.trackPlay.collectAsStateWithLifecycle()
            val send by App.settings.sendShots.collectAsStateWithLifecycle()
            Muted(if (track && send) "No screenshots yet." else "No screenshots yet. To add them as you play, turn on Upload screenshots in Settings.", Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp))
        } else SizedBox(Modifier.fillMaxWidth()) {
            val gap = 12.dp
            val columns = ((maxWidth + gap) / (168.dp + gap)).toInt().coerceAtLeast(2)
            // In whole pixels, or rounding could leave the last of a row no room.
            val width = with(LocalDensity.current) { ((maxWidth.roundToPx() - gap.roundToPx() * (columns - 1)) / columns).toDp() }
            // Up from the first row is to the buttons, not past them to the dial, which is right above the first tile.
            val up = Modifier.focusProperties { if (doing == null) up = if (own.isNotEmpty()) select else adder }
            val top = remember(shots, columns) { shots.take(columns).map { it.id }.toSet() }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap), maxItemsInEachRow = columns) {
                Few(shots, columns * 6, { it.id }) { s, m ->
                    val mine = s.username == user
                    fun toggle() { if (mine && doing == null) selected = selected.orEmpty().let { if (s.id in it) it - s.id else it + s.id } }
                    Tile(s, mine, Modifier.width(width), if (s.id in top) up.then(m) else m, selected?.let { s.id in it }, ::toggle) { if (selected != null) toggle() else viewing = shots.indexOf(s) }
                }
            }
        }
    }
    viewing?.takeIf { shots.isNotEmpty() }?.let { first -> Viewer(shots, first, user, doing == null, doing ?: problem, { share(listOf(it), !it.public) }, { deleting = listOf(it) }) { viewing = null } }
    // After the viewer, to be over it.
    deleting?.let { some ->
        Confirm(
            if (some.size == 1) "Delete this screenshot from RomM?" else "Delete ${some.size} screenshots from RomM?",
            "This can't be undone. Copies on this device stay.",
            "Delete", { delete(some); if (selected != null) done() }, { deleting = null }, danger = true,
        )
    }
}

/** Adds the picture at [uri] to [user]'s screenshots of game [romId], unless it's there. Blocks. */
private fun addPicked(api: RommClient, romId: Int, uri: Uri, user: String?) {
    val name = PickedFiles.safeName(PickedFiles.nameOf(App.context, uri) ?: throw ShotChanges.Refused("A picture's name can't be read."))
    val copy = PickedFiles.copy(App.context, uri, name, App.pickedShots)
    try {
        val to = ShotChanges.nameFor(name, copy, api.screenshots(romId).filter { it.username == user }) ?: return
        val named = File(copy.parentFile, to)
        if (named != copy && !copy.renameTo(named)) throw IOException("Couldn't upload $name.")
        api.addScreenshot(romId, named)
    } finally { copy.parentFile?.deleteRecursively() }
}

/** When [s] was added, and by whom if that's someone else. */
private fun about(s: RommScreenshot): String = listOfNotNull(
    SaveSync.parseTime(s.createdAt)?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) },
    s.username?.takeIf { it != App.settings.rommUser },
).joinToString(" · ")

@Composable
private fun Tile(s: RommScreenshot, mine: Boolean, modifier: Modifier, focus: Modifier, selected: Boolean?, toggle: () -> Unit, open: () -> Unit) {
    val about = remember(s) { about(s) }
    val live = mine || selected == null
    Column(modifier.alpha(if (live) 1f else 0.4f)) {
        Box(
            focus.fillMaxWidth().aspectRatio(1.6f).focusRing(R.radiusArt, enabled = live).clip(R.radiusArt)
                .then(if (selected != null && mine) Modifier.semantics { this.selected = selected } else Modifier)
                .combinedClickable(enabled = live, onLongClickLabel = if (mine) "Select" else null, onLongClick = if (mine) toggle else null, onClick = open)
                .background(R.glass),
        ) {
            Shot(s, TILE_PX, "Screenshot, $about", ContentScale.Crop)
            Box(Modifier.matchParentSize().border(if (selected == true) 3.dp else 1.dp, if (selected == true) R.brandLight else R.border, R.radiusArt))
            if (mine && s.public) Mark(R.scrim, Color.White.copy(alpha = 0.12f), Modifier.align(Alignment.TopStart)) { Icon(Icons.Outlined.Public, "Public", tint = Color.White, modifier = Modifier.size(15.dp)) }
            if (selected != null && mine) Mark(if (selected) R.brandSolid else R.scrim, Color.White.copy(alpha = if (selected) 0f else 0.7f), Modifier.align(Alignment.TopEnd)) {
                if (selected) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(about, style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1)
    }
}

/** A small round mark in a tile's corner. */
@Composable
private fun Mark(color: Color, edge: Color, modifier: Modifier, icon: @Composable () -> Unit) =
    Box(modifier.padding(7.dp).size(26.dp).clip(CircleShape).background(color).border(1.5.dp, edge, CircleShape), contentAlignment = Alignment.Center) { icon() }

/** Screenshot [s], or its small picture until the big one has loaded. */
@Composable
private fun Shot(s: RommScreenshot, px: Int, description: String, scale: ContentScale) {
    fun ready() = Pictures.peek(Pictures.screenshotKey(s, px)) ?: Pictures.peek(Pictures.screenshotKey(s, TILE_PX))
    var failed by remember(s) { mutableStateOf(false) }
    val image by produceState(ready(), s, px) {
        value = ready()
        val whole = Pictures.screenshot(s, px)
        if (whole != null) value = whole else failed = value == null
    }
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        image?.let { Image(it, description, Modifier.fillMaxSize(), contentScale = scale) } ?: Muted(if (failed) "Couldn't load" else "Loading…")
    }
}

/**
 * The screenshots one at a time, as big as the screen. Left and Right, or a swipe, go through them; Up and Down through the
 * buttons for one that's [user]'s own.
 */
@Composable
private fun Viewer(shots: List<RommScreenshot>, first: Int, user: String?, ready: Boolean, note: String?, share: (RommScreenshot) -> Unit, delete: (RommScreenshot) -> Unit, onDismiss: () -> Unit) {
    val pager = rememberPagerState(first.coerceIn(shots.indices)) { shots.size }
    val scope = rememberCoroutineScope()
    val focus = remember { FocusRequester() }
    val buttons = remember { List(2) { FocusRequester() } }
    /** The button that has the focus, or -1 for the picture. */
    var on by remember { mutableIntStateOf(-1) }
    val at = pager.currentPage.coerceIn(shots.indices)
    val mine = shots[at].username == user
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        CompositionLocalProvider(LocalFocusSpots provides null) {
            // Also as the buttons go, on the way to someone else's.
            LaunchedEffect(mine) { if (!mine || on < 0) focus.requestFocus() }
            val view = LocalView.current
            // Android's bars would lie over the picture. The window goes with the viewer, so they come back by themselves.
            SideEffect {
                (view.parent as? DialogWindowProvider)?.window?.let { w ->
                    WindowCompat.getInsetsController(w, view).run { systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; hide(WindowInsetsCompat.Type.systemBars()) }
                }
            }
            SizedBox(
                Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { e ->
                    if (e.key == Key.DirectionDown || e.key == Key.DirectionUp) {
                        val to = (on + if (e.key == Key.DirectionDown) 1 else -1).coerceIn(-1, buttons.lastIndex)
                        if (e.type == KeyEventType.KeyDown && mine && to != on) (if (to < 0) focus else buttons[to]).requestFocus()
                        return@onPreviewKeyEvent true
                    }
                    val by = when (e.key) { Key.DirectionLeft -> -1; Key.DirectionRight -> 1; else -> return@onPreviewKeyEvent false }
                    // From where it's going, so that quick presses add up.
                    val to = pager.targetPage + by
                    if (e.type == KeyEventType.KeyDown && to in shots.indices) scope.launch { pager.animateScrollToPage(to) }
                    true
                }.focusRequester(focus).focusable(),
            ) {
                val px = with(LocalDensity.current) { maxOf(maxWidth, maxHeight).roundToPx() }
                HorizontalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { shots.getOrNull(it)?.id ?: -it }) { i -> shots.getOrNull(i)?.let { Shot(it, px, "Screenshot, ${about(it)}", ContentScale.Fit) } }
                Box(Modifier.fillMaxSize().safeDrawingPadding().padding(12.dp)) {
                    // For a finger: B or Back closes it too.
                    IconButton(onDismiss, Modifier.align(Alignment.TopEnd).focusProperties { canFocus = false }.clip(CircleShape).background(R.scrim)) { Icon(Icons.Outlined.Close, "Close", tint = Color.White) }
                    if (mine) Column(Modifier.align(Alignment.CenterEnd), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val public = shots[at].public
                        ViewerButton(if (public) Icons.Outlined.Lock else Icons.Outlined.Public, if (public) "Make private" else "Make public", buttons[0], { on = if (it) 0 else if (on == 0) -1 else on }) { if (ready) share(shots[at]) }
                        ViewerButton(Icons.Outlined.DeleteOutline, "Delete", buttons[1], { on = if (it) 1 else if (on == 1) -1 else on }) { if (ready) delete(shots[at]) }
                    }
                    Column(Modifier.align(Alignment.BottomCenter), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        // The page that says so too is behind this.
                        note?.let { Text(it, color = Color.White, style = MaterialTheme.typography.labelLarge, modifier = Modifier.clip(R.radiusMd).background(R.scrim).padding(horizontal = 14.dp, vertical = 6.dp)) }
                        Text(
                            listOfNotNull("${at + 1} of ${shots.size}", about(shots[at]), "Public".takeIf { mine && shots[at].public }).joinToString(" · "), color = Color.White, style = MaterialTheme.typography.labelLarge,
                            modifier = Modifier.clip(R.pill).background(R.scrim).padding(horizontal = 14.dp, vertical = 6.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ViewerButton(icon: ImageVector, label: String, focus: FocusRequester, focused: (Boolean) -> Unit, onClick: () -> Unit) =
    IconButton(onClick, Modifier.focusRequester(focus).onFocusChanged { focused(it.isFocused) }.focusRing(CircleShape).clip(CircleShape).background(R.scrim)) { Icon(icon, label, tint = Color.White) }
