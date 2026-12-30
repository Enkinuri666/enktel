package tv.enktel.app.playback

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import tv.enktel.app.data.net.LineLimits
import tv.enktel.app.playback.FakePanel.OverLimit
import tv.enktel.app.playback.FakePanel.Rules
import tv.enktel.app.playback.TestViewer.Setup

/**
 * Long and unusual evenings, played on request: the cases named in
 * `-e lab a,b,c`, with what was seen printed and nothing asserted.
 *
 * For what is too long or too open-ended for [LiveChannelTest]. Start it from
 * the Live playback workflow's "Run workflow" button.
 */
@RunWith(AndroidJUnit4::class)
class LongPlayLab {
    private val args = InstrumentationRegistry.getArguments()

    @After fun noLine() = LineLimits.publish(0)

    private val oneViewer = Rules(burstSec = 10, segmentSec = 10, maxConnections = 1, overLimit = OverLimit.RESET_OLDEST)
    private val strict = oneViewer.copy(overLimit = OverLimit.REFUSE_NEW, releaseLagMs = 8_000, refuseCode = 458)

    private val soakSec = (args.getString("soakMin") ?: "100").toInt() * 60

    private val cases = mapOf(
        "ts-healthy" to (oneViewer to Setup(50)),
        "ts-ends30" to (oneViewer.copy(endEveryMs = 30_000) to Setup(340)),
        "ts-drops30" to (oneViewer.copy(endEveryMs = 30_000, endBy = OverLimit.RESET_OLDEST) to Setup(150)),
        "ts-lag458" to (strict.copy(cutOnceAfterMs = 30_000) to Setup(90)),
        "ts-lag403" to (strict.copy(cutOnceAfterMs = 30_000, refuseCode = 403) to Setup(90)),
        "ts-down25" to (oneViewer.copy(cutOnceAfterMs = 30_000, downFromMs = 30_000, downToMs = 57_000) to Setup(120)),
        "ts-clock-back" to (oneViewer.copy(clockShift = { if (it >= 120) -119 * 90_000L else 0 }) to Setup(90)),
        "ts-clock-ahead" to (oneViewer.copy(clockShift = { if (it >= 120) 3600 * 90_000L else 0 }) to Setup(90)),
        "ts-two-devices" to (oneViewer.copy(otherDeviceEveryMs = 5_000) to Setup(90)),
        "hls10" to (Rules() to Setup(120, "m3u8")),
        "hls10-dates" to (Rules(hlsDates = true) to Setup(150, "m3u8")),
        "hls4-dates" to (Rules(hlsDates = true, hlsSegmentSec = 4) to Setup(90, "m3u8")),
        "hls-token" to (Rules(tokenLifeMs = 40_000) to Setup(120, "m3u8")),
        "hls-abr" to (
            Rules(linkBps = { t -> if (t in 60_000..120_000) 800_000 else 12_000_000 }) to
                Setup(190, "m3u8", line = 0, without = TestViewer.KEEPS_THE_FIRST_SIZE)
        ),
        "hls4-abr-default-decoder" to (
            Rules(hlsSegmentSec = 4, linkBps = { t -> if (t in 60_000..120_000) 800_000 else 12_000_000 }) to
                Setup(190, "m3u8", line = 0)
        ),
        "hls4-abr" to (
            Rules(hlsSegmentSec = 4, linkBps = { t -> if (t in 60_000..120_000) 800_000 else 12_000_000 }) to
                Setup(190, "m3u8", line = 0, without = TestViewer.KEEPS_THE_FIRST_SIZE)
        ),
        // An evening: the panel hangs up every ten minutes and takes three
        // seconds to notice, or its addresses run out every quarter of an hour.
        "soak" to (strict.copy(releaseLagMs = 3_000, endEveryMs = 10 * 60_000) to Setup(soakSec)),
        "soak-hls" to (Rules(tokenLifeMs = 15 * 60_000, hlsDates = true) to Setup(soakSec, "m3u8")),
    )

    private fun memory(): String {
        val rt = Runtime.getRuntime()
        System.gc()
        return "heap ${(rt.totalMemory() - rt.freeMemory()) shr 20} MB, native ${android.os.Debug.getNativeHeapAllocatedSize() shr 20} MB, " +
            "threads ${Thread.activeCount()}"
    }

    @Test fun play() {
        val names = args.getString("lab").orEmpty().split(',').filter { it.isNotBlank() }
        assumeTrue(names.isNotEmpty())
        for (name in names) {
            val (rules, setup) = cases.getValue(name)
            val q = if ("-abr" in name) listOf("low", "mid", "high") else listOf("low")
            val every = setup.forSec * 1000L / 20
            var next = every
            val seen = TestViewer.watch(
                FakePanel(q.map(TestChannel::quality), rules),
                setup.copy(minBufferMs = 8_000, onTick = { t ->
                    if (setup.forSec >= 600 && t >= next) { next += every; Log.i("LongPlayLab", "$name ${t / 60_000} min, ${memory()}") }
                }),
            )
            // logcat cuts a line at about 4000 characters.
            "CASE $name: $seen".chunked(3_500).forEach { Log.i("LongPlayLab", it) }
        }
    }
}

/** The recordings make-test-channel.sh drew into the test's assets. */
object TestChannel {
    private val read = HashMap<String, TestBroadcast>()

    @Synchronized
    fun quality(name: String): TestBroadcast = read.getOrPut(name) {
        TestBroadcast(InstrumentationRegistry.getInstrumentation().context.assets.open("live/$name.ts").use { it.readBytes() })
    }
}
