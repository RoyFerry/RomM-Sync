package app.rommsync.ui

import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.romm.RommJobs

/** Jobs only this app has. */
object AppJobs {
    const val DELETE = "Deleting from this device"
    const val DELETE_THERE = "Deleting from RomM"
    const val PULL_FIRMWARE = "Pulling firmware from RomM"
    const val PUSH_FIRMWARE = "Pushing firmware to RomM"
    /** A game's updates, DLC, mods and patches. */
    const val PULL_EXTRA = "Pulling an extra from RomM"
    const val PUSH_EXTRA = "Pushing an extra to RomM"
    /** Filing a file the user picked where it belongs here. Its upload is a Job after this one. */
    const val ADD = "Adding a file"
    /** Android games installed here, and their data. */
    const val BACK_UP = "Backing up Android games"
    const val RESTORE = "Restoring an Android game"
    /** How RomM's compressing of a platform's games ended. */
    const val COMPRESS = "Compressing games on RomM"
    /** An update of this app, and installing it, which closes the app. */
    const val GET_UPDATE = "Downloading an update of the app"
    const val UPDATE = "Updating the app"
    /** Clears up after pulls cut short. Never listed. */
    const val TIDY = "Tidying up"
}

fun JobInfo.active() = state == "waiting" || state == "running"

/** Whether it's been told to stop and is about to. */
fun JobInfo.cancelling() = state == "running" && message == Jobs.CANCELLING

/** One kind of activity, as it's put in a title and in "Waiting for [noun]". */
private class Words(val doing: String, val did: String, val todo: String, val noun: String)

private fun words(j: JobInfo): Words {
    val s = j.subject
    return when (j.label) {
        RommJobs.PULL -> (s ?: "from RomM").let { Words("Downloading $it", "Downloaded $it", "download $it", if (s != null) "the download of $s" else "a download from RomM") }
        RommJobs.PUSH -> (s ?: "to RomM").let { Words("Uploading $it", "Uploaded $it", "upload $it", if (s != null) "the upload of $s" else "an upload to RomM") }
        RommJobs.COMPARE -> Words("Comparing with RomM", "Compared with RomM", "compare with RomM", "the comparison with RomM")
        RommJobs.CHECK -> Words("Checking files", "Checked files", "check files", "the file check")
        RommJobs.SYNC_SAVES -> Words("Syncing saves", "Synced saves", "sync saves", "the save sync")
        RommJobs.SYNC_STATES -> Words("Syncing save states", "Synced save states", "sync save states", "the save state sync")
        RommJobs.PREVIEW_SYNC -> Words("Previewing save sync", "Previewed save sync", "preview the save sync", "the save sync preview")
        RommJobs.SETTLE_SAVE, RommJobs.SETTLE_STATE -> {
            val what = (if (j.label == RommJobs.SETTLE_SAVE) "save conflict" else "save state conflict") + s?.let { " for $it" }.orEmpty()
            Words("Settling the $what", "Settled the $what", "settle the $what", "the $what to be settled")
        }
        RommJobs.ADD_PLATFORM -> (s?.let { "the platform $it" } ?: "a platform").let { Words("Adding $it to RomM", "Added $it to RomM", "add $it to RomM", "$it to be added") }
        RommJobs.PATCH -> (s ?: "a game").let { Words("Patching $it", "Patched $it", "patch $it", "the patching of $it") }
        AppJobs.PULL_FIRMWARE, AppJobs.PULL_EXTRA -> (s ?: "firmware").let { Words("Downloading $it", "Downloaded $it", "download $it", "the download of $it") }
        AppJobs.PUSH_FIRMWARE, AppJobs.PUSH_EXTRA -> (s ?: "firmware").let { Words("Uploading $it", "Uploaded $it", "upload $it", "the upload of $it") }
        AppJobs.ADD -> (s ?: "a file").let { Words("Adding $it", "Added $it", "add $it", "$it to be added") }
        AppJobs.BACK_UP -> (s ?: "Android games").let { Words("Backing up $it", "Backed up $it", "back up $it", "the backup of $it") }
        AppJobs.RESTORE -> (s ?: "an Android game").let { Words("Restoring $it", "Restored $it", "restore $it", "$it to be restored") }
        AppJobs.GET_UPDATE -> (s ?: "an update").let { Words("Downloading $it", "Downloaded $it", "download $it", "the download of $it") }
        AppJobs.UPDATE -> (s ?: "the app").let { Words("Installing $it", "Installed $it", "install $it", "$it to be installed") }
        AppJobs.COMPRESS -> (s?.let { "$it games" } ?: "games").let { Words("Compressing $it on RomM", "Compressed $it on RomM", "compress $it on RomM", "the compressing of $it") }
        AppJobs.DELETE -> (s ?: "a game").let { Words("Deleting $it from this device", "Deleted $it from this device", "delete $it from this device", "$it to be deleted") }
        AppJobs.DELETE_THERE -> (s ?: "a file").let { Words("Deleting $it from RomM", "Deleted $it from RomM", "delete $it from RomM", "$it to be deleted from RomM") }
        else -> Words(j.label, j.label, j.label, j.label)
    }
}

/** What [j] is doing, or how it ended: "Downloading Zelda.gba", "Downloaded Zelda.gba", "Couldn't download Zelda.gba". */
fun activityTitle(j: JobInfo): String {
    val w = words(j)
    val auto = if (j.auto) " automatically" else ""
    // One kept by an earlier version, or of a kind not known here: its label is all there is to say.
    if (w.did == j.label) return j.label
    return when (j.state) {
        "waiting", "running" -> w.doing + auto
        "failed" -> "Couldn't ${w.todo}$auto"
        // By the user, or as the connection changed: its message says which.
        "cancelled" -> "Stopped ${w.doing.replaceFirstChar(Char::lowercase)}$auto"
        // "Downloaded 3 games" wouldn't be true: the message says how many were, and why the rest weren't.
        else -> if (PARTLY.containsMatchIn(j.message.orEmpty())) "${if (j.label == AppJobs.BACK_UP) "Backed up" else w.did.substringBefore(' ')} some of ${j.subject ?: "the games"}" else w.did + auto + if (j.warning) ", with problems" else ""
    }
}

/** What ended Job [j] has to say beyond its [activityTitle], or null. */
fun activityOutcome(j: JobInfo): String? {
    var m = j.message ?: return null
    val s = j.subject
    if (s != null && !SEVERAL.matches(s)) {
        // About one game, which the title names: only the reason is left to give.
        for (head in listOf("Nothing pulled. $s: ", "Nothing pushed. $s: ", "Pulled 1 game. ", "Pushed 1 game. ")) m = m.removePrefix(head)
        if (m == "Pulled 1 game" || m == "Pushed 1 game") return null
    }
    return shown(m).replaceFirstChar(Char::uppercase).takeIf { it.isNotBlank() }
}

/** [m] with a Job's own words for what it moved as the app's buttons have them, also in one kept by an earlier version. Not in names: only where a Job says them. */
private fun shown(m: String): String = MOVED.replace(m) { f ->
    f.value.replace("Pulled", "Downloaded").replace("pulled", "downloaded").replace("Pushed", "Uploaded").replace("pushed", "uploaded")
}

private val MOVED = Regex("^Pu(ll|sh)ed \\d+ games?\\b|(^|(?<=\\. ))Not pu(ll|sh)ed: |^Nothing pu(ll|sh)ed\\. |^(Cancelled|The RomM connection changed) after \\d+ pu(ll|sh)ed")

private val PARTLY = Regex("^(Pu(ll|sh)ed \\d+ games?\\. Not pu(ll|sh)ed: |Backed up \\d+ games?,.* Not backed up: )")
private val SEVERAL = Regex("\\d+ games")

/** What waiting Job [j] waits for, among [jobs] in the order they were queued. */
fun waitingFor(j: JobInfo, jobs: List<JobInfo>): String {
    val ahead = Jobs.aheadOf(j, jobs).filter { it.label != AppJobs.TIDY }
    val next = ahead.firstOrNull { it.state == "running" } ?: ahead.firstOrNull() ?: return "Queued"
    return "Waiting for ${words(next).noun}" + if (ahead.size > 1) " and ${ahead.size - 1} more" else ""
}

/** What active Job [j] is up to, under its title; null if there's nothing more to say. */
fun activityNow(j: JobInfo, jobs: List<JobInfo>): String? = when {
    j.state == "waiting" -> waitingFor(j, jobs)
    j.cancelling() -> j.message
    else -> j.step ?: j.message
}
