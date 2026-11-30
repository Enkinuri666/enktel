package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.epg.EpgSources

/**
 * Suggesting a community guide for a line, its own country first.
 *
 * The chips have to lead with the country the line actually is, read from its
 * tvg-ids, or a Croatian line is handed two dozen countries to scroll. These
 * pin the detection and the ordering; the URLs themselves were verified against
 * the mirror when the list was written.
 */
class EpgSourcesTest {

    @Test
    fun `country is read from the trailing code of tvg-ids`() {
        val ids = listOf("axn.hr", "HTV1.HD.hr", "rtl.de", "", "noidhere")
        val detected = EpgSources.detectCountries(ids)
        // hr appears twice, de once — most common first.
        assertEquals(listOf("hr", "de"), detected)
    }

    @Test
    fun `only countries we actually have a guide for are detected`() {
        // 'xx' is not a real guide; it must not appear as a suggestion.
        assertEquals(emptyList<String>(), EpgSources.detectCountries(listOf("thing.xx", "a.zz")))
    }

    @Test
    fun `the line's own country leads the suggestions`() {
        val ranked = EpgSources.suggestionsFor(listOf("axn.hr", "foo.hr", "bar.hr"))
        assertEquals("Croatia", ranked.first().label)
    }

    @Test
    fun `detected countries come in frequency order, ahead of the rest`() {
        val ranked = EpgSources.suggestionsFor(listOf("a.de", "b.de", "c.hr"))
        assertEquals("Germany", ranked[0].label) // de twice
        assertEquals("Croatia", ranked[1].label) // hr once
    }

    @Test
    fun `with no readable country, the catalogue is returned in its own order`() {
        val ranked = EpgSources.suggestionsFor(listOf("", "nope"))
        assertEquals(EpgSources.ALL, ranked)
    }

    @Test
    fun `every suggestion is listed once, nothing lost or duplicated by ranking`() {
        val ranked = EpgSources.suggestionsFor(listOf("x.hr", "y.de"))
        assertEquals(EpgSources.ALL.size, ranked.size)
        assertEquals(EpgSources.ALL.toSet(), ranked.toSet())
    }

    @Test
    fun `the all-countries file is always last`() {
        val ranked = EpgSources.suggestionsFor(listOf("x.hr"))
        assertNull(ranked.last().cc)
        assertTrue(ranked.last().label.startsWith("All countries"))
    }

    @Test
    fun `every per-country guide has a code and an https gz url`() {
        for (s in EpgSources.ALL) {
            assertTrue("bad url: ${s.url}", s.url.startsWith("https://") && s.url.endsWith(".xml.gz"))
            if (s.cc != null) {
                assertEquals(2, s.cc.length)
                assertEquals(s.cc, s.cc.lowercase())
            }
        }
        // Croatia is present, since it is the line that prompted all this.
        assertNotNull(EpgSources.ALL.firstOrNull { it.cc == "hr" })
    }
}
