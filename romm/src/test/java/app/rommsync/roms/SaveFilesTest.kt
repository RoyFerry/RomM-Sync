package app.rommsync.roms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

class SaveFilesTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun file(b: ByteArray) = tmp.newFile().apply { writeBytes(b) }
    private fun bytes(size: Int, fill: ByteBuffer.() -> Unit) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()
    private fun ByteBuffer.text(s: String) = put(s.toByteArray(Charsets.ISO_8859_1))

    /** Whether [whole] is taken for whole, and for broken when cut off anywhere from [from] on. */
    private fun check(whole: ByteArray, from: Int = 0) {
        assertFalse(SaveFiles.isBrokenState(file(whole)))
        for (n in from until whole.size) assertTrue("cut off at $n", SaveFiles.isBrokenState(file(whole.copyOf(n))))
    }

    @Test fun retroArchsCompressedStateSaysHowLongItIs() = check(bytes(20 + 4 + 5 + 4 + 3) {
        // 150 bytes in chunks of 100, packed to 5 and 3.
        text("#RZIPv").put(1).text("#").putInt(100).putLong(150)
        putInt(5).text("abcde").putInt(3).text("xyz")
    }, from = 6)

    @Test fun retroArchsStateSaysHowLongItsBlocksAre() {
        val whole = bytes(8 + 8 + 16 + 8) {
            text("RASTATE").put(1).text("MEM ").putInt(13).text("thirteenbytes").put(ByteArray(3)).text("END ").putInt(0)
        }
        check(whole, from = 7)
        // Its room taken, but nothing written there.
        assertTrue(SaveFiles.isBrokenState(file(whole.copyOf(8) + ByteArray(1_000_000))))
    }

    @Test fun aCompressedStateNeverFinishedHasNoSize() {
        fun state(size: Long, packed: Int) = file(bytes(20 + 4 + 5) { text("#RZIPv").put(1).text("#").putInt(100).putLong(size).putInt(packed).text("abcde") })
        assertFalse(SaveFiles.isBrokenState(state(80, 5)))
        for ((size, packed) in listOf(0L to 5, -1L to 5, 80L to 0)) assertTrue("$size, $packed", SaveFiles.isBrokenState(state(size, packed)))
    }

    @Test fun oneWithoutAHeaderGoesByItsContentAndUsualSize() {
        assertTrue(SaveFiles.isBrokenState(file(ByteArray(0))))
        assertTrue(SaveFiles.isBrokenState(file(ByteArray(100_000))))
        assertFalse("a state may well start with zeros", SaveFiles.isBrokenState(file(ByteArray(100_000).also { it[99_999] = 1 })))
        val f = file("0123456789".toByteArray())
        assertEquals(listOf(false, false, true), listOf(0L, 20L, 22L).map { SaveFiles.isBrokenState(f, it) })
        assertFalse("one that isn't there", SaveFiles.isBrokenState(File(tmp.root, "none")))
    }
}
