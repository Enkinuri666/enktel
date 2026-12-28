package tv.enktel.app.playback

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.enktel.app.EnktelApp
import tv.enktel.app.data.net.LineLimits
import tv.enktel.app.player.DecoderBlacklist
import tv.enktel.app.player.LiveRestarts
import tv.enktel.app.player.PlaybackFeatureFlags
import tv.enktel.app.player.PlayerEngine
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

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
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LiveChannelTest {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val main = Handler(Looper.getMainLooper())

    /** The test channel, one second of MPEG-TS to a file. Made by live-playback.yml. */
    private val seconds: List<ByteArray> by lazy {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        assets.list("live")!!.sorted().map { n -> assets.open("live/$n").use { it.readBytes() } }
    }

    @After fun noLine() = LineLimits.publish(0)

    /** The panel most lines are on: ten-second segments, one connection, the older one is dropped. */
    private fun panel(cutOnceAfterMs: Long = 0) = FakePanel(
        seconds, burstSec = 10, segmentSec = 10, cutOnceAfterMs = cutOnceAfterMs,
        maxConnections = 1, overLimit = FakePanel.OverLimit.RESET_OLDEST, overLimitLagMs = 2_000,
    )

    @Test fun aChannelIsOpenedOnceAndPlaysOn() {
        val r = play(panel(), forSec = 40)
        assertEquals("the app opened the channel more than once: $r", 1, r.streams.size)
        assertMovedOn(r, atLeastSec = 30)
        assertEquals(0, r.restarts.count)
    }

    @Test fun theOtherNetworkStackIsNoDifferent() {
        // Only a line with room for it gets the experimental stack.
        val r = play(FakePanel(seconds, burstSec = 10, segmentSec = 10), forSec = 40, httpEngine = true, line = 0)
        assertEquals("the app opened the channel more than once: $r", 1, r.streams.size)
        assertMovedOn(r, atLeastSec = 30)
    }

    @Test fun aPanelThatIsQuietForLongerThanUsualIsNotHungUpOn() {
        val r = play(FakePanel(seconds, burstSec = 14, segmentSec = 14), forSec = 45)
        assertEquals("the app hung up on a healthy channel: $r", 1, r.streams.size)
        assertMovedOn(r, atLeastSec = 33)
    }

    @Test fun aRealDropoutComesBackAndIsCounted() {
        val r = play(panel(cutOnceAfterMs = 15_000), forSec = 45)
        assertEquals("one dropout, one restart: $r", 2, r.streams.size)
        assertEquals(1, r.restarts.count)
        assertEquals(LiveRestarts.Cause.CONNECTION_LOST, r.restarts.lastCause)
        // A panel starts a new connection with its last segment again, so one
        // dropout may repeat up to one segment, once.
        assertMovedOn(r, atLeastSec = 30, replayedUpToMs = 10_000)
    }

    @Test fun aChannelOnAnEngineBuiltForFilmsDoesNotReplayItself() {
        // A channel opened while a film is still docked plays on the film's
        // engine, disk cache and all.
        val r = play(FakePanel(seconds, cutOnceAfterMs = 12_000), forSec = 40, engineForLive = false)
        assertMovedOn(r, atLeastSec = 26)
    }

    private fun assertMovedOn(r: Report, atLeastSec: Int, replayedUpToMs: Long = 2_000) {
        assertNull("gave up: $r", r.error)
        assertTrue("the channel played the same seconds again: $r", r.replayedMs < replayedUpToMs)
        assertTrue("the channel got no further than ${r.reachedMs / 1000}s: $r", r.reachedMs >= atLeastSec * 1000L)
    }

    private data class Report(
        /** Every connection the app made for the channel. */
        val streams: List<FakePanel.Stream>,
        /** How far into the broadcast the picture got. */
        val reachedMs: Long,
        /** Time spent showing seconds that had been shown already. */
        val replayedMs: Long,
        val restarts: LiveRestarts.Snapshot,
        val error: String?,
    )

    private fun play(
        panel: FakePanel,
        forSec: Int,
        engineForLive: Boolean = true,
        httpEngine: Boolean = false,
        /** The connections the line says it allows; 0 when it does not say. */
        line: Int = 1,
    ): Report {
        DecoderBlacklist.clear()
        // Cleared so the picture goes to the emulator's hardware decoder, which
        // stops dead when it is handed a frame in pieces. That is the point.
        LineLimits.publish(line)
        val http = (ctx.applicationContext as EnktelApp).graph.streamHttp
        val reader = ImageReader.newInstance(320, 240, ImageFormat.PRIVATE, 5)
        reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.close() } }, main)
        val engine = onMain {
            PlayerEngine(
                ctx, http, "balanced", live = engineForLive,
                flags = PlaybackFeatureFlags(httpEngineForLive = httpEngine),
            ).also {
                it.player.setVideoSurface(reader.surface)
                it.playCandidates(listOf("${panel.base}/live/u/p/1.ts"), live = true)
            }
        }
        var reached = 0L
        var replayed = 0L
        val end = System.currentTimeMillis() + forSec * 1000L
        while (System.currentTimeMillis() < end) {
            val at = onMain { engine.push(); if (engine.player.isPlaying) engine.player.currentPosition else -1L }
            if (at >= 0) {
                // The clock takes a moment to follow the sound after a restart.
                if (at < reached - 700) replayed += STEP_MS
                reached = maxOf(reached, at)
            }
            Thread.sleep(STEP_MS)
        }
        val report = onMain {
            Report(panel.streams.toList(), reached, replayed, engine.diagnostics.value.restarts, engine.error.value)
        }
        onMain { engine.release() }
        panel.close()
        reader.close()
        Log.i(TAG, "$report")
        return report
    }

    private fun <T> onMain(block: () -> T): T {
        var out: Result<T>? = null
        val done = CountDownLatch(1)
        main.post { out = runCatching(block); done.countDown() }
        done.await(20, TimeUnit.SECONDS)
        return out!!.getOrThrow()
    }

    private companion object {
        const val TAG = "LiveChannelTest"
        const val STEP_MS = 250L
    }
}
