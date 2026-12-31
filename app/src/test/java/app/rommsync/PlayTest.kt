package app.rommsync

import app.rommsync.data.AppEvent
import app.rommsync.data.Emulators
import app.rommsync.data.LoggedPlay
import app.rommsync.data.OpenPlay
import app.rommsync.data.Play
import app.rommsync.data.PlayLog
import app.rommsync.data.PlayTracker
import app.rommsync.data.Sent
import app.rommsync.data.playedText
import app.rommsync.data.screenshotsOf
import app.rommsync.romm.RommClient
import app.rommsync.romm.RommException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import kotlin.concurrent.thread

class PlayTest {
    @get:Rule val tmp = TemporaryFolder()
    private val emu = "emu"
    private fun tracker(restored: OpenPlay? = null) = PlayTracker({ it == emu }, { if (it == "native") 99 else null }, restored)
    private fun came(at: Int, pkg: String = emu, screen: String = "main") = AppEvent(at * S, pkg, screen, front = true)
    private fun left(at: Int, pkg: String = emu, screen: String = "main") = AppEvent(at * S, pkg, screen)

    @Test fun aGameRunsWhileItsInFrontOrAsleepThere() {
        val t = tracker()
        t.opened(1, 10 * S)
        t.update(listOf(came(5)), 40 * S)
        assertEquals(1, t.running)
        t.update(listOf(left(50), AppEvent(51 * S, null)), 60 * S)
        assertEquals("the display went off", 1, t.running)
        t.update(listOf(came(70)), 80 * S)
        assertEquals(1, t.running)
        t.update(listOf(left(90), came(90, "launcher")), 100 * S)
        assertNull("left for another app", t.running)
        assertEquals("though it may be gone back to", 1, t.current?.romId)
    }

    @Test fun aGameStillRunsAsTheDeviceWakes() {
        val t = tracker()
        t.opened(1, 10 * S)
        t.update(listOf(came(5)), 40 * S)
        t.update(listOf(AppEvent(50 * S, null)), 60 * S)
        // Longer than a play goes on for, and Android hasn't noted yet what's in front.
        t.woke(1000 * S)
        t.update(emptyList(), 998 * S)
        assertNull(t.current)
        assertEquals(1, t.running)
        t.update(listOf(came(1000)), 1010 * S)
        assertEquals(1, t.running)
        // Woken to something else, it isn't.
        t.update(listOf(AppEvent(1020 * S, null)), 1030 * S)
        t.woke(2000 * S)
        t.update(listOf(came(2000, "launcher")), 2005 * S)
        assertNull(t.running)
    }

    @Test fun wakingTwiceKeepsTheGameAndLeavingItForAMomentDoesnt() {
        fun asleepIn() = tracker().also { t ->
            t.opened(1, 10 * S)
            t.update(listOf(came(5)), 40 * S)
            t.update(listOf(AppEvent(50 * S, null)), 60 * S)
            t.woke(1000 * S)
            t.update(emptyList(), 998 * S)
        }
        val twice = asleepIn()
        twice.woke(1005 * S)
        assertEquals(1, twice.running)
        val left = asleepIn()
        // To the launcher, and the display off again, all before it's looked at.
        left.update(listOf(came(1001, "launcher"), AppEvent(1003 * S, null)), 1004 * S)
        assertNull(left.running)
    }

    @Test fun aRomHeldOpenIsPlayedFromWhenItWasOpened() {
        val t = tracker()
        t.opened(1, 10 * S); t.opened(1, 11 * S); t.closed(1)
        assertTrue(t.update(listOf(came(5)), 20 * S).isEmpty())
        assertNull("too soon to be sure", t.current)
        t.update(emptyList(), 40 * S)
        assertEquals(OpenPlay(1, emu, 10 * S, 40 * S, listOf(10 * S to 40 * S)), t.current)
        // Away for a moment, and back: one play, without the time away.
        t.update(listOf(left(100), came(100, "launcher"), left(150, "launcher"), came(150)), 250 * S)
        assertEquals(190 * S, t.current!!.ms)
        assertTrue(t.current!!.covers(102 * S))
        assertFalse(t.current!!.covers(130 * S))
        assertEquals(listOf(Play(1, 10 * S, 260 * S, 200 * S)), t.update(listOf(left(260), came(260, "launcher")), 330 * S))
        assertNull(t.current)
    }

    @Test fun aGameLeftIsOverAsTheDisplayGoesOff() {
        val t = tracker()
        t.opened(1, 10 * S)
        t.update(listOf(came(5)), 100 * S)
        assertTrue(t.update(listOf(left(200), came(200, "launcher")), 210 * S).isEmpty())
        assertEquals(listOf(Play(1, 10 * S, 200 * S, 190 * S)), t.update(listOf(AppEvent(223 * S, null), left(224, "launcher")), 226 * S))
        assertNull(t.running)
        assertNull(t.resting)
    }

    @Test fun aGameSleptInIsToldAndStillRuns() {
        val t = tracker()
        t.opened(1, 10 * S)
        t.update(listOf(came(5)), 40 * S)
        assertTrue("it may be a short break", t.update(listOf(AppEvent(100 * S, null), left(101)), 390 * S).isEmpty())
        assertEquals(listOf(Play(1, 10 * S, 100 * S, 90 * S)), t.update(emptyList(), 402 * S))
        assertNull(t.current)
        assertEquals("its save isn't to be replaced", 1, t.running)
        // Also after this app was started anew, whatever was in front ahead of the game.
        val again = PlayTracker({ it == emu }, { null }, null, t.resting)
        again.begin(listOf(came(1, "launcher"), left(5, "launcher"), came(5), AppEvent(100 * S, null)), 500 * S)
        assertEquals(1, again.running)
        for (u in listOf(t, again)) {
            u.woke(4000 * S)
            u.update(emptyList(), 3998 * S)
            assertEquals(1, u.running)
        }
        t.update(listOf(came(4000)), 4030 * S)
        assertEquals(Triple(1, 4000 * S, 30 * S), t.current!!.run { Triple(romId, start, ms) })
        assertNull(t.resting)
        again.update(listOf(came(4000, "launcher"), AppEvent(4010 * S, null)), 4020 * S)
        assertNull("left for another app", again.running)
    }

    @Test fun anotherGameEndsTheFirst() {
        val t = tracker()
        t.opened(1, 10 * S)
        t.update(listOf(came(5)), 100 * S)
        t.closed(1); t.opened(2, 150 * S)
        assertEquals(listOf(Play(1, 10 * S, 150 * S, 140 * S)), t.update(emptyList(), 200 * S))
        assertEquals(2 to 150 * S, t.current!!.run { romId to start })
        assertEquals(50 * S, t.current!!.ms)
        // It's kept for its screenshots.
        assertTrue(t.ended.single().run { romId == 1 && covers(149 * S) && !covers(155 * S) })
        assertTrue(t.current!!.covers(155 * S))
    }

    @Test fun openingsToldTwiceAreOne() {
        // As Android's shared storage has it: two for each opening, one for its closing.
        val t = tracker()
        fun open(id: Int, at: Long) { t.opened(id, at); t.opened(id, at + 5) }
        open(2, 10 * S)
        t.update(listOf(came(5)), 40 * S)
        t.closed(2)
        t.update(listOf(left(41), came(400)), 400 * S)
        open(1, 410 * S)
        t.update(emptyList(), 450 * S)
        open(2, 480 * S); t.closed(1)
        assertEquals(listOf(Play(1, 410 * S, 480 * S, 70 * S)), t.update(emptyList(), 520 * S))
        assertEquals(2 to 480 * S, t.current!!.run { romId to start })
        // One read whole and closed isn't taken for the one closed before.
        t.closed(2); open(3, 600 * S); t.closed(3)
        t.update(emptyList(), 700 * S)
        assertEquals(3, t.current!!.romId)
    }

    @Test fun gamesOnlyLookedThroughArentPlayed() {
        val t = tracker()
        (1..20).forEach { t.opened(it, 10 * S + it * 100); t.closed(it) }
        t.update(listOf(came(5)), 200 * S)
        assertNull(t.current)
        // One read whole and closed, on its own, is.
        t.opened(7, 210 * S); t.closed(7)
        t.update(emptyList(), 300 * S)
        assertEquals(7, t.current?.romId)
        assertEquals(210 * S, t.current?.start)
        // Looked through again while it's on.
        (1..20).filter { it != 7 }.forEach { t.opened(it, 310 * S + it * 100); t.closed(it) }
        t.update(emptyList(), 400 * S)
        assertEquals(7, t.current?.romId)
    }

    @Test fun onlyAnEmulatorPlaysRoms() {
        val t = tracker()
        t.opened(1, 10 * S)
        t.update(listOf(came(5, "browser")), 100 * S)
        assertNull(t.current)
        // Nor is a ROM opened under another app taken for the emulator's, come to later.
        t.update(listOf(left(100, "browser"), came(110)), 300 * S)
        assertNull(t.current)
    }

    @Test fun anAndroidGameIsPlayedWhileItsInFront() {
        val t = tracker()
        assertEquals(listOf(Play(99, 10 * S, 200 * S, 190 * S)), t.update(listOf(came(10, "native"), left(200, "native")), 1000 * S))
        // A short look isn't kept.
        assertTrue(t.update(listOf(came(1100, "native"), left(1130, "native")), 2000 * S).isEmpty())
    }

    @Test fun goesOnAfterALongBreak() {
        // Held open by an emulator that was away: still its game.
        val t = tracker()
        t.opened(1, 10 * S)
        assertEquals(1, t.update(listOf(came(5), left(100), came(100, "browser"), left(1000, "browser")), 1000 * S).size)
        t.update(listOf(came(1001)), 1100 * S)
        assertEquals(Triple(1, 1001 * S, 99 * S), t.current!!.run { Triple(romId, start, ms) })
        // Not another emulator's.
        val two = PlayTracker({ it == emu || it == "emu2" }, { null })
        two.opened(1, 10 * S)
        two.update(listOf(came(5), left(100), came(100, "emu2")), 1000 * S)
        assertNull(two.current)
    }

    @Test fun aRomAnotherAppOpensIsntThisOnes() {
        val t = PlayTracker({ it == emu || it == "emu2" }, { null })
        t.opened(1, 10 * S)
        t.update(listOf(came(5)), 95 * S)
        t.opened(2, 110 * S)
        // Back within a few minutes: still the first game, though the other was opened later.
        assertEquals(listOf(1, 2), t.update(listOf(left(100), came(100, "emu2"), left(200, "emu2"), came(200)), 300 * S).map { it.romId })
        assertEquals(1 to 200 * S, t.current!!.run { romId to start })
        // Opened anew by a file manager after a long break: not the emulator's either.
        val u = tracker()
        u.opened(1, 10 * S); u.update(listOf(came(5)), 90 * S); u.closed(1)
        u.update(listOf(left(100), came(100, "files")), 900 * S)
        u.opened(1, 910 * S)
        u.update(listOf(left(1000, "files"), came(1001)), 1200 * S)
        assertNull(u.current)
    }

    @Test fun oneHeldAllAlongTakesOverFromThenOn() {
        val t = tracker()
        t.opened(1, 10 * S)
        t.update(listOf(came(5)), 95 * S)
        t.opened(2, 100 * S)
        assertEquals(listOf(Play(1, 10 * S, 100 * S, 90 * S)), t.update(emptyList(), 290 * S))
        t.closed(2)
        assertEquals(listOf(Play(2, 100 * S, 290 * S, 190 * S)), t.update(emptyList(), 305 * S))
        assertEquals(Triple(1, 290 * S, 15 * S), t.current!!.run { Triple(romId, start, ms) })
        // Started again instead, it counts from then.
        t.opened(2, 400 * S); t.update(emptyList(), 480 * S)
        t.opened(1, 500 * S); t.update(emptyList(), 530 * S)
        assertEquals(1 to 500 * S, t.current!!.run { romId to start })
    }

    @Test fun aGameOfManyFilesIsOpenWhileOneIs() {
        val t = tracker()
        t.opened(1, 10 * S, "a.cue"); t.opened(1, 10 * S, "a.bin"); t.closed(1, "a.cue")
        t.update(listOf(came(5)), 100 * S)
        t.update(listOf(left(100), came(100, "browser"), left(1000, "browser")), 1000 * S)
        t.update(listOf(came(1001)), 1100 * S)
        assertEquals(1 to 1001 * S, t.current!!.run { romId to start })
        // One that opens files all the time is told all the same.
        val u = tracker()
        u.update(listOf(came(5)), 9 * S)
        (10..60 step 10).forEach { u.opened(1, it * S, "$it"); u.closed(1, "$it") }
        u.update(emptyList(), 65 * S)
        assertEquals(1 to 10 * S, u.current!!.run { romId to start })
    }

    @Test fun goesOnAfterSleep() {
        // Read whole and closed: only the display having been off in between tells it's still running.
        val t = tracker()
        t.opened(1, 10 * S); t.closed(1)
        assertEquals(1, t.update(listOf(came(5), AppEvent(100 * S, null), left(101)), 1000 * S).size)
        t.update(listOf(came(4000)), 4100 * S)
        assertEquals(Triple(1, 4000 * S, 100 * S), t.current!!.run { Triple(romId, start, ms) })
        t.update(listOf(left(4100), came(4101, "browser"), left(5000, "browser"), came(5001)), 5100 * S)
        assertNull("another app came first", t.current)
    }

    @Test fun screensOfOneAppGiveWayToEachOther() {
        val t = tracker()
        t.opened(1, 10 * S)
        t.update(listOf(came(5), came(50, screen = "game"), left(51)), 100 * S)
        assertEquals(90 * S, t.current!!.ms)
    }

    @Test fun carriesOnAfterTheAppWasClosed() {
        val t = tracker(OpenPlay(1, emu, 10 * S, 60 * S, listOf(10 * S to 60 * S)))
        // Android tells it all again from the start; what was in front since before then hadn't left.
        t.update(listOf(came(10), left(100), came(120)), 200 * S)
        assertEquals(170 * S, t.current!!.ms)
        assertEquals(10 * S, t.current!!.start)
        assertEquals(listOf(Play(1, 10 * S, 200 * S, 170 * S)), t.stop())
    }

    @Test fun carriesOnThoughTheEmulatorCameBeforeTheRom() {
        // In front since 5, with the ROM opened at 10: nothing that happened since tells it's in front.
        val t = tracker(OpenPlay(1, emu, 10 * S, 60 * S, listOf(10 * S to 60 * S)))
        t.begin(listOf(came(5)), 10 * S)
        t.update(emptyList(), 200 * S)
        assertEquals(190 * S, t.current!!.ms)
    }

    @Test fun startedMidwayItCountsFromThen() {
        val t = tracker()
        t.begin(listOf(came(10, "native")), 100 * S)
        t.update(emptyList(), 300 * S)
        assertEquals(200 * S, t.current!!.ms)
    }

    @Test fun theLogKeepsEachServersOwn() {
        var server: String? = "a"
        val file = File(tmp.root, "plays.json")
        val log = PlayLog(file) { server }
        log.add(listOf(Play(1, 0, 100_000, 90_000)), OpenPlay(1, emu, 200_000, 230_000, listOf(200_000L to 230_000L)))
        val shot = tmp.newFile("Screenshot_1.png")
        assertTrue(log.addShots(1, listOf(shot)))
        assertFalse("it's known", log.addShots(1, listOf(shot)))
        assertEquals(1, log.now().shots.size)
        assertEquals(120_000L to 230_000L, log.now().of(1))
        assertNull(log.now().of(2))
        assertEquals(1, log.now().waiting(pictures = false)); assertEquals(2, log.now().waiting(pictures = true))
        assertEquals(listOf(LoggedPlay(Play(1, 0, 100_000, 90_000), Sent.NOT_YET)), PlayLog(file) { server }.now().plays)
        log.setPlaces(mapOf("/a.gba" to 1), emptyMap(), mapOf("native" to 9))
        assertEquals(1, PlayLog(file) { server }.places.files["/a.gba"])
        server = "b"
        assertTrue(log.places.files.isEmpty())
        assertTrue(log.now().plays.isEmpty())
        // Signed out, nothing is noted.
        server = null
        log.add(listOf(Play(2, 0, 100_000, 90_000)), null)
        assertTrue(log.now().plays.isEmpty())
        server = "a"
        assertEquals(1, log.now().plays.size)
        log.forget()
        assertTrue(log.now().plays.isEmpty() && !file.exists())
    }

    @Test fun screenshotsOfAPlayThatsOverDontWait() {
        fun shot(name: String, at: Int, text: String = "x") = tmp.newFile(name).apply { writeText(text); setLastModified(at * S) }
        val early = shot("early.png", 50)
        val late = shot("late.png", 95)
        shot("before.png", 5); shot("after.png", 110); shot("empty.png", 60, ""); shot("notes.txt", 60)
        val play = OpenPlay(1, emu, 10 * S, 100 * S, listOf(10 * S to 100 * S))
        fun of(over: Boolean, now: Int) = screenshotsOf(play, over, listOf(tmp.root, File(tmp.root, "none")), now * S)
        assertEquals("the game may have been changed just before", listOf(early), of(over = false, now = 100))
        assertEquals(listOf(early, late), of(over = true, now = 100))
        assertEquals("it may still be being written", listOf(early), of(over = true, now = 96))
        assertEquals(listOf(early, late), of(over = false, now = 130))
    }

    @Test fun whatRommDoesntTakeWaitsOn() {
        var plays = "404 Not Found" to "{}"
        val socket = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) (try { socket.accept() } catch (_: IOException) { return@thread }).use { s ->
                val input = s.getInputStream()
                fun line(): String { val b = StringBuilder(); while (true) { val c = input.read(); if (c < 0 || c == '\n'.code) return b.toString().trimEnd('\r'); b.append(c.toChar()) } }
                val head = generateSequence { line() }.takeWhile { it.isNotEmpty() }.toList()
                input.readNBytes(head.first { it.startsWith("Content-Length:", true) }.substringAfter(':').trim().toInt())
                val (status, body) = if ("play-sessions" in head[0]) plays else "200 OK" to "{}"
                s.getOutputStream().write("HTTP/1.1 $status\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
            }
        }
        try {
            val log = PlayLog(File(tmp.root, "plays.json")) { "a" }
            log.add((1..3).map { Play(it, 0, 100_000, 90_000) }, null)
            log.addShots(1, listOf(tmp.newFile("Screenshot_1.png").apply { writeText("x") }))
            val client = RommClient("http://127.0.0.1:${socket.localPort}", "t")
            // A RomM that keeps no play time takes the picture all the same.
            assertEquals(404, assertThrows(RommException::class.java) { log.send(client, null, true) }.status)
            assertEquals(Sent.YES, log.now().shots.single().sent)
            assertEquals(3, log.now().waiting(true))
            assertTrue(log.now().error != null)
            // One it says nothing of isn't taken for sent.
            plays = "201 Created" to """{"results": [{"index": 0, "status": "created"}, {"index": 1, "status": "error"}]}"""
            log.send(client, null, true)
            assertEquals(listOf(Sent.YES, Sent.REFUSED, Sent.NOT_YET), log.now().plays.map { it.sent })
            assertNull(log.now().error)
        } finally { socket.close() }
    }

    @Test fun emulatorsAreKnownByName() {
        assertTrue(listOf("com.retroarch.aarch64", "xendroid.compose.fork", "dev.nxnative.android.peanuts", "com.armsx3").all(Emulators::known))
        assertFalse(listOf("com.android.chrome", "app.rommsync", "com.discord").any(Emulators::known))
    }

    @Test fun playTimeReadsWell() = assertEquals(listOf("45 s", "32 min", "3 h", "3 h 20 min"), listOf(45_000L, 32 * 60_000L, 180 * 60_000L, 200 * 60_000L).map(::playedText))

    private companion object { const val S = 1000L }
}
