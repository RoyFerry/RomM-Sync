package app.rommsync.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.rommsync.jobs.said
import app.rommsync.data.App
import app.rommsync.data.ExtraItem
import app.rommsync.data.ExtraKind
import app.rommsync.data.Extras
import app.rommsync.data.GameItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** As many as can be ticked one by one: an unpacked mod can be thousands of files. */
private const val LISTED = 100

/** Which of RomM's files for a game to download: the game itself, its updates, DLC, mods and patches. */
@Composable
internal fun DownloadDialog(g: GameItem, onDismiss: () -> Unit) {
    val games = remember(g) { App.library.value.everyGameOf(g.platformKey) }
    var items by remember(g.key) { mutableStateOf<List<ExtraItem>?>(null) }
    var error by remember(g.key) { mutableStateOf<String?>(null) }
    var game by remember(g.key) { mutableStateOf(true) }
    var ticked by remember(g.key) { mutableStateOf(emptySet<String>()) }
    LaunchedEffect(g) {
        withContext(Dispatchers.IO) { runCatching { App.extras.of(g, games).items } }
            .onSuccess { all -> if (items == null) ticked = Extras.suggested(all).map { it.key }.toSet(); items = all.filter { it.remote != null } }
            .onFailure { error = it.said(); if (items == null) items = emptyList() }
    }
    val rom = g.rom
    if (rom == null) { LaunchedEffect(Unit) { onDismiss() }; return }
    // Also those only told by what's here.
    val more = remember(rom, items) { Extras.ids(rom) + items.orEmpty().mapNotNull { it.remote?.id } }
    val itself = remember(rom, more) { rom.gameAlone().files.filter { it.id !in more } }
    // RomM may have only its updates and such.
    val has = itself.isNotEmpty() || rom.files.isEmpty()
    val all = game && has
    val size = itself.sumOf { it.size }.takeIf { it > 0 } ?: g.size
    val listed = items.orEmpty().take(LISTED)
    val chosen = listed.filter { it.key in ticked && it.downloadable }
    CompositionLocalProvider(LocalFocusSpots provides null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            // Wider than Android has dialogs: file names are long.
            modifier = Modifier.padding(horizontal = 16.dp).widthIn(max = 640.dp),
            properties = DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("Download ${g.title}") },
            text = {
                val scroll = rememberScrollState()
                Column(Modifier.fillMaxWidth().dpadScroll(scroll).verticalScroll(scroll)) {
                    if (has) Pick(rom.gameAlone().fsName, sizeText(size) + if (itself.size > 1) " · ${itself.size} files" else "", null, game, { game = it })
                    if (items == null) Muted("Looking for its updates and DLC…")
                    error?.let { Muted(it, color = MaterialTheme.colorScheme.error) }
                    listed.forEach { e ->
                        key(e.key) {
                            Pick(
                                e.path, sizeText(e.remote?.size ?: e.size), e.kind, e.key in ticked && e.downloadable,
                                { on -> ticked = if (on) ticked + e.key else ticked - e.key }, enabled = e.downloadable,
                            ) {
                                if (e.local != null) WhereTag(here = true, there = true, e.differs)
                                if (e.remote?.missing == true) LostTag()
                            }
                        }
                    }
                    items?.let { if (it.size > LISTED) Muted("And ${it.size - LISTED} more, on the Files tab") }
                }
            },
            confirmButton = {
                val total = chosen.sumOf { it.size } + if (all) size else 0
                Btn(
                    if (total > 0) "Download ${sizeText(total)}" else "Download", { App.download(g, all, chosen, more, games); onDismiss() },
                    kind = BtnKind.PRIMARY, enabled = items != null && (all || chosen.isNotEmpty()),
                )
            },
            dismissButton = { Btn("Cancel", onDismiss, kind = BtnKind.TEXT) },
        )
    }
}

/** A file to tick, with what it is. The whole row is the switch, so the D-pad has one stop on it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Pick(name: String, detail: String, kind: ExtraKind?, on: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true, tags: @Composable () -> Unit = {}) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).focusRing(R.radiusMd, enabled = enabled).clip(R.radiusMd)
            .toggleable(on, enabled = enabled, role = Role.Checkbox, onValueChange = onChange).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(on, null, enabled = enabled)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyMedium, color = if (enabled) MaterialTheme.colorScheme.onSurface else Tone.muted)
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { KindTag(kind); Tag(detail); tags() }
        }
    }
}
