package app.rommsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmarks
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.FolderPlatforms
import app.rommsync.romm.AppFolders
import app.rommsync.romm.FolderApp
import app.rommsync.romm.FolderSaves
import app.rommsync.romm.SaveSync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private const val AUTO = "auto"
private const val PICKED = "picked"
private const val OFF = "off"

/** Where the saves (or, with [states], the save states) of each platform are. */
@Composable
fun FoldersScreen(states: Boolean, actions: AppActions, compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val s = App.settings
    val library by App.library.collectAsStateWithLifecycle()
    val apps by App.apps.collectAsStateWithLifecycle()
    // Asked for by package: an emulator that came with the device isn't among the apps the user installed.
    val installed by produceState<Set<String>?>(null, apps) { value = withContext(Dispatchers.IO) { FolderPlatforms.packages.filter { App.device.app(it) != null }.toSet() } }
    var failed by remember { mutableStateOf(false) }
    val saved by produceState<Map<Int, Int>?>(null) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val api = App.remote.client()
                val roms = if (states) api.states().map { it.romId } else api.saves().filterNot { it.emulator.equals(SaveSync.ANDROID_APP, true) }.map { it.romId }
                roms.groupingBy { it }.eachCount()
            }.getOrElse { failed = true; emptyMap() }
        }
    }
    // Counts the changes to the shared folders, which the platforms below show.
    var changes by remember { mutableIntStateOf(0) }
    // Here, not in each row: a system's regional twins are listed apart and share one setting.
    var folders by remember { mutableStateOf(s.platformFolders(states)) }
    val own = remember { folders.keys }
    val set = remember { s.appFolders().chosen.keys }
    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val icon = if (states) Icons.Outlined.Bookmarks else Icons.Outlined.Save
        if (states) FolderList("Shared folders", Icons.Outlined.Folder, "For platforms set to Shared, e.g. RetroArch/states", { s.stateFolders().map { it.path } }, { s.setStateFolders(it); changes++ }, actions)
        else FolderList("Shared folders", Icons.Outlined.Folder, "For platforms set to Shared, e.g. RetroArch/saves", { s.saveFolders().map { it.path } }, { s.setSaveFolders(it); changes++ }, actions)
        val here = installed
        val counts = saved
        if (here == null || counts == null) { Loading(); return@Column }
        if (failed) Muted("Can't reach RomM. Some platforms may be missing.", color = MaterialTheme.colorScheme.error)
        val platforms = remember(library, counts, here) { FolderPlatforms.of(library, counts, here, own, states, set) }
        if (platforms.isEmpty()) Muted(if (library.at == 0L) "Compare with RomM first." else "No platforms with an installed emulator or ${if (states) "states" else "saves"} on RomM.")
        platforms.forEach { p -> key(p.key) {
            Panel {
                PanelTitle(p.name, icon)
                Spacer(Modifier.height(8.dp))
                val what = if (states) "state" else "save"
                Muted(if (p.onRomm == 0) "No ${what}s on RomM" else "${p.onRomm} $what${if (p.onRomm == 1) "" else "s"} on RomM")
                if (p.files) FilesRow(states, folders[p.system], changes, actions) { v -> s.setPlatformFolder(states, p.system, v); folders = s.platformFolders(states) }
                else if (p.apps.isNotEmpty()) AppsRow(p.apps, actions)
                else {
                    Spacer(Modifier.height(8.dp))
                    Muted("No supported emulator installed.")
                }
            }
        } }
    }
}

/** A platform's choice of folder, what that comes to, and what's wrong with it. */
@Composable
private fun FolderChoice(options: List<Pair<String, String>>, mode: String, paths: List<String>, note: String?, missing: String?, onChoose: (String) -> Unit) {
    Spacer(Modifier.height(16.dp))
    Choice(options, mode, onChoose)
    if (paths.isNotEmpty() || note != null || missing != null) Spacer(Modifier.height(8.dp))
    paths.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
    note?.let { Muted(it) }
    missing?.let { Muted("$it is missing, so nothing syncs.", color = MaterialTheme.colorScheme.error) }
}

/** Where a platform has its files named after the games: [chosen], as [app.rommsync.data.AppSettings.platformFolders] has it. */
@Composable
private fun FilesRow(states: Boolean, chosen: String?, changes: Int, actions: AppActions, choose: (String?) -> Unit) {
    val s = App.settings
    val picked = chosen?.takeIf { it.isNotEmpty() }
    // Looked at off the main thread, as an SD card can be slow to wake.
    val gone by produceState(false, picked) { value = withContext(Dispatchers.IO) { picked != null && !File(picked).isDirectory } }
    val shared = remember(changes) { (if (states) s.stateFolders() else s.saveFolders()).map { it.path } }
    val mode = when (chosen) { null -> AUTO; "" -> OFF; else -> PICKED }
    FolderChoice(
        listOf(AUTO to "Shared", PICKED to "Pick a folder", OFF to "Off"), mode,
        if (gone) emptyList() else listOfNotNull(picked), if (mode == AUTO && shared.isEmpty()) "No shared folder set." else null, picked?.takeIf { gone },
    ) { m -> when (m) { AUTO -> choose(null); OFF -> choose(""); else -> actions.pickFolder { choose(it) } } }
}

/** The folder picked for [apps], a platform's, which keep a save folder per game. It's never looked for: with none, the platform isn't synced. */
@Composable
private fun AppsRow(apps: List<FolderApp>, actions: AppActions) {
    val s = App.settings
    // More than one only if they were picked when each app had its own.
    var chosen by remember { mutableStateOf(s.appFolders().of(apps)) }
    fun choose(v: String?) { apps.forEach { s.setAppFolder(it.name, v) }; chosen = listOfNotNull(v) }
    /** What's wrong with each folder, if anything. Looked at off the main thread, as an SD card can be slow to wake. */
    val problems by produceState(emptyMap<String, Pair<String, Boolean>>(), chosen) {
        value = emptyMap()
        value = withContext(Dispatchers.IO) {
            chosen.mapNotNull { dir ->
                when {
                    !File(dir).isDirectory -> dir to ("This folder is missing, so nothing syncs." to true)
                    FolderSaves.find(AppFolders(apps.associate { it.name to dir })).isEmpty() -> dir to ("No saves found here." to false)
                    else -> null
                }
            }.toMap()
        }
    }
    Spacer(Modifier.height(16.dp))
    chosen.forEach { dir ->
        Text(dir, style = MaterialTheme.typography.bodyMedium)
        problems[dir]?.let { (text, bad) -> Muted(text, color = if (bad) MaterialTheme.colorScheme.error else Tone.muted) }
    }
    if (chosen.isNotEmpty()) Spacer(Modifier.height(8.dp))
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Btn(if (chosen.isEmpty()) "Pick a folder" else "Change folder", { actions.pickFolder { choose(it) } }, kind = if (chosen.isEmpty()) BtnKind.PRIMARY else BtnKind.TONAL, icon = Icons.Outlined.Folder)
        if (chosen.isNotEmpty()) Btn("Remove", { choose(null) }, kind = BtnKind.DANGER)
    }
}
