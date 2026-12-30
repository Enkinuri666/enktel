package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.player.LivePatience

class LivePatienceTest {

    private var now = 5_000_000L
    private val patience = LivePatience()

    private fun watch(seconds: Int, moving: Boolean = true) = repeat(seconds) {
        now += 1_000
        patience.onTick(now, moving)
    }

    /** The channel breaks, is tried again after each wait, and fails each time. */
    private fun waitsUntilGivenUp(): List<Long> = buildList {
        while (true) {
            val wait = patience.onBroken(now) ?: break
            add(wait)
            now += wait + 2_000
            patience.onTick(now, false)
        }
    }

    @Test
    fun aChannelThatBreaksEveryFewMinutesNeverStops() {
        watch(60)
        // A day of it: far more than the eight times it used to survive.
        repeat(300) {
            assertEquals("break $it", 0L, patience.onBroken(now))
            watch(3, moving = false)
            watch(285)
        }
    }

    @Test
    fun oneThatStaysAwayIsTriedLessAndLessOften() {
        watch(600)
        val waits = waitsUntilGivenUp()
        assertEquals(listOf(0L, 1_000L, 2_000L, 4_000L, 8_000L, 15_000L, 30_000L, 30_000L), waits.take(8))
        assertTrue("half an hour, not a panel hammered: ${waits.size}", waits.size in 50..70)
    }

    @Test
    fun aMomentOfPictureDoesNotStartTheCountAgain() {
        watch(600)
        repeat(6) { patience.onBroken(now); watch(5) }
        assertEquals(30_000L, patience.onBroken(now))
        watch(31)
        assertEquals(0L, patience.onBroken(now))
    }

    @Test
    fun aChannelThatFlickersIsStillNotGivenUpOn() {
        watch(600)
        // Ten seconds of picture between breaks, for three hours.
        repeat(300) {
            val wait = patience.onBroken(now)
            assertTrue(wait != null)
            now += wait!!
            watch(2, moving = false)
            watch(10)
        }
    }

    @Test
    fun aChannelProvesItselfWithHalfAMinuteOfPicture() {
        watch(20)
        assertFalse(patience.hasProvedItself)
        watch(20, moving = false)
        watch(12)
        assertTrue(patience.hasProvedItself)
        patience.onBroken(now)
        assertTrue("and stays proved", patience.hasProvedItself)
        patience.reset()
        assertFalse("until the next channel", patience.hasProvedItself)
    }

    @Test
    fun theViewerHearsWhyAfterTwentySeconds() {
        assertFalse(patience.shouldSayWhy(now))
        watch(60)
        patience.onBroken(now)
        assertFalse(patience.shouldSayWhy(now + 19_000))
        assertTrue(patience.shouldSayWhy(now + 20_000))
        watch(1)
        assertFalse(patience.shouldSayWhy(now))
    }

    @Test
    fun aNewNetworkIsTriedAtOnce() {
        watch(60)
        repeat(6) { patience.onBroken(now) }
        patience.onNewNetwork()
        assertEquals(0L, patience.onBroken(now))
        watch(30 * 60 + 1, moving = false)
        assertNull(patience.onBroken(now))
    }

    @Test
    fun aPauseIsNotAChannelThatHasGone() {
        watch(60)
        repeat(3_600) { now += 1_000; patience.onTick(now, moving = false, wanted = false) }
        assertFalse(patience.shouldSayWhy(now))
        assertEquals(0L, patience.onBroken(now))
    }

    @Test
    fun aTelevisionThatSleptGoesOn() {
        watch(60)
        now += 8 * 3_600_000L
        assertEquals(0L, patience.onBroken(now))
        assertFalse(patience.shouldSayWhy(now + 1_000))
    }
}
