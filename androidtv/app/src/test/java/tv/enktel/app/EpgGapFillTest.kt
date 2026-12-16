package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.epg.ChannelCountry
import tv.enktel.app.data.epg.EpgIds
import tv.enktel.app.data.epg.EpgSources
import tv.enktel.app.data.epg.XmltvParser.GuideChannel
import tv.enktel.app.data.repo.EpgIdMatcher

/**
 * Filling in the guide for live channels an Xtream panel sends with no
 * epg_channel_id. The names are the ones such panels really use: country tags
 * in front ("|AU||", "|EX-YU|", "CRO"), styled letters ("ᴴᴰ"), quality tags,
 * and guides whose display-names are only the ids.
 */
class EpgGapFillTest {

    private fun idx(vararg ch: GuideChannel) = EpgIdMatcher.buildIndex(ch.toList())
    private fun match(name: String, index: EpgIdMatcher.Index, category: String = "", preferred: Set<String> = emptySet()) =
        EpgIdMatcher.match(name, index, countryHints = ChannelCountry.hints(name, category), preferred = preferred)

    // ---- names a panel gives, against guide names ----

    @Test
    fun `country tags in front of the name do not stop a match`() {
        val i = idx(GuideChannel("channel9brisbane.au", listOf("Channel 9 Brisbane")), GuideChannel("hrt1.hr", listOf("HRT 1")))
        assertEquals("hrt1.hr", match("|EX-YU| HRT 1 HD", i)?.epgId)
        assertEquals("hrt1.hr", match("CRO HRT 1", i)?.epgId)
        assertEquals("hrt1.hr", match("HR: HRT 1 FHD", i)?.epgId)
        assertEquals("hrt1.hr", match("HRT 1 (HR)", i)?.epgId)
        assertTrue(match("CRO HRT 1", i)!!.confident)
    }

    @Test
    fun `styled letters and superscripts read as plain letters`() {
        val i = idx(GuideChannel("hrt1.hr", listOf("HRT 1")))
        val m = match("|CRO| HRT 1 ᴴᴰ", i)
        assertEquals("hrt1.hr", m?.epgId)
        assertTrue(m!!.confident)
    }

    @Test
    fun `a guide that lists only ids still matches by the id spelled out`() {
        val i = idx(
            GuideChannel("hrt1.hr", listOf("hrt1.hr")),
            GuideChannel("redbulltv.au", listOf("redbulltv.au")),
            GuideChannel("SkySportsMainEvent.uk", listOf("SkySportsMainEvent.uk")),
        )
        assertEquals("hrt1.hr", match("|EX-YU| HRT 1 HD", i)?.epgId)
        assertEquals("redbulltv.au", match("AU| RED BULL TV", i)?.epgId)
        assertEquals("SkySportsMainEvent.uk", match("UK| Sky Sports Main Event FHD", i)?.epgId)
        assertTrue(match("AU| RED BULL TV", i)!!.confident)
    }

    @Test
    fun `the same name in two countries goes to the one the channel is tagged with`() {
        val i = idx(
            GuideChannel("arenasport1.rs", listOf("Arena Sport 1")),
            GuideChannel("arenasport1.hr", listOf("Arena Sport 1")),
        )
        assertEquals("arenasport1.hr", match("CRO ARENA SPORT 1", i)?.epgId)
        assertEquals("arenasport1.rs", match("SRB| ARENA SPORT 1", i)?.epgId)
    }

    @Test
    fun `a channel number never matches a different number`() {
        val i = idx(GuideChannel("arenasport1.hr", listOf("Arena Sport 1")))
        val m = match("CRO ARENA SPORT 10", i)
        assertTrue(m == null || !m.confident)
    }

    @Test
    fun `a plus in a brand is kept, so AMC+ is not AMC`() {
        val i = idx(GuideChannel("amc.us", listOf("AMC")), GuideChannel("amcplus.us", listOf("amcplus.us")))
        assertEquals("amcplus.us", match("US| AMC+", i)?.epgId)
        assertEquals("amc.us", match("US| AMC", i)?.epgId)
    }

    @Test
    fun `a nearly identical name is applied, a loose one only shown`() {
        val i = idx(GuideChannel("foxsportsracing.us", listOf("Fox Sports Racing Channel")))
        assertTrue(match("US| FOX SPORTS RACING", i)!!.confident)
        val i2 = idx(GuideChannel("foxsports1.us", listOf("Fox Sports 1 East")))
        val loose = match("FOX NEWS", i2)
        assertTrue(loose == null || !loose.confident)
    }

    @Test
    fun `a sibling channel on the line already carrying the id lends its name`() {
        // The guide spells the id; another channel on the same line carries it
        // with the panel's own spelling, so the gapped twin matches through it.
        val i = idx(
            GuideChannel("nine.brisbane", listOf("nine.brisbane")),
            GuideChannel("nine.brisbane", listOf("|AU|| CHANNEL 9 HD")),
        )
        val m = match("AU|| CHANNEL 9 HD", i, preferred = setOf("nine.brisbane"))
        assertEquals("nine.brisbane", m?.epgId)
        assertTrue(m!!.confident)
    }

    // ---- placeholders ----

    @Test
    fun `placeholder ids from panels count as no id`() {
        assertEquals("", EpgIds.clean("dummy.epg"))
        assertEquals("", EpgIds.clean(" NULL "))
        assertEquals("", EpgIds.clean("0"))
        assertEquals("", EpgIds.clean(null))
        assertEquals("hrt1.hr", EpgIds.clean(" hrt1.hr "))
    }

    // ---- reading a country ----

    @Test
    fun `country is read from prefixes, regions and categories`() {
        assertEquals(setOf("au"), ChannelCountry.hints("|AU|| CHANNEL 9 HD"))
        assertTrue("hr" in ChannelCountry.hints("|EX-YU| HRT 1"))
        assertTrue("rs" in ChannelCountry.hints("|EX-YU| HRT 1"))
        assertEquals(setOf("hr"), ChannelCountry.hints("CRO HRT 1"))
        assertEquals(setOf("us"), ChannelCountry.hints("US-S| CBS News"))
        assertTrue("au" in ChannelCountry.hints("Channel 9", "AUSTRALIA | Locals"))
        assertNull(ChannelCountry.fromEpgId("Nova.HD"))
        assertEquals("uk", ChannelCountry.fromEpgId("bbcone.uk"))
    }

    @Test
    fun `a Balkan and Australian line is not called United States`() {
        val line = buildList {
            repeat(20) { add(EpgSources.LineChannel("", "|EX-YU| HRT $it", "EX-YU | Info")) }
            repeat(15) { add(EpgSources.LineChannel("", "AU| CHANNEL $it", "Australia")) }
            repeat(5) { add(EpgSources.LineChannel("cbs$it.us", "US| CBS $it", "USA")) }
        }
        val s = EpgSources.suggestionsForLine(line)
        assertFalse(s.countries.first() == "United States")
        assertTrue("Croatia" in s.countries.take(3) || "Serbia" in s.countries.take(3))
        assertTrue("Australia" in s.countries)
        assertEquals(s.countries.first(), s.sources.first().label.substringBefore(" -"))
    }
}
