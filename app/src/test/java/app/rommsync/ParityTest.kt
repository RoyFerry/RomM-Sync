package app.rommsync

import app.rommsync.data.EventLog
import app.rommsync.data.GameItem
import app.rommsync.data.HomeWidget
import app.rommsync.data.HomeWidgets
import app.rommsync.data.Library
import app.rommsync.data.LogLine
import app.rommsync.data.PlatformItem
import app.rommsync.data.ServerLogs
import app.rommsync.data.StatsOrder
import app.rommsync.data.Where
import app.rommsync.data.anniversaries
import app.rommsync.data.by
import app.rommsync.data.eventText
import app.rommsync.data.failed
import app.rommsync.data.platformStats
import app.rommsync.data.regionFlag
import app.rommsync.data.shownLogs
import app.rommsync.data.shownStats
import app.rommsync.data.time
import app.rommsync.romm.EventFilter
import app.rommsync.romm.RommAbout
import app.rommsync.romm.RommEvent
import app.rommsync.romm.RommEvents
import app.rommsync.romm.RommException
import app.rommsync.romm.RommLog
import app.rommsync.romm.RommMetadatum
import app.rommsync.romm.RommRom
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneOffset

/** What the app has as RomM's web UI does: widgets, anniversaries, statistics and logs. */
class ParityTest {
    private fun game(id: Int, title: String, released: LocalDate?, platform: Int = 1, size: Long = 10) = GameItem(
        "r$id", title, "p$platform", "gba", Where.ROMM, id, null, false, size, "$title.gba",
        json.decodeFromString<RommRom>("""{"id": $id, "platform_id": $platform, "platform_slug": "gba", "fs_name": "$title.gba", "fs_size_bytes": $size}""")
            .copy(metadatum = RommMetadatum(firstReleaseDate = released?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli())),
    )
    private fun library(vararg games: GameItem, platforms: List<PlatformItem> = emptyList()) = Library(1, platforms, games.toList())

    @Test fun anniversariesAreOfThisDayInEarlierYears() {
        val l = library(
            game(1, "B", LocalDate.of(2001, 12, 28)), game(2, "A", LocalDate.of(1986, 12, 28)), game(3, "New", LocalDate.of(2026, 12, 28)),
            game(4, "Other day", LocalDate.of(2001, 12, 27)), game(5, "Unknown", null), game(6, "C", LocalDate.of(2001, 12, 28)),
        )
        assertEquals(listOf("A" to 40, "B" to 25, "C" to 25), l.anniversaries(LocalDate.of(2026, 12, 28)).map { it.game.title to it.years })
    }

    @Test fun someDaysAreOdd() {
        val l = library(game(1, "New year", LocalDate.of(1999, 1, 1)), game(2, "Leap", LocalDate.of(2000, 2, 29)), game(3, "Before", LocalDate.of(1999, 2, 28)))
        assertTrue(l.anniversaries(LocalDate.of(2026, 1, 1)).isEmpty())
        assertEquals(listOf("Before", "Leap"), l.anniversaries(LocalDate.of(2027, 2, 28)).map { it.game.title })
        assertEquals(listOf("Before"), l.anniversaries(LocalDate.of(2028, 2, 28)).map { it.game.title })
        assertEquals(listOf("Leap"), l.anniversaries(LocalDate.of(2028, 2, 29)).map { it.game.title })
    }

    @Test fun widgetsKeepTheOrderTheyreGiven() {
        val all = HomeWidget.entries.toList()
        assertEquals(all, HomeWidgets.of(null, emptySet()).order)
        val w = HomeWidgets().shows(HomeWidget.RANDOM, false)
        assertEquals(HomeWidget.SAVES, w.shown(savesFirst = true).first())
        assertTrue(HomeWidget.RANDOM !in w.shown(savesFirst = false))
        // One the user made isn't changed by itself.
        val own = w.moved(HomeWidget.SERVER, -4)
        assertEquals(HomeWidget.SERVER, own.shown(savesFirst = true).first())
        assertEquals(w, w.moved(HomeWidget.SERVER, 1))
        // Kept, with one that's new to it at the end and one that's gone left out.
        assertEquals(listOf(HomeWidget.SERVER, HomeWidget.SAVES) + (all - HomeWidget.SERVER - HomeWidget.SAVES), HomeWidgets.of("SERVER,GONE,SAVES", setOf("GONE")).order)
        assertEquals(emptySet<HomeWidget>(), HomeWidgets.of("SERVER", setOf("GONE")).hidden)
    }

    private val about = RommAbout(
        "5.5.2", 1, 2, 3, 0, 0, 0, 100, emptySet(), false, null, null,
        matchesOf = mapOf(1 to listOf("ss" to 1, "igdb" to 2, "odd" to 1)), regionsOf = mapOf(1 to listOf("USA" to 2)),
    )

    @Test fun platformsHaveTheirShare() {
        fun p(id: Int, name: String, slug: String) = PlatformItem("p$id", id, slug, name, null, 0, 0, 0)
        val l = library(
            game(1, "A", null, size = 10), game(2, "B", null, size = 20), game(3, "C", null, platform = 2, size = 70),
            platforms = listOf(p(1, "Game Boy Advance", "gba"), p(2, "Atari", "atari2600"), p(3, "Empty", "empty")),
        )
        val all = platformStats(l, about, order = listOf("ss"))
        assertEquals(listOf("Game Boy Advance", "Atari"), all.map { it.name })
        assertEquals(listOf("ss", "igdb", "odd"), all[0].matches.map { it.first })
        assertEquals(listOf("igdb", "ss", "odd"), platformStats(l, about)[0].matches.map { it.first })
        assertEquals(50, all[0].percent(1))
        assertEquals(listOf("Atari", "Game Boy Advance"), shownStats(all, "", StatsOrder.NAME).map { it.name })
        assertEquals(listOf(70L, 30L), shownStats(all, "", StatsOrder.SIZE).map { it.bytes })
        assertEquals(listOf(2, 1), shownStats(all, "", StatsOrder.GAMES).map { it.games })
        assertEquals(listOf("Atari"), shownStats(all, " 2600", StatsOrder.NAME).map { it.name })
        assertEquals(listOf("🇺🇸", "🇭🇰", "🌎", "Mars"), listOf("USA", "Hong Kong", "World", "Mars").map(::regionFlag))
    }

    private fun log(n: Int, level: String = "INFO", module: String = "scan") = RommLog(n.toLong(), level, module, "line $n")

    @Test fun onlyNewLinesAreAdded() = runBlocking {
        val romm = (1..300).map { log(it) }.toMutableList()
        val asked = mutableListOf<Int>()
        val logs = ServerLogs({ n -> asked += n; romm.takeLast(n) }, { "a" })
        logs.refresh()
        assertEquals(300, logs.state.value.lines.size)
        romm += log(301)
        logs.refresh()
        assertEquals((1..301).map { "line $it" }, logs.state.value.lines.map { it.message })
        logs.clear()
        logs.refresh()
        assertTrue(logs.state.value.lines.isEmpty())
        // More at once than a small question brings.
        romm += (302..700).map { log(it) }
        logs.refresh()
        assertEquals((302..700).map { "line $it" }, logs.state.value.lines.map { it.message })
        assertEquals(listOf(1000, 200, 200, 200, 1000), asked)
    }

    @Test fun aRefusalIsToldApart() = runBlocking {
        val logs = ServerLogs({ throw RommException(403, "Forbidden") }, { "a" })
        logs.refresh()
        assertTrue(logs.state.value.refused)
    }

    @Test fun logsAreFiltered() {
        val lines = listOf(log(1, "DEBUG"), log(2, "WARNING", "auth"), log(3, "CRITICAL")).mapIndexed { i, l -> LogLine(i.toLong(), l) }
        fun ids(level: String? = null, module: String? = null, search: String = "") = shownLogs(lines, level, module, search).map { it.log.ts.toInt() }
        assertEquals(listOf(1, 2, 3), ids())
        // The level is the least there is.
        assertEquals(listOf(2, 3), ids(level = "WARNING"))
        assertEquals(listOf(2), ids(module = "auth"))
        assertEquals(listOf(2), ids(search = "AUTH"))
        assertEquals(listOf(3), ids(search = "line 3"))
        assertEquals("[1970-01-01T00:00:00.005Z] INFO [m] red ⏎ next", LogLine(0, RommLog(5, "INFO", "m", "\u001B[31mred\u001B[0m\n  next\n")).text)
    }

    private fun event(action: String, data: String = "{}", target: String? = "Zelda", type: String? = "rom") =
        RommEvent(1, action, "library", "2026-12-28T10:00:00Z", "user", targetType = type, targetId = "7", targetName = target, data = json.decodeFromString(data))

    @Test fun eventsReadAsInTheWebUi() {
        assertEquals("Played Zelda" to "32 min", eventText(event("rom.play", """{"duration_ms": 1920000}""")))
        assertEquals("Downloaded 2 games from GBA" to null, eventText(event("rom.bulk_download", """{"count": 2}""", "GBA", "platform")))
        assertEquals("Edited Zelda" to "Changed: name, summary · Old → New", eventText(event("rom.edit", """{"changed": ["name", "summary"], "name": {"from": "Old", "to": "New"}}""")))
        assertEquals("Finished a scan" to "1 new game", eventText(event("scan.finish", """{"status": "completed", "new_roms": 1}""")))
        assertEquals("A scan failed" to "No disk", eventText(event("scan.finish", """{"status": "failed", "error": "No disk"}""")))
        assertEquals("Hid Zelda from Guests", eventText(event("visibility.hide", """{"from": {"name": "Guests", "id": 3}}""")).first)
        assertEquals("Locked fields on 1 game" to "cover", eventText(event("rom.lock", """{"count": 1, "locked": true, "fields": ["url_cover"]}""", type = null)))
        assertEquals("some.new_thing #7" to null, eventText(event("some.new_thing", target = null)))
        assertTrue(event("auth.login_failed").failed())
        assertEquals("Deleted user", event("rom.play").by())
        assertEquals("RomM", event("rom.play").copy(actorKind = "system", actorName = "admin").by())
        assertEquals(event("a").time(), event("a").copy(at = "2026-12-28T11:00:00+01:00").time())
        assertEquals(event("a").time(), event("a").copy(at = "2026-12-28T10:00:00").time())
    }

    @Test fun eventsComeAPageAtATime() = runBlocking {
        val all = (500 downTo 1).map { event("rom.play").copy(id = it.toLong()) }
        val asked = mutableListOf<Triple<Int, Long?, String?>>()
        val log = EventLog({ f, limit, offset, maxId -> asked += Triple(offset, maxId, f.category); RommEvents(all.drop(offset).take(limit), 500, 500) }, { "a" })
        log.load(EventFilter())
        log.more(); log.more(); log.more()
        assertEquals(500, log.state.value.events.size)
        assertEquals(listOf(Triple(0, null, null), Triple(200, 500L, null), Triple(400, 500L, null)), asked)
        assertEquals(emptyMap<Int, String>(), log.state.value.actors)
        log.load(EventFilter(category = "library"))
        assertEquals(200, log.state.value.events.size)
        assertEquals(Triple(0, null, "library"), asked.last())
    }

    private companion object { val json = Json { ignoreUnknownKeys = true } }
}
