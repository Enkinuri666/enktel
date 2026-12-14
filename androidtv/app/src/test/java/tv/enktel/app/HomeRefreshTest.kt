package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.db.Channel
import tv.enktel.app.data.db.EpgProgram
import tv.enktel.app.data.db.Movie
import tv.enktel.app.data.repo.MovieRails
import tv.enktel.app.data.repo.SportsEvent
import tv.enktel.app.data.repo.SportsRepository

/**
 * The v1.109 Home refresh: Top 10, the Balkan rails, the daily Featured picks
 * and Sport today. All pure rules, so they are tested here rather than only
 * photographed.
 */
class HomeRefreshTest {

    private fun m(
        name: String,
        rating: Double = 0.0,
        year: Int = 0,
        cat: String = "",
        backdrop: String = "",
        firstSeen: Long = 0,
        poster: String = "p.jpg",
    ) = Movie(
        key = "1:$name", profileId = 1, streamId = name.hashCode().toLong(), name = name,
        poster = poster, rating = rating, year = year, categoryId = cat,
        backdrop = backdrop, firstSeenAt = firstSeen,
    )

    // ---- Top 10 -----------------------------------------------------------

    @Test fun `top 10 is ten recent films, best first`() {
        val films = (1..15).map { m("new$it", rating = 6.5 + it / 10.0, year = 2026) } +
            m("old classic", rating = 9.5, year = 1994)
        val out = MovieRails.top10(films, currentYear = 2026)
        assertEquals(10, out.size)
        assertEquals("new15", out.first().name)
        assertFalse("an old film beat the recent ones", out.any { it.name == "old classic" })
    }

    @Test fun `top 10 falls back to all time when too few recent films qualify`() {
        val films = listOf(
            m("recent", rating = 7.0, year = 2026),
            m("classic", rating = 9.0, year = 1990),
            m("poorly rated", rating = 4.0, year = 2026),
        )
        assertEquals(listOf("classic", "recent"), MovieRails.top10(films, currentYear = 2026).map { it.name })
    }

    // ---- ex-Yu ------------------------------------------------------------

    @Test fun `ex-Yu categories are found in every spelling`() {
        listOf(
            "EX-YU | FILMOVI", "EXYU SERIJE", "Ex Yu Movies", "HR | Domaći filmovi",
            "BALKAN MOVIES", "SRB FILMOVI", "VOD | CRO", "Bosna i Hercegovina",
        ).forEach { assertTrue(it, MovieRails.isExYuCategory(it)) }
    }

    @Test fun `country codes only match as whole words`() {
        listOf("THRILLER", "BASKETBALL", "VOD | NETFLIX", "HBO MAX", "Horror", "UK | SPORTS")
            .forEach { assertFalse(it, MovieRails.isExYuCategory(it)) }
    }

    @Test fun `the Balkan rail keeps only ex-Yu films, newest first`() {
        val films = listOf(
            m("Kino 2019", year = 2019, cat = "yu"),
            m("Kino 2024", year = 2024, cat = "yu"),
            m("Elsewhere", year = 2025, cat = "us"),
        )
        assertEquals(listOf("Kino 2024", "Kino 2019"), MovieRails.exYu(films, setOf("yu")).map { it.name })
        assertTrue(MovieRails.exYu(films, emptySet()).isEmpty())
    }

    // ---- Featured ---------------------------------------------------------

    @Test fun `featured leads with new arrivals and ends with one favourite`() {
        val fresh = m("Fresh", rating = 6.0, year = 2026, backdrop = "b", firstSeen = 1)
        val best = (1..6).map { m("Best$it", rating = 8.0, year = 2026, backdrop = "b") }
        val fav = m("Fav", rating = 5.0, year = 2001)
        val out = MovieRails.featured(
            renderable = best + fresh + fav,
            justAdded = listOf(fresh),
            favourites = listOf(fav),
            currentYear = 2026,
            dayOfYear = 10,
        )
        assertEquals(MovieRails.FEATURED, out.size)
        assertEquals("Fresh", out.first().name)
        assertEquals("Fav", out.last().name)
        assertEquals(out.size, out.map { it.key }.toSet().size)
    }

    @Test fun `featured changes from one day to the next`() {
        val best = (1..12).map { m("Best$it", rating = 8.0, year = 2026, backdrop = "b") }
        fun on(day: Int) = MovieRails.featured(best, emptyList(), emptyList(), 2026, day).map { it.name }
        assertEquals(on(40), on(40))
        assertTrue(on(40) != on(41))
    }

    @Test fun `featured prefers real backdrops over cropped posters`() {
        val posterOnly = m("Poster only", rating = 9.0, year = 2026)
        val wide = m("Wide", rating = 7.1, year = 2026, backdrop = "b")
        val out = MovieRails.featured(listOf(posterOnly, wide), emptyList(), emptyList(), 2026, 1)
        assertEquals("Wide", out.first().name)
    }

    // ---- Sport today ------------------------------------------------------

    private val hour = 3_600_000L

    private fun fx(title: String, start: Long, end: Long, sport: String = "Football"): SportsRepository.SportsFixture {
        val ch = Channel(key = "1:$title", profileId = 1, streamId = 1, name = "Sky $title")
        val prog = EpgProgram(profileId = 1, epgId = "e", startMs = start, endMs = end, title = title)
        return SportsRepository.SportsFixture(listOf(SportsEvent(prog, ch, sport, "")))
    }

    @Test fun `sport today is live first, then kick-offs inside the window`() {
        val now = 100 * hour
        val phases = mapOf(
            "LIVE" to listOf(fx("ends late", now - hour, now + 2 * hour), fx("ends soon", now - hour, now + hour / 4)),
            "UPCOMING" to listOf(
                fx("tonight", now + 3 * hour, now + 5 * hour),
                fx("next week", now + 100 * hour, now + 102 * hour),
                fx("studio show", now + hour, now + 2 * hour, sport = "Other"),
            ),
        )
        val out = SportsRepository.todayRail(phases, now)
        assertEquals(listOf("ends soon", "ends late", "tonight"), out.map { it.event.title })
    }

    @Test fun `sport today shows the same match once`() {
        val now = 100 * hour
        val phases = mapOf(
            "LIVE" to listOf(
                fx("Arsenal v Chelsea", now - hour, now + hour),
                fx("arsenal v chelsea ", now - hour / 2, now + hour + hour / 2),
            ),
            "UPCOMING" to listOf(fx("Arsenal v Chelsea", now + 2 * hour, now + 4 * hour)),
        )
        val out = SportsRepository.todayRail(phases, now)
        assertEquals(1, out.size)
        assertEquals(now + hour, out.single().event.endMs)
    }
}
