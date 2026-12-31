package app.rommsync

import android.content.ContextWrapper
import android.content.SharedPreferences
import app.rommsync.data.AddressMode
import app.rommsync.data.AppSettings
import app.rommsync.romm.FolderSaves
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What the app remembers, kept in memory here instead of by Android. */
class AppSettingsTest {
    private class Prefs(val kept: HashMap<String, Any?> = HashMap()) : SharedPreferences {
        @Suppress("UNCHECKED_CAST") private fun <T> of(key: String?, or: T): T = if (key in kept) kept[key] as T else or
        override fun getAll() = kept
        override fun getString(key: String?, or: String?) = of(key, or)
        override fun getStringSet(key: String?, or: MutableSet<String>?) = of(key, or)
        override fun getInt(key: String?, or: Int) = of(key, or)
        override fun getLong(key: String?, or: Long) = of(key, or)
        override fun getFloat(key: String?, or: Float) = of(key, or)
        override fun getBoolean(key: String?, or: Boolean) = of(key, or)
        override fun contains(key: String?) = key in kept
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun edit() = object : SharedPreferences.Editor {
            private val changes = ArrayList<() -> Unit>()
            private fun put(key: String?, v: Any?) = apply { changes += { if (v == null) kept.remove(key) else kept[key!!] = v } }
            override fun putString(key: String?, v: String?) = put(key, v)
            override fun putStringSet(key: String?, v: MutableSet<String>?) = put(key, v)
            override fun putInt(key: String?, v: Int) = put(key, v)
            override fun putLong(key: String?, v: Long) = put(key, v)
            override fun putFloat(key: String?, v: Float) = put(key, v)
            override fun putBoolean(key: String?, v: Boolean) = put(key, v)
            override fun remove(key: String?) = put(key, null)
            override fun clear() = apply { changes += { kept.clear() } }
            override fun commit(): Boolean { changes.forEach { it() }; return true }
            override fun apply() { commit() }
        }
    }

    private val prefs = Prefs()
    /** As after a restart: what isn't written down is gone. */
    private fun settings() = AppSettings(object : ContextWrapper(null) { override fun getSharedPreferences(name: String?, mode: Int) = prefs })

    @Test fun oneServerStaysTheSameAtItsOtherAddress() {
        val s = settings()
        s.rommUrl = "https://home.test"
        val server = s.rommServerId
        assertEquals(s.homeUrl, s.rommUrl)
        s.awayUrl = "https://away.test"
        s.useAddress(s.awayUrl!!)
        assertEquals(s.awayUrl, settings().rommUrl)
        assertEquals(server, settings().rommServerId)
        s.homeUrl = "https://new-home.test"
        assertEquals("an address that was edited", server, settings().rommServerId)
    }

    @Test fun anotherServerTakesThePlaceOfBothAddresses() {
        val s = settings()
        s.rommUrl = "https://home.test"; s.awayUrl = "https://away.test"
        val server = s.rommServerId
        s.rommUrl = "https://other.test"
        assertEquals(s.homeUrl, s.rommUrl)
        assertNull(s.awayUrl)
        assertTrue(s.rommServerId != server)
        s.useAddress("https://stranger.test")
        assertEquals("not one of its addresses", s.homeUrl, s.rommUrl)
    }

    @Test fun httpIsOffUntilItsTurnedOn() = assertFalse(settings().allowHttp.value)

    @Test fun whatWasSetIsThereAfterARestart() {
        settings().run {
            addressMode = AddressMode.AWAY; stateSyncOn = false; keepBackups = null
            setSyncEvery(30); setPlayApp("a.b", true); setPlayApp("c.d", false)
            setSaveFolders(listOf("/s", "/s", "/t")); setPlatformFolder(false, "gba", "/gba"); setPlatformFolder(false, "psx", "")
        }
        settings().run {
            assertEquals(AddressMode.AWAY, addressMode)
            assertFalse(stateSyncOn)
            assertNull(keepBackups)
            assertEquals(30, syncEvery.value)
            assertEquals(mapOf("a.b" to true, "c.d" to false), playApps.value)
            assertEquals(listOf(File("/s"), File("/t")), saveFolders())
            assertEquals("off", mapOf("gba" to listOf(File("/gba")), "psx" to emptyList()), platformSaves())
        }
    }

    @Test fun noFolderOfSavesIsMadeUp() {
        settings().run {
            assertFalse(rootsSet())
            assertTrue(saveFolders().isEmpty() && stateFolders().isEmpty() && platformSaves().isEmpty() && appFolders().chosen.isEmpty())
            setRoots(listOf("/ROMs"))
            assertTrue(rootsSet())
            assertEquals(listOf(File("/ROMs")), roots())
        }
    }

    @Test fun peanutsFolderFromAnOlderVersionCountsUntilItsSet() {
        prefs.kept["switchSaves"] = "/old"
        val s = settings()
        assertEquals("/old", s.appFolders().chosen[FolderSaves.PEANUTS_NAME])
        s.setAppFolder(FolderSaves.PEANUTS_NAME, null)
        assertTrue(settings().appFolders().chosen.isEmpty())
    }

    @Test fun aDifferenceIsAcceptedForOneVersionOfAFile() {
        val s = settings()
        s.acceptDifference("/a\n1"); s.acceptDifference("/b\n1"); s.acceptDifference("/a\n2")
        assertEquals(setOf("/a\n2", "/b\n1"), settings().accepted.value)
        s.acceptDifference("/b\n1", on = false)
        assertEquals(setOf("/a\n2"), settings().accepted.value)
    }

    @Test fun aSignInTheKeystoreCantSealIsKeptAllTheSame() {
        // There's no Keystore in a test.
        settings().rommToken = "tok"
        assertEquals("tok", settings().rommToken)
        assertFalse(settings().signInUnread)
        settings().rommToken = null
        assertNull(settings().rommToken)
        assertFalse("tok" in prefs.kept.values)
    }
}
