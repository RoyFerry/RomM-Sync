package app.rommsync.roms

/** Hashes of plain files, remembered by path, size and modified time so a recheck is instant. */
interface HashCache {
    fun get(path: String, size: Long, modified: Long): RomHashes?
    fun put(path: String, size: Long, modified: Long, hashes: RomHashes)
    /** The CRC-32s of the files in the archive at [path], if they're remembered. */
    fun crcs(path: String, size: Long, modified: Long): Set<Long>? = null
    fun putCrcs(path: String, size: Long, modified: Long, crcs: Set<Long>) {}
    /** The file at [from] is now at [to]. */
    fun rename(from: String, to: String)
}
