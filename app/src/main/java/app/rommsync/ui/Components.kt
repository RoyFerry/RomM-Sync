package app.rommsync.ui

import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.input.InputMode
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.RadioButton
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ButtonColors
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.unit.em
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import kotlin.math.roundToInt
import androidx.compose.animation.core.animateIntAsState
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import app.rommsync.data.App
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A section of content on RomM's glass: translucent, with a hairline border. */
@Composable
fun Panel(modifier: Modifier = Modifier, padding: Int = 20, tint: Color? = null, glow: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    Column(
        modifier.fillMaxWidth().clip(R.radiusCard).background(tint?.copy(alpha = 0.09f) ?: R.glass)
            .then(glow?.let { Modifier.glow(it) } ?: Modifier)
            .border(1.dp, tint?.copy(alpha = 0.35f) ?: R.border, R.radiusCard).padding(padding.dp),
        content = content,
    )
}

/** [color] from the top corner, fading out across: each of Home's widgets has its own. Much stronger, and the small labels on it are hard to read. */
fun Modifier.glow(color: Color, strength: Float = 0.53f): Modifier = drawBehind {
    if (size.minDimension > 0f) drawRect(Brush.radialGradient(listOf(color.copy(alpha = strength * R.palette.glow), Color.Transparent), Offset.Zero, size.maxDimension * 0.8f))
}

/** RomM's small capital label over a group, with its icon in purple. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, tint = R.brand, modifier = Modifier.size(15.dp)); Spacer(Modifier.width(6.dp)) }
        Text(text.uppercase(), color = Tone.muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.08.em, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** The [Eyebrow] over what a panel lists, with round [buttons] at its end. */
@Composable
fun PanelHead(text: String, icon: ImageVector, modifier: Modifier = Modifier, buttons: @Composable RowScope.() -> Unit) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Eyebrow(text, Modifier.weight(1f), icon)
        Row(Modifier.overhang(4.dp, 8.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), content = buttons)
    }
}

/** A headed panel that only has something to say: why there's nothing, say, or what went wrong, to try [again]. */
@Composable
fun NotePanel(title: String, icon: ImageVector, text: String, again: (() -> Unit)? = null) = Panel {
    Eyebrow(title, icon = icon)
    Spacer(Modifier.height(8.dp))
    Muted(text, color = if (again == null) Tone.muted else MaterialTheme.colorScheme.error)
    if (again != null) { Spacer(Modifier.height(12.dp)); Btn("Try again", again, kind = BtnKind.OUTLINED, icon = Icons.Outlined.Refresh) }
}

/** A panel's heading, its icon on a purple-tinted shape. */
@Composable
fun PanelTitle(text: String, icon: ImageVector, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconBadge(icon)
        Spacer(Modifier.width(12.dp))
        Text(text, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
fun IconBadge(icon: ImageVector, tint: Color = R.brandLight, modifier: Modifier = Modifier) {
    Box(modifier.size(40.dp).clip(R.radiusMd).background(tint.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/** PRIMARY is for the main thing to do, DANGER for what deletes, discards or stops something. A Cancel that only closes a dialog is TEXT. */
enum class BtnKind { PRIMARY, TONAL, OUTLINED, TEXT, DANGER }

/** A button whose corners tighten while pressed. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Btn(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: BtnKind = BtnKind.TONAL,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val content: @Composable RowScope.() -> Unit = {
        if (icon != null) {
            Icon(icon, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        }
        Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
    }
    // One disabled while it has the focus (Sync now, once syncing) keeps it until the D-pad moves on.
    var focused by remember { mutableStateOf(false) }
    val live = enabled || focused
    val click = { if (enabled) onClick() }
    // Outside [modifier], so where a caller finds the button is where it's seen.
    val m = Modifier.touchTarget().then(modifier).onFocusChanged { focused = it.hasFocus }.then(if (enabled) Modifier else Modifier.semantics { disabled() }).focusRing(R.pill, enabled = live)
    val shapes = ButtonDefaults.shapes()
    val pad = ButtonDefaults.ContentPadding
    val scheme = MaterialTheme.colorScheme
    when (kind) {
        // The one component for these, so a button that goes from one to another (Upload, Cancel) keeps the focus.
        BtnKind.PRIMARY, BtnKind.TONAL, BtnKind.OUTLINED, BtnKind.DANGER ->
            Button(
                click, shapes, m, live,
                colors = when (kind) {
                    BtnKind.OUTLINED -> ButtonDefaults.outlinedButtonColors(contentColor = scheme.onSurface)
                    BtnKind.TONAL -> ButtonDefaults.filledTonalButtonColors(containerColor = R.glassStrong, contentColor = scheme.onSurface)
                    BtnKind.DANGER -> ButtonDefaults.buttonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer)
                    else -> ButtonDefaults.buttonColors(containerColor = R.brandSolid, contentColor = Color.White)
                }.shown(enabled),
                elevation = when (kind) { BtnKind.OUTLINED -> null; BtnKind.TONAL -> ButtonDefaults.filledTonalButtonElevation(); else -> ButtonDefaults.buttonElevation() },
                border = if (kind == BtnKind.OUTLINED) BorderStroke(1.dp, R.borderStrong) else null, contentPadding = pad, content = content,
            )
        BtnKind.TEXT -> TextButton(click, shapes, m, live, colors = ButtonDefaults.textButtonColors(contentColor = R.brandLight).shown(enabled), content = content)
    }
}

/** The colours of a disabled button, for one that's only kept enabled to hold the focus. */
private fun ButtonColors.shown(enabled: Boolean) = if (enabled) this else copy(containerColor = disabledContainerColor, contentColor = disabledContentColor)

/** A round button. [filled] in purple while what it's for is on; [danger] as [BtnKind.DANGER]. */
@Composable
fun IconBtn(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, filled: Boolean = false, danger: Boolean = false) {
    // As with Btn, one disabled while it has the focus keeps it until the D-pad moves on.
    var focused by remember { mutableStateOf(false) }
    val live = enabled || focused
    val click = { if (enabled) onClick() }
    val m = modifier.touchTarget().onFocusChanged { focused = it.hasFocus }.then(if (enabled) Modifier else Modifier.semantics { disabled() }).focusRing(CircleShape, enabled = live)
    val scheme = MaterialTheme.colorScheme
    val colors = when {
        danger -> IconButtonDefaults.filledIconButtonColors(containerColor = scheme.errorContainer, contentColor = scheme.onErrorContainer)
        filled -> IconButtonDefaults.filledIconButtonColors()
        else -> IconButtonDefaults.filledTonalIconButtonColors()
    }.let { if (enabled) it else it.copy(containerColor = it.disabledContainerColor, contentColor = it.disabledContentColor) }
    // The one component for all, so a button that goes from one to another keeps the focus.
    FilledIconButton(click, m, live, colors = colors) { Icon(icon, label) }
}

/**
 * One choice of several: a pill track with a highlight that slides to the chosen option, on the
 * theme's expressive spring. Every option is as wide as the widest label (each on one line), so the
 * highlight keeps its size; when that doesn't fit, each is as wide as its own label needs, so on a
 * phone none is cut short. As [tabs], the D-pad comes in to the chosen one, not the nearest, and Right
 * stops at the last. Not [enabled], it does nothing but keeps the focus, as [Btn] does. [triggers] is for one
 * that L2 and R2 go through: it's put on the chosen option, and the buttons are named at the ends unless touch is in use.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun <T> Choice(items: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier, icons: Map<T, ImageVector> = emptyMap(), tabs: Boolean = false, enabled: Boolean = true, triggers: FocusRequester? = null) {
    val index = items.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val pos by animateFloatAsState(index.toFloat(), MaterialTheme.motionScheme.defaultSpatialSpec(), label = "choice")
    val requesters = remember(items.size) { items.map { FocusRequester() } }
    val enter = if (tabs) Modifier.enterAt(requesters[index]) else Modifier
    Box(modifier.then(enter).alpha(if (enabled) 1f else 0.5f).height(48.dp).clip(R.pill).background(R.glass).border(1.dp, R.borderStrong, R.pill).padding(4.dp)) {
        val named = triggers != null && LocalInputModeManager.current.inputMode != InputMode.Touch
        Row(verticalAlignment = Alignment.CenterVertically) {
            // The options say the same to a screen reader.
            val cap = @Composable { by: Int, more: Boolean -> if (named) TriggerCap(by, Modifier.padding(horizontal = 6.dp).alpha(if (more) 1f else 0.35f).clearAndSetSemantics { }) }
            cap(-1, index > 0)
            Box(Modifier.weight(1f, fill = false)) {
                SlidingTrack(pos, R.pill) {
                    items.forEachIndexed { i, (value, label) ->
                        val on = value == selected
                        val color by animateColorAsState(
                            if (on) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                            MaterialTheme.motionScheme.defaultEffectsSpec(), label = "choiceText",
                        )
                        Row(
                            Modifier.focusRequester(requesters[i]).then(if (triggers != null && i == index) Modifier.focusRequester(triggers) else Modifier).focusProperties { if (tabs && i == items.lastIndex) right = FocusRequester.Cancel }
                                .focusRing(R.pill, gap = (-1).dp).clip(R.pill)
                                .then(if (enabled) Modifier else Modifier.semantics { disabled() })
                                .selectable(on, role = if (tabs) Role.Tab else Role.RadioButton, onClick = { if (enabled) onSelect(value) })
                                .padding(horizontal = 10.dp),
                            horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
                        ) {
                            icons[value]?.let { Icon(it, null, tint = color, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)) }
                            Text(
                                label, color = color, style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            cap(1, index < items.lastIndex)
        }
    }
}

/** [options] side by side with a highlight behind the one at [pos], which is between two while it slides. As wide as each other where there's room, else as each needs. */
@Composable
internal fun SlidingTrack(pos: Float, shape: Shape, options: @Composable () -> Unit) {
    Layout(
        content = { Box(Modifier.clip(shape).background(MaterialTheme.colorScheme.secondaryContainer)); options() },
        modifier = Modifier.selectableGroup(),
    ) { measurables, constraints ->
        val items = measurables.drop(1)
        val h = constraints.maxHeight
        val own = items.map { it.maxIntrinsicWidth(h) }
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE
        val even = (own.maxOrNull() ?: 0) + 12.dp.roundToPx()
        val widths = when {
            even.toLong() * own.size <= room -> own.map { even }
            own.sum() <= room -> ((room - own.sum()) / own.size).let { spare -> own.map { it + spare } }
            else -> own.map { (it.toLong() * room / own.sum()).toInt() }
        }
        val starts = widths.runningFold(0, Int::plus)
        val placed = items.mapIndexed { i, m -> m.measure(Constraints.fixed(widths[i], h)) }
        // Between two options while it slides, in place and in width.
        val at = pos.coerceIn(0f, (items.size - 1).coerceAtLeast(0).toFloat())
        val from = at.toInt()
        val to = (from + 1).coerceAtMost(items.lastIndex)
        fun between(v: List<Int>) = (v[from] + (v[to] - v[from]) * (at - from)).roundToInt()
        val bar = measurables[0].measure(Constraints.fixed(between(widths), h))
        layout(starts.last(), h) {
            bar.place(between(starts), 0)
            placed.forEachIndexed { i, p -> p.place(starts[i], 0) }
        }
    }
}

/** Has the D-pad come in to the chosen tab, not the nearest. */
internal fun Modifier.enterAt(chosen: FocusRequester): Modifier = focusProperties {
    onEnter = { if (requestedFocusDirection in setOf(FocusDirection.Up, FocusDirection.Down, FocusDirection.Right)) chosen.requestFocus() }
}.focusGroup()

/** One of several to pick from, a line each: for what's too long to stand side by side in a [Choice]. */
@Composable
internal fun PickRow(name: String, detail: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().focusRing(R.radiusMd, gap = 0.dp).clip(R.radiusMd).selectable(on, role = Role.RadioButton, onClick = onClick).heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(on, null)
        Spacer(Modifier.width(12.dp))
        Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        if (detail.isNotEmpty()) { Spacer(Modifier.width(12.dp)); Muted(detail) }
    }
}

/**
 * The first [step] of [items], and a button for as many more each time: a column lays out all it has, in view or not.
 * What [row] is given goes on what takes the focus, as the button goes once there are no more.
 */
@Composable
fun <T> Few(items: List<T>, step: Int, key: (T) -> Any, row: @Composable (T, Modifier) -> Unit) {
    var shown by rememberSaveable { mutableIntStateOf(step) }
    /** The first of those just added, which the D-pad goes on from. */
    var next by remember { mutableIntStateOf(-1) }
    val input = LocalInputModeManager.current
    // Gone before it got the focus: one that comes in its place later isn't to take it.
    if (next >= items.size) SideEffect { next = -1 }
    items.take(shown).forEachIndexed { i, item -> key(key(item)) {
        val focus = remember { FocusRequester() }
        if (i == next) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() }; next = -1 }
        row(item, Modifier.focusRequester(focus))
    } }
    val more = minOf(step, items.size - shown)
    if (more > 0) Btn("Show $more more", { if (input.inputMode != InputMode.Touch) next = shown; shown += step }, kind = BtnKind.OUTLINED)
}

/** RomM's tag: a small label tinted and outlined in its colour (a count, a status). */
@Composable
fun Tag(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant, icon: ImageVector? = null, modifier: Modifier = Modifier) {
    TagContent(text, color, icon, modifier.clip(R.radiusChip).background(color.copy(alpha = 0.12f)).border(1.dp, color.copy(alpha = 0.32f), R.radiusChip))
}

/** What's in a [Tag], laid out as there but without its surface. */
@Composable
fun TagContent(text: String, color: Color, icon: ImageVector?, modifier: Modifier = Modifier) {
    Row(modifier.padding(horizontal = 10.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        icon?.let { Icon(it, null, tint = color, modifier = Modifier.size(14.dp)); Spacer(Modifier.width(5.dp)) }
        Text(text, color = color, fontSize = 12.sp, lineHeight = 16.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** A row's heading as RomM's home has it: icon, title, count. */
@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, icon: ImageVector? = null, count: Int? = null, trailing: @Composable RowScope.() -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            icon?.let { Icon(it, null, tint = Tone.muted, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(10.dp)) }
            Text(text, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
            count?.let { Spacer(Modifier.width(10.dp)); Tag("$it") }
            Spacer(Modifier.width(10.dp))
        }
        trailing()
    }
}

@Composable
fun Muted(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, color: Color = Tone.muted) {
    Text(text, color = color, style = MaterialTheme.typography.bodyMedium, maxLines = maxLines, overflow = TextOverflow.Ellipsis, modifier = modifier)
}

/** What a page or panel says while what it shows is on its way. */
@Composable
fun Loading(modifier: Modifier = Modifier) {
    Column(modifier) {
        Muted("Loading…")
        Spacer(Modifier.height(8.dp))
        Progress(null, Modifier.widthIn(max = 240.dp))
    }
}

/** Expressive's wavy progress bar; indeterminate when [fraction] is null. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun Progress(fraction: Float?, modifier: Modifier = Modifier) {
    if (fraction == null) LinearWavyProgressIndicator(modifier.fillMaxWidth())
    else LinearWavyProgressIndicator({ fraction.coerceIn(0f, 1f) }, modifier.fillMaxWidth())
}

/** The user's initial in RomM's gradient circle. */
@Composable
fun Avatar(name: String?, modifier: Modifier = Modifier) {
    Box(modifier.size(36.dp).clip(CircleShape).background(R.brandGradient), contentAlignment = Alignment.Center) { AvatarInitial(name) }
}

@Composable
fun AvatarInitial(name: String?) {
    Text(name?.take(1)?.uppercase() ?: "?", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
}

@Composable
fun EmptyState(icon: ImageVector, title: String, hint: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Surface(shape = MaterialShapes.cookie, color = R.brand.copy(alpha = 0.16f), modifier = Modifier.size(104.dp)) {
            Box(contentAlignment = Alignment.Center) { Icon(icon, null, tint = R.brandLight, modifier = Modifier.size(48.dp)) }
        }
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(hint, color = Tone.muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        action()
    }
}

/** An [EmptyState] that's all there is on a page, in its middle. */
@Composable
fun EmptyPage(icon: ImageVector, title: String, hint: String) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) { EmptyState(icon, title, hint) }
}

/** How far a page's content is from its sides, on every page. The top bar's title lines up with it. */
fun pagePad(compact: Boolean): Dp = if (compact) 16.dp else 24.dp

/** Expressive's shape library, as Compose shapes. */
object MaterialShapes {
    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    val cookie @Composable get() = androidx.compose.material3.MaterialShapes.Cookie9Sided.toShape()
}

/**
 * How wide dialogs are: wider than Android has them, which leaves a handheld's short screen room for few of
 * their lines. Goes with [DialogProperties] that turn Android's own width off.
 */
fun Modifier.dialogWidth(max: Dp = 520.dp): Modifier = padding(horizontal = 16.dp).widthIn(max = max)

@Composable
fun Confirm(title: String, text: String?, confirm: String, onConfirm: () -> Unit, onDismiss: () -> Unit, danger: Boolean = false) {
    val scroll = rememberScrollState()
    CompositionLocalProvider(LocalFocusSpots provides null) { AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.dialogWidth().dialogScroll(scroll),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(title) },
        // Scrolls: a short screen may not have room for all of a warning.
        text = text?.let { { Column(Modifier.fadeEnds(scroll).verticalScroll(scroll)) { Text(it) } } },
        confirmButton = { Btn(confirm, { onDismiss(); onConfirm() }, kind = if (danger) BtnKind.DANGER else BtnKind.PRIMARY) },
        dismissButton = { Btn("Cancel", onDismiss, kind = BtnKind.TEXT) },
    ) }
}

fun sizeText(bytes: Long): String = app.rommsync.roms.Sizes.format(bytes)

fun agoText(at: Long, now: Long = System.currentTimeMillis()): String {
    if (at <= 0) return "never"
    val s = (now - at) / 1000
    return when {
        s < 60 -> "just now"
        s < 3600 -> "${s / 60} min ago"
        s < 86400 -> "${s / 3600} h ago"
        else -> "${s / 86400} d ago"
    }
}

/** A setting that's on or off. The whole row is the switch, for a finger and for a screen reader. */
@Composable
fun SwitchRow(title: String, hint: String?, on: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().focusRing(R.radiusMd, enabled = enabled).clip(R.radiusMd)
            .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = onChange).padding(vertical = 6.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            hint?.let { Muted(it) }
        }
        Switch(on, null, enabled = enabled)
    }
}

/** The switch for plain http, at sign-in and in Settings. */
@Composable
fun AllowHttpRow(enabled: Boolean = true) {
    val on by App.settings.allowHttp.collectAsStateWithLifecycle()
    SwitchRow("Allow HTTP", "Unencrypted: trusted networks only", on, enabled) { App.allowHttp(it) }
}
