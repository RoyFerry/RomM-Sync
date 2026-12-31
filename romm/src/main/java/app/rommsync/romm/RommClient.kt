package app.rommsync.romm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.text.Normalizer

// Only the fields this app uses; shapes follow RomM 5.4's OpenAPI schema (GET /openapi.json).

@Serializable data class RommPlatform(
    val id: Int,
    val slug: String,
    @SerialName("fs_slug") val fsSlug: String,
    val name: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("custom_name") val customName: String? = null,
    @SerialName("rom_count") val romCount: Int = 0,
    /** RetroAchievements' id for it: null for one it has no achievements for. */
    @SerialName("ra_id") val raId: Int? = null,
) {
    /** RomM sends custom_name as "" when unset, so blanks fall through. */
    val label: String get() = customName?.takeIf { it.isNotBlank() } ?: displayName.ifBlank { name.ifBlank { fsSlug } }
}

@Serializable data class RommRomFile(
    val id: Int,
    @SerialName("file_name") val fileName: String,
    @SerialName("full_path") val fullPath: String = "",
    @SerialName("file_size_bytes") val size: Long = 0,
    @SerialName("crc_hash") val crc: String? = null,
    @SerialName("sha1_hash") val sha1: String? = null,
    /** What RomM takes it for by the folder it's in ("game", "dlc", "update"...); null where that doesn't say. */
    val category: String? = null,
    @SerialName("missing_from_fs") val missing: Boolean = false,
    /** The hash in a CHD's own header, of the disc rather than of the file. */
    @SerialName("chd_sha1_hash") val chdSha1: String? = null,
    /** What's in it, for a zip or other archive that is a ROM by itself. */
    @SerialName("archive_members") val members: List<RommArchiveMember>? = null,
)

/** A file in an archive on RomM. */
@Serializable data class RommArchiveMember(val name: String, val size: Long = 0, @SerialName("crc_hash") val crc: String? = null)

@Serializable data class RommRom(
    val id: Int,
    @SerialName("platform_id") val platformId: Int,
    @SerialName("fs_name") val fsName: String,
    @SerialName("fs_path") val fsPath: String = "",
    @SerialName("fs_size_bytes") val size: Long = 0,
    val name: String? = null,
    @SerialName("crc_hash") val crc: String? = null,
    @SerialName("sha1_hash") val sha1: String? = null,
    @SerialName("has_multiple_files") val multipleFiles: Boolean = false,
    @SerialName("has_nested_single_file") val nestedSingleFile: Boolean = false,
    @SerialName("missing_from_fs") val missingFromFs: Boolean = false,
    val files: List<RommRomFile> = emptyList(),
    /** The platform's own id for the game (a Switch title id, say), where RomM could read or guess it. */
    @SerialName("title_id") val titleId: String? = null,
    // What RomM knows about the game, for frontends' game info and art.
    @SerialName("is_identified") val identified: Boolean = false,
    val summary: String? = null,
    val metadatum: RommMetadatum? = null,
    @SerialName("path_cover_large") val coverPath: String? = null,
    @SerialName("path_cover_small") val coverSmallPath: String? = null,
    /** When RomM added it (ISO 8601). */
    @SerialName("created_at") val createdAt: String? = null,
    val regions: List<String> = emptyList(),
) {
    /**
     * A file's path inside the ROM's folder ("" for a ROM that is one file). Found from the ROM's
     * own name in the file's full path, so a differing base path (RomM's library root, a leading
     * slash) doesn't matter. Without a full path, it's the file's name.
     */
    fun relPath(f: RommRomFile): String {
        val full = f.fullPath.replace('\\', '/').trim('/')
        if (full.isEmpty()) return if (f.fileName == fsName) "" else f.fileName
        if (full == fsName || full.endsWith("/$fsName")) return ""
        // Told by the whole path where RomM gives it: a folder further in may have the same name (a mod's).
        val own = "${fsPath.trim('/')}/$fsName/"
        if (fsPath.isNotBlank() && full.trimStart('/').startsWith(own)) return full.trimStart('/').removePrefix(own)
        val at = if (full.startsWith("$fsName/")) 0 else full.lastIndexOf("/$fsName/").let { if (it < 0) -1 else it + 1 }
        return if (at < 0) f.fileName else full.substring(at + fsName.length + 1)
    }

    /** Whether the ROM is a folder of files rather than one file. */
    val isFolder: Boolean get() = multipleFiles || nestedSingleFile || files.size > 1

    /**
     * The game's own file, where RomM keeps a game of one file in a folder with its DLC, updates and
     * such in subfolders. RomM makes that of a single file once something is added to it, naming the
     * folder after the file. They may also be right beside it, if their names say what they are ([beside]).
     * Null for any other ROM: one that is a file, or a game of several.
     */
    val gameFile: RommRomFile? get() {
        if (!isFolder) return null
        val (top, inside) = files.partition { '/' !in relPath(it) }
        val named = beside.map { it.second.id }.toSet()
        val only = top.filter { it.id !in named }.singleOrNull()?.takeIf { relPath(it).isNotEmpty() } ?: return null
        val extras = (inside.isNotEmpty() || named.isNotEmpty()) && inside.all { isExtrasFolder(relPath(it).substringBefore('/')) }
        return only.takeIf { extras || (inside.isEmpty() && only.fileName.startsWith("$fsName.")) }
    }

    /**
     * The updates and DLC right beside the game in its folder rather than in one of their own, told by
     * their names, each with the folder it would be in ("update", "dlc"). None if that would leave no game.
     */
    val beside: List<Pair<String, RommRomFile>> get() {
        if (!isFolder) return emptyList()
        val top = files.filter { f -> relPath(f).let { it.isNotEmpty() && '/' !in it } }
        val named = top.mapNotNull { f -> extraByName(f.fileName)?.let { it to f } }
        return if (named.size < top.size) named else emptyList()
    }

    /** Whether RomM still has the game itself: none of its files lost, nor only its DLC, updates and such left. */
    val hasGame: Boolean get() = !missingFromFs && (files - beside.map { it.second }.toSet()).filterNot { f -> relPath(f).let { '/' in it && isExtrasFolder(it.substringBefore('/')) } }.let { own -> own.none { it.missing } && (own.isNotEmpty() || files.isEmpty()) }

    /** This ROM without the DLC, updates and such beside the game: as if RomM had just its [gameFile]. Itself if it has none. */
    fun gameAlone(): RommRom = gameFile?.let {
        copy(fsName = it.fileName, size = it.size, crc = it.crc, sha1 = it.sha1, files = listOf(it), multipleFiles = false, nestedSingleFile = false)
    } ?: this

    companion object {
        /** RomM's kinds of files, which it knows by the name of the folder in the game's, also in the plural; and "recomp", for a game's recompiled copies, which it keeps without a kind. */
        private val KINDS = setOf("recomp", "dlc", "hack", "manual", "walkthrough", "patch", "update", "mod", "demo", "translation", "prototype", "cheat", "soundtrack", "screenshot")

        /** A title id of 16 digits, as Nintendo's are, standing by itself in a name. */
        private val TITLE_ID = Regex("(?<![0-9A-Za-z])[0-9A-Fa-f]{16}(?![0-9A-Za-z])")
        private val BRACKETS = Regex("[\\[(]([^\\])]*)[\\])]")
        private val DLC = Regex("(?i)\\bDLCs?\\b")
        private val UPDATE = Regex("(?i)\\b(update|upd)\\b|^up[ .]?v?\\d")
        /** Tags of a file that holds the game along with them: "Base+Update", "incl. DLC", "12 DLCs". */
        private val TOGETHER = Regex("(?i)\\b(base|incl\\w*)\\b|\\b(with|and) (update|upd|DLC)|\\+ ?\\d* ?(update|upd|DLC)|(update|upd|DLCs?) ?\\+|^\\d+ ?DLCs?$")

        /**
         * Whether the file [name] says it's an "update" or "dlc" rather than a game: by the title id in
         * it, else by its tags. Null where it says neither; the words in a title alone don't count.
         */
        fun extraByName(name: String): String? {
            // A recomp has them built in.
            if (name.endsWith(".nup", true)) return null
            if (titleIds(name).isNotEmpty()) return extraById(name)
            val tags = BRACKETS.findAll(name).map { it.groupValues[1].trim() }.toList()
            return when {
                tags.any(TOGETHER::containsMatchIn) -> null
                tags.any(DLC::containsMatchIn) -> "dlc"
                tags.any(UPDATE::containsMatchIn) -> "update"
                else -> null
            }
        }

        /** Title ids as the consoles have them, not just any 16 digits: Switch's start with 01, Switch 2's with 04, 3DS's and Wii U's with 0004 and 0005. */
        private fun titleIds(name: String): List<String> = TITLE_ID.findAll(name).map { it.value.uppercase() }.filter { it.startsWith("01") || it.startsWith("04") || it.startsWith("0004") || it.startsWith("0005") }.toList()

        /** As [extraByName], but only by the title id in the name. */
        fun extraById(name: String): String? = titleIds(name).map(::kindOfId).distinct().singleOrNull()

        private fun kindOfId(id: String): String? = when {
            // 3DS and Wii U: the second quarter says what it is.
            id.startsWith("0004") || id.startsWith("0005") -> when (id.substring(4, 8)) { "000E" -> "update"; "008C", "000C" -> "dlc"; else -> null }
            // Switch and Switch 2: an update is the game's + 0x800, DLC + 0x1000 and up.
            id.startsWith("01") || id.startsWith("04") -> (id.takeLast(4).toInt(16) and 0x1FFF).let { if (it == 0x800) "update" else if (it >= 0x1000) "dlc" else null }
            else -> null
        }

        fun isExtrasFolder(name: String): Boolean = name.lowercase().let { n -> KINDS.any { n == it || n == it + "s" || n == it + "es" } }
    }
}

/** RomM's metadata merged from every provider it matched the ROM with. */
@Serializable data class RommMetadatum(
    val genres: List<String> = emptyList(),
    val developers: List<String> = emptyList(),
    val publishers: List<String> = emptyList(),
    @SerialName("player_count") val playerCount: String? = null,
    /** Unix time in milliseconds. */
    @SerialName("first_release_date") val firstReleaseDate: Long? = null,
    @SerialName("average_rating") val averageRating: Double? = null,
)

@Serializable data class RommRomPage(val items: List<RommRom>, val total: Int? = null)

@Serializable data class DeviceAuthInit(
    @SerialName("device_code") val deviceCode: String,
    @SerialName("user_code") val userCode: String,
    @SerialName("verification_path_complete") val verificationPathComplete: String,
    @SerialName("expires_in") val expiresIn: Int,
    val interval: Int = 5,
)

@Serializable private data class DeviceAuthInitPayload(
    @SerialName("client_device_identifier") val clientDeviceIdentifier: String,
    val name: String,
    val client: String,
    val platform: String,
    @SerialName("client_version") val clientVersion: String,
    @SerialName("requested_scopes") val requestedScopes: List<String>,
)

@Serializable private data class DeviceAuthTokenPayload(@SerialName("device_code") val deviceCode: String)
@Serializable private data class DeviceAuthToken(@SerialName("access_token") val accessToken: String, @SerialName("device_id") val deviceId: String? = null, val scopes: List<String>? = null)
@Serializable private data class UploadTarget(val filename: String, @SerialName("rom_id") val romId: Int? = null, val folder: String? = null, val overwrite: Boolean? = null)
@Serializable private data class Permissions(@SerialName("is_admin") val admin: Boolean = false, val grants: List<Grant> = emptyList())
@Serializable private data class Grant(val action: String = "")
@Serializable private data class RomsToDelete(val roms: List<Int>, @SerialName("delete_from_fs") val deleteFromFs: List<Int>)
@Serializable private data class RomsDeleted(@SerialName("successful_items") val successfulItems: Int = 0, @SerialName("failed_ids") val failedIds: List<Int> = emptyList(), val errors: List<String> = emptyList())
@Serializable private data class UploadStart(@SerialName("upload_id") val uploadId: String)
@Serializable private data class ScanPayload(val type: String = "quick", val platforms: List<Int>)
@Serializable private data class TaskStatus(@SerialName("task_id") val taskId: String, val status: String)
@Serializable private data class TaskState(@SerialName("task_id") val taskId: String, val status: String, val meta: TaskMeta? = null) {
    fun shown() = RommTask(taskId, status, meta?.conversion?.processed ?: 0, meta?.conversion?.total ?: -1)
}
@Serializable private data class TaskMeta(@SerialName("conversion_stats") val conversion: ConversionStats? = null)
@Serializable private data class ConversionStats(val processed: Int = 0, val total: Int = -1)
@Serializable private data class ConversionConfig(
    @SerialName("CONFIG_FILE_WRITABLE") val writable: Boolean = false,
    @SerialName("CONVERTO") val converto: ConvertoSettings = ConvertoSettings(),
    @SerialName("CONVERTO_LIBRARY_TARGETS") val targets: Map<String, List<String>>? = null,
)
/** Sent back whole, so what isn't changed is as it was. */
@Serializable private data class ConvertoSettings(
    @SerialName("download_conversion_enabled") val downloads: Boolean = false,
    @SerialName("cache_max_size_gb") val cacheGb: Int = 20,
    @SerialName("platform_formats") val formats: Map<String, String> = emptyMap(),
)
@Serializable private data class HeartbeatConverto(@SerialName("ENABLED") val enabled: Boolean = false)
@Serializable private data class Heartbeat(@SerialName("SYSTEM") val system: HeartbeatSystem)
@Serializable private data class HeartbeatDetails(
    @SerialName("SYSTEM") val system: HeartbeatSystem,
    @SerialName("METADATA_SOURCES") val sources: JsonObject = JsonObject(emptyMap()),
    @SerialName("ROM_PATCHER") val patcher: JsonObject = JsonObject(emptyMap()),
    @SerialName("CONVERTO") val converto: HeartbeatConverto = HeartbeatConverto(),
    @SerialName("TASKS") val tasks: JsonObject = JsonObject(emptyMap()),
)
@Serializable private data class SourceMatches(val source: String, val matched: Int = 0)
@Serializable private data class RegionGames(val region: String, val count: Int = 0)
@Serializable private data class Stats(
    @SerialName("PLATFORMS") val platforms: Int = 0,
    @SerialName("ROMS") val roms: Int = 0,
    @SerialName("SAVES") val saves: Int = 0,
    @SerialName("STATES") val states: Int = 0,
    @SerialName("SCREENSHOTS") val screenshots: Int = 0,
    @SerialName("TOTAL_FILESIZE_BYTES") val bytes: Long = 0,
    /** By platform. */
    @SerialName("METADATA_COVERAGE") val coverage: Map<String, List<SourceMatches>>? = null,
    @SerialName("REGION_BREAKDOWN") val regions: Map<String, List<RegionGames>>? = null,
)
@Serializable private data class HeartbeatSystem(@SerialName("VERSION") val version: String)
@Serializable private data class TokenInfo(val id: Int, val scopes: List<String> = emptyList(), @SerialName("device_id") val deviceId: String? = null)
@Serializable data class RommUser(val id: Int, val username: String, val role: String? = null)

@Serializable data class RommSave(
    val id: Int,
    @SerialName("rom_id") val romId: Int,
    @SerialName("file_name") val fileName: String,
    @SerialName("file_size_bytes") val size: Long = 0,
    val emulator: String? = null,
    val slot: String? = null,
    @SerialName("content_hash") val contentHash: String? = null,
    @SerialName("updated_at") val updatedAt: String = "",
)

/** A save state in RomM: one file per state, written by an emulator (RetroArch's `Game.state1`). */
@Serializable data class RommState(
    val id: Int,
    @SerialName("rom_id") val romId: Int,
    @SerialName("file_name") val fileName: String,
    @SerialName("file_size_bytes") val size: Long = 0,
    val emulator: String? = null,
    /** MD5 of the file, from RomM 5.5 on; null from older servers and for files RomM never hashed. */
    @SerialName("content_hash") val contentHash: String? = null,
    @SerialName("updated_at") val updatedAt: String = "",
)

/** A picture someone added to a game's own screenshots, not the thumbnail of a save or state. */
@Serializable data class RommScreenshot(
    val id: Int,
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("updated_at") val updatedAt: String = "",
    @SerialName("missing_from_fs") val missing: Boolean = false,
    /** Whose it is. */
    val username: String? = null,
    /** Whether others on this RomM see it too. */
    @SerialName("is_public") val public: Boolean = false,
    @SerialName("file_name") val fileName: String = "",
    @SerialName("file_size_bytes") val size: Long = 0,
)
@Serializable private data class ScreenshotPayload(@SerialName("is_public") val public: Boolean)
@Serializable private data class RomScreenshots(@SerialName("all_user_screenshots") val all: List<RommScreenshot> = emptyList())

/** One save as this device has it, for RomM's sync negotiation. */
@Serializable data class ClientSave(
    @SerialName("rom_id") val romId: Int,
    @SerialName("file_name") val fileName: String,
    val slot: String?,
    val emulator: String?,
    @SerialName("content_hash") val contentHash: String?,
    @SerialName("updated_at") val updatedAt: String,
    @SerialName("file_size_bytes") val size: Long,
)

@Serializable private data class Negotiate(
    /** Left out for a token tied to a device: RomM then uses that device. */
    @SerialName("device_id") val deviceId: String?,
    val saves: List<ClientSave>,
    @SerialName("rom_ids") val romIds: List<Int>? = null,
    val emulators: List<String>? = null,
)

/** What RomM says to do with one save: "upload", "download", "conflict", "delete" or "no_op". */
@Serializable data class SyncOp(
    val action: String,
    @SerialName("rom_id") val romId: Int,
    @SerialName("save_id") val saveId: Int? = null,
    @SerialName("file_name") val fileName: String,
    val slot: String? = null,
    val emulator: String? = null,
    val reason: String = "",
    @SerialName("server_updated_at") val serverUpdatedAt: String? = null,
    @SerialName("server_content_hash") val serverContentHash: String? = null,
)

@Serializable data class Negotiation(@SerialName("session_id") val sessionId: Int, val operations: List<SyncOp>)

@Serializable private data class SessionComplete(@SerialName("operations_completed") val completed: Int, @SerialName("operations_failed") val failed: Int)
@Serializable private data class DeviceCreate(
    val name: String, val platform: String = "android", val client: String = RommIdentity.name,
    @SerialName("client_version") val clientVersion: String, val hostname: String? = null,
    @SerialName("allow_existing") val allowExisting: Boolean = true,
)
@Serializable data class RommDevice(val id: String, @SerialName("client_device_identifier") val clientDeviceIdentifier: String? = null, val name: String? = null)
@Serializable private data class DeviceCreated(@SerialName("device_id") val deviceId: String)
@Serializable private data class DeviceUpdate(@SerialName("sync_enabled") val syncEnabled: Boolean)
@Serializable private data class ConfirmDownload(@SerialName("device_id") val deviceId: String, @SerialName("content_hash") val contentHash: String?)

/** What polling a device code gave. */
sealed interface DeviceAuthResult {
    /** [scopes] is what was allowed, which can be less than was asked for; null from a RomM that doesn't say. */
    data class Approved(val token: String, val deviceId: String?, val scopes: Set<String>? = null) : DeviceAuthResult
    data object Pending : DeviceAuthResult
    data object SlowDown : DeviceAuthResult
    data class Failed(val message: String) : DeviceAuthResult
}

/** RomM answered with an error status; [detail] is FastAPI's "detail" when it sent one. */
class RommException(val status: Int, val detail: String?) :
    IOException(when (status) {
        401 -> "RomM rejected this sign-in. Sign in again"
        403 -> "This sign-in lacks permission" + (detail?.let { " ($it)" } ?: "")
        in 500..599 -> "RomM had a problem (error $status)" + (detail?.let { ": $it" } ?: "")
        else -> "RomM answered HTTP $status" + (detail?.let { ": $it" } ?: "")
    })

/** The server at an address couldn't show it's the user's RomM, so the sign-in wasn't sent. Trying again won't help. */
class ServerUnproven(message: String) : IOException(message)

/** RomM answered with something other than a picture the app takes. */
class NotAPicture(message: String) : IOException(message)

/** RomM couldn't be reached, or stopped answering part way: worth trying again. */
class RommUnreachable(message: String, cause: Throwable? = null) : IOException(message, cause)

/**
 * A small client for RomM's API, over plain HTTP(S) to a server usually on the LAN. Every call
 * blocks; callers run it off the main thread (in a Job).
 */
class RommClient(
    baseUrl: String,
    private val token: String? = null,
    private val userAgent: String = RommIdentity.userAgent,
    /** How long to wait before each retry of an upload request or a download (tests shorten it). */
    private val retryWaits: List<Long> = listOf(5_000L, 15_000L, 30_000L, 60_000L),
    /** How long RomM may take to answer a request (tests shorten it). */
    private val readTimeoutMs: Int = 120_000,
    /** Called before each request that carries the token, which isn't sent if this throws. May block. */
    private val beforeToken: () -> Unit = {},
    /** The most a save or state may be (tests lower it). */
    private val maxSave: Long = MAX_SAVE,
) {
    val base: String = normalize(baseUrl)

    fun heartbeat(isCancelled: (() -> Boolean)? = null): String =
        json.decodeFromString<Heartbeat>(request("GET", "api/heartbeat", null, auth = false, isCancelled = isCancelled).checked().text()).system.version

    fun me(): RommUser = get("api/users/me")

    /** One ROM as RomM has it now; fails with a [RommException] of 404 once it's gone. */
    fun rom(id: Int): RommRom = get("api/roms/$id")

    /** ROM [id]'s achievements. Not kept with each [RommRom], as a game can have hundreds. */
    fun achievements(id: Int): RommRaGame = get("api/roms/$id")

    /** The signed-in user's progress on RetroAchievements. */
    fun raUser(): RommRaUser = get("api/users/me")

    /** Deletes one file of a ROM, on RomM's disk too. */
    fun deleteFile(romId: Int, fileId: Int) { request("DELETE", "api/roms/$romId/files/$fileId", null, auth = true).checked() }

    /** Has RomM move ROM [id], a single file, into a folder of its own, named for it. The ROM stays the same one. Nothing happens to one that's in a folder. */
    fun toFolder(id: Int): RommRom {
        val r = request("POST", "api/roms/$id/convert-to-folder", ByteArray(0), auth = true)
        if (r.status == 405 || r.status == 404 && detail(r.text()) == "Not Found") throw IOException("Replacing a file with one of the same name needs a newer RomM")
        return json.decodeFromString(r.checked().text())
    }

    /** Whether the user may delete games' files from RomM. Taken to be so of a RomM that doesn't tell. */
    fun mayDeleteFiles(): Boolean {
        val r = request("GET", "api/permissions/me", null, auth = true)
        if (r.status == 404) return true
        val may: Permissions = json.decodeFromString(r.checked().text())
        return may.admin || may.grants.any { it.action == "rom.delete" }
    }

    /** Renames ROM [romId]'s file or folder on RomM's disk to [name]. What RomM has with the ROM, saves and match included, stays with it. */
    fun renameRom(romId: Int, name: String) { multipart("PUT", "api/roms/$romId", emptyList(), listOf("fs_name" to name)) }

    /** Deletes a ROM with all its files, on RomM's disk too. */
    fun deleteRom(romId: Int) {
        val done: RomsDeleted = json.decodeFromString(send("POST", "api/roms/delete", json.encodeToString(RomsToDelete(listOf(romId), listOf(romId))), auth = true).text())
        // It answers 200 also when it couldn't.
        if (romId in done.failedIds || done.successfulItems < 1) throw IOException(done.errors.firstOrNull() ?: "RomM couldn't delete it")
    }

    fun platforms(): List<RommPlatform> = get("api/platforms")

    /**
     * Adds a platform to RomM for its library folder [fsSlug] (RomM makes the folder and works
     * out which platform it is). Needs platforms.write; a platform RomM already has isn't an error.
     */
    fun addPlatform(fsSlug: String): RommPlatform =
        json.decodeFromString(send("POST", "api/platforms", json.encodeToString(mapOf("fs_slug" to fsSlug)), auth = true).text())

    /** Every ROM with its files, or those of platform [platformId], a page at a time. */
    fun roms(isCancelled: () -> Boolean = { false }, platformId: Int? = null, onPage: (Int) -> Unit = {}): List<RommRom> {
        val out = ArrayList<RommRom>()
        val seen = HashSet<Int>()
        val size = 250
        while (true) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
            val page = get<RommRomPage>("api/roms?limit=$size&offset=${out.size}&with_files=true&with_total=true&with_char_index=false&with_rom_id_index=false&order_by=id&order_dir=asc" + (platformId?.let { "&platform_ids=$it" } ?: ""))
            // A server that repeats itself or never ends would fill the memory.
            if (page.items.isNotEmpty() && page.items.count { seen.add(it.id) } == 0) throw IOException("RomM sent the same games again")
            out += page.items
            if (out.size > MAX_ROMS) throw IOException("RomM lists more than $MAX_ROMS games")
            onPage(out.size)
            if (page.items.size < size || (page.total != null && out.size >= page.total)) return out
        }
    }

    /**
     * The address of a RomM resource (a cover or screenshot path from a ROM), or null for one that
     * would lead off the server. Paths come as "roms/1/2/cover/big.png?ts=..." or with RomM's
     * "/assets/romm/resources/" in front.
     */
    fun resourceUrl(path: String?): String? {
        val p = path?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if ("://" in p || p.startsWith("//") || '\\' in p || '#' in p) return null
        val (rawPath, query) = p.trimStart('/').let { it.substringBefore('?') to it.substringAfter('?', "") }
        val segments = rawPath.split('/')
        // Every character but letters, digits and "-._~" is encoded below ("%" too), so only a bare ".." could climb.
        if (segments.any { it == ".." || it == "." }) return null
        // RomM gives paths unencoded (its cache-busting stamp has a space: "?ts=2026-09-22 15:42:52").
        val rel = segments.joinToString("/") { encode(it) } + if (query.isNotEmpty()) "?" + encode(query, keep = "=&") else ""
        return if (rel.startsWith("assets/")) base + rel else base + "assets/romm/resources/" + rel
    }

    /** Downloads an image from RomM (one of [resourceUrl]'s addresses): its type and bytes. RomM gives these to anyone, so no token is sent. */
    fun image(url: String): Pair<String?, ByteArray> {
        val u = runCatching { URI(url).normalize() }.getOrNull() ?: throw IOException("Not an address on this RomM server")
        val b = URI(base)
        if (u.scheme != b.scheme || u.rawAuthority != b.rawAuthority || !u.rawPath.orEmpty().startsWith(b.rawPath.orEmpty().trimEnd('/') + "/assets/"))
            throw IOException("Not an address on this RomM server")
        val c = URI(url).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 60_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", userAgent)
        return picture(c)
    }

    /** The picture [c] answers with: its type and bytes. */
    private fun picture(c: HttpURLConnection): Pair<String?, ByteArray> {
        try {
            val status = c.responseCode
            if (status !in 200..299) throw RommException(status, null)
            val type = c.contentType?.substringBefore(';')?.trim()?.lowercase()
            // Pictures only: never SVG (it can carry script), nor anything unlabelled.
            if (type !in IMAGE_TYPES) throw NotAPicture("RomM didn't answer with a picture ${RommIdentity.name} takes ($type)")
            return type to c.inputStream.use { readBytes(it, MAX_IMAGE) }
        } finally {
            c.disconnect()
        }
    }

    /**
     * RomM's icon for a platform (its web UI's `assets/platforms/<slug>.ico`), or null if it has
     * none. A public file of the web UI, so no token is sent. Throws if RomM can't be reached or can't answer now.
     */
    fun platformIcon(slug: String): ByteArray? {
        if (!RommPlatforms.validSlug(slug)) return null
        val c = URI(base + "assets/platforms/${slug.lowercase()}.ico").toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = 30_000
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", userAgent)
        try {
            val status = c.responseCode
            if (status == 404) return null
            if (status !in 200..299) throw RommException(status, null)
            val type = c.contentType?.substringBefore(';')?.trim()?.lowercase()
            if (type !in ICON_TYPES) return null
            return c.inputStream.use { readBytes(it, 1 shl 20) }
        } finally {
            c.disconnect()
        }
    }

    /** Starts RomM's device authorization: the user approves [DeviceAuthInit.userCode] in RomM's web UI. */
    fun deviceAuthInit(clientId: String, deviceName: String, version: String): DeviceAuthInit =
        send("POST", "api/auth/device/init", json.encodeToString(DeviceAuthInitPayload(clientId, deviceName, RommIdentity.name, "android", version, RommIdentity.scopes)), auth = false)
            .let { json.decodeFromString(it.text()) }

    /**
     * Has RomM forget the sign-in this client uses, one approved for device [deviceId]. False if it
     * didn't. RomM lets a token delete itself, and shows one tied to a device only that device's; one the
     * user made and pasted may be in use elsewhere, or be allowed to delete others, so it's left alone.
     */
    fun revokeSignIn(deviceId: String?): Boolean {
        if (deviceId == null) return false
        val shown = get<List<TokenInfo>>("api/client-tokens")
        if (shown.any { it.deviceId != deviceId || "me.write" in it.scopes }) return false
        // It doesn't say which is this one: RomM refuses the others.
        return shown.any { request("DELETE", "api/client-tokens/${it.id}", null, auth = true).status in 200..299 }
    }

    fun deviceAuthToken(deviceCode: String): DeviceAuthResult {
        val r = request("POST", "api/auth/device/token", json.encodeToString(DeviceAuthTokenPayload(deviceCode)).toByteArray(), auth = false)
        if (r.status in 200..299) return json.decodeFromString<DeviceAuthToken>(r.text()).let { DeviceAuthResult.Approved(it.accessToken, it.deviceId, it.scopes?.toSet()) }
        return when (val d = detail(r.text())) {
            "authorization_pending" -> DeviceAuthResult.Pending
            "slow_down" -> DeviceAuthResult.SlowDown
            "access_denied" -> DeviceAuthResult.Failed("The request was denied in RomM")
            "expired_token" -> DeviceAuthResult.Failed("The code expired; start again")
            else -> if (r.status >= 500) DeviceAuthResult.Pending else DeviceAuthResult.Failed("RomM answered HTTP ${r.status}" + (d?.let { ": $it" } ?: ""))
        }
    }

    /**
     * Downloads a ROM file into [dest]. [fileId] picks one file of a ROM made of several. What
     * [mark] says is in [dest] already isn't fetched again, if RomM still has the same file; else it
     * starts over. A dropped connection is tried again after each of [retryWaits], counted afresh
     * whenever some more arrived; then it fails with [RommUnreachable], [mark] saying how far it got.
     * [onBytes] gets the bytes there so far; [onStatus] what's holding it up, and null once it isn't.
     */
    fun download(
        romId: Int, fileName: String, fileId: Int?, dest: File, expected: Long, mark: ResumeMark,
        isCancelled: () -> Boolean = { false }, onStatus: (String?) -> Unit = {}, onBytes: (Long) -> Unit = {},
    ) = resumable("api/roms/$romId/content/${segment(fileName)}" + (fileId?.let { "?file_ids=$it" } ?: ""), dest, expected, mark, isCancelled, onStatus, onBytes)

    /** Downloads what's at [path], as [download] says. */
    private fun resumable(path: String, dest: File, expected: Long, mark: ResumeMark, isCancelled: () -> Boolean, onStatus: (String?) -> Unit, onBytes: (Long) -> Unit) {
        var attempt = 0
        var had = mark.load()?.bytes ?: 0
        var resume = true
        while (true) {
            try {
                if (transfer(path, dest, expected, mark, resume, isCancelled, { onStatus(null) }, onBytes)) return
                // What's here can't be carried on with: at once from the start, asking for no part.
                resume = false
            } catch (e: RommUnreachable) {
                if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                resume = true
                val has = mark.load()?.bytes ?: 0
                if (has > had) attempt = 0
                had = has
                val wait = retryWaits.getOrNull(attempt++) ?: throw e
                onStatus("${e.message}; trying again in ${wait / 1000} s ($attempt of ${retryWaits.size})")
                pause(wait, isCancelled)
            }
        }
    }

    /** One try of [download]. With [resume], false if RomM didn't answer with the rest of the very file [mark] is of. */
    private fun transfer(path: String, dest: File, expected: Long, mark: ResumeMark, resume: Boolean, isCancelled: () -> Boolean, onStart: () -> Unit, onBytes: (Long) -> Unit): Boolean {
        val held = mark.load()?.takeIf { resume && dest.isFile && dest.length() >= it.bytes }
        // A file that's all here still has its last byte asked for: that's how RomM says it's unchanged.
        var from = held?.let { if (expected > 0) minOf(it.bytes, expected - 1) else it.bytes } ?: 0
        val c = open("GET", path, auth = true)
        return hangingUp(c, isCancelled) {
            // Compressed on the way, its bytes couldn't be counted.
            c.setRequestProperty("Accept-Encoding", "identity")
            if (held != null && from > 0) {
                c.setRequestProperty("Range", "bytes=$from-")
                c.setRequestProperty("If-Range", held.validator)
            }
            val status = network { c.responseCode }
            // A weak ETag doesn't promise the same bytes, and neither does the date beside one.
            val etag = c.getHeaderField("ETag")
            val validator = if (etag != null) etag.takeIf { it.startsWith("\"") } else c.getHeaderField("Last-Modified")
            val length = c.contentLengthLong
            // The rest, to the end, of the same version: checked here too, as a proxy may not know If-Range.
            val whole = Regex("bytes (\\d+)-(\\d+)/(\\d+)").matchEntire(c.getHeaderField("Content-Range").orEmpty().trim())?.destructured?.let { (start, end, all) ->
                all.toLongOrNull()?.takeIf { start.toLongOrNull() == from && end.toLongOrNull() == it - 1 && (length < 0 || length == it - from) }
            }
            val continued = from > 0 && status == 206 && whole != null && validator == held?.validator
            if (status == 416 || (status == 206 && !continued)) {
                if (from == 0L) throw RommException(status, null)
                return@hangingUp false
            }
            if (status in 502..504) throw RommUnreachable("RomM is busy or down (HTTP $status)")
            if (status !in 200..299) throw RommException(status, detail(c.errorStream?.use { readSmall(it) }.orEmpty()))
            c.contentEncoding?.let { if (!it.equals("identity", true)) throw IOException("RomM sent the file in an unexpected format ($it)") }
            if (!continued) { mark.clear(); from = 0 }
            val total = if (continued) whole!! else length
            fun wrongSize(n: Long): Nothing {
                mark.clear()
                throw IOException("the download is $n bytes, expected $expected")
            }
            if (expected > 0 && total >= 0 && total != expected) wrongSize(total)
            dest.parentFile?.mkdirs()
            java.io.RandomAccessFile(dest, "rw").use { file ->
                // What's past the mark is written over, and cut off at the end: cut now, a finished file
                // being checked would be short of its mark if the app were killed here.
                if (from == 0L) file.setLength(0)
                file.seek(from)
                val out = java.io.FileOutputStream(file.fd).buffered(1 shl 20)
                var written = from
                var safe = from
                /** Only bytes flushed to the disk are marked, so a power cut can't leave a gap in what's carried on from. */
                fun checkpoint() {
                    out.flush()
                    file.fd.sync()
                    safe = written
                    if (validator != null && written > 0) mark.save(ResumeMark.Mark(written, validator))
                }
                onStart()
                onBytes(written)
                try {
                    val input = network { c.inputStream }
                    val buf = ByteArray(1 shl 20)
                    while (true) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                        val n = network { input.read(buf) }
                        if (n < 0) break
                        out.write(buf, 0, n)
                        written += n
                        onBytes(written)
                        // It needn't say how much it sends: not on and on till the device is full.
                        if (expected in 1 until written) wrongSize(written)
                        if (written - safe >= CHECKPOINT) { checkpoint(); needSpace(dest) }
                    }
                } catch (e: RommUnreachable) {
                    checkpoint()
                    throw e
                }
                // Hung up on, a file whose size isn't known could look finished.
                if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                out.flush()
                file.setLength(written)
                checkpoint()
                // A connection closed early can look just like the end.
                if (total >= 0 && written < total) throw RommUnreachable("the download stopped early ($written of $total bytes)")
                if (expected > 0 && written != expected) wrongSize(written)
            }
            true
        }
    }

    /** Runs [io], a step that only the network can fail. A certificate that's wrong stays wrong: that isn't tried again. */
    private inline fun <T> network(io: () -> T): T = try { io() } catch (e: IOException) {
        if (e is javax.net.ssl.SSLHandshakeException || e is javax.net.ssl.SSLPeerUnverifiedException) throw e
        throw RommUnreachable(
            when (e) {
                is java.net.UnknownHostException -> "RomM's server can't be found"
                is java.net.ConnectException -> "RomM's server refused the connection"
                is java.net.SocketTimeoutException -> "RomM's server didn't answer in time"
                else -> "the connection dropped"
            }, e,
        )
    }

    private fun download0(path: String, dest: File, expected: Long, isCancelled: () -> Boolean, onBytes: (Long) -> Unit) {
        val c = open("GET", path, auth = true)
        hangingUp(c, isCancelled) {
            val status = c.responseCode
            if (status !in 200..299) throw RommException(status, detail(c.errorStream?.use { readSmall(it) }.orEmpty()))
            receive(c, dest, expected, isCancelled, onBytes, max = maxSave, flushed = true)
        }
    }

    /** Writes the body of [c]'s answer, of at most [max] bytes, into [dest]. [flushed]: to the disk itself, so what it then replaces can't be lost to a power cut. */
    private fun receive(c: HttpURLConnection, dest: File, expected: Long, isCancelled: () -> Boolean, onBytes: (Long) -> Unit, max: Long = Long.MAX_VALUE, flushed: Boolean = false) {
        dest.parentFile?.mkdirs()
        val length = c.contentLengthLong
        if (length > max) throw IOException("RomM's file is too big (${length shr 20} MB)")
        var written = 0L
        var checked = 0L
        c.inputStream.use { input ->
            val file = dest.outputStream()
            file.buffered(1 shl 20).use { out ->
                val buf = ByteArray(1 shl 20)
                while (true) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                    val n = input.read(buf)
                    if (n < 0) break
                    if (written + n > max) throw IOException("RomM's file is too big (over ${max shr 20} MB)")
                    out.write(buf, 0, n)
                    written += n
                    onBytes(written)
                    if (written - checked >= CHECKPOINT) { checked = written; needSpace(dest) }
                }
                // Hung up on, one whose size isn't known could look finished.
                if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                if (flushed) { out.flush(); file.fd.sync() }
            }
        }
        // A connection closed early just looks like the end: check the size against what was promised.
        if (length >= 0 && written != length) throw IOException("the download stopped early (${written} of $length bytes)")
        if (expected > 0 && written != expected) throw IOException("the download is ${written} bytes, expected $expected")
    }

    /**
     * Uploads [file] into platform [platformId] as [name], in chunks RomM's chunked upload takes
     * (every chunk but the last ceil(total / count) bytes). Cancelled on the server if it fails.
     *
     * False when every chunk arrived but RomM's web server gave up waiting while RomM joined them
     * into one file (a 502-504 or no answer on `/complete`, as with tens of GB). RomM carries on
     * regardless, so the game usually turns up a few minutes later: the caller looks for it.
     *
     * With [romId] it goes into that ROM's folder instead, in its subfolder [folder] ("update"). An
     * older RomM would make a game of its own of it, so one is refused. RomM first makes a folder of a ROM that's a single file. One of the same name there is
     * never replaced: that's a [RommException] of 409.
     */
    fun upload(platformId: Int, file: File, name: String, romId: Int? = null, folder: String? = null, isCancelled: () -> Boolean = { false }, onStatus: (String) -> Unit = {}, overwrite: Boolean = false, onBytes: (Long) -> Unit = {}): Boolean {
        if (romId != null) heartbeat(isCancelled).let { if (!takesExtras(it)) throw java.io.IOException("Uploading extras needs RomM 5.3 or newer (this is $it)") }
        val total = file.length()
        val (count, chunk) = chunkLayout(total, CHUNK)
        val start = retrying(isCancelled, onStatus) {
            request(
                "POST", "api/roms/upload/start", json.encodeToString(UploadTarget(name, romId, folder, true.takeIf { overwrite })).toByteArray(), auth = true,
                headers = mapOf(
                    "x-upload-platform" to platformId.toString(),
                    "x-upload-filename" to asciiName(name),
                    "x-upload-total-size" to total.toString(),
                    "x-upload-total-chunks" to count.toString(),
                ),
                isCancelled = isCancelled,
            )
        }
        val id = json.decodeFromString<UploadStart>(start.text()).uploadId
        try {
            java.io.RandomAccessFile(file, "r").use { raf ->
                val buf = ByteArray(chunk.toInt().coerceAtLeast(1))
                for (i in 0 until count) {
                    if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                    val offset = i * chunk
                    val len = minOf(chunk, total - offset).toInt()
                    raf.seek(offset)
                    raf.readFully(buf, 0, len)
                    retrying(isCancelled, onStatus) {
                        request("PUT", "api/roms/upload/${segment(id)}", buf, auth = true, headers = mapOf("x-chunk-index" to i.toString()), length = len, isCancelled = isCancelled)
                    }
                    onBytes(offset + len)
                }
            }
            onStatus("RomM is assembling the file")
            var asked = false
            val done = runCatching { request("POST", "api/roms/upload/${segment(id)}/complete", ByteArray(0), auth = true, isCancelled = isCancelled) { asked = true } }
            val resp = done.getOrNull()
            // RomM claimed the upload and is still joining it: a cancel now would do nothing anyway.
            if (resp?.status in 502..504 || done.exceptionOrNull()?.let { it.cause is java.net.SocketTimeoutException || asked && it is java.util.concurrent.CancellationException } == true) return false
            done.getOrThrow().checked()
            return true
        } catch (e: Throwable) {
            // Not for long: a server that has stopped answering won't answer this either, and forgets the upload by itself.
            runCatching { request("POST", "api/roms/upload/${segment(id)}/cancel", ByteArray(0), auth = true, timeoutMs = minOf(readTimeoutMs, 10_000)) }
            throw e
        }
    }

    /** Whether RomM [version] can upload into a game's folder: from 5.3. One that isn't a number is a development build. */
    private fun takesExtras(version: String): Boolean {
        val (major, minor) = Regex("^v?(\\d+)\\.(\\d+)").find(version)?.destructured ?: return true
        return major.toInt() > 5 || (major.toInt() == 5 && minor.toInt() >= 3)
    }

    /**
     * Sends [send] until RomM takes it. A refusal (bad request, sign-in) won't change on a retry,
     * so it fails at once; a dropped connection or a busy server (502-504 while it joins another
     * big upload) gets [retryWaits] more tries, about two minutes in all.
     */
    private fun retrying(isCancelled: () -> Boolean, onStatus: (String) -> Unit, send: () -> Resp): Resp {
        var attempt = 0
        while (true) {
            val r = runCatching(send)
            (r.exceptionOrNull() as? ServerUnproven)?.let { throw it }
            val resp = r.getOrNull()
            if (resp != null && resp.status in 200..299) return resp
            if (resp != null && resp.status in 400..499) resp.checked()
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
            val wait = retryWaits.getOrNull(attempt++) ?: throw r.exceptionOrNull() ?: RommException(resp!!.status, detail(resp.text()))
            val why = resp?.let { if (it.status in 502..504) "RomM is busy" else "RomM had a problem (error ${it.status})" } ?: "the connection dropped"
            onStatus("$why; trying again in ${wait / 1000} s ($attempt of ${retryWaits.size})")
            pause(wait, isCancelled)
        }
    }

    private fun pause(ms: Long, isCancelled: () -> Boolean) {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
            Thread.sleep(minOf(500L, until - System.currentTimeMillis()).coerceAtLeast(1))
        }
    }

    /**
     * Asks RomM to quick-scan [platformIds] so uploads show up, and waits up to [maxWaitMs] for
     * it. Needs the tasks.run scope (admins). Returns a note for the user when it couldn't be
     * started or didn't finish, else null.
     */
    fun scan(platformIds: Collection<Int>, maxWaitMs: Long = 180_000, isCancelled: () -> Boolean = { false }, sleep: (Long) -> Unit = Thread::sleep): String? {
        if (platformIds.isEmpty()) return null
        val r = runCatching { request("POST", "api/tasks/scan", json.encodeToString(ScanPayload(platforms = platformIds.toList())).toByteArray(), auth = true, isCancelled = isCancelled) }
            .getOrElse { return if (isCancelled()) STILL_SCANNING else "Couldn't start a scan (${it.message}). Scan in RomM to see new games" }
        if (r.status !in 200..299) return "Couldn't start a scan (HTTP ${r.status}). Scan in RomM to see new games"
        var task = runCatching { json.decodeFromString<TaskStatus>(r.text()) }.getOrNull() ?: return null
        val deadline = System.currentTimeMillis() + maxWaitMs
        while (task.status !in DONE && System.currentTimeMillis() < deadline && !isCancelled()) {
            sleep(2000)
            task = runCatching { json.decodeFromString<TaskStatus>(request("GET", "api/tasks/${segment(task.taskId)}", null, auth = true, isCancelled = isCancelled).checked().text()) }.getOrDefault(task)
        }
        return when (task.status) {
            "finished" -> null
            in DONE -> "Scan ${task.status}. Scan in RomM to see new games"
            else -> STILL_SCANNING
        }
    }

    // ------------------------------------------------------------------ compression

    /** How RomM is set up to convert its games, or null for a RomM that can't. */
    fun conversion(): RommConversion? {
        val c = get<ConversionConfig>("api/config")
        val targets = c.targets ?: return null
        return RommConversion(get<HeartbeatDetails>("api/heartbeat", auth = false).converto.enabled, c.writable, c.converto.formats, targets)
    }

    /**
     * Has RomM keep platforms' games in the formats of [changes], by slug, from its next conversion on, or
     * leave them as they are for null. The other platforms' formats and settings stay as they are now. Needs platforms.write.
     */
    fun setFormats(changes: Map<String, String?>) {
        val now = get<ConversionConfig>("api/config")
        if (!now.writable) throw IOException("Can't save: RomM's config.yml is missing or read-only")
        val formats = (now.converto.formats + changes).mapNotNull { (slug, f) -> f?.let { slug to it } }.toMap()
        send("PUT", "api/config/converto_settings", json.encodeToString(ConvertoSettings(now.converto.downloads, now.converto.cacheGb, formats)), auth = true)
    }

    /**
     * Has RomM convert platform [platformId]'s matched games to its format, replacing the originals. It
     * works on by itself; [task] says how far it is. One at a time: fails with a [RommException] of 409
     * while another conversion is under way. Needs tasks.run.
     */
    fun convert(platformId: Int): RommTask =
        json.decodeFromString<TaskState>(send("POST", "api/tasks/run/convert_library", json.encodeToString(mapOf("platform_id" to platformId)), auth = true).text()).shown()

    /** How task [id] stands; fails with a [RommException] of 404 once RomM has forgotten it. */
    fun task(id: String): RommTask = get<TaskState>("api/tasks/${segment(id)}").shown()

    // ------------------------------------------------------------------ notes, metadata, patches

    /** Which metadata sources RomM has set up, and which patches it can apply. */
    fun server(): RommServer {
        val h = get<HeartbeatDetails>("api/heartbeat", auth = false)
        val types = (h.patcher["SUPPORTED_EXTENSIONS"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.lowercase() }
        return RommServer(h.system.version, MetadataSources.setUp(h.sources), types.orEmpty())
    }

    /** What RomM says of itself and its library, as far as the user may see it; with [matches], also how many games each metadata source knew and where they're from. */
    fun about(matches: Boolean = false): RommAbout {
        val from = System.nanoTime()
        val h = get<HeartbeatDetails>("api/heartbeat", auth = false)
        val millis = (System.nanoTime() - from) / 1_000_000
        val s = get<Stats>("api/stats" + if (matches) "?include_platform_stats=true" else "")
        fun task(key: String) = (h.tasks[key] as? JsonPrimitive)?.contentOrNull
        return RommAbout(
            h.system.version, millis, s.platforms, s.roms, s.saves, s.states, s.screenshots, s.bytes,
            MetadataSources.setUp(h.sources), h.converto.enabled, task("SCHEDULED_RESCAN_CRON")?.takeIf { task("ENABLE_SCHEDULED_RESCAN") == "true" },
            s.coverage?.takeIf { matches }?.values?.flatten()?.groupBy({ it.source }, { it.matched })?.mapValues { it.value.sum() },
            s.coverage?.takeIf { matches }?.let { c -> byId(c).mapValues { (_, l) -> l.map { it.source to it.matched } } },
            s.regions?.takeIf { matches }?.let { c -> byId(c).mapValues { (_, l) -> l.map { it.region to it.count } } },
        )
    }

    private fun <T> byId(all: Map<String, T>): Map<Int, T> = all.entries.mapNotNull { (id, v) -> id.toIntOrNull()?.let { it to v } }.toMap()

    // ------------------------------------------------------------------ logs, play time

    /** The last [limit] lines of RomM's log, the oldest first; it keeps 1000. Needs logs.read, and fails with a [RommException] of 404 where the viewer is turned off. */
    fun logs(limit: Int = 1000): List<RommLog> = get("api/logs?limit=$limit")

    /** RomM's audit log, newest first: everyone's for an admin, else the user's own. The next page starts after [offset], with the [maxId] the first came with. */
    fun events(filter: EventFilter, limit: Int = 200, offset: Int = 0, maxId: Long? = null): RommEvents = get(
        "api/audit-events?" + listOfNotNull(
            "limit=$limit", "offset=$offset", maxId?.let { "max_id=$it" }, filter.actor?.let { "actor_id=$it" }, filter.category?.let { "category=${segment(it)}" },
            filter.search.trim().takeIf { it.isNotEmpty() }?.let { "search=${segment(it)}" }, filter.since?.let { "since=${segment(it)}" },
        ).joinToString("&"),
    )

    /** Has RomM keep when games were played, up to 100 sessions at once, as played on [deviceId]. Needs roms.user.write. */
    fun addPlays(plays: List<RommPlay>, deviceId: String?): List<RommPlayTaken> =
        json.decodeFromString<RommPlaysTaken>(send("POST", "api/play-sessions", json.encodeToString(RommPlays(deviceId, plays)), auth = true).text()).results

    /** Adds [file], a picture, to the user's own screenshots of ROM [romId], under its name. Needs assets.write. */
    fun addScreenshot(romId: Int, file: File) { multipart("POST", "api/screenshots?rom_id=$romId", listOf("screenshotFile" to file)) }

    /** Shows the user's own screenshot [id] to everyone on this RomM, or to them alone. Needs assets.write, as does deleting one. */
    fun shareScreenshot(id: Int, public: Boolean) { send("PUT", "api/screenshots/$id", json.encodeToString(ScreenshotPayload(public)), auth = true) }

    fun deleteScreenshot(id: Int) { request("DELETE", "api/screenshots/$id", null, auth = true).checked() }

    /** The user's screenshots of ROM [romId] and those others made public, newest first. RomM has no list of every game's. */
    fun screenshots(romId: Int): List<RommScreenshot> = get<RomScreenshots>("api/roms/$romId").all.filterNot { it.missing }.sortedByDescending { it.createdAt }

    /** Downloads screenshot [id]. Unlike covers, RomM gives these only to those who may see them. */
    fun screenshot(id: Int): ByteArray = picture(open("GET", "api/screenshots/$id/content", auth = true).apply { setRequestProperty("Accept", "image/*") }).second

    /** The user's notes on ROM [romId], and those others made public. */
    fun notes(romId: Int): List<RommNote> = get("api/roms/$romId/notes")

    /** Adds a note. Needs roms.user.write, as do changing and deleting one. */
    fun addNote(romId: Int, title: String, content: String, public: Boolean): RommNote =
        json.decodeFromString(send("POST", "api/roms/$romId/notes", json.encodeToString(NotePayload(title, content, public)), auth = true).text())

    fun updateNote(romId: Int, noteId: Int, title: String, content: String, public: Boolean): RommNote =
        json.decodeFromString(send("PUT", "api/roms/$romId/notes/$noteId", json.encodeToString(NotePayload(title, content, public)), auth = true).text())

    fun deleteNote(romId: Int, noteId: Int) { request("DELETE", "api/roms/$romId/notes/$noteId", null, auth = true).checked() }

    /** Asks RomM's metadata sources for games called [term], or with the id [term] ([byId]), on ROM [romId]'s platform. */
    fun searchMatches(romId: Int, term: String, byId: Boolean): List<RommMatch> =
        get("api/search/roms?rom_id=$romId&search_term=${segment(term)}&search_by=${if (byId) "id" else "name"}")

    /**
     * Matches ROM [romId] with [match], as RomM's web UI does: RomM fetches its details from every source
     * that knows it, forgets those of the sources that don't, and downloads [cover]. The file keeps its name.
     */
    fun matchRom(romId: Int, match: RommMatch, cover: String?): RommRom {
        val fields = buildList {
            add("name" to match.name)
            // Left out, RomM takes the source's own.
            if (match.summary.isNotBlank()) add("summary" to match.summary)
            // An empty one clears what an earlier match left.
            match.ids.forEach { (source, id) -> add("${source}_id" to id.orEmpty()) }
            // IGDB's search gives small covers; the same address has them whole.
            cover?.takeIf { it.isNotBlank() }?.let { add("url_cover" to it.replace("t_cover_big", "t_1080p")) }
        }
        return json.decodeFromString(multipart("PUT", "api/roms/$romId", emptyList(), fields))
    }

    /** The order RomM tries its metadata sources in. */
    fun scanOrder(): ScanOrder = ScanOrder(get("api/config"))

    /**
     * Changes that order from [was] to [details] and [artwork], leaving the rest of RomM's scan settings
     * as they are now. Refuses if it was changed elsewhere since. Needs platforms.write.
     */
    fun setScanOrder(was: ScanOrder, details: List<String>, artwork: List<String>): ScanOrder {
        val now = scanOrder()
        if (!now.writable) throw IOException("Can't save: RomM's config.yml is missing or read-only")
        if (now.details != was.details || now.artwork != was.artwork) throw IOException("The order changed on RomM. Reload first.")
        send("PUT", "api/config/scan", now.payload(details, artwork).toString(), auth = true)
        return scanOrder()
    }

    /** ROM [romId]'s files, as patching needs to know them. */
    fun patchFiles(romId: Int): List<PatchFile> = get<PatchFiles>("api/roms/$romId").files

    /**
     * Has RomM apply [patch] to its file [fileId] (to [member] in it, for a zip) and downloads the
     * result into [dest]; RomM keeps neither. False if the patch says it's for another file than
     * this one, which RomM applies it to all the same. RomM answers only once it's done, so [onSize]
     * gets the result's size (-1 if unknown) after a wait.
     */
    fun patch(
        fileId: Int, patch: PatchSource, member: String?, dest: File,
        isCancelled: () -> Boolean = { false }, onSize: (Long) -> Unit = {}, onBytes: (Long) -> Unit = {},
    ): Boolean {
        val fields = listOfNotNull(patch.fileId?.let { "patch_file_id" to it.toString() }, member?.let { "archive_member_name" to it })
        val c = open("POST", "api/roms/$fileId/patch", auth = true)
        c.readTimeout = maxOf(readTimeoutMs, PATCH_TIMEOUT_MS)
        return hangingUp(c, isCancelled) {
            sendForm(c, listOfNotNull(patch.file?.let { "patch_file" to it }), fields)
            val status = try { c.responseCode } catch (e: java.net.SocketTimeoutException) { throw IOException("RomM didn't finish patching in time", e) }
            if (status !in 200..299) throw RommException(status, detail(c.errorStream?.use { readSmall(it) }.orEmpty()))
            onSize(c.contentLengthLong)
            receive(c, dest, -1, isCancelled, onBytes)
            !c.getHeaderField("X-Patch-Validated").equals("false", true)
        }
    }

    /**
     * Runs [block], which uses [c], hanging up as soon as it's cancelled: with nothing coming or
     * going, it couldn't look for itself until the connection times out. Not any more once [block]
     * has called what it's given.
     */
    private fun <T> hangingUp(c: HttpURLConnection, isCancelled: () -> Boolean, block: (letFinish: () -> Unit) -> T): T {
        val done = java.util.concurrent.atomic.AtomicBoolean()
        val watch = Thread {
            while (!done.get()) {
                // Again until it's over: hanging up before the connection is made does nothing.
                if (isCancelled()) runCatching { c.disconnect() }
                try { Thread.sleep(300) } catch (_: InterruptedException) { break }
            }
        }.apply { isDaemon = true }
        try {
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
            watch.start()
            return block { done.set(true) }
        } catch (e: Exception) {
            // Hung up on, a connection can fail in more ways than an IOException.
            if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
            throw e
        } finally {
            done.set(true)
            watch.interrupt()
            c.disconnect()
        }
    }

    // ------------------------------------------------------------------ firmware

    /** The firmware (BIOS files and such) RomM has for platform [platformId]. Needs firmware.read. */
    fun firmware(platformId: Int): List<RommFirmware> = get("api/firmware?platform_id=$platformId")

    /** Downloads firmware [f] into [dest], as [download] does a ROM file. */
    fun downloadFirmware(
        f: RommFirmware, dest: File, mark: ResumeMark,
        isCancelled: () -> Boolean = { false }, onStatus: (String?) -> Unit = {}, onBytes: (Long) -> Unit = {},
    ) = resumable("api/firmware/${f.id}/content/${segment(f.fileName)}", dest, f.size, mark, isCancelled, onStatus, onBytes)

    /**
     * Uploads [file] as firmware of platform [platformId], under its own name. RomM replaces what it
     * has of that name without a word, so the caller looks first. Needs firmware.write.
     */
    fun uploadFirmware(platformId: Int, file: File, isCancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {}) {
        val r: FirmwareAdded = json.decodeFromString(multipart("POST", "api/firmware?platform_id=$platformId", listOf("files" to file), isCancelled = isCancelled, onBytes = onBytes))
        if (r.uploaded < 1) throw IOException("RomM didn't take ${file.name}")
    }

    // ------------------------------------------------------------------ saves

    /** Registers this device with RomM (or finds it again), for Save Sync. */
    fun registerDevice(name: String, version: String): String =
        json.decodeFromString<DeviceCreated>(send("POST", "api/devices", json.encodeToString(DeviceCreate(name, clientVersion = version, hostname = name)), auth = true).text()).deviceId

    fun devices(): List<RommDevice> = get("api/devices")

    fun enableSync(deviceId: String) {
        send("PUT", "api/devices/${segment(deviceId)}", json.encodeToString(DeviceUpdate(true)), auth = true)
    }

    fun negotiate(deviceId: String?, saves: List<ClientSave>, romIds: List<Int>?, emulators: List<String>?): Negotiation =
        json.decodeFromString(send("POST", "api/sync/negotiate", json.encodeToString(Negotiate(deviceId, saves, romIds, emulators)), auth = true).text())

    fun completeSession(sessionId: Int, completed: Int, failed: Int) {
        send("POST", "api/sync/sessions/$sessionId/complete", json.encodeToString(SessionComplete(completed, failed)), auth = true)
    }

    fun saves(romId: Int): List<RommSave> = get("api/saves?rom_id=$romId")

    /** Every save the user has. */
    fun saves(): List<RommSave> = get("api/saves")

    /**
     * Uploads [file] as a save of ROM [romId]. RomM keeps each upload as a version; [overwrite]
     * replaces its latest instead of refusing (409) when that changed since this device's last sync.
     */
    fun uploadSave(
        romId: Int, file: File, emulator: String?, slot: String?, deviceId: String?, contentHash: String?,
        sessionId: Int?, overwrite: Boolean, isCancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {},
    ): RommSave {
        val q = buildList {
            add("rom_id=$romId")
            emulator?.let { add("emulator=${segment(it)}") }
            slot?.let { add("slot=${segment(it)}") }
            deviceId?.let { add("device_id=${segment(it)}") }
            contentHash?.let { add("content_hash=${segment(it)}") }
            sessionId?.let { add("session_id=$it") }
            add("overwrite=$overwrite")
        }.joinToString("&")
        return json.decodeFromString(multipart("POST", "api/saves?$q", listOf("saveFile" to file), isCancelled = isCancelled, onBytes = onBytes))
    }

    /** The user's save states of the ROMs [romIds] (all of them when null). */
    fun states(romIds: Collection<Int>? = null): List<RommState> {
        // One game's are asked for alone; a RomM that doesn't know to gives all.
        val all = get<List<RommState>>("api/states" + (romIds?.distinct()?.singleOrNull()?.let { "?rom_id=$it" } ?: ""))
        return if (romIds == null) all else romIds.toSet().let { ids -> all.filter { it.romId in ids } }
    }

    /** Uploads [file] as a new save state of ROM [romId], with RetroArch's [screenshot] of it if there is one, called [name] there. RomM keeps one per name, whichever emulator's: it replaces one it has. */
    fun uploadState(romId: Int, file: File, emulator: String?, deviceId: String?, screenshot: File? = null, name: String = file.name, isCancelled: () -> Boolean = { false }): RommState {
        val q = listOfNotNull("rom_id=$romId", emulator?.let { "emulator=${segment(it)}" }, deviceId?.let { "device_id=${segment(it)}" }).joinToString("&")
        return json.decodeFromString(multipart("POST", "api/states?$q", listOfNotNull("stateFile" to file, screenshot?.let { "screenshotFile" to it }), names = stateNames(name), isCancelled = isCancelled))
    }

    /** Replaces save state [stateId]'s file with [file]. RomM keeps its name, [name], by which it also finds the [screenshot]. */
    fun updateState(stateId: Int, file: File, deviceId: String?, screenshot: File? = null, name: String = file.name, isCancelled: () -> Boolean = { false }): RommState {
        val q = deviceId?.let { "?device_id=${segment(it)}" }.orEmpty()
        return json.decodeFromString(multipart("PUT", "api/states/$stateId$q", listOfNotNull("stateFile" to file, screenshot?.let { "screenshotFile" to it }), names = stateNames(name), isCancelled = isCancelled))
    }

    private fun stateNames(name: String) = mapOf("stateFile" to name, "screenshotFile" to "$name.png")

    /** Downloads save state [stateId] into [dest] (replacing it). */
    fun downloadState(stateId: Int, dest: File, isCancelled: () -> Boolean = { false }) = download0("api/states/$stateId/content", dest, -1, isCancelled, {})

    /** Sends [parts] (form field to file, under its own name or that in [names]) and [fields] as multipart/form-data. Returns the answer's text. */
    private fun multipart(
        method: String, path: String, parts: List<Pair<String, File>>, fields: List<Pair<String, String>> = emptyList(), names: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {},
    ): String {
        val c = open(method, path, auth = true)
        return hangingUp(c, isCancelled) { letFinish ->
            sendForm(c, parts, fields, names, isCancelled, onBytes)
            // RomM has all of it now, and may be keeping it: what it says of that has to be known.
            letFinish()
            val status = c.responseCode
            val text = (if (status in 200..299) c.inputStream else c.errorStream)?.use { readSmall(it) }.orEmpty()
            if (status !in 200..299) throw RommException(status, detail(text))
            text
        }
    }

    /** Writes a multipart/form-data body to [c], [parts] streamed from their files. [onBytes] gets how much of those is sent. */
    private fun sendForm(
        c: HttpURLConnection, parts: List<Pair<String, File>>, fields: List<Pair<String, String>>, names: Map<String, String> = emptyMap(),
        isCancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {},
    ) {
        val boundary = "----romm" + java.util.UUID.randomUUID().toString().replace("-", "")
        fun safe(n: String) = n.map { if (it == '"' || it == '\\' || it.code < 0x20) '_' else it }.joinToString("")
        val plain = fields.joinToString("") { (name, value) -> "--$boundary\r\nContent-Disposition: form-data; name=\"$name\"\r\n\r\n$value\r\n" }.toByteArray()
        val heads = parts.map { (field, f) ->
            ("--$boundary\r\nContent-Disposition: form-data; name=\"$field\"; filename=\"${safe(names[field] ?: f.name)}\"\r\n" +
                "Content-Type: application/octet-stream\r\n\r\n").toByteArray()
        }
        val sep = "\r\n".toByteArray()
        val tail = "--$boundary--\r\n".toByteArray()
        // Streamed from the files: a memory card save or a disc game's state can be tens of MB.
        c.doOutput = true
        c.setRequestProperty("Content-Type", "multipart/form-data; boundary=$boundary")
        c.setFixedLengthStreamingMode(plain.size + parts.indices.sumOf { heads[it].size + parts[it].second.length() + sep.size } + tail.size)
        var sent = 0L
        val buf = ByteArray(1 shl 16)
        c.outputStream.use { out ->
            out.write(plain)
            parts.forEachIndexed { i, (_, f) ->
                out.write(heads[i])
                f.inputStream().use { input ->
                    while (true) {
                        if (isCancelled()) throw java.util.concurrent.CancellationException("Cancelled")
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        sent += n
                        onBytes(sent)
                    }
                }
                out.write(sep)
            }
            out.write(tail)
        }
    }

    /**
     * Downloads save [saveId] into [dest] (replacing it), checking its size if RomM says it. RomM
     * would count [deviceId] as having it from the moment it's asked for; it's told not to, as only
     * [confirmDownloaded] says that it's in place.
     */
    fun downloadSave(saveId: Int, deviceId: String?, sessionId: Int?, dest: File, isCancelled: () -> Boolean = { false }, onBytes: (Long) -> Unit = {}) {
        // Not synced until confirmed, for a device RomM knows by the token alone as well.
        val q = listOfNotNull(deviceId?.let { "device_id=${segment(it)}" }, "optimistic=false", sessionId?.let { "session_id=$it" }).joinToString("&")
        download0("api/saves/$saveId/content?$q", dest, -1, isCancelled, onBytes)
    }

    fun confirmDownloaded(saveId: Int, deviceId: String, contentHash: String?) {
        send("POST", "api/saves/$saveId/downloaded", json.encodeToString(ConfirmDownload(deviceId, contentHash)), auth = true)
    }

    // ------------------------------------------------------------------ plumbing

    private class Resp(val status: Int, val body: ByteArray) {
        fun text() = String(body, Charsets.UTF_8)
    }

    private fun Resp.checked(): Resp {
        if (status !in 200..299) throw RommException(status, detail(text()))
        return this
    }

    private inline fun <reified T> get(path: String, auth: Boolean = true): T =
        json.decodeFromString(request("GET", path, null, auth).checked().text())

    private fun send(method: String, path: String, body: String, auth: Boolean): Resp =
        request(method, path, body.toByteArray(), auth).checked()

    private fun open(method: String, path: String, auth: Boolean): HttpURLConnection {
        if (auth && !token.isNullOrBlank()) beforeToken()
        val c = URI(base + path).toURL().openConnection() as HttpURLConnection
        c.connectTimeout = 15_000
        c.readTimeout = readTimeoutMs
        c.requestMethod = method
        // A redirect would take the token along to wherever it points; RomM doesn't need any.
        c.instanceFollowRedirects = false
        c.setRequestProperty("User-Agent", userAgent)
        c.setRequestProperty("Accept", "application/json")
        if (auth && !token.isNullOrBlank()) c.setRequestProperty("Authorization", "Bearer $token")
        return c
    }

    private fun request(method: String, path: String, body: ByteArray?, auth: Boolean, headers: Map<String, String> = emptyMap(), length: Int = body?.size ?: 0, timeoutMs: Int = readTimeoutMs, isCancelled: (() -> Boolean)? = null, onAsk: () -> Unit = {}): Resp {
        val c = open(method, path, auth)
        c.connectTimeout = minOf(c.connectTimeout, timeoutMs)
        c.readTimeout = timeoutMs
        // Watching for a cancel takes a thread of its own, so only where there may be one.
        return if (isCancelled == null) exchange(c, body, headers, length) else hangingUp(c, isCancelled) { onAsk(); exchange(c, body, headers, length) }
    }

    private fun exchange(c: HttpURLConnection, body: ByteArray?, headers: Map<String, String>, length: Int): Resp {
        try {
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (body != null) {
                c.doOutput = true
                val octets = headers.containsKey("x-chunk-index")
                if (!headers.containsKey("Content-Type")) c.setRequestProperty("Content-Type", if (octets) "application/octet-stream" else "application/json")
                c.setFixedLengthStreamingMode(length)
                c.outputStream.use { it.write(body, 0, length) }
            }
            val status = c.responseCode
            val stream = if (status in 200..299) c.inputStream else c.errorStream
            return Resp(status, stream?.use { readBytes(it) } ?: ByteArray(0))
        } catch (e: java.net.UnknownHostException) {
            throw IOException("RomM's server can't be found (${e.message})")
        } catch (e: java.net.ConnectException) {
            throw IOException("RomM's server refused the connection")
        } catch (e: java.net.SocketTimeoutException) {
            // With its cause: [upload] tells a slow join from other failures by it.
            throw IOException("RomM's server didn't answer in time", e)
        } finally {
            c.disconnect()
        }
    }

    private fun readSmall(input: InputStream): String = String(readBytes(input), Charsets.UTF_8)

    /** Reads an API answer, refusing anything implausibly big for JSON. */
    private fun readBytes(input: InputStream, max: Int = MAX_JSON): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(1 shl 16)
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            if (out.size() + n > max) throw IOException("RomM's answer was too big")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }

    companion object {
        // Defaults are sent (a device's "client", a scan's "type"); nulls aren't.
        private val json = Json { ignoreUnknownKeys = true; explicitNulls = false; coerceInputValues = true; encodeDefaults = true }
        /** [scan]'s note when RomM is taking long over it: nothing to do but wait. */
        const val STILL_SCANNING = "RomM is still scanning; the new games show up once it's done"
        private val DONE = setOf("finished", "failed", "stopped", "canceled")
        private const val CHUNK = 8L * 1024 * 1024
        /** How often a download is flushed and marked: the most an app killed part way fetches again. */
        private const val CHECKPOINT = 16L * 1024 * 1024
        private const val MAX_JSON = 64 shl 20
        /** RomM gives a patch two minutes by itself, and may have others to do first. */
        private const val PATCH_TIMEOUT_MS = 6 * 60_000
        private const val MAX_IMAGE = 32 shl 20
        /** More than any save, and than the biggest emulators' states. */
        private const val MAX_SAVE = 2L shl 30
        private const val MAX_ROMS = 500_000
        /** Left free on the device whatever a server sends. */
        private const val SPARE = 64L shl 20

        /** Stops a download that would fill the device up. A file system that doesn't say how much is free gives 0. */
        internal fun needSpace(at: File) {
            if (at.parentFile.let { it?.usableSpace ?: 0L } in 1 until SPARE) throw IOException("the device is almost full")
        }
        val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
        private val ICON_TYPES = setOf("image/x-icon", "image/vnd.microsoft.icon", "image/ico", "image/png", "application/octet-stream")

        /** Percent-encodes [s] for a URL, leaving letters, digits, "-._~" and the characters in [keep]. */
        private fun encode(s: String, keep: String = ""): String {
            val sb = StringBuilder()
            for (byte in s.toByteArray(Charsets.UTF_8)) {
                val c = (byte.toInt() and 0xff).toChar()
                if (c.isLetterOrDigit() && c.code < 128 || c in "-._~" || c in keep) sb.append(c)
                else sb.append('%').append("%02X".format(byte.toInt() and 0xff))
            }
            return sb.toString()
        }

        /** What the app asks RomM for: reading the library, uploading to it, and asking for scans. */
        val SCOPES = listOf("me.read", "roms.read", "roms.write", "platforms.read", "platforms.write", "assets.read", "assets.write", "devices.read", "devices.write", "tasks.run")

        /** "romm.local:8080" becomes "http://romm.local:8080/". Only http and https. */
        fun normalize(input: String): String {
            var url = input.trim()
            require(url.isNotEmpty()) { "Enter RomM's address" }
            if (!url.contains("://")) url = "http://$url"
            val uri = runCatching { URI(url) }.getOrNull()
            require(uri != null && (uri.scheme.equals("http", true) || uri.scheme.equals("https", true)) && !uri.host.isNullOrEmpty()) { "Not a web address: $input" }
            require(uri.userInfo == null && uri.query == null && uri.fragment == null) { "The address can't contain a user, query or #: $input" }
            return if (url.endsWith("/")) url else "$url/"
        }

        fun detail(body: String): String? = runCatching {
            Json.parseToJsonElement(body).jsonObject["detail"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()

        /** RomM's chunked upload wants every chunk but the last to be exactly ceil(total / count) bytes. */
        fun chunkLayout(total: Long, preferred: Long): Pair<Int, Long> {
            if (total <= 0) return 0 to 0L
            val count = ((total + preferred - 1) / preferred).toInt()
            return count to (total + count - 1) / count
        }

        /** A header holds Latin-1 only; the real name goes in the body. */
        fun asciiName(name: String): String =
            Normalizer.normalize(name, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "").map { if (it.code in 0x20..0x7e) it else '_' }.joinToString("")

        private fun segment(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    }
}
