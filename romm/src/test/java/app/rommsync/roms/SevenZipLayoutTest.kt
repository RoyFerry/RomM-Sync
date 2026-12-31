package app.rommsync.roms

import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/** Crafted .7z headers must fail with an IOException, never by running out of memory or with other exceptions. */
class SevenZipLayoutTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun crc(b: ByteArray) = CRC32().apply { update(b) }.value

    /** A .7z whose (encoded) [header] follows [packed] data. */
    private fun archive(packed: ByteArray, header: ByteArray, nextOffset: Long = packed.size.toLong()): File {
        val start = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN)
        start.put(byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C, 0, 4))
        start.putInt(0) // start header CRC, filled in below
        start.putLong(nextOffset).putLong(header.size.toLong()).putInt(crc(header).toInt())
        val bytes = start.array()
        ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(8, CRC32().apply { update(bytes, 12, 20) }.value.toInt())
        val out = ByteArrayOutputStream().apply { write(bytes); write(packed); write(header) }
        return tmp.newFile("x${System.nanoTime()}.7z").apply { writeBytes(out.toByteArray()) }
    }

    /** An encoded header: one packed stream of [packSize] bytes, decoded by a single coder. */
    private fun encodedHeader(method: ByteArray, props: ByteArray, packSize: Int, unpackSize: Int): ByteArray {
        val h = ByteArrayOutputStream()
        h.write(0x17) // encoded header
        h.write(0x06); h.write(0); h.write(1); h.write(0x09); h.write(packSize); h.write(0x00) // pack info
        h.write(0x07); h.write(0x0B); h.write(1); h.write(0) // unpack info: 1 folder, not external
        h.write(1) // 1 coder
        h.write(0x20 or method.size); h.write(method); h.write(props.size); h.write(props)
        h.write(0x0C); h.write(unpackSize); h.write(0x00) // unpack sizes, end of unpack info
        h.write(0x00) // end of streams info
        return h.toByteArray()
    }

    private fun assertRejected(f: File) {
        try {
            SevenZipLayout.read(f)
            fail("Accepted a corrupt header")
        } catch (e: IOException) {
            // expected
        }
    }

    @Test fun hugeLzma2DictionaryInHeaderIsNotAllocated() {
        // Property 37 asks for a 1.5 GB dictionary; property 38+ overflowed an Int before.
        for (prop in 36..40) {
            assertRejected(archive(ByteArray(16) { 1 }, encodedHeader(byteArrayOf(0x21), byteArrayOf(prop.toByte()), 16, 100)))
        }
    }

    @Test fun hugeLzmaDictionaryInHeaderIsNotAllocated() {
        val props = byteArrayOf(0x5D, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        assertRejected(archive(ByteArray(16) { 1 }, encodedHeader(byteArrayOf(3, 1, 1), props, 16, 100)))
    }

    @Test fun packedStreamPastTheEndIsRejected() {
        assertRejected(archive(ByteArray(16), encodedHeader(byteArrayOf(0), ByteArray(0), 120, 100)))
    }

    @Test fun hugeCountIsRejected() {
        // A pack stream count of 2^56: would size a LongArray before anything else is checked.
        val h = byteArrayOf(0x17, 0x06, 0, 0xFF.toByte(), 0, 0, 0, 0, 0, 0, 0, 1, 0x00)
        assertRejected(archive(ByteArray(0), h))
    }

    @Test fun overflowingHeaderOffsetIsRejected() {
        assertRejected(archive(ByteArray(0), byteArrayOf(0x01, 0x00), nextOffset = Long.MAX_VALUE - 10))
    }

    @Test fun listingACraftedArchiveFailsCleanly() {
        val f = archive(ByteArray(16) { 1 }, encodedHeader(byteArrayOf(0x21), byteArrayOf(37), 16, 100))
        try {
            ArchiveIndex.entries(f)
            fail("Listed a corrupt archive")
        } catch (e: IOException) {
            // expected: commons-compress refuses too, within its memory limit
        }
    }
}
