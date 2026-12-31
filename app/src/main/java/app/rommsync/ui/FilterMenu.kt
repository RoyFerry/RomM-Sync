package app.rommsync.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** One choice of many, which a button opens a list of; it's called what's chosen. [what] says what it's a choice of. */
@Composable
fun <T> FilterMenu(what: String, items: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val label = items.firstOrNull { it.first == selected }?.second ?: selected.toString()
    Box(modifier) {
        Btn(label, { open = true }, Modifier.semantics { contentDescription = "$what: $label" }, kind = BtnKind.OUTLINED, icon = Icons.Outlined.ArrowDropDown)
        Choices(open, { open = false }, items, selected, onSelect)
    }
}

/** A [FilterMenu] as a round button, for the corner of a list whose heading says what's chosen. Filled in while that isn't the first of [items]. [counts] are how many each lists. */
@Composable
fun <T> FilterIconMenu(what: String, items: List<Pair<T, String>>, counts: Map<T, Int>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val label = items.firstOrNull { it.first == selected }?.second ?: selected.toString()
    Box(modifier) {
        IconBtn(Icons.Outlined.FilterList, "$what: $label", { open = true }, filled = selected != items.first().first)
        Choices(open, { open = false }, items, selected, onSelect, counts)
    }
}

@Composable
private fun <T> Choices(open: Boolean, close: () -> Unit, items: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, counts: Map<T, Int> = emptyMap()) {
    DropdownMenu(open, close, Modifier.heightIn(max = 360.dp)) {
        items.forEach { (value, text) ->
            val on = value == selected
            val count = counts[value]
            val check = @Composable { Icon(Icons.Outlined.Check, null, tint = R.brand) }
            DropdownMenuItem(
                { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) }, { close(); onSelect(value) },
                Modifier.focusRing(R.radiusMd, gap = (-4).dp).semantics { this.selected = on },
                trailingIcon = if (count != null) ({
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("$count", Modifier.padding(start = 16.dp, end = 12.dp), color = Tone.muted)
                        // Its room is kept, so that the counts line up.
                        Box(Modifier.size(24.dp)) { if (on) check() }
                    }
                }) else if (on) check else null,
            )
        }
    }
}
