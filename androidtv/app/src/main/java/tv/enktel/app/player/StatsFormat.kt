package tv.enktel.app.player

/**
 * How the stream stats overlays write their numbers.
 *
 * Shared by the live and the films and series overlays so the two read the
 * same way. Unknown is "—", never "0": a zero on a stream that is visibly
 * playing reads as a fault rather than as a figure nobody reported.
 */
object StatsFormat {
    const val UNKNOWN = "—"

    /** Bits per second. At or above 10 Mbps whole Mbps, which is how a person says it. */
    fun bitrate(bps: Long): String = when {
        bps <= 0 -> UNKNOWN
        bps >= 10_000_000 -> "%.0f Mbps".format(bps / 1_000_000.0)
        bps >= 1_000_000 -> "%.1f Mbps".format(bps / 1_000_000.0)
        else -> "${bps / 1000} kbps"
    }

    /** A length of time to one decimal of a second: "12.4s", or "2m 05s" past a minute. */
    fun seconds(ms: Long): String {
        if (ms < 0) return UNKNOWN
        if (ms < 60_000) return "${ms / 1000}.${ms % 1000 / 100}s"
        val total = ms / 1000
        return "${total / 60}m %02ds".format(total % 60)
    }

    /** Bytes as KB, MB or GB, with one decimal from MB up. */
    fun bytes(n: Long): String = when {
        n <= 0 -> "0 B"
        n >= 1L shl 30 -> "%.1f GB".format(n / (1L shl 30).toDouble())
        n >= 1L shl 20 -> "%.1f MB".format(n / (1L shl 20).toDouble())
        n >= 1L shl 10 -> "${n shr 10} KB"
        else -> "$n B"
    }

    /** "1920×1080 @ 24fps", with unknown parts left as "—". */
    fun video(width: Int, height: Int, fps: Float): String {
        val res = if (width > 0 && height > 0) "$width×$height" else UNKNOWN
        val rate = if (fps > 0f) "%.0ffps".format(fps) else UNKNOWN
        return "$res @ $rate"
    }

    /** The codec half of a MIME type: "video/hevc" to "hevc". */
    fun codec(mime: String): String = mime.substringAfterLast('/').ifBlank { UNKNOWN }

    /**
     * How full the buffer is against the most it may hold, as a fraction.
     * 0 when the limit is unknown, so a bar draws empty rather than full.
     */
    fun bufferFill(bufferedMs: Long, maxMs: Int): Float =
        if (maxMs <= 0) 0f else (bufferedMs.toFloat() / maxMs).coerceIn(0f, 1f)

    /** Share of VOD bytes that came from the disk cache, or null with nothing read yet. */
    fun cacheHitPercent(fromCache: Long, fromNetwork: Long): Int? {
        val total = fromCache + fromNetwork
        if (total <= 0) return null
        return ((fromCache * 100) / total).toInt().coerceIn(0, 100)
    }

    /**
     * A file's average bitrate from its size and length, bits per second; 0
     * when either is unknown. An MKV rarely declares a bitrate, and this is
     * the figure to set the download rate against.
     */
    fun fileBitrate(totalBytes: Long, durationMs: Long): Long =
        if (totalBytes <= 0 || durationMs <= 0) 0 else totalBytes * 8_000 / durationMs

    /** How the film is being fetched: one stream or several ranges, and whether the panel is skipped. */
    fun fetch(connections: Int, parallel: Boolean, redirectReused: Boolean): String {
        if (connections <= 0) return UNKNOWN
        val how = if (parallel) "$connections connections in ranges" else "1 stream"
        return if (redirectReused) "$how  ·  redirect reused" else how
    }
}
