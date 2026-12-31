package app.rommsync.romm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class WriteSyncedTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun itReplacesTheFileAndLeavesNothingElse() {
        val f = File(tmp.root, "new/state.json")
        writeSynced(f, "one"); writeSynced(f, "zwei ü")
        assertEquals("zwei ü", f.readText())
        assertEquals(listOf("state.json"), f.parentFile!!.list()!!.toList())
    }

    @Test fun oneThatFailsLeavesWhatWasThere() {
        val f = File(tmp.root, "state.json").apply { mkdirs() }
        File(f, "kept").writeText("x")
        assertThrows(IOException::class.java) { writeSynced(f, "new") }
        assertEquals("x", File(f, "kept").readText())
        assertEquals(listOf("state.json"), tmp.root.list()!!.toList())
    }
}
