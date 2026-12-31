package app.rommsync.roms

import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32

class HashesTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun crcAndSha1InOnePass() {
        val f = tmp.newFile("a.bin").apply { writeText("The quick brown fox jumps over the lazy dog") }
        val h = Hashes.of(f)
        assertEquals(43L, h.size)
        assertEquals(0x414FA339L, h.crc)
        assertEquals("2fd4e1c67a2d28fced849ee1bb76e7391b93eb12", h.sha1)
    }

    private fun crc(b: ByteArray) = CRC32().apply { update(b) }.value

    @Test fun zipEntriesWithoutUnpacking() {
        val a = ByteArray(5000) { it.toByte() }
        val z = File(tmp.root, "Game (USA).zip")
        ZipArchiveOutputStream(z).use { out ->
            out.putArchiveEntry(ZipArchiveEntry("Game (USA).sfc")); out.write(a); out.closeArchiveEntry()
            out.putArchiveEntry(ZipArchiveEntry("docs/")); out.closeArchiveEntry()
        }
        assertEquals(listOf(ArchiveEntry("Game (USA).sfc", 5000, crc(a))), ArchiveIndex.entries(z))
    }

    @Test fun sevenZipEntries() {
        val a = "track one".toByteArray(); val b = "track two!".toByteArray()
        val z = File(tmp.root, "Disc.7z")
        SevenZOutputFile(z).use { out ->
            for ((n, d) in listOf("Disc (Track 1).bin" to a, "Disc (Track 2).bin" to b)) {
                out.putArchiveEntry(out.createArchiveEntry(File(n), n)); out.write(d); out.closeArchiveEntry()
            }
        }
        assertEquals(
            listOf(ArchiveEntry("Disc (Track 1).bin", a.size.toLong(), crc(a)), ArchiveEntry("Disc (Track 2).bin", b.size.toLong(), crc(b))),
            ArchiveIndex.entries(z),
        )
    }
}
