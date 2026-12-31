package app.rommsync

import app.rommsync.data.Leftovers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LeftoversTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun whatThisRunPutsThereStays() {
        val patches = File(tmp.root, "patches").apply { mkdirs() }
        File(patches, "old.ips").writeText("old")
        val leftovers = Leftovers(File(tmp.root, "leftovers"))
        leftovers.setAside(listOf(patches, File(tmp.root, "none")))
        assertFalse(patches.exists())
        patches.mkdirs(); File(patches, "new.ips").writeText("new")
        leftovers.delete()
        assertEquals(listOf("patches"), tmp.root.list()!!.toList())
        assertEquals(listOf("new.ips"), patches.list()!!.toList())
    }

    @Test fun thoseOfARunCutShortGoToo() {
        val patches = File(tmp.root, "patches")
        val leftovers = Leftovers(File(tmp.root, "leftovers"))
        repeat(2) { patches.mkdirs(); File(patches, "a").writeText("a"); leftovers.setAside(listOf(patches)) }
        assertEquals(2, File(tmp.root, "leftovers").list()!!.size)
        leftovers.delete()
        assertEquals(0, tmp.root.list()!!.size)
    }
}
