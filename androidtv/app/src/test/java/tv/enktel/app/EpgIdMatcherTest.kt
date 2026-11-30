package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.epg.XmltvParser.GuideChannel
import tv.enktel.app.data.repo.EpgIdMatcher
import tv.enktel.app.data.repo.EpgIdMatcher.Tier

/**
 * Matching a playlist channel to a guide tvg-id by name — the decision the EPG
 * Finder applies on its own, so the tiers have to be right: an EXACT/STRONG
 * match is written onto the saved playlist unasked, a WEAK one only shown.
 */
class EpgIdMatcherTest {

    private val guide = listOf(
        GuideChannel("sky.sports.main.event.uk", listOf("Sky Sports Main Event")),
        GuideChannel("skysports.f1.uk", listOf("Sky Sports F1", "Sky Sports Formula 1")),
        GuideChannel("bbc.one.uk", listOf("BBC One")),
        GuideChannel("bbc.two.uk", listOf("BBC Two")),
        GuideChannel("espn.us", listOf("ESPN")),
    )
    private val index = EpgIdMatcher.buildIndex(guide)

    @Test
    fun `an identical name once case and punctuation go is EXACT`() {
        val m = EpgIdMatcher.match("BBC One", index)
        assertEquals("bbc.one.uk", m?.epgId)
        assertEquals(Tier.EXACT, m?.tier)
        assertTrue(m!!.confident)
    }

    @Test
    fun `the tvg-id itself matches, not only the display name`() {
        val m = EpgIdMatcher.match("espn.us", index)
        assertEquals("espn.us", m?.epgId)
        assertEquals(Tier.EXACT, m?.tier)
    }

    @Test
    fun `quality and country noise still gives a confident STRONG match`() {
        val m = EpgIdMatcher.match("UK: Sky Sports Main Event FHD", index)
        assertEquals("sky.sports.main.event.uk", m?.epgId)
        assertEquals(Tier.STRONG, m?.tier)
        assertTrue(m!!.confident)
    }

    @Test
    fun `an alternate display name matches`() {
        val m = EpgIdMatcher.match("Sky Sports Formula 1 HD", index)
        assertEquals("skysports.f1.uk", m?.epgId)
        assertTrue(m!!.confident)
    }

    @Test
    fun `a distinguishing word is not treated as noise`() {
        // "Sky Sports F1" must not collapse onto "Sky Sports Main Event"; the
        // sport is the whole identity of the channel.
        val m = EpgIdMatcher.match("Sky Sports F1", index)
        assertEquals("skysports.f1.uk", m?.epgId)
    }

    @Test
    fun `nothing close is no match, not a wrong one`() {
        assertNull(EpgIdMatcher.match("Discovery Channel", index))
    }

    @Test
    fun `a partial overlap is at most WEAK, never applied`() {
        // Shares "sky" and "sports" but names no real channel in the guide.
        val m = EpgIdMatcher.match("Sky Sports", index, weakThreshold = 0.4)
        if (m != null) {
            assertEquals(Tier.WEAK, m.tier)
            assertTrue(!m.confident)
        }
    }

    @Test
    fun `an empty or symbol-only name matches nothing`() {
        assertNull(EpgIdMatcher.match("", index))
        assertNull(EpgIdMatcher.match("—", index))
    }

    @Test
    fun `earlier guide entries win a collision, for a stable result`() {
        val dupes = listOf(
            GuideChannel("first.id", listOf("Movie Channel")),
            GuideChannel("second.id", listOf("Movie Channel")),
        )
        val m = EpgIdMatcher.match("Movie Channel", EpgIdMatcher.buildIndex(dupes))
        assertEquals("first.id", m?.epgId)
    }
}
