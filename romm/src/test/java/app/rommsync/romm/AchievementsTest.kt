package app.rommsync.romm

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AchievementsTest {
    private val json = Json { ignoreUnknownKeys = true }
    private val game: RommRaGame = json.decodeFromString(
        """{"id": 5, "name": "Metroid Fusion", "ra_id": 515, "ra_hash": "abc", "merged_ra_metadata": {"genres": [], "hash_match": true, "achievements": [
            {"ra_id": 1, "title": "First", "points": 5, "badge_id": "100", "badge_path": "/assets/a.png", "badge_path_lock": "/assets/a_lock.png", "type": "progression", "num_awarded": 4},
            {"ra_id": 2, "title": "Twin", "points": 10, "badge_id": "100", "type": null},
            {"ra_id": 3, "title": "Old", "points": null, "badge_id": "300", "type": ""},
            {"ra_id": 4, "title": "Not yet", "points": 25, "badge_id": "400"}]}}""",
    )

    private fun user(earned: String): RommRaUser = json.decodeFromString(
        """{"id": 1, "username": "me", "ra_username": "raMe", "ra_progression": {"total": 2, "results": [
            {"rom_ra_id": null, "earned_achievements": []}, {"rom_ra_id": 515, "highest_award_kind": "beaten-hardcore", "max_possible": 4, "earned_achievements": [$earned]}]}}""",
    )

    @Test fun earnedOnesAreToldByIdAndOnlyOldEntriesByPicture() {
        // The first two share a picture: having one isn't having the other.
        val u = user("""{"id": "100", "ra_id": 1, "date": "2026-05-01 18:30:00", "date_hardcore": "2026-05-01 18:30:00"}, {"id": "300", "date": "2025-01-02 03:04:05"}""")
        val s = RaStanding.of(game, u.of(game))
        assertEquals(listOf("First", "Old"), s.achievements.filter { it.second != null }.map { it.first.title })
        assertEquals(listOf(2, 5, 40, 1), listOf(s.earned, s.pointsEarned, s.points, s.hardcore))
        assertEquals("beaten-hardcore", u.of(game)?.award)
    }

    @Test fun withNothingOnRetroAchievementsNothingIsEarned() {
        val none: RommRaUser = json.decodeFromString("""{"id": 1, "username": "me", "ra_username": null, "ra_progression": null}""")
        assertNull(none.of(game))
        assertEquals(0, RaStanding.of(game, none.of(game)).earned)
        // A game RomM didn't find there isn't the entry without an id.
        val unknown: RommRaGame = json.decodeFromString("""{"id": 6, "ra_id": null, "merged_ra_metadata": null}""")
        assertNull(user("").of(unknown))
        assertTrue(unknown.achievements.isEmpty())
        assertFalse(unknown.otherCopy)
    }

    @Test fun anotherCopyIsToldOnlyWhereRommHasAHash() {
        fun of(hash: String, match: String): RommRaGame = json.decodeFromString("""{"ra_id": 1, "ra_hash": $hash, "merged_ra_metadata": {"achievements": []$match}}""")
        assertTrue(of("\"abc\"", """, "hash_match": false""").otherCopy)
        assertFalse(of("null", """, "hash_match": false""").otherCopy)
        assertFalse(of("\"abc\"", "").otherCopy)
        assertFalse(game.otherCopy)
    }
}
