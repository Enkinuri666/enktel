package tv.enktel.app.player

import android.os.SystemClock
import androidx.media3.common.Format
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.source.chunk.Chunk
import androidx.media3.exoplayer.source.chunk.MediaChunk
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.upstream.BandwidthMeter
import com.google.common.collect.ImmutableList

/**
 * Media3's adaptive quality, which also changes its mind in the middle of a
 * segment.
 *
 * ### The bug this exists to fix
 *
 * Media3 picks a quality for each segment and then loads that segment to the
 * end, however slow the connection has become. IPTV segments are ten seconds
 * long. When a connection that carried the best quality drops to a tenth of
 * that, the segment being loaded takes a minute, and the picture stops long
 * before the player gets to choose again. So on HLS the quality did not follow
 * the connection down: the channel buffered instead, which is what adapting is
 * there to prevent.
 *
 * Here a segment that will not arrive in time is dropped and fetched again in a
 * quality that will. The ones above that are left alone for [AVOID_MS], because
 * the bandwidth estimate goes by the last few segments and still remembers the
 * better connection. See [LateSegment] for the arithmetic.
 */
@UnstableApi
class QuickAdaptation : AdaptiveTrackSelection.Factory() {

    override fun createAdaptiveTrackSelection(
        group: TrackGroup,
        tracks: IntArray,
        type: Int,
        bandwidthMeter: BandwidthMeter,
        adaptationCheckpoints: ImmutableList<AdaptiveTrackSelection.AdaptationCheckpoint>,
    ): AdaptiveTrackSelection = Selection(group, tracks, type, bandwidthMeter, adaptationCheckpoints)

    private class Selection(
        group: TrackGroup,
        tracks: IntArray,
        type: Int,
        bandwidthMeter: BandwidthMeter,
        checkpoints: List<AdaptationCheckpoint>,
    ) : AdaptiveTrackSelection(
        group,
        tracks,
        type,
        bandwidthMeter,
        DEFAULT_MIN_DURATION_FOR_QUALITY_INCREASE_MS.toLong(),
        DEFAULT_MAX_DURATION_FOR_QUALITY_DECREASE_MS.toLong(),
        DEFAULT_MIN_DURATION_TO_RETAIN_AFTER_DISCARD_MS.toLong(),
        DEFAULT_MAX_WIDTH_TO_DISCARD,
        DEFAULT_MAX_HEIGHT_TO_DISCARD,
        DEFAULT_BANDWIDTH_FRACTION,
        DEFAULT_BUFFERED_FRACTION_TO_LIVE_EDGE_FOR_QUALITY_INCREASE,
        checkpoints,
        androidx.media3.common.util.Clock.DEFAULT,
    ) {
        private var watched: Chunk? = null
        private var sinceMs = 0L

        override fun shouldCancelChunkLoad(
            playbackPositionUs: Long,
            loadingChunk: Chunk,
            queue: List<MediaChunk>,
        ): Boolean {
            val now = SystemClock.elapsedRealtime()
            if (loadingChunk !== watched) {
                watched = loadingChunk
                sinceMs = now
                return false
            }
            val loading = quality(loadingChunk.trackFormat)
            if (loading < 0) return false
            // Tracks are in order of bitrate, the highest first.
            val lowest = length() - 1
            val rate = LateSegment.rateWhenLate(
                bitrate = getFormat(loading).bitrate,
                lowestBitrate = getFormat(lowest).bitrate,
                durationMs = loadingChunk.durationUs / 1_000,
                loadedBytes = loadingChunk.bytesLoaded(),
                elapsedMs = now - sinceMs,
                neededInMs = (loadingChunk.startTimeUs - playbackPositionUs) / 1_000,
            )
            if (rate <= 0) return false
            for (i in 0 until lowest) {
                if (getFormat(i).bitrate > rate * DEFAULT_BANDWIDTH_FRACTION) excludeTrack(i, AVOID_MS)
            }
            android.util.Log.i("PlayerEngine", "segment will be late at ${rate / 1000} kbps, fetching it in a lower quality")
            return isTrackExcluded(loading, now)
        }

        /**
         * Which of the qualities [format] is, or -1. HLS gives the segment the
         * playlist's description of it and the selection one filled in from
         * the video itself, so the two are never the same object, which is all
         * that [indexOf] looks at.
         */
        private fun quality(format: Format): Int {
            indexOf(format).let { if (it >= 0) return it }
            return (0 until length()).firstOrNull { i ->
                val f = getFormat(i)
                f.bitrate == format.bitrate && (f.id == null || format.id == null || f.id == format.id)
            } ?: -1
        }
    }

    private companion object {
        const val AVOID_MS = 15_000L
    }
}
