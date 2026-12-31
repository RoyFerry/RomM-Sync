package app.rommsync.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Environment
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.automirrored.outlined.Subject
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.rommsync.data.App
import app.rommsync.data.LOGS_SCOPE
import app.rommsync.data.LOG_LEVELS
import app.rommsync.data.LogLine
import app.rommsync.data.shownLogs
import app.rommsync.jobs.said
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** How often RomM is asked for new lines while they're in view. */
private const val EVERY_MS = 3_000L
private val CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss")
private val MONO = TextStyle(fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 18.sp, letterSpacing = 0.sp)

private fun copy(context: Context, text: String, said: String) {
    val done = runCatching { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("RomM log", text)) }
    Toast.makeText(context, if (done.isSuccess) said else "Couldn't copy: too much text", Toast.LENGTH_SHORT).show()
}

/** RomM's own log as its web UI has it: the newest line first, by level, module and text. A line that's tapped is copied. */
@Composable
internal fun LogsTab(pad: Dp) {
    val logs = App.serverLogs
    val state by logs.state.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf(false) }
    var paused by rememberSaveable { mutableStateOf(false) }
    var level by rememberSaveable { mutableStateOf<String?>(null) }
    var module by rememberSaveable { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // Not asked for at all where it's known that RomM would refuse.
    val refused = state.refused || App.lacks(LOGS_SCOPE)
    LaunchedEffect(paused, refused) {
        if (!paused && !refused) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { while (true) { logs.refresh(); delay(EVERY_MS) } }
    }
    if (asking) ApproveAgain("Reading RomM's log needs an admin's approval.", setOf(LOGS_SCOPE)) { ok -> asking = false; if (ok) logs.forget() }
    if (refused) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) {
            EmptyState(Icons.Outlined.Lock, "Not allowed yet", "Reading RomM's log needs an admin's approval.") { Btn("Ask for approval", { asking = true }, kind = BtnKind.PRIMARY) }
        }
        return
    }
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val modules = remember(state.lines) { state.lines.map { it.log.module }.filter { it.isNotEmpty() }.distinct().sorted() }
    val shown = remember(state.lines, level, module, search) { shownLogs(state.lines, level, module, search).asReversed() }
    fun all() = shown.asReversed().joinToString("\n") { it.text }
    Column(Modifier.fillMaxSize().padding(start = pad, end = pad, top = 4.dp, bottom = 12.dp)) {
        SizedBox(Modifier.fillMaxWidth()) {
            val field = @Composable { m: Modifier -> DpadField { SearchBox(search, { search = it }, "Search logs", m.then(it)) } }
            val rest = @Composable {
                FilterMenu("Level", listOf<Pair<String?, String>>(null to "All levels") + LOG_LEVELS.map { it to it }, level, { level = it })
                // One chosen stays a choice when its last line is gone.
                FilterMenu("Module", listOf<Pair<String?, String>>(null to "All modules") + (modules + listOfNotNull(module)).distinct().map { it to it }, module, { module = it })
                IconBtn(if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause, if (paused) "Resume" else "Pause", { paused = !paused })
                IconBtn(Icons.Outlined.ContentCopy, "Copy to clipboard", { copy(context, all(), "Logs copied") }, enabled = shown.isNotEmpty())
                IconBtn(Icons.Outlined.FileDownload, "Download", {
                    val text = all()
                    scope.launch {
                        val said = withContext(Dispatchers.IO) { runCatching { save(text) } }.fold({ "Saved to Download/${it.name}" }, { "Couldn't save: ${it.said()}" })
                        Toast.makeText(context, said, Toast.LENGTH_LONG).show()
                    }
                }, enabled = shown.isNotEmpty())
                IconBtn(Icons.Outlined.DeleteSweep, "Clear", { logs.clear() }, enabled = state.lines.isNotEmpty())
            }
            // On one line that scrolls: more of them would leave a handheld little room for the log.
            if (maxWidth >= 820.dp * LocalDensity.current.fontScale) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { field(Modifier.fillMaxWidth()) }; rest() }
            else Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { field(Modifier.width(150.dp)); rest() }
        }
        state.error?.let { Spacer(Modifier.height(6.dp)); Muted(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(8.dp))
        Box(Modifier.weight(1f).fillMaxWidth().clip(R.radiusMd).background(R.glass).border(1.dp, R.border, R.radiusMd)) {
            when {
                shown.isNotEmpty() -> Lines(shown) { copy(context, it.text, "Line copied") }
                !state.asked -> Loading(Modifier.padding(16.dp))
                state.lines.isNotEmpty() -> Column(Modifier.verticalScroll(rememberScrollState())) { EmptyState(Icons.Outlined.SearchOff, "No matches", "No logs match your filters.") }
                state.error == null -> Column(Modifier.verticalScroll(rememberScrollState())) { EmptyState(Icons.AutoMirrored.Outlined.Subject, "No logs yet", if (paused) "Paused." else "New lines show up here.") }
            }
        }
    }
}

/** Keeps [text] in the device's Download folder. */
private fun save(text: String): File {
    val name = "romm-logs-" + LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmmss")) + ".txt"
    @Suppress("DEPRECATION") // The app has all-files access, and says where it put it.
    val dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).apply { mkdirs() }
    return File(dir, name).apply { writeText(text + "\n") }
}

@Composable
private fun Lines(lines: List<LogLine>, onCopy: (LogLine) -> Unit) = SizedBox(Modifier.fillMaxSize()) {
    val room = maxWidth
    val list = rememberLazyListState()
    val across = rememberScrollState()
    val scope = rememberCoroutineScope()
    ToTopOnLeavingUp { list.animateScrollToItem(0) }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val letter = remember(density) { measurer.measure("M".repeat(100), MONO).size.width / 100f }
    fun wide(letters: Int): Dp = with(density) { (letters * letter).toDp() }
    // Lines go on past the edge, all scrolled as one. They're as wide as the longest, which their fixed letters tell.
    val longest = remember(lines) { lines.maxOf { HEAD + it.log.module.length + 3 + minOf(it.message.length, LONGEST) } }
    val top by remember { derivedStateOf { list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0 } }
    // At the top, new ones come into view; further down what's read stays put, as each has its key.
    val newest = lines.first().id
    val had = remember { mutableLongStateOf(newest) }
    SideEffect { if (had.longValue != newest) { had.longValue = newest; if (list.firstVisibleItemIndex == 0 && !list.isScrollInProgress) list.requestScrollToItem(0) } }
    val step = with(density) { 240.dp.toPx() }
    Box(Modifier.fillMaxSize().onPreviewKeyEvent { e ->
        val by = when (e.key) { Key.DirectionRight -> step; Key.DirectionLeft -> -step; else -> return@onPreviewKeyEvent false }
        val can = if (by > 0) across.canScrollForward else across.canScrollBackward
        if (can && e.type == KeyEventType.KeyDown) scope.launch { across.animateScrollBy(by) }
        can
    }.horizontalScroll(across)) {
        LazyColumn(Modifier.width(maxOf(room, wide(longest) + 36.dp)).fillMaxHeight(), state = list, contentPadding = PaddingValues(vertical = 6.dp)) {
            items(lines, key = { it.id }) { l ->
                Row(Modifier.fillMaxWidth().focusRing(R.radiusChip, gap = (-2).dp).clickable(onClickLabel = "Copy") { onCopy(l) }.padding(horizontal = 12.dp, vertical = 3.dp)) {
                    val time = remember(l.id) { Instant.ofEpochMilli(l.log.ts).atZone(ZoneId.systemDefault()).format(CLOCK) }
                    Text(time, Modifier.width(wide(10)), style = MONO, color = Tone.faint, maxLines = 1)
                    Text(l.log.level, Modifier.width(wide(10)), style = MONO, color = levelColor(l.log.level), fontWeight = FontWeight.Bold, maxLines = 1)
                    if (l.log.module.isNotEmpty()) Text("[${l.log.module}] ", style = MONO, color = Tone.muted, maxLines = 1, softWrap = false)
                    Text(remember(l.id) { if (l.message.length > LONGEST) l.message.take(LONGEST - 1) + "…" else l.message }, style = MONO, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                }
            }
        }
    }
    if (!top) Btn("Jump to latest", { scope.launch { list.animateScrollToItem(0) } }, Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp), kind = BtnKind.PRIMARY, icon = Icons.Outlined.ArrowUpward)
}

/** How many letters the time and the level take. */
private const val HEAD = 20
/** How many letters of a message are shown; it's copied whole. Compose can't lay out a row as wide as a long traceback on one line. */
private const val LONGEST = 2_000

@Composable
private fun levelColor(level: String): Color = when (level.uppercase()) {
    "DEBUG" -> R.brandLight
    "INFO" -> R.success
    "WARNING" -> R.warning
    "ERROR", "CRITICAL" -> R.danger
    else -> Tone.muted
}
