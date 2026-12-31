package app.rommsync.roms

import org.tukaani.xz.LZMA2InputStream
import org.tukaani.xz.LZMAInputStream
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

/**
 * Where each file's data sits inside a .7z archive: the packed streams ("folders"), how they're
 * compressed, and which files each one holds. Listing an archive this way takes little memory, where
 * commons-compress needs its whole dictionary. Format reference: DOC/7zFormat.txt in the LZMA SDK.
 */
internal class SevenZipLayout(
    val folders: List<Folder>,
    val files: List<FileEntry>,
    /** Names of the empty (0-byte) files, which have no data in any folder. */
    val emptyFiles: List<String?> = emptyList(),
) {

    class Coder(val methodId: ByteArray, val numIn: Int, val numOut: Int, val props: ByteArray)

    class Folder(
        val coders: List<Coder>,
        private val bindPairs: List<Pair<Int, Int>>,
        val packedStreams: IntArray,
        val unpackSizes: LongArray,
    ) {
        /** Absolute offset of each packed stream, and its size. Filled in once pack info is known. */
        var packOffsets = LongArray(0)
        var packSizes = LongArray(0)
        var crc: Long? = null
        var numSubstreams = 1
        val files = mutableListOf<FileEntry>()

        val unpackSize: Long
            get() {
                val bound = bindPairs.map { it.second }.toSet()
                val main = unpackSizes.indices.firstOrNull { it !in bound } ?: throw IOException("Corrupt 7z header")
                return unpackSizes[main]
            }
    }

    /** A file with data. Directories and empty files aren't listed (see [emptyFiles]). */
    class FileEntry(val name: String?, val size: Long, val crc: Long?, val folder: Int)

    private class StreamsInfo(
        val folders: List<Folder>,
        val substreamSizes: List<Long>,
        val substreamCrcs: List<Long?>,
    )

    companion object {
        private val SIGNATURE = byteArrayOf('7'.code.toByte(), 'z'.code.toByte(), 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C)
        private const val SIGNATURE_HEADER_SIZE = 32L
        private val LZMA2_ID = byteArrayOf(0x21)
        private val LZMA_ID = byteArrayOf(3, 1, 1)
        private val COPY_ID = byteArrayOf(0)

        private const val K_END = 0x00
        private const val K_HEADER = 0x01
        private const val K_ARCHIVE_PROPERTIES = 0x02
        private const val K_ADDITIONAL_STREAMS_INFO = 0x03
        private const val K_MAIN_STREAMS_INFO = 0x04
        private const val K_FILES_INFO = 0x05
        private const val K_PACK_INFO = 0x06
        private const val K_UNPACK_INFO = 0x07
        private const val K_SUBSTREAMS_INFO = 0x08
        private const val K_SIZE = 0x09
        private const val K_CRC = 0x0A
        private const val K_FOLDER = 0x0B
        private const val K_CODERS_UNPACK_SIZE = 0x0C
        private const val K_NUM_UNPACK_STREAM = 0x0D
        private const val K_EMPTY_STREAM = 0x0E
        private const val K_EMPTY_FILE = 0x0F
        private const val K_NAME = 0x11
        private const val K_ENCODED_HEADER = 0x17

        private const val MAX_HEADER = 16L shl 20
        private const val MIN_DICT = 4096

        fun read(archive: File): SevenZipLayout = RandomAccessFile(archive, "r").use { raf -> readFrom(raf) }

        private fun readFrom(raf: RandomAccessFile): SevenZipLayout {
            val start = ByteArray(SIGNATURE_HEADER_SIZE.toInt())
            raf.readFully(start)
            if (!start.copyOfRange(0, 6).contentEquals(SIGNATURE)) throw IOException("Not a 7z archive")
            val sh = ByteBuffer.wrap(start).order(ByteOrder.LITTLE_ENDIAN)
            if (crc(start, 12, 20) != sh.getInt(8).toLong() and 0xFFFFFFFFL) throw IOException("Corrupt 7z header")
            val nextOffset = sh.getLong(12)
            val nextSize = sh.getLong(20)
            val nextCrc = sh.getInt(28).toLong() and 0xFFFFFFFFL
            val length = raf.length()
            // Compared this way round so a huge offset can't overflow past the check.
            if (nextSize !in 1..MAX_HEADER || nextOffset < 0 || nextOffset > length - SIGNATURE_HEADER_SIZE - nextSize) {
                throw IOException("Corrupt 7z header")
            }
            var header = ByteArray(nextSize.toInt())
            raf.seek(SIGNATURE_HEADER_SIZE + nextOffset)
            raf.readFully(header)
            if (crc(header, 0, header.size) != nextCrc) throw IOException("Corrupt 7z header")

            // An encoded header decodes to the real header (which in theory could be encoded again).
            repeat(4) {
                val r = Reader(header)
                when (r.u8()) {
                    K_HEADER -> return parseHeader(r, length)
                    K_ENCODED_HEADER -> header = decodeHeader(raf, readStreamsInfo(r, length))
                    else -> throw IOException("Corrupt 7z header")
                }
            }
            throw IOException("Unsupported 7z header")
        }

        private fun crc(b: ByteArray, off: Int, len: Int) = CRC32().apply { update(b, off, len) }.value

        /**
         * Headers are small and usually LZMA-compressed. Decode them in Java so this works without the
         * native library. Everything here comes from the archive, so sizes are checked before anything
         * is allocated: a crafted header mustn't be able to ask for gigabytes of memory.
         */
        private fun decodeHeader(raf: RandomAccessFile, info: StreamsInfo): ByteArray {
            val folder = info.folders.singleOrNull() ?: throw IOException("Unsupported 7z header")
            val coder = folder.coders.singleOrNull() ?: throw IOException("Unsupported 7z header")
            val size = folder.unpackSize
            if (size !in 1..MAX_HEADER) throw IOException("Corrupt 7z header")
            val packSize = folder.packSizes.singleOrNull() ?: throw IOException("Unsupported 7z header")
            if (packSize !in 1..MAX_HEADER) throw IOException("Corrupt 7z header")
            val packed = ByteArray(packSize.toInt())
            raf.seek(folder.packOffsets.single())
            raf.readFully(packed)
            val input: InputStream = ByteArrayInputStream(packed)
            // The dictionary never needs to be bigger than what's decoded, so cap it at that.
            fun dict(declared: Long) = minOf(declared, size).coerceAtLeast(MIN_DICT.toLong()).toInt()
            val decoded: InputStream = when {
                coder.methodId.contentEquals(LZMA_ID) && coder.props.size >= 5 -> {
                    val declared = ByteBuffer.wrap(coder.props, 1, 4).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL
                    LZMAInputStream(input, size, coder.props[0], dict(declared))
                }
                coder.methodId.contentEquals(LZMA2_ID) && coder.props.isNotEmpty() ->
                    LZMA2InputStream(input, dict(lzma2DictSize(coder.props[0].toInt() and 0xff)))
                coder.methodId.contentEquals(COPY_ID) -> input
                else -> throw IOException("Unsupported 7z header")
            }
            val out = ByteArray(size.toInt())
            var n = 0
            while (n < out.size) {
                val r = decoded.read(out, n, out.size - n)
                if (r < 0) throw IOException("Corrupt 7z header")
                n += r
            }
            folder.crc?.let { if (crc(out, 0, out.size) != it) throw IOException("Corrupt 7z header") }
            return out
        }

        /** The dictionary size an LZMA2 property byte stands for (as a Long: the largest don't fit an Int). */
        private fun lzma2DictSize(p: Int): Long = when {
            p > 40 -> throw IOException("Unsupported 7z header")
            p == 40 -> 0xFFFFFFFFL
            else -> (2L or (p and 1).toLong()) shl (p / 2 + 11)
        }

        private fun parseHeader(r: Reader, fileLength: Long): SevenZipLayout {
            var id = r.u8()
            if (id == K_ARCHIVE_PROPERTIES) {
                while (r.u8() != K_END) r.skip(r.number())
                id = r.u8()
            }
            if (id == K_ADDITIONAL_STREAMS_INFO) {
                readStreamsInfo(r, fileLength)
                id = r.u8()
            }
            var streams = StreamsInfo(emptyList(), emptyList(), emptyList())
            if (id == K_MAIN_STREAMS_INFO) {
                streams = readStreamsInfo(r, fileLength)
                id = r.u8()
            }
            var layout = SevenZipLayout(streams.folders, emptyList())
            if (id == K_FILES_INFO) {
                layout = readFilesInfo(r, streams)
                id = r.u8()
            } else if (streams.substreamSizes.isNotEmpty()) {
                throw IOException("Corrupt 7z header")
            }
            if (id != K_END) throw IOException("Corrupt 7z header")
            return layout
        }

        /** Reads stream info. Packed streams have to lie inside the [fileLength] bytes of the archive. */
        private fun readStreamsInfo(r: Reader, fileLength: Long): StreamsInfo {
            var packOffsets = LongArray(0)
            var packSizes = LongArray(0)
            var folders = emptyList<Folder>()
            var id = r.u8()

            if (id == K_PACK_INFO) {
                val packPos = r.number()
                val n = r.count()
                packSizes = LongArray(n)
                id = r.u8()
                if (id == K_SIZE) {
                    for (i in 0 until n) packSizes[i] = r.number()
                    id = r.u8()
                }
                if (id == K_CRC) {
                    r.digests(n)
                    id = r.u8()
                }
                if (id != K_END) throw IOException("Corrupt 7z header")
                packOffsets = LongArray(n)
                if (packPos > fileLength) throw IOException("Corrupt 7z header")
                var pos = SIGNATURE_HEADER_SIZE + packPos
                for (i in 0 until n) {
                    // Both are at most the file's length, so this can't overflow.
                    if (packSizes[i] > fileLength - pos) throw IOException("Corrupt 7z header")
                    packOffsets[i] = pos
                    pos += packSizes[i]
                }
                id = r.u8()
            }

            if (id == K_UNPACK_INFO) {
                if (r.u8() != K_FOLDER) throw IOException("Corrupt 7z header")
                val n = r.count()
                if (r.u8() != 0) throw IOException("Unsupported 7z header")
                folders = List(n) { readFolder(r) }
                if (r.u8() != K_CODERS_UNPACK_SIZE) throw IOException("Corrupt 7z header")
                for (f in folders) for (i in f.unpackSizes.indices) f.unpackSizes[i] = r.number()
                id = r.u8()
                if (id == K_CRC) {
                    val crcs = r.digests(n)
                    folders.forEachIndexed { i, f -> f.crc = crcs[i] }
                    id = r.u8()
                }
                if (id != K_END) throw IOException("Corrupt 7z header")
                var packIndex = 0
                for (f in folders) {
                    val count = f.packedStreams.size
                    if (packIndex + count > packSizes.size) throw IOException("Corrupt 7z header")
                    f.packOffsets = packOffsets.copyOfRange(packIndex, packIndex + count)
                    f.packSizes = packSizes.copyOfRange(packIndex, packIndex + count)
                    packIndex += count
                }
                id = r.u8()
            }

            val sizes = mutableListOf<Long>()
            val crcs = mutableListOf<Long?>()
            if (id == K_SUBSTREAMS_INFO) {
                id = r.u8()
                if (id == K_NUM_UNPACK_STREAM) {
                    for (f in folders) f.numSubstreams = r.count()
                    id = r.u8()
                }
                for (f in folders) {
                    if (f.numSubstreams == 0) continue
                    var sum = 0L
                    if (id == K_SIZE) {
                        repeat(f.numSubstreams - 1) {
                            val s = r.number()
                            sizes += s
                            sum += s
                            if (sum > f.unpackSize) throw IOException("Corrupt 7z header")
                        }
                    } else if (f.numSubstreams > 1) {
                        throw IOException("Corrupt 7z header")
                    }
                    val last = f.unpackSize - sum
                    if (last < 0) throw IOException("Corrupt 7z header")
                    sizes += last
                }
                if (id == K_SIZE) id = r.u8()

                val unknown = folders.sumOf { f -> if (f.numSubstreams == 1 && f.crc != null) 0 else f.numSubstreams }
                var digests: Array<Long?> = arrayOfNulls(unknown)
                if (id == K_CRC) {
                    digests = r.digests(unknown)
                    id = r.u8()
                }
                var d = 0
                for (f in folders) {
                    if (f.numSubstreams == 1 && f.crc != null) crcs += f.crc
                    else repeat(f.numSubstreams) { crcs += digests[d++] }
                }
                if (id != K_END) throw IOException("Corrupt 7z header")
                id = r.u8()
            } else {
                for (f in folders) {
                    sizes += f.unpackSize
                    crcs += f.crc
                }
            }
            if (id != K_END) throw IOException("Corrupt 7z header")
            return StreamsInfo(folders, sizes, crcs)
        }

        private fun readFolder(r: Reader): Folder {
            val coders = List(r.count()) {
                val flags = r.u8()
                if (flags and 0x80 != 0) throw IOException("Unsupported 7z header")
                val methodId = r.bytes(flags and 0x0F)
                val complex = flags and 0x10 != 0
                val numIn = if (complex) r.count() else 1
                val numOut = if (complex) r.count() else 1
                val props = if (flags and 0x20 != 0) r.bytes(r.count()) else ByteArray(0)
                Coder(methodId, numIn, numOut, props)
            }
            val totalIn = coders.sumOf { it.numIn }
            val totalOut = coders.sumOf { it.numOut }
            if (totalOut < 1 || totalIn < totalOut - 1) throw IOException("Corrupt 7z header")
            val bindPairs = List(totalOut - 1) { r.index(totalIn) to r.index(totalOut) }
            val numPacked = totalIn - bindPairs.size
            val packed = if (numPacked == 1) {
                val boundIn = bindPairs.map { it.first }.toSet()
                intArrayOf((0 until totalIn).firstOrNull { it !in boundIn } ?: throw IOException("Corrupt 7z header"))
            } else {
                IntArray(numPacked) { r.index(totalIn) }
            }
            return Folder(coders, bindPairs, packed, LongArray(totalOut))
        }

        private fun readFilesInfo(r: Reader, streams: StreamsInfo): SevenZipLayout {
            val numFiles = r.count()
            var emptyStream = BooleanArray(numFiles)
            // Over the files with no stream: set for empty files, clear for directories.
            var emptyFile = BooleanArray(0)
            var names = arrayOfNulls<String>(numFiles)
            while (true) {
                val type = r.u8()
                if (type == K_END) break
                val size = r.number()
                if (size < 0 || size > r.remaining) throw IOException("Corrupt 7z header")
                val end = r.pos + size.toInt()
                when (type) {
                    K_EMPTY_STREAM -> emptyStream = r.bits(numFiles)
                    K_EMPTY_FILE -> emptyFile = r.bits(emptyStream.count { it })
                    K_NAME -> {
                        if (r.u8() != 0) throw IOException("Unsupported 7z header")
                        names = arrayOfNulls(numFiles)
                        val sb = StringBuilder()
                        for (i in 0 until numFiles) {
                            sb.setLength(0)
                            while (true) {
                                if (r.pos + 2 > end) throw IOException("Corrupt 7z header")
                                val c = r.u16()
                                if (c == 0) break
                                sb.append(c.toChar())
                            }
                            names[i] = sb.toString()
                        }
                    }
                }
                r.pos = end
            }

            val withData = (0 until numFiles).filter { !emptyStream[it] }
            if (withData.size != streams.substreamSizes.size) throw IOException("Corrupt 7z header")
            val folders = streams.folders
            val entries = ArrayList<FileEntry>(withData.size)
            var folder = 0
            var inFolder = 0
            withData.forEachIndexed { k, i ->
                while (folder < folders.size && folders[folder].numSubstreams == 0) folder++
                if (folder >= folders.size) throw IOException("Corrupt 7z header")
                val e = FileEntry(names[i], streams.substreamSizes[k], streams.substreamCrcs[k], folder)
                entries += e
                folders[folder].files += e
                if (++inFolder == folders[folder].numSubstreams) {
                    folder++
                    inFolder = 0
                }
            }
            val noStream = (0 until numFiles).filter { emptyStream[it] }
            val empties = noStream.filterIndexed { k, _ -> emptyFile.getOrElse(k) { false } }.map { names[it] }
            return SevenZipLayout(folders, entries, empties)
        }
    }

    private class Reader(private val b: ByteArray) {
        var pos = 0
        val remaining: Int get() = b.size - pos

        fun u8(): Int {
            if (pos >= b.size) throw IOException("Corrupt 7z header")
            return b[pos++].toInt() and 0xff
        }

        fun u16(): Int = u8() or (u8() shl 8)

        fun u32(): Long = (u8().toLong()) or (u8().toLong() shl 8) or (u8().toLong() shl 16) or (u8().toLong() shl 24)

        fun skip(n: Long) {
            if (n < 0 || n > remaining) throw IOException("Corrupt 7z header")
            pos += n.toInt()
        }

        fun bytes(n: Int): ByteArray {
            if (n > remaining) throw IOException("Corrupt 7z header")
            return b.copyOfRange(pos, pos + n).also { pos += n }
        }

        /**
         * 7z's variable-length number: the high bits of the first byte say how many bytes follow.
         * Nothing in a real archive is 2^63 or more, so a value that comes out negative is corrupt.
         */
        fun number(): Long {
            val first = u8()
            var mask = 0x80
            var value = 0L
            for (i in 0 until 8) {
                if (first and mask == 0) {
                    val high = (first and (mask - 1)).toLong()
                    return (value or (high shl (8 * i))).also { if (it < 0) throw IOException("Corrupt 7z header") }
                }
                value = value or (u8().toLong() shl (8 * i))
                mask = mask shr 1
            }
            if (value < 0) throw IOException("Corrupt 7z header")
            return value
        }

        /**
         * A number of things that follow in the header, which each take at least a byte, so it can't
         * be more than what's left. This keeps a corrupt count from sizing a huge array.
         */
        fun count(): Int {
            val n = number()
            if (n > remaining) throw IOException("Corrupt 7z header")
            return n.toInt()
        }

        /** An index into something with [limit] items. */
        fun index(limit: Int): Int {
            val n = number()
            if (n >= limit) throw IOException("Corrupt 7z header")
            return n.toInt()
        }

        fun bits(n: Int): BooleanArray {
            val out = BooleanArray(n)
            var cur = 0
            for (i in 0 until n) {
                if (i % 8 == 0) cur = u8()
                out[i] = cur and (0x80 shr (i % 8)) != 0
            }
            return out
        }

        fun digests(n: Int): Array<Long?> {
            val defined = if (u8() != 0) BooleanArray(n) { true } else bits(n)
            return Array(n) { if (defined[it]) u32() else null }
        }
    }
}
