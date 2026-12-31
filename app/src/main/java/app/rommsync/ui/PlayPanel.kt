package app.rommsync.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Timer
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
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.data.App
import app.rommsync.data.playedText

/** Whether RomM is told what's played here, and what became of that. */
@Composable
internal fun PlayPanel(actions: AppActions) {
    val on by App.settings.trackPlay.collectAsStateWithLifecycle()
    val shots by App.settings.sendShots.collectAsStateWithLifecycle()
    val all by App.plays.state.collectAsStateWithLifecycle()
    val library by App.library.collectAsStateWithLifecycle()
    // Given in Android's settings: looked at again on coming back.
    var allowed by remember { mutableStateOf(App.hasUsageAccess()) }
    LifecycleResumeEffect(on) { allowed = App.hasUsageAccess(); onPauseOrDispose {} }
    var choosing by remember { mutableStateOf(false) }
    if (choosing) EmulatorsDialog { choosing = false }
    Panel {
        PanelTitle("Play time", Icons.Outlined.Timer)
        Spacer(Modifier.height(12.dp))
        SwitchRow("Track play time", "Tells RomM what you play and for how long.", on) { App.settings.setTrackPlay(it) }
        SwitchRow("Upload screenshots", "Adds screenshots you take while playing to that game on RomM.", shots, enabled = on) { App.settings.setSendShots(it) }
        if (!on) return@Panel
        Spacer(Modifier.height(8.dp))
        if (!allowed) {
            Muted("Needs usage access to see which app is open. If Android blocks it, open RomM Sync's app info, then ⋮ > Allow restricted settings.", color = R.warning)
            Spacer(Modifier.height(8.dp))
            Btn("Give usage access", actions.grantUsage, kind = BtnKind.PRIMARY, icon = Icons.Outlined.Settings)
        } else {
            val plays = remember(all) { App.plays.now() }
            fun name(romId: Int) = library.game("r$romId")?.title ?: "A game"
            val open = plays.open
            val last = plays.plays.lastOrNull()?.play
            Muted(
                if (open != null) "Playing: ${name(open.romId)}, ${playedText(open.ms)}"
                else if (last != null) "Last: ${name(last.romId)}, ${playedText(last.ms)}, ${agoText(last.end)}" else "Nothing played yet.",
            )
            val waiting = plays.waiting(shots)
            if (waiting > 0) Muted("$waiting not sent yet" + plays.error?.let { ": $it" }.orEmpty())
            Spacer(Modifier.height(12.dp))
            Btn("Emulators", { choosing = true }, icon = Icons.Outlined.SportsEsports)
        }
    }
}

/** Which apps run ROMs. Most are known by themselves; the user can say otherwise. */
@Composable
private fun EmulatorsDialog(onDismiss: () -> Unit) {
    val apps by App.apps.collectAsStateWithLifecycle()
    val said by App.settings.playApps.collectAsStateWithLifecycle()
    // In the order they're in as it opens: those switched stay where they are.
    val all = remember(apps) { apps.orEmpty().sortedBy { !App.runsRoms(it.pkg) } }
    CompositionLocalProvider(LocalFocusSpots provides null) { AlertDialog(
        onDismissRequest = onDismiss, modifier = Modifier.dialogWidth(), properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text("Emulators") },
        text = {
            Column {
                Muted("Track play time in these apps.")
                Spacer(Modifier.height(8.dp))
                LazyColumn(Modifier.heightIn(max = 420.dp)) { items(all, key = { it.pkg }) { a -> SwitchRow(a.label, a.pkg, remember(said) { App.runsRoms(a.pkg) }) { App.settings.setPlayApp(a.pkg, it) } } }
            }
        },
        confirmButton = { Btn("Done", onDismiss, kind = BtnKind.TEXT) },
    ) }
}
