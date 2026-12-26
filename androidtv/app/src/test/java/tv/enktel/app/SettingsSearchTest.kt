package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.enktel.app.ui.screens.settingsCategoryFor

/**
 * "Find a setting" jumps to the right tab from what a setting does, not from
 * which of eight categories a viewer happens to guess.
 */
class SettingsSearchTest {

    @Test fun `a term in a category's keywords jumps to that category`() {
        assertEquals("Playback", settingsCategoryFor("subtitle"))
        assertEquals("Playback", settingsCategoryFor("buffer"))
        assertEquals("Parental", settingsCategoryFor("pin"))
        assertEquals("Downloads & recording", settingsCategoryFor("download"))
        assertEquals("Appearance", settingsCategoryFor("theme"))
    }

    @Test fun `a category name still matches`() {
        assertEquals("Network", settingsCategoryFor("network"))
        assertEquals("Help & about", settingsCategoryFor("version"))
    }

    @Test fun `too-short or unmatched queries return null`() {
        assertNull(settingsCategoryFor(""))
        assertNull(settingsCategoryFor("x"))
        assertNull(settingsCategoryFor("zzzzznope"))
    }
}
