package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.metadata.EpisodeTitles
import tv.enktel.app.data.metadata.TitleMatch
import tv.enktel.app.data.metadata.TitleQueries
import tv.enktel.app.data.metadata.TmdbClient
import tv.enktel.app.data.repo.EpisodeInfo

/**
 * Making a provider's titles findable, without renaming anything wrongly.
 *
 * The two halves pull against each other and that is the whole difficulty.
 * [TitleQueries] has to be bold enough that `The300[FR]` finds *300*;
 * [TitleMatch] has to be strict enough that the same boldness never relabels
 * a film as its near neighbour. The tests below are written as that pair: for
 * every title that must resolve there is a trap it must not fall into.
 *
 * A fixed year is passed everywhere rather than read from the clock, so these
 * do not start failing in January.
 */
class TitleCorrectionTest {

    private val year = 2026

    private fun hit(title: String, year: Int = 0, popularity: Double = 0.0) =
        TitleMatch.Hit(tmdbId = 1, title = title, year = year, popularity = popularity)

    // ── the ladder ──────────────────────────────────────────────────────

    @Test
    fun `the titles that prompted this reach a searchable form`() {
        // The two the viewer actually reported.
        assertTrue(TitleQueries.candidates("The300[FR]", year).any { it.equals("the 300", true) })
        assertTrue(
            TitleQueries.candidates("the_threehundred(Eng)", year).any { it == "the 300" },
        )
    }

    @Test
    fun `the first query is the most faithful one`() {
        // Boldness is a fallback, never the opening move: a title that is
        // already clean must be searched as it stands.
        assertEquals("Interstellar", TitleQueries.candidates("Interstellar", year).first())
        assertEquals("300", TitleQueries.candidates("300", year).first())
    }

    @Test
    fun `a scene name is unpicked`() {
        val ladder = TitleQueries.candidates("Interstellar.2014.1080p.BluRay.x264-GROUP", year)
        assertTrue(ladder.contains("Interstellar"))
    }

    @Test
    fun `a trailing language tag is dropped`() {
        assertTrue(TitleQueries.candidates("Dune (2021) [MULTI]", year).contains("Dune"))
        assertTrue(TitleQueries.candidates("Arrival |EN|", year).contains("Arrival"))
    }

    @Test
    fun `glued digits are split, but only at the end of a word`() {
        assertTrue(TitleQueries.candidates("Rocky4", year).contains("Rocky 4"))
        assertTrue(TitleQueries.candidates("Apollo13", year).contains("Apollo 13"))
        // The one that must not be touched: the digit stands in for a letter,
        // so there is no word boundary to split on.
        assertTrue(TitleQueries.candidates("Se7en", year).all { !it.contains("Se 7") })
    }

    @Test
    fun `the ladder never contains a blank or a single character`() {
        listOf("", "   ", "[FR]", "4K", "a", "...", "The300[FR]", "Dune").forEach { raw ->
            TitleQueries.candidates(raw, year).forEach {
                assertTrue("'$it' from '$raw'", it.length >= 2)
                assertTrue("'$it' from '$raw'", it.any { c -> c.isLetterOrDigit() })
            }
        }
    }

    @Test
    fun `the ladder has no duplicates`() {
        listOf("Dune", "The300[FR]", "Interstellar.2014.1080p", "the_threehundred(Eng)")
            .forEach { raw ->
                val ladder = TitleQueries.candidates(raw, year)
                assertEquals(ladder.size, ladder.distinct().size)
            }
    }

    // ── the year ────────────────────────────────────────────────────────

    @Test
    fun `a bracketed year is read`() {
        assertEquals(2014, TitleQueries.yearIn("Interstellar (2014)", year))
        assertEquals(1999, TitleQueries.yearIn("The Matrix [1999] 1080p", year))
    }

    @Test
    fun `a resolution is not a year`() {
        // The whole reason for a lower bound. `1080` and `2160` are four
        // digits and appear in half the catalogue.
        assertEquals(0, TitleQueries.yearIn("Dune 1080p", year))
        assertEquals(0, TitleQueries.yearIn("Dune 2160p", year))
        assertEquals(0, TitleQueries.yearIn("Movie 0720", year))
    }

    @Test
    fun `a year far in the future is not a year`() {
        assertEquals(0, TitleQueries.yearIn("Something 9999", year))
        // Two years ahead is allowed: catalogues list films before release.
        assertEquals(2028, TitleQueries.yearIn("Something (2028)", year))
        assertEquals(0, TitleQueries.yearIn("Something (2029)", year))
    }

    @Test
    fun `a longer number is not a year inside it`() {
        assertEquals(0, TitleQueries.yearIn("Stream 1019991", year))
    }

    // ── normalising for comparison ──────────────────────────────────────

    @Test
    fun `two spellings of the same title normalise the same`() {
        val pairs = listOf(
            "The 300" to "300",
            "Ocean's Eleven" to "Oceans 11",
            "Amelie" to "Amélie",
            "Wall-E" to "WALL E",
            "A Quiet Place" to "Quiet Place",
            "Fast & Furious" to "Fast and Furious",
        )
        pairs.forEach { (a, b) ->
            assertEquals("$a vs $b", TitleMatch.normalise(a), TitleMatch.normalise(b))
        }
    }

    @Test
    fun `an article in the middle is left alone`() {
        // Only the leading one is dropped. "The" is a real word elsewhere and
        // removing every instance makes different titles collide.
        assertEquals("day the earth stood still", TitleMatch.normalise("The Day The Earth Stood Still"))
    }

    // ── accepting, and refusing ─────────────────────────────────────────

    @Test
    fun `an exact title is adopted`() {
        val verdict = TitleMatch.best("300", 2006, listOf(hit("300", 2006)))!!
        assertTrue(verdict.renames)
        assertTrue(verdict.enriches)
    }

    @Test
    fun `the 300 finds 300`() {
        val verdict = TitleMatch.best("the 300", 0, listOf(hit("300", 2006)))!!
        assertTrue(verdict.renames)
    }

    @Test
    fun `a sequel is not its predecessor`() {
        listOf(
            Triple("Taken", 2008, hit("Taken 2", 2012)),
            Triple("The Thing", 1982, hit("Thing 2", 2020)),
            Triple("Alien", 1979, hit("Aliens", 1986)),
            Triple("300", 2006, hit("300: Rise of an Empire", 2014)),
        ).forEach { (want, wantYear, h) ->
            val verdict = TitleMatch.best(want, wantYear, listOf(h))!!
            assertFalse("$want vs ${h.title}", verdict.renames)
        }
    }

    @Test
    fun `a remake is neither renamed nor enriched from`() {
        // The case the enrich threshold had to be tuned for. The titles agree
        // exactly, so only the year says these are different films — and
        // taking the wrong film's plot is not a smaller mistake than taking
        // its name.
        listOf(
            Triple("Dune", 2021, hit("Dune", 1984)),
            Triple("Heat", 1995, hit("Heat", 2026)),
        ).forEach { (want, wantYear, h) ->
            val verdict = TitleMatch.best(want, wantYear, listOf(h))!!
            assertFalse("$want ($wantYear) vs ${h.title} (${h.year})", verdict.renames)
            assertFalse("$want ($wantYear) vs ${h.title} (${h.year})", verdict.enriches)
        }
    }

    @Test
    fun `a year that differs by one is forgiven`() {
        // Release dates differ by territory, and a line dates a film by when
        // it got hold of it.
        val verdict = TitleMatch.best("Interstellar", 2014, listOf(hit("Interstellar", 2015)))!!
        assertTrue(verdict.renames)
    }

    @Test
    fun `a title the catalogue gives no year for is still matched`() {
        // Most lines publish no year at all. Reading a missing year as a
        // mismatch would refuse the entire catalogue.
        val verdict = TitleMatch.best("Deadwood", 0, listOf(hit("Deadwood", 2004)))!!
        assertTrue(verdict.renames)
    }

    @Test
    fun `an unrelated result is refused outright`() {
        val verdict = TitleMatch.best("300", 2006, listOf(hit("Up", 2009)))
        assertTrue(verdict == null || !verdict.enriches)
    }

    @Test
    fun `popularity orders equals but cannot carry a stranger`() {
        // A very popular wrong answer must still be refused.
        val verdict = TitleMatch.best("300", 2006, listOf(hit("Barbie", 2023, popularity = 9999.0)))
        assertTrue(verdict == null || !verdict.renames)
    }

    @Test
    fun `the best of several results wins`() {
        val verdict = TitleMatch.best(
            "300", 2006,
            listOf(hit("300: Rise of an Empire", 2014), hit("300", 2006), hit("The 300 Spartans", 1962)),
        )!!
        assertEquals("300", verdict.hit.title)
        assertTrue(verdict.renames)
    }

    @Test
    fun `an original-language title counts as agreement`() {
        // A line that lists a film under its original name is right about the
        // film, and would otherwise score as a stranger.
        val hit = TitleMatch.Hit(
            tmdbId = 1, title = "Spirited Away", originalTitle = "Sen to Chihiro no Kamikakushi",
            year = 2001,
        )
        val verdict = TitleMatch.best("Sen to Chihiro no Kamikakushi", 2001, listOf(hit))!!
        assertTrue(verdict.renames)
    }

    @Test
    fun `no results means no verdict`() {
        assertEquals(null, TitleMatch.best("300", 2006, emptyList()))
    }

    // ── whether a rename is worth making ────────────────────────────────

    @Test
    fun `cosmetic differences are not worth a rename`() {
        assertFalse(TitleMatch.worthRenaming("300", "300"))
        assertFalse(TitleMatch.worthRenaming("The 300", "300"))
        assertFalse(TitleMatch.worthRenaming("ocean's eleven", "Ocean's Eleven"))
        assertFalse(TitleMatch.worthRenaming("300", ""))
    }

    @Test
    fun `a real difference is worth a rename`() {
        assertTrue(TitleMatch.worthRenaming("The300[FR]", "300"))
        assertTrue(TitleMatch.worthRenaming("the_threehundred(Eng)", "300"))
        assertTrue(TitleMatch.worthRenaming("Interstellar.2014.1080p", "Interstellar"))
    }

    // ── episodes ────────────────────────────────────────────────────────

    private fun ep(season: Int, episode: Int, title: String, plot: String = "", poster: String = "") =
        EpisodeInfo(
            id = (season * 100 + episode).toLong(), season = season, episode = episode,
            title = title, ext = "mp4", plot = plot, durationSecs = 0, poster = poster,
        )

    private fun fact(episode: Int, title: String, overview: String = "", still: String = "") =
        TmdbClient.EpisodeFacts(
            episode = episode, title = title, overview = overview,
            stillPath = still, airDate = "",
        )

    @Test
    fun `episode names come from TMDB`() {
        val merged = EpisodeTitles.merge(
            listOf(ep(2, 1, "Episode 1"), ep(2, 2, "S02E02"), ep(2, 3, "Deadwood")),
            mapOf(
                1 to fact(1, "A Lie Agreed Upon: Part I"),
                2 to fact(2, "A Lie Agreed Upon: Part II"),
                3 to fact(3, "New Money"),
            ),
        )
        assertEquals(
            listOf("A Lie Agreed Upon: Part I", "A Lie Agreed Upon: Part II", "New Money"),
            merged.map { it.title },
        )
    }

    @Test
    fun `an episode TMDB has nothing for keeps what the panel sent`() {
        val merged = EpisodeTitles.merge(
            listOf(ep(1, 1, "Episode 1"), ep(1, 2, "Episode 2")),
            mapOf(1 to fact(1, "Pilot")),
        )
        assertEquals(listOf("Pilot", "Episode 2"), merged.map { it.title })
    }

    @Test
    fun `an empty TMDB season changes nothing at all`() {
        val original = listOf(ep(1, 1, "Episode 1"), ep(1, 2, "Episode 2"))
        assertEquals(original, EpisodeTitles.merge(original, emptyMap()))
    }

    @Test
    fun `a blank TMDB name does not erase a real one`() {
        val merged = EpisodeTitles.merge(listOf(ep(1, 1, "Pilot")), mapOf(1 to fact(1, "")))
        assertEquals("Pilot", merged.single().title)
    }

    @Test
    fun `the panel's own synopsis is kept and a missing one is filled`() {
        val merged = EpisodeTitles.merge(
            listOf(ep(1, 1, "Pilot", plot = "The panel wrote this"), ep(1, 2, "Deep Throat")),
            mapOf(
                1 to fact(1, "Pilot", overview = "TMDB wrote this"),
                2 to fact(2, "Deep Throat", overview = "TMDB wrote this too"),
            ),
        )
        assertEquals("The panel wrote this", merged[0].plot)
        assertEquals("TMDB wrote this too", merged[1].plot)
    }

    @Test
    fun `a row that needs nothing is returned unchanged`() {
        // Identity, not just equality: an untouched row must not be copied,
        // because the lists this produces are compared by reference in a
        // lazy list's keys.
        val original = ep(1, 1, "Pilot", plot = "p", poster = "http://x/y.jpg")
        val merged = EpisodeTitles.merge(
            listOf(original),
            mapOf(1 to fact(1, "Pilot", overview = "other", still = "/z.jpg")),
        )
        assertTrue(merged.single() === original)
    }
}
