package tv.enktel.app.playback

import android.content.Context
import android.graphics.ImageFormat
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import tv.enktel.app.EnktelApp
import tv.enktel.app.data.net.LineLimits
import tv.enktel.app.data.net.StreamHealthInterceptor
import tv.enktel.app.player.DecoderBlacklist
import tv.enktel.app.player.LiveRestarts
import tv.enktel.app.player.PlaybackFeatureFlags
import tv.enktel.app.player.PlayerEngine
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Someone watching a channel: the app's real engine, and what reaches the
 * screen.
 *
 * It goes by the pictures, not by what the player says of itself. Each one has
 * its time drawn in it (see [TestBroadcast.readClock]), so a second shown
 * twice, a second never shown and a picture that stands still are all seen the
 * way a viewer sees them.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object TestViewer {

    data class Setup(
        val forSec: Int,
        /** "ts" or "m3u8", the way Settings, Stream format asks for them. */
        val format: String = "ts",
        /** The connections the line says it allows; 0 when it does not say. */
        val line: Int = 1,
        val engineForLive: Boolean = true,
        val httpEngine: Boolean = false,
        val minBufferMs: Int = 0,
        /** Decoders the app is not to use. See [KEEPS_THE_FIRST_SIZE]. */
        val without: Set<String> = emptySet(),
        /** Called every quarter second with the time watched so far. */
        val onTick: (Long) -> Unit = {},
    )

    /** What was on the screen. Times in milliseconds of watching. */
    data class Seen(
        val firstPictureMs: Long,
        /** Every time the picture stood still for longer than [STALL_MS]: when, and for how long. */
        val stalls: List<Pair<Long, Long>>,
        /** Time spent showing seconds that had been shown already. */
        val replayedMs: Long,
        /** Broadcast never shown, between the first picture and the last. */
        val skippedMs: Long,
        /** How long the picture had been standing still at the end. */
        val stillMs: Long,
        /** Picture height, each time it changed, and when. */
        val heights: List<Pair<Long, Int>>,
        val pictures: Int,
        val unreadable: Int,
        val restarts: LiveRestarts.Snapshot,
        val error: String?,
        val streams: List<FakePanel.Stream>,
        val segments: List<FakePanel.Segment>,
        val refusals: Int,
        val decoder: String = "",
        /** Picture height as the player has it, each time it changed, and when. */
        val sizes: List<Pair<Long, Int>> = emptyList(),
    ) {
        val stalledMs get() = stalls.sumOf { it.second }

        override fun toString() =
            "first=${firstPictureMs}ms stalls=${stalls.size} (${stalledMs}ms: ${stalls.take(12)}) replayed=${replayedMs}ms " +
                "skipped=${skippedMs}ms stillAtEnd=${stillMs}ms heights=$heights sizes=$sizes decoder=$decoder pictures=$pictures unreadable=$unreadable " +
                "restarts=$restarts error=$error refusals=$refusals streams=${streams.size} ${streams.take(12)}" +
                if (segments.isEmpty()) "" else " segments=${segments.size} ${segments.takeLast(40).map { "${it.atMs / 1000}s:q${it.quality}#${it.number}" }}"
    }

    /**
     * The emulator's own decoder. When the picture changes size in the middle
     * of a channel it can go on handing over the size it had, with only the
     * top left corner of a larger picture in it.
     */
    val KEEPS_THE_FIRST_SIZE = setOf("c2.goldfish.h264.decoder", "OMX.android.goldfish.h264.decoder")

    const val STALL_MS = 700L
    private const val STEP_MS = 250L
    private val main = Handler(Looper.getMainLooper())

    fun watch(panel: FakePanel, setup: Setup): Seen {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        DecoderBlacklist.clear()
        setup.without.forEach(DecoderBlacklist::add)
        LineLimits.publish(setup.line)
        val eye = Eye(panel)
        val engine = onMain {
            PlayerEngine(
                ctx, client(ctx), "balanced", minBufferOverrideMs = setup.minBufferMs, live = setup.engineForLive,
                flags = PlaybackFeatureFlags(httpEngineForLive = setup.httpEngine),
            ).also {
                it.player.setVideoSurface(eye.reader.surface)
                val shapes = if (setup.format == "ts") listOf("ts", "m3u8") else listOf("m3u8", "ts")
                it.playCandidates(shapes.map { s -> "${panel.base}/live/u/p/1.$s" }, live = true)
            }
        }
        val start = SystemClock.elapsedRealtime()
        val sizes = mutableListOf<Pair<Long, Int>>()
        while (SystemClock.elapsedRealtime() - start < setup.forSec * 1000L) {
            val height = onMain { engine.push(); engine.player.videoSize.height }
            if (height != (sizes.lastOrNull()?.second ?: 0)) sizes += (SystemClock.elapsedRealtime() - start) to height
            setup.onTick(SystemClock.elapsedRealtime() - start)
            Thread.sleep(STEP_MS)
        }
        val (restarts, error) = onMain { engine.diagnostics.value.restarts to engine.error.value }
        val decoder = onMain { engine.diagnostics.value.videoDecoder }
        val seen = eye.close(restarts, error).copy(decoder = decoder, sizes = sizes)
        onMain { engine.release() }
        panel.close()
        return seen
    }

    /** The app's streaming client, except that a refusal is not taken to the relay on the internet. */
    private fun client(ctx: Context): okhttp3.OkHttpClient =
        (ctx.applicationContext as EnktelApp).graph.streamHttp.newBuilder().apply {
            val i = interceptors().indexOfFirst { it is StreamHealthInterceptor }
            interceptors()[i] = StreamHealthInterceptor(
                gateways = { emptyList() },
                relayBase = { "http://127.0.0.1:1/none" },
                streamOf = { it.tag(tv.enktel.app.player.PlaybackCalls.Tag::class.java)?.liveChannel },
                mayStillBeCounted = { LineLimits.mayStillBeCounted(SystemClock.elapsedRealtime()) },
            )
        }.build()

    /** Reads the time off every picture the player puts on its surface. */
    private class Eye(private val panel: FakePanel) {
        val reader: ImageReader = ImageReader.newInstance(352, 240, ImageFormat.YUV_420_888, 4)
        private val thread = HandlerThread("eye").apply { start() }
        private val began = SystemClock.elapsedRealtime()
        private var firstAt = -1L
        private var lastAt = 0L
        private var latest = -1.0
        private var showing = -1.0
        private var replayed = 0L
        private var skipped = 0.0
        private var pictures = 0
        private var unreadable = 0
        private val stalls = mutableListOf<Pair<Long, Long>>()
        private val heights = mutableListOf<Pair<Long, Int>>()

        init {
            reader.setOnImageAvailableListener({ r -> runCatching { r.acquireNextImage()?.use { look(it) } } }, Handler(thread.looper))
        }

        private fun now() = SystemClock.elapsedRealtime() - began

        private fun look(image: android.media.Image) {
            val at = now()
            pictures++
            if (heights.lastOrNull()?.second != image.height) heights += at to image.height
            val plane = image.planes[0]
            val row = image.height / 2 * plane.rowStride
            val clock = TestBroadcast.readClock { bar ->
                val x = (bar * 2 + 1) * image.width / (TestBroadcast.BARS * 2)
                plane.buffer.get(row + x * plane.pixelStride).toInt() and 0xFF > 126
            }
            if (clock < 0) {
                if (unreadable++ % 100 == 0) {
                    android.util.Log.i("LongPlayLab", "unreadable at ${at}ms: ${image.width}x${image.height}, crop ${image.cropRect}, row ${plane.rowStride}")
                }
                return
            }
            val sec = panel.broadcastSecond(clock.toDouble() / TestBroadcast.TICKS_PER_SECOND)
            if (firstAt < 0) {
                firstAt = at
            } else {
                // A picture that repeats the last one's time is the same fifth
                // of a second, five pictures long. Only a gap between pictures
                // is a stall.
                if (at - lastAt > STALL_MS) stalls += lastAt to at - lastAt
                if (showing < latest - 0.5) replayed += minOf(at - lastAt, 1_000)
                if (sec > latest + 0.7) skipped += sec - latest
            }
            showing = sec
            latest = maxOf(latest, sec)
            lastAt = at
        }

        fun close(restarts: LiveRestarts.Snapshot, error: String?): Seen {
            val done = CountDownLatch(1)
            var out: Seen? = null
            Handler(thread.looper).post {
                out = Seen(
                    firstAt, stalls.toList(), replayed, (skipped * 1000).toLong(), now() - lastAt, heights.toList(),
                    pictures, unreadable, restarts, error, panel.streams.toList(), panel.segments.toList(), panel.refusals.get(),
                )
                done.countDown()
            }
            done.await(10, TimeUnit.SECONDS)
            reader.setOnImageAvailableListener(null, null)
            thread.quitSafely()
            return out!!
        }
    }

    private fun <T> onMain(block: () -> T): T {
        var out: Result<T>? = null
        val done = CountDownLatch(1)
        main.post { out = runCatching(block); done.countDown() }
        done.await(20, TimeUnit.SECONDS)
        return out!!.getOrThrow()
    }
}
