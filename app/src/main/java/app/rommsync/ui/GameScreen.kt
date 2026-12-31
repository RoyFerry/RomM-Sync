package app.rommsync.ui

import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.focusable
import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.TravelExplore
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Category
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.material.icons.outlined.Restore
import app.rommsync.jobs.said
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.mutableStateOf
import kotlinx.coroutines.delay
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.romm.FolderSaves
import app.rommsync.romm.RommSave
import app.rommsync.romm.RommState
import app.rommsync.jobs.JobInfo
import app.rommsync.romm.SaveSync
import app.rommsync.data.saveFacts
import app.rommsync.data.savedBy
import app.rommsync.data.savedName
import app.rommsync.data.uncompared
import app.rommsync.data.AddKind
import app.rommsync.data.App
import app.rommsync.data.Sent
import app.rommsync.data.playedText
import app.rommsync.data.Extras
import app.rommsync.data.GameItem
import app.rommsync.data.Where
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date

/** The parts of a game's page. */
private enum class GameTab(override val label: String, override val short: String = label) : Section {
    OVERVIEW("Overview"), FILES("Files"), SAVES("Saves"), SCREENSHOTS("Screenshots"), NOTES("Notes"),
    /** Only on platforms that have them. */
    ACHIEVEMENTS("Achievements", "Awards"),
    PATCH("Patch"),
}

/** Leads from "Sync saves" to the warning, on the Saves tab, that the game has to be started first. */
private class ToWarning {
    /** How often it was asked for. */
    var asked by mutableIntStateOf(0)
    /** Where the warning is, while it's shown, and the part of the page that scrolls. */
    var card: LayoutCoordinates? = null
    var view: LayoutCoordinates? = null
    val focus = FocusRequester()
}

@Composable
fun GameScreen(nav: Nav, at: Place, key: String, host: AppActions, compact: Boolean) {
    val library by App.library.collectAsStateWithLifecycle()
    // Deleted from RomM, one that's here too goes on under its path or package; one uploaded and then deleted here, under RomM's id.
    var others by rememberSaveable(key) { mutableStateOf(emptyList<String>()) }
    val g = library.game(key) ?: others.firstNotNullOfOrNull(library::game)
    LaunchedEffect(g?.romId, g?.path, g?.pkg) { if (g != null) others = (listOfNotNull(g.romId?.let { "r$it" }, g.path?.let { "d$it" }, g.pkg?.let { "a$it" }) + others).distinct() }
    LaunchedEffect(g?.cover) { g?.cover?.let { Backdrop.path = it } }
    if (g == null) {
        EmptyPage(Icons.Outlined.SearchOff, "Not found", "Not in the last comparison.")
        return
    }
    var tab by rememberSaveable { mutableStateOf(GameTab.OVERVIEW) }
    // As it was opened: on the way out, that's no longer the page in view.
    val from = remember { nav.openedBy?.place }
    val pad = pagePad(compact)
    val shape = CoverShapes.of(g.platformKey)
    // No cover is wider than an upright one in the same window: a square or wide one would leave the tabs beside it too little room.
    val widest = minOf(shape, UPRIGHT)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    // Movable, so that turning the device, which can put them in another place, keeps a note being written
    // and a question being asked.
    val warning = remember { ToWarning() }
    val actions = remember { movableContentOf<GameItem> { Actions(it) { tab = GameTab.SAVES; warning.asked++ } } }
    val body = remember(nav, at, host) { movableContentOf<GameItem> { Body(nav, at, it, host, tab, warning) { t -> tab = t } } }
    val input = LocalInputModeManager.current
    val margin = with(LocalDensity.current) { 24.dp.toPx() }
    LaunchedEffect(warning.asked) {
        if (warning.asked == 0) return@LaunchedEffect
        // The tab may only be opening.
        repeat(30) { if (warning.card?.isAttached != true) withFrameNanos { } }
        val card = warning.card?.takeIf { it.isAttached } ?: return@LaunchedEffect
        val view = warning.view?.takeIf { it.isAttached } ?: return@LaunchedEffect
        // Found before the focus moves, which starts a scroll of its own.
        val to = (scroll.value + card.positionInRoot().y - view.positionInRoot().y - margin).toInt().coerceAtLeast(0)
        // With the D-pad, on to the warning: the button is about to be out of sight.
        if (input.inputMode != InputMode.Touch) { warning.focus.requestFocus(); repeat(2) { withFrameNanos { } } }
        scroll.animateScrollTo(to)
    }
    SizedBox(Modifier.fillMaxSize()) {
        // Beside the cover on any wide screen, under it on a phone. A 4:3 handheld has the heading beside
        // it and the tabs under both, as file paths need the width.
        val beside = maxWidth >= 480.dp
        val under = maxWidth < 640.dp
        // It stays put on a wide screen, so it has to clear the navigation bar.
        val below = maxOf(32.dp, WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 8.dp)
        val gap = if (compact) 20.dp else 32.dp
        val coverW = when {
            !beside -> minOf(200.dp, 220.dp * widest)
            // Leaving room for two buttons side by side, where that doesn't make it tiny.
            under -> minOf(180.dp, 220.dp * widest, (maxWidth - pad * 2 - gap - ACTION_WIDTH * 2 - 8.dp).coerceAtLeast(140.dp))
            // The whole cover shows without scrolling.
            else -> minOf(280.dp, (maxHeight - 8.dp - below).coerceAtLeast(180.dp) * widest)
        }
        val cover = @Composable {
            Box(Modifier.width(coverW)) {
                Cover(g.cover, if (g.appArt) "" else g.title, Modifier.flyingCover(from, g.key).fillMaxWidth().aspectRatio(shape), px = 720, platformKey = g.platformKey)
                if (g.appArt) AppIcon(g.installed!!, Modifier.align(Alignment.Center).fillMaxWidth(0.5f).aspectRatio(1f))
                Box(Modifier.matchParentSize().border(1.dp, R.border, R.radiusArt))
            }
        }
        // The cover stays where it is, and the rest scrolls beside it.
        if (!under) Row(Modifier.fillMaxSize().padding(start = pad)) {
            // Scrolls only in a window too short for the smallest cover.
            Box(Modifier.verticalScroll(rememberScrollState()).padding(top = 8.dp)) { cover() }
            // The gap and the margin are inside what scrolls, so focus rings have room in them.
            Column(Modifier.weight(1f).fillMaxHeight().imePadding().onGloballyPositioned { warning.view = it }.dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(gap, 8.dp, pad, 32.dp)) {
                Header(g, center = false)
                Spacer(Modifier.height(16.dp))
                actions(g)
                Spacer(Modifier.height(16.dp))
                body(g)
            }
        } else Column(Modifier.fillMaxSize().imePadding().onGloballyPositioned { warning.view = it }.dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp)) {
            // The tabs under the cover are nearer the page's start than the buttons beside it, but those come first.
            val first = remember { FocusRequester() }
            val spots = LocalFocusSpots.current
            DisposableEffect(spots, beside) {
                if (beside) spots?.first = first
                onDispose { if (spots?.first === first) spots.first = null }
            }
            if (beside) Row {
                cover()
                Spacer(Modifier.width(gap))
                Column(Modifier.weight(1f).widthIn(max = 900.dp)) {
                    Header(g, center = false)
                    Spacer(Modifier.height(16.dp))
                    Column(Modifier.focusRequester(first).focusGroup()) { actions(g) }
                }
            } else {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    cover()
                    Spacer(Modifier.height(16.dp))
                    Header(g, center = true)
                    Spacer(Modifier.height(16.dp))
                    actions(g)
                }
            }
            Spacer(Modifier.height(16.dp))
            body(g)
        }
    }
}

@Composable
private fun Header(g: GameItem, center: Boolean) {
    val library by App.library.collectAsStateWithLifecycle()
    val platform = library.platform(g.platformKey)
    val side = if (center) Alignment.CenterHorizontally else Alignment.Start
    val saves by App.saves.state.collectAsStateWithLifecycle()
    // Only while it's here: that's where it has to be started.
    val waiting = g.hasFile && App.saves.waitingIn(saves).any { it.romId == g.romId }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = side) {
        Text(g.title, style = MaterialTheme.typography.headlineLarge, textAlign = if (center) TextAlign.Center else TextAlign.Start)
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            platform?.let { PlatformIcon(it.slug, it.name, Modifier.size(20.dp), initials = 10.sp); Spacer(Modifier.width(8.dp)) }
            Muted(listOfNotNull(platform?.name, g.rom?.metadatum?.firstReleaseDate?.let { year(it) }, sizeText(g.size)).joinToString(" · "))
        }
        Spacer(Modifier.height(10.dp))
        val look = g.where.look()
        BalancedRow(align = side) {
            Tag(look.label, look.color, look.icon, Modifier.landingPop(g.where))
            if (g.mismatch) Tag(DIFFERS, R.warning, Icons.Outlined.WarningAmber)
            if (waiting) Tag("Start once, then sync saves", R.warning, Icons.Outlined.WarningAmber)
            g.rom?.regions?.take(3)?.forEach { Tag(it, R.info) }
        }
    }
}

/** An Android game's: it's installed and backed up as an app, not moved as a file. */
@Composable
private fun AppActions(g: GameItem, pkg: String) {
    val library by App.library.collectAsStateWithLifecycle()
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val history by App.jobs.history.collectAsStateWithLifecycle()
    val last by App.androidGames.last.collectAsStateWithLifecycle()
    val job = last[pkg]?.let { id -> (jobs + history).firstOrNull { it.id == id } }
    val going = job?.takeIf { it.active() }
    val copies = remember(library, pkg) { androidCopies(library)[pkg].orEmpty() }
    val item = AndroidItem(pkg, g.title, g.installed, copies)
    val backUp = rememberBackingUp()
    var restoring by remember { mutableStateOf(false) }
    val ignored = library.isIgnored(g)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // One button throughout, so it keeps the focus as it changes.
        val stops = going != null && !going.cancelling()
        val label = if (stops) "Cancel" else if (going != null) "Cancelling" else if (g.installed != null) "Back up" else "Install"
        if (!ignored) {
            if (g.installed == null && going == null) Btn(label, { restoring = true }, Modifier.width(ACTION_WIDTH), kind = BtnKind.PRIMARY, icon = Icons.Outlined.CloudDownload)
            else SendOffButton(label, if (going != null) Icons.Outlined.Close else Icons.Outlined.FileUpload, enabled = going == null || stops, stops = stops) {
                if (stops) App.jobs.cancel(going!!.id) else backUp(listOf(pkg))
            }
        }
        if (g.where == Where.BOTH && going == null) Btn("Restore", { restoring = true }, Modifier.width(ACTION_WIDTH), kind = BtnKind.OUTLINED, icon = Icons.Outlined.Restore)
        if (g.where == Where.DEVICE && going == null) Btn(
            if (ignored) "Stop ignoring" else "Ignore", { App.settings.ignoreGames(listOfNotNull(g.ignoreId), !ignored) },
            Modifier.width(ACTION_WIDTH), kind = BtnKind.OUTLINED, icon = if (ignored) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
        )
    }
    val says = going?.let { activityNow(it, jobs) } ?: job?.takeIf { it.state != "cancelled" }?.let(::activityOutcome)
    if (says != null) {
        Spacer(Modifier.height(8.dp))
        Muted(says, color = if (job?.state == "failed") MaterialTheme.colorScheme.error else if (going == null && job?.warning == true) R.warning else Tone.muted)
    }
    if (item.app != null && copies.isNotEmpty() && !item.current) {
        Spacer(Modifier.height(8.dp))
        Muted("Version ${item.app.version} is installed. RomM has ${copies.mapNotNull { it.version }.distinct().take(3).joinToString(", ").ifEmpty { "another" }}.")
    }
    if (restoring) RestoreDialog(item, g.romId.takeIf { g.installed == null }) { restoring = false }
}

@Composable
private fun Actions(g: GameItem, toWarning: () -> Unit) {
    g.pkg?.let {
        AppActions(g, it)
        // Its file is in the ROM folder as well.
        if (g.path == null) return
        Spacer(Modifier.height(8.dp))
    }
    // What it says holds only while the game is where it was.
    var confirmDelete by remember(g.key, g.where, g.path) { mutableStateOf(false) }
    val library by App.library.collectAsStateWithLifecycle()
    val platform = library.platform(g.platformKey)
    val folderIgnored = library.isIgnored(g.platformKey)
    val ignored = library.isIgnored(g)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when (g.where) {
            Where.ROMM -> DownloadButton(g, enabled = platform?.folder != null)
            Where.DEVICE -> {
                if (!ignored) UploadButton(g, enabled = platform?.id != null)
                // One button for both, so it keeps the focus as it changes.
                Btn(
                    if (ignored) "Stop ignoring" else "Ignore",
                    { if (folderIgnored) App.settings.ignoreFolder(g.folder, false) else g.path?.let { App.settings.ignoreGames(listOf(it), !ignored) } },
                    Modifier.width(ACTION_WIDTH), kind = BtnKind.OUTLINED, icon = if (ignored) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
                )
            }
            Where.BOTH -> {
                val saves by App.saves.state.collectAsStateWithLifecycle()
                // It syncs all the same: only that tells whether the game was started since.
                Btn("Sync saves", { if (App.saves.waitingIn(saves).any { it.romId == g.romId }) toWarning(); App.syncAll() }, Modifier.width(ACTION_WIDTH), kind = BtnKind.PRIMARY, icon = Icons.Outlined.CloudSync)
                // Here as a recomp alone, which the Files tab deletes: the game's own file can still be had.
                if (g.path == null) DownloadButton(g, enabled = platform?.folder != null, kind = BtnKind.OUTLINED)
                else Btn("Delete", { confirmDelete = true }, Modifier.width(ACTION_WIDTH), kind = BtnKind.DANGER, icon = Icons.Outlined.DeleteOutline)
            }
        }
    }
    if (g.where == Where.ROMM && platform?.folder == null) {
        Spacer(Modifier.height(8.dp))
        Muted("To download, pick a folder on ${platform?.name ?: "the platform"}'s page.")
    }
    if (g.where == Where.DEVICE && platform?.id == null && !ignored) {
        Spacer(Modifier.height(8.dp))
        Muted("To upload, add ${g.folder}/ to RomM on its platform page.")
    }
    if (confirmDelete) ConfirmDelete(g) { confirmDelete = false }
}

/** Asks before [g] is deleted from this device. */
@Composable
internal fun ConfirmDelete(g: GameItem, onDelete: () -> Unit = {}, onDismiss: () -> Unit) {
    Confirm(
        "Delete ${g.title} from this device?",
        "Deletes ${g.path} and frees ${sizeText(g.size)}. " +
            (if (g.romId == null) "It isn't on RomM, so this can't be undone. "
            else if (g.copyMayDiffer) "RomM's copy may differ: ${g.rom?.gameAlone()?.fsName} (${sizeText(g.rom?.gameAlone()?.size ?: 0)}), matched by ${when (g.pairedBy) { "hash" -> "contents"; "format" -> "name, in another format"; else -> g.pairedBy }}. "
            else "You can download it again from RomM. ") + (if (g.isDir) "Everything in its folder goes too, including updates and DLC. Check the Files tab first. Saves stay." else "Updates, DLC, mods and saves stay."),
        "Delete", { App.deletes.fromDevice(g); onDelete() }, onDismiss, danger = true,
    )
}

/** One width for all of a game's buttons, whatever they say. Two fit beside the cover on a 4:3 handheld. More for large text, up to where they're one below the other. */
private val ACTION_WIDTH: Dp @Composable get() = 164.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.6f)

/** Downloads the game, once: it can't be again until that's over and compared. Meanwhile it's the way to cancel it, unless other games are in the same download. */
@Composable
private fun DownloadButton(g: GameItem, enabled: Boolean, kind: BtnKind = BtnKind.PRIMARY) {
    val romId = g.romId ?: return
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val history by App.jobs.history.collectAsStateWithLifecycle()
    // Read here also with no download yet: what App keeps of them isn't a state, so it's the Jobs changing that shows a new one.
    val known = jobs + history
    val job = App.downloadOf(romId)?.let { id -> known.firstOrNull { it.id == id } }
    val comparing = job != null && awaitingComparison(job, jobs)
    val going = job?.takeIf { it.active() }
    val stops = going != null && !going.cancelling() && App.downloadsOne(going.id)
    val label = when {
        going != null -> if (going.cancelling()) "Cancelling" else if (stops) "Cancel" else "Downloading"
        // Of several, this one may not have made it: the comparison will tell.
        comparing -> if (job?.state == "done" && !job.warning) "Downloaded" else "Comparing"
        else -> "Download"
    }
    // Only where RomM has more than the game.
    val asks = remember(g.rom) { g.rom?.let(Extras::any) == true }
    var choosing by remember(romId) { mutableStateOf(false) }
    // One button throughout, so it keeps the focus as it changes.
    SendOffButton(label, if (stops) Icons.Outlined.Close else Icons.Outlined.CloudDownload, enabled = stops || (enabled && label == "Download"), stops = stops, flies = !stops && !asks, kind = kind) {
        if (stops) App.cancelDownload(going!!.id) else if (asks) choosing = true else App.download(listOf(romId))
    }
    if (choosing) DownloadDialog(g) { choosing = false }
}

/** A transfer's button. Pressed, it flies off to the top bar's busy indicator, unless it only stops one, and comes back saying what's next. */
@Composable
private fun SendOffButton(label: String, icon: ImageVector, enabled: Boolean, stops: Boolean = false, flies: Boolean = !stops, kind: BtnKind = BtnKind.PRIMARY, onClick: () -> Unit) {
    val sendOff = LocalSendOff.current
    var at by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val stopped = remember { object { var at = -1_000L } }
    // Gone while the overlay draws it condensing, then back once the ball has left.
    val shown by animateFloatAsState(if (sendOff.away) 1f else 0f, if (sendOff.away) tween(300) else snap(), label = "sendOff")
    Btn(
        label,
        press@{
            // Not by a second press meant for what it said before: only once it's back, or a moment after stopping one.
            val now = SystemClock.uptimeMillis()
            if (!sendOff.away || shown < 1f || now - stopped.at < 700) return@press
            if (stops) stopped.at = now
            if (flies) at?.takeIf { it.isAttached }?.let { sendOff.send(it.boundsUnclipped(), label, icon, R.brandSolid, busy = App.jobs.active()) }
            onClick()
        },
        Modifier.width(ACTION_WIDTH).graphicsLayer { alpha = shown }.onGloballyPositioned { at = it },
        kind = if (stops) BtnKind.DANGER else kind, icon = icon, enabled = enabled,
    )
}

/** Whether transfer [job] is over but the library doesn't show what it did yet. */
@Composable
internal fun awaitingComparison(job: JobInfo, jobs: List<JobInfo>): Boolean {
    val library by App.library.collectAsStateWithLifecycle()
    val report by App.remote.report.collectAsStateWithLifecycle()
    return job.uncompared(jobs, library.at, report?.at ?: 0)
}

/** Uploads the game, and is then the way to cancel that. */
@Composable
private fun UploadButton(g: GameItem, enabled: Boolean) {
    val path = g.path ?: return
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    var sent by remember(path) { mutableStateOf(App.uploadOf(path)) }
    // A finished Job soon leaves the list, maybe before that comparison is done.
    val history by App.jobs.history.collectAsStateWithLifecycle()
    val job = sent?.let { id -> jobs.firstOrNull { it.id == id } ?: history.firstOrNull { it.id == id } }
    val comparing = job != null && awaitingComparison(job, jobs) && job.state == "done" && !job.warning
    val going = job?.takeIf { it.active() }
    val stops = going != null && !going.cancelling()
    val scanning = rememberAskingToScan()
    // One button throughout, so it keeps the focus as it changes.
    SendOffButton(
        if (stops) "Cancel" else if (going != null) "Cancelling" else if (comparing) "Uploaded" else "Upload", if (stops) Icons.Outlined.Close else Icons.Outlined.FileUpload,
        enabled = stops || (enabled && going == null && !comparing), stops = stops,
    ) { if (stops) App.jobs.cancel(going!!.id) else scanning { sent = App.upload(path) } }
}

/** How long the dial has to rest on a tab for it to open. */
private const val SETTLES = 200L

@Composable
private fun Body(nav: Nav, at: Place, g: GameItem, host: AppActions, chosen: GameTab, warning: ToWarning, onTab: (GameTab) -> Unit) {
    val library by App.library.collectAsStateWithLifecycle()
    val achievements = library.platform(g.platformKey)?.achievements == true
    // A comparison can find that the platform has none after all. The page stays on Overview then, should the next say otherwise.
    LaunchedEffect(achievements) { if (chosen == GameTab.ACHIEVEMENTS && !achievements) onTab(GameTab.OVERVIEW) }
    val tab = if (chosen == GameTab.ACHIEVEMENTS && !achievements) GameTab.OVERVIEW else chosen
    val tabs = GameTab.entries.filter { it != GameTab.ACHIEVEMENTS || achievements }
    val dial = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    var turned by remember { mutableStateOf(false) }
    fun turn(to: GameTab) { turned = true; onTab(to) }
    OnSectionStep { by ->
        tabs.getOrNull(tabs.indexOf(tab) + by)?.let(::turn)
        // What has the focus may go with the tab it's on, and the dial may be scrolled out of sight.
        if (input.inputMode != InputMode.Touch) dial.requestFocus()
    }
    SectionDial(tabs, tab, dial, ::turn)
    Spacer(Modifier.height(12.dp))
    // Each tab keeps its state, such as a note being written, while another is open.
    val kept = rememberSaveableStateHolder()
    val patching = remember(nav, at, g.romId) { g.romId?.let { nav.patching(at, it) } }
    // Turned past, a tab isn't opened: most ask RomM for something.
    var shown by remember { mutableStateOf(tab) }
    LaunchedEffect(tab) { if (turned) delay(SETTLES); turned = false; shown = tab }
    kept.SaveableStateProvider(shown) {
        Column {
            when (shown) {
                GameTab.OVERVIEW -> Overview(nav, g)
                GameTab.FILES -> ExtrasSection(g, host)
                GameTab.SAVES -> Saves(nav, g, warning, host)
                GameTab.SCREENSHOTS -> Screenshots(g, host)
                GameTab.NOTES -> Notes(g)
                GameTab.PATCH -> PatchTab(g, patching, host)
                GameTab.ACHIEVEMENTS -> Achievements(g)
            }
        }
    }
}

@Composable
private fun Overview(nav: Nav, g: GameItem) {
    val r = g.rom
    if (r == null) {
        NotePanel("About", Icons.Outlined.Info, "Upload this game to see its details.")
        return
    }
    r.summary?.takeIf { it.isNotBlank() }?.let {
        Panel {
            Eyebrow("About", icon = Icons.Outlined.Info)
            Spacer(Modifier.height(8.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(12.dp))
    }
    val m = r.metadatum
    val year = m?.firstReleaseDate?.let { DateFormat.getDateInstance(DateFormat.LONG).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(Date(it)) }
    Panel {
        // Without a summary, this is the first.
        if (r.summary.isNullOrBlank()) { Eyebrow("About", icon = Icons.Outlined.Info); Spacer(Modifier.height(16.dp)) }
        BalancedRow(gap = 28.dp, lineGap = 18.dp) {
            Info("Genres", Icons.Outlined.Category, m?.genres.orEmpty())
            Info("Developer", Icons.Outlined.Code, m?.developers.orEmpty())
            Info("Publisher", Icons.Outlined.Business, m?.publishers.orEmpty())
            Info("Released", Icons.Outlined.CalendarMonth, listOfNotNull(year))
            Info("Players", Icons.Outlined.Group, listOfNotNull(m?.playerCount?.takeIf { it.isNotBlank() }))
            Info("Played here", Icons.Outlined.Timer, playedHere(r.id))
            Info("Rating", Icons.Outlined.StarOutline, listOfNotNull(m?.averageRating?.let { "%.0f / 100".format(it) }))
            Info("Regions", Icons.Outlined.Public, r.regions)
            Info("Identified", Icons.Outlined.Verified, listOf(if (r.identified) "Yes" else "No"))
        }
        Spacer(Modifier.height(16.dp))
        Btn(
            if (r.identified) "Change match" else "Match", { nav.go(Screen.Match(g.key), Spot("match")) },
            Modifier.returnFocus(nav, nav.returnKey("match") { listOf("") } != null), kind = if (r.identified) BtnKind.TONAL else BtnKind.PRIMARY, icon = Icons.Outlined.TravelExplore,
        )
    }
}

/** How long and when last game [romId] was played on this device, if that's tracked, and how many screenshots of it went to RomM. */
@Composable
private fun playedHere(romId: Int): List<String> {
    val all by App.plays.state.collectAsStateWithLifecycle()
    // Read again as it changes: it may be of another RomM.
    val plays = remember(all) { App.plays.now() }
    val (ms, last) = plays.of(romId) ?: return emptyList()
    val shots = plays.shots.count { it.romId == romId && it.sent == Sent.YES }
    return listOfNotNull(playedText(ms), agoText(last).replaceFirstChar(Char::uppercase), if (shots == 0) null else if (shots == 1) "1 screenshot" else "$shots screenshots")
}

/** One of RomM's info groups: a small label over its values as tags. */
@Composable
private fun Info(label: String, icon: ImageVector, values: List<String>) {
    if (values.isEmpty()) return
    Column {
        Eyebrow(label, icon = icon)
        Spacer(Modifier.height(8.dp))
        BalancedRow(gap = 6.dp) { values.forEach { Tag(it) } }
    }
}

@Composable
internal fun Fact(label: String, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
        Text(label, color = Tone.muted, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.width(120.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** The save data backed up with an Android game. */
@Composable
private fun AppSaves(pkg: String) {
    val library by App.library.collectAsStateWithLifecycle()
    val copies = remember(library, pkg) { androidCopies(library)[pkg].orEmpty() }
    var error by remember(pkg) { mutableStateOf<String?>(null) }
    // Again as each backup ends.
    val jobs by App.jobs.history.collectAsStateWithLifecycle()
    val ended = jobs.filter { it.label == AppJobs.BACK_UP }.maxOfOrNull { it.endedAt } ?: 0
    val saves by produceState<List<RommSave>?>(null, copies, ended) {
        val got = if (copies.isEmpty()) Result.success(emptyList()) else withContext(Dispatchers.IO) { runCatching { App.androidGames.saves(copies) } }
        error = got.exceptionOrNull()?.said()
        value = got.getOrNull()
    }
    Panel {
        Eyebrow("Saves", icon = Icons.Outlined.Save)
        Spacer(Modifier.height(8.dp))
        FileRows("On RomM", saves?.map { savedAt(it) to sizeText(it.size) }, error ?: "Loading…")
    }
}

/** This game's saves and states, here and on RomM. */
@Composable
private fun Saves(nav: Nav, g: GameItem, warning: ToWarning, host: AppActions) {
    g.pkg?.let { AppSaves(it); return }
    val romId = g.romId
    if (romId == null || !g.hasFile) {
        NotePanel("Saves", Icons.Outlined.Save, if (romId == null) "Upload this game to sync its saves." else "Download this game to sync its saves.")
        return
    }
    val lastSaves by App.saves.state.collectAsStateWithLifecycle()
    val lastStates by App.states.state.collectAsStateWithLifecycle()
    // After signing in elsewhere, the ids in these are another RomM's.
    val saveState = App.saves.ofThisRomm(lastSaves)
    val stateState = App.states.ofThisRomm(lastStates)
    var unreachable by remember(romId) { mutableStateOf(false) }
    val remote by produceState<Pair<List<RommSave>, List<RommState>>?>(null, romId, saveState.at, stateState.at) {
        unreachable = false
        val got = withContext(Dispatchers.IO) { runCatching { App.remote.client().let { it.saves(romId) to it.states(listOf(romId)) } }.getOrNull() }
        unreachable = got == null
        value = got
    }
    val waiting = if (unreachable) "Couldn't reach RomM" else "Loading…"
    val compared by App.remote.report.collectAsStateWithLifecycle()
    var unread by remember(romId) { mutableStateOf<String?>(null) }
    val local by produceState<Pair<List<Pair<String, String>>, List<Pair<String, String>>>?>(null, romId, compared, saveState.at, stateState.at) {
        val report = compared ?: return@produceState
        val got = withContext(Dispatchers.IO) {
            runCatching {
                fun rows(files: List<File>) = files.map { f -> f.name to (saveFacts(f)?.let { (at, size) -> "${sizeText(size)} · ${agoText(at)}" } ?: "") }
                rows(App.saves.scanGame(report, romId).map { it.file }) to rows(App.states.scanGame(report, romId).map { it.file })
            }
        }
        unread = got.exceptionOrNull()?.let { "Couldn't check: ${it.said()}" }
        value = got.getOrNull()
    }
    val looking = unread ?: "Loading…"
    val conflicts = saveState.conflicts.count { it.romId == romId } + stateState.conflicts.count { it.romId == romId }
    if (conflicts > 0) {
        Btn("Settle $conflicts in Saves", { nav.jump(Tab.SAVES) }, kind = BtnKind.PRIMARY, icon = Icons.Outlined.WarningAmber)
        Spacer(Modifier.height(12.dp))
    }
    if (App.saves.waitingIn(saveState).any { it.romId == romId }) {
        WaitingCard("Start this game once, then sync", "RomM has a save, but there's no folder for it here yet.",
            Modifier.onGloballyPositioned { warning.card = it }.focusRequester(warning.focus).focusRing(R.radiusCard).focusable())
        Spacer(Modifier.height(12.dp))
    }
    // Those of the platforms whose saves are folders can't be picked as a file.
    val adds = remember(g.platformKey) { FolderSaves.platformOf(App.library.value.platform(g.platformKey)?.slug.orEmpty()) == null }
    val add = rememberAdding(host, g.platformKey, g, AddKind.SAVE)
    Panel {
        PanelHead("Saves", Icons.Outlined.Save) { if (adds) IconBtn(Icons.Outlined.Add, "Add a save", add) }
        Spacer(Modifier.height(if (adds) 12.dp else 8.dp))
        FileRows("Here", local?.first, looking)
        Spacer(Modifier.height(10.dp))
        FileRows("On RomM", remote?.first?.sortedByDescending { it.updatedAt }?.map { s -> savedName(s.fileName, s.emulator) to listOfNotNull(savedBy(s.emulator), sizeText(s.size), when (val t = SaveSync.parseTime(s.updatedAt)) { null -> null; else -> agoText(t) }).joinToString(" · ") }, waiting)
    }
    Spacer(Modifier.height(12.dp))
    Panel {
        Eyebrow("Save states", icon = Icons.Outlined.Bookmarks)
        Spacer(Modifier.height(8.dp))
        FileRows("Here", local?.second, looking)
        Spacer(Modifier.height(10.dp))
        FileRows("On RomM", remote?.second?.sortedByDescending { it.updatedAt }?.map { s -> savedName(s.fileName, s.emulator) to listOfNotNull(savedBy(s.emulator), sizeText(s.size), SaveSync.parseTime(s.updatedAt)?.let { agoText(it) }).joinToString(" · ") }, waiting)
    }
}

/** The files of a game that is a folder, under its other facts. */
@Composable
internal fun FileList(files: List<Pair<String, String>>) {
    if (files.isEmpty()) return
    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = R.border)
    files.forEach { (name, size) -> FileRow(name, size) }
}

@Composable
private fun FileRow(name: String, detail: String) {
    // What's said of it goes under a name too long to share the line, rather than squeezing it.
    FlowRow(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(end = 12.dp))
        if (detail.isNotEmpty()) Muted(detail)
    }
}

@Composable
private fun FileRows(label: String, rows: List<Pair<String, String>>?, waiting: String) {
    Text(label, style = MaterialTheme.typography.labelLarge, color = Tone.muted)
    when {
        rows == null -> Muted(waiting)
        rows.isEmpty() -> Muted("None")
        else -> rows.forEach { (name, detail) -> FileRow(name, detail) }
    }
    Spacer(Modifier.height(8.dp))
}

/** The year of a release date, which RomM keeps as midnight in UTC. */
internal fun year(ms: Long): String = java.time.Instant.ofEpochMilli(ms).atZone(java.time.ZoneOffset.UTC).year.toString()
