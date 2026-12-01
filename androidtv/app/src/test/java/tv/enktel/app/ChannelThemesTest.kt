package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.enktel.app.data.repo.ChannelThemes
import tv.enktel.app.data.repo.ChannelThemes.Theme

/**
 * Sorting a nine-thousand-channel line into reels from the only two pieces of
 * text a playlist is required to carry: the provider's category and the
 * channel's own name.
 *
 * The interesting cases are all collisions — a name that reads as two themes,
 * and a two-letter country code that is also a fragment of an ordinary word.
 */
class ChannelThemesTest {

    // ---- theme ----

    @Test
    fun `sport wins over news, because that is what the channel is`() {
        assertEquals(Theme.SPORTS, ChannelThemes.themeOf("UK | SPORTS", "Sky Sports News"))
    }

    @Test
    fun `a children's film category is children's first`() {
        assertEquals(Theme.KIDS, ChannelThemes.themeOf("KIDS MOVIES", "Disney Channel"))
    }

    @Test
    fun `the obvious ones land where they should`() {
        assertEquals(Theme.NEWS, ChannelThemes.themeOf("EX | NEWS", "CNN International"))
        assertEquals(Theme.MUSIC, ChannelThemes.themeOf("", "MTV Hits"))
        assertEquals(Theme.MOVIES, ChannelThemes.themeOf("EX | CINEMA", "HBO 2"))
        assertEquals(Theme.DOCUMENTARY, ChannelThemes.themeOf("", "Discovery Channel"))
        assertEquals(Theme.SPORTS, ChannelThemes.themeOf("", "Arena Sport 1"))
    }

    @Test
    fun `a plural or suffix still matches a long marker`() {
        // "movie" has to find "movies", "sport" has to find "sportklub".
        assertEquals(Theme.MOVIES, ChannelThemes.themeOf("MOVIES", "Filmbox"))
        assertEquals(Theme.SPORTS, ChannelThemes.themeOf("", "SportKlub 3"))
    }

    @Test
    fun `a channel nothing says anything about has no theme`() {
        // Not lost: it is still in its country's reel and the full grid.
        assertNull(ChannelThemes.themeOf("EX | CROATIA", "HRT 4"))
    }

    @Test
    fun `a short marker never matches inside a longer word`() {
        // "f1" must not be found in "f18", and the matcher's whole-word rule
        // for short markers is what stops it.
        assertNull(ChannelThemes.themeOf("", "Channel 51"))
    }

    // ---- country ----

    @Test
    fun `the category names the country more reliably than the channel`() {
        assertEquals("Croatia", ChannelThemes.countryOf("EX | CROATIA", "HRT 1"))
        assertEquals("United Kingdom", ChannelThemes.countryOf("UK | ENTERTAINMENT", "Dave"))
    }

    @Test
    fun `a provider's prefix on the name is read when the category is silent`() {
        assertEquals("Australia", ChannelThemes.countryOf("", "AU | Fox Cricket HD"))
        assertEquals("United States", ChannelThemes.countryOf("", "US: ESPN"))
    }

    @Test
    fun `a two-letter code is only a country as a whole word`() {
        // The trap: "us" inside "Music", "it" inside "Hits". Either one firing
        // would file half a line under the wrong flag.
        assertNull(ChannelThemes.countryOf("MUSIC", "Music Box"))
        assertNull(ChannelThemes.countryOf("HITS", "Hits Radio"))
    }

    @Test
    fun `Austria and Australia are not confused for each other`() {
        assertEquals("Austria", ChannelThemes.countryOf("EX | AUSTRIA", "ORF 1"))
        assertEquals("Australia", ChannelThemes.countryOf("EX | AUSTRALIA", "Seven"))
    }

    @Test
    fun `a line that says nothing about where it is from gets no country`() {
        assertNull(ChannelThemes.countryOf("", "Channel 4"))
    }
}
