package app.rommsync.romm

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// A game's RetroAchievements, as RomM keeps them; shapes follow RomM 5.5.

/** One of a game's achievements. RomM has its picture twice: as earned, and greyed for one that isn't. */
@Serializable data class RommAchievement(
    @SerialName("ra_id") val id: Int? = null,
    val title: String? = null,
    val description: String? = null,
    val points: Int? = null,
    /** The picture's name, which several can share. */
    @SerialName("badge_id") val badge: String? = null,
    @SerialName("badge_path") val badgePath: String? = null,
    @SerialName("badge_path_lock") val lockedPath: String? = null,
    /** "progression", "win_condition" or "missable"; blank for most. */
    val type: String? = null,
)

@Serializable data class RommAchievements(
    val achievements: List<RommAchievement>? = null,
    /** Whether RetroAchievements lists the ROM's hash for the game. False also when RomM has no hash to look for. */
    @SerialName("hash_match") val hashMatch: Boolean? = null,
)

/** What RomM knows of a ROM on RetroAchievements. */
@Serializable data class RommRaGame(
    @SerialName("ra_id") val raId: Int? = null,
    @SerialName("ra_hash") val hash: String? = null,
    @SerialName("merged_ra_metadata") val metadata: RommAchievements? = null,
) {
    val achievements: List<RommAchievement> get() = metadata?.achievements.orEmpty()

    /** Whether RetroAchievements is known not to list RomM's copy, with which achievements may then not unlock. */
    val otherCopy: Boolean get() = metadata?.hashMatch == false && !hash.isNullOrBlank()
}

/** An achievement the user has, with when (UTC, "2026-05-01 18:30:00"). */
@Serializable data class RommEarned(
    /** Its picture's name: all there is to know it by where RomM noted it before it kept [raId]. */
    @SerialName("id") val badge: String? = null,
    @SerialName("ra_id") val raId: Int? = null,
    val date: String? = null,
    @SerialName("date_hardcore") val dateHardcore: String? = null,
)

@Serializable data class RommRaProgress(
    @SerialName("rom_ra_id") val raId: Int? = null,
    /** "beaten-softcore", "beaten-hardcore", "completed" or "mastered", the highest reached. */
    @SerialName("highest_award_kind") val award: String? = null,
    @SerialName("earned_achievements") val earned: List<RommEarned>? = null,
)

@Serializable data class RommRaProgression(val results: List<RommRaProgress>? = null)

/** The signed-in user on RetroAchievements: their name there, if they gave RomM one, and what they've earned as of RomM's last look. */
@Serializable data class RommRaUser(
    @SerialName("ra_username") val username: String? = null,
    @SerialName("ra_progression") val progression: RommRaProgression? = null,
) {
    fun of(game: RommRaGame): RommRaProgress? = game.raId?.let { id -> progression?.results?.firstOrNull { it.raId == id } }
}

/** How the user stands with [achievements]: each with when it was earned, if it was. */
class RaStanding(val achievements: List<Pair<RommAchievement, RommEarned?>>) {
    val earned = achievements.count { it.second != null }
    val points = achievements.sumOf { it.first.points ?: 0 }
    val pointsEarned = achievements.sumOf { (a, e) -> if (e != null) a.points ?: 0 else 0 }
    /** Of those earned, how many in hardcore mode (without save states and the like). */
    val hardcore = achievements.count { !it.second?.dateHardcore.isNullOrBlank() }

    companion object {
        fun of(game: RommRaGame, progress: RommRaProgress?): RaStanding {
            val earned = progress?.earned.orEmpty()
            val byId = earned.filter { it.raId != null }.associateBy { it.raId }
            // Only those without an id go by their picture, as others can share it.
            val byBadge = earned.filter { it.raId == null && !it.badge.isNullOrBlank() }.associateBy { it.badge }
            return RaStanding(game.achievements.map { a -> a to (a.id?.let(byId::get) ?: a.badge?.let(byBadge::get)) })
        }
    }
}
