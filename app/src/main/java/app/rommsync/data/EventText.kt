package app.rommsync.data

import app.rommsync.romm.MetadataSources
import app.rommsync.romm.RommEvent
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** RomM's kinds of events, with what its web UI calls them. */
val EVENT_KINDS = listOf(
    "consumption" to "Plays and downloads", "library" to "Library", "collections" to "Collections", "operations" to "Scans and tasks", "security" to "Accounts and security",
)

/** What event [e] was, and more on it if there's any, in the words of RomM's web UI. One it doesn't know is shown by its name. */
fun eventText(e: RommEvent): Pair<String, String?> {
    val d = e.data
    fun str(key: String) = (d[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    fun num(key: String) = (d[key] as? JsonPrimitive)?.longOrNull
    fun list(key: String) = (d[key] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    fun part(key: String, of: String) = ((d[key] as? JsonObject)?.get(of) as? JsonPrimitive)?.contentOrNull.orEmpty()
    fun and(vararg parts: String?) = parts.filterNotNull().filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null }
    fun games(n: Long) = if (n == 1L) "1 game" else "$n games"
    val size = num("size_bytes")?.takeIf { it > 0 }?.let { app.rommsync.roms.Sizes.format(it) }
    val target = e.targetName ?: e.targetId?.let { "#$it" }.orEmpty()
    val changed = list("changed").takeIf { it.isNotEmpty() }?.let { l -> "Changed: " + l.joinToString(", ") { FIELDS[it] ?: it.replace('_', ' ') } }
    val renamed = if (d["name"] is JsonObject) "${part("name", "from")} → ${part("name", "to")}" else null
    val fromDisk = if ((d["deleted_from_fs"] as? JsonPrimitive)?.contentOrNull == "true") "Also deleted from disk" else null
    val file = and(str("file_name"), size)
    val count = num("count") ?: 0
    val who = part("from", "name").ifEmpty { "#" + part("from", "id") }
    val sources = (d["providers"] as? JsonObject)?.keys?.joinToString(", ") { MetadataSources.name(it.removeSuffix("_id")) }
    return when (e.action) {
        "rom.download" -> "Downloaded $target" to file
        "rom.bulk_download" -> (if (e.targetType != null) "Downloaded ${games(count)} from $target" else "Downloaded ${games(count)}") to null
        "rom.player_load" -> "Loaded $target into a player" to file
        "rom.play" -> "Played $target" to num("duration_ms")?.let { playedText(it) }
        "rom.upload" -> "Uploaded ${str("file_name").orEmpty()} to $target" to size
        "rom.create" -> "Added $target" to null
        "rom.edit" -> "Edited $target" to and(changed, renamed)
        "rom.match" -> "Matched $target" to sources
        "rom.unmatch" -> "Unmatched $target" to sources
        "rom.delete" -> "Deleted $target" to and(str("platform"), fromDisk)
        "rom.file_delete" -> "Deleted a file of $target" to str("file_name")
        "rom.lock" -> ((if ((d["locked"] as? JsonPrimitive)?.contentOrNull == "true") "Locked" else "Unlocked") + " fields on ${games(count)}" + if (e.targetType != null) " in $target" else "") to
            list("fields").joinToString(", ") { f -> f.removePrefix("url_").let { FIELDS[it] ?: it.replace('_', ' ') } }.ifEmpty { null }
        "platform.create" -> "Added the platform $target" to null
        "platform.edit" -> "Edited the platform $target" to and(changed, renamed)
        "platform.delete" -> "Deleted the platform $target" to null
        "firmware.upload" -> "Uploaded firmware for $target" to list("file_names").joinToString(", ").ifEmpty { null }
        "firmware.delete" -> "Deleted the firmware $target" to fromDisk
        "config.update" -> "Changed the ${CONFIG[str("setting")] ?: str("setting")?.replace('_', ' ') ?: "configuration"}" to listOfNotNull(str("fs_slug"), str("slug"), str("value")).joinToString(" → ").ifEmpty { null }
        "collection.create" -> "Created the collection $target" to null
        "collection.edit" -> "Edited the collection $target" to and(changed, num("added")?.takeIf { it > 0 }?.let { "${games(it)} added" }, num("removed")?.takeIf { it > 0 }?.let { "${games(it)} removed" })
        "collection.delete" -> "Deleted the collection $target" to null
        "collection.add_roms" -> "Added ${games(count)} to $target" to null
        "collection.remove_roms" -> "Removed ${games(count)} from $target" to null
        "smart_collection.create" -> "Created the smart collection $target" to null
        "smart_collection.edit" -> "Edited the smart collection $target" to null
        "smart_collection.delete" -> "Deleted the smart collection $target" to null
        "scan.start" -> "Started a scan" to null
        "scan.finish" -> {
            val new = num("new_roms") ?: 0
            if (str("status") == "failed") "A scan failed" to str("error")
            else (if (str("status") == "stopped") "A scan was stopped" else "Finished a scan") to if (new == 0L) "No new games" else "$new new ${if (new == 1L) "game" else "games"}"
        }
        "scan.stop" -> "Stopped the scan" to null
        "task.run" -> "Ran the task $target" to null
        "auth.login" -> "Signed in" to null
        "auth.login_failed" -> (str("username")?.let { "Failed to sign in as $it" } ?: "Failed to sign in with an unknown username") to
            when (str("reason")) { null -> null; "credentials" -> "Wrong username or password"; "disabled" -> "Account disabled"; else -> str("reason") }
        "auth.password_reset_request" -> "Requested a password reset for $target" to null
        "auth.password_reset" -> "Reset the password of $target" to null
        "user.create" -> "Created the user $target" to null
        "user.register" -> "Signed up" to null
        "user.edit" -> "Edited the user $target" to and(changed, if (d["role"] is JsonObject) "Role: ${part("role", "from")} → ${part("role", "to")}" else null)
        "user.ra_login_set" -> "Stored a RetroAchievements login for $target" to null
        "user.ra_login_clear" -> "Cleared the stored RetroAchievements login of $target" to null
        "user.delete" -> "Deleted the user $target" to null
        "user.permissions_edit" -> "Changed the permissions of $target" to str("group")
        "permission_group.create" -> "Created the permission group $target" to null
        "permission_group.edit" -> "Edited the permission group $target" to null
        "permission_group.delete" -> "Deleted the permission group $target" to null
        "visibility.hide" -> "Hid $target from $who" to null
        "visibility.unhide" -> "Showed $target to $who again" to null
        "client_token.create" -> "Created the API token $target" to null
        "client_token.edit" -> "Edited the API token $target" to null
        "client_token.regenerate" -> "Regenerated the API token $target" to null
        "client_token.revoke" -> "Revoked the API token $target" to null
        "device.approve" -> "Paired the device $target" to str("client")
        else -> listOf(e.action, target).filter { it.isNotEmpty() }.joinToString(" ") to null
    }
}

/** When it was; null if that can't be read. A time without a zone is UTC's. */
fun RommEvent.time(): Instant? = runCatching { OffsetDateTime.parse(at).toInstant() }.recoverCatching { LocalDateTime.parse(at).toInstant(ZoneOffset.UTC) }.getOrNull()

/** Whether it's of something that failed. */
fun RommEvent.failed(): Boolean = action == "auth.login_failed" || (data["status"] as? JsonPrimitive)?.contentOrNull == "failed"

/** Who did it: a user, someone not signed in, or RomM itself. */
fun RommEvent.by(): String = when (actorKind) { "system" -> "RomM"; "anonymous" -> "Anonymous"; else -> actor?.username?.takeIf { it.isNotBlank() } ?: actorName?.takeIf { it.isNotBlank() } ?: "Deleted user" }

/** How long was played: "45 s", "32 min", "3 h 20 min". */
fun playedText(ms: Long): String {
    val min = ms / 60_000
    return when {
        min < 1 -> "${ms / 1000} s"
        min < 60 -> "$min min"
        min % 60 == 0L -> "${min / 60} h"
        else -> "${min / 60} h ${min % 60} min"
    }
}

private val FIELDS = mapOf(
    "artwork" to "artwork", "url_cover" to "cover", "custom_name" to "name", "fs_name" to "file name", "is_public" to "visibility",
    "ra_username" to "RetroAchievements username", "scopes" to "permissions", "oauth_scopes" to "permissions", "locks" to "locked fields",
)

private val CONFIG = mapOf("exclusion" to "scan exclusions", "platform_binding" to "platform folder mappings", "platform_version" to "platform versions", "scan_settings" to "scan settings")
