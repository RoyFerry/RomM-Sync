package app.rommsync.ui

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.said
import app.rommsync.romm.PatchFile
import app.rommsync.romm.PatchOrder
import app.rommsync.romm.PatchSource
import app.rommsync.PickedFiles
import app.rommsync.data.App
import app.rommsync.data.GameItem
import app.rommsync.data.patchedFile
import app.rommsync.data.patchedName
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The patches RomM 5.5 applies, for a server that doesn't say. */
private val PATCH_TYPES = listOf(".ips", ".ups", ".bps", ".ppf", ".rup", ".aps", ".bdf", ".pmsr", ".vcdiff", ".xdelta")

enum class Goes(val label: String) { DEVICE("This device"), ROMM("RomM"), BOTH("Both") }

/**
 * What's chosen on game [romId]'s Patch tab, and what came of it: kept for as long as the game's page is
 * open, whatever is over it. [tidy] deletes the copies of picked files that nothing has chosen any more.
 */
class Patching(val romId: Int, private val tidy: () -> Unit) {
    // Not the page's, so that leaving it for another doesn't cut these short.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var loading: Job? = null
    private var picks = 0
    private var copies by mutableIntStateOf(0)
    /** Whether a picked file is being copied. */
    val copying: Boolean get() = copies > 0
    var files by mutableStateOf<List<PatchFile>?>(null)
        private set
    var types by mutableStateOf(PATCH_TYPES)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var base by mutableStateOf<PatchFile?>(null)
        private set
    /** The file to patch in [base], if that's a zip. */
    var member by mutableStateOf<String?>(null)
    var patch by mutableStateOf<PatchSource?>(null)
        private set
    /** The new game's name, if it isn't the usual one. */
    var typed by mutableStateOf<String?>(null)
    var wanted by mutableStateOf(Goes.DEVICE)
    /** The Job patching it. */
    var started by mutableStateOf<Long?>(null)

    fun patch(f: PatchFile?) {
        if (f?.id != base?.id) typed = null
        val inside = f?.zipped().orEmpty()
        if (f?.id != base?.id || inside.none { it.name == member }) member = inside.singleOrNull()?.name
        base = f
    }

    /** Picks one by hand, over any file still being copied. */
    fun choose(p: PatchSource) { picks++; with(p) }

    private fun with(p: PatchSource?) {
        if (p != patch) typed = null
        patch = p
    }

    /** Asks RomM for the game's files. What's chosen stays so, if it's still there. */
    fun load() {
        if (loading?.isActive == true) return
        error = null
        loading = scope.launch {
            withContext(Dispatchers.IO) { runCatching { App.remote.client().let { it.patchFiles(romId) to it.server().patchTypes } } }.onSuccess { (all, known) ->
                files = all
                if (known.isNotEmpty()) types = known
                val bases = all.patchable()
                patch(bases.firstOrNull { it.id == base?.id } ?: bases.singleOrNull())
                val patches = all.patches()
                if (patch?.file == null) with((patches.firstOrNull { it.id == patch?.fileId } ?: patches.singleOrNull())?.let { PatchSource(it.name, fileId = it.id) })
                // Known from before, they're still good to choose from.
            }.onFailure { if (files == null) error = it.said() }
        }
    }

    fun picked(uri: android.net.Uri) {
        error = null
        val pick = ++picks
        copies++
        scope.launch {
            val got = withContext(Dispatchers.IO) {
                runCatching {
                    val name = PickedFiles.nameOf(App.context, uri) ?: throw java.io.IOException("Its name can't be read")
                    if (types.none { name.endsWith(it, true) }) throw java.io.IOException("$name isn't a supported patch. Use ${types.joinToString(" ")}")
                    PatchSource(name, PickedFiles.copy(App.context, uri, name, App.patches))
                }
            }
            copies--
            // Not if another was picked meanwhile.
            if (pick == picks) got.onSuccess { with(it) }.onFailure { error = it.said() }
            tidy()
        }
    }
}

/** Has RomM apply a patch file to a game's file: what to patch, with what, and where the new game goes. */
@Composable
fun PatchTab(g: GameItem, s: Patching?, actions: AppActions) {
    val romId = g.romId
    if (romId == null || s == null) {
        NotePanel("Patch", Icons.Outlined.Healing, "Upload this game to patch it.")
        return
    }
    val library by App.library.collectAsStateWithLifecycle()
    val folder = library.platform(g.platformKey)?.folder
    // Without a folder (any more), only RomM can have it.
    val goes = if (folder != null) s.wanted else Goes.ROMM
    LaunchedEffect(s) { s.load() }

    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val history by App.jobs.history.collectAsStateWithLifecycle()
    val job = s.started?.let { id -> jobs.firstOrNull { it.id == id } ?: history.firstOrNull { it.id == id } }
    val busy = job?.active() == true

    val scanning = rememberAskingToScan()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        val all = s.files
        s.error?.let {
            if (all == null) NotePanel("Patch", Icons.Outlined.Healing, it) { s.load() }
            else Panel { Muted(it, color = MaterialTheme.colorScheme.error) }
        }
        if (all == null) {
            if (s.error == null) Loading()
            return@Column
        }
        Panel {
            Eyebrow("Game file", icon = Icons.Outlined.CloudQueue)
            Spacer(Modifier.height(8.dp))
            val bases = all.patchable()
            when (bases.size) {
                0 -> Muted("No file to patch.")
                1 -> Muted("${bases[0].name} · ${sizeText(bases[0].size)}")
                else -> bases.forEach { f -> PickRow(f.name, sizeText(f.size), f.id == s.base?.id) { s.patch(f) } }
            }
            val inside = s.base?.zipped().orEmpty()
            if (inside.size > 1) {
                Spacer(Modifier.height(12.dp))
                Eyebrow("File inside it")
                Spacer(Modifier.height(8.dp))
                inside.forEach { m -> PickRow(m.name, sizeText(m.size), m.name == s.member) { s.member = m.name } }
            }
            Spacer(Modifier.height(12.dp))
            Muted("RomM makes a patched copy. The original stays.")
        }
        Panel {
            Eyebrow("Patch", icon = Icons.Outlined.Healing)
            Spacer(Modifier.height(8.dp))
            all.patches().forEach { f -> PickRow(f.name, "On RomM", s.patch?.fileId == f.id) { s.choose(PatchSource(f.name, fileId = f.id)) } }
            s.patch?.takeIf { it.file != null }?.let { p -> PickRow(p.name, "From this device", true) {} }
            if (s.patch == null) { Muted("Choose a patch file: ${s.types.joinToString(" ")}"); Spacer(Modifier.height(4.dp)) }
            Spacer(Modifier.height(8.dp))
            Btn(if (s.copying) "Reading…" else if (s.patch?.file != null) "Choose another file" else "Choose a file", { actions.pickFile(s::picked) }, kind = if (s.patch == null) BtnKind.PRIMARY else BtnKind.TONAL, enabled = !s.copying, icon = Icons.Outlined.FileOpen)
        }
        val b = s.base
        val p = s.patch
        Panel {
            Eyebrow("New game", icon = Icons.Outlined.Save)
            Spacer(Modifier.height(12.dp))
            val name = s.typed ?: if (b != null && p != null) patchedName(b.name, p.name) else ""
            DpadField(enabled = b != null && p != null) { m ->
                OutlinedTextField(name, { s.typed = it }, m.fillMaxWidth(), singleLine = true, enabled = b != null && p != null, label = { Text("Name") }, supportingText = b?.takeIf { name.isNotBlank() }?.let { { Text("Saved as ${patchedFile(name, it.name)}") } })
            }
            Spacer(Modifier.height(8.dp))
            if (folder != null) {
                Choice(Goes.entries.map { it to it.label }, goes, { s.wanted = it })
                Spacer(Modifier.height(6.dp))
                Muted(when (goes) { Goes.DEVICE -> "Saves to $folder/."; Goes.ROMM -> "Adds a new game to RomM."; Goes.BOTH -> "Saves to $folder/ and adds a new game to RomM." })
            } else Muted("Adds a new game to RomM. To save it here too, pick a folder on the platform's page.")
            Spacer(Modifier.height(16.dp))
            val ready = b != null && p != null && name.isNotBlank() && (b.zipped().size <= 1 || s.member != null)
            Btn(
                if (busy) "Cancel" else "Patch",
                {
                    if (busy) job?.let { App.jobs.cancel(it.id) }
                    else if (b != null && p != null) {
                        val order = PatchOrder(romId, b, s.member.takeIf { b.zipped().size > 1 }, p, patchedFile(name, b.name), goes != Goes.ROMM, goes != Goes.DEVICE)
                        if (order.toRomm) scanning { s.started = App.remote.patch(order) } else s.started = App.remote.patch(order)
                    }
                },
                kind = if (busy) BtnKind.DANGER else BtnKind.PRIMARY, icon = if (busy) Icons.Outlined.Close else Icons.Outlined.Healing, enabled = busy || ready,
            )
            if (job != null) {
                Spacer(Modifier.height(12.dp))
                val color = when { job.state == "failed" -> MaterialTheme.colorScheme.error; job.warning -> R.warning; job.state == "done" -> R.success; else -> Tone.muted }
                Text(activityTitle(job), color = color, style = MaterialTheme.typography.titleSmall)
                (if (busy) activityNow(job, jobs) else activityOutcome(job))?.let { Muted(it) }
                if (busy) { Spacer(Modifier.height(8.dp)); Progress(if (job.total > 0) job.done.toFloat() / job.total else null) }
            }
        }
    }
}

/** The files a patch can go on: the game's own, or all but patches where RomM hasn't said which those are. */
private fun List<PatchFile>.patchable(): List<PatchFile> = filter { !it.missing }.let { there -> there.filter { it.category == "game" }.ifEmpty { there.filter { it.category == null } } }
private fun List<PatchFile>.patches(): List<PatchFile> = filter { it.category == "patch" && !it.missing }
/** What's in it, if it's a zip: the only archive RomM patches a file inside of. */
private fun PatchFile.zipped(): List<PatchFile.Member> = if (name.endsWith(".zip", true)) members.orEmpty() else emptyList()
