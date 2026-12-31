package app.rommsync.romm

import app.rommsync.roms.HashCache
import app.rommsync.roms.RomHashes
import java.util.concurrent.ConcurrentHashMap

/** A [HashCache] for tests. */
class MemoryHashes : HashCache {
    private val kept = ConcurrentHashMap<String, Triple<Long, Long, RomHashes>>()
    override fun get(path: String, size: Long, modified: Long) = kept[path]?.takeIf { it.first == size && it.second == modified }?.third
    override fun put(path: String, size: Long, modified: Long, hashes: RomHashes) { kept[path] = Triple(size, modified, hashes) }
    override fun rename(from: String, to: String) { kept.remove(from)?.let { kept[to] = it } }

    /** The CRC-32s remembered of each archive, with its size and time. */
    val archives = java.util.concurrent.ConcurrentHashMap<String, Triple<Long, Long, Set<Long>>>()
    @Volatile var archivesRead = 0
    override fun crcs(path: String, size: Long, modified: Long) = archives[path]?.takeIf { it.first == size && it.second == modified }?.third
    override fun putCrcs(path: String, size: Long, modified: Long, crcs: Set<Long>) { archives[path] = Triple(size, modified, crcs); archivesRead++ }
}
