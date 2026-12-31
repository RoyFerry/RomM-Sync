package app.rommsync

import app.rommsync.data.ShotChanges
import app.rommsync.romm.RommException
import app.rommsync.romm.RommScreenshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class ShotChangesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun oneRefusedDoesntStopTheRestButRommOutOfReachDoes() {
        val done = mutableListOf<Int>()
        assertNull(ShotChanges.each(listOf(1, 2)) { done += it })
        assertEquals("2 of 3 done. no", ShotChanges.each(listOf(3, 4, 5)) { if (it == 4) throw ShotChanges.Refused("no") else done += it })
        assertEquals("1 of 3 done. gone", ShotChanges.each(listOf(6, 7, 8)) { if (it == 7) throw IOException("gone") else done += it })
        assertEquals(listOf(1, 2, 3, 5, 6), done)
        assertEquals("just one", "gone", ShotChanges.each(listOf(9)) { throw IOException("gone") })
        assertEquals("1 of 2 done. ${RommException(403, null).message}", ShotChanges.each(listOf(1, 2)) { if (it == 1) throw RommException(403, null) })
    }

    @Test fun anAddedPictureTakesNoOthersPlace() {
        fun there(name: String, size: Long) = RommScreenshot(1, fileName = name, size = size)
        val f = tmp.newFile("image.png").apply { writeText("abc") }
        assertEquals("image.png", ShotChanges.nameFor("image.png", f, listOf(there("other.png", 3))))
        assertNull("it's there", ShotChanges.nameFor("image.png", f, listOf(there("image.png", 3))))
        assertEquals("image (3).png", ShotChanges.nameFor("image.png", f, listOf(there("Image.png", 9), there("image (2).png", 9))))
        assertThrows(ShotChanges.Refused::class.java) { ShotChanges.nameFor("a.svg", tmp.newFile("a.svg"), emptyList()) }
    }
}
