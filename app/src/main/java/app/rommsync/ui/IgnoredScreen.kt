package app.rommsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.outlined.InsertDriveFile
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.GameItem
import androidx.compose.material.icons.outlined.Android
import java.io.File

/** Everything ignored, whole folders apart from single files, each with a button to stop. */
@Composable
fun IgnoredScreen(compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val ignored by App.settings.ignored.collectAsStateWithLifecycle()
    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    if (ignored.folders.isEmpty() && ignored.games.isEmpty()) {
        Column(Modifier.fillMaxSize().verticalScroll(scroll), verticalArrangement = Arrangement.Center) {
            EmptyState(Icons.Outlined.VisibilityOff, "Nothing ignored", "Folders and games you ignore appear here.")
        }
        return
    }
    Column(
        Modifier.fillMaxSize().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Section("Folders", Icons.Outlined.Folder, ignored.folders, { "$it/" }, { null }) { App.settings.ignoreFolder(it, false) }
        Section("Files", Icons.AutoMirrored.Outlined.InsertDriveFile, ignored.games.filterNot { it.startsWith(GameItem.APP) }.toSet(), { File(it).name }, { File(it).parent }) { App.settings.ignoreGames(listOf(it), false) }
        val apps by App.apps.collectAsStateWithLifecycle()
        Section("Installed games", Icons.Outlined.Android, ignored.games.filter { it.startsWith(GameItem.APP) }.toSet(), { id -> id.removePrefix(GameItem.APP).let { p -> apps?.firstOrNull { it.pkg == p }?.label ?: p } }, { it.removePrefix(GameItem.APP) }) { App.settings.ignoreGames(listOf(it), false) }
    }
}

@Composable
private fun Section(title: String, icon: ImageVector, items: Set<String>, name: (String) -> String, where: (String) -> String?, restore: (String) -> Unit) {
    if (items.isEmpty()) return
    Panel {
        PanelTitle(title, icon)
        Spacer(Modifier.height(8.dp))
        items.sortedBy { name(it).lowercase() }.forEach { item -> key(item) {
            Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(name(item), style = MaterialTheme.typography.bodyMedium)
                    where(item)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Tone.muted) }
                }
                IconButton({ restore(item) }, Modifier.touchTarget().focusRing(R.pill)) { Icon(Icons.Outlined.Close, "Stop ignoring ${name(item)}") }
            }
        } }
    }
}
