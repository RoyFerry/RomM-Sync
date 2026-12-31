package app.rommsync.data

import java.time.Instant
import java.time.LocalDate
import java.time.MonthDay
import java.time.ZoneOffset

/** A game first released on a day like this one, [years] ago. */
data class Anniversary(val game: GameItem, val years: Int)

/**
 * RomM's games first released on [day]'s date in an earlier year, the oldest first, as RomM's web UI picks
 * them: by the date in UTC, as that's how RomM keeps it. January 1 has none, since sources give it to games they only
 * know the year of. In a year without a February 29, that day's games are remembered on the 28th.
 */
fun Library.anniversaries(day: LocalDate): List<Anniversary> = remembered.of(day) { findAnniversaries(day) }

private fun Library.findAnniversaries(day: LocalDate): List<Anniversary> {
    val today = MonthDay.from(day)
    if (today == MonthDay.of(1, 1)) return emptyList()
    val days = if (today == MonthDay.of(2, 28) && !day.isLeapYear) setOf(today, MonthDay.of(2, 29)) else setOf(today)
    return games.mapNotNull { g ->
        val at = g.rom?.metadatum?.firstReleaseDate ?: return@mapNotNull null
        val released = Instant.ofEpochMilli(at).atZone(ZoneOffset.UTC).toLocalDate()
        if (g.romId != null && released.year < day.year && MonthDay.from(released) in days) Anniversary(g, day.year - released.year) else null
    }.sortedWith(compareByDescending<Anniversary> { it.years }.thenBy { it.game.title.lowercase() })
}

/** "1 year ago", "25 years ago". */
fun yearsAgo(years: Int): String = if (years == 1) "1 year ago" else "$years years ago"
