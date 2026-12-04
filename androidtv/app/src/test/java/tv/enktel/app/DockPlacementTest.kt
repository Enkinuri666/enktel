package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.ui.player.DockCorner
import tv.enktel.app.ui.player.DockPlacement

/**
 * Where the docked window goes, now that it takes real space beside the shell
 * instead of floating over it.
 *
 * The arithmetic is worth pinning because two places depend on agreeing about
 * it: the host reserves the column, the composable draws into it. A width that
 * disagreed between them would show as a window hanging out of its own slot.
 */
class DockPlacementTest {

    @Test
    fun `the corner decides which side the column goes`() {
        assertTrue(DockPlacement.atStart(DockCorner.TOP_START))
        assertTrue(DockPlacement.atStart(DockCorner.BOTTOM_START))
        assertFalse(DockPlacement.atStart(DockCorner.TOP_END))
        assertFalse(DockPlacement.atStart(DockCorner.BOTTOM_END))
    }

    @Test
    fun `the corner decides which end of that column it sits at`() {
        assertTrue(DockPlacement.atBottom(DockCorner.BOTTOM_START))
        assertTrue(DockPlacement.atBottom(DockCorner.BOTTOM_END))
        assertFalse(DockPlacement.atBottom(DockCorner.TOP_START))
        assertFalse(DockPlacement.atBottom(DockCorner.TOP_END))
    }

    /**
     * Side and end are independent — every corner is a distinct combination.
     * If one of these collapsed, two corners would dock to the same place and
     * the setting would appear to do nothing.
     */
    @Test
    fun `the four corners are four different placements`() {
        val placements = DockCorner.values().map {
            DockPlacement.atStart(it) to DockPlacement.atBottom(it)
        }
        assertEquals(4, placements.toSet().size)
    }

    @Test
    fun `the size step scales the window against the shortest edge`() {
        // A 720 dp shortest edge: small / medium / large are distinct and
        // ordered, and none of them is the whole screen.
        val small = DockPlacement.widthDp(0, 720f)
        val medium = DockPlacement.widthDp(1, 720f)
        val large = DockPlacement.widthDp(2, 720f)
        assertTrue("$small < $medium", small < medium)
        assertTrue("$medium < $large", medium < large)
        // Even "large" is the clamp, not a share of a big screen.
        assertEquals(420f, large, 0.01f)
    }

    /**
     * The clamp matters more than it did. As an overlay an oversized window
     * covered the screen; as a column it *takes* the screen, leaving the shell
     * squeezed into what is left.
     */
    @Test
    fun `the window is clamped at both ends whatever the display`() {
        // A huge panel: 0.62 of 2000 would be 1240 dp of dock.
        assertEquals(420f, DockPlacement.widthDp(2, 2000f), 0.01f)
        // A small phone in portrait: 0.34 of 320 would be 109 dp, too narrow
        // for the transport row to be read.
        assertEquals(150f, DockPlacement.widthDp(0, 320f), 0.01f)
    }

    @Test
    fun `an unknown size step is treated as medium`() {
        assertEquals(DockPlacement.widthDp(1, 720f), DockPlacement.widthDp(7, 720f), 0.01f)
        assertEquals(DockPlacement.widthDp(1, 720f), DockPlacement.widthDp(-1, 720f), 0.01f)
    }
}
