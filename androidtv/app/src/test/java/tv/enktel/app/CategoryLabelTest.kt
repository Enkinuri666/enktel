package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.enktel.app.data.repo.ChannelFilters

/**
 * Category chips read the way a person would write the group, not the way the
 * panel's back office named it. Live TV opened on `|AU| ● AUSTRALIA`,
 * `|AU| ● STANEVENT` and so on: pipes, bullets and capitals on every chip.
 */
class CategoryLabelTest {

    @Test
    fun `the country tag goes when the name already says it`() {
        assertEquals("Australia", ChannelFilters.categoryLabel("|AU| ● AUSTRALIA"))
    }

    @Test
    fun `the country tag stays as a short prefix otherwise`() {
        assertEquals("AU · Stanevent", ChannelFilters.categoryLabel("|AU| ● STANEVENT"))
        assertEquals("UK · Sky Sports HD", ChannelFilters.categoryLabel("[UK] SKY SPORTS HD"))
    }

    @Test
    fun `mixed case is left as the provider wrote it`() {
        assertEquals("EN · DramaBite", ChannelFilters.categoryLabel("|EN| ● DramaBite"))
    }

    @Test
    fun `shouting is calmed but formats stay upper case`() {
        assertEquals("Original Amazon 4K Multi", ChannelFilters.categoryLabel("● ORIGINAL AMAZON 4K MULTI"))
        assertEquals("EX-YU: Sport", ChannelFilters.categoryLabel("EX-YU: SPORT"))
    }

    @Test
    fun `a plain name is untouched`() {
        assertEquals("Sport", ChannelFilters.categoryLabel("Sport"))
    }

    @Test
    fun `a name that is only a tag is shown rather than blanked`() {
        assertEquals("|AU|", ChannelFilters.categoryLabel("|AU|"))
    }
}
