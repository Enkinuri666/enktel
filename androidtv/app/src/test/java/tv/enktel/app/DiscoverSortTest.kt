package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.ui.discover.DiscoverPick
import tv.enktel.app.ui.discover.DiscoverSort

/**
 * "Displays by latest date aired/released" — what a platform's catalogue is
 * ordered by once the viewer selects it.
 */
class DiscoverSortTest {

    private fun pick(
        name: String,
        airedOn: String = "",
        year: Int = 0,
        addedAt: Long = 0,
        firstSeenAt: Long = 0,
        isSeries: Boolean = false,
    ) = DiscoverPick(
        key = name, name = name, poster = "", tmdbId = 0, rating = 0.0, genre = "",
        firstSeenAt = firstSeenAt, isSeries = isSeries, year = year,
        addedAt = addedAt, airedOn = airedOn,
    )

    /**
     * The crash this guards against: a VOD `stream_id` and a `series_id` are
     * numbered in the same space, so a movie and a series on one line really
     * do share the catalogue key `"5:2172476"`. Discover is the one feed that
     * renders both catalogues in a single lazy list, and a lazy list given two
     * items under one key throws `IllegalArgumentException` on composition.
     */
    @Test
    fun `a movie and a series sharing a numeric id are still distinct items`() {
        val movie = pick("Heat", isSeries = false).copy(key = "5:2172476")
        val series = pick("Heat the show", isSeries = true).copy(key = "5:2172476")

        assertEquals(movie.key, series.key)
        assertNotEquals(movie.listKey, series.listKey)
        assertEquals(2, listOf(movie, series).map { it.listKey }.toSet().size)
    }

    @Test
    fun `the list key keeps the catalogue key, so the detail route still resolves`() {
        val movie = pick("Heat").copy(key = "5:2172476")
        assertTrue(movie.listKey.endsWith(movie.key))
    }

    private fun order(vararg picks: DiscoverPick) =
        DiscoverSort.newestFirst(picks.toList()).map { it.name }

    @Test
    fun `the most recently released comes first`() {
        assertEquals(
            listOf("new", "mid", "old"),
            order(
                pick("old", airedOn = "2019-03-02"),
                pick("new", airedOn = "2026-11-28"),
                pick("mid", airedOn = "2024-07-15"),
            ),
        )
    }

    /**
     * The reason the date had to be stored at all. Within one year a year
     * cannot order anything, and on a large platform most of the catalogue
     * shares one.
     */
    @Test
    fun `dates order titles the year ties`() {
        assertEquals(
            listOf("december", "june", "january"),
            order(
                pick("january", airedOn = "2026-01-04", year = 2026),
                pick("december", airedOn = "2026-12-01", year = 2026),
                pick("june", airedOn = "2026-06-20", year = 2026),
            ),
        )
    }

    /**
     * A series is ordered by its newest episode, not its pilot — a show that
     * began in 2008 and aired last week is new, and a 2024 series that ended
     * is not.
     */
    @Test
    fun `a returning series sorts by its latest episode`() {
        // Built the way the screen builds them: airedOn is lastAirDate.
        val returning = pick("long-running", airedOn = "2026-11-30", year = 2008, isSeries = true)
        val finished = pick("finished", airedOn = "2024-05-01", year = 2024, isSeries = true)
        assertEquals(listOf("long-running", "finished"), order(finished, returning))
    }

    /**
     * Enrichment runs in the background and a large catalogue takes a while,
     * so a half-enriched platform is the normal state for a time, not an edge
     * case. The dated titles must still order correctly among themselves.
     */
    @Test
    fun `titles with a date all sort above titles without one`() {
        assertEquals(
            listOf("dated-new", "dated-old", "undated-recent-year", "undated-old-year"),
            order(
                pick("undated-old-year", year = 1998),
                pick("dated-old", airedOn = "2020-01-01", year = 2020),
                pick("undated-recent-year", year = 2025),
                pick("dated-new", airedOn = "2026-02-02", year = 2026),
            ),
        )
    }

    /**
     * The trap a descending sort sets: an unknown date is empty and an
     * unknown year is zero, and either one read as "year zero" ascending —
     * or, descending, as the newest thing on the platform.
     */
    @Test
    fun `a title nobody can date never takes the top of the screen`() {
        val ordered = order(
            pick("unknown"),
            pick("ancient", airedOn = "1927-01-10", year = 1927),
        )
        assertEquals(listOf("ancient", "unknown"), ordered)
    }

    @Test
    fun `the year orders whatever enrichment has not reached`() {
        assertEquals(
            listOf("newer", "older"),
            order(pick("older", year = 2001), pick("newer", year = 2021)),
        )
    }

    /** Provider dates break what the catalogue leaves tied. */
    @Test
    fun `the provider's own dates are the last tie-break before the name`() {
        assertEquals(
            listOf("added-later", "added-earlier"),
            order(
                pick("added-earlier", year = 2026, addedAt = 1_000L),
                pick("added-later", year = 2026, addedAt = 9_000L),
            ),
        )
        // Nothing to go on at all: alphabetical, so the grid is at least
        // readable and the order does not shuffle between recompositions.
        assertEquals(listOf("alpha", "beta"), order(pick("beta"), pick("alpha")))
    }

    @Test
    fun `sorting keeps every title exactly once`() {
        val input = listOf(
            pick("a", airedOn = "2026-01-01"),
            pick("b", year = 2020),
            pick("c"),
            pick("d", airedOn = "2026-01-01"),
        )
        val out = DiscoverSort.newestFirst(input)
        assertEquals(input.size, out.size)
        assertEquals(input.map { it.key }.toSet(), out.map { it.key }.toSet())
    }
}
