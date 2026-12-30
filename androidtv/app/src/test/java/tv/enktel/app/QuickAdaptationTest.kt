package tv.enktel.app

import android.net.Uri
import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import tv.enktel.app.player.QuickAdaptation
import java.time.Duration

/** The part of [QuickAdaptation] that talks to Media3. The arithmetic is in LateSegmentTest. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class QuickAdaptationTest {

    /** What the playlist says of each quality, the highest first. */
    private val playlist = listOf(1_700_000, 850_000, 420_000).mapIndexed { i, bps ->
        Format.Builder().setId("$i").setAverageBitrate(bps).setPeakBitrate(bps).build()
    }

    /** The same three once the video has been looked at: other objects, as HLS has it. */
    private val seen = playlist.map { it.buildUpon().setSampleMimeType("video/avc").setWidth(704).setHeight(480).build() }

    private val line = object : BandwidthMeter {
        override fun getBitrateEstimate() = 12_000_000L
        override fun getTransferListener(): TransferListener? = null
        override fun addEventListener(eventHandler: Handler, eventListener: BandwidthMeter.EventListener) = Unit
        override fun removeEventListener(eventListener: BandwidthMeter.EventListener) = Unit
    }

    private fun selection() = QuickAdaptation().createTrackSelections(
        arrayOf(ExoTrackSelection.Definition(TrackGroup("main", *seen.toTypedArray()), 0, 1, 2)), line,
        MediaSource.MediaPeriodId(Any()), Timeline.EMPTY,
    )[0]!!

    /** Ten seconds of the best quality, from the tenth second on. */
    private class Segment(format: Format, bytes: Int) : MediaChunk(
        ByteArrayDataSource(ByteArray(bytes)), DataSpec(Uri.parse("http://panel/10.ts")), format,
        C.SELECTION_REASON_ADAPTIVE, null, 10_000_000L, 20_000_000L, 10L, null,
    ) {
        override fun isLoadCompleted() = false
        override fun cancelLoad() = Unit
        override fun load() {
            dataSource.open(dataSpec)
            dataSource.read(ByteArray(1 shl 20), 0, 1 shl 20)
        }
    }

    @Test
    fun aSegmentThatWillBeLateIsDropped() {
        val s = selection()
        val segment = Segment(playlist[0], bytes = 200_000)
        assertFalse(s.shouldCancelChunkLoad(0L, segment, listOf(segment)))
        segment.load()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        // 800 kbps: twenty seconds for this one, and it is due in nine.
        assertTrue(s.shouldCancelChunkLoad(1_000_000L, segment, listOf(segment)))
        val now = android.os.SystemClock.elapsedRealtime()
        assertTrue(s.isTrackExcluded(0, now))
        assertTrue(s.isTrackExcluded(1, now))
        assertFalse(s.isTrackExcluded(2, now))
        // The connection may be better again a little later.
        assertFalse(s.isTrackExcluded(0, now + 20_000))
    }

    @Test
    fun aSegmentThatArrivesInTimeIsLeftAlone() {
        val s = selection()
        val segment = Segment(playlist[0], bytes = 1_000_000)
        assertFalse(s.shouldCancelChunkLoad(0L, segment, listOf(segment)))
        segment.load()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        assertFalse(s.shouldCancelChunkLoad(1_000_000L, segment, listOf(segment)))
    }

    @Test
    fun theLowestQualityIsNeverDropped() {
        val s = selection()
        val segment = Segment(playlist[2], bytes = 2_000)
        assertFalse(s.shouldCancelChunkLoad(0L, segment, listOf(segment)))
        segment.load()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(5))
        assertFalse(s.shouldCancelChunkLoad(9_000_000L, segment, listOf(segment)))
    }
}
