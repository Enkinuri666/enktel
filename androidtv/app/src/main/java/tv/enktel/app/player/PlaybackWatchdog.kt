package tv.enktel.app.player

import kotlin.random.Random

/**
 * Notices a stream that has stopped working without telling anyone, and
 * decides how hard to push it back into life.
 *
 * ### Why the player's own errors are not enough
 *
 * Every recovery path the engine had before this one hung off something the
 * player *reported*: an error, `STATE_ENDED`, a network change, or a long
 * spell in `STATE_BUFFERING`. The failures viewers actually describe on cheap
 * TV hardware report nothing at all:
 *
 *  - **Picture frozen, sound carrying on.** The budget H.264/HEVC decoders in
 *    Fire TV sticks occasionally wedge on a broken GOP. The player is
 *    `READY` and `isPlaying`, the clock moves, audio comes out, and no video
 *    frame is released again until someone changes channel.
 *  - **Picture moving, no sound.** An audio sink deadlock, usually after a
 *    format change on a passthrough route. Same story: `READY`, playing.
 *  - **Everything stopped, still `READY`.** A PTS discontinuity in a live TS
 *    stream that leaves the playhead pinned.
 *  - **Buffering forever on an open socket.** The panel stops sending, the
 *    socket stays up, and OkHttp's read timeout is minutes away.
 *  - **A storm of dropped frames.** The decoder is keeping up badly rather
 *    than not at all.
 *
 * Each of those is visible in the counters Media3 already keeps, so this
 * samples them once a second and turns "has not moved for N seconds" into a
 * decision.
 *
 * ### The ladder
 *
 * The answer to a stall escalates. Cheapest first, because the cheap one
 * usually works and is invisible:
 *
 *  1. **Tier 1, soft kick.** Re-seek: the live edge on a channel, the current
 *     position on a film. Clears segment drift and a pinned PTS. On an HLS
 *     channel and on a film the connection is not touched. A raw MPEG-TS
 *     channel has nowhere to seek to, so there Media3 drops the connection and
 *     opens the channel again: a restart, and counted as one in [LiveRestarts].
 *  2. **Tier 2, clean restart.** Stop, cancel this stream's HTTP calls, clear
 *     and re-prepare the same source. Backed off with jitter so a struggling
 *     panel is not hammered, and bounded so a dead channel is eventually
 *     reported instead of retried forever.
 *  3. **Tier 3, rescue.** When the same stream has stalled again within
 *     [Config.repeatWindowMs] of the last recovery, the stream is not the
 *     problem being fixed by restarting it. Skip the decoder that just failed,
 *     force software audio, or move to another URL shape.
 *
 * Thirty seconds of clean playback forgets the history: a channel that
 * hiccuped once an hour ago is not on its last chance now.
 *
 * Some errors skip the ladder entirely. See [onTerminalError].
 *
 * ### Pure
 *
 * No Android types and no player: samples go in, decisions come out, and the
 * clock and the jitter come from the caller. [PlaybackWatchdogTest] walks
 * every signal and every rung of the ladder without a device, which is the
 * only way to test a freeze that takes three seconds to happen.
 */
class PlaybackWatchdog(
    private val config: Config = Config(),
    private val random: Random = Random.Default,
) {

    /** Thresholds. Defaults are the values in the playback spec. */
    data class Config(
        /** How often the engine samples. Informational; the engine owns the timer. */
        val pollMs: Long = 1_000,
        /** Rendered video frames not advancing while READY and playing. */
        val videoFreezeMs: Long = 3_000,
        /** Rendered audio buffers not advancing while video is fine. */
        val audioStallMs: Long = 4_000,
        /** A live playhead not advancing while READY and playing. */
        val positionStallMs: Long = 4_000,
        /**
         * BUFFERING with playWhenReady on live, with the buffer not filling.
         *
         * Counted from the last time the buffer grew, not from when buffering
         * began. A channel arrives at the speed it is broadcast, so refilling
         * the ten seconds the "High" buffer asks for takes ten seconds of
         * waiting. Counted from the start, this restarted the channel in the
         * second it was about to play, and threw away what it had waited for.
         */
        val liveBufferingTimeoutMs: Long = 10_000,
        /** BUFFERING on live that ends in a restart even while the buffer creeps up. */
        val liveBufferingCeilingMs: Long = 30_000,
        /** How much more buffer counts as filling. */
        val bufferGrowthMs: Long = 500,
        /**
         * A live connection this quiet while the picture waits is dead.
         *
         * Only while buffering: a panel that sends a segment at a time is
         * quiet for most of every segment, and hanging up on a channel that is
         * still playing out the last one is what made it loop.
         */
        val liveSilenceMs: Long = 15_000,
        /** Buffering for less than this is not yet a stall, however quiet the line. */
        val liveSilenceGraceMs: Long = 2_000,
        /**
         * Continuous BUFFERING on a film. Longer than live on purpose: a VOD
         * buffer is deep, and a long refill on a throttled panel is not yet a
         * dead socket. Same value as LiveRecovery.VOD_STALL_MS,
         * the engine's old stall check.
         */
        val vodBufferingTimeoutMs: Long = 40_000,
        /** Dropped frames inside one [dropWindowMs] that count as a storm. */
        val dropStormFrames: Int = 60,
        val dropWindowMs: Long = 3_000,
        /** Consecutive storm windows before the decoder is replaced. */
        val dropStormWindows: Int = 2,
        /** Clean playback that forgets every earlier stall. */
        val cleanResetMs: Long = 30_000,
        /** A stall this soon after a recovery means the recovery did not hold. */
        val repeatWindowMs: Long = 30_000,
        /** Tier 2 attempts before the stream is reported dead. */
        val maxTier2Attempts: Int = 5,
        /** Tier 2 backoff: 1s, 2s, 4s, 8s, then 8s. */
        val backoffBaseMs: Long = 1_000,
        val backoffMaxMs: Long = 8_000,
        /** ± this fraction of the backoff, so devices on one panel do not retry in step. */
        val jitterFraction: Double = 0.2,
    )

    /** One reading of the player, taken on its own thread. */
    data class Sample(
        val nowMs: Long,
        val state: State,
        val playWhenReady: Boolean,
        val isPlaying: Boolean,
        val live: Boolean,
        /** A video track is selected and its counters can be trusted. See [Sample.videoReliable]. */
        val hasVideo: Boolean,
        val hasAudio: Boolean,
        val audioMuted: Boolean = false,
        val videoRendered: Long = 0,
        val audioRendered: Long = 0,
        val droppedTotal: Long = 0,
        val positionMs: Long = 0,
        /**
         * False when video frames are released by hardware without passing
         * through the counter — tunneled playback. A counter that cannot move
         * must not be read as a freeze.
         */
        val videoReliable: Boolean = true,
        /**
         * False when audio bypasses the counted path in large bursts —
         * offloaded playback, where several seconds of compressed audio go to
         * the DSP at once and the counter legitimately sits still.
         */
        val audioReliable: Boolean = true,
        /** What is buffered ahead of the playhead. */
        val bufferedMs: Long = 0,
        /** Since the stream's connection last delivered anything; 0 when it just did or it is not known. */
        val silentMs: Long = 0,
        /**
         * The channel is already opening its next connection by itself; see
         * SteadyStream. A restart from here would only hang up on that.
         */
        val reconnecting: Boolean = false,
    )

    enum class State { IDLE, BUFFERING, READY, ENDED }

    enum class Signal { VIDEO_FREEZE, AUDIO_STALL, POSITION_STALL, BUFFERING_TIMEOUT, DROP_STORM }

    enum class Tier { RESYNC, TIER_1, TIER_2, TIER_3 }

    /** What tier 3 should change before restarting. */
    enum class Rescue {
        /** Skip the video decoder that was running, for the rest of the session. */
        SKIP_VIDEO_DECODER,
        /** Skip the platform audio decoder, so FFmpeg picks the track up. */
        SOFTWARE_AUDIO,
        /** Move to the next URL shape, or reread .ts as .m3u8 and back. */
        ALTERNATE_SOURCE,
    }

    /** Why playback was given up on. */
    enum class FailReason {
        AUTH_REJECTED,
        NOT_FOUND,
        LINE_IN_USE,
        TLS,
        /** Every gateway, relay and proxy refused this location. */
        GEO_BLOCKED,
        RETRIES_EXHAUSTED,
    }

    sealed interface Decision {
        /** Nothing to do. */
        data object None : Decision

        /** Worth showing on the stats overlay; not worth acting on yet. */
        data class Degraded(val signal: Signal, val dropsInWindow: Int) : Decision

        /**
         * Act. [delayMs] is how long to wait first; only tier 2 waits.
         * [attempt] counts tier 2 attempts, 1-based, and is 0 otherwise.
         */
        data class Recover(
            val tier: Tier,
            val signal: Signal?,
            val delayMs: Long = 0,
            val attempt: Int = 0,
            val rescue: Rescue? = null,
        ) : Decision

        /** Stop. No retry will change the answer. */
        data class Fail(val reason: FailReason, val httpCode: Int = 0) : Decision
    }

    /** What the diagnostics overlay shows. */
    data class Snapshot(
        val phase: Phase = Phase.IDLE,
        val lastSignal: Signal? = null,
        val lastTier: Tier? = null,
        val tier2Attempts: Int = 0,
        val recoveries: Int = 0,
        val dropsInWindow: Int = 0,
        val failReason: FailReason? = null,
    )

    enum class Phase { IDLE, WATCHING, DEGRADED, RECOVERING, FAILED }

    var snapshot: Snapshot = Snapshot()
        private set

    // ---- detection state, reset on every new stream and every recovery ----

    private var lastVideo = -1L
    private var lastVideoMoveMs = 0L
    private var videoEverMoved = false
    private var lastAudio = -1L
    private var lastAudioMoveMs = 0L
    private var audioEverMoved = false
    private var lastPosition = Long.MIN_VALUE
    private var lastPositionMoveMs = 0L
    private var bufferingSinceMs = 0L
    private var bufferGrewAtMs = 0L
    private var bufferMarkMs = 0L
    private var windowStartMs = 0L
    private var windowStartDropped = -1L
    private var stormWindows = 0

    // ---- escalation state, kept across restarts of the same stream ----

    private var streamKey: String? = null
    private var lastRecoveryAtMs = 0L
    private var cleanSinceMs = 0L
    private var ladder = 0 // 0 = nothing tried, 1 = tier 1 tried, 2+ = tier 2 tried
    private var tier2Attempts = 0
    private var failed = false

    /**
     * A stream is about to be prepared.
     *
     * The same [key] again — a restart this class asked for, or a fallback
     * candidate for the same channel — keeps the escalation history, so a
     * restart that does not hold climbs the ladder instead of starting at
     * the bottom every time. A different key is a different channel and starts
     * clean.
     */
    fun beginStream(key: String) {
        if (key != streamKey) {
            streamKey = key
            lastRecoveryAtMs = 0L
            ladder = 0
            tier2Attempts = 0
            failed = false
            snapshot = Snapshot(phase = Phase.WATCHING)
        }
        resetDetection()
    }

    /**
     * Take one reading and decide.
     *
     * Only watches while the viewer expects pictures: `playWhenReady` true and
     * the player neither idle nor ended. A paused player renders nothing, and
     * every counter here would read as stalled.
     */
    fun onSample(s: Sample): Decision {
        if (failed) return Decision.None
        val watching = s.playWhenReady && (s.state == State.READY || s.state == State.BUFFERING)
        if (!watching) {
            resetDetection()
            return Decision.None
        }

        forgetIfClean(s)

        if (s.state == State.BUFFERING && s.reconnecting) {
            bufferingSinceMs = 0L
            rearmCounters(s)
            return Decision.None
        }
        if (s.state == State.BUFFERING) {
            if (bufferingSinceMs == 0L) {
                bufferingSinceMs = s.nowMs
                bufferGrewAtMs = s.nowMs
                bufferMarkMs = s.bufferedMs
            } else if (s.bufferedMs >= bufferMarkMs + config.bufferGrowthMs) {
                bufferGrewAtMs = s.nowMs
                bufferMarkMs = s.bufferedMs
            } else if (s.bufferedMs < bufferMarkMs) {
                // Emptied by a restart inside the player. Measure from here,
                // without calling it growth.
                bufferMarkMs = s.bufferedMs
            }
            // Counters do not move while buffering, by definition. Re-arm them
            // so the first second after buffering is not read as a freeze.
            rearmCounters(s)
            return if (bufferingTooLong(s)) escalate(s, Signal.BUFFERING_TIMEOUT) else Decision.None
        }
        bufferingSinceMs = 0L

        if (!s.isPlaying) {
            // READY but not playing: audio focus loss, a suppression reason.
            // Not a stall, and nothing should be measured across it.
            rearmCounters(s)
            return Decision.None
        }

        // Video freeze.
        val videoWatched = s.hasVideo && s.videoReliable
        if (videoWatched) {
            if (s.videoRendered != lastVideo) {
                if (lastVideo >= 0 && s.videoRendered > lastVideo) videoEverMoved = true
                lastVideo = s.videoRendered
                lastVideoMoveMs = s.nowMs
            } else if (videoEverMoved && s.nowMs - lastVideoMoveMs >= config.videoFreezeMs) {
                return escalate(s, Signal.VIDEO_FREEZE)
            }
        }
        val videoHealthy = !videoWatched || s.nowMs - lastVideoMoveMs < config.pollMs * 2

        // Audio stall: only meaningful while the picture proves the pipeline
        // is otherwise moving, or the position stall below says it better.
        if (s.hasAudio && !s.audioMuted && s.audioReliable) {
            if (s.audioRendered != lastAudio) {
                if (lastAudio >= 0 && s.audioRendered > lastAudio) audioEverMoved = true
                lastAudio = s.audioRendered
                lastAudioMoveMs = s.nowMs
            } else if (audioEverMoved && videoHealthy && s.hasVideo &&
                s.nowMs - lastAudioMoveMs >= config.audioStallMs
            ) {
                return escalate(s, Signal.AUDIO_STALL)
            }
        }

        // Position stall, live only: a film's clock can legitimately sit still
        // at a chapter boundary on some containers, a channel's cannot.
        if (s.live) {
            if (s.positionMs != lastPosition) {
                lastPosition = s.positionMs
                lastPositionMoveMs = s.nowMs
            } else if (s.nowMs - lastPositionMoveMs >= config.positionStallMs) {
                return escalate(s, Signal.POSITION_STALL)
            }
        }

        // Dropped-frame storm, measured in fixed windows.
        if (windowStartDropped < 0) {
            windowStartDropped = s.droppedTotal
            windowStartMs = s.nowMs
        } else if (s.nowMs - windowStartMs >= config.dropWindowMs) {
            val drops = (s.droppedTotal - windowStartDropped).coerceAtLeast(0).toInt()
            windowStartDropped = s.droppedTotal
            windowStartMs = s.nowMs
            if (drops > config.dropStormFrames) {
                stormWindows++
                snapshot = snapshot.copy(phase = Phase.DEGRADED, lastSignal = Signal.DROP_STORM, dropsInWindow = drops)
                if (stormWindows >= config.dropStormWindows) {
                    stormWindows = 0
                    return recover(s.nowMs, Tier.TIER_3, Signal.DROP_STORM, Rescue.SKIP_VIDEO_DECODER)
                }
                return Decision.Degraded(Signal.DROP_STORM, drops)
            } else {
                stormWindows = 0
                if (snapshot.phase == Phase.DEGRADED || snapshot.phase == Phase.RECOVERING) {
                    snapshot = snapshot.copy(phase = Phase.WATCHING, dropsInWindow = drops)
                } else {
                    snapshot = snapshot.copy(dropsInWindow = drops)
                }
            }
        }
        return Decision.None
    }

    private fun bufferingTooLong(s: Sample): Boolean {
        val waited = s.nowMs - bufferingSinceMs
        if (!s.live) return waited >= config.vodBufferingTimeoutMs
        return s.nowMs - bufferGrewAtMs >= config.liveBufferingTimeoutMs ||
            waited >= config.liveBufferingCeilingMs ||
            (waited >= config.liveSilenceGraceMs && s.silentMs >= config.liveSilenceMs)
    }

    /**
     * The player fell off the back of the live window.
     *
     * Re-join silently. Not charged to the ladder: drifting behind on a long
     * session says nothing about the stream, and costs one seek to fix.
     */
    fun onBehindLiveWindow(): Decision = Decision.Recover(Tier.RESYNC, signal = null)

    /**
     * An HTTP status, or a TLS failure, that no retry will change.
     *
     * 401 and 403 are the panel refusing these credentials. 404 on a stream
     * URL that never played is a channel that is not there. 458 is how Xtream
     * panels say the line's connection cap is reached, and is the one that
     * matters most: retrying it opens *more* connections against a panel that
     * has just said there are too many, which is how a line gets banned. So:
     * zero retries, zero fallback candidates, and a reason the viewer can act
     * on.
     */
    fun onTerminalError(reason: FailReason, httpCode: Int = 0): Decision {
        failed = true
        snapshot = snapshot.copy(phase = Phase.FAILED, failReason = reason)
        return Decision.Fail(reason, httpCode)
    }

    /**
     * The same stream again, from the bottom of the ladder.
     *
     * For a live channel that has been playing: running out of attempts ends
     * this round, not the channel. See LivePatience.
     */
    fun startOver() {
        streamKey?.let { key ->
            streamKey = null
            beginStream(key)
        }
    }

    /** The engine has acted on a [Decision.Recover]; start measuring afresh. */
    fun onRecoveryApplied(nowMs: Long) {
        resetDetection()
        cleanSinceMs = nowMs
    }

    private fun escalate(s: Sample, signal: Signal): Decision {
        val now = s.nowMs
        val repeat = lastRecoveryAtMs != 0L && now - lastRecoveryAtMs < config.repeatWindowMs
        if (!repeat && ladder == 0) return recover(now, Tier.TIER_1, signal)
        if (ladder == 1 && !repeat) return recover(now, Tier.TIER_1, signal)
        if (ladder == 1) {
            // Tier 1 did not hold: restart cleanly.
            return tier2(now, signal)
        }
        // Tier 2 already tried. Stalling again within the window means the
        // restart did not hold either, so change something before trying again.
        if (repeat && snapshot.lastTier == Tier.TIER_2) {
            return recover(now, Tier.TIER_3, signal, rescueFor(signal))
        }
        return tier2(now, signal)
    }

    private fun tier2(now: Long, signal: Signal): Decision {
        if (tier2Attempts >= config.maxTier2Attempts) {
            return onTerminalError(FailReason.RETRIES_EXHAUSTED)
        }
        tier2Attempts++
        return recover(now, Tier.TIER_2, signal, attempt = tier2Attempts, delayMs = backoffMs(tier2Attempts))
    }

    private fun recover(
        now: Long,
        tier: Tier,
        signal: Signal?,
        rescue: Rescue? = null,
        attempt: Int = 0,
        delayMs: Long = 0,
    ): Decision {
        lastRecoveryAtMs = now + delayMs
        ladder = when (tier) {
            Tier.TIER_1 -> maxOf(ladder, 1)
            Tier.TIER_2, Tier.TIER_3 -> 2
            Tier.RESYNC -> ladder
        }
        snapshot = snapshot.copy(
            phase = Phase.RECOVERING,
            lastSignal = signal,
            lastTier = tier,
            tier2Attempts = tier2Attempts,
            recoveries = snapshot.recoveries + 1,
        )
        resetDetection()
        return Decision.Recover(tier, signal, delayMs = delayMs, attempt = attempt, rescue = rescue)
    }

    /** 1s, 2s, 4s, 8s, 8s, each ± [Config.jitterFraction]. */
    fun backoffMs(attempt: Int): Long {
        val base = (config.backoffBaseMs shl (attempt - 1).coerceIn(0, 10)).coerceAtMost(config.backoffMaxMs)
        val spread = (base * config.jitterFraction).toLong()
        if (spread <= 0) return base
        return (base + random.nextLong(-spread, spread + 1)).coerceAtLeast(0)
    }

    private fun rescueFor(signal: Signal): Rescue = when (signal) {
        Signal.VIDEO_FREEZE, Signal.DROP_STORM -> Rescue.SKIP_VIDEO_DECODER
        Signal.AUDIO_STALL -> Rescue.SOFTWARE_AUDIO
        Signal.POSITION_STALL, Signal.BUFFERING_TIMEOUT -> Rescue.ALTERNATE_SOURCE
    }

    private fun forgetIfClean(s: Sample) {
        if (s.state != State.READY || !s.isPlaying) {
            cleanSinceMs = 0L
            return
        }
        if (cleanSinceMs == 0L) cleanSinceMs = s.nowMs
        if (ladder > 0 && s.nowMs - cleanSinceMs >= config.cleanResetMs &&
            s.nowMs - lastRecoveryAtMs >= config.cleanResetMs
        ) {
            ladder = 0
            tier2Attempts = 0
            lastRecoveryAtMs = 0L
            snapshot = snapshot.copy(phase = Phase.WATCHING, tier2Attempts = 0)
        }
    }

    private fun rearmCounters(s: Sample) {
        lastVideo = s.videoRendered
        lastVideoMoveMs = s.nowMs
        lastAudio = s.audioRendered
        lastAudioMoveMs = s.nowMs
        lastPosition = s.positionMs
        lastPositionMoveMs = s.nowMs
    }

    private fun resetDetection() {
        lastVideo = -1L
        lastVideoMoveMs = 0L
        videoEverMoved = false
        lastAudio = -1L
        lastAudioMoveMs = 0L
        audioEverMoved = false
        lastPosition = Long.MIN_VALUE
        lastPositionMoveMs = 0L
        bufferingSinceMs = 0L
        bufferGrewAtMs = 0L
        bufferMarkMs = 0L
        windowStartDropped = -1L
        windowStartMs = 0L
        stormWindows = 0
    }

    companion object {
        /**
         * HTTP statuses that end playback at once.
         *
         * 404 is here for the first load only; see [terminalFor].
         */
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404
        /** Xtream: "max connections reached" / subscription expired. */
        const val HTTP_XTREAM_LINE_IN_USE = 458

        /**
         * Map an HTTP status to a terminal reason, or null to let the normal
         * recovery handle it.
         *
         * A 404 is terminal only when nothing has played yet. Once a live
         * channel is running, a 404 is a segment that rolled off the window —
         * see [LiveRecovery] for the history of treating it otherwise — and
         * the cure is to re-join the edge, not to give up.
         */
        fun terminalFor(httpCode: Int, hasPlayed: Boolean): FailReason? = when (httpCode) {
            HTTP_UNAUTHORIZED, HTTP_FORBIDDEN -> FailReason.AUTH_REJECTED
            HTTP_XTREAM_LINE_IN_USE -> FailReason.LINE_IN_USE
            HTTP_NOT_FOUND -> if (hasPlayed) null else FailReason.NOT_FOUND
            else -> null
        }

        const val CUT_SHORT_MESSAGE =
            "The panel keeps closing this channel after a few seconds. This line is probably in use on another device. " +
                "Stop playback there, then try again."

        /** What the viewer is told. */
        fun messageFor(reason: FailReason, httpCode: Int = 0): String = when (reason) {
            FailReason.AUTH_REJECTED ->
                "The panel refused this stream (HTTP $httpCode). Check the subscription is active and not expired."
            FailReason.NOT_FOUND ->
                "The panel has no stream at this address (404). The channel list may be stale, try re-syncing."
            FailReason.LINE_IN_USE ->
                "This line is already in use on another device (HTTP 458). Stop playback there, then try again."
            FailReason.TLS ->
                "The secure connection to the panel failed (certificate or TLS error)."
            FailReason.GEO_BLOCKED ->
                "The panel refused this location, and every relay too. Settings → Network takes a proxy or relay."
            FailReason.RETRIES_EXHAUSTED ->
                "The stream keeps freezing. The panel may be overloaded. Try another channel or come back later."
        }
    }
}
