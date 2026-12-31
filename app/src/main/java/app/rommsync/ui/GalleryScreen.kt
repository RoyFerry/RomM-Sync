@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package app.rommsync.ui

import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.WarningAmber
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.produceState
import androidx.compose.ui.window.DialogProperties
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Checklist
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.getValue
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.roms.Titles
import app.rommsync.data.App
import app.rommsync.data.GameItem
import app.rommsync.data.PlatformItem
import app.rommsync.data.Where

/** More games than this aren't downloaded or uploaded at a single press. */
private const val MANY = 10

private enum class Filter(val label: String) { ALL("All"), HERE("On device"), MISSING("Not here"), UPLOAD("Only here") }

/** One platform's games as covers, with search, filters and selection for bulk downloads and uploads. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun GalleryScreen(nav: Nav, place: Place, key: String, host: AppActions, compact: Boolean) {
    val add = rememberAdding(host, key)
    val library by App.library.collectAsStateWithLifecycle()
    val platform = library.platform(key)
    var query by rememberSaveable { mutableStateOf("") }
    var searching by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var selecting by rememberSaveable { mutableStateOf(false) }
    // Not with the rest of the saved state: all of a big platform is too much for Android to save.
    var selected by remember(place) { object : MutableState<Set<String>> {
        override var value: Set<String>
            get() = nav.picked[place].orEmpty()
            set(v) { nav.picked[place] = v }
        override fun component1() = value
        override fun component2(): (Set<String>) -> Unit = { value = it }
    } }
    var editFolder by remember { mutableStateOf(false) }
    var addPlatform by remember { mutableStateOf(false) }
    var backUpAll by remember { mutableStateOf(false) }
    val scanning = rememberAskingToScan()
    val backUp = rememberBackingUp()
    val adding = rememberAsking("platforms.write", "Adding platforms needs an admin's approval.", regardless = false)
    val all = library.gamesOf(key)
    val q = Titles.title(query)
    // Worked out once, not for every game at each letter typed, and begun as the search box opens rather than at the first letter.
    val titles = remember(all) { lazy { all.associate { it.key to (Titles.title(it.title) to Titles.title(it.fileName)) } } }
    LaunchedEffect(titles, searching) { if (searching) withContext(Dispatchers.Default) { titles.value } }
    // A folder RomM has no platform for has games only here: nothing to filter by.
    val by = if (platform?.id == null) Filter.ALL else filter
    val shown = remember(all, q, by) { all.filter { g ->
        when (by) {
            Filter.ALL -> true
            Filter.HERE -> g.where != Where.ROMM
            Filter.MISSING -> g.where == Where.ROMM
            Filter.UPLOAD -> g.where == Where.DEVICE
        } && (q.isEmpty() || titles.value.getValue(g.key).let { (title, file) -> title.contains(q) || file.contains(q) })
    } }
    val keys = remember(shown) { shown.map { it.key } }
    LaunchedEffect(shown.firstOrNull()?.key) { Backdrop.path = shown.firstOrNull { it.cover != null }?.cover }
    val pad = pagePad(compact)
    if (platform == null) {
        EmptyPage(Icons.Outlined.SearchOff, "Not found", "Not in the last comparison.")
        return
    }
    val searchButton = remember { FocusRequester() }
    var inBox by remember { mutableStateOf(false) }
    val input = LocalInputModeManager.current
    val grid = rememberLazyGridState()
    suspend fun endSearch() {
        // What has the focus goes: the box, or a game found, which may be far down among them all.
        if (input.inputMode != InputMode.Touch) {
            if (grid.firstVisibleItemIndex > 1) grid.scrollToItem(1)
            runCatching { searchButton.requestFocus() }
        }
        query = ""
        searching = false
    }
    val scope = rememberCoroutineScope()
    // Back ends the search before it leaves the page.
    BackHandler(enabled = searching && nav.place == place) { scope.launch { endSearch() } }
    // Selecting it ends first. Only of the page in view: one on its way out would take it from that.
    BackHandler(enabled = selecting && nav.place == place) { selecting = false; selected = emptySet() }
    val toolbar = remember { FocusRequester() }
    val filters = remember { FocusRequester() }
    if (platform.id != null && all.isNotEmpty()) StepThrough(Filter.entries, filter, filters, { filter = it }) { if (grid.firstVisibleItemIndex > 1) grid.scrollToItem(1) }
    ToTopOnLeavingUp { grid.animateScrollToItem(0) }
    // Opening search brings the filter row to the top once the keyboard is up (and the grid has
    // shrunk above it), so the box sits clear of the keyboard.
    val keyboardUp = WindowInsets.isImeVisible
    LaunchedEffect(searching, keyboardUp) { if (searching && keyboardUp) grid.animateScrollToItem(1) }
    // With nothing typed, putting the keyboard away ends the search too.
    var wasUp by remember { mutableStateOf(false) }
    LaunchedEffect(keyboardUp) { if (wasUp && !keyboardUp && searching && inBox && query.isEmpty()) endSearch(); wasUp = keyboardUp }
    // Focus is asked for once per opening, not each time the row scrolls back into view.
    var focusOnOpen by remember { mutableStateOf(false) }
    // A box opened again before the last one has slid away is a new one, or it wouldn't take focus.
    var openings by remember { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize()) {
        // While selecting, focused games stay clear of the toolbar over the end of the list.
        CompositionLocalProvider(LocalBringIntoViewSpec provides focusMargin(end = if (selecting) 120.dp else 40.dp)) { LazyVerticalGrid(
            // Tall covers are narrower, so that the first row's titles show without scrolling.
            GridCells.Adaptive(CoverShapes.of(key).let { if (it > 1.1f) 172.dp else if (it < 0.8f) 108.dp else 132.dp }),
            state = grid,
            contentPadding = PaddingValues(pad, 0.dp, pad, 120.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            // Down from the last row goes to the toolbar from any column, not to whatever is nearest.
            modifier = Modifier.focusProperties {
                onExit = { if (selecting && requestedFocusDirection == FocusDirection.Down) toolbar.requestFocus() }
            }.fillMaxSize().imePadding().fadeTop(grid),
        ) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                PlatformHeader(platform, all, library.isIgnored(key), { editFolder = true }, { addPlatform = true }, { backUpAll = true }, add, nav)
            }
            if (all.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                // Filter on the left; search opens beside it from the icon, next to the select button. On a
                // narrow screen there isn't room for both, so the filter slides off to the left, as far as the
                // search box needs, and can be slid back: a keyboard on a 4:3 handheld leaves room for only one row.
                SizedBox(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    val full = maxWidth
                    val wide = full >= 600.dp
                    val box: @Composable (Modifier) -> Unit = { m ->
                        key(openings) {
                            val focus = remember { FocusRequester() }
                            LaunchedEffect(Unit) { if (focusOnOpen) { focus.requestFocus(); focusOnOpen = false } }
                            DpadField(open = focusOnOpen) { f -> SearchBox(query, { query = it }, "Search", m.focusRequester(focus).onFocusChanged { inBox = it.hasFocus }.then(f)) }
                        }
                    }
                    val choice: @Composable (Modifier) -> Unit = { m -> if (platform.id != null) Choice(Filter.entries.map { it to it.label }, filter, { filter = it }, m, triggers = filters) }
                    val room = full - 96.dp
                    // Stays until the filter has slid back.
                    var boxThere by remember { mutableStateOf(searching) }
                    val slide = rememberScrollState()
                    LaunchedEffect(searching, wide) {
                        if (searching) {
                            boxThere = true
                            slide.animateScrollTo(snapshotFlow { slide.maxValue }.first { it in 1 until Int.MAX_VALUE })
                        } else try { slide.animateScrollTo(0) } finally { if (!searching) boxThere = false }
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (wide || platform.id == null) {
                            // Unweighted children measure first, so the filter is capped to leave the icons
                            // and a usable search box their room.
                            choice(Modifier.widthIn(max = room - if (searching) 180.dp else 0.dp))
                            if (searching) box(Modifier.weight(1f).padding(start = if (platform.id == null) 0.dp else 12.dp)) else Spacer(Modifier.weight(1f))
                        } else Row(Modifier.weight(1f).fadeLeft(slide).horizontalScroll(slide)) {
                            choice(Modifier.widthIn(max = room))
                            if (boxThere) box(Modifier.padding(start = 12.dp).width((room - 56.dp).coerceAtMost(240.dp)))
                        }
                        IconButton({ if (searching) query = "" else { focusOnOpen = true; openings++ }; searching = !searching }, Modifier.focusRequester(searchButton).touchTarget().focusRing(R.pill)) {
                            Icon(
                                if (searching) Icons.Outlined.Close else Icons.Outlined.Search, if (searching) "Close search" else "Search",
                                tint = if (searching) MaterialTheme.colorScheme.primary else Tone.muted,
                            )
                        }
                        IconButton({ selecting = !selecting; if (!selecting) selected = emptySet() }, Modifier.touchTarget().focusRing(R.pill)) {
                            Icon(Icons.Outlined.Checklist, if (selecting) "Stop selecting" else "Select", tint = if (selecting) MaterialTheme.colorScheme.primary else Tone.muted)
                        }
                    }
                }
            }
            if (shown.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(if (all.isEmpty()) Icons.Outlined.SportsEsports else Icons.Outlined.SearchOff, "No games", if (all.isEmpty() && library.ignoredOf(key) > 0) "All are ignored. Restore them in Settings." else if (all.isEmpty()) "Nothing on RomM or in ${platform.folder ?: "a folder"}/ for this platform." else "No matches.")
            }
            items(shown, key = { it.key }) { g ->
                GameCard(
                    g,
                    onClick = { if (selecting) selected = selected.toggle(g.key) else nav.go(Screen.Game(g.key), Spot("games", g.key, shown.indexOf(g))) },
                    selected = if (selecting) g.key in selected else null,
                    onLongClick = { selecting = true; selected = selected.toggle(g.key) },
                    place = "games",
                    // More room between rows of games than between the header's rows: each row reads as
                    // one, and on a 4:3 handheld the second row starts below the screen's edge.
                    modifier = Modifier.padding(bottom = 8.dp).returnFocus(nav, nav.returnKey("games") { keys } == g.key),
                )
            }
        } }
        if (selecting) {
            var confirmUpload by remember { mutableStateOf(false) }
            var confirmDownload by remember { mutableStateOf(false) }
            val chosen = all.filter { it.key in selected }
            val downloads = chosen.filter { it.where == Where.ROMM && it.pkg == null }
            val onlyHere = chosen.filter { it.where == Where.DEVICE }
            val uploads = onlyHere.filter { platform.id != null && it.path != null }
            // "Select all" is a press away.
            if (confirmDownload) Confirm(
                "Download ${downloads.size} games?", "${sizeText(downloads.sumOf { it.size })} in total.",
                "Download", { App.download(downloads.mapNotNull { it.romId }); selecting = false; selected = emptySet() }, { confirmDownload = false },
            )
            // Those RomM has too: their saves are backed up again.
            val apps = chosen.mapNotNull { it.installed?.pkg }.distinct()
            fun upload() {
                val paths = uploads.mapNotNull { it.path }
                if (paths.isEmpty()) backUp(apps) else scanning { App.remote.push(paths); if (apps.isNotEmpty()) backUp(apps) }
                selecting = false; selected = emptySet()
            }
            if (confirmUpload) Confirm(
                "Upload ${uploads.size} games?", "${sizeText(uploads.sumOf { it.size })} in total.",
                "Upload", ::upload, { confirmUpload = false },
            )
            HorizontalFloatingToolbar(
                expanded = true,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 16.dp),
                colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(toolbarContainerColor = R.brandSolid, toolbarContentColor = Color.White),
                leadingContent = {
                    Text("${selected.size} selected", modifier = Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.labelLarge)
                },
            ) {
                // White: the usual purple ring hardly shows on the purple bar.
                val ring = Modifier.touchTarget().focusRing(CircleShape, gap = 2.dp, color = Color.White)
                IconButton({ selected = shown.map { it.key }.toSet() }, ring.focusRequester(toolbar)) { Icon(Icons.Outlined.SelectAll, "Select all shown") }
                IconButton({ if (downloads.size > MANY) confirmDownload = true else { App.download(downloads.mapNotNull { it.romId }); selecting = false; selected = emptySet() } }, ring, enabled = downloads.isNotEmpty()) {
                    Icon(Icons.Outlined.CloudDownload, "Download ${downloads.size}")
                }
                IconButton({ if (uploads.size > MANY) confirmUpload = true else upload() }, ring, enabled = uploads.isNotEmpty() || apps.isNotEmpty()) {
                    Icon(Icons.Outlined.FileUpload, if (apps.isEmpty()) "Upload ${uploads.size}" else "Back up ${uploads.size + apps.size}")
                }
                // Only where there's something to ignore: a phone hasn't much room here.
                if (!library.isIgnored(key) && all.any { it.where == Where.DEVICE }) {
                    IconButton({ App.settings.ignoreGames(onlyHere.mapNotNull { it.ignoreId }); selecting = false; selected = emptySet() }, ring, enabled = onlyHere.isNotEmpty()) {
                        Icon(Icons.Outlined.VisibilityOff, "Ignore ${onlyHere.size}")
                    }
                }
                IconButton({ selecting = false; selected = emptySet() }, ring) { Icon(Icons.Outlined.Close, "Done") }
            }
        }
    }
    if (backUpAll) ConfirmBackUp(all.mapNotNull { it.installed }.distinctBy { it.pkg }, remember(library) { androidCopies(library) }, backUp) { backUpAll = false }
    if (editFolder && platform.slug != null) FolderDialog(platform) { editFolder = false }
    if (addPlatform && platform.folder != null) {
        Confirm(
            "Add ${platform.folder}/ to RomM?",
            "This lets you upload its games. Needs an admin's approval.",
            "Add platform", { adding { App.remote.addPlatform(platform.folder) } }, { addPlatform = false },
        )
    }
}

private fun Set<String>.toggle(k: String) = if (k in this) this - k else this + k

@Composable
private fun PlatformHeader(p: PlatformItem, games: List<GameItem>, ignored: Boolean, onEditFolder: () -> Unit, onAdd: () -> Unit, onBackUp: () -> Unit, onAddFile: () -> Unit, nav: Nav) {
    // The counts on one line and what can be done on the next, also where one line has room for all:
    // that made a long thin row beside the icon, and headers of different heights from platform to platform.
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        PlatformIcon(p.slug, p.name, Modifier.size(56.dp))
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            if (games.isNotEmpty()) BalancedRow {
                if (p.id != null) {
                    Tag("${games.count { it.where == Where.BOTH }} on both", R.success, Where.BOTH.look().icon)
                    Tag("${games.count { it.where == Where.ROMM }} only on RomM", R.info, Where.ROMM.look().icon)
                }
                Tag("${games.count { it.where == Where.DEVICE }} only here", R.warning, Where.DEVICE.look().icon)
            }
            // Their room for a finger is space enough between the lines.
            BalancedRow(lineGap = 0.dp) {
                if (p.id != null) {
                    val differ = games.count { it.mismatch }
                    val fromCheck = nav.returnKey("check") { listOf("") } != null
                    Tag(
                        p.folder?.let { "$it/" } ?: "Pick a folder", MaterialTheme.colorScheme.onSurfaceVariant,
                        if (p.folder != null) Icons.Outlined.Folder else Icons.Outlined.Edit,
                        Modifier.touchTarget().returnFocus(nav, fromCheck && differ == 0).pressable(R.radiusChip, onClick = onEditFolder),
                    )
                    if (p.slug != app.rommsync.data.AndroidBackups.ANDROID) Tag("Add a file", MaterialTheme.colorScheme.primary, Icons.Outlined.Add, Modifier.touchTarget().pressable(R.radiusChip, onClick = onAddFile))
                    val back = nav.returnKey("firmware") { listOf("") } != null
                    Tag(
                        "Firmware", MaterialTheme.colorScheme.onSurfaceVariant, Icons.Outlined.Memory,
                        Modifier.touchTarget().returnFocus(nav, back).pressable(R.radiusChip) { nav.go(Screen.Firmware(p.key), Spot("firmware")) },
                    )
                    if (differ > 0) {
                        Tag(differText(differ), R.warning, Icons.Outlined.WarningAmber, Modifier.touchTarget().returnFocus(nav, fromCheck).pressable(R.radiusChip) { nav.go(Screen.Check, Spot("check")) })
                    }
                    compressChip(p.id)?.let { c ->
                        val from = nav.returnKey("compress") { listOf("") } != null
                        Tag(c, R.info, Icons.Outlined.Compress, Modifier.touchTarget().returnFocus(nav, from).pressable(R.radiusChip) { nav.go(Screen.Compression, Spot("compress")) })
                    }
                    if (p.slug == app.rommsync.data.AndroidBackups.ANDROID) {
                        val jobs by App.jobs.list.collectAsStateWithLifecycle()
                        if (games.any { it.installed != null } && jobs.none { it.label == AppJobs.BACK_UP && it.active() }) Tag("Back up all", MaterialTheme.colorScheme.primary, Icons.Outlined.FileUpload, Modifier.touchTarget().pressable(R.radiusChip, onClick = onBackUp))
                        val from = nav.returnKey("android") { listOf("") } != null
                        Tag(
                            "Android games", MaterialTheme.colorScheme.onSurfaceVariant, Icons.Outlined.Android,
                            Modifier.touchTarget().returnFocus(nav, from).pressable(R.radiusChip) { nav.go(Screen.Android, Spot("android")) },
                        )
                    }
                } else {
                    if (p.addable && !ignored) Tag("Add to RomM", MaterialTheme.colorScheme.primary, Icons.Outlined.AddCircleOutline, Modifier.touchTarget().pressable(R.radiusChip, onClick = onAdd))
                    p.folder?.let { f ->
                        Tag(
                            if (ignored) "Stop ignoring $f/" else "Ignore $f/", MaterialTheme.colorScheme.onSurfaceVariant,
                            if (ignored) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                            Modifier.touchTarget().pressable(R.radiusChip) { App.settings.ignoreFolder(f, !ignored) },
                        )
                    }
                }
            }
        }
    }
}

/** Which device folder a RomM platform's games go in: typed, picked from the folders there, automatic, or none. */
@Composable
private fun FolderDialog(p: PlatformItem, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(p.folder.orEmpty()) }
    val existing by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { App.settings.roots().flatMap { r -> r.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }?.map { it.name }.orEmpty() }.distinct().sorted() } }
    fun done(v: String?) { runCatching { App.remote.setFolder(p.slug!!, v) }.onSuccess { App.compare(change = true) }; onDismiss() }
    CompositionLocalProvider(LocalFocusSpots provides null) { AlertDialog(
        onDismissRequest = onDismiss,
        // Wider than Android has dialogs, so the buttons fit side by side and leave a short screen room for the folders.
        modifier = Modifier.dialogWidth(480.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Folder for ${p.name}") },
        text = {
            // Scrolls: a short screen hasn't room for all of it.
            val scroll = rememberScrollState()
            Column(Modifier.dpadScroll(scroll).fadeEnds(scroll).verticalScroll(scroll)) {
                Muted("Where this platform's games are.")
                Spacer(Modifier.height(12.dp))
                DpadField { m -> OutlinedTextField(text, { text = it.trim() }, singleLine = true, label = { Text("Folder") }, modifier = m.fillMaxWidth()) }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    existing.filter { text.isEmpty() || text == p.folder || it.contains(text, true) }.take(12).forEach { f -> SuggestionChip({ text = f }, { Text(f) }, Modifier.touchTarget().focusRing(R.radiusChip)) }
                }
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Btn("Choose automatically", { done(null) }, kind = BtnKind.OUTLINED)
                    Btn("Leave out", { done("") }, kind = BtnKind.OUTLINED)
                }
            }
        },
        confirmButton = { Btn("Save", { done(text) }, kind = BtnKind.PRIMARY, enabled = app.rommsync.romm.RommPlatforms.validFolder(text)) },
        dismissButton = { Btn("Cancel", onDismiss, kind = BtnKind.TEXT) },
    ) }
}

/** A search field the height of [Choice] (48dp) with the same pill outline, so the two sit level. */
@Composable
internal fun SearchBox(value: String, onValue: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    val keyboard = LocalSoftwareKeyboardController.current
    val scheme = MaterialTheme.colorScheme
    BasicTextField(
        value, onValue, modifier.onFocusChanged { focused = it.isFocused }, singleLine = true,
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface),
        cursorBrush = SolidColor(scheme.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        decorationBox = { field ->
            Row(
                Modifier.height(48.dp).clip(R.pill)
                    .background(R.glass).border(if (focused) 2.dp else 1.dp, if (focused) scheme.primary else R.borderStrong, R.pill)
                    .padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Search, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(placeholder, color = scheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    field()
                }
            }
        },
    )
}
