package app.rommsync.ui

import androidx.compose.runtime.DisposableEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import app.rommsync.jobs.said
import app.rommsync.romm.MetadataSources
import app.rommsync.romm.ScanOrder
import app.rommsync.data.App
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The metadata sources set up on RomM and the order it asks them in, read from RomM and saved to it. */
@Composable
fun SourcesScreen(nav: Nav, at: Place, compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val scope = rememberCoroutineScope()
    var order by remember { mutableStateOf<ScanOrder?>(null) }
    var setUp by remember { mutableStateOf(emptySet<String>()) }
    var details by remember { mutableStateOf(emptyList<String>()) }
    var artwork by remember { mutableStateOf(emptyList<String>()) }
    var loads by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    fun show(o: ScanOrder) {
        order = o
        details = ScanOrder.shown(o.details, setUp)
        artwork = ScanOrder.shown(o.artwork, setUp)
    }
    LaunchedEffect(loads) {
        busy = true
        withContext(Dispatchers.IO) { runCatching { App.remote.client().let { it.server().sources to it.scanOrder() } } }
            .onSuccess { (s, o) -> setUp = s; show(o) }.onFailure { message = it.said() to true }
        busy = false
    }
    val allowed = rememberAsking("platforms.write", "Changing RomM's settings needs an admin's approval.", regardless = false)
    var reloading by remember { mutableStateOf(false) }
    val lost = "Your new order will be lost."
    nav.leaving?.takeIf { nav.unsaved == at }?.let { move -> Confirm("Leave without saving?", lost, "Leave", move, { nav.leaving = null }, danger = true) }
    if (reloading) Confirm("Reload without saving?", lost, "Reload", { message = null; loads++ }, { reloading = false }, danger = true)
    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Muted("RomM tries these from top to bottom. Changes apply to everyone on the server.")
        val o = order
        if (o != null) {
            val can = o.writable && !busy
            Sources("Names and details", Icons.Outlined.Info, details, can) { details = it; message = null }
            Sources("Covers and screenshots", Icons.Outlined.Image, artwork, can) { artwork = it; message = null }
            val missing = (o.details + o.artwork).distinct().filter { it !in setUp }
            if (missing.isNotEmpty()) Muted("Not set up: ${missing.joinToString { MetadataSources.name(it) }}.")
            if (!o.writable) Muted("Can't save: RomM's config.yml is missing or read-only.", color = R.warning)
        } else if (message == null) Loading()
        message?.let { (text, bad) -> Muted(text, color = if (bad) MaterialTheme.colorScheme.error else R.success) }
        val changed = o != null && (details != ScanOrder.shown(o.details, setUp) || artwork != ScanOrder.shown(o.artwork, setUp))
        DisposableEffect(changed) {
            if (changed) nav.unsaved = at
            onDispose { if (nav.unsaved == at) { nav.unsaved = null; nav.leaving = null } }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (o?.writable == true) Btn("Save to RomM", { allowed {
                busy = true
                message = null
                // Only a list that was changed: the other is sent back as it was.
                val d = if (details == ScanOrder.shown(o.details, setUp)) o.details else ScanOrder.merged(o.details, details)
                val a = if (artwork == ScanOrder.shown(o.artwork, setUp)) o.artwork else ScanOrder.merged(o.artwork, artwork)
                scope.launch {
                    withContext(Dispatchers.IO) { runCatching { App.remote.client().setScanOrder(o, d, a) } }
                        .onSuccess { show(it); message = "Saved to RomM" to false }.onFailure { message = it.said() to true }
                    busy = false
                }
            } }, kind = BtnKind.PRIMARY, enabled = changed && !busy)
            Btn(if (order == null && message != null) "Try again" else "Reload", { if (changed) reloading = true else { message = null; loads++ } }, kind = BtnKind.OUTLINED, icon = Icons.Outlined.Refresh, enabled = !busy)
        }
    }
}

@Composable
private fun Sources(title: String, icon: ImageVector, items: List<String>, enabled: Boolean, onMove: (List<String>) -> Unit) {
    fun moved(from: Int, by: Int) = items.toMutableList().apply { add(from + by, removeAt(from)) }
    Panel {
        PanelTitle(title, icon)
        Spacer(Modifier.height(8.dp))
        if (items.isEmpty()) Muted("None set up.")
        items.forEachIndexed { i, s -> key(s) {
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Muted("${i + 1}", Modifier.width(28.dp))
                Text(MetadataSources.name(s), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                IconButton({ if (i > 0) onMove(moved(i, -1)) }, Modifier.touchTarget().focusRing(R.pill, enabled = enabled && i > 0), enabled = enabled && i > 0) { Icon(Icons.Outlined.ArrowUpward, "Move ${MetadataSources.name(s)} up") }
                IconButton({ if (i < items.lastIndex) onMove(moved(i, 1)) }, Modifier.touchTarget().focusRing(R.pill, enabled = enabled && i < items.lastIndex), enabled = enabled && i < items.lastIndex) { Icon(Icons.Outlined.ArrowDownward, "Move ${MetadataSources.name(s)} down") }
            }
        } }
    }
}
