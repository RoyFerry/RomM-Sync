package app.rommsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.AppRelease
import app.rommsync.data.Updates
import app.rommsync.jobs.JobInfo
import app.rommsync.romm.RommIdentity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The update that's on its way, if one is. */
@Composable
private fun updateJob(): JobInfo? {
    val job by remember { App.jobs.list.map { l -> l.firstOrNull { it.active() && (it.label == AppJobs.GET_UPDATE || it.label == AppJobs.UPDATE) } }.distinctUntilChanged() }.collectAsStateWithLifecycle(null)
    return job
}

/** Why the last try at updating to [r] failed, unless one is under way. */
@Composable
private fun UpdateFailure(r: AppRelease) {
    val history by App.jobs.history.collectAsStateWithLifecycle()
    val last = remember(history, r) { history.firstOrNull { (it.label == AppJobs.GET_UPDATE || it.label == AppJobs.UPDATE) && it.subject == Updates.subject(r.version) } }
    if (last?.state != "failed") return
    Spacer(Modifier.height(8.dp))
    Muted("${activityTitle(last)}: ${activityOutcome(last)?.replaceFirstChar(Char::lowercase) ?: "something went wrong"}", color = MaterialTheme.colorScheme.error)
}

/** Whether Home has an update to tell of: one the user hasn't put off, or one on its way. */
@Composable
fun updateToTell(): AppRelease? {
    val state by App.updates.state.collectAsStateWithLifecycle()
    val putOff by App.settings.updatePutOff.collectAsStateWithLifecycle()
    // Not the Job itself, which changes several times a second.
    val going by remember { App.jobs.list.map { App.updates.updating() }.distinctUntilChanged() }.collectAsStateWithLifecycle(App.updates.updating())
    return state.newer?.takeIf { it.version != putOff || going }
}

/** Tells on Home that [r] is out. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UpdateNotice(r: AppRelease, modifier: Modifier = Modifier) {
    val job = updateJob()
    var asking by remember { mutableStateOf(false) }
    Panel(modifier, padding = 16) {
        // Beside the title where there's room for it: Home is for the games.
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            PanelTitle("RomM Sync ${r.version} is out", Icons.Outlined.SystemUpdate, Modifier.width(IntrinsicSize.Max))
            if (job == null) Row {
                Btn("Update", { asking = true }, kind = BtnKind.PRIMARY)
                Btn("Not now", { App.settings.putOffUpdate(r.version) }, kind = BtnKind.TEXT)
            }
        }
        if (job != null) { Spacer(Modifier.height(12.dp)); UpdateGoing(job) } else UpdateFailure(r)
    }
    if (asking) UpdateDialog(r) { asking = false }
}

@Composable
private fun UpdateGoing(job: JobInfo) {
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    Muted(activityNow(job, jobs) ?: activityTitle(job))
    Spacer(Modifier.height(12.dp))
    Progress(if (job.total > 0) job.done.toFloat() / job.total else null)
}

/** What's new in [r], and the go-ahead to get it. */
@Composable
private fun UpdateDialog(r: AppRelease, onDismiss: () -> Unit) {
    val scroll = rememberScrollState()
    val apps = App.context.packageManager
    var mayInstall by remember { mutableStateOf(apps.canRequestPackageInstalls()) }
    LifecycleResumeEffect(Unit) { mayInstall = apps.canRequestPackageInstalls(); onPauseOrDispose {} }
    CompositionLocalProvider(LocalFocusSpots provides null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            modifier = Modifier.dialogWidth(640.dp).dialogScroll(scroll),
            properties = DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("Update to ${r.version}?") },
            text = {
                Column(Modifier.fadeEnds(scroll).verticalScroll(scroll)) {
                    // Asked for first: allowing it can close the app, which would cut the update short.
                    if (!mayInstall) Muted("Allow RomM Sync to install apps first. If the app closes, open it again.")
                    else Muted("${sizeText(r.size)} from GitHub. The app closes to install; open it again afterwards.")
                    if (r.notes.isNotBlank()) {
                        Spacer(Modifier.height(16.dp))
                        Text(remember(r.notes) { markdown(r.notes) }, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
            confirmButton = { if (!mayInstall) Btn("Allow installing", ::allowInstalling, kind = BtnKind.PRIMARY) else Btn("Update", { App.updates.update(r); onDismiss() }, kind = BtnKind.PRIMARY) },
            dismissButton = { Btn("Cancel", onDismiss, kind = BtnKind.TEXT) },
        )
    }
}

/** This app's version, its updates, and what it's made with. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AboutPanel() {
    val state by App.updates.state.collectAsStateWithLifecycle()
    val auto by App.settings.lookForUpdates.collectAsStateWithLifecycle()
    val job = updateJob()
    val scope = rememberCoroutineScope()
    var asking by remember { mutableStateOf<AppRelease?>(null) }
    var licences by remember { mutableStateOf<String?>(null) }
    Panel {
        PanelTitle("About", Icons.Outlined.Info)
        Spacer(Modifier.height(12.dp))
        Muted("RomM Sync ${RommIdentity.version}" + state.newer?.let { ". Version ${it.version} is out." }.orEmpty())
        state.note?.let { Spacer(Modifier.height(4.dp)); Muted(it, color = if (state.failed) MaterialTheme.colorScheme.error else Tone.muted) }
        state.newer?.let { if (job == null) UpdateFailure(it) }
        Spacer(Modifier.height(12.dp))
        if (job != null) { UpdateGoing(job); Spacer(Modifier.height(12.dp)) }
        SwitchRow("Check for updates", "Checks GitHub once a day. You choose when to download.", auto) { App.settings.setLookForUpdates(it) }
        Spacer(Modifier.height(12.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            state.newer?.let { r -> Btn("Update to ${r.version}", { asking = r }, enabled = job == null, kind = BtnKind.PRIMARY, icon = Icons.Outlined.SystemUpdate) }
            Btn(if (state.checking) "Checking…" else "Check now", { if (!state.checking) App.lookForUpdate() }, icon = Icons.Outlined.Refresh)
            Btn("Open-source licences", { scope.launch { licences = withContext(Dispatchers.IO) { App.context.resources.openRawResource(app.rommsync.R.raw.licences).use { it.readBytes().decodeToString() } } } })
        }
    }
    asking?.let { UpdateDialog(it) { asking = null } }
    licences?.let { LicencesDialog(it) { licences = null } }
}
