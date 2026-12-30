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

    @Test fun aRealDropoutComesBackAndIsCounted() {
        val s = watch(oneViewer.copy(cutOnceAfterMs = 15_000), Setup(45))
        assertEquals("one dropout, one restart: $s", 2, s.streams.size)
        assertEquals(1, s.restarts.count)
        assertEquals(LiveRestarts.Cause.CONNECTION_LOST, s.restarts.lastCause)
        // A panel starts a new connection with its last segment again, so one
        // dropout may repeat up to one segment, once.
        assertPlaysOn(s, replayedUpToMs = 10_000, stalledUpToMs = 8_000)
    }

    @Test fun aChannelOnAnEngineBuiltForFilmsDoesNotReplayItself() {
        // A channel opened while a film is still docked plays on the film's
        // engine, disk cache and all.
        val s = watch(Rules(cutOnceAfterMs = 12_000), Setup(40, engineForLive = false))
        assertPlaysOn(s, stalledUpToMs = 8_000)
    }

    private fun watch(rules: Rules, setup: Setup): Seen =
        TestViewer.watch(FakePanel(listOf(TestChannel.quality("low")), rules), setup).also { Log.i("LiveChannelTest", "$it") }

    private fun assertPlaysOn(s: Seen, replayedUpToMs: Long = 1_000, stalledUpToMs: Long = 0) {
        assertNull("gave up: $s", s.error)
        assertTrue("no picture: $s", s.pictures > 200)
        assertTrue("the channel played the same seconds again: $s", s.replayedMs <= replayedUpToMs)
        assertTrue("the picture stood still: $s", s.stalledMs <= stalledUpToMs)
        assertTrue("the channel had stopped: $s", s.stillMs < 2_000)
    }
}
