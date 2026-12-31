package app.rommsync.ui

import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.produceState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.LinkOff
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import app.rommsync.romm.RommRomFile
import app.rommsync.data.App
import app.rommsync.data.ExtraItem
import app.rommsync.data.ExtraKind
import app.rommsync.data.Extras
import app.rommsync.data.GameItem
import app.rommsync.data.Where
import java.io.File

/** What can be done with one of the files that go with [g]: where it is, deleting it from either place, and having it [replace] the file RomM has as the game, [replaces]. [items] are the game's extras. */
@Composable
internal fun ManageDialog(
    g: GameItem, name: String, kind: String, here: File?, there: RommRomFile?, differs: Boolean,
    deleteHere: () -> Unit = {}, notThis: (() -> Unit)? = null, replaces: RommRomFile? = null, items: List<ExtraItem>? = null, replace: (keep: Boolean) -> Unit = {}, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    /** Asking whether to replace: with whether the file that goes is here too, looked at before it opens. */
    var replacing by remember { mutableStateOf<Boolean?>(null) }
    replacing?.let { oldHere -> if (replaces != null) { ConfirmReplace(g, name, replaces, oldHere, { replace(it); onDismiss() }) { replacing = null }; return } }
    // Which copy it's been asked to delete: true for the one here.
    var asking by remember { mutableStateOf<Boolean?>(null) }
    val onRomm = there != null && !there.missing
    // Not one that may be part of the game.
    val apart = remember(g.rom, there) { there != null && g.rom?.let { Extras.apart(it, there) } == true }
    val canThere = onRomm && apart
    // The file may go while this is open: then back to what there is.
    when (asking.takeIf { if (it == true) here != null else canThere }) {
        true -> Confirm(
            "Delete from this device?",
            "$name will be deleted. " + when {
                !onRomm -> "It isn't on RomM, so this can't be undone."
                !apart -> "To get it back, you'd have to download the whole game."
                differs -> "RomM's copy is a different file."
                else -> "You can download it again from RomM."
            } + if (kind == ExtraKind.RECOMP.one) " Files its app built stay." else "",
            "Delete", { deleteHere(); onDismiss() }, { asking = null }, danger = true,
        )
        false -> Confirm(
            "Delete from RomM?",
            "Deletes $name for everyone on this server. " + when {
                here == null -> "It isn't on this device, so this can't be undone."
                differs -> "The copy here is a different file, and stays."
                else -> "The copy here stays."
            },
            "Delete", { App.extras.deleteThere(g, there!!); onDismiss() }, { asking = null }, danger = true,
        )
        null -> ManageSheet("Manage ${if (kind == "DLC") kind else kind.lowercase()}", onDismiss) {
            Fact("On device", here?.let { listOfNotNull(it.path, lengthOf(it)?.let { n -> "(${sizeText(n)})" }).joinToString(" ") } ?: "Not here")
            Fact("On RomM", there?.let { if (it.missing) "RomM has lost the file" else "${it.fullPath.ifEmpty { it.fileName }} (${sizeText(it.size)})" } ?: "Not there")
            if (replaces != null) ReplaceButton { scope.launch { isHere(g, replaces, items.orEmpty()).let { if (asking == null) replacing = it } } }
            Deletes(here != null, canThere) { asking = it }
            notThis?.let {
                Spacer(Modifier.height(8.dp))
                Btn("Not this game's", { it(); onDismiss() }, Modifier.fillMaxWidth(), icon = Icons.Outlined.LinkOff)
            }
        }
    }
}

private suspend fun isHere(g: GameItem, old: RommRomFile, items: List<ExtraItem>): Boolean = withContext(Dispatchers.IO) { Extras.oldHere(g, old, items) != null }

/** How big [f] is, null until that's been looked up, off the main thread. */
@Composable
internal fun lengthOf(f: File): Long? = produceState<Long?>(null, f) { value = withContext(Dispatchers.IO) { f.length() } }.value

/** Asks whether [name] is to replace [old] as the game on RomM ([here]: this device has that one too), and whether RomM is to keep that one as a recomp, which [onReplace] is told. */
@Composable
private fun ConfirmReplace(g: GameItem, name: String, old: RommRomFile, here: Boolean, onReplace: (keep: Boolean) -> Unit, onDismiss: () -> Unit) {
    val kept = g.rom?.let { Extras.keeps(it, old) } == true
    ManageSheet("Replace the game on RomM?", onDismiss, "Cancel") {
        Text("Makes $name the game for everyone on this server. Saves, notes and match are kept." + if (g.rom?.isFolder == false) " RomM will move the game into its own folder." else "")
        Spacer(Modifier.height(12.dp))
        Text(when {
            kept -> "RomM keeps ${old.fileName} as a recomp."
            here -> "Keeping ${old.fileName} on RomM uploads it again as a recomp (${sizeText(old.size)}). The copy here stays either way."
            else -> "${old.fileName} isn't on this device, so deleting it can't be undone. To keep it, download it first."
        })
        Spacer(Modifier.height(16.dp))
        if (kept) Btn("Replace", { onReplace(true) }, Modifier.fillMaxWidth(), kind = BtnKind.PRIMARY)
        else {
            if (here) {
                Btn("Replace and keep the old file", { onReplace(true) }, Modifier.fillMaxWidth(), kind = BtnKind.PRIMARY)
                Spacer(Modifier.height(8.dp))
            }
            Btn("Replace and delete the old file", { onReplace(false) }, Modifier.fillMaxWidth(), kind = BtnKind.DANGER)
        }
    }
}

/** Asks whether [g]'s file here is to take the place of [old], RomM's. */
@Composable
internal fun ConfirmReplaceOwn(g: GameItem, old: RommRomFile, onReplace: () -> Unit = {}, onDismiss: () -> Unit) = Confirm(
    "Replace RomM's file?",
    "Puts ${File(g.path.orEmpty()).name} (${sizeText(g.size)}) in place of ${old.fileName} (${sizeText(old.size)}) for everyone on this server. Saves, notes, screenshots, collections and match are kept." +
        (if (g.rom?.isFolder == false) " RomM will move the game into its own folder." else "") + "\n\nRomM's old file is deleted. This can't be undone.",
    "Replace", { App.extras.replaceOwn(g); onReplace(); onDismiss() }, onDismiss, danger = true,
)

@Composable
private fun ReplaceButton(onClick: () -> Unit) {
    Spacer(Modifier.height(8.dp))
    Btn("Replace the game on RomM", onClick, Modifier.fillMaxWidth(), kind = BtnKind.PRIMARY, icon = Icons.Outlined.SwapHoriz)
}

/** What can be done with [g] itself: deleting it here, or from RomM with all RomM has of it. [items] are its extras, null while they're looked for. */
@Composable
internal fun ManageGame(g: GameItem, items: List<ExtraItem>?, onDismiss: () -> Unit) {
    var asking by remember { mutableStateOf<Boolean?>(null) }
    val rom = g.rom
    val scope = rememberCoroutineScope()
    var replacing by remember { mutableStateOf<Boolean?>(null) }
    val unfinished = remember(g) { Extras.unfinished(g) }
    val old = unfinished?.let { Extras.replaces(g, it) }
    replacing?.let { oldHere -> if (old != null) { ConfirmReplace(g, unfinished.name, old, oldHere, { App.extras.replace(g, unfinished, it, items.orEmpty()); onDismiss() }) { replacing = null }; return } }
    // A recomp that's half replaced is finished as one.
    val own = remember(g, old) { if (old == null) App.extras.replaceable(g) else null }
    var replacingOwn by remember { mutableStateOf(false) }
    if (replacingOwn && own != null) { ConfirmReplaceOwn(g, own, onDismiss) { replacingOwn = false }; return }
    val size = rom?.let { r -> r.files.sumOf { it.size }.takeIf { it > 0 } ?: r.size } ?: 0
    when (asking.takeIf { if (it == true) g.path != null else rom != null }) {
        true -> ConfirmDelete(g, onDelete = onDismiss) { asking = null }
        false -> {
            // Its updates and such here don't count: they're no use without the game.
            val only = items?.count { it.downloadable }
            Confirm(
                "Delete ${g.title} from RomM?",
                "Deletes it for everyone on this server: ${Extras.told(rom!!)} (${sizeText(size)}).\n\n" +
                    when {
                        g.where == Where.ROMM -> "It isn't on this device, so this can't be undone. "
                        g.recomp != null -> "The recomp here stays, but RomM may have the only copy of the game. "
                        g.path == null -> "The installed app here stays, but RomM may have the only copy of its file. "
                        g.copyMayDiffer -> "The copy here stays, but may differ. "
                        else -> "The copy here stays. "
                    } +
                    when {
                        g.where != Where.BOTH || only == 0 -> ""
                        only != null -> "$only of its updates, DLC and mods ${if (only == 1) "is" else "are"} only on RomM. "
                        Extras.any(rom) -> "Some of its updates, DLC and mods may be only on RomM. "
                        else -> ""
                    } +
                    "\n\nNotes, ratings, screenshots and collections go too. RomM's saves and states may be lost, so sync them first.",
                "Delete", { App.deletes.fromRomm(g); onDismiss() }, { asking = null }, danger = true,
            )
        }
        null -> ManageSheet("Manage game", onDismiss) {
            Fact("On device", g.path?.let { "$it (${sizeText(g.size)})" } ?: g.installed?.let { "Installed as ${it.pkg}" } ?: g.recomp?.let { "Only its recomp: $it" } ?: "Not here")
            Fact("On RomM", rom?.let { "${it.fsPath.trim('/')}/${it.fsName}".trim('/') + " (${sizeText(size)}): ${Extras.told(it)}" } ?: "Not there")
            if (old != null) ReplaceButton { scope.launch { isHere(g, old, items.orEmpty()).let { if (asking == null) replacing = it } } }
            if (own != null) ReplaceButton { replacingOwn = true }
            Deletes(g.path != null, rom != null) { asking = it }
        }
    }
}

/** The buttons to delete a file from where it is. [ask] gets true for the copy here. */
@Composable
private fun Deletes(here: Boolean, there: Boolean, ask: (Boolean) -> Unit) {
    Spacer(Modifier.height(8.dp))
    if (here) Btn("Delete from this device", { ask(true) }, Modifier.fillMaxWidth(), kind = BtnKind.DANGER, icon = Icons.Outlined.DeleteOutline)
    if (here && there) Spacer(Modifier.height(8.dp))
    if (there) Btn("Delete from RomM", { ask(false) }, Modifier.fillMaxWidth(), kind = BtnKind.DANGER, icon = Icons.Outlined.CloudOff)
}

@Composable
private fun ManageSheet(title: String, onDismiss: () -> Unit, close: String = "Close", content: @Composable ColumnScope.() -> Unit) = CompositionLocalProvider(LocalFocusSpots provides null) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.dialogWidth(640.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(title) },
        text = {
            val scroll = rememberScrollState()
            Column(Modifier.fillMaxWidth().dpadScroll(scroll).fadeEnds(scroll).verticalScroll(scroll), content = content)
        },
        confirmButton = { Btn(close, onDismiss, kind = BtnKind.TEXT) },
    )
}
