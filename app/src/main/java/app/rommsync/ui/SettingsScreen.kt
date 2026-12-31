package app.rommsync.ui

import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Widgets
import app.rommsync.data.ThemeMode
import androidx.compose.ui.window.DialogProperties
import androidx.compose.runtime.produceState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import kotlin.math.roundToInt
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoMode
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.romm.RommClient
import app.rommsync.data.AddressMode
import app.rommsync.data.App
import app.rommsync.data.mayUse
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.outlined.Casino
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsScreen(nav: Nav, actions: AppActions, compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    // Only as it opens: come back to, it's where it was.
    val toSaves = remember { nav.arriving?.place == SAVE_SETTINGS }
    val savesAt = remember { mutableIntStateOf(0) }
    val clear = with(LocalDensity.current) { 16.dp.roundToPx() }
    // Clear of what fades out under the top bar. Once laid out, as before that there's nowhere to scroll to.
    if (toSaves) LaunchedEffect(Unit) { withFrameNanos { }; scroll.scrollTo((savesAt.intValue - clear).coerceAtLeast(0)); nav.arrived() }
    Column(Modifier.fillMaxSize().imePadding().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        ServerPanel(nav)
        val s = App.settings
        FolderList(
            "ROM folders", Icons.Outlined.SportsEsports, "With a subfolder per platform, e.g. ROMs/gba",
            { s.roots().map { it.path } }, { s.setRoots(it) }, actions, s::rootsSet,
        )
        FoldersPanel(nav, "Saves", Icons.Outlined.Save, "Where your emulators keep saves.", Screen.SaveFolders, "saveFolders", Modifier.onPlaced { savesAt.intValue = it.positionInParent().y.roundToInt() }, first = toSaves)
        FoldersPanel(nav, "Save states", Icons.Outlined.Bookmarks, "Where RetroArch keeps save states.", Screen.StateFolders, "stateFolders")
        PlayPanel(actions)
        AndroidPanel(nav)
        IgnoredPanel(nav)
        CheckPanel(nav)
        SourcesPanel(nav)
        LookPanel(nav)
        RandomPanel()
        UploadsPanel(nav)
        BackupsPanel()
        AboutPanel()
    }
}

/** The licences of what the app is made with, which ask to be shown with it. */
@Composable
internal fun LicencesDialog(text: String, onDismiss: () -> Unit) {
    val scroll = rememberScrollState()
    androidx.compose.runtime.CompositionLocalProvider(LocalFocusSpots provides null) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = onDismiss,
            modifier = Modifier.dialogWidth(640.dp).dialogScroll(scroll),
            properties = DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("Open-source licences") },
            text = { Column(Modifier.fadeEnds(scroll).verticalScroll(scroll)) { Muted(text) } },
            confirmButton = { Btn("Close", onDismiss, kind = BtnKind.TEXT) },
        )
    }
}

/** The way to the page that backs up Android games. */
@Composable
private fun AndroidPanel(nav: Nav) {
    Panel {
        PanelTitle("Android games", Icons.Outlined.Android)
        Spacer(Modifier.height(12.dp))
        Muted("Back up installed games and their saves to RomM.")
        Spacer(Modifier.height(12.dp))
        val back = nav.returnKey("android") { listOf("") } != null
        Btn("Back up and restore", { nav.go(Screen.Android, Spot("android")) }, Modifier.returnFocus(nav, back), icon = Icons.Outlined.Android)
    }
}

/** How much is ignored, and the way to the page that lists it. */
@Composable
private fun IgnoredPanel(nav: Nav) {
    val ignored by App.settings.ignored.collectAsStateWithLifecycle()
    fun count(n: Int, one: String) = if (n == 0) null else "$n $one${if (n == 1) "" else "s"}"
    Panel {
        PanelTitle("Ignored", Icons.Outlined.VisibilityOff)
        Spacer(Modifier.height(12.dp))
        Muted("Hidden from lists, counts and uploads. Ignore items from their page.")
        Spacer(Modifier.height(12.dp))
        val back = nav.returnKey("ignored") { listOf("") } != null
        Btn(
            listOfNotNull(count(ignored.folders.size, "folder"), count(ignored.games.size, "file")).joinToString(" and ").ifEmpty { "Nothing" } + " ignored",
            { nav.go(Screen.Ignored, Spot("ignored")) }, Modifier.returnFocus(nav, back), icon = Icons.Outlined.VisibilityOff,
        )
    }
}

/** The way to the page that checks games against RomM's. */
@Composable
private fun CheckPanel(nav: Nav) {
    val library by App.library.collectAsStateWithLifecycle()
    val n = library.mismatched.size
    Panel {
        PanelTitle("File check", Icons.AutoMirrored.Outlined.FactCheck)
        Spacer(Modifier.height(12.dp))
        Muted("Finds games here that don't match RomM's copy.")
        Spacer(Modifier.height(12.dp))
        val back = nav.returnKey("check") { listOf("") } != null
        Btn(if (n > 0) differText(n) else "Check files", { nav.go(Screen.Check, Spot("check")) }, Modifier.returnFocus(nav, back), icon = if (n > 0) Icons.Outlined.WarningAmber else Icons.AutoMirrored.Outlined.FactCheck)
    }
}

/** The way to the page with the order of RomM's metadata sources. */
@Composable
private fun SourcesPanel(nav: Nav) {
    Panel {
        PanelTitle("Metadata sources", Icons.Outlined.TravelExplore)
        Spacer(Modifier.height(12.dp))
        Muted("Where RomM gets game details and covers. Changes apply to the whole server.")
        Spacer(Modifier.height(12.dp))
        val back = nav.returnKey("sources") { listOf("") } != null
        Btn("Sources and order", { nav.go(Screen.Sources, Spot("sources")) }, Modifier.returnFocus(nav, back), icon = Icons.Outlined.SwapVert)
    }
}

/** The app's look, and the way to choose Home's widgets. */
@Composable
private fun LookPanel(nav: Nav) {
    val theme by App.settings.theme.collectAsStateWithLifecycle()
    Panel {
        PanelTitle("Appearance", Icons.Outlined.Palette)
        Spacer(Modifier.height(12.dp))
        Choice(
            listOf(ThemeMode.AUTO to "Automatic", ThemeMode.LIGHT to "Light", ThemeMode.DARK to "Dark"), theme, App.settings::setTheme,
            icons = mapOf(ThemeMode.AUTO to Icons.Outlined.AutoMode, ThemeMode.LIGHT to Icons.Outlined.LightMode, ThemeMode.DARK to Icons.Outlined.DarkMode),
        )
        Spacer(Modifier.height(4.dp))
        Muted("Automatic follows Android.")
        Spacer(Modifier.height(12.dp))
        Btn("Home widgets", { nav.go(Screen.Widgets, Spot("widgets")) }, Modifier.returnFocus(nav, nav.returnKey("widgets") { listOf("") } != null), icon = Icons.Outlined.Widgets)
    }
}

/** Which platforms the home screen's random pick comes from. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RandomPanel() {
    val library by App.library.collectAsStateWithLifecycle()
    val chosen by App.settings.randomFrom.collectAsStateWithLifecycle()
    val from = library.pickedFrom(chosen)
    Panel {
        PanelTitle("Random pick", Icons.Outlined.Casino)
        Spacer(Modifier.height(12.dp))
        Muted("A daily suggestion on the home screen, from these platforms.")
        Spacer(Modifier.height(12.dp))
        if (library.pickable.isEmpty()) Muted("Compare with RomM first.")
        else BalancedRow(lineGap = 0.dp) {
            PickChip("All platforms", from.isEmpty()) { App.settings.randomPlatforms = emptySet() }
            library.pickable.forEach { p ->
                val slug = p.slug ?: return@forEach
                PickChip(p.name, slug in from) { App.settings.randomPlatforms = if (slug in from) from - slug else from + slug }
            }
        }
    }
}

@Composable
private fun PickChip(name: String, on: Boolean, onClick: () -> Unit) {
    FilterChip(
        on, onClick, { Text(name) }, Modifier.touchTarget().focusRing(R.radiusChip),
        leadingIcon = if (on) { { Icon(Icons.Outlined.Check, null, Modifier.size(FilterChipDefaults.IconSize)) } } else null,
    )
}

/** Whether to be warned that RomM moves a game, which turns itself off once that's acknowledged, and whether RomM compresses uploads. */
@Composable
private fun UploadsPanel(nav: Nav) {
    val warn by App.settings.warnOfMove.collectAsStateWithLifecycle()
    Panel {
        PanelTitle("Uploads", Icons.Outlined.FileUpload)
        Spacer(Modifier.height(12.dp))
        SwitchRow(
            "Warn before RomM moves a game", "When a game's first extra is uploaded. Turns off after you confirm once.",
            warn,
        ) { App.settings.setWarnOfMove(it) }
        CompressUploadsRow()
        Spacer(Modifier.height(12.dp))
        val back = nav.returnKey("compression") { listOf("") } != null
        Btn("Compression on RomM", { nav.go(Screen.Compression, Spot("compression")) }, Modifier.returnFocus(nav, back), icon = Icons.Outlined.Compress)
    }
}

/** The way to a page with each platform's folders. With [first], its button gets the focus as Settings opens. */
@Composable
private fun FoldersPanel(nav: Nav, title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, hint: String, page: Screen, place: String, modifier: Modifier = Modifier, first: Boolean = false) {
    val button = remember { FocusRequester() }
    val spots = LocalFocusSpots.current
    if (first) DisposableEffect(spots) {
        spots?.first = button
        onDispose { if (spots?.first === button) spots.first = null }
    }
    Panel(modifier) {
        PanelTitle(title, icon)
        Spacer(Modifier.height(12.dp))
        Muted(hint)
        Spacer(Modifier.height(12.dp))
        val back = nav.returnKey(place) { listOf("") } != null
        Btn("Folders by platform", { nav.go(page, Spot(place)) }, Modifier.focusRequester(button).returnFocus(nav, back), icon = icon)
    }
}

/** How many backups of replaced saves and states stay on the device. */
@Composable
private fun BackupsPanel() {
    var keep by remember { mutableStateOf(App.settings.keepBackups) }
    Panel {
        PanelTitle("Save backups", Icons.Outlined.History)
        Spacer(Modifier.height(12.dp))
        Muted("Replaced saves and states are copied to ${App.backups.path}. Older ones are deleted at the next sync.")
        Spacer(Modifier.height(12.dp))
        Choice(listOf(5 to "5", 10 to "10", 25 to "25", null to "All"), keep, { keep = it; App.settings.keepBackups = it })
    }
}

/** The RomM connection and its home and away addresses. */
@Composable
private fun ServerPanel(nav: Nav) {
    val connection by App.remote.connection.collectAsStateWithLifecycle()
    val address by App.address.collectAsStateWithLifecycle()
    val s = App.settings
    var home by remember { mutableStateOf(s.homeUrl.orEmpty()) }
    var away by remember { mutableStateOf(s.awayUrl.orEmpty()) }
    // The top bar can change it while this is open.
    val inUse by s.mode.collectAsStateWithLifecycle()
    var mode by remember(inUse) { mutableStateOf(inUse) }
    /** Whether RomM answers at each address checked, as it was typed. */
    var checks by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }
    /** What's being asked of the addresses, which takes seconds. */
    var asking by remember { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val note by App.addressNote.collectAsStateWithLifecycle()
    val doubtful by App.doubtful.collectAsStateWithLifecycle()
    val allowHttp by s.allowHttp.collectAsStateWithLifecycle()
    fun norm(u: String) = u.trim().takeIf { it.isNotEmpty() }?.let { runCatching { RommClient.normalize(if (it.contains("://")) it else if (allowHttp) "http://$it" else "https://$it") }.getOrNull() }
    // What was found before says nothing once it's switched.
    LaunchedEffect(allowHttp) { checks = emptyMap(); message = null }
    fun off(u: String) = norm(u)?.let { !mayUse(it, allowHttp) } == true
    if (leaving) ConfirmDisconnect(nav) { leaving = false }
    Panel {
        PanelTitle("Server", Icons.Outlined.Dns)
        Spacer(Modifier.height(12.dp))
        Muted("Signed in as ${connection.user ?: "?"} at ${address ?: connection.url ?: "?"}")
        Spacer(Modifier.height(16.dp))
        Eyebrow("Addresses", icon = Icons.Outlined.Link)
        Spacer(Modifier.height(6.dp))
        Muted("Two addresses for the same server.")
        Spacer(Modifier.height(12.dp))
        AddressField("At home", home, { home = it }, checks[home.trim()], off(home), Icons.Outlined.Wifi)
        Spacer(Modifier.height(8.dp))
        AddressField("Away", away, { away = it }, checks[away.trim()], off(away), Icons.Outlined.VpnLock)
        Spacer(Modifier.height(8.dp))
        AllowHttpRow()
        Spacer(Modifier.height(16.dp))
        Eyebrow("Use", icon = Icons.Outlined.AutoMode)
        Spacer(Modifier.height(6.dp))
        Choice(
            listOf(AddressMode.AUTO to "Automatic", AddressMode.HOME to "Home", AddressMode.AWAY to "Away"), mode, { mode = it },
            icons = mapOf(AddressMode.AUTO to Icons.Outlined.AutoMode, AddressMode.HOME to Icons.Outlined.Wifi, AddressMode.AWAY to Icons.Outlined.VpnLock),
        )
        Spacer(Modifier.height(4.dp))
        Muted("Automatic tries home first.")
        if (doubtful) {
            Spacer(Modifier.height(8.dp))
            Muted("Can't verify the server at $address, so your sign-in wasn't sent. Continue only on a network you trust.", color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
            Btn("It's my server", { App.trustServer() }, kind = BtnKind.TONAL)
        }
        (message ?: note)?.let { Spacer(Modifier.height(8.dp)); Muted(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(16.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn(if (asking == "save") "Saving…" else "Save and switch", {
                message = null
                if (home.isBlank() && away.isBlank()) { message = "Give at least one address"; return@Btn }
                asking = "save"
                scope.launch { try {
                    val (h, a, ok) = withContext(Dispatchers.IO) {
                        val h = if (home.isBlank()) null else App.addressFor(home)
                        val a = if (away.isBlank()) null else App.addressFor(away)
                        val new = listOfNotNull(h, a).filter { it != s.homeUrl && it != s.awayUrl }
                        // Only where there's nothing to tell their server by yet is the user's word taken for a new one.
                        if (!App.proof.knows(s.rommServerId)) new.forEach { if (App.answers(it)) App.proof.confirm(it) }
                        // Both must be the server this app is signed in to: the sign-in wouldn't work elsewhere.
                        // One that doesn't answer now can't be checked; it's checked each time it's chosen.
                        val ok = listOfNotNull(h, a).all { url -> !App.answers(url) || App.isThisServer(url) || (url !in new && url in App.proof.doubted.value) }
                        Triple(h, a, ok)
                    }
                    if (home.isNotBlank() && h == null || away.isNotBlank() && a == null) { message = "That isn't a web address"; return@launch }
                    if (!ok) { message = "Your sign-in doesn't work at one address. To use that server, disconnect and sign in there."; return@launch }
                    s.homeUrl = h
                    s.awayUrl = a
                    s.addressMode = mode
                    val chosen = withContext(Dispatchers.IO) { App.resolveAddress() }
                    if (!App.reachable()) message = "Allow HTTP or use an https address."
                    else if (chosen == null) message = "Neither address answers right now."
                } finally { asking = null } }
            }, kind = BtnKind.PRIMARY, enabled = asking == null)
            Btn(if (asking == "check") "Checking…" else "Check", {
                asking = "check"
                scope.launch {
                    // As they'd be saved: one without a scheme is tried over https first.
                    try { checks = withContext(Dispatchers.IO) { listOf(home.trim(), away.trim()).filter { it.isNotEmpty() }.associateWith { t -> App.addressFor(t)?.let { App.answers(it, 4000) } == true } } } finally { asking = null }
                }
            }, kind = BtnKind.TONAL, enabled = asking == null, icon = Icons.Outlined.NetworkCheck)
            Btn("Disconnect", { leaving = true }, kind = BtnKind.DANGER, icon = Icons.AutoMirrored.Outlined.Logout)
        }
    }
}

/** Asks before signing out, which is a press away from things pressed often. */
@Composable
internal fun ConfirmDisconnect(nav: Nav, onDismiss: () -> Unit) {
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    Confirm(
        "Disconnect from RomM?",
        (if (jobs.any { it.active() }) "Active transfers will stop. " else "") + "You'll need to sign in again. Games and saves stay.",
        "Disconnect", { nav.reset(); App.disconnect() }, onDismiss, danger = true,
    )
}

@Composable
private fun AddressField(label: String, value: String, onChange: (String) -> Unit, answers: Boolean?, httpOff: Boolean, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    DpadField { m -> OutlinedTextField(
        value, onChange, m.fillMaxWidth(), singleLine = true,
        label = { Text(label) }, leadingIcon = { Icon(icon, null) },
        placeholder = { Text("e.g. " + if (label == "At home") "http://192.168.1.20:8080" else "https://romm.example.com", color = Tone.faint) },
        supportingText = if (httpOff) ({ Text("Not used: HTTP is turned off", color = MaterialTheme.colorScheme.error) }) else answers?.let { { Text(if (it) "RomM answers here" else "No answer here right now", color = if (it) R.success else MaterialTheme.colorScheme.error) } },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
    ) }
}

/** Folders the user can add to and remove from. */
@Composable
internal fun FolderList(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector, hint: String, get: () -> List<String>, set: (List<String>) -> Unit, actions: AppActions, /** Whether [get] takes no looking through storage. */ quick: () -> Boolean = { true }) {
    /** Null while they're looked for. */
    var found by remember { mutableStateOf(if (quick()) get() else null) }
    var looks by remember { mutableIntStateOf(0) }
    LaunchedEffect(looks) { if (found == null) found = withContext(Dispatchers.IO) { get() } }
    val folders = found.orEmpty()
    fun save(v: List<String>) { set(v); if (quick()) found = get() else { found = null; looks++ } }
    var removing by remember { mutableStateOf<String?>(null) }
    // The button is where a thumb scrolls.
    removing?.let { f -> Confirm("Remove this folder?", "$f stays on the device.", "Remove", { save(folders - f) }, { removing = null }, danger = true) }
    Panel {
        PanelTitle(title, icon)
        Spacer(Modifier.height(12.dp))
        Muted(hint)
        Spacer(Modifier.height(8.dp))
        if (folders.isEmpty()) Muted(if (found == null) "Looking…" else "None yet.")
        // Looked at off the main thread, as an SD card can be slow to wake.
        val gone by produceState(emptySet<String>(), folders) { value = withContext(Dispatchers.IO) { folders.filterNot { java.io.File(it).isDirectory }.toSet() } }
        folders.forEach { f ->
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(f, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                if (f in gone) Tag("missing", MaterialTheme.colorScheme.error)
                IconButton({ removing = f }, Modifier.touchTarget().focusRing(R.pill)) { Icon(Icons.Outlined.Close, "Remove $f") }
            }
        }
        Spacer(Modifier.height(8.dp))
        Btn("Add a folder", { actions.pickFolder { p -> save(folders + p) } }, kind = if (folders.isEmpty()) BtnKind.PRIMARY else BtnKind.TONAL, icon = Icons.Outlined.Add, enabled = found != null)
    }
}
