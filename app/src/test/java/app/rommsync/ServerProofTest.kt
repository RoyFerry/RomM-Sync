package app.rommsync

import app.rommsync.romm.RommUnreachable
import app.rommsync.romm.ServerUnproven
import app.rommsync.data.ServerProof
import app.rommsync.ui.Pictures
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class ServerProofTest {
    @get:Rule val tmp = TemporaryFolder()

    private val home = "http://192.168.1.20:8080/"
    private val away = "https://romm.example.com/"
    private val covers = (1..40).associate { "roms/1/$it/cover/small.png" to ByteArray(2000) { i -> (i * it).toByte() } }.toMutableMap()
    private var network = "home"
    private var asked = 0
    /** What answers at an address: the user's RomM unless a test says otherwise. */
    private var answer: (String) -> ByteArray? = { covers[it] }
    private var now = 1_000L
    private var up = true
    private fun proof() = ServerProof(File(tmp.root, "proof.json"), { network }, { _, path -> asked++; answer(path) }, { up }, { now })

    @Test fun anotherServerAtTheHomeAddressIsntTrusted() {
        proof().run { confirm(home); learn(home, "s", covers.keys) }
        val p = proof()
        p.check(home, "s")
        val before = asked
        p.check(home, "s")
        assertEquals("proven once on a network", before, asked)
        network = "cafe"
        for (stranger in listOf<(String) -> ByteArray?>({ null }, { ByteArray(2000) }, { covers.values.first() })) {
            answer = stranger
            assertThrows(ServerUnproven::class.java) { p.check(home, "s") }
        }
        assertEquals(setOf(home), p.doubted.value)
        // Home again, by whatever network.
        answer = { covers[it] }
        p.check(home, "s")
        assertTrue(p.doubted.value.isEmpty())
    }

    @Test fun withNothingToGoByTheUserIsAsked() {
        val p = proof()
        assertThrows(ServerUnproven::class.java) { p.check(home, "s") }
        p.confirm(home)
        p.check(home, "s")
        network = "cafe"
        assertThrows(ServerUnproven::class.java) { p.check(home, "s") }
    }

    @Test fun whatIsKnownIsOfOneServerAndGoneOnSigningOut() {
        val p = proof()
        p.learn(away, "s", covers.keys)
        assertThrows(ServerUnproven::class.java) { p.check(home, "other") }
        p.check(home, "s")
        p.clear()
        assertThrows(ServerUnproven::class.java) { p.check(home, "s") }
        assertThrows(ServerUnproven::class.java) { proof().check(home, "s") }
    }

    @Test fun aStrangerIsNeverLearntFrom() {
        val p = proof()
        assertThrows(ServerUnproven::class.java) { p.learn(home, "s", covers.keys) }
        // Moving to another network part way.
        p.confirm(home)
        answer = { network = "cafe"; covers[it] }
        p.learn(home, "s", covers.keys)
        network = "third"
        assertThrows(ServerUnproven::class.java) { p.check(home, "s") }
    }

    @Test fun aNetworkThatChangesDuringACheckIsCheckedAgain() {
        val p = proof()
        p.learn(away, "s", covers.keys)
        var n = 0
        // Proven at home, but by then on another network, where a stranger answers.
        answer = { if (++n == 3) covers[it].also { network = "cafe" } else if (n < 3) covers[it] else null }
        assertThrows(ServerUnproven::class.java) { p.check(home, "s") }
        assertTrue(p.knows("s"))
        assertFalse(p.knows("other"))
    }

    @Test fun someChangedCoversAreLetPassAndSmallOrSameOnesArentUsed() {
        val p = proof()
        p.learn(away, "s", covers.keys)
        var n = 0
        answer = { if (n++ < 5) null else covers[it] }
        p.check(home, "s")
        val q = ServerProof(File(tmp.root, "q.json"), { network }, { _, path -> if (path.hashCode() % 2 == 0) ByteArray(10) { path[it % 5].code.toByte() } else ByteArray(5000) })
        q.learn(away, "s", covers.keys)
        assertThrows(ServerUnproven::class.java) { q.check(home, "s") }
    }

    @Test fun beingOutOfReachIsntDoubt() {
        val p = proof()
        p.learn(away, "s", covers.keys)
        answer = { throw IOException("no route") }
        assertThrows(RommUnreachable::class.java) { p.check(home, "s") }
        assertTrue(p.doubted.value.isEmpty())
        // Nor with nothing to go by.
        up = false
        assertThrows(RommUnreachable::class.java) { p.check(home, "other") }
        assertTrue(p.doubted.value.isEmpty())
        // Https has its certificate.
        proof().check(away, "s")
    }

    @Test fun coversComeOnlyFromTheSourcesThemselves() {
        for (u in listOf("https://images.igdb.com/igdb/image/upload/t_cover_big/a.jpg", "https://cdn2.steamgriddb.com/grid/a.png", "https://thumbnails.libretro.com/a.png")) assertTrue(u, Pictures.fromSource(u))
        for (u in listOf("http://images.igdb.com/a.jpg", "https://evil.example/igdb.com/a.png", "https://notigdb.com/a.png", "https://igdb.com.evil.example/a", "https://igdb.com@evil.example/a", "https://192.168.1.1/a.png", "https://images.igdb.com:8443/a", "", "x y")) assertFalse(u, Pictures.fromSource(u))
    }
}
