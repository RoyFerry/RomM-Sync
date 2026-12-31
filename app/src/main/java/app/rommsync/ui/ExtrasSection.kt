package app.rommsync.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material.icons.outlined.Healing
import androidx.compose.material.icons.outlined.SportsEsports
import androidx.compose.material.icons.outlined.Upgrade
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.said
import app.rommsync.data.App
import app.rommsync.data.ExtraItem
import app.rommsync.data.ExtraKind
import app.rommsync.data.Extras
import app.rommsync.data.GameExtras
import app.rommsync.data.GameItem
import app.rommsync.data.Where
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** As many as are listed of one kind: an unpacked mod can be thousands of files. */
private const val SHOWN = 50

/** What a file is, as a tag. Null is the game itself. */
@Composable
fun KindTag(kind: ExtraKind?) = when (kind) {
    null -> Tag("Game", R.brandLight, Icons.Outlined.SportsEsports)
    ExtraKind.UPDATE -> Tag(kind.one, R.accent, Icons.Outlined.Upgrade)
    ExtraKind.DLC -> Tag(kind.one, R.accent, Icons.Outlined.Extension)
    ExtraKind.MOD -> Tag(kind.one, icon = Icons.Outlined.Build)
    ExtraKind.PATCH -> Tag(kind.one, icon = Icons.Outlined.Healing)
    ExtraKind.RECOMP -> Tag(kind.one, R.accent, Icons.Outlined.Bolt)
}

/** The game itself: where it is, and what it's made of if that's several files. */
@Composable
private fun GameRow(g: GameItem, all: GameExtras?, known: List<JobInfo>, jobs: List<JobInfo>) {
    val own = all?.own.orEmpty()
    var managing by remember(g.key) { mutableStateOf(false) }
    if (managing) ManageGame(g, all?.items) { managing = false }
    val there = g.rom?.gameAlone()
    val name = if (g.installed != null && g.path == null) g.title else if (g.path != null) File(g.path).name else there?.fsName ?: g.fileName
    // Of a folder on both sides, its own files tell: updates or DLC left out don't make it another game.
    val differs = if (own.any { it.here } && own.any { it.there }) g.differs || own.any { it.differs || it.here != it.there } else g.copyMayDiffer
    val job = listOfNotNull(App.deletes.jobOf(g), App.extras.ownJob(g), remember(g) { Extras.unfinished(g) }?.let { App.extras.jobOf(g.romId, it) }).maxOrNull()?.let { id -> known.firstOrNull { it.id == id } }
    // Just deleted, it's still shown where it was until that's compared.
    val stale = job != null && job.state == "done" && awaitingComparison(job, jobs)
    TransferRow(
        name, sizeText(g.size), g.title, job, jobs, upload = null, download = null,
        // Not an app RomM doesn't have: Android uninstalls those.
        manage = if (g.path != null || g.rom != null) ({ if (!stale) managing = true }) else null,
        title = { Eyebrow(if (g.pkg != null) "Game" else "Game file", icon = Icons.Outlined.SportsEsports) },
        below = {
            if (g.installed != null || there?.sha1 != null || g.check != null) Spacer(Modifier.height(8.dp))
            g.installed?.let { Fact("App", it.pkg); Fact("Version", it.version) }
            // Only where that's another name or size than the one shown.
            if (g.where == Where.BOTH && there != null && (there.fsName != name || differs)) Fact("On RomM as", "${there.fsName} (${sizeText(there.size)})")
            Fact("Check", g.check?.let { checkText(g) })
            Fact("SHA-1", there?.sha1)
            if (own.isNotEmpty()) {
                val both = own.any { it.here } && own.any { it.there }
                FileList(own.take(SHOWN).map { f ->
                    f.path to listOfNotNull(sizeText(f.size), if (!both) null else if (f.differs) "differs" else if (!f.there) "on device" else if (!f.here) "on RomM" else null).joinToString(" · ")
                })
                if (own.size > SHOWN) Muted("And ${own.size - SHOWN} more")
            }
        },
    ) {
        KindTag(null)
        if (name.endsWith(".nup", true)) KindTag(ExtraKind.RECOMP)
        // The file itself: a recomp has a row of its own.
        WhereTag(here = g.path != null || g.installed != null, there = g.where != Where.DEVICE, differs)
    }
}

/** All of a game's files, here and on RomM, each listed once: the game, and its updates, DLC, mods, patches and recomps to download and upload. */
@Composable
fun ExtrasSection(g: GameItem, host: AppActions) {
    val add = rememberAdding(host, g.platformKey, g)
    val library by App.library.collectAsStateWithLifecycle()
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val history by App.jobs.history.collectAsStateWithLifecycle()
    val known = jobs + history
    val games = library.everyGameOf(g.platformKey)
    val paired = library.platform(g.platformKey)?.folder != null
    var found by remember(g.key) { mutableStateOf<GameExtras?>(null) }
    var error by remember(g.key) { mutableStateOf<String?>(null) }
    var choosing by remember(g.key) { mutableStateOf(false) }
    var managing by remember(g.key) { mutableStateOf<String?>(null) }
    var loads by remember { mutableIntStateOf(0) }
    // Looked for again as each transfer ends.
    val ended = known.filter { (it.label == AppJobs.PULL_EXTRA || it.label == AppJobs.PUSH_EXTRA || it.label == AppJobs.ADD || it.label == AppJobs.DELETE || it.label == AppJobs.DELETE_THERE) && !it.active() }.maxOfOrNull { it.endedAt } ?: 0
    LaunchedEffect(g, library.at, loads, ended) {
        withContext(Dispatchers.IO) { runCatching { App.extras.of(g, games) } }.onSuccess { found = it; error = null }.onFailure { error = it.said() }
    }
    fun jobFor(e: ExtraItem): JobInfo? = App.extras.jobOf(g.romId, e)?.let { id -> known.firstOrNull { it.id == id } }
    fun canUpload(e: ExtraItem) = g.romId != null && e.remote == null && e.local != null
    fun canDownload(e: ExtraItem) = paired && e.downloadable

    val warn by App.settings.warnOfMove.collectAsStateWithLifecycle()
    /** What's to be uploaded once it's acknowledged that the game moves. */
    var asking by remember(g.key) { mutableStateOf<List<ExtraItem>?>(null) }
    fun upload(items: List<ExtraItem>) { if (warn && g.rom?.isFolder == false) asking = items else items.forEach { App.extras.upload(g, it) } }
    asking?.let { items ->
        Confirm(
            "RomM will move this game",
            "RomM will move this game into its own folder to hold extras. Saves, notes and match are kept. This warning won't show again unless you turn it on in Settings.",
            "Got it, upload", { App.settings.setWarnOfMove(false); items.forEach { App.extras.upload(g, it) } }, { asking = null },
        )
    }

    val all = found
    managing?.let { k ->
        val e = all?.items?.firstOrNull { it.key == k }
        val other = all?.others?.firstOrNull { "r${it.second.id}" == k }
        when {
            e != null -> ManageDialog(
                g, e.name, e.kind.one, e.local?.file, e.remote, e.differs,
                deleteHere = { App.extras.deleteHere(g, e) },
                notThis = if (e.chosen && (e.remote == null || e.differs)) ({ e.local?.let { App.extras.choose(it, null) }; loads++ }) else null,
                replaces = Extras.replaces(g, e), items = all?.items, replace = { App.extras.replace(g, e, it, all?.items.orEmpty()) },
            ) { managing = null }
            other != null -> ManageDialog(g, other.second.fileName, other.first.replaceFirstChar(Char::uppercase), null, other.second, false) { managing = null }
            // Gone meanwhile.
            else -> LaunchedEffect(k) { managing = null }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        GameRow(g, all, known, jobs)
        // An app's are part of it.
        if (g.pkg != null) return@Column
        val shown = all?.items.orEmpty()
        val up = shown.filter { canUpload(it) && jobFor(it)?.active() != true }
        val down = shown.filter { canDownload(it) && jobFor(it)?.active() != true }
        // A recomp is as big as the game, or bigger: each is asked for by itself.
        val manyUp = up.filter { it.kind != ExtraKind.RECOMP }
        val manyDown = down.filter { it.kind != ExtraKind.RECOMP }
        Panel {
            PanelHead(if (shown.any { it.kind == ExtraKind.RECOMP }) "Updates, DLC, mods and recomps" else "Updates, DLC and mods", Icons.Outlined.Extension) {
                // A Job each, so each shows how far it is and can be cancelled by itself.
                if (paired) IconBtn(Icons.Outlined.Add, "Add a file", add)
                if (manyUp.size in 2..SHOWN) IconBtn(Icons.Outlined.FileUpload, "Upload all ${manyUp.size}", { upload(manyUp) })
                if (manyDown.size in 2..SHOWN) IconBtn(Icons.Outlined.CloudDownload, "Download all ${manyDown.size}", { manyDown.forEach { App.extras.download(g, it, games) } })
            }
            Spacer(Modifier.height(12.dp))
            error?.let { Muted(it, color = MaterialTheme.colorScheme.error) }
            if (all == null) { if (error == null) Loading(); return@Panel }
            // Between all that's listed, but not over the first unless something else is.
            var any = false
            fun later() = any.also { any = true }
            val hint = when {
                all.items.isEmpty() -> "None found."
                g.romId == null -> "Upload the game first."
                !paired -> "To download, pick a folder on the platform's page."
                else -> null
            }
            if (hint != null) { Divide(later()); Muted(hint) }
            if (all.unmatched.isNotEmpty()) {
                Divide(later())
                Btn(if (choosing) "Done choosing" else "Choose from ${all.unmatched.size} unmatched", { choosing = !choosing }, kind = BtnKind.OUTLINED)
                if (choosing) Unmatched(g, all) { loads++ }
            }
            all.items.groupBy { it.kind }.forEach { (kind, of) ->
                of.take(SHOWN).forEach { e ->
                    key(e.key) {
                        Divide(later())
                        TransferRow(
                            e.path, sizeText(e.size), e.name, jobFor(e), jobs,
                            upload = if (canUpload(e)) ({ upload(listOf(e)) }) else null,
                            download = if (canDownload(e)) ({ App.extras.download(g, e, games) }) else null,
                            manage = { managing = e.key }, bare = true,
                        ) {
                            KindTag(kind)
                            WhereTag(here = e.local != null, there = e.remote != null, e.differs)
                            if (e.remote?.missing == true) LostTag()
                        }
                    }
                }
                if (of.size > SHOWN) { Divide(later()); Muted("And ${of.size - SHOWN} more ${kind.label}") }
            }
            // Manuals, cheats and such, which aren't downloaded.
            all.others.take(SHOWN).forEach { (folder, f) ->
                key("o${f.id}") {
                    Divide(later())
                    TransferRow(f.fileName, sizeText(f.size), f.fileName, g.romId?.let { App.extras.jobOf(it, f) }?.let { id -> known.firstOrNull { it.id == id } }, jobs, upload = null, download = null, manage = { managing = "r${f.id}" }, bare = true) {
                        Tag(folder.replaceFirstChar(Char::uppercase), icon = Icons.Outlined.Description)
                        WhereTag(here = false, there = true, differs = false)
                        if (f.missing) LostTag()
                    }
                }
            }
            if (all.others.size > SHOWN) { Divide(later()); Muted("And ${all.others.size - SHOWN} more") }
        }
    }
}

@Composable
private fun Divide(show: Boolean) { if (show) HorizontalDivider(Modifier.padding(vertical = 16.dp), color = R.border) }

/** The files here that no game has been found for, to say which are [g]'s. */
@Composable
private fun Unmatched(g: GameItem, all: GameExtras, onChosen: () -> Unit) {
    Spacer(Modifier.height(12.dp))
    Muted("Pick the files that belong to ${g.title}.")
    all.unmatched.take(SHOWN).forEach { e ->
        key(e.file.path) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(e.file.name, style = MaterialTheme.typography.bodyMedium)
                    Muted(listOfNotNull(e.kind.label, lengthOf(e.file)?.let(::sizeText)).joinToString(" · "))
                }
                Spacer(Modifier.width(12.dp))
                Btn("This game's", { App.extras.choose(e, g); onChosen() }, kind = BtnKind.PRIMARY)
            }
        }
    }
    if (all.unmatched.size > SHOWN) { Spacer(Modifier.height(10.dp)); Muted("And ${all.unmatched.size - SHOWN} more") }
}
