package app.rommsync.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.Library
import app.rommsync.data.ServerState
import app.rommsync.romm.MetadataSources

/** How big RomM's library is, where it is and whether it answers, before the page that says more. */
@Composable
internal fun ServerWidget(library: Library, open: () -> Unit, modifier: Modifier) {
    val server by App.serverInfo.state.collectAsStateWithLifecycle()
    val address by App.address.collectAsStateWithLifecycle()
    // Again after each comparison, which is when its numbers may have changed.
    LaunchedEffect(library.at, address) { App.serverInfo.refresh(all = false, library.at to address) }
    val about = server.about
    Panel(modifier.pressable(R.radiusCard, onClick = open), padding = 16, glow = R.accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow("Server", Modifier.weight(1f), Icons.Outlined.Dns)
            about?.let { Text(it.version, style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1) }
        }
        Spacer(Modifier.height(10.dp))
        if (about != null) {
            Text(sizeText(about.bytes), style = MaterialTheme.typography.headlineMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // The scheme says little here, and the page tells whether it's encrypted.
            address?.let { Text(it.substringAfter("://").trimEnd('/'), style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        } else if (server.error == null) Loading()
        Spacer(Modifier.height(8.dp))
        Spacer(Modifier.weight(1f))
        if (server.error != null || about != null) StatusTag(server)
    }
}

@Composable
private fun StatusTag(server: ServerState) {
    if (server.error != null) Tag("Didn't answer", R.danger, Icons.Outlined.CloudOff)
    else server.about?.let { Tag("Online · ${it.millis} ms", R.success, Icons.Outlined.CheckCircle) }
}

/** The parts of the server's page: RomM's own statistics and logs, and how it's reached and set up. */
private enum class ServerTab(val label: String) { STATS("Stats"), EVENTS("Events"), LOGS("Logs"), SETUP("Setup") }

/** What there is to know of the RomM server, as its web UI has it in its settings. */
@Composable
fun ServerScreen(nav: Nav, compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val address by App.address.collectAsStateWithLifecycle()
    val library by App.library.collectAsStateWithLifecycle()
    var loads by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    LaunchedEffect(loads, address) { busy = true; App.serverInfo.refresh(all = true, library.at to address); busy = false }
    var tab by rememberSaveable { mutableStateOf(ServerTab.STATS) }
    val pad = pagePad(compact)
    val tabs = remember { FocusRequester() }
    StepThrough(ServerTab.entries, tab, tabs, { tab = it })
    Column(Modifier.fillMaxSize()) {
        Choice(ServerTab.entries.map { it to it.label }, tab, { tab = it }, Modifier.padding(start = pad, end = pad, top = 8.dp, bottom = 4.dp), tabs = true, triggers = tabs)
        val kept = rememberSaveableStateHolder()
        kept.SaveableStateProvider(tab) { Box(Modifier.weight(1f)) {
            when (tab) {
                ServerTab.STATS -> StatsTab(nav, pad, busy) { loads++ }
                ServerTab.EVENTS -> EventsTab(nav, pad)
                ServerTab.LOGS -> LogsTab(pad)
                ServerTab.SETUP -> SetupTab(nav, pad, busy) { loads++ }
            }
        } }
    }
}

/** How the server is reached, and how it's set up. */
@Composable
private fun SetupTab(nav: Nav, pad: Dp, busy: Boolean, reload: () -> Unit) {
    val server by App.serverInfo.state.collectAsStateWithLifecycle()
    val address by App.address.collectAsStateWithLifecycle()
    val addresses by App.settings.addresses.collectAsStateWithLifecycle()
    val connection by App.remote.connection.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val about = server.about
        Panel {
            PanelTitle("Connection", Icons.Outlined.Dns)
            Spacer(Modifier.height(12.dp))
            server.error?.let { Muted(it, color = MaterialTheme.colorScheme.error); Spacer(Modifier.height(8.dp)) }
            if (about == null && server.error == null) { Loading(); Spacer(Modifier.height(8.dp)) }
            about?.let {
                Fact("RomM", it.version)
                Fact(if (server.error == null) "Answered in" else "Last answered", if (server.error == null) "${it.millis} ms" else agoText(server.at))
            }
            address?.let { url ->
                val which = if (addresses.first == null || addresses.second == null) "" else if (url == addresses.first) " (home)" else " (away)"
                Fact("Address", url + which)
                Fact("Encrypted", if (url.startsWith("https://", ignoreCase = true)) "Yes" else "No, plain HTTP")
            }
            connection.user?.let { Fact("Signed in as", it) }
            Spacer(Modifier.height(12.dp))
            Btn(if (server.error != null) "Try again" else "Reload", reload, kind = BtnKind.OUTLINED, icon = Icons.Outlined.Refresh, enabled = !busy)
        }
        if (about != null) {
            Panel {
                PanelTitle("Metadata sources", Icons.Outlined.Info)
                Spacer(Modifier.height(8.dp))
                val known = about.matches.orEmpty().mapKeys { MetadataSources.name(it.key.lowercase()) }
                val names = (about.sources.map(MetadataSources::name) + known.filterValues { it > 0 }.keys).distinct().sortedByDescending { known[it] ?: -1 }
                names.forEach { n ->
                    val k = known[n]
                    if (k == null || about.games == 0) Fact(n, "Set up") else Share(n, "$k of ${about.games} games", k.toFloat() / about.games)
                }
                Spacer(Modifier.height(12.dp))
                Btn("Sources and order", { nav.go(Screen.Sources, Spot("sources")) }, Modifier.returnFocus(nav, nav.returnKey("sources") { listOf("") } != null), icon = Icons.Outlined.SwapVert)
            }
            Panel {
                PanelTitle("Setup", Icons.Outlined.Tune)
                Spacer(Modifier.height(12.dp))
                Fact("Automatic scans", about.rescan?.let(::cronText) ?: "No")
                Fact("Compression", if (about.compresses) "On" else "Turned off")
                Spacer(Modifier.height(12.dp))
                Btn("Compression on RomM", { nav.go(Screen.Compression, Spot("compression")) }, Modifier.returnFocus(nav, nav.returnKey("compression") { listOf("") } != null), icon = Icons.Outlined.Compress)
            }
        }
    }
}

/** When cron's [line] runs, for one that's daily; others are shown as they are. */
internal fun cronText(line: String): String {
    val f = line.trim().split(Regex("\\s+"))
    val minute = f[0].toIntOrNull()
    val hour = f.getOrNull(1)?.toIntOrNull()
    return if (f.size == 5 && minute in 0..59 && hour in 0..23 && f.drop(2).all { it == "*" }) "Daily at %02d:%02d (server time)".format(java.util.Locale.ROOT, hour, minute) else "Yes ($line)"
}

/** Something about the server, and what it is. */
@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.padding(vertical = 4.dp)) {
        Muted(label, Modifier.width(with(LocalDensity.current) { 128.sp.toDp() }))
        Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
    }
}

/** One of several things compared, with a bar as long as its [part]. */
@Composable
private fun Share(name: String, value: String, part: Float) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.padding(vertical = 6.dp)) {
        Row {
            Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f).padding(end = 12.dp))
            Muted(value, maxLines = 1)
        }
        Spacer(Modifier.height(6.dp))
        Meter(part.coerceIn(0f, 1f))
    }
}
