package app.rommsync.jobs

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JobsTest {
    private fun scope() = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private fun CoroutineScope.stop() {
        val job = coroutineContext[Job]!!
        runBlocking { job.cancelAndJoin() }
    }

    private fun Jobs.await(cond: (List<JobInfo>) -> Boolean) = runBlocking {
        withTimeout(5_000) { while (!cond(list.value)) kotlinx.coroutines.delay(10) }
    }

    @Test fun runsInOrderAndKeepsTheOutcome() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val order = mutableListOf<Int>()
        jobs.run("one") { order += 1; progress(5, 10); "first" }
        jobs.run("two") { order += 2; "second" }
        jobs.await { l -> l.all { it.state == "done" } && l.size == 2 }
        assertEquals(listOf(1, 2), order)
        assertEquals(listOf("first", "second"), jobs.list.value.map { it.message })
    }

    @Test fun failuresAreReported() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        jobs.run("bad") { error("broken DAT") }
        jobs.await { l -> l.any { it.state == "failed" } }
        assertEquals("broken DAT", jobs.list.value.single().message)
    }

    @Test fun anErrorOnlyFailsItsOwnJob() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        jobs.run("big") { throw OutOfMemoryError("Failed to allocate 99 bytes") }
        jobs.run("deep") { throw StackOverflowError() }
        jobs.run("next") { "fine" }
        jobs.await { l -> l.size == 3 && l.last().state == "done" }
        assertEquals(listOf("The app ran out of memory", "Something went wrong (StackOverflowError)", "fine"), jobs.list.value.map { it.message })
        assertEquals(listOf("failed", "failed", "done"), jobs.list.value.map { it.state })
    }

    @Test fun quietJobsVanishWhenDone() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        jobs.run("check", quiet = true) { "fine" }
        jobs.run("import") { "done" }
        jobs.await { l -> l.size == 1 && l[0].state == "done" }
        assertEquals("import", jobs.list.value.single().label)
        assertTrue(!jobs.active())
    }

    @Test fun cancellingRunningAndWaitingJobs() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val started = java.util.concurrent.CountDownLatch(1)
        var skipped = false
        val running = jobs.run("long") {
            started.countDown()
            while (!isCancelled()) Thread.sleep(5)
            throw java.util.concurrent.CancellationException("Cancelled")
        }
        val waiting = jobs.run("next", onSkip = { skipped = true }) { "should not run" }
        started.await()
        assertTrue(jobs.cancel(waiting))
        assertTrue(jobs.cancel(running))
        jobs.await { l -> l.all { it.state == "cancelled" } }
        jobs.await { skipped }
        assertTrue("a waiting Job's clean-up runs instead of it", skipped)
        assertTrue("a finished Job can't be cancelled", !jobs.cancel(running))
    }

    @Test fun waitingJobsSayWhatTheyreQueuedBehindAndStepsClearAtTheEnd() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val started = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        jobs.run("Pushing to RomM") { step("Uploading"); started.countDown(); go.await(); "ok" }
        jobs.run("Browse") { "ok" }
        jobs.run("Check") { "ok" }
        started.await()
        jobs.await { l -> l[0].step == "Uploading" }
        assertEquals(listOf("Queued behind Pushing to RomM", "Queued behind Pushing to RomM and 1 more"), jobs.list.value.drop(1).map { it.step })
        go.countDown()
        jobs.await { l -> l.all { it.state == "done" } }
        assertTrue(jobs.list.value.all { it.step == null })
    }

    @Test fun aJobDoneWithProblemsEndsAsAWarning() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        jobs.run("Pushing") { warn(); "Pushed 1 game. Not pushed: X" }
        jobs.run("Clean") { "fine" }
        jobs.await { l -> l.all { it.state == "done" } && l.size == 2 }
        assertEquals(listOf(true, false), jobs.list.value.map { it.warning })
    }

    @Test fun syncsDontWaitForTheOtherLane() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val go = java.util.concurrent.CountDownLatch(1)
        val long = jobs.run("Download") { go.await(); "ok" }
        val next = jobs.run("Upload") { "ok" }
        val order = java.util.Collections.synchronizedList(mutableListOf<Int>())
        val a = jobs.run("Saves", lane = Lane.SYNC) { order += 1; "ok" }
        val b = jobs.run("States", lane = Lane.SYNC) { order += 2; "ok" }
        jobs.await { jobs.stateOf(a) == "done" && jobs.stateOf(b) == "done" }
        assertEquals("among themselves they go in order", listOf(1, 2), order)
        assertEquals("running", jobs.stateOf(long))
        assertEquals("Queued behind Download", jobs.list.value.first { it.id == next }.step)
        go.countDown()
        jobs.await { l -> l.all { it.state == "done" } }
    }

    @Test fun aJobAloneWaitsForSyncsBeforeItAndHoldsUpThoseAfter() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        val first = java.util.concurrent.CountDownLatch(1)
        val installing = java.util.concurrent.CountDownLatch(1)
        val confirmed = java.util.concurrent.CountDownLatch(1)
        jobs.run("Saves", lane = Lane.SYNC) { first.await(); log += "saves"; null }
        jobs.run("States", lane = Lane.SYNC) { log += "states"; null }
        val update = jobs.run("Update", alone = true) { installing.countDown(); confirmed.await(); log += "update"; null }
        jobs.await { l -> l.first { it.id == update }.step == "Queued behind Saves and 1 more" }
        first.countDown()
        assertTrue(installing.await(5, java.util.concurrent.TimeUnit.SECONDS))
        val late = jobs.run("Saves", lane = Lane.SYNC) { log += "late"; null }
        assertEquals(listOf("Update"), Jobs.aheadOf(jobs.list.value.first { it.id == late }, jobs.list.value).map { it.label })
        Thread.sleep(100)
        assertEquals("waiting", jobs.stateOf(late))
        confirmed.countDown()
        jobs.await { l -> l.all { it.state == "done" } }
        assertEquals(listOf("saves", "states", "update", "late"), log)
    }

    @Test fun aJobAloneCancelledWhileItWaitsHoldsNothingUp() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val go = java.util.concurrent.CountDownLatch(1)
        jobs.run("Saves", lane = Lane.SYNC) { go.await(); null }
        var skipped = false
        val update = jobs.run("Update", alone = true, onSkip = { skipped = true }) { error("should not run") }
        assertTrue(jobs.cancel(update))
        val after = jobs.run("Download") { "ok" }
        jobs.await { jobs.stateOf(after) == "done" }
        assertTrue(skipped)
        assertEquals("the sync is still at it", 1, jobs.list.value.count { it.state == "running" })
        go.countDown()
        val late = jobs.run("Saves", lane = Lane.SYNC) { "ok" }
        jobs.await { jobs.stateOf(late) == "done" }
    }

    @Test fun syncsQueuedAfterAJobAloneDontSlipAheadOfIt() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        val go = java.util.concurrent.CountDownLatch(1)
        jobs.run("Saves", lane = Lane.SYNC) { go.await(); log += "saves"; null }
        jobs.run("Update", alone = true) { log += "update"; null }
        repeat(3) { jobs.run("Saves", lane = Lane.SYNC) { log += "late"; null } }
        Thread.sleep(100)
        go.countDown()
        jobs.await { l -> l.all { it.state == "done" } }
        assertEquals(listOf("saves", "update", "late", "late", "late"), log)
    }

    @Test fun aSyncDoesntWaitForAJobAloneThatIsBehindADownload() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val go = java.util.concurrent.CountDownLatch(1)
        jobs.run("Download") { go.await(); null }
        jobs.run("Update", alone = true) { null }
        val sync = jobs.run("Saves", lane = Lane.SYNC) { "ok" }
        jobs.await { jobs.stateOf(sync) == "done" }
        go.countDown()
        jobs.await { l -> l.all { it.state == "done" } }
    }

    @Test fun aJobCancelledWhileItWaitsForASyncEndsThere() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val go = java.util.concurrent.CountDownLatch(1)
        val syncing = java.util.concurrent.CountDownLatch(1)
        jobs.run("Saves", lane = Lane.SYNC) { syncing.countDown(); go.await(); null }
        syncing.await()
        var stopped = false
        val restore = jobs.run("Restore") { withoutSyncs { stopped = true }; null }
        jobs.await { l -> l.first { it.id == restore }.alone }
        val late = jobs.run("States", lane = Lane.SYNC) { null }
        assertTrue(jobs.cancel(restore))
        jobs.await { jobs.stateOf(restore) == "cancelled" }
        assertEquals(false, stopped)
        assertEquals("waiting", jobs.stateOf(late))
        go.countDown()
        jobs.await { jobs.stateOf(late) == "done" }
        assertEquals(false, jobs.list.value.any { it.alone })
    }

    @Test fun partOfAMainJobCanKeepSyncsOut() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        val inside = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        jobs.run("Restore") { withoutSyncs { withoutSyncs { inside.countDown() }; go.await(); log += "restored" }; null }
        inside.await()
        val sync = jobs.run("Saves", lane = Lane.SYNC) { log += "synced"; null }
        assertEquals("Queued behind Restore", jobs.list.value.first { it.id == sync }.step)
        Thread.sleep(100)
        go.countDown()
        jobs.await { l -> l.all { it.state == "done" } }
        assertEquals(listOf("restored", "synced"), log)
    }

    @Test fun whileIdleWaitsForTheRunningJob() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val log = java.util.Collections.synchronizedList(mutableListOf<String>())
        val started = java.util.concurrent.CountDownLatch(1)
        jobs.run("job") { started.countDown(); Thread.sleep(200); log += "job done"; null }
        started.await()
        runBlocking { jobs.whileIdle { log += "idle work" } }
        assertEquals(listOf("job done", "idle work"), log)
    }

    @Test fun historyKeepsOutcomesAndSurvivesARestart() {
        val file = java.io.File.createTempFile("jobs", ".json").apply { delete() }
        val first = scope()
        val jobs = Jobs(first, keepFinishedMs = 10)
        jobs.keepHistoryIn(file)
        jobs.run("check", quiet = true) { "fine" }
        jobs.run("quiet but broken", quiet = true) { error("unreadable") }
        jobs.run("import") { "3 DATs" }
        runBlocking { withTimeout(5_000) { while (jobs.history.value.size < 2) kotlinx.coroutines.delay(10) } }
        // Finished Jobs leave the live list but stay in the history, newest first, with their times.
        jobs.await { it.isEmpty() }
        val h = jobs.history.value
        assertEquals(listOf("import", "quiet but broken"), h.map { it.label })
        assertTrue(h.all { it.queuedAt > 0 && it.startedAt >= it.queuedAt && it.endedAt >= it.startedAt })
        runBlocking { withTimeout(5_000) { while (!file.exists() || !file.readText().contains("3 DATs")) kotlinx.coroutines.delay(10) } }
        // Stop the old instance before "restarting" on the same file so queued saves can't race the new one.
        first.stop()
        val second = scope()
        val again = Jobs(second)
        again.keepHistoryIn(file)
        runBlocking { withTimeout(5_000) { while (again.history.value.size < 2) kotlinx.coroutines.delay(10) } }
        assertEquals(h, again.history.value)
        again.clearHistory()
        assertTrue(again.history.value.isEmpty())
        runBlocking { withTimeout(5_000) { while (file.readText().trim() != "[]") kotlinx.coroutines.delay(10) } }
        second.stop()
        file.delete()
    }

    @Test fun historyIsCappedAndIdsCarryOnAfterARestart() {
        val file = java.io.File.createTempFile("jobs", ".json").apply { delete() }
        val first = scope()
        val jobs = Jobs(first, keepFinishedMs = 10)
        jobs.keepHistoryIn(file)
        repeat(Jobs.HISTORY + 5) { i -> jobs.run("job $i") { null } }
        runBlocking { withTimeout(5_000) { while (jobs.history.value.firstOrNull()?.label != "job ${Jobs.HISTORY + 4}") kotlinx.coroutines.delay(10) } }
        assertEquals(Jobs.HISTORY, jobs.history.value.size)
        runBlocking { withTimeout(5_000) { while (!file.exists() || !file.readText().contains("job ${Jobs.HISTORY + 4}")) kotlinx.coroutines.delay(10) } }
        first.stop()
        val second = scope()
        val again = Jobs(second, keepFinishedMs = 10)
        again.keepHistoryIn(file)
        runBlocking { withTimeout(5_000) { while (again.history.value.size < Jobs.HISTORY) kotlinx.coroutines.delay(10) } }
        // Read first: the new Job is soon in the history itself.
        val kept = again.history.value.maxOf { it.id }
        val next = again.run("after restart") { null }
        assertTrue("a new Job carries on past the kept ids", next > kept)
        second.stop()
        file.delete()
    }

    @Test fun aCancelledWaitingJobIsInTheHistoryAtOnce() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val gate = java.util.concurrent.CountDownLatch(1)
        jobs.run("long") { gate.await(); null }
        val waiting = jobs.run("next") { null }
        assertTrue(jobs.cancel(waiting))
        assertEquals(listOf("next"), jobs.history.value.map { it.label })
        gate.countDown()
        runBlocking { withTimeout(5_000) { while (jobs.history.value.size < 2) kotlinx.coroutines.delay(10) } }
        assertEquals("newest first", listOf("long", "next"), jobs.history.value.map { it.label })
    }

    @Test fun clearingForgetsJobsThatOnlyJustEndedButNotActiveOnes() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val gate = java.util.concurrent.CountDownLatch(1)
        jobs.run("finished") { null }
        jobs.run("failed") { error("broken") }
        jobs.run("running") { gate.await(); null }
        jobs.run("waiting") { null }
        jobs.cancel(jobs.run("cancelled") { null })
        jobs.await { l -> l.any { it.label == "running" && it.state == "running" } }
        assertEquals(listOf("done", "failed", "running", "waiting", "cancelled"), jobs.list.value.map { it.state })
        jobs.clearHistory()
        assertEquals(listOf("running", "waiting"), jobs.list.value.map { it.label })
        assertTrue(jobs.history.value.isEmpty())
        gate.countDown()
        jobs.await { l -> l.size == 2 && l.all { it.state == "done" } }
        runBlocking { withTimeout(5_000) { while (jobs.history.value.size < 2) kotlinx.coroutines.delay(10) } }
        assertEquals(listOf("waiting", "running"), jobs.history.value.map { it.label })
    }

    @Test fun jobsCutShortWithTheAppAreToldOfNextTime() {
        val file = java.io.File.createTempFile("jobs", ".json").apply { delete() }
        val first = scope()
        val jobs = Jobs(first, keepFinishedMs = 60_000)
        jobs.keepHistoryIn(file)
        val gate = java.util.concurrent.CountDownLatch(1)
        jobs.run("Pulling", subject = "Zelda.gba") { gate.await(); null }
        jobs.run("check", quiet = true) { null }
        jobs.run("Syncing", auto = true) { null }
        runBlocking { withTimeout(5_000) { while (!file.exists() || !file.readText().contains("Syncing")) kotlinx.coroutines.delay(10) } }
        // The app starts again with the file as it was when it was killed.
        val left = java.io.File.createTempFile("jobs", ".json").apply { writeText(file.readText()) }
        val second = scope()
        val again = Jobs(second)
        again.keepHistoryIn(left)
        runBlocking { withTimeout(5_000) { while (again.history.value.size < 2) kotlinx.coroutines.delay(10) } }
        val h = again.history.value.sortedBy { it.id }
        assertEquals(listOf("Pulling", "Syncing"), h.map { it.label })
        assertEquals(listOf("Zelda.gba", null), h.map { it.subject })
        assertTrue(h.all { it.state == "failed" && it.message == Jobs.INTERRUPTED && it.endedAt > 0 && it.startedAt == 0L })
        assertTrue(h[1].auto)
        gate.countDown()
        first.stop()
        second.stop()
        file.delete(); left.delete()
    }

    @Test fun aStoppedJobSaysItsStoppingAndThenWhy() {
        val jobs = Jobs(keepFinishedMs = 60_000)
        val started = java.util.concurrent.CountDownLatch(1)
        val go = java.util.concurrent.CountDownLatch(1)
        val id = jobs.run("Pulling") {
            step("Downloading"); started.countDown(); go.await()
            step("Still downloading")
            throw java.util.concurrent.CancellationException("Cancelled after 2 pulled")
        }
        started.await()
        jobs.cancel(id)
        assertEquals(listOf(Jobs.CANCELLING to null), jobs.list.value.map { it.message to it.step })
        go.countDown()
        jobs.await { l -> l.all { it.state == "cancelled" } }
        assertEquals("Cancelled after 2 pulled", jobs.list.value.single().message)
    }
}
