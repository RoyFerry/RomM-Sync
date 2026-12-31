package app.rommsync

import app.rommsync.jobs.JobInfo
import app.rommsync.jobs.Jobs
import app.rommsync.jobs.Lane
import app.rommsync.romm.RommJobs
import app.rommsync.ui.AppJobs
import app.rommsync.ui.activityNow
import app.rommsync.ui.activityOutcome
import app.rommsync.ui.activityTitle
import app.rommsync.ui.waitingFor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ActivityTest {
    private fun job(label: String, state: String, subject: String? = null, message: String? = null, id: Long = 1, warning: Boolean = false, auto: Boolean = false, step: String? = null) =
        JobInfo(id, label, state, message = message, step = step, warning = warning, subject = subject, auto = auto)

    @Test fun titlesSayHowItWent() {
        fun pull(state: String, warning: Boolean = false) = activityTitle(job(RommJobs.PULL, state, "Zelda.gba", warning = warning))
        assertEquals(listOf("Downloading Zelda.gba", "Downloading Zelda.gba", "Downloaded Zelda.gba", "Couldn't download Zelda.gba", "Stopped downloading Zelda.gba"), listOf("waiting", "running", "done", "failed", "cancelled").map { pull(it) })
        assertEquals("Uploaded 3 games, with problems", activityTitle(job(RommJobs.PUSH, "done", "3 games", warning = true)))
        assertEquals("Uploaded some of 3 games", activityTitle(job(RommJobs.PUSH, "done", "3 games", "Pushed 2 games. Not pushed: Sun.gba: the connection dropped", warning = true)))
        assertEquals("Synced saves automatically", activityTitle(job(RommJobs.SYNC_SAVES, "done", auto = true)))
        assertEquals("Couldn't settle the save conflict for Zelda", activityTitle(job(RommJobs.SETTLE_SAVE, "failed", "Zelda")))
        assertEquals("Added the platform snes to RomM", activityTitle(job(RommJobs.ADD_PLATFORM, "done", "snes")))
        assertEquals("Deleted Zelda from this device", activityTitle(job(AppJobs.DELETE, "done", "Zelda")))
    }

    @Test fun activitiesKeptByEarlierVersionsStillRead() {
        assertEquals("Downloaded from RomM", activityTitle(job(RommJobs.PULL, "done")))
        assertEquals("Couldn't upload to RomM", activityTitle(job(RommJobs.PUSH, "failed")))
        assertEquals("Deleting Zelda from this device", activityTitle(job("Deleting Zelda from this device", "failed")))
    }

    @Test fun outcomesOfOneGameDontRepeatTheTitle() {
        assertNull(activityOutcome(job(RommJobs.PULL, "done", "Zelda.gba", "Pulled 1 game")))
        assertEquals("Not enough space", activityOutcome(job(RommJobs.PULL, "failed", "Zelda.gba", "Nothing pulled. Zelda.gba: not enough space")))
        assertEquals("RomM didn't start a scan", activityOutcome(job(RommJobs.PUSH, "done", "Zelda.gba", "Pushed 1 game. RomM didn't start a scan")))
        val several = "Pulled 1 game. Not pulled: Mario.gba: not enough space"
        assertEquals("Downloaded 1 game. Not downloaded: Mario.gba: not enough space", activityOutcome(job(RommJobs.PULL, "done", "2 games", several)))
    }

    @Test fun outcomesUseTheButtonsWords() {
        fun outcome(m: String) = activityOutcome(job(RommJobs.PUSH, "done", "2 games", m))
        assertEquals("Uploaded 1 game. Not uploaded: Mario.gba: not enough space. RomM is busy", outcome("Pushed 1 game. Not pushed: Mario.gba: not enough space. RomM is busy"))
        assertEquals("Not downloaded: a.bin: gone", outcome("Not pulled: a.bin: gone"))
        assertEquals("Nothing uploaded. Mario.gba: gone", outcome("Nothing pushed. Mario.gba: gone"))
        assertEquals("Cancelled after 2 downloaded", outcome("Cancelled after 2 pulled"))
        assertEquals("The RomM connection changed after 2 uploaded", outcome("The RomM connection changed after 2 pushed"))
        // Not in a game's name.
        assertEquals("Downloaded 1 game. Not downloaded: Pushed pulled.gba: gone", outcome("Pulled 1 game. Not pulled: Pushed pulled.gba: gone"))
    }

    @Test fun waitingNamesTheWorkAhead() {
        val tidy = job(AppJobs.TIDY, "running", id = 1)
        val pull = job(RommJobs.PULL, "waiting", "Zelda.gba", id = 2)
        val push = job(RommJobs.PUSH, "waiting", "Mario.gba", id = 3)
        val check = job(RommJobs.CHECK, "waiting", id = 4)
        val sync = job(RommJobs.SYNC_SAVES, "running", id = 5).copy(lane = Lane.SYNC)
        val states = job(RommJobs.SYNC_STATES, "waiting", id = 6).copy(lane = Lane.SYNC)
        val all = listOf(tidy, pull, push, check, sync, states)
        assertEquals("Queued", waitingFor(pull, all))
        assertEquals("Waiting for the download of Zelda.gba", waitingFor(push, all))
        assertEquals("Waiting for the download of Zelda.gba and 1 more", waitingFor(check, all))
        assertEquals("Waiting for the save sync", waitingFor(states, all))
    }

    @Test fun cancellingShowsOverTheStep() {
        assertEquals(Jobs.CANCELLING, activityNow(job(RommJobs.PULL, "running", message = Jobs.CANCELLING, step = "Downloading"), emptyList()))
    }
}
