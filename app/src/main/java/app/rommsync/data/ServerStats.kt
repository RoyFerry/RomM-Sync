package app.rommsync.data

import app.rommsync.romm.MetadataSources
import app.rommsync.romm.RommAbout

/** A platform in RomM's statistics. [matches] and [regions] have how many of its games each metadata source knew, and how many are from where. */
data class PlatformStats(
    val key: String, val slug: String?, val name: String, val games: Int, val bytes: Long,
    val matches: List<Pair<String, Int>> = emptyList(), val regions: List<Pair<String, Int>> = emptyList(),
) {
    /** What share of its games source match [matched] is, in percent. */
    fun percent(matched: Int): Int = if (games == 0) 0 else Math.round(matched * 100f / games)
}

enum class StatsOrder { NAME, SIZE, GAMES }

/** RomM's platforms with games as of the last comparison, with what [about] says of each. Sources go in [order], RomM's own, and then as its web UI has them. */
fun platformStats(library: Library, about: RommAbout, order: List<String> = emptyList()): List<PlatformStats> {
    val rank = (order + MetadataSources.MATCHING).distinct().withIndex().associate { (i, s) -> s to i }
    val roms = library.roms.groupBy { it.platformId }
    return library.platforms.mapNotNull { p ->
        val id = p.id ?: return@mapNotNull null
        val own = roms[id].orEmpty().ifEmpty { return@mapNotNull null }
        PlatformStats(
            p.key, p.slug, p.name, own.size, own.sumOf { it.size },
            about.matchesOf?.get(id).orEmpty().sortedBy { rank[it.first] ?: rank.size }, about.regionsOf?.get(id).orEmpty(),
        )
    }
}

/** Those of [all] that [search] is in the name or slug of, in [order]: by name from A, else the most first. */
fun shownStats(all: List<PlatformStats>, search: String, order: StatsOrder): List<PlatformStats> {
    val q = search.trim().lowercase()
    val found = all.filter { q in it.name.lowercase() || q in it.slug.orEmpty().lowercase() }.sortedBy { it.name.lowercase() }
    return when (order) {
        StatsOrder.NAME -> found
        StatsOrder.SIZE -> found.sortedByDescending { it.bytes }
        StatsOrder.GAMES -> found.sortedByDescending { it.games }
    }
}

private val FLAGS = listOf(
    "🇺🇸" to "usa us u", "🇪🇺" to "eu europe e", "🇯🇵" to "japan jp j", "🇦🇺" to "australia a", "🌏" to "asia as", "🇧🇷" to "brazil bra b", "🇨🇦" to "canada c",
    "🇨🇳" to "china chn ch", "🇫🇷" to "france f", "🇫🇮" to "finland fn", "🇩🇪" to "germany g", "🇬🇷" to "greece gr", "🇳🇱" to "holland h netherlands nl",
    "🇭🇰" to "hk", "🇮🇹" to "italy i", "🇰🇷" to "korea k", "🇳🇴" to "norway no", "🇷🇺" to "russia r", "🇪🇸" to "spain s", "🇸🇪" to "sweden sw", "🇹🇼" to "taiwan t",
    "🇬🇧" to "uk england", "🌎" to "world global w unknown unk unlicensed unl",
).flatMap { (flag, names) -> names.split(' ').map { it to flag } }.toMap() + ("hong kong" to "🇭🇰")

/** The flag RomM's web UI shows for a region, or else the region as it's named. */
fun regionFlag(region: String): String = FLAGS[region.trim().lowercase()] ?: region
