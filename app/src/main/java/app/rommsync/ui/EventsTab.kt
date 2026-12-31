package app.rommsync.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.AddBox
import androidx.compose.material.icons.outlined.AdminPanelSettings
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Radar
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.EVENT_KINDS
import app.rommsync.data.by
import app.rommsync.data.eventText
import app.rommsync.data.failed
import app.rommsync.data.time
import app.rommsync.romm.EventFilter
import app.rommsync.romm.RommEvent
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** How far back the events shown go, in days; null for all. */
private val SINCE = listOf<Pair<Int?, String>>(null to "Any time", 0 to "Today", 6 to "Last 7 days", 29 to "Last 30 days")

/** What was done on RomM, as its web UI lists it: by day, the newest first. An admin sees everyone's, others their own. */
@Composable
internal fun EventsTab(nav: Nav, pad: Dp) {
    val log = App.eventLog
    val state by log.state.collectAsStateWithLifecycle()
    var user by rememberSaveable { mutableStateOf<Int?>(null) }
    var kind by rememberSaveable { mutableStateOf<String?>(null) }
    var days by rememberSaveable { mutableStateOf<Int?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var loads by remember { mutableIntStateOf(0) }
    val today = LocalDate.ofEpochDay(today())
    val filter = remember(user, kind, days, search, today) {
        EventFilter(user, kind, search, days?.let { today.minusDays(it.toLong()).atStartOfDay(ZoneId.systemDefault()).toInstant().toString() })
    }
    val list = rememberLazyListState()
    LaunchedEffect(filter, loads) {
        // Not at each letter.
        if (filter.search != log.state.value.filter.search) delay(350)
        val other = filter != log.state.value.filter
        log.load(filter)
        if (other) list.scrollToItem(0)
    }
    LaunchedEffect(list) { snapshotFlow { list.layoutInfo.run { (visibleItemsInfo.lastOrNull()?.index ?: 0) to totalItemsCount } }.collect { (last, all) -> if (all > 0 && last >= all - 20 && log.state.value.error == null) log.more() } }
    ToTopOnLeavingUp { list.animateScrollToItem(0) }
    val library by App.library.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val rows = remember(state.events) { byDay(state.events) }
    LazyColumn(Modifier.fadeTop(list), state = list, contentPadding = PaddingValues(pad, 4.dp, pad, 32.dp)) {
        item(key = "tools") {
            SizedBox(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
                val field = @Composable { m: Modifier -> DpadField { SearchBox(search, { search = it }, "Search events", m.then(it)) } }
                val rest = @Composable {
                    if (state.actors.size > 1 || user != null) FilterMenu("User", listOf<Pair<Int?, String>>(null to "All users") + state.actors.toList().sortedBy { it.second.lowercase() }, user, { user = it })
                    FilterMenu("Category", listOf<Pair<String?, String>>(null to "All categories") + EVENT_KINDS, kind, { kind = it })
                    FilterMenu("When", SINCE, days, { days = it })
                }
                if (maxWidth >= 720.dp * LocalDensity.current.fontScale) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.weight(1f)) { field(Modifier.fillMaxWidth()) }; rest() }
                else Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    field(Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) { rest() }
                }
            }
        }
        if (state.events.isEmpty()) item(key = "none") {
            val narrowed = filter != EventFilter()
            when {
                state.error != null -> Column {
                    Muted(state.error!!, color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(8.dp))
                    Btn("Try again", { loads++ }, kind = BtnKind.OUTLINED)
                }
                !state.asked || state.busy -> Loading()
                else -> EmptyState(if (narrowed) Icons.Outlined.SearchOff else Icons.Outlined.Timeline, if (narrowed) "No matches" else "No events yet", if (narrowed) "No events match these filters." else "Nothing has been recorded yet.")
            }
        }
        items(rows, key = { it.key }, contentType = { it.event == null }) { r ->
            if (r.event == null) Text(dayName(r.day, today), style = MaterialTheme.typography.titleSmall, color = Tone.muted, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
            else {
                val e = r.event
                val to = target(e)?.takeIf { s -> when (s) { is Screen.Game -> library.game(s.key) != null; is Screen.Platform -> library.platform(s.key) != null; else -> false } }
                val back = nav.returnKey("events") { rows.map { it.key } } == r.key
                EventRow(e, r.first, r.last, Modifier.returnFocus(nav, back), to?.let { { nav.go(it, Spot("events", r.key)) } })
            }
        }
        if (state.events.isNotEmpty() && (state.busy || state.error != null)) item(key = "more") {
            Column(Modifier.padding(top = 12.dp)) {
                state.error?.let { Muted(it, color = MaterialTheme.colorScheme.error); Btn("Try again", { scope.launch { if (state.more) log.more() else log.load(filter) } }, kind = BtnKind.OUTLINED) } ?: Loading()
            }
        }
    }
}

/** A line of the list: a day, or an event on it, which may be the day's [first] or [last]. */
private class EventLine(val key: String, val day: LocalDate?, val event: RommEvent? = null, val first: Boolean = false, val last: Boolean = false)

private fun byDay(events: List<RommEvent>): List<EventLine> {
    val zone = ZoneId.systemDefault()
    // In the order RomM gave them, in which a day isn't left and come back to.
    val days = LinkedHashMap<LocalDate?, MutableList<RommEvent>>()
    events.forEach { e -> days.getOrPut(e.time()?.atZone(zone)?.toLocalDate()) { mutableListOf() } += e }
    return days.flatMap { (day, l) -> listOf(EventLine("day $day", day)) + l.mapIndexed { i, e -> EventLine("${e.id}", day, e, i == 0, i == l.lastIndex) } }
}

private fun dayName(day: LocalDate?, today: LocalDate): String = when (day) {
    null -> "Some time"
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> day.format(DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(java.util.Locale.getDefault(), if (day.year == today.year) "EEEEMMMMd" else "EEEEMMMMdyyyy")))
}

/** The page of what [e] was done to, if the app has one and it wasn't deleted. */
private fun target(e: RommEvent): Screen? = if (e.targetId == null || e.action.endsWith(".delete")) null else when (e.targetType) {
    "rom" -> Screen.Game("r${e.targetId}")
    "platform" -> Screen.Platform("p${e.targetId}")
    else -> null
}

/** An event, on a line down the day that joins it to those before and after. */
@Composable
private fun EventRow(e: RommEvent, first: Boolean, last: Boolean, modifier: Modifier, open: (() -> Unit)?) {
    val (title, detail) = remember(e) { eventText(e) }
    val color = tone(e)
    val time = remember(e) { e.time()?.atZone(ZoneId.systemDefault())?.format(DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)).orEmpty() }
    // One that leads nowhere takes the focus too, or the D-pad would skip over rows of them.
    Row(modifier.fillMaxWidth().then(if (open != null) Modifier.pressable(R.radiusMd, onClick = open) else Modifier.focusRing(R.radiusMd).focusable()).height(IntrinsicSize.Min).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(time, Modifier.width(with(LocalDensity.current) { 62.sp.toDp() }), style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1)
        Box(Modifier.width(32.dp).fillMaxHeight(), contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxHeight()) {
                Box(Modifier.weight(1f).width(2.dp).background(if (first) Color.Transparent else R.borderStrong))
                Box(Modifier.weight(1f).width(2.dp).background(if (last) Color.Transparent else R.borderStrong))
            }
            Box(Modifier.size(30.dp).clip(CircleShape).background(R.bg).background(color.copy(alpha = 0.16f)).border(1.dp, color.copy(alpha = 0.4f), CircleShape), contentAlignment = Alignment.Center) {
                Icon(icon(e.action), null, tint = color, modifier = Modifier.size(16.dp))
            }
        }
        Column(Modifier.weight(1f).padding(start = 12.dp, top = 8.dp, bottom = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 3, overflow = TextOverflow.Ellipsis) }
            Text(listOfNotNull(e.by(), e.device, e.ip).joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = Tone.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** By what kind of thing it was, as in RomM's web UI; red for what failed. */
@Composable
private fun tone(e: RommEvent): Color = if (e.failed()) R.danger else when (e.category) {
    "consumption" -> R.brandLight
    "library" -> R.info
    "collections" -> R.accent
    "security" -> R.warning
    else -> MaterialTheme.colorScheme.secondary
}

private fun icon(action: String): ImageVector = when (action) {
    "rom.download", "rom.bulk_download" -> Icons.Outlined.FileDownload
    "rom.player_load" -> Icons.Outlined.SportsEsports
    "rom.play" -> Icons.Outlined.PlayCircle
    "rom.upload" -> Icons.Outlined.FileUpload
    "rom.create" -> Icons.Outlined.AddBox
    "rom.match" -> Icons.Outlined.Link
    "rom.unmatch" -> Icons.Outlined.LinkOff
    "rom.lock", "auth.password_reset", "auth.password_reset_request" -> Icons.Outlined.Lock
    "platform.create" -> Icons.Outlined.SportsEsports
    "firmware.upload" -> Icons.Outlined.Memory
    "config.update" -> Icons.Outlined.Settings
    "scan.start", "scan.finish" -> Icons.Outlined.Radar
    "scan.stop" -> Icons.Outlined.StopCircle
    "task.run" -> Icons.Outlined.TaskAlt
    "auth.login", "auth.login_failed" -> Icons.AutoMirrored.Outlined.Login
    "user.permissions_edit" -> Icons.Outlined.AdminPanelSettings
    "user.ra_login_set", "user.ra_login_clear" -> Icons.Outlined.EmojiEvents
    "visibility.hide" -> Icons.Outlined.VisibilityOff
    "visibility.unhide" -> Icons.Outlined.Visibility
    "device.approve" -> Icons.Outlined.PhoneAndroid
    else -> when {
        action.endsWith("delete") -> Icons.Outlined.DeleteOutline
        action.startsWith("collection.") || action.startsWith("smart_collection.") -> Icons.Outlined.BookmarkBorder
        action.startsWith("user.") -> Icons.Outlined.AccountCircle
        action.startsWith("permission_group.") -> Icons.Outlined.AdminPanelSettings
        action.startsWith("client_token.") -> Icons.Outlined.Key
        action.endsWith(".edit") -> Icons.Outlined.Edit
        else -> Icons.AutoMirrored.Outlined.HelpOutline
    }
}
