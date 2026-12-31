package app.rommsync

import app.rommsync.data.ServerInfo
import app.rommsync.data.ServerState
import app.rommsync.romm.RommAbout
import app.rommsync.ui.cronText
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.IOException

class ServerInfoTest {
    private val asked = mutableListOf<Boolean>()
    private var now = 1_000_000L
    private var signIn: String? = "a"
    private var during: () -> Unit = {}
    private fun about(matches: Map<String, Int>?) = RommAbout("5.5.2", 10, 1, 2, 3, 4, 5, 6, emptySet(), false, null, matches)
    private val server = ServerInfo({ all -> asked += all; during(); about(if (all) mapOf("igdb" to 2) else null) }, { signIn }, { now })

    @Test fun askedAgainOnlyAfterAWhileOrForThePage() = runBlocking {
        server.refresh(all = false, 1); server.refresh(all = false, 1)
        assertEquals(listOf(false), asked)
        server.refresh(all = true, 1)
        now += 61_000
        server.refresh(all = false, 1)
        assertEquals(listOf(false, true, false), asked)
        // The widget's shorter question doesn't lose what the page asked for.
        assertEquals(mapOf("igdb" to 2), server.state.value.about?.matches)
    }

    @Test fun whatWasKnownStaysWhenItDoesntAnswer() = runBlocking {
        server.refresh(all = false, 1)
        val at = now
        now += 61_000
        during = { throw IOException("gone") }
        server.refresh(all = false, 1)
        assertEquals(ServerState(about(null), at, "gone"), server.state.value)
        // Asked again at once then.
        during = {}
        server.refresh(all = false, 1)
        assertEquals(ServerState(about(null), now), server.state.value)
    }

    @Test fun anotherAddressIsAskedAtOnceAndTheLatestAnswerKept() = runBlocking {
        server.refresh(all = false, "home")
        server.refresh(all = false, "away")
        assertEquals(2, asked.size)
        // One asked meanwhile, which answers first.
        during = { during = {}; now += 5; runBlocking { server.refresh(all = false, "home") }; now += 5 }
        server.refresh(all = false, "slow")
        assertEquals(now - 5, server.state.value.at)
    }

    @Test fun anotherSignInsAnswerIsDropped() = runBlocking {
        during = { signIn = "b"; server.forget() }
        server.refresh(all = false, 1)
        assertEquals(ServerState(), server.state.value)
        signIn = null
        server.refresh(all = true, 1)
        assertEquals(1, asked.size)
    }

    @Test fun dailyTimesAreReadable() {
        assertEquals("Daily at 03:05 (server time)", cronText("5 3 * * *"))
        assertEquals("Yes (0 3 * * 1)", cronText("0 3 * * 1"))
        assertEquals("Yes (*/5 * * * *)", cronText("*/5 * * * *"))
        assertEquals("Yes (@daily)", cronText("@daily"))
    }
}
