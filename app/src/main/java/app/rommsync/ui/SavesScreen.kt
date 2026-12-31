package app.rommsync.ui

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Slider
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Preview
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.romm.AppFolders
import app.rommsync.romm.SaveReport
import app.rommsync.romm.RommJobs
import app.rommsync.romm.SaveSync
import app.rommsync.romm.StateSync
import app.rommsync.romm.UnmatchedSave
import app.rommsync.romm.WaitingSave
import app.rommsync.data.App
import app.rommsync.data.FolderPlatforms
import app.rommsync.data.GameItem
import app.rommsync.data.saveFacts
import app.rommsync.data.saveKind
import app.rommsync.data.savedBy

/** What opened Settings from the Saves page, which starts it at the save folders. */
internal const val SAVE_SETTINGS = "saveSettings"

/** How many cards, and how many lines, of a list are shown at first. */
private const val FEW = 10
private const val MANY = 50

@Composable
fun SavesScreen(nav: Nav, compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val lastSaves by App.saves.state.collectAsStateWithLifecycle()
    val lastStates by App.states.state.collectAsStateWithLifecycle()
    // After signing in elsewhere, what the last sync said was of another RomM or account.
    val saves = App.saves.ofThisRomm(lastSaves)
    val states = App.states.ofThisRomm(lastStates)
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    var auto by remember { mutableStateOf(App.settings.saveSyncAuto) }
    var withStates by remember { mutableStateOf(App.settings.stateSyncOn) }
    val running = jobs.firstOrNull { it.label in setOf(SaveSync.LABEL, StateSync.LABEL, RommJobs.PREVIEW_SYNC) && it.state in setOf("waiting", "running") }
    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    Column(Modifier.fillMaxSize().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        val library by App.library.collectAsStateWithLifecycle()
        // Syncing knows games by their files.
        val titles = remember(library) { library.games.mapNotNull { g -> g.rom?.let { it.fsName to g.title } }.toMap() }
        val conflicts = saves.conflicts.size + states.conflicts.size
        /** Whether one of [game]'s conflicts is being settled: a second press would only fail. */
        fun settling(label: String, game: String) = jobs.any { it.label == label && it.subject == game && it.active() }
        if (conflicts > 0) {
            SectionTitle("To settle", icon = Icons.Outlined.WarningAmber, count = conflicts)
            Few(saves.conflicts, FEW, { it.id }) { c, m ->
                ConflictCard(m, saves.at, library.game("r${c.romId}")?.title ?: c.game, saveKind(c.emulator, c.slot), c.reason, c.localPath, c.serverUpdatedAt, settling(RommJobs.SETTLE_SAVE, c.game), null, { App.saves.keepDevice(c.id) }, { App.saves.keepRomm(c.id) })
            }
            Few(states.conflicts, FEW, { it.id }) { c, m ->
                ConflictCard(m, states.at, library.game("r${c.romId}")?.title ?: c.game, "Save state · ${java.io.File(c.localPath).name}", c.reason, c.localPath, c.serverUpdatedAt, settling(RommJobs.SETTLE_STATE, c.game), "RomM's copy will be lost.", { App.states.keepDevice(c.id) }, { App.states.keepRomm(c.id) })
            }
        }

        // One deleted from the device since the sync has nothing to start.
        val waiting = App.saves.waitingIn(saves).map { it to library.game("r${it.romId}") }.filter { (_, g) -> g?.hasFile == true || library.at == 0L }
        if (waiting.isNotEmpty()) WaitingGames(waiting, nav)

        // Read off the main thread, again after each sync.
        val folders by produceState(emptyList<String>() to emptyList<String>(), saves.at, states.at) {
            value = withContext(Dispatchers.IO) { App.saves.folders().map { it.path } to App.states.folders().map { it.path } }
        }
        val platforms = remember(library, saves.records, saves.server) {
            val s = App.settings
            FolderPlatforms.synced(library, saves.records.values.map { it.romId }.toSet(), s.platformFolders(false), s.saveFolders().any { !it.name.equals("states", true) }, s.appFolders(), states = false)
        }
        val statePlatforms = remember(library, states.records, states.server) {
            val s = App.settings
            FolderPlatforms.synced(library, states.records.values.map { it.romId }.toSet(), s.platformFolders(true), s.stateFolders().isNotEmpty(), AppFolders(), states = true)
        }
        val savesSummary: @Composable () -> Unit = {
            SyncSummary("Saves", Icons.Outlined.Save, saves.at, saves.report, saves.unmatched, folders.first, platforms, App.settings.run { saveFolders().isNotEmpty() || platformFolders(false).any { it.value.isNotEmpty() } || appFolders().chosen.isNotEmpty() })
        }
        val statesSummary: @Composable () -> Unit = {
            if (withStates) SyncSummary("Save states", Icons.Outlined.Bookmarks, states.at, states.report, states.unmatched, folders.second, statePlatforms, App.settings.run { stateFolders().isNotEmpty() || platformFolders(true).any { it.value.isNotEmpty() } })
        }
        // What went wrong comes before the settings: Home's "See why" leads here.
        val savesFailed = (saves.report?.failed ?: 0) > 0
        val statesFailed = (states.report?.failed ?: 0) > 0
        if (savesFailed) savesSummary()
        if (statesFailed) statesSummary()

        Panel {
            PanelTitle("Save sync", Icons.Outlined.CloudSync)
            Spacer(Modifier.height(12.dp))
            if (running != null) {
                Muted(activityNow(running, jobs) ?: activityTitle(running))
                Spacer(Modifier.height(8.dp))
                Progress(if (running.total > 0) running.done.toFloat() / running.total else null)
                Spacer(Modifier.height(16.dp))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                // Coming back from the last game that waited, there's no row left to take the focus.
                Btn("Sync now", { App.syncAll() }, Modifier.returnFocus(nav, nav.returning?.place == "waiting" && waiting.none { it.second != null }), kind = BtnKind.PRIMARY, icon = Icons.Outlined.CloudSync, enabled = running == null)
                Btn("Preview", { App.saves.preview() }, kind = BtnKind.TONAL, icon = Icons.Outlined.Preview, enabled = running == null)
            }
            Spacer(Modifier.height(12.dp))
            SwitchRow("Sync automatically", "Starts after your first sync. Also syncs when you open the app.", auto) { auto = it; App.settings.saveSyncAuto = it }
            if (auto) AutoSyncOptions()
            SwitchRow("Sync save states too", "RetroArch .state files", withStates) { withStates = it; App.settings.stateSyncOn = it }
            val syncthing by produceState(emptyList<String>()) { value = withContext(Dispatchers.IO) { App.saves.syncthingFolders() } }
            if (syncthing.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Tag("Syncthing also syncs ${syncthing.joinToString()}, which can undo changes", R.warning, Icons.Outlined.WarningAmber)
            }
            var how by rememberSaveable { mutableStateOf(false) }
            Spacer(Modifier.height(8.dp))
            Expander("How it works", how) { how = !how }
            if (how) {
                Muted(
                    "Saves are matched to games by name or game ID. The newest one wins, but if both sides changed, you choose. Replaced saves are backed up to ${App.backups.path}.",
                )
            }
        }

        if (!savesFailed) savesSummary()
        if (!statesFailed) statesSummary()

        // A sync since has done what the preview listed.
        saves.preview?.takeIf { saves.previewAt > saves.at }?.let { plan ->
            Panel {
                PanelTitle("Preview, ${agoText(saves.previewAt)}", Icons.Outlined.Preview)
                Spacer(Modifier.height(12.dp))
                val acting = plan.filter { it.action != "no_op" }
                if (acting.isEmpty()) Muted("Nothing to sync.")
                Few(acting.withIndex().toList(), MANY, { it.index }) { (_, p), m ->
                    Row(m.fillMaxWidth().focusRing(R.radiusChip, gap = 1.dp).focusable().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Tag(actionLabel(p.action), if (p.action == "conflict") R.warning else MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f).padding(start = 12.dp)) {
                            Text(titles[p.game] ?: p.game, style = MaterialTheme.typography.bodyMedium)
                            val detail = listOfNotNull(savedBy(p.emulator), p.reason.takeIf { it.isNotBlank() }).joinToString(" · ")
                            if (detail.isNotEmpty()) Muted(detail, maxLines = 2)
                        }
                    }
                }
            }
        }

        val back = nav.returnKey(SAVE_SETTINGS) { listOf("") } != null
        Btn("Folder settings", { nav.go(Screen.Settings, Spot(SAVE_SETTINGS)) }, Modifier.returnFocus(nav, back), icon = Icons.Outlined.Settings)
    }
}

/** How far apart scheduled syncs can be, in minutes. Android allows no less than 15. */
private val SCHEDULES = listOf(0 to "Off", 15 to "15 min", 30 to "30 min", 60 to "Hourly", 180 to "3 hours", 360 to "6 hours", 720 to "12 hours", 1440 to "Daily")

/** When saves sync by themselves: as they change, and on a schedule. */
@Composable
private fun AutoSyncOptions() {
    val onChange by App.settings.syncOnChange.collectAsStateWithLifecycle()
    val every by App.settings.syncEvery.collectAsStateWithLifecycle()
    SwitchRow(
        "Sync when a save changes", "Here or on RomM. Keeps a notification showing.", onChange,
    ) { App.settings.setSyncOnChange(it) }
    Spacer(Modifier.height(8.dp))
    ScheduleSlider(every) { App.settings.setSyncEvery(it) }
    Spacer(Modifier.height(8.dp))
}

/** A slider over [SCHEDULES]. What it's dragged to is only set once it's let go. With the D-pad, Left and Right move it and Up and Down go on past it. */
@Composable
private fun ScheduleSlider(every: Int, onChange: (Int) -> Unit) {
    // Only this changes it, so what's shown leads and quick presses each count.
    var at by remember { mutableFloatStateOf(SCHEDULES.indexOfFirst { it.first == every }.coerceAtLeast(0).toFloat()) }
    val label = SCHEDULES[at.roundToInt()].let { (_, label) -> if (label[0].isDigit()) "Every $label" else label }
    val focus = LocalFocusManager.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Scheduled sync", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
    }
    Muted("Runs with the screen off. Android may delay it.")
    Slider(
        at, { at = it },
        Modifier.fillMaxWidth().padding(top = 10.dp).focusRing(R.radiusMd)
            .semantics { contentDescription = "Scheduled sync"; stateDescription = label }
            .onPreviewKeyEvent { e ->
                val down = e.type == KeyEventType.KeyDown
                fun step(by: Int) { val to = at.roundToInt() + by; SCHEDULES.getOrNull(to)?.let { at = to.toFloat(); onChange(it.first) } }
                when (e.key) {
                    // From its start, Left goes on to the tabs, but not by being held on the way there.
                    Key.DirectionLeft -> {
                        if (down) if (at.roundToInt() > 0) step(-1) else if (e.nativeKeyEvent.repeatCount == 0) focus.moveFocus(FocusDirection.Left)
                        true
                    }
                    Key.DirectionRight -> { if (down) step(1); true }
                    Key.DirectionUp -> { if (down) focus.moveFocus(FocusDirection.Up); true }
                    Key.DirectionDown -> { if (down) focus.moveFocus(FocusDirection.Down); true }
                    else -> false
                }
            },
        onValueChangeFinished = { onChange(SCHEDULES[at.roundToInt()].first) },
        valueRange = 0f..SCHEDULES.lastIndex.toFloat(), steps = SCHEDULES.size - 2,
    )
}

private fun actionLabel(a: String) = when (a) {
    "upload" -> "Send to RomM"
    "download" -> "Bring here"
    "delete" -> "Remove here"
    "conflict" -> "Conflict"
    "keep" -> "Keep here"
    else -> a
}

@Composable
private fun ConflictCard(modifier: Modifier, syncedAt: Long, game: String, what: String, reason: String, path: String?, serverAt: String?, settling: Boolean, warning: String?, keepHere: () -> Unit, keepRomm: () -> Unit) {
    var asking by remember { mutableStateOf(false) }
    if (asking) Confirm("Replace RomM's copy?", "This device's copy replaces it. ${warning.orEmpty()}", "Replace", keepHere, { asking = false }, danger = true)
    Panel(modifier, tint = R.warning) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.WarningAmber, R.warning)
            Column(Modifier.padding(start = 12.dp)) {
                Text(game, style = MaterialTheme.typography.titleMedium)
                Muted(what)
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(reason, style = MaterialTheme.typography.bodyMedium)
        path?.let { p ->
            // Blank until it's been read, so the row is there from the start.
            val here by produceState("", p, reason, serverAt, syncedAt) {
                value = withContext(Dispatchers.IO) {
                    val f = java.io.File(p)
                    saveFacts(f)?.let { (at, _) -> "changed ${agoText(at)}" } ?: if (f.exists()) "unreadable" else "not here yet"
                }
            }
            Muted("Here: $here")
        }
        serverAt?.let { s -> SaveSync.parseTime(s)?.let { Muted("RomM: changed ${agoText(it)}") } }
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Btn("Keep this device's", { if (warning != null) asking = true else keepHere() }, kind = BtnKind.PRIMARY, enabled = !settling, icon = Icons.Outlined.PhoneAndroid)
            Btn("Keep RomM's", keepRomm, kind = BtnKind.TONAL, enabled = !settling, icon = Icons.Outlined.CloudSync)
        }
    }
}

/** That a game has to be started before its save can come from RomM, with [games] under it where it's about several. */
@Composable
internal fun WaitingCard(title: String, text: String, modifier: Modifier = Modifier, games: @Composable ColumnScope.() -> Unit = {}) {
    Panel(modifier, tint = R.warning) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Outlined.WarningAmber, R.warning)
            Column(Modifier.padding(start = 12.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Muted(text)
            }
        }
        games()
    }
}

/** The games to start once, each leading to its page. */
@Composable
private fun WaitingGames(waiting: List<Pair<WaitingSave, GameItem?>>, nav: Nav) {
    val library by App.library.collectAsStateWithLifecycle()
    val keys = waiting.mapNotNull { it.second?.key }
    val back = nav.returnKey("waiting") { keys }
    WaitingCard(
        if (waiting.size == 1) "Start this game once, then sync" else "Start these ${waiting.size} games once, then sync",
        if (waiting.size == 1) "RomM has a save, but there's no folder for it here yet." else "RomM has their saves, but there are no folders for them here yet.",
    ) {
        Spacer(Modifier.height(8.dp))
        waiting.forEach { (w, g) -> key(w.romId) {
            val open = if (g == null) Modifier else Modifier.returnFocus(nav, back == g.key).pressable(R.radiusMd) { nav.go(Screen.Game(g.key), Spot("waiting", g.key, keys.indexOf(g.key))) }
            Row(Modifier.fillMaxWidth().then(open).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (g != null) {
                    Cover(g.cover, "", Modifier.height(56.dp).aspectRatio(CoverShapes.of(g.platformKey)), platformKey = g.platformKey)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    Text(g?.title ?: w.game, style = MaterialTheme.typography.bodyLarge)
                    g?.let { library.platform(it.platformKey) }?.let { Muted(it.name) }
                }
                if (g != null) Icon(Icons.Outlined.ChevronRight, null, tint = Tone.muted)
            }
        } }
    }
}

/** A line that shows more under it when pressed. */
@Composable
private fun Expander(text: String, open: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().pressable(R.radiusMd, onClick = onClick).heightIn(min = 48.dp).padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
        Icon(if (open) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, if (open) "Show less" else "Show more")
    }
}

/** How the last sync went, and what it's of. [set] is whether any folder is, also one that's missing or an emulator's with a folder per game. */
@Composable
private fun SyncSummary(title: String, icon: ImageVector, at: Long, report: SaveReport?, unmatched: List<UnmatchedSave>, folders: List<String>, platforms: List<String>, set: Boolean) {
    var open by remember { mutableStateOf(false) }
    Panel {
        PanelTitle(title, icon)
        Spacer(Modifier.height(12.dp))
        Muted(if (at > 0) "Last synced ${agoText(at)}" + (report?.let { ": ${it.summary()}" } ?: "") else "Not synced yet")
        // Takes the focus, so that the D-pad stops here rather than scrolling past to the first button.
        report?.errors?.take(5)?.takeIf { it.isNotEmpty() }?.let { errors ->
            Column(Modifier.fillMaxWidth().focusRing(R.radiusChip, gap = 3.dp).focusable()) { errors.forEach { Muted(it, color = MaterialTheme.colorScheme.error) } }
        }
        Spacer(Modifier.height(8.dp))
        if (platforms.isNotEmpty()) Muted("Platforms: ${platforms.joinToString()}")
        if (folders.isNotEmpty()) Muted("Folders: ${folders.joinToString()}") else if (!set) Muted("No folders: add them in Settings.")
        if (unmatched.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Expander("${unmatched.size} unmatched", open) { open = !open }
            if (open) Few(unmatched, MANY, { it.path }) { u, m ->
                // Each takes the focus, so the D-pad goes through the list rather than past it.
                Column(m.fillMaxWidth().focusRing(R.radiusChip, gap = 1.dp).focusable().padding(vertical = 4.dp)) {
                    Text(java.io.File(u.path).name, style = MaterialTheme.typography.bodyMedium)
                    Muted(u.reason, maxLines = 2)
                }
            }
        }
    }
}
