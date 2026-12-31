package app.rommsync.ui

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material.icons.automirrored.outlined.StickyNote2
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.said
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommException
import app.rommsync.romm.RommNote
import app.rommsync.romm.SaveSync
import app.rommsync.data.App
import app.rommsync.data.GameItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID

/** The id of a note not on RomM yet. */
private const val NEW = 0

/**
 * The notes being saved, by a key each time one is opened gets: true until RomM has it, then false.
 * Kept outside the page, as a save goes on when its tab or page is left.
 */
internal object NoteSaves {
    /** On signing out: they were for that RomM's games. */
    fun forget() { state.clear(); failed.clear() }

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val state = mutableStateMapOf<String, Boolean>()
    /** Why one couldn't be saved, by the same key; "" for want of permission. Shown when its tab is opened again. */
    val failed = mutableStateMapOf<String, String>()
}

/** The game's notes on RomM: the user's own, which can be written here, and those others made public. */
@Composable
internal fun Notes(g: GameItem) {
    val romId = g.romId
    if (romId == null) {
        NotePanel("Notes", Icons.AutoMirrored.Outlined.StickyNote2, "Upload this game to add notes.")
        return
    }
    val connection by App.remote.connection.collectAsStateWithLifecycle()
    var notes by remember(romId) { mutableStateOf<List<RommNote>?>(null) }
    var loads by remember { mutableIntStateOf(0) }
    var unreachable by remember(romId) { mutableStateOf<String?>(null) }
    LaunchedEffect(romId, loads) {
        unreachable = null
        withContext(Dispatchers.IO) { runCatching { App.remote.client().notes(romId) } }.onSuccess { notes = it }.onFailure { unreachable = it.said() }
    }

    // The note being written, kept while another tab or screen is open.
    var editing by rememberSaveable { mutableStateOf<Int?>(null) }
    var title by rememberSaveable { mutableStateOf("") }
    var content by rememberSaveable { mutableStateOf("") }
    var public by rememberSaveable { mutableStateOf(false) }
    var openedAt by rememberSaveable { mutableStateOf("") }
    var draft by rememberSaveable { mutableStateOf("") }
    var working by remember { mutableStateOf(false) }
    val saving = NoteSaves.state[draft]
    val busy = working || saving == true
    var problemHere by remember { mutableStateOf<String?>(null) }
    val failed = NoteSaves.failed[draft].takeIf { editing != null }
    val error = problemHere ?: failed?.takeIf { it.isNotEmpty() }
    var deleting by remember { mutableStateOf<RommNote?>(null) }
    /** What RomM refused for want of permission, to do once that's given. */
    var refused by remember { mutableStateOf<(() -> Unit)?>(null) }
    var approving by remember { mutableStateOf(false) }

    // Saved, maybe while another tab was open.
    LaunchedEffect(saving) { if (saving == false) { editing = null; NoteSaves.state.remove(draft); loads++ } }
    val denied = refused != null || failed == ""

    fun open(n: RommNote?) {
        draft = UUID.randomUUID().toString()
        editing = n?.id ?: NEW
        title = n?.title.orEmpty()
        content = n?.content.orEmpty()
        public = n?.public ?: false
        openedAt = n?.updatedAt.orEmpty()
        problemHere = null
        refused = null
    }

    /** Does [change] on RomM, for the note being written if there's a [draft], then lists the notes again. */
    fun change(draft: String?, change: (RommClient) -> Unit) {
        if (working || (draft != null && NoteSaves.state[draft] == true)) return
        working = true
        if (draft != null) { NoteSaves.state[draft] = true; NoteSaves.failed.remove(draft) }
        problemHere = null
        refused = null
        // The ids are this RomM's.
        val gen = App.remote.generationNow()
        NoteSaves.scope.launch {
            withContext(Dispatchers.IO) { runCatching { change(App.remote.client(gen)) } }.onSuccess { if (draft != null) NoteSaves.state[draft] = false else loads++ }.onFailure {
                val permission = (it as? RommException)?.status == 403
                if (draft != null) { NoteSaves.failed[draft] = if (permission) "" else it.said(); NoteSaves.state.remove(draft) }
                else if (permission) refused = { change(null, change) } else problemHere = it.said()
            }
            working = false
        }
    }

    fun save() {
        val id = editing ?: return
        NoteSaves.failed.remove(draft)
        refused = null
        val t = title.trim()
        val c = content
        val p = public
        val was = openedAt
        if (t.isEmpty()) { problemHere = "Give it a title"; return }
        // RomM wants a user's titles for a game unlike each other; others' don't matter.
        if (notes.orEmpty().any { it.title == t && it.id != id && it.username == connection.user }) { problemHere = "There's a note with this title already"; return }
        change(draft) { api ->
            if (id == NEW) api.addNote(romId, t, c, p) else {
                val now = api.notes(romId).firstOrNull { it.id == id } ?: throw IOException("This note was deleted on RomM. Copy your text, then cancel.")
                if (now.updatedAt != was) throw IOException("This note changed on RomM. Copy your text, cancel, and edit it again.")
                api.updateNote(romId, id, t, c, p)
            }
        }
    }

    /** Whether there's anything in it that isn't on RomM. */
    fun changed(): Boolean {
        if (editing == NEW) return title.isNotBlank() || content.isNotBlank()
        val n = notes?.firstOrNull { it.id == editing } ?: return true
        return title != n.title || content != n.content || public != n.public
    }
    fun drop() { editing = null; NoteSaves.failed.remove(draft); problemHere = null; refused = null }
    var discarding by remember { mutableStateOf(false) }

    val problem = @Composable {
        error?.let { Muted(it, color = MaterialTheme.colorScheme.error); Spacer(Modifier.height(12.dp)) }
        if (denied) {
            Muted("This device isn't approved to write notes yet.", color = MaterialTheme.colorScheme.error)
            Spacer(Modifier.height(8.dp))
            Btn("Approve in RomM", { approving = true }, kind = BtnKind.PRIMARY)
            Spacer(Modifier.height(12.dp))
        }
    }

    if (editing != null) {
        Panel {
            DpadField(enabled = !busy) { m -> OutlinedTextField(title, { title = it }, m.fillMaxWidth(), singleLine = true, label = { Text("Title") }, enabled = !busy) }
            Spacer(Modifier.height(8.dp))
            DpadField(enabled = !busy, lines = true) { m -> OutlinedTextField(content, { content = it }, m.fillMaxWidth(), minLines = 5, label = { Text("Note") }, enabled = !busy) }
            Spacer(Modifier.height(4.dp))
            SwitchRow("Public", "Everyone on this RomM can read it.", public, enabled = !busy) { public = it }
            Spacer(Modifier.height(8.dp))
            problem()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(if (busy) "Saving…" else "Save", ::save, kind = BtnKind.PRIMARY, enabled = !busy)
                Btn("Cancel", { if (changed()) discarding = true else drop() }, kind = BtnKind.DANGER, enabled = !busy)
            }
        }
    } else {
        val list = notes
        // All of it in panels, so that nothing stands loose between the dial and the first.
        if (error != null || denied) { Panel { problem() }; Spacer(Modifier.height(12.dp)) }
        unreachable?.let {
            NotePanel("Notes", Icons.AutoMirrored.Outlined.StickyNote2, it) { loads++ }
            Spacer(Modifier.height(12.dp))
        }
        if (list == null) { if (unreachable == null) Loading() }
        else Panel {
            val (own, others) = list.sortedBy { it.title.lowercase() }.partition { it.username == connection.user }
            val edit = remember { FocusRequester() }
            PanelHead("Notes", Icons.AutoMirrored.Outlined.StickyNote2) {
                IconBtn(Icons.Outlined.Add, "Add a note", { open(null) },
                    // Not to Delete, which is nearer.
                    Modifier.focusProperties { if (own.isNotEmpty()) down = edit })
            }
            if (list.isEmpty()) { Spacer(Modifier.height(12.dp)); Muted("No notes yet.") }
            (own + others).forEachIndexed { i, n -> key(n.id) {
                if (i > 0) HorizontalDivider(Modifier.padding(vertical = 16.dp), color = R.border) else Spacer(Modifier.height(12.dp))
                Column {
                    Text(n.title, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Muted(listOfNotNull(n.username.takeIf { n in others }?.let { "By $it" }, SaveSync.parseTime(n.updatedAt)?.let { agoText(it) }).joinToString(" · "))
                        if (n.public && n in own) Tag("Public", R.info, Icons.Outlined.Public)
                    }
                    if (n.content.isNotBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(remember(n.content) { markdown(n.content.trim()) }, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (n in own) {
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Btn("Edit", { open(n) }, if (i == 0) Modifier.focusRequester(edit) else Modifier, icon = Icons.Outlined.Edit, enabled = !busy)
                            Btn("Delete", { deleting = n }, kind = BtnKind.DANGER, icon = Icons.Outlined.DeleteOutline, enabled = !busy)
                        }
                    }
                }
            } }
        }
    }

    if (discarding && editing != null) Confirm("Discard your changes?", null, "Discard", ::drop, { discarding = false }, danger = true)
    deleting?.let { n ->
        Confirm("Delete this note?", "\"${n.title}\" will be deleted from RomM. This can't be undone.", "Delete", { change(null) { it.deleteNote(romId, n.id) } }, { deleting = null }, danger = true)
    }
    if (approving) ApproveAgain("Writing notes needs another approval in RomM.") { ok ->
        approving = false
        if (ok) refused?.invoke() ?: save()
    }
}
