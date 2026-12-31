package app.rommsync.romm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import java.io.File

// Notes, firmware, metadata matches, the order of metadata sources, and patches; shapes follow RomM 5.5.

/** A note on a ROM: one of the user's, or another user's that they made public. */
@Serializable data class RommNote(
    val id: Int,
    val title: String,
    val content: String = "",
    @SerialName("is_public") val public: Boolean = false,
    @SerialName("updated_at") val updatedAt: String = "",
    val username: String = "",
)

@Serializable internal data class NotePayload(val title: String, val content: String, @SerialName("is_public") val public: Boolean)

/** A firmware file RomM keeps for a platform: a console's BIOS, keys, system software. */
@Serializable data class RommFirmware(
    val id: Int,
    @SerialName("file_name") val fileName: String,
    @SerialName("file_size_bytes") val size: Long = 0,
    @SerialName("sha1_hash") val sha1: String? = null,
    /** Whether it's a known good copy, by RomM's list of them. */
    @SerialName("is_verified") val verified: Boolean = false,
    @SerialName("missing_from_fs") val missing: Boolean = false,
)

@Serializable internal data class FirmwareAdded(val uploaded: Int = 0)

/** A game a metadata search found: which sources know it, by which id, and each one's cover. */
@Serializable data class RommMatch(
    val name: String,
    val summary: String = "",
    @SerialName("igdb_id") val igdb: Int? = null,
    @SerialName("moby_id") val moby: Int? = null,
    @SerialName("ss_id") val ss: Int? = null,
    @SerialName("flashpoint_id") val flashpoint: String? = null,
    @SerialName("launchbox_id") val launchbox: Int? = null,
    @SerialName("libretro_id") val libretro: String? = null,
    @SerialName("steam_id") val steam: Int? = null,
    @SerialName("demozoo_id") val demozoo: Int? = null,
    @SerialName("igdb_url_cover") val igdbCover: String = "",
    @SerialName("moby_url_cover") val mobyCover: String = "",
    @SerialName("ss_url_cover") val ssCover: String = "",
    @SerialName("sgdb_url_cover") val sgdbCover: String = "",
    @SerialName("flashpoint_url_cover") val flashpointCover: String = "",
    @SerialName("launchbox_url_cover") val launchboxCover: String = "",
    @SerialName("libretro_url_cover") val libretroCover: String = "",
    @SerialName("steam_url_cover") val steamCover: String = "",
    @SerialName("demozoo_url_cover") val demozooCover: String = "",
) {
    /** The id each source a search covers has for it, null for one that doesn't know it. */
    internal val ids: Map<String, String?> get() = linkedMapOf(
        "igdb" to igdb?.toString(), "moby" to moby?.toString(), "ss" to ss?.toString(), "flashpoint" to flashpoint, "launchbox" to launchbox?.toString(),
        "libretro" to libretro, "steam" to steam?.toString(), "demozoo" to demozoo?.toString(),
    ).mapValues { (_, id) -> id?.takeIf { it.isNotBlank() && it != "0" } }

    /** The sources that know it (RomM's keys, as in [MetadataSources]). */
    val sources: List<String> get() = ids.filterValues { it != null }.keys.toList()

    /** Covers to choose from, source to address, in the order RomM's web UI prefers them. */
    val covers: List<Pair<String, String>> get() = listOf(
        "igdb" to igdbCover, "moby" to mobyCover, "ss" to ssCover, "sgdb" to sgdbCover, "flashpoint" to flashpointCover, "launchbox" to launchboxCover,
        "libretro" to libretroCover, "steam" to steamCover, "demozoo" to demozooCover,
    ).filter { it.second.isNotBlank() }
}

/** The metadata sources RomM knows, by its keys. */
object MetadataSources {
    private val names = linkedMapOf(
        "igdb" to "IGDB", "moby" to "MobyGames", "ss" to "ScreenScraper", "ra" to "RetroAchievements", "launchbox" to "LaunchBox",
        "gamelist" to "ES-DE gamelist", "hasheous" to "Hasheous", "tgdb" to "TheGamesDB", "flashpoint" to "Flashpoint", "steam" to "Steam",
        "hltb" to "HowLongToBeat", "demozoo" to "Demozoo", "pouet" to "Pouët", "csdb" to "CSDb", "sgdb" to "SteamGridDB",
        "libretro" to "Libretro", "playmatch" to "Playmatch",
    )
    /** The sources a search for a match asks. */
    val SEARCHED = listOf("igdb", "moby", "ss", "flashpoint", "launchbox", "demozoo", "steam")

    fun name(key: String): String = names[key] ?: key

    /** The sources that match games, as RomM's statistics order them after those in its own order, with the file of the logo it has of each. */
    private val logos = linkedMapOf(
        "hasheous" to "hasheous", "igdb" to "igdb", "ss" to "ss", "moby" to "moby", "launchbox" to "launchbox", "ra" to "ra", "flashpoint" to "flashpoint", "hltb" to "hltb",
        "demozoo" to "demozoo", "pouet" to "pouet", "csdb" to "csdb", "steam" to "steam", "gamelist" to "esde", "libretro" to "libretro", "tgdb" to "tgdb",
    )
    val MATCHING: List<String> = logos.keys.toList()

    /** Where RomM's web UI has the logo of source [key], or null if it has none. */
    fun logo(key: String): String? = logos[key]?.let { "assets/scrappers/$it.png" }

    /** Which sources are set up, from the heartbeat's flags ("IGDB_API_ENABLED"). One without a flag (gamelist files) needs no setting up. */
    internal fun setUp(flags: JsonObject): Set<String> = names.keys.filter { key ->
        val flag = (if (key == "sgdb") "STEAMGRIDDB" else key.uppercase()) + "_API_ENABLED"
        if (key == "gamelist") true else (flags[flag] as? JsonPrimitive)?.booleanOrNull == true
    }.toSet()
}

/** What RomM says of itself and its library, for the user to read. */
data class RommAbout(
    val version: String,
    /** How long it took to answer. */
    val millis: Long,
    val platforms: Int, val games: Int, val saves: Int, val states: Int, val screenshots: Int,
    val bytes: Long,
    /** Metadata sources set up on it, by key. */
    val sources: Set<String>,
    /** Whether it can compress games. */
    val compresses: Boolean,
    /** When it scans by itself, as cron has it; null if it doesn't. */
    val rescan: String?,
    /** How many games each source knew; null if it wasn't asked. */
    val matches: Map<String, Int>?,
    /** The same by platform, and how many games are from each region, by RomM's id of the platform. */
    val matchesOf: Map<Int, List<Pair<String, Int>>>? = null,
    val regionsOf: Map<Int, List<Pair<String, Int>>>? = null,
)

/** What RomM says of itself that these features need. */
class RommServer(val version: String, /** Metadata sources set up on it, by key. */ val sources: Set<String>, /** Extensions of the patches it applies, with their dot. */ val patchTypes: List<String>)

/**
 * The order RomM tries its metadata sources in, out of its configuration. RomM takes the
 * configuration's scan section only as a whole, so the rest of it is kept to be sent back as it was.
 */
class ScanOrder internal constructor(private val config: JsonObject) {
    /** For names, summaries and other details; the first that has it wins. */
    val details: List<String> = strings("SCAN_METADATA_PRIORITY").orEmpty()
    /** For covers and screenshots. */
    val artwork: List<String> = strings("SCAN_ARTWORK_PRIORITY").orEmpty()
    /** Whether RomM can save a change (its config.yml is there and writable). */
    val writable: Boolean = (config["CONFIG_FILE_WRITABLE"] as? JsonPrimitive)?.booleanOrNull == true && KEYS.values.all { it in config }

    private fun strings(key: String): List<String>? = (config[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }

    internal fun payload(details: List<String>, artwork: List<String>): JsonObject = buildJsonObject {
        KEYS.forEach { (field, key) -> put(field, config.getValue(key)) }
        put("metadata_priority", JsonArray(details.map(::JsonPrimitive)))
        put("artwork_priority", JsonArray(artwork.map(::JsonPrimitive)))
        val own = config["SCAN_ARTWORK_PRIORITY_OVERRIDES"] as? JsonObject
        mapOf("cover_priority" to "url_cover", "screenshot_priority" to "url_screenshots", "manual_priority" to "url_manual").forEach { (field, key) -> put(field, own?.get(key) ?: JsonNull) }
    }

    companion object {
        private val KEYS = mapOf(
            "metadata_priority" to "SCAN_METADATA_PRIORITY", "artwork_priority" to "SCAN_ARTWORK_PRIORITY",
            "region_priority" to "SCAN_REGION_PRIORITY", "language_priority" to "SCAN_LANGUAGE_PRIORITY", "media" to "SCAN_MEDIA",
            "gamelist_export" to "GAMELIST_AUTO_EXPORT_ON_SCAN", "gamelist_thumbnail" to "GAMELIST_MEDIA_THUMBNAIL",
            "gamelist_image" to "GAMELIST_MEDIA_IMAGE", "pegasus_export" to "PEGASUS_AUTO_EXPORT_ON_SCAN",
        )

        /** The sources of [order] worth ordering, those in [setUp], then the set up ones it leaves out: RomM tries those last. */
        fun shown(order: List<String>, setUp: Set<String>): List<String> = (order + MetadataSourceOrder.filter { it !in order }).filter { it in setUp }

        /** [order] with the sources of [shown] in their new order; the others, not set up, keep their places. */
        fun merged(order: List<String>, shown: List<String>): List<String> {
            val left = ArrayDeque(shown)
            return order.map { if (it in shown) left.removeFirst() else it } + left
        }

        /** RomM's own order for those its configuration leaves out isn't known; this is its web UI's. */
        private val MetadataSourceOrder = listOf("sgdb", "igdb", "moby", "ss", "ra", "launchbox", "gamelist", "hasheous", "tgdb", "flashpoint", "steam", "hltb", "demozoo", "pouet", "csdb", "libretro", "playmatch")
    }
}

/** A file of a ROM as far as patching goes. */
@Serializable data class PatchFile(
    val id: Int,
    @SerialName("file_name") val name: String,
    @SerialName("file_size_bytes") val size: Long = 0,
    val category: String? = null,
    @SerialName("missing_from_fs") val missing: Boolean = false,
    /** What's in it, for a zip or other archive. */
    @SerialName("archive_members") val members: List<Member>? = null,
) {
    @Serializable data class Member(val name: String, val size: Long = 0)
}

@Serializable internal data class PatchFiles(val files: List<PatchFile> = emptyList())

/** A patch to apply: [file] from this device, or one RomM has with the ROM, by [fileId]. */
data class PatchSource(val name: String, val file: File? = null, val fileId: Int? = null) {
    init { require((file == null) != (fileId == null)) { "One patch, from here or from RomM" } }
}

/** What to patch, with what, and where the result goes. */
data class PatchOrder(
    val romId: Int,
    /** RomM's file to patch, and which file inside it when it's a zip of several. */
    val base: PatchFile,
    val member: String?,
    val patch: PatchSource,
    /** The new file's name, with the extension of [base]. */
    val name: String,
    val toDevice: Boolean,
    val toRomm: Boolean,
)
