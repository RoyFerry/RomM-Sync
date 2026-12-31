package app.rommsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.said
import app.rommsync.data.App
import app.rommsync.data.CompressPlan
import app.rommsync.data.Compressing
import app.rommsync.data.Compression
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private fun games(n: Int) = "$n ${if (n == 1) "game" else "games"}"

/**
 * What the chip leading to the compression page says: that games could be compressed, or are being. Null
 * where there's nothing to say, also while the server has compression turned off. With [platformId], of that platform alone;
 * [short] is for where there's little room.
 */
@Composable
fun compressChip(platformId: Int? = null, short: Boolean = false): String? {
    val conversion by App.compression.conversion.collectAsStateWithLifecycle()
    val now by App.compression.now.collectAsStateWithLifecycle()
    val all by App.plans.collectAsStateWithLifecycle()
    val plans = all?.filter { platformId == null || it.id == platformId }.orEmpty()
    now?.let { c -> if (platformId == null || platformId == c.platformId) return (if (short) "Compressing" else "Compressing ${c.platform} on RomM") + if (c.total > 0) " · ${c.done} of ${c.total}" else "" }
    if (conversion?.enabled != true) return null
    val n = plans.sumOf { it.games.size }
    return if (n == 0) null else if (platformId == null && !short) "${games(n)} on RomM could be compressed" else "$n could be compressed"
}

/** The switch for having RomM compress uploads. */
@Composable
fun CompressUploadsRow() {
    val on by App.settings.compressUploads.collectAsStateWithLifecycle()
    val conversion by App.compression.conversion.collectAsStateWithLifecycle()
    val asking = rememberAsking("tasks.run", "Compression needs an admin's approval.", regardless = false)
    val hint = "After an upload, RomM compresses that platform's matched games." + when {
        conversion?.enabled == false -> " Compression is off on this RomM."
        conversion?.formats?.isEmpty() == true -> " No formats chosen yet."
        else -> ""
    }
    SwitchRow("Compress uploads", hint, on) { want -> if (want) asking { App.settings.setCompressUploads(true) } else App.settings.setCompressUploads(false) }
}

/** The formats RomM keeps each platform's games in, and compressing those that aren't in them yet. */
@Composable
fun CompressionScreen(compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val scope = rememberCoroutineScope()
    val conversion by App.compression.conversion.collectAsStateWithLifecycle()
    val now by App.compression.now.collectAsStateWithLifecycle()
    val library by App.library.collectAsStateWithLifecycle()
    val known by App.plans.collectAsStateWithLifecycle()
    val plans = known.orEmpty()
    var loads by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<List<CompressPlan>?>(null) }
    var suggesting by remember { mutableStateOf<List<CompressPlan>?>(null) }
    val asking = rememberAsking(
        setOf("platforms.write", "tasks.run"), "Compression needs an admin's approval.", regardless = false,
    )
    LaunchedEffect(loads) {
        busy = true
        error = withContext(Dispatchers.IO) { runCatching { App.compression.refresh() } }.exceptionOrNull()?.said()
        busy = false
    }
    /** Chooses platforms' formats on RomM, by slug. */
    fun choose(formats: Map<String, String?>) = asking {
        busy = true
        error = null
        scope.launch {
            error = withContext(Dispatchers.IO) { runCatching {
                try { App.remote.client().setFormats(formats) } finally { runCatching { App.compression.refresh() } }
            } }.exceptionOrNull()?.said()
            busy = false
        }
    }
    val reload: @Composable () -> Unit = { Btn(if (error != null && conversion == null) "Try again" else "Reload", { loads++ }, kind = BtnKind.OUTLINED, icon = Icons.Outlined.Refresh, enabled = !busy) }
    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Muted("Converts games on RomM to smaller formats. Files on this device don't change.")
        error?.let { Muted(it, color = MaterialTheme.colorScheme.error) }
        now?.let { NowPanel(it) }
        val c = conversion
        when {
            c == null -> if (busy) Loading() else if (error == null) Muted("This RomM version can't compress games.")
            !c.enabled -> Panel {
                PanelTitle("Turned off on this RomM", Icons.Outlined.PowerSettingsNew)
                Spacer(Modifier.height(12.dp))
                Muted("Set ROM_CONVERTO_ENABLED=true in RomM's environment, restart it, then reload.")
            }
            else -> {
                Panel { CompressUploadsRow() }
                val ready = plans.filter { it.ready }
                val open = plans.filter { it.format == null && it.games.isNotEmpty() }
                if (!c.writable) Muted("Can't save: RomM's config.yml is missing or read-only.", color = R.warning)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (ready.isNotEmpty()) Btn("Compress ${games(ready.sumOf { it.toTry })}", { confirm = ready }, kind = BtnKind.PRIMARY, icon = Icons.Outlined.Compress, enabled = !busy && now == null)
                        if (open.isNotEmpty() && c.writable) Btn("Use the suggested formats", { suggesting = open }, icon = Icons.Outlined.AutoAwesome, enabled = !busy)
                    }
                    // A narrow screen has no room for the word beside the others.
                    if (compact) IconBtn(Icons.Outlined.Refresh, "Reload", { loads++ }, enabled = !busy) else reload()
                }
                if (library.at == 0L) Muted("Compare with RomM first.")
                else if (known?.isEmpty() == true) Muted("No games to compress.")
                plans.forEach { p -> key(p.id) { PlanPanel(p, c.writable && !busy, !busy && now == null, { choose(mapOf(p.slug to it)) }) { confirm = listOf(p) } } }
            }
        }
        if (conversion?.enabled != true && !busy) reload()
    }
    suggesting?.let { chosen ->
        val uploads by App.settings.compressUploads.collectAsStateWithLifecycle()
        Confirm(
            "Use the suggested formats?",
            "Changes for everyone on this RomM: " + chosen.joinToString { "${it.name} from Off to ${it.suggested.uppercase()}" } + ".\n\n" +
                if (uploads) "Uploads will be compressed from now on, along with other games on their platform." else "Nothing is compressed until you choose to.",
            "Use them", { choose(chosen.associate { it.slug to it.suggested }) }, { suggesting = null },
        )
    }
    confirm?.let { chosen ->
        val n = chosen.sumOf { it.toTry }
        Confirm(
            "Compress ${games(n)} on RomM?",
            "Converts " + chosen.joinToString { "${it.name} to ${it.format!!.uppercase()}" } + " and deletes the originals. " +
                "Check that your emulators support the new format. This can take hours, and a platform can't be stopped once started.",
            "Compress", { asking { App.compression.compress(chosen) } }, { confirm = null }, danger = true,
        )
    }
}

@Composable
private fun NowPanel(c: Compressing) {
    Panel {
        PanelTitle("Compressing ${c.platform}", Icons.Outlined.Compress)
        Spacer(Modifier.height(12.dp))
        Muted(c.waiting ?: if (c.total > 0) "${c.done} of ${games(c.total)}" else "Starting…")
        Spacer(Modifier.height(8.dp))
        Progress(if (c.total > 0 && c.waiting == null) c.done.toFloat() / c.total else null)
        if (c.queued > 0) {
            Spacer(Modifier.height(12.dp))
            Muted("${c.queued} more ${if (c.queued == 1) "platform" else "platforms"} after this one")
            Spacer(Modifier.height(8.dp))
            Btn("Stop after ${c.platform}", { App.compression.stopAfterThis() }, kind = BtnKind.DANGER)
        }
    }
}

@Composable
private fun PlanPanel(p: CompressPlan, canChoose: Boolean, canCompress: Boolean, onChoose: (String?) -> Unit, onCompress: () -> Unit) {
    Panel {
        PanelTitle(p.name, Icons.Outlined.SportsEsports)
        Spacer(Modifier.height(12.dp))
        val other = p.format?.takeIf { it !in p.options }
        Muted(
            when {
                other != null -> "Set to ${other.uppercase()} in RomM, which doesn't compress."
                p.games.isEmpty() -> "Nothing to compress."
                p.format == null -> "${games(p.games.size)}, ${sizeText(p.bytes)}, could be compressed to ${p.suggested.uppercase()}."
                else -> "${games(p.games.size)}, ${sizeText(p.bytes)}, not in ${p.format.uppercase()} yet."
            },
        )
        if (p.unmatched > 0) Muted("${p.unmatched} unmatched ${if (p.unmatched == 1) "game" else "games"} skipped.")
        if (p.failed.isNotEmpty()) Muted("Couldn't compress ${p.failed.take(3).joinToString { it.name ?: it.fsName }}${if (p.failed.size > 3) " and ${p.failed.size - 3} more" else ""}. See the server's log.", color = R.warning)
        Spacer(Modifier.height(12.dp))
        Choice(
            listOf<Pair<String?, String>>(null to "Off") + p.options.map { it to it.uppercase() } + listOfNotNull(other?.let { it to it.uppercase() }),
            p.format, { if (it != p.format) onChoose(it) }, enabled = canChoose,
        )
        if (p.ready || p.failed.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            Btn(if (p.ready) "Compress ${p.name}" else "Try again", onCompress, kind = BtnKind.TONAL, icon = Icons.Outlined.Compress, enabled = canCompress)
        }
    }
}
