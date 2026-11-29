package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.enktel.app.player.PlaybackSpeeds

/**
 * The speed-cycle the player's Speed button steps through.
 *
 * The old cycle only ever went faster; these pin the slow step, the wrap-around,
 * and the guard that snaps an off-list speed back to normal rather than leaving
 * the button stuck.
 */
class PlaybackSpeedsTest {

    @Test
    fun `the cycle includes a slow step below normal`() {
        assertEquals(0.75f, PlaybackSpeeds.STEPS.first())
    }

    @Test
    fun `next steps up through the list`() {
        assertEquals(1f, PlaybackSpeeds.next(0.75f))
        assertEquals(1.25f, PlaybackSpeeds.next(1f))
        assertEquals(1.5f, PlaybackSpeeds.next(1.25f))
        assertEquals(2f, PlaybackSpeeds.next(1.5f))
    }

    @Test
    fun `the top of the cycle wraps back to the slow step`() {
        assertEquals(0.75f, PlaybackSpeeds.next(2f))
    }

    @Test
    fun `an off-list speed snaps back to normal`() {
        assertEquals(PlaybackSpeeds.NORMAL, PlaybackSpeeds.next(1.9f))
        assertEquals(PlaybackSpeeds.NORMAL, PlaybackSpeeds.next(0f))
    }

    @Test
    fun `labels trim trailing zeros`() {
        assertEquals("1x", PlaybackSpeeds.label(1f))
        assertEquals("2x", PlaybackSpeeds.label(2f))
        assertEquals("0.75x", PlaybackSpeeds.label(0.75f))
        assertEquals("1.5x", PlaybackSpeeds.label(1.5f))
    }
}
