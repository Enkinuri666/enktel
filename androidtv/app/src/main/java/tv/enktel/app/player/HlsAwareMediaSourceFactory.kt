package tv.enktel.app.player

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * [DefaultMediaSourceFactory], except that HLS gets its MPEG-TS settings too.
 *
 * ### The bug this exists to fix
 *
 * The engine configures MPEG-TS carefully: non-IDR keyframes on live so a
 * channel change does not wait a GOP for picture. It is set on a
 * `DefaultExtractorsFactory` handed to `DefaultMediaSourceFactory`.
 *
 * `DefaultMediaSourceFactory` only uses that factory for *progressive* media.
 * HLS is a different media source with its own extractor factory, built inside
 * `HlsMediaSource.Factory` with `DefaultHlsExtractorFactory()` — payload flags
 * zero. So every `.m3u8` channel, which on most panels is the majority, was
 * playing its TS segments with none of the settings meant for them: the slow
 * mid-GOP start was still there on HLS, and nothing in the code suggested so.
 *
 * This builds the HLS factory explicitly, with the same flags, and routes HLS
 * items to it. Chunkless preparation is set explicitly too; it is Media3's
 * default, and writing it down means a future default change cannot quietly
 * add a segment download to every channel start.
 *
 * It also reads playlists through [HlsRenewingSources], so a channel outlives
 * the address the panel sent it to.
 *
 * ### What still goes to the default factory
 *
 * Everything that is not HLS, and HLS with external subtitle files attached:
 * `DefaultMediaSourceFactory` merges those in after building the source, and
 * re-implementing that merge here is not worth it for the rare case.
 *
 * DRM and the load-error policy are applied to both factories, so the
 * engine's live and VOD retry schedules still reach HLS exactly as before.
 */
@UnstableApi
class HlsAwareMediaSourceFactory(
    private val fallback: DefaultMediaSourceFactory,
    dataSourceFactory: DataSource.Factory,
    hlsPayloadFlags: Int,
    chunkless: Boolean,
) : MediaSource.Factory {

    private val hls: HlsMediaSource.Factory = HlsMediaSource.Factory(HlsRenewingSources(dataSourceFactory))
        .setExtractorFactory(
            DefaultHlsExtractorFactory(
                hlsPayloadFlags,
                /* exposeCea608WhenMissingDeclarations = */ true,
            ),
        )
        .setAllowChunklessPreparation(chunkless)

    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory {
        fallback.setDrmSessionManagerProvider(drmSessionManagerProvider)
        hls.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory {
        fallback.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        hls.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = fallback.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val local = mediaItem.localConfiguration ?: return fallback.createMediaSource(mediaItem)
        val type = Util.inferContentTypeForUriAndMimeType(local.uri, local.mimeType)
        return if (type == C.CONTENT_TYPE_HLS && local.subtitleConfigurations.isEmpty()) {
            hls.createMediaSource(mediaItem)
        } else {
            fallback.createMediaSource(mediaItem)
        }
    }
}
