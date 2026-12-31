package app.rommsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.automirrored.outlined.FactCheck
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.GameItem
import app.rommsync.data.Library
import app.rommsync.romm.CheckState
import app.rommsync.romm.RommJobs

internal fun differText(n: Int) = "$n ${if (n == 1) "differs" else "differ"} from RomM"

/** What's known of whether [g] is the same here and on RomM; where it isn't, in what. */
internal fun checkText(g: GameItem): String? {
    val c = g.check ?: return null
    return when (c.state) {
        CheckState.SAME -> "Same as RomM's"
        CheckState.UNCHECKED -> "Not checked yet"
        CheckState.UNKNOWN -> "Can't be compared"
        CheckState.DIFFERS -> when {
            c.files.isNotEmpty() -> "Different or missing: ${c.files.joinToString()}" + if (c.count > c.files.size) " and ${c.count - c.files.size} more" else ""
            c.sizes -> "${sizeText(g.size)} here, ${sizeText(g.rom?.gameAlone()?.size ?: 0)} on RomM"
            else -> "Different contents"
        }
    }
}

/** The games whose files here aren't the ones RomM has, and checking those that have to be read to tell. */
@Composable
fun CheckScreen(nav: Nav, compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val library by App.library.collectAsStateWithLifecycle()
    val differ = library.mismatched
    val accepted = library.accepted
    val pad = pagePad(compact)
    val list = rememberLazyListState()
    ToTopOnLeavingUp { list.animateScrollToItem(0) }
    val wide = Modifier.widthIn(max = 960.dp).fillMaxWidth()
    LazyColumn(
        Modifier.fillMaxSize().dpadScroll(list).fadeTop(list), state = list,
        contentPadding = PaddingValues(pad, 8.dp, pad, 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item("check") { CheckPanel(library, wide) }
        if (differ.isNotEmpty()) {
            item("differ") { SectionTitle(DIFFERS, wide, Icons.Outlined.WarningAmber, differ.size) }
            // A game goes from one list to the other as another row, so the focus stays in the list it was in.
            items(differ, key = { "differ ${it.key}" }) { g -> Difference(nav, library, g, "differ", differ, wide) }
        }
        if (accepted.isNotEmpty()) {
            item("accepted") { SectionTitle("Warning hidden", wide, Icons.Outlined.VisibilityOff, accepted.size) }
            items(accepted, key = { "accepted ${it.key}" }) { g -> Difference(nav, library, g, "accepted", accepted, wide) }
        }
    }
}

/** How much there is to check, and the button that does or stops it. */
@Composable
private fun CheckPanel(library: Library, modifier: Modifier) {
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val job = jobs.firstOrNull { it.label == RommJobs.CHECK && it.active() }
    val left = library.unchecked
    val unknown = library.uncheckable.size
    Panel(modifier) {
        Muted(
            when {
                library.at == 0L -> "Compare with RomM first."
                left.isNotEmpty() -> "${left.size} ${if (left.size == 1) "game" else "games"} to check (${sizeText(left.sumOf { it.size })}). Downloads wait until it's done."
                library.mismatched.isEmpty() && library.accepted.isEmpty() -> "No differences found."
                else -> "Nothing left to check."
            },
        )
        if (unknown > 0) {
            Spacer(Modifier.height(6.dp))
            Muted("$unknown can't be fully compared: RomM has no hash, or another format.")
        }
        if (job != null) {
            Spacer(Modifier.height(12.dp))
            Muted(activityNow(job, jobs) ?: "Starting…", maxLines = 2)
            Spacer(Modifier.height(8.dp))
            Progress(if (job.total > 0) job.done.toFloat() / job.total else null)
        }
        if (job != null || left.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            // One button throughout, so it keeps the focus as it changes.
            Btn(
                if (job == null) "Check files" else if (job.cancelling()) "Cancelling" else "Cancel",
                { if (job == null) App.checkFiles() else App.jobs.cancel(job.id) },
                kind = if (job == null) BtnKind.PRIMARY else BtnKind.DANGER,
                icon = if (job == null) Icons.AutoMirrored.Outlined.FactCheck else Icons.Outlined.Close, enabled = job?.cancelling() != true,
            )
        }
    }
}

/** A game that differs: it leads to its page, and the button beside it hides the warning or brings it back. */
@Composable
private fun Difference(nav: Nav, library: Library, g: GameItem, place: String, games: List<GameItem>, modifier: Modifier) {
    val back = nav.returnKey(place) { games.map { it.key } } == g.key
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val history by App.jobs.history.collectAsStateWithLifecycle()
    val job = App.extras.ownJob(g)?.let { id -> (jobs + history).firstOrNull { it.id == id } }
    val going = job?.takeIf { it.active() }
    val old = remember(g) { App.extras.replaceable(g) }
    var replacing by remember { mutableStateOf(false) }
    if (replacing && old != null) ConfirmReplaceOwn(g, old) { replacing = false }
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Panel(Modifier.weight(1f).returnFocus(nav, back).pressable(R.radiusCard) { nav.go(Screen.Game(g.key), Spot(place, g.key, games.indexOf(g))) }, padding = 12) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Cover(g.cover, g.title, Modifier.height(64.dp).aspectRatio(CoverShapes.of(g.platformKey)), platformKey = g.platformKey)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(g.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(listOfNotNull(library.platform(g.platformKey)?.name, g.fileName).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val says = going?.let { activityNow(it, jobs) } ?: checkText(g)
                    says?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = if (g.accepted || going != null) Tone.muted else R.warning) }
                    if (job?.state == "failed") activityOutcome(job)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
            }
        }
        if (old != null) {
            Spacer(Modifier.width(4.dp))
            // Only seems disabled while it's sent: really so, it would lose the focus.
            IconBtn(Icons.Outlined.SwapHoriz, "Replace RomM's file for ${g.title}", { if (going == null) replacing = true }, Modifier.alpha(if (going == null) 1f else 0.4f).then(if (going == null) Modifier else Modifier.semantics { disabled() }))
        }
        Spacer(Modifier.width(4.dp))
        IconBtn(
            if (g.accepted) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff, if (g.accepted) "Show the warning for ${g.title}" else "Hide the warning for ${g.title}",
            { g.differenceId?.let { App.settings.acceptDifference(it, !g.accepted) } },
        )
    }
}
