package app.rommsync.ui

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.disabled
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import app.rommsync.jobs.JobInfo
import app.rommsync.data.App
import app.rommsync.data.Where

/** Where a file is, as a tag. */
@Composable
fun WhereTag(here: Boolean, there: Boolean, differs: Boolean) = when {
    differs -> Tag("On both, but different", R.warning, Icons.Outlined.WarningAmber)
    here && there -> Tag("On both", R.success, Where.BOTH.look().icon)
    here -> Tag("Only here", R.warning, Where.DEVICE.look().icon)
    else -> Tag("Only on RomM", R.info, Where.ROMM.look().icon)
}

@Composable
fun LostTag() = Tag("RomM has lost the file", MaterialTheme.colorScheme.error, Icons.Outlined.CloudOff)

/** A file, under the [title] of what's first on its page, its [tags], what [manage]s it, and the button to [upload] or [download] it where that can be done, which then shows how its [job] goes. In a panel of its own, or [bare] in one that lists several. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransferRow(name: String, detail: String, subject: String, job: JobInfo?, jobs: List<JobInfo>, upload: (() -> Unit)?, download: (() -> Unit)?, below: (@Composable () -> Unit)? = null, manage: (() -> Unit)? = null, downloadLabel: String = "Download", title: (@Composable () -> Unit)? = null, bare: Boolean = false, tags: @Composable () -> Unit) {
    val going = job?.takeIf { it.active() }
    val alone = job?.subject == subject
    // One sent together with others only says so: cancelling would stop them all.
    val deleting = going?.label == AppJobs.DELETE || going?.label == AppJobs.DELETE_THERE
    val stops = going != null && !deleting && alone && !going.cancelling()
    val row: @Composable ColumnScope.() -> Unit = {
        title?.let { it(); Spacer(Modifier.height(8.dp)) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.titleMedium)
                Muted(detail)
                Spacer(Modifier.height(8.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { tags() }
            }
            Spacer(Modifier.width(12.dp))
            // One button throughout, so it keeps the focus as it changes.
            if (going != null || upload != null || download != null) Btn(
                when {
                    stops -> "Cancel"
                    going == null -> if (upload != null) "Upload" else downloadLabel
                    deleting -> "Deleting"
                    going.cancelling() -> "Cancelling"
                    going.label == AppJobs.PUSH_FIRMWARE || going.label == AppJobs.PUSH_EXTRA -> "Uploading"
                    else -> "Downloading"
                },
                { if (going != null) { if (stops) App.jobs.cancel(going.id) } else (upload ?: download)?.invoke() },
                kind = if (going != null) BtnKind.DANGER else BtnKind.PRIMARY,
                icon = if (going != null) Icons.Outlined.Close else if (upload != null) Icons.Outlined.FileUpload else Icons.Outlined.CloudDownload,
                enabled = going == null || stops,
            )
            if (manage != null) {
                Spacer(Modifier.width(8.dp))
                // Only said to be disabled: really so, it would lose the focus.
                IconBtn(Icons.Outlined.MoreVert, "Manage $name", { if (going == null) manage() }, Modifier.alpha(if (going == null) 1f else 0.4f).then(if (going == null) Modifier else Modifier.semantics { disabled() }))
            }
        }
        if (going != null && alone) {
            Spacer(Modifier.height(12.dp))
            // The row names the file already.
            activityNow(going, jobs)?.let { now -> Muted(gameStep(now)?.takeIf { it.name == subject }?.status ?: now) }
            if (going.state == "running") { Spacer(Modifier.height(8.dp)); Progress(if (going.total > 0) going.done.toFloat() / going.total else null) }
        } else if (job != null && alone && (job.state == "failed" || job.warning)) {
            Spacer(Modifier.height(8.dp))
            activityOutcome(job)?.let { Muted(it, color = if (job.state == "failed") MaterialTheme.colorScheme.error else R.warning) }
        }
        below?.invoke()
    }
    if (bare) Column(content = row) else Panel(padding = if (title == null) 16 else 20, content = row)
}
