package app.rommsync.ui

import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.material.icons.outlined.History
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.JobInfo
import app.rommsync.data.App

/** Downloads, uploads, comparisons and syncs: what's running, waiting and done. */
@Composable
fun TransfersScreen(compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val active by App.jobs.list.collectAsStateWithLifecycle()
    val history by App.jobs.history.collectAsStateWithLifecycle()
    // By when they were queued too: ids can start over when the app does.
    val jobs = (active + history).distinctBy { it.id to it.queuedAt }
    val shown = jobs.filter { it.label != AppJobs.TIDY }.sortedWith(compareBy<JobInfo> { order(it.state) }.thenByDescending { it.queuedAt })
    if (shown.isEmpty()) {
        EmptyPage(Icons.Outlined.SwapVert, "Nothing yet", "Downloads, uploads and syncs appear here.")
        return
    }
    val pad = pagePad(compact)
    val list = rememberLazyListState()
    ToTopOnLeavingUp { list.animateScrollToItem(0) }
    LazyColumn(Modifier.fillMaxSize().dpadScroll(list).fadeTop(list), state = list, contentPadding = PaddingValues(pad, 8.dp, pad, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            SectionTitle("Activity", icon = Icons.Outlined.History, count = shown.size) {
                if (history.isNotEmpty()) Btn("Clear finished", { App.jobs.clearHistory() }, kind = BtnKind.TEXT)
            }
        }
        items(shown, key = { "${it.id}:${it.queuedAt}" }) { j -> JobRow(j, active) }
    }
}

/** A transfer's step taken apart: the game's file, and how far along it is. */
data class GameStep(val name: String, val status: String)

private val STEP = Regex(
    "(?:(Uploading|Packing|Downloading) )?(.+?)(?: \\((\\d+ of \\d+)\\))?(, carrying on from .+?)?" +
        "(?:: ([\\d.]+ [KMGT]?B(?: of [\\d.]+ [KMGT]?B)?(?: · .+)?|RomM is assembling the file|[^:]+; trying again in \\d+ s \\(\\d+ of \\d+\\)))?",
)

/** Reads the romm module's steps ("Uploading X (2 of 3): 4 MB of 9 MB · 2 MB/s"). Null for one that isn't about one game. */
fun gameStep(step: String): GameStep? {
    val (verb, name, count, resumed, detail) = STEP.matchEntire(step)?.destructured ?: return null
    if (verb.isEmpty() && detail.isEmpty()) return null
    val what = listOf(verb, count).filter { it.isNotEmpty() }.joinToString(" ") + resumed
    return GameStep(name, listOf(what, detail).filter { it.isNotEmpty() }.joinToString(" · "))
}

private fun order(state: String) = when (state) { "running" -> 0; "waiting" -> 1; else -> 2 }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun JobRow(j: JobInfo, jobs: List<JobInfo>) {
    val active = j.active()
    Panel(padding = 16) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            when {
                j.state == "running" -> LoadingIndicator(Modifier.size(40.dp))
                j.state == "waiting" -> IconBadge(Icons.Outlined.HourglassEmpty, Tone.muted)
                j.state == "failed" -> IconBadge(Icons.Outlined.ErrorOutline, MaterialTheme.colorScheme.error)
                j.warning -> IconBadge(Icons.Outlined.WarningAmber, R.warning)
                j.state == "cancelled" -> IconBadge(Icons.Outlined.Close, Tone.muted)
                else -> IconBadge(Icons.Outlined.CheckCircle, R.success)
            }
            Column(Modifier.weight(1f).padding(start = 14.dp)) {
                Text(activityTitle(j), style = MaterialTheme.typography.titleMedium)
                val step = j.step?.takeIf { j.state == "running" }?.let(::gameStep)
                // The title names it already when it's the only one.
                step?.takeIf { it.name != j.subject }?.let { Text(it.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                val text = step?.status ?: if (active) activityNow(j, jobs) else activityOutcome(j)
                text?.let { Muted(it, maxLines = 3, color = if (j.state == "failed") MaterialTheme.colorScheme.error else Tone.muted) }
                if (!active && j.endedAt > 0) Muted(agoText(j.endedAt), color = Tone.faint)
            }
            if (active) IconButton({ App.jobs.cancel(j.id) }, Modifier.touchTarget().focusRing(R.pill)) { Icon(Icons.Outlined.Close, "Cancel") }
        }
        if (j.state == "running") {
            Spacer(Modifier.height(12.dp))
            Progress(if (j.total > 0) j.done.toFloat() / j.total else null)
        }
    }
}
