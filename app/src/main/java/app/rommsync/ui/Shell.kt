package app.rommsync.ui

import androidx.compose.material.icons.outlined.Dns
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.rommsync.data.Library
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.animation.core.tween
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.material.icons.outlined.AutoMode
import app.rommsync.data.AddressMode
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.res.painterResource
import kotlinx.coroutines.flow.SharedFlow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableSharedFlow
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.focusGroup
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.sp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.border
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material.icons.outlined.VpnLock
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import kotlinx.coroutines.delay

/** Where the user is. */
sealed interface Screen {
    data object Home : Screen
    data object Platforms : Screen
    data class Platform(val key: String) : Screen
    data class Game(val key: String) : Screen
    data object Saves : Screen
    data object Transfers : Screen
    data object Settings : Screen
    data object Ignored : Screen
    data object Check : Screen
    data class Match(val key: String) : Screen
    data object Sources : Screen
    data object Compression : Screen
    data class Firmware(val key: String) : Screen
    data object Android : Screen
    data object Server : Screen
    data object Widgets : Screen
    data object Anniversaries : Screen
    data object SaveFolders : Screen
    data object StateFolders : Screen
}

enum class Tab(val label: String, val root: Screen, val icon: ImageVector, val selectedIcon: ImageVector) {
    HOME("Home", Screen.Home, Icons.Outlined.Home, Icons.Filled.Home),
    PLATFORMS("Platforms", Screen.Platforms, Icons.Outlined.SportsEsports, Icons.Filled.SportsEsports),
    SAVES("Saves", Screen.Saves, Icons.Outlined.Save, Icons.Filled.Save),
    TRANSFERS("Transfers", Screen.Transfers, Icons.Outlined.SwapVert, Icons.Filled.SwapVert),
}

/** A screen in a tab: the same game can be open in two of them. */
data class Place(val tab: Tab, val screen: Screen)

/** A back stack of screens for each tab, the bottom one its root. A tab keeps its own while another is open. */
class Nav {
    private val stacks = Tab.entries.associateWith { mutableStateListOf(it.root) }
    /** What opened each screen above the bottom one. */
    private val openedFrom = Tab.entries.associateWith { ArrayDeque<Spot>() }
    var tab by mutableStateOf(Tab.HOME)
        private set
    /** A tab that was led away from. Led to its own first screen, it has the screens closed [above] that, what opened them and where the focus was. */
    private class Left(val tab: Tab, val above: List<Screen> = emptyList(), val from: List<Spot> = emptyList(), val at: Offset? = null)
    /** What something on a page led away from, which Back returns to. Empty once a tab is picked by hand. */
    private val leftBehind = mutableStateListOf<Left>()
    val canGoBack: Boolean get() = stack.size > 1 || leftBehind.isNotEmpty()
    val stack: List<Screen> get() = stacks.getValue(tab)
    val current: Screen get() = stack.last()
    val place: Place get() = Place(tab, current)
    /** Every screen that's open, in any tab. */
    val open: Set<Place> get() = (stacks.flatMap { (t, s) -> s.map { Place(t, it) } } + leftBehind.flatMap { l -> l.above.map { Place(l.tab, it) } }).toSet()
    /** What opened the screen in view; null for a tab's first. */
    val openedBy: Spot? get() = openedFrom.getValue(tab).lastOrNull()
    /** What gets the focus back on the screen just returned to, until it has it. */
    var returning by mutableStateOf<Spot?>(null)
        private set
    /** What opened the screen just gone into, until that has started where this leads. Null once it's left, or come back to. */
    var arriving: Spot? = null
        private set
    /** Where the focus is in the screen in view, where it was in each tab left, and so where it goes in the one just shown. */
    internal var focusAt: Offset? = null
    private val leftAt = mutableMapOf<Tab, Offset?>()
    internal var landing: Offset? = null
        private set
    /** The games selected in each platform that's open. */
    val picked = mutableStateMapOf<Place, Set<String>>()
    /** What's chosen to patch the game of each page that's open. */
    private val patchings = mutableMapOf<Place, Patching>()
    fun patching(at: Place, romId: Int): Patching = patchings[at]?.takeIf { it.romId == romId } ?: Patching(romId, ::tidyPatches).also { patchings[at] = it }
    fun stopPatching(at: Place) { if (patchings.remove(at) != null) tidyPatches() }
    private fun stopPatching() { if (patchings.isNotEmpty()) { patchings.clear(); tidyPatches() } }
    // Not while one is being copied: it tidies once it's done.
    private fun tidyPatches() { if (patchings.values.none { it.copying }) App.tidyPatches(keep = patchings.values.mapNotNull { it.patch?.file }) }

    /** Whether the last move was into a screen, not back out of one. */
    var ahead = true
        private set

    /** The screen with changes that would be lost on leaving it, if any. */
    var unsaved: Place? = null
    /** The move that waits for the user to say whether those can go. */
    var leaving by mutableStateOf<(() -> Unit)?>(null)
    /** Does [move], or has [leaving] wait with it. */
    private fun leave(move: () -> Unit) { if (unsaved == place) leaving = move else move() }

    fun go(s: Screen, from: Spot) { if (current != s) leave { opened(s, from) } }
    private fun opened(s: Screen, from: Spot) { if (current != s) { ahead = true; stacks.getValue(tab) += s; openedFrom.getValue(tab).addLast(from); moved(); arriving = from } }
    /** False when there's nothing to go back to. */
    fun back(): Boolean {
        if (!canGoBack) return false
        leave { goBack() }
        return true
    }
    private fun goBack() {
        ahead = false
        if (stack.size <= 1) {
            val left = leftBehind.removeLastOrNull() ?: return
            if (left.tab != tab) open(left.tab) else {
                stacks.getValue(tab) += left.above
                openedFrom.getValue(tab).addAll(left.from)
                moved()
                landing = left.at
            }
            return
        }
        stacks.getValue(tab).run { removeAt(lastIndex) }
        moved()
        returning = openedFrom.getValue(tab).removeLastOrNull()
    }
    fun returned() { returning = null }
    fun arrived() { arriving = null }
    /** Opens [t] as it was left. */
    fun show(t: Tab) { if (t == tab) leftBehind.clear() else leave { shown(t) } }
    private fun shown(t: Tab) { leftBehind.clear(); open(t) }
    private fun open(t: Tab) {
        if (t == tab) return
        // Passed through with the focus on the tabs, it keeps where it was before.
        leftAt[tab] = focusAt ?: landing
        tab = t
        moved()
        landing = leftAt.remove(t)
    }
    /** Opens [t] on its first screen from something on a page or the top bar, so that Back returns to what was open. */
    fun jump(t: Tab) = leave {
        val behind = when {
            t != tab -> leftBehind + Left(tab)
            stack.size > 1 -> leftBehind + Left(t, stack.drop(1), openedFrom.getValue(t).toList(), focusAt ?: landing)
            else -> leftBehind.toList()
        }
        toRoot(t)
        leftBehind += behind
    }
    /** Opens [t] on its first screen. */
    fun tab(t: Tab) = leave { toRoot(t) }
    private fun toRoot(t: Tab) {
        ahead = false
        stacks.getValue(t).run { if (size > 1) removeRange(1, size) }
        openedFrom.getValue(t).clear()
        leftAt.remove(t)
        leftBehind.clear()
        if (t == tab) moved() else shown(t)
    }
    /** Goes [by] tabs along from the one that's open; stays put at either end. */
    fun step(by: Int) { Tab.entries.getOrNull(tab.ordinal + by)?.let(::show) }
    /** Closes everything: what's open is of the RomM being left. */
    fun reset() { unsaved = null; leaving = null; Tab.entries.forEach(::toRoot); toRoot(Tab.HOME); leftAt.clear(); picked.clear(); stopPatching() }
    private fun moved() { returning = null; arriving = null; focusAt = null; landing = null }
}

/** The cover the backdrop shows: screens set it to the game in view. */
object Backdrop {
    var path by mutableStateOf<String?>(null)
    /** The picture of it that's showing, for a menu to continue it over the page. */
    var image by mutableStateOf<ImageBitmap?>(null)
}

/** Asks the screen in view to scroll to its top. Null for one on its way out, which keeps its place. */
private val LocalToTop = compositionLocalOf<SharedFlow<Unit>?> { null }

/** L2 (-1) and R2 (1), for the screen in view. Null for one on its way out. */
private val LocalSectionSteps = compositionLocalOf<SharedFlow<Int>?> { null }

/** Runs [step] at each pull of L2 or R2 while this screen is in view, one after the other. */
@Composable
internal fun OnSectionStep(step: suspend (Int) -> Unit) {
    val steps = LocalSectionSteps.current
    val latest by rememberUpdatedState(step)
    LaunchedEffect(steps) { steps?.collect { latest(it) } }
}

/**
 * L2 and R2 go through [items], which a [Choice] with the same [focus] shows, and take the focus there: what has it
 * may go with what's shown now. [reach] brings that [Choice] into view, where it may be scrolled out of being.
 */
@Composable
internal fun <T> StepThrough(items: List<T>, selected: T, focus: FocusRequester, onSelect: (T) -> Unit, reach: suspend () -> Unit = {}) {
    val input = LocalInputModeManager.current
    OnSectionStep { by ->
        val next = items.getOrNull(items.indexOf(selected) + by) ?: return@OnSectionStep
        reach()
        fun take() { if (input.inputMode != InputMode.Touch) runCatching { focus.requestFocus() } }
        take()
        onSelect(next)
        // Then on to the one just chosen.
        withFrameNanos { }
        take()
    }
}

/**
 * Runs [scroll], which takes this screen to its top, when the D-pad goes up from it to the top bar.
 * Focus alone only scrolls as far as the topmost thing that takes it, which would leave what's above
 * that (a platform's icon, a heading) cut off with no way to reach it.
 */
@Composable
fun ToTopOnLeavingUp(scroll: suspend () -> Unit) {
    val asks = LocalToTop.current
    val latest by rememberUpdatedState(scroll)
    // Each in its own coroutine: one cut short by another scroll is cancelled, and mustn't end the listening.
    LaunchedEffect(asks) { asks?.collect { launch { latest() } } }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalSharedTransitionApi::class)
@Composable
fun AppShell(nav: Nav, actions: AppActions) {
    BackHandler(enabled = nav.canGoBack) { nav.back() }
    LaunchedEffect(nav, actions) { actions.tabSteps.collect { nav.step(it) } }
    // What opened the screen may be gone; it mustn't take the focus if it turns up later.
    LaunchedEffect(nav.returning) { if (nav.returning != null) { delay(500); nav.returned() } }
    val sendOff = remember { SendOff() }
    val openTab = remember { FocusRequester() }
    CompositionLocalProvider(LocalSendOff provides sendOff) { SizedBox(Modifier.fillMaxSize().firstFocus(nav, openTab)) {
        val compact = maxWidth < 720.dp
        // A rail on any landscape screen: on a short 4:3 handheld (about 640 x 480dp) a bottom bar
        // takes height the content needs more than width.
        val rail = !compact || (maxWidth > maxHeight && maxWidth >= 600.dp)
        BackgroundArt(Backdrop.path)
        // Each open screen keeps its scroll position, search and filter while another, or another tab, is over it.
        val saved = rememberSaveableStateHolder()
        val kept = remember { mutableSetOf<Place>() }
        LaunchedEffect(nav.open) {
            val open = nav.open
            kept.addAll(open)
            // Once the closed screen has animated out: one reopened before that goes on keeping its state.
            delay(1_000)
            kept.filter { it !in open }.forEach { saved.removeState(it.toString()); nav.picked.remove(it); nav.stopPatching(it); kept.remove(it) }
        }
        var inScreen by remember { mutableStateOf(false) }
        // Not a state: it's only read as a move looks for where to go.
        val going = remember { object { var up = false } }
        Row(Modifier.fillMaxSize()) {
            if (rail) Column(
                Modifier.fillMaxHeight().windowInsetsPadding(NavigationRailDefaults.windowInsets).padding(start = 12.dp, top = 12.dp, bottom = 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Logo(Modifier.size(40.dp))
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) { NavPill(nav, openTab, vertical = true) { inScreen && going.up } }
            }
            Column(Modifier.weight(1f).fillMaxHeight()) {
                val toTop = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
                val spots = remember { FocusSpots() }
                // Up from the screen, that is: the side rail is left the same way.
                TopBar(nav, compact && !rail, Modifier.padding(horizontal = pagePad(compact) - 16.dp).focusProperties {
                    onEnter = { if (inScreen && requestedFocusDirection == FocusDirection.Up) toTop.tryEmit(Unit) }
                }.focusGroup())
                // With a bottom bar, the bar keeps clear of the system's; the screens needn't.
                Box(Modifier.weight(1f).fillMaxWidth().onFocusChanged { inScreen = it.hasFocus }.onPreviewKeyEvent { e ->
                    // Up goes to the top bar, though a tab in the side rail may be nearer.
                    going.up = e.type == KeyEventType.KeyDown && e.key == Key.DirectionUp
                    false
                }.keepFocus(nav, spots) {
                    // Down stays in the screen: the side rail is to its left, though its tabs may be lower down.
                    !(rail && it == FocusDirection.Down)
                }.then(if (rail) Modifier else Modifier.consumeWindowInsets(WindowInsets.navigationBars))) {
                    val distance = with(LocalDensity.current) { 40.dp.roundToPx() }
                    SharedTransitionLayout { AnimatedContent(nav.place, transitionSpec = {
                        val from = initialState
                        val to = targetState
                        val along = from.tab != to.tab
                        val ahead = if (along) to.tab > from.tab else nav.ahead
                        pageChange(ahead, sideways = !along || !rail, distance) using null
                    }, label = "screen") { at ->
                        val s = at.screen
                        val flight = remember(this) { CoverFlight(this@SharedTransitionLayout, this, at.tab) }
                        CompositionLocalProvider(LocalCoverFlight provides flight, LocalToTop provides toTop.takeIf { at == nav.place }, LocalSectionSteps provides actions.sectionSteps.takeIf { at == nav.place }, LocalFocusSpots provides spots.takeIf { at == nav.place }) { saved.SaveableStateProvider(at.toString()) { Box(Modifier.openFocus(nav, spots)) { when (s) {
                            Screen.Home -> HomeScreen(nav, compact)
                            Screen.Platforms -> PlatformsScreen(nav, compact)
                            is Screen.Platform -> GalleryScreen(nav, at, s.key, actions, compact)
                            is Screen.Game -> GameScreen(nav, at, s.key, actions, compact)
                            Screen.Saves -> SavesScreen(nav, compact)
                            Screen.Transfers -> TransfersScreen(compact)
                            Screen.Settings -> SettingsScreen(nav, actions, compact)
                            Screen.Ignored -> IgnoredScreen(compact)
                            Screen.Check -> CheckScreen(nav, compact)
                            is Screen.Match -> MatchScreen(nav, s, compact)
                            Screen.Sources -> SourcesScreen(nav, at, compact)
                            Screen.Compression -> CompressionScreen(compact)
                            is Screen.Firmware -> FirmwareScreen(s.key, actions, compact)
                            Screen.Android -> AndroidScreen(compact)
                            Screen.Server -> ServerScreen(nav, compact)
                            Screen.Widgets -> WidgetsScreen(compact)
                            Screen.Anniversaries -> AnniversariesScreen(nav, compact)
                            Screen.SaveFolders -> FoldersScreen(states = false, actions, compact)
                            Screen.StateFolders -> FoldersScreen(states = true, actions, compact)
                        } } } }
                    } }
                }
                if (!rail) Box(
                    Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.navigationBars).padding(horizontal = 16.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) { NavPill(nav, openTab, vertical = false, Modifier.widthIn(max = 480.dp)) }
            }
        }
        SendOffOverlay(sendOff)
    } }
}

/**
 * RomM's navigation, a glass pill whose purple highlight slides to the open tab, on Expressive's
 * spring: along the bottom of a tall screen, down the side of a wide one.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun NavPill(nav: Nav, openTab: FocusRequester, vertical: Boolean, modifier: Modifier = Modifier, passedOver: () -> Boolean = { false }) {
    val tabs = Tab.entries
    val at by animateFloatAsState(nav.tab.ordinal.toFloat(), MaterialTheme.motionScheme.defaultSpatialSpec(), label = "nav")
    // With the focus in here, it goes along when L1 or R1 changes the tab.
    var focused by remember { mutableStateOf(false) }
    val requesters = remember { tabs.map { FocusRequester() } }
    LaunchedEffect(nav.tab) { if (focused) requesters[nav.tab.ordinal].requestFocus() }
    val shape = RoundedCornerShape(if (vertical) 26.dp else 32.dp)
    val inner = RoundedCornerShape(if (vertical) 21.dp else 27.dp)
    // Grows with the system's font size, as the labels do.
    val itemH = with(LocalDensity.current) { 38.dp + 16.sp.toDp() }
    // By the labels' own size: Android enlarges big text less than small, so 56.sp would fall behind them.
    val railW = with(LocalDensity.current) { 12.dp + 11.sp.toDp() * 5.1f }
    SizedBox(modifier.onFocusChanged { focused = it.hasFocus }.clip(shape).background(R.glass).border(1.dp, R.borderStrong, shape).padding(5.dp)) {
        val itemW = if (vertical) railW else maxWidth / tabs.size
        val item: @Composable (Tab) -> Unit = { t ->
            val on = nav.tab == t
            val color by animateColorAsState(if (on) MaterialTheme.colorScheme.onSecondaryContainer else Tone.muted, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "navColor")
            Column(
                Modifier.size(itemW, itemH).focusProperties { canFocus = !passedOver() }.focusRequester(requesters[t.ordinal]).then(if (on) Modifier.focusRequester(openTab) else Modifier).focusRing(inner, gap = (-1).dp).clip(inner).selectable(on, role = Role.Tab) { if (on) nav.tab(t) else nav.show(t) },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Icon(if (on) t.selectedIcon else t.icon, null, tint = color, modifier = Modifier.size(24.dp))
                Text(t.label, color = color, fontSize = 11.sp, lineHeight = 14.sp, fontWeight = if (on) FontWeight.Bold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        // The spring overshoots a little: kept inside the pill.
        Box(
            Modifier.offset {
                val pos = at.coerceIn(0f, tabs.lastIndex.toFloat())
                if (vertical) IntOffset(0, (itemH.toPx() * pos).roundToInt()) else IntOffset((itemW.toPx() * pos).roundToInt(), 0)
            }.size(itemW, itemH)
                .clip(inner).background(MaterialTheme.colorScheme.secondaryContainer),
        )
        if (vertical) Column(Modifier.selectableGroup()) { tabs.forEach { item(it) } }
        else Row(Modifier.selectableGroup()) { tabs.forEach { item(it) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TopBar(nav: Nav, compact: Boolean, modifier: Modifier = Modifier) {
    // Only whether there's work: the list changes several times a second while something is on its way.
    val busy by remember { App.jobs.list.map { l -> l.any { it.active() } }.distinctUntilChanged() }.collectAsStateWithLifecycle(App.jobs.active())
    val library by App.library.collectAsStateWithLifecycle()
    var leaving by remember { mutableStateOf(false) }
    if (leaving) ConfirmDisconnect(nav) { leaving = false }
    val connection by App.remote.connection.collectAsStateWithLifecycle()
    val address by App.address.collectAsStateWithLifecycle()
    val addresses by App.settings.addresses.collectAsStateWithLifecycle()
    val sendOff = LocalSendOff.current
    SendOffLanding(sendOff)
    TopAppBar(
        modifier = modifier,
        colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent),
        navigationIcon = {
            if (nav.canGoBack) IconButton({ nav.back() }, Modifier.touchTarget().focusRing(CircleShape)) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Back") }
            else if (compact) Logo(Modifier.padding(start = 12.dp, end = 4.dp).size(32.dp))
        },
        title = { Crossfade(titleOf(nav.current, library), animationSpec = tween(180), label = "title") { Text(it, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis) } },
        expandedHeight = 56.dp,
        actions = {
            // First, so the others keep their places as it comes and goes. There for the ball to land on even if the work is over by then.
            if (busy || sendOff.flight != null) {
                IconButton({ nav.jump(Tab.TRANSFERS) }, Modifier.sendOffTarget(sendOff).touchTarget().focusRing(CircleShape).semantics { contentDescription = "Transfers under way" }) {
                    LoadingIndicator(Modifier.size(32.dp).graphicsLayer { scaleX = sendOff.indicatorScale; scaleY = sendOff.indicatorScale })
                }
            }
            if (addresses.first != null && addresses.second != null) {
                AddressMenu(home = address != null && address == addresses.first)
            }
            // The avatar's own room for a finger is part of the space beside it.
            Box(Modifier.padding(end = 6.dp, start = 2.dp)) {
                AvatarMenu(
                    connection.user, connection.user?.let { "Signed in as $it" } ?: "Not signed in",
                    listOf(
                        Triple("Compare with RomM", Icons.Outlined.Refresh) { App.compare(); Unit },
                        Triple("Server", Icons.Outlined.Dns) { nav.go(Screen.Server, Spot("menu")) },
                        Triple("Settings", Icons.Outlined.Settings) { nav.go(Screen.Settings, Spot("menu")) },
                        Triple("Disconnect", Icons.AutoMirrored.Outlined.Logout) { leaving = true },
                    ),
                    Modifier.returnFocus(nav, nav.returning?.place == "menu"),
                )
            }
        },
    )
}

/** Which address is in use, and the choice of it: by itself, or always the one. */
@Composable
private fun AddressMenu(home: Boolean) {
    val mode by App.settings.mode.collectAsStateWithLifecycle()
    TagMenu(
        if (home) "Home" else "Away", if (home) R.success else R.info, if (home) Icons.Outlined.Wifi else Icons.Outlined.VpnLock,
        listOf(
            Triple(AddressMode.AUTO, "Automatic", Icons.Outlined.AutoMode),
            Triple(AddressMode.HOME, "Home", Icons.Outlined.Wifi),
            Triple(AddressMode.AWAY, "Away", Icons.Outlined.VpnLock),
        ),
        mode, App::switchTo,
    )
}

private fun titleOf(s: Screen, lib: Library): String {
    return when (s) {
        Screen.Home -> "RomM Sync"
        Screen.Platforms -> "Platforms"
        is Screen.Platform -> lib.platform(s.key)?.name ?: "Platform"
        // The game's own name heads its page.
        is Screen.Game -> lib.game(s.key)?.let { lib.platform(it.platformKey)?.name } ?: "Game"
        Screen.Saves -> "Saves"
        Screen.Transfers -> "Transfers"
        Screen.Settings -> "Settings"
        Screen.Ignored -> "Ignored"
        Screen.Check -> "File check"
        is Screen.Match -> "Match"
        Screen.Sources -> "Metadata sources"
        Screen.Compression -> "Compression"
        is Screen.Firmware -> "Firmware"
        Screen.Android -> "Android games"
        Screen.Server -> "Server"
        Screen.Widgets -> "Home widgets"
        Screen.Anniversaries -> "On this day"
        Screen.SaveFolders -> "Save folders"
        Screen.StateFolders -> "Save state folders"
    }
}

/** The app's mark: the launcher icon, round and cropped as a launcher shows it. */
@Composable
fun Logo(modifier: Modifier) {
    val icon = painterResource(app.rommsync.R.drawable.ic_launcher_foreground)
    // A launcher shows the middle 72 of the icon's 108 units.
    Box(modifier.clip(CircleShape).drawBehind { inset(-size.width / 4, -size.height / 4) { with(icon) { draw(size) } } })
}

/** What only the activity can do. */
class AppActions(
    val grantStorage: () -> Unit,
    /** Opens Android's setting for seeing which app is in front. */
    val grantUsage: () -> Unit,
    val pickFolder: (onPicked: (String) -> Unit) -> Unit,
    /** Any one file, from the system's picker. */
    val pickFile: (onPicked: (android.net.Uri) -> Unit) -> Unit,
    /** Any files of a type, one or more. */
    val pickFiles: (type: String, onPicked: (List<android.net.Uri>) -> Unit) -> Unit,
    /** L1 (-1) and R1 (1) on a controller. */
    val tabSteps: SharedFlow<Int>,
    /** L2 (-1) and R2 (1). */
    val sectionSteps: SharedFlow<Int>,
)
