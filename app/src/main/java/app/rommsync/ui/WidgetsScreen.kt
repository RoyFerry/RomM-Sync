package app.rommsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.Widgets
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import app.rommsync.data.HomeWidgets

/** Which widgets Home opens with, and in what order. Each change is kept at once. */
@Composable
fun WidgetsScreen(compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val now by App.settings.widgets.collectAsStateWithLifecycle()
    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 720.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Panel {
            PanelTitle("Home widgets", Icons.Outlined.Widgets)
            Spacer(Modifier.height(8.dp))
            now.order.forEachIndexed { i, w -> key(w) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { SwitchRow(w.label, w.about, w !in now.hidden) { App.settings.setWidgets(App.settings.widgets.value.shows(w, it)) } }
                    Spacer(Modifier.width(8.dp))
                    Move(Icons.Outlined.ArrowUpward, "Move ${w.label} up", i > 0) { App.settings.setWidgets(App.settings.widgets.value.moved(w, -1)) }
                    Move(Icons.Outlined.ArrowDownward, "Move ${w.label} down", i < now.order.lastIndex) { App.settings.setWidgets(App.settings.widgets.value.moved(w, 1)) }
                }
            } }
        }
        Btn("Reset", { App.settings.setWidgets(HomeWidgets()) }, kind = BtnKind.OUTLINED, icon = Icons.Outlined.Restore, enabled = now != HomeWidgets())
    }
}

/** At the end of the list it stays in place, unusable, so the other keeps its own. */
@Composable
private fun Move(icon: ImageVector, label: String, can: Boolean, onClick: () -> Unit) {
    IconButton({ if (can) onClick() }, Modifier.touchTarget().focusRing(R.pill, enabled = can), enabled = can) { Icon(icon, label) }
}
