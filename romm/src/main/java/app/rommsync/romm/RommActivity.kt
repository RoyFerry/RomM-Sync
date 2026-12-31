package app.rommsync.romm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/** A line of RomM's own log. */
@Serializable data class RommLog(/** Unix time in milliseconds. */ val ts: Long, val level: String = "INFO", val module: String = "", val message: String = "")

@Serializable data class RommActor(val id: Int, val username: String = "")

/** Something someone did on RomM, from its audit log. [data] holds more on it, which depends on the [action]. */
@Serializable data class RommEvent(
    val id: Long,
    val action: String,
    val category: String? = null,
    /** ISO 8601. */
    @SerialName("occurred_at") val at: String,
    /** "user", "anonymous" or "system". */
    @SerialName("actor_kind") val actorKind: String = "",
    val actor: RommActor? = null,
    @SerialName("actor_name") val actorName: String? = null,
    @SerialName("target_type") val targetType: String? = null,
    @SerialName("target_id") val targetId: String? = null,
    @SerialName("target_name") val targetName: String? = null,
    @SerialName("ip_address") val ip: String? = null,
    @SerialName("device_name") val device: String? = null,
    val data: JsonObject = JsonObject(emptyMap()),
)

/** Some of the audit log, newest first. [maxId] is the newest there was at the first asking: the next pages are of what's up to it. */
@Serializable data class RommEvents(val items: List<RommEvent> = emptyList(), val total: Int = 0, @SerialName("max_id") val maxId: Long? = null)

/** What to look for in the audit log; times are ISO 8601. */
data class EventFilter(val actor: Int? = null, val category: String? = null, val search: String = "", val since: String? = null)

/** A time a game was played, for RomM to keep: from [start] to [end] (ISO 8601), of which [durationMs] in the game. */
@Serializable data class RommPlay(
    @SerialName("rom_id") val romId: Int,
    @SerialName("start_time") val start: String,
    @SerialName("end_time") val end: String,
    @SerialName("duration_ms") val durationMs: Long,
)
@Serializable internal data class RommPlays(@SerialName("device_id") val deviceId: String?, val sessions: List<RommPlay>)
/** What RomM made of the session at [index] of those sent: "created", "duplicate" (it had it), or "error", with why in [detail]. */
@Serializable data class RommPlayTaken(val index: Int, val status: String, val detail: String? = null)
@Serializable internal data class RommPlaysTaken(val results: List<RommPlayTaken> = emptyList())
