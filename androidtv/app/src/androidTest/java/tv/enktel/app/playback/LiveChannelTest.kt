package tv.enktel.app.playback

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.enktel.app.data.net.LineLimits
import tv.enktel.app.playback.FakePanel.OverLimit
import tv.enktel.app.playback.FakePanel.Rules
import tv.enktel.app.playback.TestViewer.Seen
import tv.enktel.app.playback.TestViewer.Setup
import tv.enktel.app.player.LiveRestarts

/**
 * A live channel, played by the app's real engine from a panel on this device.
 *
 * What these hold is what a viewer sees: the channel keeps moving forward, the
 * app opens it once, and a real dropout still comes back. The decisions behind
 * that have unit tests; this is where the player, the network stack and the
 * panel meet, which is where the first few seconds of every channel used to
 * play over and over with nothing reported wrong.
 */
@RunWith(AndroidJUnit4::class)
class LiveChannelTest {

    @After fun noLine() = LineLimits.publish(0)

    /** The panel most lines are on: ten-second segments, one connection, the older one is dropped. */
    private val oneViewer = Rules(
        burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = OverLimit.RESET_OLDEST, overLimitLagMs = 2_000,
    )

    @Test fun aChannelIsOpenedOnceAndPlaysOn() {
        val s = watch(oneViewer, Setup(40))
        assertEquals("the app opened the channel more than once: $s", 1, s.streams.size)
        assertPlaysOn(s)
        assertEquals(0, s.restarts.count)
    }

    @Test fun theOtherNetworkStackIsNoDifferent() {
        // Only a line with room for it gets the experimental stack.
        val s = watch(Rules(burstSec = 10, segmentSec = 10), Setup(40, httpEngine = true, line = 0))
        assertEquals("the app opened the channel more than once: $s", 1, s.streams.size)
        assertPlaysOn(s)
    }

    @Test fun aPanelThatIsQuietForLongerThanUsualIsNotHungUpOn() {
        val s = watch(Rules(burstSec = 14, segmentSec = 14), Setup(45))
        assertEquals("the app hung up on a healthy channel: $s", 1, s.streams.size)
        assertPlaysOn(s)
    }

    @Test fun aRealDropoutIsCountedAndNotSeen() {
        val s = watch(oneViewer.copy(cutOnceAfterMs = 15_000), Setup(45))
        assertEquals("one dropout, one restart: $s", 2, s.streams.size)
        assertEquals(1, s.restarts.count)
        assertEquals(1, s.restarts.unseen)
        assertEquals(LiveRestarts.Cause.CONNECTION_LOST, s.restarts.lastCause)
        // The panel starts the new connection with its last segment again.
        assertTrue("$s", s.streams[1].firstSecond < s.streams[0].firstSecond + s.streams[0].sentSeconds)
        assertPlaysOn(s)
    }

    @Test fun aPanelThatKeepsHangingUpDoesNotStopTheChannel() {
        // Three times as often as the app used to put up with in all.
        val s = watch(oneViewer.copy(endEveryMs = 8_000), Setup(200))
        assertTrue("$s", s.streams.size > 16)
        assertPlaysOn(s)
        assertEquals(LiveRestarts.Cause.PANEL_CLOSED, s.restarts.lastCause)
    }

    @Test fun aPanelThatStillCountsTheLastConnectionIsAskedAgain() {
        for (code in listOf(458, 403)) {
            val s = watch(
                oneViewer.copy(cutOnceAfterMs = 20_000, overLimit = OverLimit.REFUSE_NEW, releaseLagMs = 4_000, refuseCode = code),
                Setup(45, minBufferMs = 8_000),
            )
            assertTrue("it was refused: $s", s.refusals > 0)
            assertPlaysOn(s, stalledUpToMs = 2_500)
        }
    }

    @Test fun aSourceThatStartsItsClockAgainPlaysOn() {
        for (seconds in listOf(-60L, 3_600L)) {
            // Thirty seconds in. LEAD_IN_SEC is where the broadcast is when the test begins.
            val from = FakePanel.LEAD_IN_SEC + 30
            val s = watch(oneViewer.copy(clockShift = { if (it >= from) seconds * 90_000 else 0 }), Setup(60))
            assertEquals("$s", 1, s.streams.size)
            assertPlaysOn(s)
        }
    }

    @Test fun anHlsChannelPlaysOn() {
        for (dates in listOf(false, true)) assertPlaysOn(watch(Rules(hlsDates = dates), Setup(75, "m3u8")))
    }

    @Test fun anHlsChannelOutlivesItsAddress() {
        val s = watch(Rules(hlsSegmentSec = 4, tokenLifeMs = 25_000), Setup(90, "m3u8"))
        assertTrue("its address ran out: $s", s.refusals > 0)
        assertPlaysOn(s)
    }

    @Test fun anHlsChannelFollowsTheConnection() {
        // Plenty, then too little for all but the lowest quality, then plenty.
        val slow = 45_000L..95_000L
        for (segmentSec in listOf(4, 10)) {
            val s = watch(
                Rules(hlsSegmentSec = segmentSec, linkBps = { if (it in slow) 700_000 else 12_000_000 }),
                Setup(165, "m3u8", line = 0, without = TestViewer.KEEPS_THE_FIRST_SIZE), "low", "mid", "high",
            )
            assertPlaysOn(s)
            val heights = s.heights.map { it.second }
            val best = FakePanel.QUALITIES.last().second
            val least = FakePanel.QUALITIES.first().second
            assertTrue("best while there is room: $s", s.heights.any { it.first < slow.first && it.second == best })
            assertTrue("least while there is not: $s", s.heights.any { it.first in slow.first..slow.last + 30_000 && it.second == least })
            assertEquals("and the best again: $s", best, heights.last())
        }
    }

    @Test fun aChannelOnAnEngineBuiltForFilmsDoesNotReplayItself() {
        // A channel opened while a film is still docked plays on the film's
        // engine, disk cache and all.
        val s = watch(Rules(cutOnceAfterMs = 12_000), Setup(40, engineForLive = false))
        assertPlaysOn(s, stalledUpToMs = 1_000)
    }

    private fun watch(rules: Rules, setup: Setup, vararg qualities: String = arrayOf("low")): Seen =
        TestViewer.watch(FakePanel(qualities.map(TestChannel::quality), rules), setup)
            .also { "$it".chunked(3_500).forEach { part -> Log.i("LiveChannelTest", part) } }

    private fun assertPlaysOn(s: Seen, replayedUpToMs: Long = 1_000, stalledUpToMs: Long = 0) {
        assertNull("gave up: $s", s.error)
        assertTrue("no picture: $s", s.pictures > 200)
        assertTrue("the channel played the same seconds again: $s", s.replayedMs <= replayedUpToMs)
        assertTrue("the picture stood still: $s", s.stalledMs <= stalledUpToMs)
        assertTrue("the channel had stopped: $s", s.stillMs < 2_000)
    }
}
