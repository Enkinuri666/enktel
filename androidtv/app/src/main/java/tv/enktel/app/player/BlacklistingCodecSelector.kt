package tv.enktel.app.player

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector

/**
 * [MediaCodecSelector.DEFAULT] minus [DecoderBlacklist].
 *
 * Media3 asks the selector each time a renderer initialises a codec, and a
 * stop-and-prepare releases the codec, so a decoder added to the blacklist is
 * skipped from the very next restart without rebuilding the player.
 *
 * @param audioMayEmpty true when an extension audio renderer sits behind the
 *   platform one (the HW+ decoder mode). Only then is it safe to return no
 *   platform audio decoder, because something else will pick the track up.
 */
@UnstableApi
class BlacklistingCodecSelector(
    private val audioMayEmpty: Boolean,
    private val upstream: MediaCodecSelector = MediaCodecSelector.DEFAULT,
) : MediaCodecSelector {
    override fun getDecoderInfos(
        mimeType: String,
        requiresSecureDecoder: Boolean,
        requiresTunnelingDecoder: Boolean,
    ): List<MediaCodecInfo> = DecoderBlacklist.filter(
        upstream.getDecoderInfos(mimeType, requiresSecureDecoder, requiresTunnelingDecoder),
        nameOf = { it.name },
        allowEmpty = audioMayEmpty && MimeTypes.isAudio(mimeType),
    )
}
