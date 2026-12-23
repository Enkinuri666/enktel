package tv.enktel.app.player

/**
 * Decoders this session has watched fail, and will not ask again.
 *
 * Some budget TV SoCs ship a hardware H.264 or HEVC decoder that wedges on
 * particular streams: it initialises, decodes for a while, then stops
 * releasing frames without throwing. Media3's own decoder fallback only
 * engages on an *exception*, so it never fires, and every restart picks the
 * same decoder and freezes the same way.
 *
 * When [PlaybackWatchdog] reaches tier 3 on a frozen picture, the engine adds
 * the decoder that was running (from `onVideoDecoderInitialized`) here and
 * restarts. [BlacklistingCodecSelector] then leaves it out of the list
 * Media3 picks from, so the next decoder in line — usually the software
 * `c2.android.*` one — gets the stream.
 *
 * Per process, not persisted. A decoder that wedged on one panel's encoder
 * tonight may be fine on every other channel, and a permanent list built from
 * one bad night would leave a device decoding everything in software.
 */
object DecoderBlacklist {

    private val names = java.util.concurrent.CopyOnWriteArraySet<String>()

    fun add(decoderName: String) {
        if (decoderName.isNotBlank()) names += decoderName
    }

    fun contains(decoderName: String): Boolean = decoderName in names

    fun snapshot(): Set<String> = names.toSet()

    fun clear() = names.clear()

    /**
     * Drop blacklisted entries from [candidates].
     *
     * Never empties a video list: no decoder at all is a black screen, which
     * is worse than a decoder that sometimes freezes. An audio list may be
     * emptied when [allowEmpty] — that is how tier 3 hands an AC-3 track to
     * the FFmpeg renderer indexed after the platform one.
     */
    fun <T> filter(candidates: List<T>, nameOf: (T) -> String, allowEmpty: Boolean): List<T> {
        if (names.isEmpty() || candidates.isEmpty()) return candidates
        val kept = candidates.filterNot { nameOf(it) in names }
        return if (kept.isEmpty() && !allowEmpty) candidates else kept
    }
}
