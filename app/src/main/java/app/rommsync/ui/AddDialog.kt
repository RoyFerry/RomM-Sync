package app.rommsync.ui

import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.PickedFiles
import app.rommsync.data.AddFiles
import app.rommsync.data.AddKind
import app.rommsync.data.AddPlan
import app.rommsync.data.AndroidBackups
import app.rommsync.data.App
import app.rommsync.data.GameItem
import app.rommsync.data.PickedFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Has the user pick a file, and then say what it is, to put it where it belongs here and on RomM. From the page of
 * platform [platformKey] or [game], it's taken to be that one's; [kind] is what it is there, if not told by its name.
 */
@Composable
internal fun rememberAdding(host: AppActions, platformKey: String? = null, game: GameItem? = null, kind: AddKind? = null): () -> Unit {
    var picked by remember { mutableStateOf<Uri?>(null) }
    val scanning = rememberAskingToScan()
    picked?.let { AddDialog(it, platformKey, game, kind, scanning) { picked = null } }
    return { host.pickFile { picked = it } }
}

private fun opened(uri: Uri): PickedFile {
    val resolver = App.context.contentResolver
    val name = PickedFiles.nameOf(App.context, uri)?.let(PickedFiles::safeName) ?: throw IOException("The file's name can't be read.")
    val size = runCatching { resolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null } }.getOrNull()
    return PickedFile(name, size, { resolver.openInputStream(uri) ?: throw IOException("it couldn't be opened") }, { DocumentsContract.deleteDocument(resolver, uri) })
}

@Composable
private fun AddDialog(uri: Uri, platformKey: String?, from: GameItem?, given: AddKind?, scanning: (() -> Unit) -> Unit, onDismiss: () -> Unit) {
    val library by App.library.collectAsStateWithLifecycle()
    val platforms = remember(library) { library.platforms.filter { it.id != null && it.slug != AndroidBackups.ANDROID }.sortedBy { it.name.lowercase() } }
    var file by remember { mutableStateOf<PickedFile?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var kind by remember { mutableStateOf(given ?: AddKind.GAME) }
    var platformId by remember { mutableStateOf(platformKey) }
    var gameId by remember { mutableStateOf(from?.key) }
    var place by remember { mutableStateOf<File?>(null) }
    var remove by remember { mutableStateOf(App.settings.removeAdded) }
    LaunchedEffect(uri) {
        withContext(Dispatchers.IO) {
            runCatching {
                val f = opened(uri)
                val told = given ?: AddFiles.kindOf(f.name).let { if (it == AddKind.GAME && from != null) AddKind.MOD else it }
                // Of all platforms' games only where neither the page nor the file's type says which.
                val on = platformKey ?: AddFiles.platformOf(f.name, platforms)?.key
                val whose = from ?: if (told == AddKind.GAME) null else AddFiles.gameOf(f.name, if (on != null) library.gamesOf(on) else library.games)
                Triple(f, told, (on ?: whose?.platformKey) to whose?.key)
            }
        }.onSuccess { (f, told, of) -> kind = told; platformId = of.first; gameId = of.second; file = f }.onFailure { error = it.message }
    }
    val platform = platforms.firstOrNull { it.key == platformId }
    val games = remember(library, platformId) { platformId?.let(library::everyGameOf).orEmpty().sortedBy { it.title.lowercase() } }
    val game = games.firstOrNull { it.key == gameId }?.takeIf { kind != AddKind.GAME }
    val f = file
    // Null while it's looked up.
    val plan by produceState<AddPlan?>(null, f, kind, platform, game) {
        value = null
        place = null
        if (f != null) value = withContext(Dispatchers.IO) { App.adds.plan(f.name, kind, platform, game) }.also { place = it.places.singleOrNull() }
    }
    CompositionLocalProvider(LocalFocusSpots provides null) {
        AlertDialog(
            onDismissRequest = onDismiss,
            modifier = Modifier.dialogWidth(640.dp),
            properties = DialogProperties(usePlatformDefaultWidth = false),
            title = { Text("Add a file") },
            text = {
                val scroll = rememberScrollState()
                Column(Modifier.fillMaxWidth().dpadScroll(scroll).fadeEnds(scroll).verticalScroll(scroll)) {
                    error?.let { Muted(it, color = MaterialTheme.colorScheme.error) }
                    if (f == null) { if (error == null) Loading(); return@Column }
                    Text(f.name, style = MaterialTheme.typography.titleMedium)
                    f.size?.let { Muted(sizeText(it)) }
                    Spacer(Modifier.height(12.dp))
                    Field("Type") { FilterMenu("Type", AddKind.entries.map { it to it.label }, kind, { kind = it }) }
                    Field("Platform") { FilterMenu("Platform", listOfNotNull((null to "Choose").takeIf { platform == null }) + platforms.map { it.key to it.name }, platform?.key, { platformId = it; gameId = null }) }
                    if (kind != AddKind.GAME && platform != null) Field("Game") { FilterMenu("Game", listOfNotNull((null to "Choose").takeIf { game == null }) + games.map { it.key to it.title }, game?.key, { gameId = it }) }
                    val p = plan
                    if (p != null && p.places.size > 1) Field("Folder") { FilterMenu("Folder", listOfNotNull((null to "Choose").takeIf { place == null }) + p.places.map { it to "${it.parentFile?.name}/" }, place, { place = it }) }
                    Spacer(Modifier.height(8.dp))
                    p?.problem?.let { Muted(it, color = MaterialTheme.colorScheme.error) }
                    place?.let { Muted(if (kind == AddKind.GAME || game?.romId != null) "Goes to ${it.parent}/, then to RomM." else "Goes to ${it.parent}/.") }
                    p?.note?.let { Spacer(Modifier.height(4.dp)); Muted(it, color = R.warning) }
                    Spacer(Modifier.height(8.dp))
                    SwitchRow("Delete original after copying", null, remove) { remove = it }
                }
            },
            confirmButton = {
                Btn("Add", {
                    val to = place
                    if (f != null && platform != null && to != null) {
                        App.settings.removeAdded = remove
                        val start = { App.adds.add(f, kind, platform, game, games, to, remove); Unit }
                        onDismiss()
                        if (kind == AddKind.GAME) scanning(start) else start()
                    }
                }, kind = BtnKind.PRIMARY, enabled = f != null && place != null)
            },
            dismissButton = { Btn("Cancel", onDismiss, kind = BtnKind.TEXT) },
        )
    }
}

/** A choice with what it's of before it. */
@Composable
private fun Field(label: String, choice: @Composable () -> Unit) = Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
    Text(label, Modifier.width(88.dp), color = Tone.muted, style = MaterialTheme.typography.bodyMedium)
    choice()
}
