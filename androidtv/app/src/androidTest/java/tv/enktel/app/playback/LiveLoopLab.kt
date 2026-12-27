package tv.enktel.app.playback

import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.media3.common.Player
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import tv.enktel.app.data.net.StreamHealthInterceptor
import tv.enktel.app.player.PlayerEngine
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

    private class Case(val name: String, val profile: String, val watchdog: Boolean = true, val panel: (List<ByteArray>) -> FakePanel)

    @Test fun report() {
        val P = FakePanel.OverLimit.entries
        val cases = buildList {
            for (profile in listOf("balanced", "large")) {
                add(Case("healthy-$profile", profile) { FakePanel(it) })
                add(Case("healthy-smallburst-$profile", profile) { FakePanel(it, burstSec = 2) })
                add(Case("segments10-$profile", profile) { FakePanel(it, burstSec = 10, segmentSec = 10) })
                add(Case("closes-$profile", profile) { FakePanel(it, closeAfterSec = 8) })
                for (o in P) {
                    add(Case("one-$o-$profile", profile) { FakePanel(it, maxConnections = 1, overLimit = o) })
                }
                add(Case("one-CLOSE_OLDEST-lag3-$profile", profile) {
                    FakePanel(it, maxConnections = 1, overLimitLagMs = 3_000)
                })
                add(Case("one-seg10-RESET_OLDEST-lag2-$profile", profile) {
                    FakePanel(it, maxConnections = 1, overLimit = FakePanel.OverLimit.RESET_OLDEST, overLimitLagMs = 2_000, burstSec = 10, segmentSec = 10)
                })
            }
        }
        cases.chunked(4).forEach { group ->
            val latch = CountDownLatch(group.size)
            group.forEach { c -> Thread { try { run(c) } catch (t: Throwable) { Log.e(TAG, "${c.name} failed", t) } finally { latch.countDown() } }.start() }
            latch.await(5, TimeUnit.MINUTES)
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var out: Result<T>? = null
        val l = CountDownLatch(1)
        main.post { out = runCatching(block); l.countDown() }
        l.await(20, TimeUnit.SECONDS)
        return out!!.getOrThrow()
    }

    private fun run(c: Case) {
        val panel = c.panel(seconds)
        val http = OkHttpClient.Builder()
            .connectTimeout(45, TimeUnit.SECONDS).readTimeout(180, TimeUnit.SECONDS)
            .addInterceptor(StreamHealthInterceptor(gateways = { emptyList() }, relayBase = { "" }))
            .build()
        val reader = ImageReader.newInstance(320, 240, PixelFormat.RGBA_8888, 3)
        reader.setOnImageAvailableListener({ r -> runCatching { r.acquireLatestImage()?.close() } }, main)
        val lines = StringBuilder()
        val engine = onMain {
            PlayerEngine(ctx, http, c.profile, live = true).also { e ->
                e.player.setVideoSurface(reader.surface)
                e.playCandidates(
                    listOf("${panel.base}/live/u/p/1.ts", "${panel.base}/live/u/p/1.m3u8", "${panel.base}/live/u/p/1"),
                    live = true,
                )
            }
        }
        var restarts = 0
        var lastPos = -1L
        var last = ""
        val end = System.currentTimeMillis() + 75_000
        while (System.currentTimeMillis() < end) {
            val s = onMain {
                engine.push()
                val p = engine.player
                val pos = p.currentPosition
                if (lastPos >= 0 && pos < lastPos - 400) restarts++
                lastPos = pos
                val w = engine.watchdogState.value
                val state = when (p.playbackState) {
                    Player.STATE_BUFFERING -> "BUF"; Player.STATE_READY -> "RDY"; Player.STATE_ENDED -> "END"; else -> "IDL"
                }
                "$state pos=${pos / 1000}.${(pos % 1000) / 100} ahead=${p.totalBufferedDuration / 100 / 10.0} x${engine.stats.value.playbackSpeed} " +
                    "wd=${w.phase}/${w.lastSignal}/${w.lastTier}/${w.recoveries} rec=${engine.reconnecting.value} err=${engine.error.value} " +
                    "seek=${engine.seekSupport.value} ${engine.activeContainer.value}"
            }
            if (s != last) lines.append("  ${panel.nowMs()}ms $s\n")
            last = s
            Thread.sleep(1_000)
        }
        onMain { engine.release() }
        panel.close()
        reader.close()
        val main1 = panel.streams.count { !it.ranged }
        val head = "CASE ${c.name}: position went back $restarts times, ${panel.streams.size} streams ($main1 player, ${panel.streams.size - main1} ranged)"
        synchronized(LiveLoopLab::class.java) {
            Log.i(TAG, "=== $head")
            panel.streams.toList().forEach { Log.i(TAG, "  $it") }
            lines.lines().forEach { if (it.isNotBlank()) Log.i(TAG, it) }
        }
        Log.i(TAG, "SUMMARY $head")
    }

    private companion object { const val TAG = "LOOPLAB" }
}
