package tv.enktel.app.player

/**
 * Which network, cache and extractor settings a stream gets, decided in one
 * place for live and for VOD.
 *
 * These choices used to be made inline, one `if (live)` at a time, across the
 * engine's constructor. Each was right on its own; together they were
 * impossible to review, and the HLS half of them was not being applied at all
 * (see [hlsPayloadFlags]). Gathered here they are one table, and
 * [PlaybackPipelineTest] pins it.
 *
 * Pure: no Android types.
 */
object PlaybackPipeline {

    /** Mirrors `DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES`. */
    const val FLAG_ALLOW_NON_IDR_KEYFRAMES = 1

    /** Mirrors `DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS`. */
    const val FLAG_DETECT_ACCESS_UNITS = 1 shl 3

    /** Mirrors `TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES`: 600 packets. */
    const val DEFAULT_TS_TIMESTAMP_SEARCH_BYTES = 600 * 188

    /**
     * What a film or DVR recording gets instead.
     *
     * A raw `.ts` recording is seeked by reading PCR timestamps and binary
     * searching, and each step reads up to this many bytes looking for one.
     * Recordings cut from a live feed often open on a long run of packets with
     * no PCR, and with the default the search gives up and the seek lands in
     * the wrong place. Three times the default finds it.
     *
     * Not for live: every binary-search step is a network read, and a live
     * channel's first frame should not wait for a third of a megabyte.
     */
    const val VOD_TS_TIMESTAMP_SEARCH_BYTES = DEFAULT_TS_TIMESTAMP_SEARCH_BYTES * 3

    /** VOD back buffer on a low-RAM device: enough for a short skip back. */
    const val LOW_RAM_VOD_BACK_BUFFER_MS = 10_000

    /**
     * Live HTTP timeouts, seconds.
     *
     * The read timeout is how long a channel's connection may be silent before
     * the app hangs up on it, and silence is normal: a panel cuts a channel
     * into segments and hands each one over in one go, so on a fast link the
     * line is quiet for most of a segment. Ten seconds is the usual segment
     * and some panels run longer. It was 12 s in 1.112.0, which left two
     * seconds for everything else, and a hang-up is not cheap: Media3 opens the
     * channel again from the start, and the panel hands out the last segment
     * again.
     *
     * A socket that really is dead does not wait this long. The picture runs
     * out first, and [PlaybackWatchdog] restarts a channel that has been
     * buffering for ten seconds with nothing arriving.
     */
    const val LIVE_CONNECT_TIMEOUT_S = 8L
    const val LIVE_READ_TIMEOUT_S = 30L
    const val LIVE_WRITE_TIMEOUT_S = 10L

    /**
     * Whether the app may send a request of its own for the stream being
     * played, to find out why it cannot be seeked.
     *
     * Never for a channel, and never on a line that allows one connection: the
     * panel answers a second request for the stream by dropping the first. See
     * PlayerEngine.classifySeekSupport.
     *
     * @param maxConnections the line's published cap, 0 when it publishes none
     */
    fun mayAskAboutSeeking(live: Boolean, maxConnections: Int): Boolean = !live && maxConnections != 1

    data class Plan(
        /** Wrap the source in the shared SimpleCache. Never for live. */
        val diskCache: Boolean,
        /** Connections for one progressive file. 1 = plain single source. */
        val parallelConnections: Int,
        /** MPEG-TS payload flags for progressive TS. */
        val tsPayloadFlags: Int,
        /** The same flags, for TS segments inside HLS. */
        val hlsPayloadFlags: Int,
        val tsTimestampSearchBytes: Int,
        /**
         * Kept behind the playhead, ms. Short on a low-RAM device, where the
         * byte ceiling binds and counts this too (see BufferProfiles.targetBufferBytes).
         */
        val backBufferMs: Int,
        /** Tight timeouts for live; null keeps the client's own. */
        val timeoutsS: Triple<Long, Long, Long>?,
        val hlsChunklessPreparation: Boolean,
    )

    /**
     * @param maxConnections the line's published cap, 0 when unknown
     * @param nonIdrOnLive the live start-mid-GOP flag; a kill switch for a
     *   channel whose encoder makes it macroblock at the start
     */
    fun plan(
        live: Boolean,
        lowRam: Boolean,
        maxConnections: Int,
        parallelCeiling: Int,
        nonIdrOnLive: Boolean = true,
    ): Plan {
        // Never access-unit detection. Media3 says to leave it off for a
        // stream that marks its own frames, and nearly all of them do; on, it
        // cuts every frame into pieces and hardware decoders freeze on them.
        // A raw stream without the marks is found out by looking: see
        // WholeFrameExtractors.
        // Non-IDR keyframes on live only: joining mid-GOP is instant on a
        // channel and macroblocked mush on a film. See PlayerEngine.
        val ts = if (live && nonIdrOnLive) FLAG_ALLOW_NON_IDR_KEYFRAMES else 0
        return Plan(
            diskCache = !live,
            parallelConnections = if (live) 1 else ConnectionSlot.playbackConnections(
                maxConnections = maxConnections,
                lowRam = lowRam,
                ceiling = parallelCeiling,
            ),
            tsPayloadFlags = ts,
            hlsPayloadFlags = ts,
            tsTimestampSearchBytes = if (live) DEFAULT_TS_TIMESTAMP_SEARCH_BYTES else VOD_TS_TIMESTAMP_SEARCH_BYTES,
            backBufferMs = if (live) 0 else if (lowRam) LOW_RAM_VOD_BACK_BUFFER_MS else 60_000,
            timeoutsS = if (live) Triple(LIVE_CONNECT_TIMEOUT_S, LIVE_READ_TIMEOUT_S, LIVE_WRITE_TIMEOUT_S) else null,
            hlsChunklessPreparation = true,
        )
    }
}
