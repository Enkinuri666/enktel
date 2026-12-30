package tv.enktel.app.player

/**
 * Everything worth knowing about the stream that is playing, in one value,
 * for a "stats for nerds" overlay and for a support conversation.
 *
 * [StreamStats] already carries what the existing overlay draws and is left
 * alone, so the screens that read it do not change. This adds what the
 * playback rework introduced — which decoder is really running, what the
 * watchdog thinks, what the network did — and is published as its own
 * `StateFlow` on the engine, updated once a second by the watchdog tick.
 */
data class PlaybackDiagnostics(
    val videoDecoder: String = "",
    val audioDecoder: String = "",
    /** True when the running audio decoder is the bundled FFmpeg one. */
    val softwareAudio: Boolean = false,
    val videoMime: String = "",
    val audioMime: String = "",
    /** "HLS", "MPEG-TS", "MP4", … — what is actually being played. */
    val container: String = "",
    val width: Int = 0,
    val height: Int = 0,
    /** "SDR", "HDR10", "HLG", "Dolby Vision", or blank when unknown. */
    val hdr: String = "",
    val frameRate: Float = 0f,
    val bitrateEstimate: Long = 0,
    val droppedTotal: Int = 0,
    val droppedInWindow: Int = 0,
    val bufferedMs: Long = 0,
    /** Bytes served from the VOD disk cache this session; 0 on live. */
    val cacheBytesRead: Long = 0,
    /** Bytes VOD had to fetch from the network: cache misses. 0 on live. */
    val cacheMissBytes: Long = 0,
    /** Bytes the cache currently holds. */
    val cacheSizeBytes: Long = 0,
    val net: PlaybackNetTelemetry.Reading = PlaybackNetTelemetry.Reading(),
    val watchdog: PlaybackWatchdog.Snapshot = PlaybackWatchdog.Snapshot(),
    val blacklistedDecoders: Set<String> = emptySet(),
    val flags: PlaybackFeatureFlags = PlaybackFeatureFlags(),
    /** How many calls the last channel change cancelled. */
    val cancelledOnLastZap: Int = 0,
    /** What the video track declares it needs, bits per second; 0 when it declares nothing. */
    val videoBitrate: Int = 0,
    val audioChannels: Int = 0,
    val audioSampleRate: Int = 0,
    /** The buffer window in force: what the player refills to, and the most it holds. */
    val bufferMinMs: Int = 0,
    val bufferMaxMs: Int = 0,
    /** What films and series are actually downloading, bits per second; 0 on live. */
    val downloadBps: Long = 0,
    /** A film's average bitrate from its file size and length; 0 when either is unknown. */
    val fileBitrate: Long = 0,
    /** How a film is fetched, from [StatsFormat.fetch]; blank on live. */
    val fetch: String = "",
    /** Start-up time, waits after seeks and stalls in steady playback. See [StallLog]. */
    val stalls: StallLog.Snapshot = StallLog.Snapshot(),
    /** How often a channel's connection had to be opened again. See [LiveRestarts]. */
    val restarts: LiveRestarts.Snapshot = LiveRestarts.Snapshot(),
    val live: Boolean = false,
    /** How many picture qualities the stream comes in, of those this device can play. */
    val qualities: Int = 0,
    /** Whether the player switches between them itself. */
    val qualityAuto: Boolean = true,
) {
    companion object {
        /** Media3 `C.COLOR_TRANSFER_*` to a label. Mirrored, so this stays pure. */
        fun hdrLabel(colorTransfer: Int, sampleMime: String?): String = when {
            sampleMime == "video/dolby-vision" -> "Dolby Vision"
            colorTransfer == 6 -> "HDR10" // C.COLOR_TRANSFER_ST2084
            colorTransfer == 7 -> "HLG" // C.COLOR_TRANSFER_HLG
            colorTransfer == 3 || colorTransfer == 1 -> "SDR" // C.COLOR_TRANSFER_SDR / LINEAR
            else -> ""
        }
    }
}

/**
 * Why playback stopped for good, as a value rather than a sentence.
 *
 * [PlayerEngine.error] carries the sentence the screens already show. This
 * carries what a screen needs to *act* — an expired line wants a "Renew"
 * button, a line in use wants "stop it on the other device", a geo-block wants
 * the network settings — without parsing English.
 */
data class PlaybackError(
    val reason: PlaybackWatchdog.FailReason,
    /** The HTTP status behind it, or 0 when there was none. */
    val httpCode: Int,
    val message: String,
)

