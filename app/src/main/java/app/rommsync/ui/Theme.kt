package app.rommsync.ui

import kotlin.math.abs
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The colours that differ between the dark look and the light one, both RomM's own. In the light one, glass
 * is black over the page, and what's read (a status, a warning) is darker than RomM has it as a mark.
 */
class Palette(
    val bg: Color, val brand: Color, val brandLight: Color, val brandDark: Color, val brandSolid: Color, val accent: Color,
    val success: Color, val warning: Color, val danger: Color, val info: Color, val pink: Color,
    val glass: Color, val glassStrong: Color, val border: Color, val borderStrong: Color, val panel: Color,
    val coverPlaceholder: Color, val coverPlaceholderBright: Color,
    /** How strong a glow is beside the dark look's: a dark colour on a light page shows sooner. */
    val glow: Float,
) {
    companion object {
        val Dark = Palette(
            bg = Color(0xFF07070F), brand = Color(0xFF8B74E8), brandLight = Color(0xFFA18FFF), brandDark = Color(0xFF6043C8), brandSolid = Color(0xFF7459E3), accent = Color(0xFFE1A38D),
            success = Color(0xFF4ADE80), warning = Color(0xFFFBBF24), danger = Color(0xFFF87171), info = Color(0xFF93C5FD), pink = Color(0xFFF472B6),
            glass = Color.White.copy(alpha = 0.055f), glassStrong = Color.White.copy(alpha = 0.10f), border = Color.White.copy(alpha = 0.08f), borderStrong = Color.White.copy(alpha = 0.16f),
            panel = Color(0xFF14101F), coverPlaceholder = Color(0xFF1A1A2E), coverPlaceholderBright = Color(0xFF252540), glow = 1f,
        )
        val Light = Palette(
            bg = Color(0xFFF5F5FA), brand = Color(0xFF553E98), brandLight = Color(0xFF6043C8), brandDark = Color(0xFF371F69), brandSolid = Color(0xFF553E98), accent = Color(0xFFA85530),
            success = Color(0xFF15803D), warning = Color(0xFF854D0E), danger = Color(0xFFB91C1C), info = Color(0xFF2563EB), pink = Color(0xFFBE185D),
            glass = Color.Black.copy(alpha = 0.035f), glassStrong = Color.Black.copy(alpha = 0.08f), border = Color.Black.copy(alpha = 0.10f), borderStrong = Color.Black.copy(alpha = 0.22f),
            panel = Color(0xFFF0F0F6), coverPlaceholder = Color(0xFFE4E2EF), coverPlaceholderBright = Color(0xFFEFEEF7), glow = 0.4f,
        )
    }
}

/**
 * The app's look: Material 3 Expressive's shapes, springs and components on RomM's own design
 * tokens (its web UI's `frontend/src/tokens/index.ts`): a near-black page, or a near-white one,
 * translucent "glass" surfaces with hairline borders, and one purple. Names follow RomM's where they match.
 */
object R {
    /** The colours in use. A state, so that what's drawn with them follows; [RommSyncTheme] sets it. */
    internal var palette by mutableStateOf(Palette.Dark)

    val bg get() = palette.bg
    /** RomM's purple as text, icons and marks on the page. */
    val brand get() = palette.brand
    val brandLight get() = palette.brandLight
    val brandDark get() = palette.brandDark
    /** The purple to fill with under white text ([brand] gives white too little contrast in the dark). */
    val brandSolid get() = palette.brandSolid
    val accent get() = palette.accent
    val success get() = palette.success
    val warning get() = palette.warning
    val danger get() = palette.danger
    val info get() = palette.info
    val pink get() = palette.pink

    /** Glass: white over whatever is behind, the page or the blurred cover; black in the light look. */
    val glass get() = palette.glass
    val glassStrong get() = palette.glassStrong
    val border get() = palette.border
    val borderStrong get() = palette.borderStrong
    /** Menus and dialogs, which cover what's behind them. */
    val panel get() = palette.panel
    /** The dark disc behind an icon on a cover, in either look: what's on it takes [Palette.Dark]'s colours. */
    val scrim = Color.Black.copy(alpha = 0.78f)

    val coverPlaceholder get() = palette.coverPlaceholder
    val coverPlaceholderBright get() = palette.coverPlaceholderBright
    /** RomM's generated art for a game without a cover. */
    val artBase = Color(0xFF553E98)
    val artShade = Color(0xFF371F69)
    val artWarm = Color(0xFFFF9B85)
    /** The avatar's and its menu's: under white text all over, so no lighter than [brandSolid]. */
    val brandGradient get() = Brush.linearGradient(listOf(brandSolid, brandDark))

    val radiusArt = RoundedCornerShape(10.dp)
    val radiusChip = RoundedCornerShape(8.dp)
    val radiusMd = RoundedCornerShape(14.dp)
    val radiusCard = RoundedCornerShape(20.dp)
    val pill = RoundedCornerShape(50)
}

private val darkScheme = Palette.Dark.run { darkColorScheme(
    primary = brand, onPrimary = Color(0xFF111117), primaryContainer = brandSolid, onPrimaryContainer = Color.White,
    secondary = Color(0xFF9E8CD6), onSecondary = Color(0xFF111117), secondaryContainer = Color(0xFF2A2447), onSecondaryContainer = Color(0xFFCFC6FF),
    tertiary = accent, onTertiary = Color(0xFF3A1B0F), tertiaryContainer = Color(0xFF5A3527), onTertiaryContainer = Color(0xFFF0C8B8),
    error = danger, onError = Color(0xFF2B0505), errorContainer = Color(0xFF8E1F1F), onErrorContainer = Color.White,
    background = bg, onBackground = Color(0xFFF4F3F8),
    surface = bg, onSurface = Color(0xFFF4F3F8), surfaceVariant = Color(0xFF22202E), onSurfaceVariant = Color(0xFFB9B7C6),
    surfaceDim = bg, surfaceBright = Color(0xFF2F2D3C),
    surfaceContainerLowest = Color(0xFF05050A), surfaceContainerLow = Color(0xFF101018), surfaceContainer = Color(0xFF14131D),
    surfaceContainerHigh = panel, surfaceContainerHighest = Color(0xFF24222F),
    outline = Color(0xFF8C8A9B), outlineVariant = Color(0xFF2E2C39), inverseSurface = Color(0xFFF4F3F8), inverseOnSurface = Color(0xFF111117),
    inversePrimary = brandDark, scrim = Color.Black,
) }

private val lightScheme = Palette.Light.run { lightColorScheme(
    primary = brand, onPrimary = Color.White, primaryContainer = brandSolid, onPrimaryContainer = Color.White,
    secondary = Color(0xFF6E5CA8), onSecondary = Color.White, secondaryContainer = Color(0xFFDDD6F3), onSecondaryContainer = Color(0xFF371F69),
    tertiary = accent, onTertiary = Color.White, tertiaryContainer = Color(0xFFF6DDD2), onTertiaryContainer = Color(0xFF5A2A14),
    error = danger, onError = Color.White, errorContainer = danger, onErrorContainer = Color.White,
    background = bg, onBackground = Color(0xFF111117),
    surface = bg, onSurface = Color(0xFF111117), surfaceVariant = Color(0xFFE4E3EC), onSurfaceVariant = Color(0xFF4C4B55),
    surfaceDim = Color(0xFFDCDBE4), surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF), surfaceContainerLow = Color(0xFFF3F3F8), surfaceContainer = panel,
    surfaceContainerHigh = panel, surfaceContainerHighest = Color(0xFFE4E3EC),
    outline = Color(0xFF6C6B76), outlineVariant = Color(0xFFD3D2DC), inverseSurface = Color(0xFF22202E), inverseOnSurface = Color(0xFFF4F3F8),
    inversePrimary = Palette.Dark.brand, scrim = Color.Black,
) }

private val shapes = Shapes(
    extraSmall = RoundedCornerShape(14.dp), small = R.radiusChip, medium = R.radiusMd,
    large = R.radiusCard, extraLarge = RoundedCornerShape(28.dp),
)

/**
 * RomM sets headings heavy and tight; body text stays about as Material has it. Spacing is in sp like
 * Material's own: a text field's label animates between two of these styles, which can't mix units.
 */
private val type = Typography().run {
    copy(
        displaySmall = displaySmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.9).sp),
        headlineLarge = headlineLarge.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp),
        headlineMedium = headlineMedium.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.56).sp),
        headlineSmall = headlineSmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.48).sp),
        titleLarge = titleLarge.copy(fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp),
        titleMedium = titleMedium.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        titleSmall = titleSmall.copy(fontWeight = FontWeight.SemiBold, letterSpacing = 0.sp),
        bodyLarge = bodyLarge.copy(letterSpacing = 0.sp),
        bodyMedium = bodyMedium.copy(letterSpacing = 0.sp),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class, ExperimentalFoundationApi::class)
@Composable
fun RommSyncTheme(dark: Boolean = true, content: @Composable () -> Unit) {
    // Before anything is drawn with them, not in an effect after.
    val palette = if (dark) Palette.Dark else Palette.Light
    if (R.palette !== palette) R.palette = palette
    val scheme = if (dark) darkScheme else lightScheme
    MaterialExpressiveTheme(colorScheme = scheme, motionScheme = MotionScheme.expressive(), shapes = shapes, typography = type) {
        androidx.compose.runtime.CompositionLocalProvider(
            // Text and icons outside a Surface take the body colour, not black.
            androidx.compose.material3.LocalContentColor provides scheme.onBackground,
            LocalBringIntoViewSpec provides focusMargin(),
            // Material's own margin for fingers would be inside the focus ring, which then hangs loose: [touchTarget] adds it outside.
            androidx.compose.material3.LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
            content = content,
        )
    }
}

/**
 * Scrolls what takes focus clear of the edge, not just up to it, so its ring shows. The margin is more
 * than the padding at the ends of most of the app's lists, so the last thing in one scrolls it all the
 * way. [end] is for a list with something floating over its end.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun focusMargin(end: Dp = 40.dp): BringIntoViewSpec {
    val density = LocalDensity.current
    return remember(density, end) { with(density) { FocusMargin(40.dp.toPx(), end.toPx()) } }
}

@OptIn(ExperimentalFoundationApi::class)
private class FocusMargin(private val start: Float, private val end: Float) : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        // Something nearly as big as the screen gets what room there is.
        val share = ((containerSize - size) / (start + end)).coerceIn(0f, 1f)
        val before = offset - start * share
        val after = offset + size + end * share - containerSize
        return when {
            before >= 0 && after <= 0 -> 0f
            // Bigger than the screen, and filling it.
            before < 0 && after > 0 -> 0f
            abs(before) < abs(after) -> before
            else -> after
        }
    }
}

/** Text colours a step down from the body's. */
object Tone {
    val muted @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
    val faint @Composable get() = MaterialTheme.colorScheme.outline
}

/**
 * RomM's focus ring, for D-pad and keyboard navigation on handhelds: a purple outline [gap] outside
 * [shape] with a soft glow. Where a parent clips (a pill track), a negative gap puts it inside.
 */
fun Modifier.focusRing(shape: Shape = R.radiusMd, gap: Dp = 3.dp, color: Color = R.brandLight, enabled: Boolean = true): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this.focusSpot(enabled).onFocusChanged { focused = it.hasFocus }.ring(focused, shape, gap, color)
}

/**
 * Room for a finger around one of Material's small components: 48dp each way, however small it looks.
 * Goes before [focusRing], which then fits what's seen.
 */
fun Modifier.touchTarget(): Modifier = layout { measurable, constraints ->
    val p = measurable.measure(constraints)
    val least = 48.dp.roundToPx()
    val w = maxOf(p.width, least)
    val h = maxOf(p.height, least)
    layout(w, h) { p.place((w - p.width) / 2, (h - p.height) / 2) }
}

/** Takes up [x] and [y] less on each side than it is, so its edge lies over what's beside it. */
fun Modifier.overhang(x: Dp, y: Dp): Modifier = layout { measurable, constraints ->
    val dx = x.roundToPx()
    val dy = y.roundToPx()
    val p = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0, maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + 2 * dx else constraints.maxWidth, maxHeight = if (constraints.hasBoundedHeight) constraints.maxHeight + 2 * dy else constraints.maxHeight))
    layout((p.width - 2 * dx).coerceAtLeast(0), (p.height - 2 * dy).coerceAtLeast(0)) { p.place(-dx, -dy) }
}

/** The ring itself, for a component that tracks focus on its own. */
fun Modifier.ring(on: Boolean, shape: Shape, gap: Dp, color: Color = R.brandLight): Modifier = drawWithContent {
    drawContent()
    if (!on) return@drawWithContent
    val g = gap.toPx()
    val around = Size(size.width + 2 * g, size.height + 2 * g)
    if (around.minDimension <= 0f) return@drawWithContent
    val outline = shape.createOutline(around, layoutDirection, this)
    translate(-g, -g) {
        drawOutline(outline, R.brand.copy(alpha = 0.14f), style = Stroke(10.dp.toPx()))
        drawOutline(outline, R.brand.copy(alpha = 0.22f), style = Stroke(6.dp.toPx()))
        drawOutline(outline, color, style = Stroke(2.5.dp.toPx()))
    }
}

/** Grows a little while focused and gives while pressed, on the theme's expressive spring. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
fun Modifier.lift(source: InteractionSource, grow: Float = 1.03f): Modifier = composed {
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else if (focused) grow else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "lift")
    graphicsLayer { scaleX = scale; scaleY = scale }
}

/** Clickable, with a ripple and a focus ring in [shape]. */
fun Modifier.pressable(shape: Shape = R.radiusMd, enabled: Boolean = true, onClick: () -> Unit): Modifier = composed {
    this.focusRing(shape, enabled = enabled).clip(shape).clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = ripple(),
        enabled = enabled,
        onClick = onClick,
    )
}
