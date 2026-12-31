package app.rommsync.data

import app.rommsync.roms.HashCache
import app.rommsync.roms.RomHashes
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The hashes of ROM files compared with RomM, by path, size and modified time, kept in a JSON
 * file so the next comparison doesn't read big files again. Written a few seconds after a change.
 * What archives hold is kept in a file beside it.
 */
class FileHashCache(private val file: File) : HashCache {
    @Serializable private data class Entry(val size: Long, val modified: Long, val crc: Long, val sha1: String)

    @Serializable private data class Archive(val size: Long, val modified: Long, val crcs: Set<Long>)

    private val json = Json { ignoreUnknownKeys = true }
    /** Read when it's first asked for, by a comparison: for a big library it's too much to do while the app opens. */
    private val map by lazy { read(file, Entry.serializer()) }
    private val archiveFile = File(file.parentFile, file.nameWithoutExtension + "-archives.json")
    private val archives by lazy { read(archiveFile, Archive.serializer()) }
    private val dirty = AtomicBoolean(false)
    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "hash-cache").apply { isDaemon = true } }

    override fun get(path: String, size: Long, modified: Long): RomHashes? =
        map[path]?.takeIf { it.size == size && it.modified == modified }?.let { RomHashes(it.size, it.crc, it.sha1) }

    override fun put(path: String, size: Long, modified: Long, hashes: RomHashes) {
        map[path] = Entry(size, modified, hashes.crc, hashes.sha1)
        changed()
    }

    override fun rename(from: String, to: String) {
        map.remove(from)?.let { map[to] = it; changed() }
        archives.remove(from)?.let { archives[to] = it; changed() }
    }

    override fun crcs(path: String, size: Long, modified: Long): Set<Long>? =
        archives[path]?.takeIf { it.size == size && it.modified == modified }?.crcs

    override fun putCrcs(path: String, size: Long, modified: Long, crcs: Set<Long>) {
        archives[path] = Archive(size, modified, crcs)
        changed()
    }

    private fun changed() {
        if (dirty.compareAndSet(false, true)) writer.schedule({ save() }, 3, TimeUnit.SECONDS)
    }

    private fun save() {
        dirty.set(false)
        write(file, map, Entry.serializer())
        write(archiveFile, archives, Archive.serializer())
    }

    private fun <T : Any> read(from: File, of: KSerializer<T>): ConcurrentHashMap<String, T> =
        ConcurrentHashMap(runCatching { json.decodeFromString(MapSerializer(String.serializer(), of), from.readText()) }.getOrDefault(emptyMap()))

    private fun <T : Any> write(to: File, map: ConcurrentHashMap<String, T>, of: KSerializer<T>) {
        // Files gone since are forgotten, but not those on an SD card that's out: hashing them again takes long.
        map.keys.filter { val f = File(it); !f.exists() && f.parentFile?.isDirectory == true }.forEach { map.remove(it) }
        runCatching {
            to.parentFile?.mkdirs()
            val tmp = File(to.parentFile, to.name + ".tmp")
            tmp.writeText(json.encodeToString(MapSerializer(String.serializer(), of), HashMap(map)))
            if (!tmp.renameTo(to)) tmp.delete()
        }
    }
}
