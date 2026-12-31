package app.rommsync.ui

import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.FileOpen
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.said
import app.rommsync.romm.RommException
import app.rommsync.PickedFiles
import app.rommsync.data.App
import app.rommsync.data.FirmwareItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID

/** Files picked are copied, then uploaded, also when the page is left meanwhile. */
private val picking = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** A platform's firmware (BIOS files and such), on RomM and in its folder here, to download and upload. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun FirmwareScreen(key: String, actions: AppActions, compact: Boolean) {
    LaunchedEffect(Unit) { Backdrop.path = null }
    val library by App.library.collectAsStateWithLifecycle()
    val platform = library.platform(key)
    val id = platform?.id
    if (id == null) {
        EmptyPage(Icons.Outlined.SearchOff, "Not found", "No longer on RomM.")
        return
    }
    val paired = platform.folder
    val jobs by App.jobs.list.collectAsStateWithLifecycle()
    val history by App.jobs.history.collectAsStateWithLifecycle()
    val known = jobs + history
    var items by remember(id, paired) { mutableStateOf<List<FirmwareItem>?>(null) }
    /** Where downloads go. None without a ROM folder either (no SD card, say): RomM's are listed all the same. */
    var into by remember(id, paired) { mutableStateOf<File?>(null) }
    val folder = paired.takeIf { into != null }
    var loads by remember { mutableIntStateOf(0) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    var pickError by remember(id) { mutableStateOf<String?>(null) }
    var reading by remember { mutableStateOf(false) }
    /** The Job uploading the files last picked: they may have no row of their own to show it. */
    var sent by remember(id) { mutableStateOf<Long?>(null) }
    /** Whether RomM refused to list them for want of permission, and when that was last given. */
    var refused by remember(id) { mutableStateOf(false) }
    var approvedAt by remember { mutableLongStateOf(App.firmware.approvedAt) }
    var approving by remember { mutableStateOf(false) }
    /** Files picked, and the names among them the user is asked to replace: no others, whatever turns up on RomM meanwhile. */
    var replacing by remember(id) { mutableStateOf<Pair<List<Pair<Uri, String>>, List<String>>?>(null) }

    // Listed again as each transfer ends.
    val ended = known.filter { it.isFirmware() && !it.active() }.maxOfOrNull { it.endedAt } ?: 0
    LaunchedEffect(id, paired, loads, ended) {
        withContext(Dispatchers.IO) { runCatching { paired?.let { runCatching { App.firmware.folder(it) }.getOrNull() }.let { dir -> dir to App.firmware.list(id, dir) } } }
            .onSuccess { (dir, all) -> into = dir; items = all; error = null; refused = false }
            .onFailure { if ((it as? RommException)?.status == 403) { refused = true; error = null } else error = it.said() }
    }

    fun send(picked: List<Pair<Uri, String>>, replace: Set<String>) {
        reading = true
        pickError = null
        // The platform is this RomM's: not to go to another connected to meanwhile.
        val gen = App.remote.generationNow()
        picking.launch {
            withContext(Dispatchers.IO) {
                val dir = File(App.pickedFirmware, UUID.randomUUID().toString())
                runCatching { picked.map { (uri, name) -> PickedFiles.copy(App.context, uri, name, dir) } }
                    .map { files -> App.firmware.upload(id, files, replace, gen) { dir.deleteRecursively() } }
                    .onFailure { dir.deleteRecursively() }
            }.onSuccess { sent = it }.onFailure { pickError = it.said() }
            reading = false
        }
    }
    fun picked(uris: List<Uri>) {
        pickError = null
        picking.launch {
            withContext(Dispatchers.IO) {
                runCatching {
                    val named = uris.map { it to (PickedFiles.nameOf(App.context, it)?.let(PickedFiles::safeName) ?: throw IOException("A file's name can't be read")) }
                    named.groupBy { it.second }.values.firstOrNull { it.size > 1 }?.let { throw IOException("Two files are named ${it[0].second}. Upload them separately.") }
                    named
                }
            }.onSuccess { named ->
                val there = items.orEmpty().filter { it.remote != null }.map { it.name }.toSet()
                val both = named.map { it.second }.filter { it in there }
                if (both.isNotEmpty()) replacing = named to both else send(named, emptySet())
            }.onFailure { pickError = it.said() }
        }
    }

    val pad = pagePad(compact)
    val scroll = rememberScrollState()
    ToTopOnLeavingUp { scroll.animateScrollTo(0) }
    Column(
        Modifier.fillMaxSize().dpadScroll(scroll).fadeTop(scroll).verticalScroll(scroll).padding(pad, 8.dp, pad, 32.dp).wrapContentWidth(Alignment.Start).widthIn(max = 960.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Muted(
            "BIOS and firmware for ${platform.name}. " +
                when {
                    paired == null -> "To download, pick a folder on the platform's page."
                    into != null -> "Downloads go to ${into?.path}."
                    items != null -> "To download, add a ROM folder in Settings."
                    else -> ""
                },
        )
        val all = items
        // The last upload failing for want of permission shows until one has gone through since.
        val lastUpload = known.filter { it.label == AppJobs.PUSH_FIRMWARE && !it.active() }.maxByOrNull { it.endedAt }
        val refusedUpload = lastUpload?.state == "failed" && lastUpload.endedAt > approvedAt && lastUpload.message.orEmpty().startsWith(RommException(403, null).message!!)
        if (refused || refusedUpload) Panel {
            Muted(
                if (refused) "This device isn't approved for firmware yet."
                else "RomM refused the upload. Approve this device again, and check that your RomM user may change firmware.",
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(12.dp))
            Btn("Approve in RomM", { approving = true }, kind = BtnKind.PRIMARY)
        }
        (error ?: pickError)?.let { Muted(it, color = MaterialTheme.colorScheme.error) }
        if (all == null) {
            if (error != null) Btn("Try again", { error = null; loads++ }, icon = Icons.Outlined.Refresh) else if (!refused) Loading()
        } else {
            val missing = if (folder == null) emptyList() else all.filter { it.file == null && it.remote?.missing == false && jobFor(id, it.name, known)?.active() != true }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Btn(if (reading) "Reading…" else "Upload files", { actions.pickFiles("*/*", ::picked) }, kind = BtnKind.PRIMARY, icon = Icons.Outlined.FileOpen, enabled = !reading)
                // A Job each, so each shows how far it is and can be cancelled by itself.
                if (missing.size > 1) Btn("Download all ${missing.size}", { missing.forEach { App.firmware.download(id, folder!!, listOf(it.remote!!)) } }, icon = Icons.Outlined.CloudDownload)
                if (error != null) Btn("Try again", { loads++ }, kind = BtnKind.OUTLINED, icon = Icons.Outlined.Refresh)
            }
            known.firstOrNull { it.id == sent }?.takeIf { it.active() || it.state == "failed" || it.warning }?.let { UploadPanel(it, jobs) }
            if (all.isEmpty()) Panel { Muted("No firmware yet.") }
            all.forEach { f -> key(f.name) { FirmwareRow(f, id, folder, jobFor(id, f.name, known), jobs) } }
        }
    }

    replacing?.let { (named, both) ->
        Confirm(
            if (both.size == 1) "Replace ${both[0]} on RomM?" else "Replace ${both.size} files on RomM?",
            if (both.size == 1) "This overwrites RomM's copy." else "This overwrites ${both.joinToString(", ")}.",
            "Replace", { send(named, both.toSet()) }, { replacing = null }, danger = true,
        )
    }
    if (approving) ApproveAgain("Firmware needs another approval in RomM.") { ok ->
        approving = false
        if (ok) { approvedAt = System.currentTimeMillis(); App.firmware.approvedAt = approvedAt; loads++ }
    }
}

private fun JobInfo.isFirmware() = label == AppJobs.PULL_FIRMWARE || label == AppJobs.PUSH_FIRMWARE

private fun jobFor(platformId: Int, name: String, known: List<JobInfo>): JobInfo? = App.firmware.jobOf(platformId, name)?.let { id -> known.firstOrNull { it.id == id } }

/** How the upload of the files picked is going, or what went wrong with it. */
@Composable
private fun UploadPanel(job: JobInfo, jobs: List<JobInfo>) = Panel(padding = 16) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(activityTitle(job), style = MaterialTheme.typography.titleMedium)
            (if (job.active()) activityNow(job, jobs) else activityOutcome(job))?.let { Muted(it, color = if (job.state == "failed") MaterialTheme.colorScheme.error else Tone.muted) }
        }
        if (job.active()) Btn("Cancel", { App.jobs.cancel(job.id) }, kind = BtnKind.DANGER, icon = Icons.Outlined.Close, enabled = !job.cancelling())
    }
    if (job.state == "running") { Spacer(Modifier.height(12.dp)); Progress(if (job.total > 0) job.done.toFloat() / job.total else null) }
}

@Composable
private fun FirmwareRow(f: FirmwareItem, platformId: Int, folder: String?, job: JobInfo?, jobs: List<JobInfo>) {
    val remote = f.remote
    val file = f.file
    var replacing by remember { mutableStateOf(false) }
    if (replacing && remote != null && folder != null) Confirm(
        "Replace ${f.name} on this device?", "RomM's copy overwrites this one.",
        "Replace", { App.firmware.download(platformId, folder, listOf(remote), replace = true) }, { replacing = false }, danger = true,
    )
    TransferRow(
        f.name, sizeText(f.size), f.name, job, jobs,
        upload = file?.takeIf { remote == null }?.let { { App.firmware.upload(platformId, listOf(it)) } },
        download = remote?.takeIf { (file == null || f.differs) && !it.missing && folder != null }?.let { { if (file != null) replacing = true else App.firmware.download(platformId, folder!!, listOf(it)) } },
        downloadLabel = if (file != null) "Replace" else "Download",
    ) {
        WhereTag(here = file != null, there = remote != null, f.differs)
        if (remote?.verified == true) Tag("Verified", R.success, Icons.Outlined.Verified)
        if (remote?.missing == true) LostTag()
    }
}
