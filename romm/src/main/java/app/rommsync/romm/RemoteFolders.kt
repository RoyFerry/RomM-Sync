package app.rommsync.romm

/**
 * A comparison with RomM as both UIs list it: by Library folder, each with the RomM platforms
 * paired with it and its games, split into only on RomM, only here and on both. A RomM platform
 * paired with no folder is a group of its own.
 */
data class RemoteFolder(
    /** The folder, or "!<slug>" for a platform paired with none. */
    val key: String,
    val folder: String?,
    val platforms: List<RemotePlatform>,
    val remoteOnly: List<RemoteGame>,
    val deviceOnly: List<RemoteGame>,
    val both: List<RemoteGame>,
) {
    val different get() = remoteOnly.isNotEmpty() || deviceOnly.isNotEmpty()

    companion object {
        /** [report]'s folders: those paired with a folder first, then by their first platform's name. */
        fun of(report: RemoteReport): List<RemoteFolder> {
            val platforms = LinkedHashMap<String, MutableList<RemotePlatform>>()
            for (p in report.platforms) platforms.getOrPut(p.folder ?: "!${p.slug}") { mutableListOf() } += p
            val games = HashMap<String, MutableList<RemoteGame>>()
            for (g in report.games) {
                val key = if (g.folder in platforms) g.folder
                else platforms.entries.firstOrNull { (k, ps) -> k.startsWith("!") && ps.any { it.id == g.platformId } }?.key
                key?.let { games.getOrPut(it) { mutableListOf() } += g }
            }
            return platforms.map { (key, ps) ->
                val gs = games[key].orEmpty()
                RemoteFolder(
                    key, ps.first().folder, ps,
                    gs.filter { it.here == null }, gs.filter { it.romId == null }, gs.filter { it.here != null && it.romId != null },
                )
            }.sortedWith(compareBy({ it.folder == null }, { it.platforms.first().name.lowercase() }))
        }
    }
}
