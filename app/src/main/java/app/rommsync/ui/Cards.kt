package app.rommsync.ui

import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.getValue
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.indication
import androidx.compose.foundation.clickable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.rommsync.data.GameItem
import app.rommsync.data.PlatformItem
import app.rommsync.data.Where

/** How each place a game can be is shown. */
data class WhereLook(val label: String, val icon: ImageVector, val color: Color)

/** [colors] are those in use, or the dark look's for a badge on a cover. */
fun Where.look(colors: Palette = R.palette): WhereLook = when (this) {
    Where.BOTH -> WhereLook("On this device", Icons.Filled.CheckCircle, colors.success)
    Where.DEVICE -> WhereLook("Only on this device", Icons.Outlined.FileUpload, colors.warning)
    Where.ROMM -> WhereLook("Only on RomM", Icons.Outlined.CloudQueue, colors.info)
}

/** [Where.look], but for a game whose files here aren't RomM's. */
fun GameItem.look(colors: Palette): WhereLook = if (mismatch) WhereLook(DIFFERS, Icons.Outlined.WarningAmber, colors.warning) else where.look(colors)

const val DIFFERS = "Differs from RomM"

/** How tall covers are in a row that scrolls sideways: shorter on a short screen (a 4:3 handheld is about 480dp tall). */
@Composable
fun rowCoverHeight(): Dp = if (LocalConfiguration.current.screenHeightDp < 520) 168.dp else 200.dp

/**
 * A game: its cover with a status badge, the title under it. With [coverHeight] the card is as wide
 * as its platform's covers are at that height, as in RomM's rows; without, it fills its grid cell.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun GameCard(
    item: GameItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    coverHeight: Dp? = null,
    selected: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
    /** The list it's in, as in the [Spot] it opens its page from. */
    place: String? = null,
    detail: String = sizeText(item.size),
) {
    val look = item.look(Palette.Dark)
    val shape = CoverShapes.of(item.platformKey)
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Column(
        // Over its neighbours while its ring is on.
        modifier.zIndex(if (focused) 1f else 0f).then(if (coverHeight != null) Modifier.width(coverHeight * shape) else Modifier.fillMaxWidth())
            // The ring goes round the cover alone, as in RomM.
            .focusSpot().then(if (selected != null) Modifier.semantics { this.selected = selected } else Modifier).combinedClickable(source, null, onLongClickLabel = if (onLongClick != null) "Select" else null, onLongClick = onLongClick, onClick = onClick),
    ) {
        Box(Modifier.lift(source).ring(focused, R.radiusArt, 3.dp).clip(R.radiusArt).indication(source, ripple())) {
            Cover(item.cover, if (item.appArt) "" else item.title, Modifier.flyingCover(place, item.key).fillMaxWidth().aspectRatio(shape), platformKey = item.platformKey)
            if (item.appArt) AppIcon(item.installed!!, Modifier.align(Alignment.Center).fillMaxWidth(0.5f).aspectRatio(1f))
            // Selected is a border on the cover, focus a ring round it, so a card can show either or both.
            Box(Modifier.matchParentSize().border(if (selected == true) 3.dp else 1.dp, if (selected == true) R.brandLight else R.border, R.radiusArt))
            Box(
                Modifier.padding(7.dp).landingPop(item.where).size(26.dp).clip(CircleShape).background(R.scrim).border(1.dp, Color.White.copy(alpha = 0.12f), CircleShape),
                contentAlignment = Alignment.Center,
            ) { Icon(look.icon, look.label, tint = look.color, modifier = Modifier.size(15.dp)) }
            if (selected != null) {
                Box(
                    Modifier.align(Alignment.TopEnd).padding(7.dp).size(26.dp).clip(CircleShape)
                        .background(if (selected) R.brandSolid else R.scrim)
                        .border(1.5.dp, Color.White.copy(alpha = if (selected) 0f else 0.7f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) { if (selected) Icon(Icons.Filled.Check, null, tint = Color.White, modifier = Modifier.size(18.dp)) }
            }
        }
        Spacer(Modifier.height(9.dp))
        Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = if (coverHeight != null) 1 else 2, overflow = TextOverflow.Ellipsis)
        Text(detail, style = MaterialTheme.typography.bodySmall, color = Tone.muted, maxLines = 1)
    }
}

/** A platform as RomM tiles it, icon over name, with how much of it is on this device. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun PlatformTile(p: PlatformItem, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    // Expressive's shape change: rounder while focused or pressed.
    val corner by animateDpAsState(if (focused || pressed) 32.dp else 18.dp, MaterialTheme.motionScheme.fastSpatialSpec(), label = "corner")
    val shape = RoundedCornerShape(corner.coerceAtLeast(0.dp))
    Box(
        modifier.zIndex(if (focused) 1f else 0f).lift(source).ring(focused, shape, 2.dp).clip(shape).background(if (focused) R.glassStrong else R.glass).border(1.dp, R.border, shape)
            .focusSpot().clickable(source, ripple(), onClick = onClick),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp, 16.dp, 12.dp, 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            PlatformIcon(p.slug, p.name, Modifier.size(60.dp))
            Spacer(Modifier.height(10.dp))
            // Two lines' room whatever the name, so a row's bars line up.
            Box(contentAlignment = Alignment.Center) {
                // Two real lines, unseen: their height with large text isn't twice the height of one.
                Text("", style = MaterialTheme.typography.titleSmall, minLines = 2, modifier = Modifier.clearAndSetSemantics { })
                Text(p.name, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(4.dp))
            Text(
                if (p.total == 0) "No games yet" else if (p.id == null) "${p.total} here" else "${p.onDevice} of ${p.total} here",
                style = MaterialTheme.typography.labelMedium, color = Tone.muted, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            // No share of RomM's to show for a folder it has no platform for. As tall either way, so a row lines up.
            Box(Modifier.fillMaxWidth().heightIn(min = with(LocalDensity.current) { 4.dp + 16.sp.toDp() }), contentAlignment = Alignment.Center) {
                if (p.id != null) Meter(if (p.total == 0) 0f else p.onDevice.toFloat() / p.total)
                else Text("Not on RomM", style = MaterialTheme.typography.labelSmall, color = Tone.faint, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (p.id == null) Icons.Outlined.CloudOff else Icons.Outlined.Folder, null, tint = Tone.faint, modifier = Modifier.size(13.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    p.folder?.let { "$it/" } ?: "No folder",
                    style = MaterialTheme.typography.labelSmall, color = Tone.faint, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (p.deviceOnly > 0 && p.id != null) Row(
            Modifier.align(Alignment.TopEnd).padding(9.dp).clearAndSetSemantics { contentDescription = "${p.deviceOnly} to upload" },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Where.DEVICE.look().icon, null, tint = R.warning, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(2.dp))
            Text("${p.deviceOnly}", color = R.warning, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
        }
    }
}

/** A still share of a whole; [Progress] is for work going on. */
@Composable
fun Meter(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(4.dp).clip(R.pill).background(R.glassStrong)) {
        Box(Modifier.fillMaxWidth(fraction.coerceIn(0f, 1f)).fillMaxHeight().clip(R.pill).background(R.brand))
    }
}
