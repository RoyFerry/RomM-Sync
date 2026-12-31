package app.rommsync.ui

import androidx.compose.foundation.selection.selectableGroup
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Android
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.said
import app.rommsync.romm.RommSave
import app.rommsync.data.AndroidBackups
import app.rommsync.data.AndroidNames
import app.rommsync.data.App
import app.rommsync.data.BackedUpApp
import app.rommsync.data.InstalledApp
import app.rommsync.data.GameItem
import app.rommsync.data.Library
import androidx.compose.foundation.layout.Box
import app.rommsync.data.PServer
import app.rommsync.data.RootShell
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An app here, or backed up on RomM, or both. [copies] are RomM's, newest first. */
internal data class AndroidItem(val pkg: String, val title: String, val app: InstalledApp?, val copies: List<BackedUpApp>) {
    val current: Boolean get() = app != null && copies.any { it.version == AndroidNames.version(app) }
}

/** RomM's copies of Android games by package, newest first. */
internal fun androidCopies(library: Library): Map<String, List<BackedUpApp>> =
    library.platforms.firstOrNull { it.slug == AndroidBackups.ANDROID }?.let { library.everyGameOf(it.key) }.orEmpty()
        .mapNotNull { g -> g.rom?.takeIf { it.hasGame }?.let(AndroidNames::parse) }.groupBy { it.pkg }.mapValues { (_, l) -> l.sortedByDescending { it.rom.id } }

/** Backs up apps by their packages, once RomM has let the app do what that takes. */
@Composable
internal fun rememberBackingUp(): (List<String>) -> Unit {
    val library by App.library.collectAsStateWithLifecycle()
    val scanning = rememberAskingToScan()
    val adding = rememberAsking("platforms.write", "RomM has no Android platform yet. Adding it needs an admin's approval.", regardless = false)
    var asking by remember { mutableStateOf<List<String>?>(null) }
    fun send(pkgs: List<String>) {
        val go = { scanning { App.androidGames.backUp(pkgs) } }
        if (library.at > 0 && library.platforms.none { it.slug == AndroidBackups.ANDROID }) adding(go) else go()
    }
    val rootHere by produceState<Boolean?>(null) { value = withContext(Dispatchers.IO) { RootShell.present() } }
    asking?.let { pkgs -> AskForRoot({ asking = null }) { asking = null; send(pkgs) } }
    // Asked before the first backup: most games' saves are out of reach without it, which is a bad thing to learn afterwards.
    return { pkgs -> if (!App.settings.androidRoot.value && !App.settings.androidRootAsked && (rootHere ?: RootShell.present())) asking = pkgs else send(pkgs) }
}

/** Asks whether games' private data may be backed up too, with root. [go] goes on, either way. */
@Composable
private fun AskForRoot(onDismiss: () -> Unit, go: () -> Unit) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scroll = rememberScrollState()
    CompositionLocalProvider(LocalFocusSpots provides null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            modifier = Modifier.dialogScroll(scroll),
            title = { Text("Include private save data?") },
            text = {
                Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
                    Muted("Most games' saves need root to back up. They can include sign-ins, so mind who can use your RomM account.")
                    Spacer(Modifier.height(8.dp))
                    Muted("You can change this later on the Android platform's page.")
                    error?.let { Spacer(Modifier.height(8.dp)); Muted(it, color = MaterialTheme.colorScheme.error) }
                }
            },
            confirmButton = {
                Btn(if (busy) "Asking…" else "Use root", {
                    busy = true
                    error = null
                    scope.launch {
                        error = turnOnRoot()
                        busy = false
                        if (error == null) go()
                    }
                }, kind = BtnKind.PRIMARY, enabled = !busy)
            },
            dismissButton = { Btn("Without it", { App.settings.androidRootAsked = true; go() }, kind = BtnKind.TEXT, enabled = !busy) },
        )
    }
}

/** Turns root on if it's given. Returns why it wasn't. */
private suspend fun turnOnRoot(): String? {
    if (withContext(Dispatchers.IO) { App.root().granted() }) { App.settings.setAndroidRoot(true); return null }
    return if (withContext(Dispatchers.IO) { PServer.present() }) "No answer from the root service. Restart the device and try again." else "Root denied. Allow RomM Sync in your root app."
}

/** Asks before [games] are backed up. */
@Composable
internal fun ConfirmBackUp(games: List<InstalledApp>, copies: Map<String, List<BackedUpApp>>, backUp: (List<String>) -> Unit, onDismiss: () -> Unit) {
    if (games.isEmpty()) { LaunchedEffect(Unit) { onDismiss() }; return }
    val new = games.filter { a -> copies[a.pkg].orEmpty().none { it.version == AndroidNames.version(a) } }
    Confirm(
        "Back up ${games.size} ${if (games.size == 1) "game" else "games"}?",
        (if (new.isEmpty()) "RomM has ${if (games.size == 1) "this version" else "these versions"}, so only saves are sent." else "Uploads ${new.size} ${if (new.size == 1) "game" else "games"} (${sizeText(new.sumOf { it.size })}) and any reachable saves.") + " Close the ${if (games.size == 1) "game" else "games"} first.",
        "Back up", { backUp(games.map { it.pkg }) }, onDismiss,
    )
}

/** Whether a game's cover is its app's icon, for want of one from RomM. */
internal val GameItem.appArt: Boolean get() = cover == null && installed != null

/** The last icons shown, so they're there at once when scrolled back to. */
private val icons = android.util.LruCache<String, ImageBitmap>(60)

/** Lets go of them, as the app is out of sight or short of memory. */
internal fun forgetIcons() = icons.evictAll()

@Composable
internal fun AppIcon(app: InstalledApp, modifier: Modifier) {
    val key = "${app.pkg}|${app.versionCode}"
    val icon by produceState(icons.get(key), key) {
        value = icons.get(key) ?: withContext(Dispatchers.IO) { runCatching { App.context.packageManager.getApplicationIcon(app.pkg).toBitmap(192, 192).asImageBitmap() }.getOrNull() }?.also { icons.put(key, it) }
    }
    Box(modifier) { icon?.let { Image(it, null, Modifier.fillMaxSize()) } }
}

/** The Android games installed here and those backed up on RomM, to back up and bring back. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AndroidScreen(compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val library by App.library.collectAsStateWithLifecycle()
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val history by App.jobs.history.collectAsStateWithLifecycle()
    val rooted by App.settings.androidRoot.collectAsStateWithLifecycle()
    val known = jobs + history
    var looks by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { looks++; onPauseOrDispose {} }
    val apps by App.apps.collectAsStateWithLifecycle()
    val reach by produceState<Boolean?>(null, looks) { value = withContext(Dispatchers.IO) { App.device.reachesShared() } }
    val obb by produceState(true, looks) { value = withContext(Dispatchers.IO) { App.device.reachesObb() } }
    /** Whether the device's maker gives root, and whether anything does. */
    val root by produceState(false to false) { value = withContext(Dispatchers.IO) { PServer.present() to RootShell.present() } }
    var all by remember { mutableStateOf(false) }
    var restoring by remember { mutableStateOf<AndroidItem?>(null) }
    var confirmAll by remember { mutableStateOf(false) }
    var rootError by remember { mutableStateOf<String?>(null) }
    var asking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    val copies = remember(library) { androidCopies(library) }
    val items = remember(apps, copies, all) {
        val here = apps.orEmpty().filter { all || it.isGame || it.pkg in copies }.map { AndroidItem(it.pkg, it.label, it, copies[it.pkg].orEmpty()) }
        val installed = apps.orEmpty().map { it.pkg }.toSet()
        here + copies.filterKeys { it !in installed }.map { (p, l) -> AndroidItem(p, l.first().rom.gameAlone().fsName.substringBefore(" (v").substringBefore(" ["), null, l) }.sortedBy { it.title.lowercase() }
    }

    val backUp = rememberBackingUp()
    val last by App.androidGames.last.collectAsStateWithLifecycle()
    fun jobOf(i: AndroidItem) = last[i.pkg]?.let { id -> known.firstOrNull { it.id == id } }

    val list = rememberLazyListState()
    val pad = pagePad(compact)
    ToTopOnLeavingUp { list.animateScrollToItem(0) }
    LazyColumn(
        Modifier.fillMaxSize().fadeTop(list).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp), list,
        contentPadding = PaddingValues(pad, 8.dp, pad, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("about") {
            Panel {
                Muted("Back up installed games and their saves to RomM.")
                Spacer(Modifier.height(12.dp))
                Eyebrow("Save data")
                Spacer(Modifier.height(4.dp))
                Muted(
                    when {
                        rooted -> "All save data, using root. It can include sign-ins, so mind who can use your RomM account."
                        reach == true -> "Only saves in Android/data. The rest needs root."
                        reach == false -> "Games only. Saves need root."
                        else -> "Checking what can be reached…"
                    },
                )
                if (!obb) { Spacer(Modifier.height(8.dp)); Muted("To include expansion files (OBB), allow installing apps.") }
                if (!rooted && root.first) { Spacer(Modifier.height(8.dp)); Muted("Root works here without a root app (pserver).") }
                rootError?.let { Spacer(Modifier.height(8.dp)); Muted(it, color = MaterialTheme.colorScheme.error) }
                Spacer(Modifier.height(12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val games = apps.orEmpty().filter { it.isGame }
                    Btn("Back up all games", { confirmAll = true }, kind = BtnKind.PRIMARY, icon = Icons.Outlined.FileUpload, enabled = games.isNotEmpty() && library.at > 0 && known.none { it.label == AppJobs.BACK_UP && it.active() })
                    Btn(if (all) "Show games only" else "Show all apps", { all = !all }, kind = BtnKind.OUTLINED)
                    if (!obb) Btn("Allow installing", ::allowInstalling, kind = BtnKind.OUTLINED)
                    if (rooted) Btn("Stop using root", { App.settings.setAndroidRoot(false) }, kind = BtnKind.OUTLINED)
                    else if (root.second) Btn(if (asking) "Asking…" else "Use root", {
                        asking = true
                        rootError = null
                        scope.launch {
                            rootError = turnOnRoot()
                            asking = false
                        }
                    }, kind = BtnKind.OUTLINED, enabled = !asking)
                }
                if (library.at == 0L) { Spacer(Modifier.height(8.dp)); Muted("Compare with RomM first.") }
            }
        }
        if (apps == null) item("looking") { Muted("Looking for installed games…") }
        if (apps != null && items.isEmpty()) item("none") { Panel { Muted("No games found. Try showing all apps.") } }
        items(items, key = { it.pkg }) { i -> AndroidRow(i, jobOf(i), jobs, library.at > 0, { backUp(listOf(i.pkg)) }, { restoring = i }) }
    }
    if (confirmAll) ConfirmBackUp(apps.orEmpty().filter { it.isGame }, copies, backUp) { confirmAll = false }
    restoring?.let { i -> RestoreDialog(i) { restoring = null } }
}

/** Opens Android's setting that lets this app install others, or the app's settings where there's no page for it. */
internal fun allowInstalling() {
    val context = App.context
    for (page in listOf(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Settings.ACTION_APPLICATION_DETAILS_SETTINGS)) {
        if (runCatching { context.startActivity(Intent(page, Uri.parse("package:${context.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AndroidRow(i: AndroidItem, job: JobInfo?, jobs: List<JobInfo>, compared: Boolean, onBackUp: () -> Unit, onRestore: () -> Unit) {
    val going = job?.takeIf { it.active() }
    Panel(padding = 16) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (i.app != null) AppIcon(i.app, Modifier.size(48.dp)) else IconBadge(Icons.Outlined.Android)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(i.title, style = MaterialTheme.typography.titleMedium)
                Muted(i.app?.let { "${it.version} · ${sizeText(it.size)}" } ?: i.copies.first().let { listOfNotNull(it.version, sizeText(it.rom.size)).joinToString(" · ") })
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (!compared && i.app != null) Unit
                    else if (i.app != null && i.copies.isNotEmpty() && !i.current) Tag("RomM has another version", R.warning, Icons.Outlined.WarningAmber)
                    else WhereTag(here = i.app != null, there = i.copies.isNotEmpty(), differs = false)
                }
            }
            Spacer(Modifier.width(12.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (going != null) Btn(if (going.cancelling()) "Cancelling" else "Cancel", { App.jobs.cancel(going.id) }, kind = BtnKind.DANGER, icon = Icons.Outlined.Close, enabled = !going.cancelling())
                else {
                    if (i.copies.isNotEmpty()) Btn(if (i.app == null) "Install" else "Restore", onRestore, kind = if (i.app == null) BtnKind.PRIMARY else BtnKind.OUTLINED, icon = if (i.app == null) Icons.Outlined.CloudDownload else Icons.Outlined.Restore)
                    if (i.app != null) Btn("Back up", onBackUp, kind = if (i.current) BtnKind.TONAL else BtnKind.PRIMARY, icon = Icons.Outlined.FileUpload, enabled = compared)
                }
            }
        }
        if (going != null) {
            Spacer(Modifier.height(12.dp))
            activityNow(going, jobs)?.let { Muted(it) }
            if (going.state == "running") { Spacer(Modifier.height(8.dp)); Progress(if (going.total > 0) going.done.toFloat() / going.total else null) }
        } else job?.let(::activityOutcome)?.let {
            Spacer(Modifier.height(8.dp))
            Muted(it, color = if (job.state == "failed") MaterialTheme.colorScheme.error else if (job.warning) R.warning else Tone.muted)
        }
    }
}

/** Which version to install, if any, and which save to put back. RomM's copy [romId] comes first, if given. */
@Composable
internal fun RestoreDialog(i: AndroidItem, romId: Int? = null, onDismiss: () -> Unit) {
    val context = App.context
    var error by remember { mutableStateOf<String?>(null) }
    val saves by produceState<List<RommSave>?>(null, i.pkg) {
        value = withContext(Dispatchers.IO) { runCatching { App.androidGames.saves(i.copies) }.onFailure { error = it.said() }.getOrDefault(emptyList()) }
    }
    // The same version can be there twice, first sent without its expansion files: the newest has them.
    val versions = remember(i) { i.copies.sortedByDescending { it.rom.id == romId }.distinctBy { it.version }.take(4) }
    // Installing is what's wanted where it isn't; where it is, its save.
    var install by remember(i.app == null) { mutableStateOf(if (i.app == null) versions.firstOrNull() else null) }
    var chosen by remember { mutableStateOf<RommSave?>(null) }
    var picked by remember { mutableStateOf(false) }
    val save = if (picked) chosen else saves?.firstOrNull()
    var mayInstall by remember { mutableStateOf(context.packageManager.canRequestPackageInstalls()) }
    LifecycleResumeEffect(Unit) { mayInstall = context.packageManager.canRequestPackageInstalls(); onPauseOrDispose {} }
    val needsLeave = install != null && !mayInstall
    CompositionLocalProvider(LocalFocusSpots provides null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(if (i.app == null) "Install ${i.title}?" else "Restore ${i.title}?") },
            text = {
                val scroll = rememberScrollState()
                Column(Modifier.fillMaxWidth().dpadScroll(scroll).verticalScroll(scroll)) {
                    if (i.app != null || versions.size > 1) {
                        Eyebrow("Game")
                        Spacer(Modifier.height(8.dp))
                        Column(Modifier.selectableGroup()) {
                            if (i.app != null) PickRow("As it is", i.app.version, install == null) { install = null }
                            versions.forEach { v -> PickRow("${v.version ?: v.rom.id}", sizeText(v.rom.size), install == v) { install = v } }
                        }
                        Spacer(Modifier.height(16.dp))
                    }
                    Eyebrow("Save data")
                    Spacer(Modifier.height(8.dp))
                    val found = saves
                    when {
                        found == null -> Muted("Looking…")
                        found.isEmpty() -> Muted(error ?: "RomM has none for this game.", color = if (error != null) MaterialTheme.colorScheme.error else Tone.muted)
                        else -> {
                            Column(Modifier.selectableGroup()) {
                                PickRow("None", "", save == null) { chosen = null; picked = true }
                                found.take(5).forEach { s -> PickRow(savedAt(s), sizeText(s.size), save == s) { chosen = s; picked = true } }
                            }
                            Spacer(Modifier.height(8.dp))
                            if (save != null) Muted(if (i.app != null) "Replaces the data here, which is first copied to RomM Sync/Backups. Close the game first." else "If the save doesn't restore, open the game once, close it and try again.")
                        }
                    }
                    if (needsLeave) { Spacer(Modifier.height(16.dp)); Muted("Allow RomM Sync to install apps first. If the app closes, open it again.") }
                }
            },
            confirmButton = {
                if (needsLeave) Btn("Allow installing", ::allowInstalling, kind = BtnKind.PRIMARY)
                else Btn(if (i.app == null) "Install" else "Restore", { App.androidGames.restore(i.pkg, i.title, install, save); onDismiss() }, kind = BtnKind.PRIMARY, enabled = saves != null && (install != null || save != null))
            },
            dismissButton = { Btn("Cancel", onDismiss, kind = BtnKind.TEXT) },
        )
    }
}

internal fun savedAt(s: RommSave): String = runCatching {
    java.time.OffsetDateTime.parse(s.updatedAt).atZoneSameInstant(java.time.ZoneId.systemDefault()).format(java.time.format.DateTimeFormatter.ofPattern("d MMM HH:mm"))
}.getOrDefault("Save ${s.id}")
