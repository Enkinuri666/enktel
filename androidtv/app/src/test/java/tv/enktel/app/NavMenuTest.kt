package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.ui.components.FULL_ITEMS
import tv.enktel.app.ui.components.MORE_ITEM
import tv.enktel.app.ui.components.SECTION_TABS
import tv.enktel.app.ui.components.allReachableItems
import tv.enktel.app.ui.components.navItemsFor
import tv.enktel.app.ui.mobile.MOBILE_TABS

/**
 * EnkTel 2 has one menu and section tabs, and nothing may fall out of both.
 *
 * Before EnkTel 2 there was a short menu, a long menu, a More grid on the
 * television and a More sheet on the phone, and the same destination could be
 * in three of them at once. Now a destination is either on the menu or on a
 * section's tab strip. A destination in neither is one nobody can reach: no
 * crash, no log, just a feature that is gone.
 */
class NavMenuTest {

    /** Every screen the menus used to offer, by route. None may become unreachable. */
    private val everyDestination = listOf(
        "home", "channels", "guide", "sports", "mediaHub", "movies", "series", "downloads",
        "settings", "discover", "recordings", "catchup", "comingSoon", "watchlist", "lists", "search",
    )

    @Test
    fun `every destination is reachable from the menu or a section`() {
        val reachable = allReachableItems().map { it.route }.toSet()
        val missing = everyDestination.filter { it !in reachable }
        assertTrue("unreachable: $missing", missing.isEmpty())
    }

    @Test
    fun `the menu is one list, whatever the old preference says`() {
        assertEquals(FULL_ITEMS, navItemsFor(true))
        assertEquals(FULL_ITEMS, navItemsFor(false))
    }

    @Test
    fun `the menu stays short`() {
        assertTrue("${FULL_ITEMS.size} entries is a list of screens, not a menu", FULL_ITEMS.size <= 9)
    }

    @Test
    fun `the main destinations are on the menu, in order`() {
        // Changing the claim is fine; changing it by accident is not.
        assertEquals(
            listOf("search", "home", "live", "guide", "sports", "movies", "series", "library", "settings"),
            FULL_ITEMS.map { it.id },
        )
    }

    @Test
    fun `more is no longer on any menu`() {
        assertTrue(FULL_ITEMS.none { it.id == MORE_ITEM.id })
        assertTrue(SECTION_TABS.values.flatten().none { it.id == MORE_ITEM.id })
    }

    @Test
    fun `no destination appears twice in the menu or in one section`() {
        val ids = FULL_ITEMS.map { it.route }
        assertEquals("duplicate in $ids", ids.size, ids.toSet().size)
        SECTION_TABS.forEach { (section, tabs) ->
            val routes = tabs.map { it.route }
            assertEquals("duplicate in $section: $routes", routes.size, routes.toSet().size)
        }
    }

    @Test
    fun `live tv carries the guide, what is on now and catch-up`() {
        val live = SECTION_TABS.getValue("live").map { it.route }
        assertEquals(listOf("channels", "guide", "mediaHub", "catchup"), live)
    }

    @Test
    fun `movies and series share one strip with platforms and coming soon`() {
        val vod = SECTION_TABS.getValue("vod").map { it.route }
        assertEquals(listOf("movies", "series", "discover", "comingSoon"), vod)
    }

    @Test
    fun `library holds the viewer's own things`() {
        val library = SECTION_TABS.getValue("library").map { it.route }.toSet()
        assertEquals(setOf("watchlist", "lists", "downloads", "recordings"), library)
    }

    @Test
    fun `every entry routes somewhere and has a name`() {
        for (item in allReachableItems() + MORE_ITEM) {
            assertTrue("${item.id} has no route", item.route.isNotBlank())
            assertTrue("${item.id} has no label", item.label.isNotBlank())
        }
    }

    @Test
    fun `every destination is reachable on a phone`() {
        // The bar, plus the Search and Settings buttons every main screen
        // carries, plus the section tabs.
        val reachable = MOBILE_TABS.map { it.route }.toSet() + setOf("search", "settings") +
            SECTION_TABS.values.flatten().map { it.route }
        val missing = everyDestination.filter { it !in reachable }
        assertTrue("unreachable on a phone: $missing", missing.isEmpty())
    }
}
