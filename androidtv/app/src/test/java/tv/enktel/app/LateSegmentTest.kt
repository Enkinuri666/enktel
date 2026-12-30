package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Test
import tv.enktel.app.player.LateSegment

class LateSegmentTest {

    /** A ten-second segment of a 5 Mbps quality, on a channel that also comes in 800 kbps. */
    private fun late(kbps: Long, afterMs: Long, neededInMs: Long, bitrate: Int = 5_000_000, lowest: Int = 800_000) =
        LateSegment.rateWhenLate(
            bitrate, lowest, durationMs = 10_000, loadedBytes = kbps * afterMs / 8, elapsedMs = afterMs, neededInMs = neededInMs,
        ) / 1_000

    @Test
    fun aConnectionThatKeepsUpIsLeftAlone() {
        for (after in 0L..5_000L step 100) assertEquals(0, late(kbps = 12_000, afterMs = after, neededInMs = 20_000))
    }

    @Test
    fun aSlowSegmentWithTimeToSpareIsWaitedFor() {
        // 3 Mbps: about seventeen seconds for this one, and twenty in hand.
        assertEquals(0, late(kbps = 3_000, afterMs = 2_000, neededInMs = 20_000))
    }

    @Test
    fun aSegmentThatWillBeLateIsDropped() {
        assertEquals(500, late(kbps = 500, afterMs = 2_000, neededInMs = 20_000, lowest = 300_000))
        assertEquals("but not on the first sign of it", 0, late(kbps = 500, afterMs = 1_400, neededInMs = 20_000))
    }

    @Test
    fun nothingLowerToGoTo() {
        assertEquals(0, late(kbps = 500, afterMs = 2_000, neededInMs = 5_000, bitrate = 800_000))
        assertEquals("one quality", 0, late(kbps = 500, afterMs = 2_000, neededInMs = 5_000, lowest = 5_000_000))
        assertEquals("not advertised", 0, late(kbps = 500, afterMs = 2_000, neededInMs = 5_000, bitrate = -1))
    }

    @Test
    fun aSegmentThatIsNearlyThereIsWaitedFor() {
        // Late, but a second from done. Starting on another would take longer.
        assertEquals(0, late(kbps = 5_000, afterMs = 9_000, neededInMs = 0))
    }

    @Test
    fun aServerThatHasNotAnsweredIsNotASlowLine() {
        assertEquals(0, late(kbps = 0, afterMs = 4_000, neededInMs = 2_000))
    }
}
