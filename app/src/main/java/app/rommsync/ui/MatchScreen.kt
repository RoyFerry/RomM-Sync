package app.rommsync.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.said
import app.rommsync.romm.MetadataSources
import app.rommsync.romm.RommMatch
import app.rommsync.romm.RommServer
import app.rommsync.data.App
import app.rommsync.data.searchName
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Finds the game a ROM is in RomM's metadata sources, and matches the two on RomM. */
@Composable
fun MatchScreen(nav: Nav, here: Screen.Match, compact: Boolean) {
    val library by App.library.collectAsStateWithLifecycle()
    val g = library.game(here.key)
    val romId = g?.romId
    val rom = g?.rom
    LaunchedEffect(g?.cover) { g?.cover?.let { Backdrop.path = it } }
    if (romId == null || rom == null) {
        EmptyPage(Icons.Outlined.SearchOff, "Not found", "No longer on RomM.")
        return
    }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    var term by rememberSaveable { mutableStateOf(rom.name?.takeIf { rom.identified && it.isNotBlank() } ?: searchName(rom.fsName)) }
    var byId by rememberSaveable { mutableStateOf(false) }
    var found by remember { mutableStateOf<List<RommMatch>?>(null) }
    var searching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<RommMatch?>(null) }
    var applying by remember { mutableStateOf<String?>(null) }
    val server by produceState<RommServer?>(null) { value = withContext(Dispatchers.IO) { runCatching { App.remote.client().server() }.getOrNull() } }

    fun search() {
        val t = term.trim()
        if (searching || applying != null || t.isEmpty()) return
        if (byId && t.toIntOrNull() == null) { error = "An ID is a number"; return }
        keyboard?.hide()
        error = null
        searching = true
        scope.launch {
            withContext(Dispatchers.IO) { runCatching { App.remote.client().searchMatches(romId, t, byId) } }.onSuccess { found = it }.onFailure { error = it.said() }
            searching = false
        }
    }
    // The name to look for is known already, which spares typing on a handheld.
    LaunchedEffect(Unit) { search() }

    fun apply(m: RommMatch, cover: String?) {
        applying = m.name
        error = null
        scope.launch {
            runCatching { App.match(romId, m, cover) }.onSuccess { if (nav.current == here) nav.back() }.onFailure { error = it.said() }
            applying = null
        }
    }

    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().imePadding().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Panel {
            Muted("Which game is ${rom.fsName}?")
            Spacer(Modifier.height(12.dp))
            DpadField(enabled = applying == null) { m ->
                OutlinedTextField(
                    term, { term = it }, m.fillMaxWidth(), singleLine = true, enabled = applying == null, label = { Text(if (byId) "ID at the source" else "Name") },
                    keyboardOptions = KeyboardOptions(keyboardType = if (byId) KeyboardType.Number else KeyboardType.Text, imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { search() }),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Choice(listOf(false to "By name", true to "By ID"), byId, { byId = it }, Modifier.weight(1f, fill = false))
                Btn("Search", ::search, kind = BtnKind.PRIMARY, icon = Icons.Outlined.Search, enabled = !searching && applying == null && term.isNotBlank())
            }
            server?.let { s ->
                val asked = MetadataSources.SEARCHED.filter { it in s.sources }
                Spacer(Modifier.height(10.dp))
                Muted(if (asked.isEmpty()) "No searchable metadata source on RomM." else "Searches ${asked.joinToString { MetadataSources.name(it) }}.")
            }
        }
        error?.let { Muted(it, color = MaterialTheme.colorScheme.error) }
        applying?.let { Muted("Matching with $it…"); Progress(null) }
        if (searching) Progress(null)
        else found?.let { list ->
            if (list.isEmpty()) Muted("Nothing found. Try a shorter name or an ID.")
            list.forEach { m -> Result(m, enabled = applying == null) { chosen = m } }
        }
    }
    chosen?.let { m -> MatchDialog(m, { cover -> chosen = null; apply(m, cover) }) { chosen = null } }
}

@Composable
private fun Result(m: RommMatch, enabled: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().pressable(R.radiusCard, enabled, onClick).background(R.glass).border(1.dp, R.border, R.radiusCard).padding(14.dp)) {
        Cover(m.covers.firstOrNull()?.second, m.name, Modifier.width(64.dp).aspectRatio(UPRIGHT), px = 240, load = Pictures::sourceCover)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(m.name, style = MaterialTheme.typography.titleMedium)
            if (m.summary.isNotBlank()) { Spacer(Modifier.height(4.dp)); Muted(m.summary, maxLines = 2) }
            Spacer(Modifier.height(8.dp))
            BalancedRow(gap = 6.dp) { m.sources.forEach { Tag(MetadataSources.name(it)) } }
        }
    }
}

/** The last word on a match, with the choice of cover where the sources have several. */
@Composable
private fun MatchDialog(m: RommMatch, onMatch: (String?) -> Unit, onDismiss: () -> Unit) {
    var cover by remember { mutableStateOf(m.covers.firstOrNull()?.second) }
    val scroll = rememberScrollState()
    CompositionLocalProvider(LocalFocusSpots provides null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            modifier = Modifier.dialogWidth().dialogScroll(scroll), properties = DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("Match with ${m.name}?", maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(Modifier.fadeEnds(scroll).verticalScroll(scroll)) {
                    Text("Changes the name, details and cover on RomM, not the file.")
                    if (m.covers.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        Eyebrow("Cover")
                        Spacer(Modifier.height(8.dp))
                        Row(Modifier.horizontalScroll(rememberScrollState()).padding(4.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            m.covers.forEach { (source, url) ->
                                val on = url == cover
                                Column(Modifier.width(88.dp).pressable(R.radiusArt) { cover = url }, horizontalAlignment = Alignment.CenterHorizontally) {
                                    Cover(url, m.name, Modifier.width(64.dp).aspectRatio(UPRIGHT).border(if (on) 3.dp else 1.dp, if (on) R.brandLight else R.border, R.radiusArt), px = 240, load = Pictures::sourceCover)
                                    Text(MetadataSources.name(source), style = MaterialTheme.typography.labelMedium, color = if (on) R.brandLight else Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(4.dp))
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { Btn("Match", { onMatch(cover) }, kind = BtnKind.PRIMARY) },
            dismissButton = { Btn("Cancel", onDismiss, kind = BtnKind.TEXT) },
        )
    }
}
