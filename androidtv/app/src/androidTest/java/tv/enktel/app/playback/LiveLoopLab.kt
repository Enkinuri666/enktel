package tv.enktel.app.playback

import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.Player
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Test
import org.junit.runner.RunWith
import tv.enktel.app.EnktelApp
import tv.enktel.app.player.DecoderBlacklist
import tv.enktel.app.player.PlaybackFeatureFlags
import tv.enktel.app.player.PlayerEngine
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Exploration: how the real engine behaves against each kind of panel. Reports, asserts nothing. */
@RunWith(AndroidJUnit4::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class LiveLoopLab {

    private val ctx = InstrumentationRegistry.getInstrumentation().targetContext
    private val main = Handler(Looper.getMainLooper())

    private val seconds: List<ByteArray> by lazy {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        assets.list("live")!!.sorted().map { n -> assets.open("live/$n").use { it.readBytes() } }
    }

    private class Case(
        val name: String,
        val profile: String = "balanced",
        val minMs: Int = 8_000,
        val httpEngine: Boolean = false,
        val line: Int = 0,
        val panel: (List<ByteArray>) -> FakePanel,
    )

    @Test fun report() {
        val reset = FakePanel.OverLimit.RESET_OLDEST
        val close = FakePanel.OverLimit.CLOSE_OLDEST
        val starve = FakePanel.OverLimit.STARVE_OLDEST
        val cases = listOf(
            Case("okhttp-s10-free") { FakePanel(it, burstSec = 10, segmentSec = 10) },
            Case("okhttp-s10-reset0", line = 1) { FakePanel(it, burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = reset) },
            Case("okhttp-s10-reset2", line = 1) { FakePanel(it, burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = reset, overLimitLagMs = 2_000) },
            Case("okhttp-s10-close2", line = 1) { FakePanel(it, burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = close, overLimitLagMs = 2_000) },
            Case("okhttp-s10-starve", line = 1) { FakePanel(it, burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = starve) },
            Case("okhttp-cont-reset2", line = 1) { FakePanel(it, burstSec = 10, maxConnections = 1, overLimit = reset, overLimitLagMs = 2_000) },
            Case("okhttp-s14-free") { FakePanel(it, burstSec = 14, segmentSec = 14) },
            Case("okhttp-s10-other", line = 1) { FakePanel(it, burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = reset, otherDeviceEveryMs = 9_000) },
            Case("okhttp-s10-dropout", line = 1) { FakePanel(it, burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = reset, cutOnceAfterMs = 15_000) },
            Case("cronet-s10-free", httpEngine = true) { FakePanel(it, burstSec = 10, segmentSec = 10) },
            Case("cronet-s10-reset2", httpEngine = true, line = 1) { FakePanel(it, burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = reset, overLimitLagMs = 2_000) },
            Case("okhttp-large-b4", profile = "large", minMs = 0) { FakePanel(it, burstSec = 4) },
            Case("okhttp-large-b4-dropout", profile = "large", minMs = 0) { FakePanel(it, burstSec = 4, cutOnceAfterMs = 12_000) },
            Case("okhttp-default-b6", minMs = 0) { FakePanel(it, burstSec = 6) },
        )
        val args = InstrumentationRegistry.getArguments()
        val shard = args.getString("shard")?.toIntOrNull() ?: 0
        val shards = args.getString("shards")?.toIntOrNull() ?: 1
        if (shard == 0) control()
        cases.filterIndexed { i, _ -> i % shards == shard }.forEach { c ->
            try { run(c) } catch (t: Throwable) { Log.e(TAG, "${c.name} failed", t) }
        }
    }

    /** A plain ExoPlayer, none of the app's code, on the same picture and the emulator's own decoder. */
    private fun control() {
        val panel = FakePanel(seconds)
        val reader = ImageReader.newInstance(320, 240, ImageFormat.PRIVATE, 5)
        reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.close() } }, main)
        val p = onMain {
            androidx.media3.exoplayer.ExoPlayer.Builder(ctx).build().apply {
                setVideoSurface(reader.surface)
                setMediaItem(androidx.media3.common.MediaItem.fromUri("${panel.base}/live/u/p/1.ts"))
                prepare(); play()
            }
        }
        var decoder = ""
        onMain {
            p.addAnalyticsListener(object : AnalyticsListener {
                override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, a: Long, b: Long) { decoder = name }
            })
        }
        repeat(12) {
            Thread.sleep(1_000)
            val n = onMain { "${p.currentPosition} v=${p.videoDecoderCounters?.renderedOutputBufferCount} a=${p.audioDecoderCounters?.renderedOutputBufferCount}" }
            Log.i(TAG, "SUMMARY control $decoder $n")
        }
        onMain { p.release() }
        panel.close(); reader.close()
    }

    private fun <T> onMain(block: () -> T): T {
        var out: Result<T>? = null
        val l = CountDownLatch(1)
        main.post { out = runCatching(block); l.countDown() }
        l.await(20, TimeUnit.SECONDS)
        return out!!.getOrThrow()
    }

    private fun run(c: Case) {
        DecoderBlacklist.clear()
        // Stops after a few frames here whoever plays it: see control().
        DecoderBlacklist.add("c2.goldfish.h264.decoder")
        tv.enktel.app.data.net.LineLimits.publish(c.line)
        val http = (ctx.applicationContext as EnktelApp).graph.streamHttp
        val panel = c.panel(seconds)
        val reader = ImageReader.newInstance(320, 240, ImageFormat.PRIVATE, 5)
        reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.close() } }, main)
        val events = java.util.Collections.synchronizedList(mutableListOf<String>())
        val engine = onMain {
            PlayerEngine(
                ctx, http, c.profile, live = true, minBufferOverrideMs = c.minMs,
                flags = PlaybackFeatureFlags(httpEngineForLive = c.httpEngine),
            ).also { e ->
                e.player.addAnalyticsListener(object : AnalyticsListener {
                    override fun onLoadStarted(t: AnalyticsListener.EventTime, l: LoadEventInfo, d: MediaLoadData) {
                        events += "  ${panel.nowMs()}ms load started"
                    }
                    override fun onLoadCompleted(t: AnalyticsListener.EventTime, l: LoadEventInfo, d: MediaLoadData) {
                        events += "  ${panel.nowMs()}ms load ended by itself"
                    }
                    override fun onLoadCanceled(t: AnalyticsListener.EventTime, l: LoadEventInfo, d: MediaLoadData) {
                        events += "  ${panel.nowMs()}ms load cancelled"
                    }
                    override fun onLoadError(t: AnalyticsListener.EventTime, l: LoadEventInfo, d: MediaLoadData, err: IOException, cancelled: Boolean) {
                        events += "  ${panel.nowMs()}ms load error ${err.javaClass.simpleName}: ${err.message} / ${err.cause} cancelled=$cancelled"
                    }
                    override fun onVideoDecoderInitialized(t: AnalyticsListener.EventTime, name: String, a: Long, b: Long) {
                        events += "  ${panel.nowMs()}ms video decoder $name"
                    }
                })
                e.player.setVideoSurface(reader.surface)
                e.playCandidates(
                    listOf("${panel.base}/live/u/p/1.ts", "${panel.base}/live/u/p/1.m3u8", "${panel.base}/live/u/p/1"),
                    live = true,
                )
            }
        }
        val lines = StringBuilder()
        var furthest = 0L
        var replayedMs = 0L
        var playedMs = 0L
        var goesBack = 0
        var wasBehind = false
        var tick = 0
        val end = System.currentTimeMillis() + 60_000
        while (System.currentTimeMillis() < end) {
            val s = onMain {
                engine.push()
                val p = engine.player
                val pos = p.currentPosition
                // Settled: the clock takes a moment to follow the sound after a restart.
                val settled = p.isPlaying
                if (settled) {
                    playedMs += STEP_MS
                    val behind = pos < furthest - 700
                    if (behind) { replayedMs += STEP_MS; if (!wasBehind) goesBack++ }
                    wasBehind = behind
                    furthest = maxOf(furthest, pos)
                }
                val w = engine.watchdogState.value
                val state = when (p.playbackState) {
                    Player.STATE_BUFFERING -> "BUF"; Player.STATE_READY -> if (p.isPlaying) "PLAY" else "RDY"; Player.STATE_ENDED -> "END"; else -> "IDL"
                }
                "$state pos=${pos / 1000}.${(pos % 1000) / 100} ahead=${p.totalBufferedDuration / 100 / 10.0} x${engine.stats.value.playbackSpeed} " +
                    "v=${p.videoDecoderCounters?.renderedOutputBufferCount} a=${p.audioDecoderCounters?.renderedOutputBufferCount} " +
                    "wd=${w.phase}/${w.lastSignal}/${w.lastTier}/${w.recoveries} rec=${engine.reconnecting.value} err=${engine.error.value} seek=${engine.seekSupport.value}"
            }
            if (tick++ % 4 == 0) lines.append("  ${panel.nowMs()}ms $s\n")
            Thread.sleep(STEP_MS)
        }
        onMain { engine.release() }
        panel.close()
        reader.close()
        val app = panel.streams.count { !it.ranged && !it.otherDevice }
        val head = "CASE ${c.name}: went back $goesBack times, replayed ${replayedMs / 1000}s of ${playedMs / 1000}s played, " +
            "${app} player streams, ${panel.streams.count { it.ranged }} hidden, new content ${furthest / 1000}s"
        Log.i(TAG, "=== $head")
        panel.streams.toList().forEach { Log.i(TAG, "  $it") }
        events.toList().forEach { Log.i(TAG, it) }
        lines.lines().forEach { if (it.isNotBlank()) Log.i(TAG, it) }
        Log.i(TAG, "SUMMARY $head")
        Thread.sleep(500)
    }

    private companion object {
        const val TAG = "LOOPLAB"
        const val STEP_MS = 250L
    }
}
