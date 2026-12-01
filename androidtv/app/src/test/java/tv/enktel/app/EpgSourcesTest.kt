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

    // ---- the countries added for this line's US / AU / UK channels ----

    @Test
    fun `a US line is offered all three United States files, together and first`() {
        // The mirror splits the States into network, local and sports files;
        // offering only the first would leave most of a US lineup unguided.
        val ranked = EpgSources.suggestionsFor(listOf("ESPN.us", "CNN.us", "ABC.us"))
        val lifted = ranked.take(3)
        assertTrue("expected three us files first", lifted.all { it.cc == "us" })
        assertEquals("United States", lifted[0].label)
        assertEquals(3, EpgSources.ALL.count { it.cc == "us" })
    }

    @Test
    fun `an Australian line leads with Australia`() {
        assertEquals("Australia", EpgSources.suggestionsFor(listOf("ABCPerth.au", "Seven.au")).first().label)
    }

    @Test
    fun `a UK line leads with the United Kingdom`() {
        assertEquals("United Kingdom", EpgSources.suggestionsFor(listOf("Quest.Red.uk")).first().label)
    }

    @Test
    fun `a mixed line lifts every country it carries ahead of the rest`() {
        // us is the more common code, so its files lead; the uk file still
        // comes before any country this line does not carry at all.
        val ranked = EpgSources.suggestionsFor(listOf("a.us", "b.us", "c.uk"))
        assertEquals(listOf("us", "us", "us", "uk"), ranked.take(4).map { it.cc })
    }
}
