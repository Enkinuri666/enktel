package tv.enktel.app.player

/**
 * How much video to hold in flight, and why live and VOD cannot share an
 * answer.
 *
 * ### The bug this exists to fix
 *
 * The window used to be chosen once, from a single `bufferProfile` setting, at
 * the moment the engine was constructed — before anything knew whether the
 * stream about to play was a film or a live channel. On a TV the "auto" profile
 * asked for a 90-second maximum, and that number was applied to live IPTV too.
 *
 * Two things go wrong when you buffer ninety seconds of a live channel:
 *
 *  1. **You are ninety seconds behind.** For a football match that is the
 *     difference between watching a goal and hearing the neighbours react to
 *     it first.
 *  2. **The segments are gone.** A live HLS server publishes a sliding window,
 *     commonly six segments — under a minute. Asking for more than it retains
 *     is a request for a file that has been deleted, and the answer is 404. The
 *     player treats that as a load error and stalls, so buffering *harder*
 *     makes live playback *less* reliable. This is the counter-intuitive part,
 *     and it is why "just raise the buffer" is the wrong instinct for live.
 *
 * VOD wants the opposite: the file is complete and static, nothing 404s, and
 * every second held in memory is a second of survivable bandwidth dip later.
 *
 * ### Everything here is pure
 *
 * No Android types, no player. These four numbers decide whether channel
 * surfing feels instant and whether a film survives a wobbly connection, they
 * interact in ways that are easy to get subtly wrong, and [BufferProfilesTest]
 * pins both the values and the invariants ExoPlayer asserts on.
 */
object BufferProfiles {

    /**
     * The four numbers `DefaultLoadControl.Builder.setBufferDurationsMs` takes.
     *
     * @param minMs below this, the player resumes pulling from the network
     * @param maxMs the player never holds more than this
     * @param playMs how much is needed before playback starts — this is
     *   time-to-first-frame, and on live it is how fast a channel zap feels
     * @param rebufMs how much is needed to restart after a stall
     */
    data class Window(val minMs: Int, val maxMs: Int, val playMs: Int, val rebufMs: Int)

    /**
     * Live windows are capped here regardless of profile.
     *
     * This is the *amount of buffer the LoadControl may hold*, which is a
     * memory-and-latency bound, not a segment-window one. The old 15s value
     * conflated the two: a sliding HLS playlist can only hand over the segments
     * it still retains no matter how large this cap is (Media3 never requests a
     * rolled-off file — that risk belongs to [LIVE_TARGET_OFFSET_MS], the live
     * *edge* offset, not to the buffer size), and a raw MPEG-TS stream has no
     * playlist at all and can be buffered as far ahead as memory allows. So the
     * cap starved exactly the format — progressive TS over one throttled HTTP
     * connection — that most needs runway to ride out a dip. Forty seconds
     * gives that runway while staying well inside what a 1 GB stick can hold.
     */
    const val LIVE_MAX_CEILING_MS = 40_000

    /**
     * How far behind the live edge a live stream plays — **on HLS and DASH
     * only**.
     *
     * Nothing set this before, so the player sat wherever the provider's
     * playlist put it — which on IPTV panels is routinely a second or less.
     * A stream running one second from the edge has no headroom at all: every
     * segment that arrives a moment late arrives too late to show, and the
     * renderer drops the frame. A tester reported 703 dropped frames on a
     * 720p AVC channel with a 140 Mbps connection and a hardware decoder that
     * handles 4K, which is not a bandwidth problem and not a decode problem.
     * It is a stream with nowhere to fall back to.
     *
     * Six seconds buys that headroom. The cost is being six seconds further
     * behind the broadcast, which is the trade being made deliberately: this
     * is a stability setting, not a latency one.
     *
     * Media3 clamps the request to what the live window can actually support,
     * so a panel with a short playlist gets as much offset as it has rather
     * than a request to seek behind content that has already rolled off.
     *
     * ### What this does not reach
     *
     * A raw MPEG-TS channel gets none of it. `ProgressiveMediaSource` builds a
     * timeline that is live but not dynamic and has no wall-clock anchor, and
     * `ExoPlayerImplInternal.shouldUseLivePlaybackSpeedControl` requires all
     * three before it will look at a `LiveConfiguration` at all — so the
     * offset and the 0.97–1.03 speed range are attached to every live
     * MediaItem and then discarded on most of them. [LiveBufferPacer] is the
     * equivalent for those streams, driven by the buffer level rather than by
     * a live edge that a progressive stream does not have.
     *
     * One number to change if the balance is ever wrong — and worth knowing
     * that the "low" buffer profile exists for viewers who complain about
     * being behind the broadcast, so it feels this most.
     */
    const val LIVE_TARGET_OFFSET_MS = 6_000L

    /**
     * Live buffering is meaningless without somewhere to put it, but a big
     * allocation on a 1 GB stick is how you get an OOM instead of a stall.
     * 2 MB matches the chunk size ExoPlayer's own guidance suggests for
     * high-bitrate sources; the low-RAM path halves it.
     */
    fun allocationChunkBytes(lowRam: Boolean): Int = if (lowRam) 1024 * 1024 else 2 * 1024 * 1024

    /**
     * A ceiling on buffered *bytes*, sized from the app's heap.
     *
     * The windows here are in time, and on most streams time is the right
     * unit. On a 4K remux it is not: thirty seconds of an 80 Mbps film is
     * 300 MB, and the player holds those bytes on the Java heap — a Fire TV
     * Stick Lite gives the app about 128 MB of it. Media3's own default target
     * (about 130 MB for a video track) does not know the heap either.
     *
     * Only on a low-RAM device. Media3 counts the back buffer against this
     * figure too, and VOD keeps 60 s behind the playhead: in 1.112.0 the
     * ceiling applied everywhere, so on a Fire TV Cube or a phone a 1080p film
     * filled a quarter of the heap with what had already been watched, and
     * the player only ever kept its minimum (20-30 s) ready ahead instead of
     * the two minutes 1.111.0 kept. Films froze and buffered on any dip in
     * the line. Everywhere else the answer is [NO_BYTE_CEILING], Media3's own
     * target, as before 1.112.0.
     *
     * On a low-RAM device: a quarter of the heap for VOD, a sixth for live
     * (whose window is short anyway), clamped to [MIN_TARGET_BYTES] and
     * [MAX_TARGET_BYTES]. PlaybackPipeline keeps the back buffer short there
     * so the ceiling goes to what is ahead of the playhead.
     *
     * @param memoryClassMb `ActivityManager.memoryClass`, the heap the app is
     *   given in megabytes
     */
    fun targetBufferBytes(memoryClassMb: Int, live: Boolean, lowRam: Boolean): Int {
        if (!lowRam) return NO_BYTE_CEILING
        val heap = memoryClassMb.coerceAtLeast(16).toLong() * 1024 * 1024
        val share = if (live) heap / 6 else heap / 4
        return share.coerceIn(MIN_TARGET_BYTES.toLong(), MAX_TARGET_BYTES.toLong()).toInt()
    }

    /** Media3 sizes the target from the selected tracks. Equal to `C.LENGTH_UNSET`. */
    const val NO_BYTE_CEILING = -1

    const val MIN_TARGET_BYTES = 16 * 1024 * 1024
    const val MAX_TARGET_BYTES = 192 * 1024 * 1024

    /**
     * Whether the time window may override the byte ceiling.
     *
     * With `prioritizeTimeOverSizeThresholds`, `DefaultLoadControl` keeps
     * loading until `minBufferMs` *regardless of bytes* — the right call on a
     * device with memory to spare, and exactly how a 4K film runs a 1 GB stick
     * out of heap. So the byte ceiling only binds on low-RAM devices, where
     * it is the thing standing between a stall and an OutOfMemoryError.
     */
    fun prioritizeTime(lowRam: Boolean): Boolean = !lowRam

    /**
     * The window for [profile], adjusted for what is actually playing.
     *
     * @param profile "low" | "balanced" | "large" — "auto" is resolved by the
     *   caller before it gets here, because that decision needs a live
     *   bandwidth estimate this object deliberately knows nothing about.
     * @param live true for a live channel or a catch-up stream still on the
     *   live edge; false for a film, an episode or a download
     * @param isTv leaves more headroom on a set-top box, which is mains
     *   powered and usually on a better connection than a phone
     * @param lowRam a 1 GB Fire TV Stick Lite cannot hold a three-minute 4K
     *   window no matter which profile is selected
     */
    fun window(profile: String, live: Boolean, isTv: Boolean, lowRam: Boolean = false): Window {
        val w = if (live) liveWindow(profile, isTv) else vodWindow(profile, isTv)
        val capped = if (live) w.copy(maxMs = minOf(w.maxMs, LIVE_MAX_CEILING_MS)) else w
        val scaled = if (lowRam) {
            // Halve the ceiling rather than the whole window: cutting minMs too
            // would make the player start pulling again almost immediately and
            // spend its time in short, frequent fetches.
            capped.copy(maxMs = maxOf(capped.maxMs / 2, capped.minMs + 2_000))
        } else {
            capped
        }
        return normalise(scaled)
    }

    /**
     * Live: stay near the edge, start fast, never outrun the provider's
     * segment window.
     *
     * ### Why live resumes from a stall with the full cushion
     *
     * `rebufMs` is what the player waits for *after a stall*, and on live it
     * is set to the whole of `minMs` rather than a fraction of it. That looks
     * like making stalls worse and is the opposite.
     *
     * A raw TS channel arrives at exactly playback rate (see
     * [LiveBufferPacer]), so a player that resumes with two and a half
     * seconds in hand holds two and a half seconds for as long as the channel
     * is on: there is no surplus bandwidth to earn more with. The next dip
     * spends it and stalls again. Resuming at the level the load control calls
     * healthy costs a second or so more on the one stall and buys a margin
     * that survives the next dip — one pause instead of five, which is the
     * complaint this answers.
     *
     * It costs nothing at tune-in. Time-to-first-frame is `playMs`, which is
     * untouched, so zapping stays as fast as it was.
     */
    private fun liveWindow(profile: String, isTv: Boolean): Window = when (profile) {
        // Lowest latency. For sport, and for the users who complain about
        // being behind the broadcast.
        // Lowest latency, for sport and anyone who complains about being
        // behind the broadcast. Kept small on purpose — a little cushion, not
        // much, so it stays close to the edge.
        "low" -> Window(minMs = 3_000, maxMs = 10_000, playMs = 1_000, rebufMs = 3_000)
        // Most tolerant of a bad line: a deep cushion for a flaky raw-TS feed.
        // rebufMs is the whole of minMs (see the class note on resuming), and
        // playMs stays small so a channel zap is still instant despite the deep
        // steady-state buffer.
        "large" -> Window(minMs = 10_000, maxMs = 40_000, playMs = 1_500, rebufMs = 10_000)
        else -> if (isTv) {
            // Balanced: enough runway that a throttled single-connection TS
            // stream rides out a dip without the pacer having to slow playback,
            // while playback still starts in ~1.5s on a channel change. Resumes
            // from a stall with the full minMs cushion (rebufMs == minMs).
            Window(minMs = 6_000, maxMs = 24_000, playMs = 1_500, rebufMs = 6_000)
        } else {
            // A phone changes networks mid-stream in a way a set-top box does
            // not, so it keeps a shallower steady-state cushion (4s) that the
            // LiveBufferPacer rebuilds from more readily on a mobile link.
            Window(minMs = 4_000, maxMs = 24_000, playMs = 1_500, rebufMs = 4_000)
        }
    }

    /** VOD: hoard while the network is good, start without a long spinner. */
    private fun vodWindow(profile: String, isTv: Boolean): Window = when (profile) {
        "low" -> Window(minMs = 10_000, maxMs = 30_000, playMs = 1_500, rebufMs = 3_000)
        "large" -> Window(minMs = 60_000, maxMs = 180_000, playMs = 2_500, rebufMs = 5_000)
        else -> if (isTv) {
            Window(minMs = 30_000, maxMs = 120_000, playMs = 2_000, rebufMs = 5_000)
        } else {
            Window(minMs = 20_000, maxMs = 90_000, playMs = 2_000, rebufMs = 4_000)
        }
    }

    /**
     * Apply a user's explicit minimum, and keep the result legal.
     *
     * `DefaultLoadControl.Builder` does not clamp — it asserts, and throws
     * `IllegalArgumentException` from the constructor if `maxMs < minMs` or if
     * either start threshold exceeds `minMs`. That is a crash on the first
     * frame of playback, from a settings screen slider, so the clamping has to
     * happen here rather than being left to the caller to remember.
     */
    fun withMinOverride(w: Window, overrideMs: Int): Window =
        if (overrideMs <= 0) w else normalise(w.copy(minMs = overrideMs))

    private fun normalise(w: Window): Window {
        val min = w.minMs.coerceAtLeast(1_000)
        val max = w.maxMs.coerceAtLeast(min)
        return Window(
            minMs = min,
            maxMs = max,
            playMs = w.playMs.coerceIn(250, min),
            rebufMs = w.rebufMs.coerceIn(250, min),
        )
    }
}
