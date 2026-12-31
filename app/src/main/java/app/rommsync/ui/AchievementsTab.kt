package app.rommsync.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.rommsync.data.App
import app.rommsync.data.GameItem
import app.rommsync.data.earnedOn
import app.rommsync.jobs.said
import app.rommsync.romm.RaStanding
import app.rommsync.romm.RommAchievement
import app.rommsync.romm.RommEarned
import app.rommsync.romm.RommRaGame
import app.rommsync.romm.RommRaUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How many are listed at first, and added each time more are asked for: a game can have hundreds. */
private const val PAGE = 40

/** The game's achievements on RetroAchievements and how the user stands with them, both as RomM last saw them. */
@Composable
internal fun Achievements(g: GameItem) {
    val romId = g.romId
    if (romId == null) {
        NotePanel("Achievements", Icons.Outlined.EmojiEvents, "Upload this game to see its achievements.")
        return
    }
    var got by remember(romId) { mutableStateOf<Pair<RommRaGame, RommRaUser>?>(null) }
    var unreachable by remember(romId) { mutableStateOf<String?>(null) }
    var loads by remember { mutableIntStateOf(0) }
    LaunchedEffect(romId, loads) {
        unreachable = null
        withContext(Dispatchers.IO) { runCatching { App.remote.client().let { it.achievements(romId) to it.raUser() } } }.onSuccess { got = it }.onFailure { unreachable = it.said() }
    }
    unreachable?.let {
        NotePanel("Achievements", Icons.Outlined.EmojiEvents, it) { loads++ }
        return
    }
    val (game, user) = got ?: return Loading()
    if (game.achievements.isEmpty()) {
        NotePanel("Achievements", Icons.Outlined.EmojiEvents, "RomM has no achievements for this game.")
        return
    }
    val progress = remember(got) { user.of(game) }
    val standing = remember(got) { RaStanding.of(game, progress) }
    val linked = !user.username.isNullOrBlank()
    Summary(standing, progress?.award, user.username?.takeIf { linked }, game.otherCopy)
    Spacer(Modifier.height(16.dp))

    var show by rememberSaveable(romId) { mutableStateOf("all") }
    var shown by rememberSaveable(romId, show) { mutableIntStateOf(PAGE) }
    // With none earned, or all of them, there's nothing to tell apart.
    val mixed = standing.earned in 1 until standing.achievements.size
    val list = standing.achievements.filter { (_, e) -> !mixed || show == "all" || (show == "earned") == (e != null) }
    // With the D-pad, on to the first of those added: the button moves down past them all, or goes.
    var added by remember(romId, show) { mutableIntStateOf(-1) }
    val first = remember { FocusRequester() }
    val input = LocalInputModeManager.current
    LaunchedEffect(added) {
        if (added < 0 || input.inputMode == InputMode.Touch) return@LaunchedEffect
        withFrameNanos { }
        runCatching { first.requestFocus() }
    }
    Panel(padding = 12) {
        Row(Modifier.fillMaxWidth().padding(start = 8.dp, top = 8.dp, end = 8.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(if (!mixed || show == "all") "All achievements" else if (show == "earned") "Earned" else "Not earned", Modifier.weight(1f), icon = Icons.Outlined.EmojiEvents)
            if (mixed) FilterIconMenu(
                "Show", listOf("all" to "All", "earned" to "Earned", "left" to "Not earned"),
                mapOf("all" to standing.achievements.size, "earned" to standing.earned, "left" to standing.achievements.size - standing.earned),
                show, { show = it }, Modifier.overhang(4.dp, 8.dp),
            )
        }
        // Keyed, so that no row starts with the picture of the one it takes the place of.
        list.take(shown).forEachIndexed { i, (a, e) -> key(a.id ?: "at$i") { AchievementRow(a, e, if (i == added) Modifier.focusRequester(first) else Modifier) } }
    }
    if (list.size > shown) {
        Spacer(Modifier.height(16.dp))
        Btn("Show ${minOf(PAGE, list.size - shown)} more", { added = shown; shown += PAGE }, icon = Icons.Outlined.ExpandMore)
    }
}

@Composable
private fun Summary(s: RaStanding, award: String?, username: String?, otherCopy: Boolean) {
    Panel {
        PanelTitle(if (username == null) "${s.achievements.size} achievements" else "${s.earned} of ${s.achievements.size} earned", Icons.Outlined.EmojiEvents)
        Spacer(Modifier.height(16.dp))
        if (username != null) {
            Progress(s.earned.toFloat() / s.achievements.size)
            Spacer(Modifier.height(16.dp))
        }
        BalancedRow(lineGap = 8.dp) {
            Tag(if (username == null) "${s.points} points" else "${s.pointsEarned} of ${s.points} points")
            if (s.hardcore > 0) Tag("${s.hardcore} in hardcore")
            awardName(award)?.let { Tag(it, R.success, Icons.Outlined.EmojiEvents) }
        }
        if (username == null) {
            Spacer(Modifier.height(16.dp))
            Muted("Add your RetroAchievements username in RomM to see your progress.")
        }
        if (otherCopy) {
            Spacer(Modifier.height(16.dp))
            Tag("RetroAchievements doesn't list this version, so achievements may not unlock", R.warning, Icons.Outlined.WarningAmber)
        }
    }
}

/** What RetroAchievements calls the highest award for the game. */
private fun awardName(kind: String?): String? = when (kind) {
    "beaten-softcore" -> "Beaten"
    "beaten-hardcore" -> "Beaten in hardcore"
    "completed" -> "Completed"
    "mastered" -> "Mastered"
    else -> null
}

@Composable
private fun AchievementRow(a: RommAchievement, e: RommEarned?, modifier: Modifier) {
    // Takes the focus, so the D-pad goes through the list rather than past it. Read out as one.
    Row(
        modifier.fillMaxWidth().focusRing(R.radiusChip, gap = 1.dp).focusable().semantics(mergeDescendants = true) {}.padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Badge(if (e != null) a.badgePath else a.lockedPath)
        Spacer(Modifier.width(16.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // The points only take room from the title, so the chips have the row's width to be side by side.
            Row {
                Text(a.title.orEmpty(), Modifier.weight(1f).alignByBaseline(), style = MaterialTheme.typography.titleSmall, color = if (e != null) MaterialTheme.colorScheme.onSurface else Tone.muted)
                a.points?.let { Spacer(Modifier.width(16.dp)); Text(if (it == 1) "1 point" else "$it points", Modifier.alignByBaseline(), style = MaterialTheme.typography.labelLarge, color = Tone.muted) }
            }
            a.description?.takeIf { it.isNotBlank() }?.let { Muted(it) }
            val on = earnedOn(e)
            val type = when (a.type) { "progression" -> "Progression"; "win_condition" -> "Beats the game"; "missable" -> "Missable"; else -> null }
            if (e != null || type != null) BalancedRow(Modifier.padding(top = 8.dp), lineGap = 8.dp) {
                if (e != null) Tag(listOfNotNull("Earned", on).joinToString(" ") + if (!e.dateHardcore.isNullOrBlank()) " · Hardcore" else "", R.success)
                type?.let { Tag(it, if (a.type == "missable") R.warning else R.info) }
            }
        }
    }
}

/** An achievement's picture, or a cup until it's there. */
@Composable
private fun Badge(path: String?) {
    val key = path?.let(Pictures::badgeKey)
    val image by produceState(key?.let(Pictures::peek), key) {
        value = key?.let(Pictures::peek)
        if (path != null && value == null) value = Pictures.badge(path)
    }
    Box(Modifier.size(48.dp).clip(R.radiusChip).background(R.glass), contentAlignment = Alignment.Center) {
        image?.let { Image(it, null, Modifier.fillMaxSize()) } ?: Icon(Icons.Outlined.EmojiEvents, null, tint = Tone.faint)
    }
}
