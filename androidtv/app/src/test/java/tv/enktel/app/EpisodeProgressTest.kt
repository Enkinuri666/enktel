package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.repo.EpisodeInfo
import tv.enktel.app.data.repo.EpisodeProgress

/**
 * The marks the series page draws on its episode rows, and the single episode
 * its "Continue" button plays.
 *
 * A series page showed every episode identically whatever the viewer had done
 * with it. These pin the folding of per-episode resume points into "finished /
 * part-watched / untouched", and the preference order a lone Continue button
 * resolves — so neither is decided by the order the resume rows came back in.
 */
class EpisodeProgressTest {

    private fun ep(id: Long, season: Int, number: Int) =
        EpisodeInfo(
            id = id, season = season, episode = number, title = "E$number",
            ext = "mkv", plot = "", durationSecs = 0, poster = "",
        )

    private val twoSeasons = mapOf(
        1 to listOf(ep(11, 1, 1), ep(12, 1, 2), ep(13, 1, 3)),
        2 to listOf(ep(21, 2, 1), ep(22, 2, 2)),
    )

    // ---- mark() ----

    @Test
    fun `a part-watched episode is in progress with a percent`() {
        val m = EpisodeProgress.mark(positionMs = 600_000, durationMs = 2_400_000) // 25%
        assertEquals(25, m.percent)
        assertFalse(m.finished)
        assertTrue(m.inProgress)
    }

    @Test
    fun `an episode near the end is finished, not resumable`() {
        // 96% of a 40-minute episode — past ResumePolicy's finished threshold.
        val m = EpisodeProgress.mark(positionMs = 2_304_000, durationMs = 2_400_000)
        assertTrue(m.finished)
        assertFalse(m.inProgress)
    }

    @Test
    fun `an untouched episode has no bar and is not in progress`() {
        val m = EpisodeProgress.mark(positionMs = 0, durationMs = 2_400_000)
        assertNull(m.percent)
        assertFalse(m.inProgress)
    }

    @Test
    fun `unknown duration draws no bar and never reads finished`() {
        val m = EpisodeProgress.mark(positionMs = 600_000, durationMs = 0)
        assertNull(m.percent)
        assertFalse(m.finished)
    }

    // ---- nextToWatch() ----

    @Test
    fun `resume the first part-watched episode`() {
        val marks = mapOf(
            11L to EpisodeProgress.mark(2_304_000, 2_400_000), // finished
            12L to EpisodeProgress.mark(600_000, 2_400_000),   // 25% — resume here
        )
        assertEquals(12L, EpisodeProgress.nextToWatch(twoSeasons, marks)?.id)
    }

    @Test
    fun `with no episode part-watched, play the one after the last finished`() {
        val marks = mapOf(
            11L to EpisodeProgress.mark(2_304_000, 2_400_000),
            12L to EpisodeProgress.mark(2_304_000, 2_400_000),
        )
        assertEquals(13L, EpisodeProgress.nextToWatch(twoSeasons, marks)?.id)
    }

    @Test
    fun `the next after a season finale is the following season's opener`() {
        val allS1Done = mapOf(
            11L to EpisodeProgress.mark(2_304_000, 2_400_000),
            12L to EpisodeProgress.mark(2_304_000, 2_400_000),
            13L to EpisodeProgress.mark(2_304_000, 2_400_000),
        )
        assertEquals(21L, EpisodeProgress.nextToWatch(twoSeasons, allS1Done)?.id)
    }

    @Test
    fun `a fresh series offers no resume - the page's own Play covers a cold start`() {
        assertNull(EpisodeProgress.nextToWatch(twoSeasons, emptyMap()))
    }

    @Test
    fun `a fully-watched series offers nothing rather than looping to the pilot`() {
        val allDone = twoSeasons.values.flatten()
            .associate { it.id to EpisodeProgress.mark(2_304_000, 2_400_000) }
        assertNull(EpisodeProgress.nextToWatch(twoSeasons, allDone))
    }

    @Test
    fun `an in-progress episode wins even when a later one is finished`() {
        // Someone rewatching: they're mid-way through E1 while E3 is already
        // done. Pick the part-watched one, not the gap after the finished one.
        val marks = mapOf(
            11L to EpisodeProgress.mark(600_000, 2_400_000), // 25%
            13L to EpisodeProgress.mark(2_304_000, 2_400_000),
        )
        assertEquals(11L, EpisodeProgress.nextToWatch(twoSeasons, marks)?.id)
    }

    @Test
    fun `no episodes at all is not a crash`() {
        assertNull(EpisodeProgress.nextToWatch(emptyMap(), emptyMap()))
    }

    // ---- label() ----

    @Test
    fun `the label says Resume for a part-watched episode and Continue otherwise`() {
        val e = ep(42, 2, 4)
        assertEquals("Resume S2 E4", EpisodeProgress.label(e, EpisodeProgress.mark(600_000, 2_400_000)))
        assertEquals("Continue S2 E4", EpisodeProgress.label(e, null))
        assertEquals("Continue S2 E4", EpisodeProgress.label(e, EpisodeProgress.mark(2_304_000, 2_400_000)))
    }
}
