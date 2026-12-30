package tv.enktel.app.player

import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.util.EventLogger
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import okhttp3.OkHttpClient

data class TrackChoice(val name: String, val groupIndex: Int, val trackIndex: Int, val selected: Boolean)

data class StreamStats(
    val width: Int = 0,
    val height: Int = 0,
    val frameRate: Float = 0f,
    val videoCodec: String = "",
    val audioCodec: String = "",
    val videoBitrate: Int = 0,
    val bandwidthEstimate: Long = 0,
    val droppedFrames: Int = 0,
    val bufferAheadMs: Long = 0,
    val decoder: String = "",
    /**
     * Playback speed right now.
     *
     * On the overlay so that [LiveBufferPacer] easing off is something a
     * tester can see rather than something they have to take on trust. A
     * cushion being rebuilt and a connection that is merely slow look
     * identical from the outside, which is how the missing cushion on raw TS
     * went unnoticed for as long as it did.
     */
    val playbackSpeed: Float = 1f,
    /** True while the pacer is below 1× rebuilding the live cushion. */
    val rebuildingCushion: Boolean = false,
)

/**
 * Owns a tuned ExoPlayer instance. Buffer profiles trade zap speed vs. resilience;
 * playback errors trigger bounded auto-retry so flaky IPTV feeds recover on their own.
 */
/**
 * Per-type buffer window. VOD prioritises stability (large buffer, tolerant of
 * ISP jitter), Live prioritises latency (small buffer, fast channel zap).
 */
data class BufferConfig(
    val minMs: Int,
    val maxMs: Int,
    val playbackMs: Int,
    val rebufferMs: Int,
)

@UnstableApi
// experimentalSetDynamicSchedulingEnabled is @ExperimentalApi in Media3. It is
// behind PlaybackFeatureFlags.dynamicScheduling, off by default.
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.ExperimentalApi::class])
class PlayerEngine(
    context: Context,
    private val http: OkHttpClient,
    bufferProfile: String,
    /** "hwplus" (default) | "hw" | "sw" — see [AudioDecoding], which owns the
     *  mapping onto Media3's extension renderer modes and the reasoning behind
     *  it. Kept as a plain string so the setting flow can drive it without
     *  introducing a shared enum.
     *
     *  A prebuilt FFmpeg audio decoder *is* bundled (app/libs, since v1.53.0),
     *  so these modes select genuinely different decoders. */
    decoderMode: String = AudioDecoding.HW_PLUS,
    /** Override the profile's minimum buffer (ms). 0 = don't override. */
    minBufferOverrideMs: Int = 0,
    /**
     * Whether this engine is for a live channel rather than a film.
     *
     * A constructor parameter, not a [play] argument, because the buffering
     * window is baked into the LoadControl and the LoadControl is fixed once
     * the ExoPlayer is built. PlaybackSession rebuilds the engine when the
     * kind changes; see BufferProfiles for why one window cannot serve both.
     */
    private val live: Boolean = false,
    /** v1.26.0 — when true, force the AdaptiveTrackSelection to pin the top
     *  bitrate rendition and hold it. Used by Streaming Companion Mode so
     *  Discord viewers don't see quality flapping mid-stream. */
    lockToTopBitrate: Boolean = false,
    /** v1.50.0 — per-type buffer overrides. When non-null the engine was built
     *  with explicit VOD/Live windows from Settings and the legacy
     *  [bufferProfile] is ignored for the matching stream type. */
    vodBuffer: BufferConfig? = null,
    liveBuffer: BufferConfig? = null,
    /** Memory pool chunk size in bytes. 0 = default (16 KB). Larger values
     *  (e.g. 2 MB) reduce allocator overhead for 4K and large MKV streams. */
    allocatorSizeBytes: Int = 0,
    /**
     * Tunneled hardware playback, where the device supports it.
     *
     * Only ever applies on the television build. Configurable because tunneling
     * is one of two things that differ between the TV and mobile builds, and
     * whether a given SoC handles it cleanly for a given codec is not something
     * the app can determine — only try.
     */
    tunneling: Boolean = true,
    /**
     * Closed-caption mode — one of [ClosedCaptions.MODES].
     *
     * Off leaves subtitle handling exactly as it was, so VOD subtitle tracks and
     * external subtitle files are untouched. On, it changes two things: which
     * caption formats the MPEG-TS extractor is willing to expose, and whether an
     * untagged text track may be auto-selected.
     */
    captionMode: String = ClosedCaptions.OFF,
    /**
     * Preferred audio and subtitle languages, two-letter ISO codes, as set in
     * Settings → Playback. Empty leaves pre-1.88 behaviour: Media3 falls back
     * to the device locale for audio, and subtitles are not auto-selected
     * unless closed captions are on.
     *
     * When set, the player asks Media3 to prefer a track in this language if
     * the stream carries it — the common case of a Spanish subscriber whose
     * playlist serves every film with English by default and one Spanish
     * track somewhere further down the list. The hint is a *preference*, not
     * a filter: if no track matches, playback still starts on whatever the
     * stream offers rather than falling silent.
     */
    preferredAudioLang: String = "",
    preferredSubLang: String = "",
    /**
     * Kill switches for the experimental and device-sensitive parts of
     * playback — dynamic scheduling, audio offload, the stall watchdog, the
     * HttpEngine stack. See [PlaybackFeatureFlags]; every default is the old
     * behaviour or off.
     */
    private val flags: PlaybackFeatureFlags = PlaybackFeatureFlags(),
) {
    private var streamHttpFactory: OkHttpDataSource.Factory? = null

    /**
     * Every playback HTTP call, tagged with the stream it belongs to, so a
     * channel change can cancel the old stream's sockets before it opens the
     * new one. Built in `init`, once the live timeouts are known. See
     * [PlaybackCalls].
     */
    private lateinit var calls: PlaybackCalls

    /** The session tag the current stream's calls carry; 0 before the first. */
    private var callSession = 0L

    /** Stall detection and the recovery ladder. See [PlaybackWatchdog]. */
    private val watchdog = PlaybackWatchdog()

    /** Set while a tier 2 restart is waiting out its backoff. */
    private var pendingRecovery: Runnable? = null

    /** True once this stream has reached READY at least once. */
    private var hasPlayedThisStream = false

    /** Restarts the watchdog asked for on the current stream. */
    private var recoveryAttempt = 0

    private var videoDecoderName = ""
    private var audioDecoderName = ""
    private var videoMime = ""
    private var audioMime = ""
    private var videoHdr = ""
    private var videoBitrate = 0
    private var audioChannels = 0
    private var audioSampleRate = 0
    private var cancelledOnLastZap = 0

    /** Every wait on the current stream, by cause. See [StallLog]. */
    private val stallLog = StallLog()

    /** Every time the channel's connection was opened again. See [LiveRestarts]. */
    private val restarts = LiveRestarts()

    /** Whether the raw channel playing now is between connections. See [SteadyLiveSource]. */
    private val steady = SteadyLiveSource.Status()

    /** How long a channel that has been playing is kept going. See [LivePatience]. */
    private val patience = LivePatience()

    /** What a raw channel's connections do underneath the player. Called on the loader thread. */
    private val steadyEvents = object : SteadyStream.Events {
        override fun onLost(cause: java.io.IOException?) {
            val why = if (cause == null) LiveRestarts.Cause.PANEL_CLOSED else LiveRestarts.causeOf(cause)
            android.util.Log.i("PlayerEngine", "channel connection lost: $why")
            playerHandler.post { restarts.onEnded(why) }
        }

        override fun onRefused(cause: java.io.IOException) {
            android.util.Log.i("PlayerEngine", "channel connection refused: ${LiveRecovery.httpCodeIn(cause)} ${cause.javaClass.simpleName}")
        }

        override fun onJoined(how: TsSplice.Join) {
            android.util.Log.i("PlayerEngine", "channel goes on: $how")
            playerHandler.post {
                if (how != TsSplice.Join.BEHIND && player.playbackState == Player.STATE_READY) restarts.onUnseen()
            }
        }
    }

    /**
     * When the stream's connection last did anything: opened, or delivered
     * bytes. `elapsedRealtime`, written on the loader thread; 0 before the
     * first. The watchdog uses it to tell a dead line from a quiet one.
     */
    @Volatile
    private var lastTransferAtMs = 0L

    /** The longest the current stream has been quiet before going on by itself. */
    @Volatile
    private var longestQuietMs = 0L

    /** Watches the stream's own connections. Called on the loader threads. */
    private val streamTransfers = object : androidx.media3.datasource.TransferListener {
        override fun onTransferInitializing(
            source: androidx.media3.datasource.DataSource,
            dataSpec: androidx.media3.datasource.DataSpec,
            isNetwork: Boolean,
        ) {
            lastTransferAtMs = android.os.SystemClock.elapsedRealtime()
        }

        override fun onTransferStart(
            source: androidx.media3.datasource.DataSource,
            dataSpec: androidx.media3.datasource.DataSpec,
            isNetwork: Boolean,
        ) {
            lastTransferAtMs = android.os.SystemClock.elapsedRealtime()
            // One connection carries a raw channel, so each one that opens is
            // the channel starting again. An HLS channel opens one for every
            // segment, and those say nothing.
            val url = dataSpec.uri.toString()
            playerHandler.post {
                if (isNetwork && url == lastUrl && playsOverOneConnection()) {
                    restarts.onOpened(android.os.SystemClock.elapsedRealtime())
                }
            }
        }

        override fun onBytesTransferred(
            source: androidx.media3.datasource.DataSource,
            dataSpec: androidx.media3.datasource.DataSpec,
            isNetwork: Boolean,
            bytesTransferred: Int,
        ) = heard()

        override fun onTransferEnd(
            source: androidx.media3.datasource.DataSource,
            dataSpec: androidx.media3.datasource.DataSpec,
            isNetwork: Boolean,
        ) = Unit

        private fun heard() {
            val now = android.os.SystemClock.elapsedRealtime()
            val quiet = now - lastTransferAtMs
            if (lastTransferAtMs != 0L && quiet > longestQuietMs) longestQuietMs = quiet
            lastTransferAtMs = now
        }
    }

    /**
     * Count this app's own restart of an HLS channel. A raw channel's are
     * counted where its connection opens, whoever asked for it.
     */
    private fun countPlaylistRestart() {
        if (isLiveStream && !playsOverOneConnection()) restarts.onOpened(android.os.SystemClock.elapsedRealtime())
    }

    /** A raw live channel: one endless response, rather than a playlist of segments. */
    private fun playsOverOneConnection(): Boolean =
        isLiveStream && player.currentManifest == null &&
            currentCandidate?.mimeType != androidx.media3.common.MimeTypes.APPLICATION_M3U8 &&
            lastUrl?.let { ZapPlan.isPlaylist(it) } == false

    // Download rate for films and series, from the VOD cache's network byte
    // counter. The bandwidth meter only reports when a transfer ends, and a
    // progressive film is one transfer that can last the whole evening, so
    // its estimate goes stale exactly when it is wanted.
    private var lastNetBytes = -1L
    private var lastNetSampleMs = 0L
    private var downloadBps = 0L

    /** What the stats-for-nerds overlay reads. See [PlaybackDiagnostics]. */
    val diagnostics = MutableStateFlow(PlaybackDiagnostics(flags = flags))

    /** The watchdog's view of the current stream, once a second. */
    val watchdogState = MutableStateFlow(PlaybackWatchdog.Snapshot())

    /**
     * Set when playback stopped for good, with the reason as a value. Cleared
     * when a new stream starts. [error] still carries the sentence to show.
     */
    val playbackError = MutableStateFlow<PlaybackError?>(null)

    /**
     * The DRM for the item being prepared, or null when it is in the clear.
     *
     * Held on the engine for the same reason as [forcedMimeType]: the fallback
     * chain re-enters `playInternal` per candidate, and the media source
     * factory is built once at construction, so the provider has to read the
     * current value rather than be handed one.
     */
    @Volatile
    private var pendingDrm: tv.enktel.app.data.m3u.DrmInfo? = null

    /**
     * Per-channel User-Agent, from `#EXTVLCOPT:http-user-agent=`.
     *
     * Some sources answer for exactly one User-Agent and 403 everything else,
     * which the single global UA cannot fix without breaking the rest of the
     * playlist. Blank restores the app default, so the override cannot leak
     * from one channel onto the next.
     */
    fun setStreamUserAgent(ua: String) {
        streamUserAgent = ua.ifBlank { tv.enktel.app.DEFAULT_UA }
        streamHttpFactory?.setUserAgent(streamUserAgent)
    }

    @Volatile
    private var streamUserAgent: String = tv.enktel.app.DEFAULT_UA

    /**
     * Non-null while LibVLC is playing this stream instead of Media3. The
     * player screens compose [VlcFallbackSurface] for it; see [VlcFallback]
     * for when the hand-off happens and why Media3 stays primary.
     */
    val vlcFallbackUrl = MutableStateFlow<String?>(null)

    /** The UA LibVLC should present — the same one Media3 was using. */
    val vlcUserAgent: String get() = streamUserAgent

    /** Hand the current stream to LibVLC. False when it cannot help (DRM,
     *  non-HTTP scheme) so the caller reports the Media3 error instead. */
    private fun handOffToVlc(url: String?): Boolean {
        if (url == null || pendingDrm != null) return false
        if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
        android.util.Log.i("PlayerEngine", "Media3 gave up; handing off to LibVLC")
        player.stop()
        error.value = null
        vlcFallbackUrl.value = url
        return true
    }

    /** Called by the VLC surface when LibVLC fails as well. */
    fun onVlcFailed() {
        vlcFallbackUrl.value = null
        error.value = "Stream could not be opened by Media3 or LibVLC"
        diagnose(lastUrl)
    }



    private val bandwidthMeter = DefaultBandwidthMeter.getSingletonInstance(context)
    // Track selection: explicitly pair DefaultTrackSelector with an adaptive
    // factory so ABR (adaptive bitrate) is on by default for HLS/DASH streams
    // that publish multiple renditions. See QuickAdaptation. The
    // user can then override the adaptive pick per-track through the
    // Video/Audio quality dialog (see selectTrack / videoQualityOptions).
    val trackSelector = DefaultTrackSelector(
        context,
        QuickAdaptation(),
    ).apply {
        if (lockToTopBitrate) {
            parameters = buildUponParameters()
                .setForceHighestSupportedBitrate(true)
                .build()
        }
    }

    val stats = MutableStateFlow(StreamStats())
    val error = MutableStateFlow<String?>(null)

    /**
     * The container actually being played right now — "HLS", "MPEG-TS", "MP4",
     * "MKV", "WebM" or "AUTO" — as opposed to the format the viewer *asked* for.
     * The two differ whenever the resolver falls back (HLS preferred but the
     * panel only serves raw TS, say), so the stats overlay reads this rather
     * than the setting and stops claiming HLS over a TS stream.
     */
    val activeContainer = MutableStateFlow("")
    /** true while ExoPlayer is in BUFFERING state — surfaced so the UI can show
     *  the branded animated loader over the video pane. */
    val buffering = MutableStateFlow(false)
    /** Native frame rate reported by the current video track, or 0 if unknown.
     *  UI observes this so it can command a matching HDMI refresh rate. */
    val videoFrameRate = MutableStateFlow(0f)
    private var dropped = 0

    // Rendered-frame bookkeeping for the measured frame rate. See [push].
    /** Frame rate the container declared, 0 when it declared none. */
    private var declaredFps = 0f
    private var lastRenderedFrames = 0L
    private var lastRenderSampleNs = 0L
    private var measuredFps = 0f

    /**
     * The measured rate, once it has held still long enough to be believed.
     *
     * Published exactly once per stream, and that is not a nicety. The only
     * consumer of [videoFrameRate] is RefreshRateMatcher, which sets
     * `preferredDisplayModeId` — an HDMI mode change that blanks a television
     * for a second or two. Publishing a *measurement* every second turned that
     * into a recurring event: 24 and 25 fps sit one frame apart, the original
     * snap tolerance was 1.5, so the decision boundary fell at 24.5 and half a
     * frame of sampling noise walked back and forth across it. A tester saw a
     * stream play, cut out, recover and cut out again on a full 15 s buffer
     * with zero dropped frames — not buffering at all, the panel resyncing.
     *
     * So the rate is latched: agree with itself for [FrameRates.AGREE_SAMPLES]
     * consecutive seconds, publish once, and never again for this stream. A
     * declared rate still wins outright and needs none of this, because a
     * container does not change its mind mid-stream.
     */
    private var latchedFps = 0f
    private val fpsLatch = FrameRates.Latch()

    private var retries = 0
    private var lastUrl: String? = null
    // Fallback-chain state: remaining candidate URLs to try (in priority
    // order) if the current one keeps failing.  Populated by
    // playCandidates(); empty when playing a single fixed url via play().
    private var candidateQueue: MutableList<Candidate> = mutableListOf()
    /** What is loaded right now, so a container failure can re-read the same
     *  URL as HLS before giving up on it. */
    private var currentCandidate: Candidate? = null
    private var candidateLive = false
    private var candidateStartMs = 0L
    private var candidateSubUrl = ""
    /** Surfaced so the UI can show "trying an alternate stream source…"
     *  instead of a flat error while the fallback chain is still working. */
    val triedFallback = MutableStateFlow(false)

    /** True while a dropped live feed is being picked back up, so the UI can
     *  say "reconnecting" rather than showing a bare spinner. */
    val reconnecting = MutableStateFlow(false)

    @Volatile
    private var isLiveStream = false
    private var liveReconnects = 0
    private var playingSinceMs = 0L
    private var bufferingSinceMs = 0L
    /** Times the panel has refused this channel before it ever played. */
    private var doorTries = 0
    private val playerHandler by lazy { android.os.Handler(player.applicationLooper) }

    /**
     * Must be declared **above** `init`.
     *
     * Kotlin runs property initialisers and init blocks in declaration order,
     * so a property declared below `init` is still null while `init` executes.
     * This one is used by [watchNetwork], which `init` calls — with the
     * declaration further down the file it was dereferenced before it existed
     * and every PlayerEngine construction died with a NullPointerException,
     * i.e. the app crashed the moment anyone opened live TV or a film.
     */
    private val diagScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )

    /**
     * Pick a dropped live feed back up.
     *
     * Backed off, because a panel that just hung up on us is often busy, and a
     * tight reconnect loop is how a client gets its IP throttled.
     */
    /**
     * Where a fresh candidate should start.
     *
     * Was `candidateStartMs` at both call sites — the position the *stream*
     * began at, which is a resume point or zero. Walking the fallback chain
     * half an hour into a film therefore restarted it half an hour earlier,
     * so the recovery was more disruptive than the fault it was recovering
     * from. Live is unaffected: its answer is still "the edge", expressed as
     * a start position of zero.
     */
    private fun resumeStartMs(): Long {
        val at = LiveRecovery.resumePositionMs(
            isLiveStream,
            runCatching { player.currentPosition }.getOrDefault(0L),
        )
        return when {
            at == LiveRecovery.RESUME_AT_EDGE -> 0L
            at > 0L -> at
            // Nothing has played yet, so there is no "where the viewer is".
            // Honour the start position the caller asked for, which on a
            // resumed film is the whole point of the call.
            else -> candidateStartMs
        }
    }

    private fun reconnectStream() {
        if (keepsGoing()) {
            rejoin(null)
            return
        }
        if (liveReconnects >= MAX_LIVE_RECONNECTS) {
            error.value = if (isLiveStream) {
                "The stream keeps dropping — the panel may be overloaded or the line in use elsewhere"
            } else {
                "This title keeps stopping — the panel may be overloaded. Try again, or pick another source."
            }
            reconnecting.value = false
            return
        }
        liveReconnects++
        reconnecting.value = true
        playingSinceMs = 0L
        // Read the position now, on the player's own thread, while the player
        // still has one: the postDelayed below runs up to sixteen seconds
        // later and `prepare()` on a failed player can reset it.
        val resumeAt = LiveRecovery.resumePositionMs(
            isLiveStream,
            runCatching { player.currentPosition }.getOrDefault(0L),
        )
        val delayMs = (1000L shl minOf(liveReconnects - 1, 4)).coerceAtMost(16_000L)
        pendingReconnect?.let { playerHandler.removeCallbacks(it) }
        restarts.onEnded(LiveRestarts.Cause.REFRESH)
        val reconnect = Runnable {
            try {
                countPlaylistRestart()
                // Live re-joins at the edge. A film does not: the default
                // position of a file is zero, and seeking there is how a
                // forty-minute-in stall used to restart the opening titles.
                if (resumeAt == LiveRecovery.RESUME_AT_EDGE) {
                    player.seekToDefaultPosition()
                } else if (resumeAt > 0L) {
                    player.seekTo(resumeAt)
                }
                player.prepare()
                player.play()
            } catch (_: Throwable) { /* player torn down mid-wait */ }
        }
        pendingReconnect = reconnect
        playerHandler.postDelayed(reconnect, delayMs)
    }

    /** Whether this is a channel that has been playing, and so is not given up on. See [LivePatience]. */
    private fun keepsGoing(): Boolean = isLiveStream && patience.hasProvedItself

    /**
     * Open a channel that was playing again, from its own address.
     *
     * Everything is built anew: the panel's redirect, which carries a token
     * that may have run out, the connection, and the reader. [cause] is what
     * went wrong, for the viewer, who is told only when it takes a while.
     */
    private fun rejoin(cause: Throwable?) {
        val now = android.os.SystemClock.elapsedRealtime()
        val message = LiveRecovery.whyGone(cause)
        val wait = patience.onBroken(now)
        android.util.Log.i("PlayerEngine", "channel broke, again in $wait ms: ${cause?.let { LiveRecovery.httpCodeIn(it) } ?: "ended"}")
        if (wait == null) {
            failStream(
                PlaybackWatchdog.FailReason.RETRIES_EXHAUSTED,
                LiveRecovery.httpCodeIn(cause),
                message.removeSuffix(" Still trying.") + " Try another channel or come back later.",
            )
            return
        }
        restarts.onEnded(LiveRestarts.Cause.REFRESH)
        watchdog.startOver()
        scheduleRestart(wait)
        if (patience.shouldSayWhy(now) && player.playWhenReady) error.value = message
    }

    // The one scheduled reconnect, kept so a new title can cancel it. Left
    // alone, a reconnect queued for a film that stalled at 40:00 fired on the
    // next episode opened inside the wait and jumped it to 40:00.
    private var pendingReconnect: Runnable? = null

    private fun cancelPendingReconnect() {
        pendingReconnect?.let { playerHandler.removeCallbacks(it) }
        pendingReconnect = null
    }

    /**
     * Pick playback back up when the network returns.
     *
     * Switching Wi-Fi to mobile, or a router rebooting, kills the socket
     * underneath a live feed. Depending on timing that surfaces as an error, a
     * silent ENDED, or an indefinite buffer — and in the last two cases nothing
     * else here would ever retry. Watching the transport directly covers all
     * three, and reconnects the moment there is a network to reconnect on
     * rather than after a backoff that started while there wasn't one.
     */
    private fun watchNetwork() {
        diagScope.launch {
            var previous = tv.enktel.app.data.net.NetworkClass.kind.value
            tv.enktel.app.data.net.NetworkClass.kind.collect { now ->
                val regained = now != previous &&
                    now != tv.enktel.app.data.net.NetworkClass.Kind.UNKNOWN
                previous = now
                // Not live-only. A film loses its socket to a Wi-Fi handover
                // exactly as a channel does, and had nothing watching for the
                // network coming back — it sat buffering until something else
                // happened to it. The reconnect itself now keeps a film's
                // position, so doing this for VOD is no longer the
                // back-to-the-titles cure it would once have been.
                if (!regained) return@collect
                // Hop to the player's own thread before reading its state.
                // ExoPlayer throws on cross-thread access, and the catch that
                // used to wrap this swallowed the throw — so the check always
                // bailed out and network recovery never actually ran.
                playerHandler.post {
                    // A raw channel opens its own next connection. Its old one
                    // belongs to the old network: don't wait for it to time out,
                    // and don't wait out a pause that began without a network.
                    if (steady.isActive) {
                        if (steady.isReconnecting) steady.hurry()
                        else if (silentMs() >= NEW_NETWORK_QUIET_MS) calls.hangUp(callSession)
                        return@post
                    }
                    val state = try { player.playbackState } catch (_: Throwable) { return@post }
                    if (state == Player.STATE_READY) return@post
                    patience.onNewNetwork()
                    // A fresh network is a fresh chance, so don't let a budget
                    // spent on the old one prevent using it.
                    liveReconnects = 0
                    reconnectStream()
                }
            }
        }
    }

    /**
     * Catches the other way a live feed dies: the socket stays open but the
     * panel stops sending, so ExoPlayer sits in BUFFERING indefinitely rather
     * than erroring. The app-wide read timeout is 180 s, which is three minutes
     * of frozen picture before anything happens.
     */
    /**
     * One pending stall check, not one per buffering event.
     *
     * Held so the previous one can be cancelled. Every STATE_BUFFERING posts a
     * check, and on live that was rare enough not to matter; VOD buffers every
     * time the viewer seeks, so scrubbing through a film used to leave a
     * callback per scrub sitting on the handler for the next forty seconds.
     * None of them could fire wrongly — each re-reads the clock — but a queue
     * of them is still a queue, and a Runnable that outlives a release() is
     * the shape of a leak.
     */
    private val stallCheck = Runnable {
        val since = bufferingSinceMs
        if (since != 0L &&
            System.currentTimeMillis() - since >= LiveRecovery.stallThresholdMs(isLiveStream) &&
            player.playbackState == Player.STATE_BUFFERING
        ) {
            bufferingSinceMs = 0L
            reconnectStream()
        }
    }

    /**
     * Keeps a live cushion alive on a stream that arrives at 1×.
     *
     * Runs on the player's own handler, not on the screen's one-second stats
     * ticker: [LivePlayerScreen] stops pushing the moment the player goes into
     * picture-in-picture, the dock or background audio, and those are exactly
     * the long unattended sessions where a cushion that only ratchets down
     * matters most. See [LiveBufferPacer] for why playing fractionally slow is
     * the only lever a progressive live stream leaves.
     */
    private val pacerTick: Runnable = Runnable { pace() }

    /** What the pacer last asked for; not read back from the player, which
     *  reports the speed the renderers settled on rather than the request. */
    private var pacedSpeed: Float = LiveBufferPacer.NORMAL_SPEED

    private fun pace() {
        if (!live) return
        playerHandler.removeCallbacks(pacerTick)
        playerHandler.postDelayed(pacerTick, LiveBufferPacer.TICK_MS)
        val window = activeWindow ?: return
        // A paused or stalled player is not spending buffer, and a speed set
        // while it is not running tells us nothing about whether the cushion
        // recovered. Decide only on evidence.
        if (!player.isPlaying) return
        val want = LiveBufferPacer.speedFor(
            bufferedMs = player.totalBufferedDuration.coerceAtLeast(0),
            currentSpeed = pacedSpeed,
            window = window,
        )
        if (want != pacedSpeed) {
            pacedSpeed = want
            player.setPlaybackSpeed(want)
        }
    }

    /**
     * Back to 1×, and stop pacing.
     *
     * Called before every new stream and on release. A speed left at 0.97
     * would otherwise be inherited by the next channel — which may well be an
     * HLS one that Media3 is about to start pacing itself — and by anything
     * that reads the player afterwards.
     */
    private fun resetPacing() {
        playerHandler.removeCallbacks(pacerTick)
        restoreNormalSpeed()
    }

    private fun restoreNormalSpeed() {
        if (pacedSpeed == LiveBufferPacer.NORMAL_SPEED) return
        pacedSpeed = LiveBufferPacer.NORMAL_SPEED
        runCatching { player.setPlaybackSpeed(LiveBufferPacer.NORMAL_SPEED) }
    }

    // ---- the watchdog --------------------------------------------------------

    /**
     * Once a second: read the counters, ask [watchdog], act on the answer and
     * refresh [diagnostics].
     *
     * Declared above `init` because `init` posts it, and a property declared
     * below `init` is still null while `init` runs — see [diagScope].
     */
    private val watchdogTick: Runnable = Runnable { runWatchdog() }

    private fun runWatchdog() {
        playerHandler.removeCallbacks(watchdogTick)
        playerHandler.postDelayed(watchdogTick, WATCHDOG_TICK_MS)
        try {
            patience.onTick(android.os.SystemClock.elapsedRealtime(), moving = player.isPlaying, wanted = player.playWhenReady)
            hangUpIfDead()
            if (flags.watchdog && pendingRecovery == null && vlcFallbackUrl.value == null) {
                val decision = watchdog.onSample(sample())
                act(decision)
            }
            publishDiagnostics()
            watchdogState.value = watchdog.snapshot
        } catch (_: Throwable) {
            // A sample taken mid-release. The next tick, if there is one, will
            // see a consistent player.
        }
    }

    private fun sample(): PlaybackWatchdog.Sample {
        val v = player.videoDecoderCounters?.also { it.ensureUpdated() }
        val a = player.audioDecoderCounters?.also { it.ensureUpdated() }
        val tracks = player.currentTracks
        return PlaybackWatchdog.Sample(
            nowMs = System.currentTimeMillis(),
            state = when (player.playbackState) {
                Player.STATE_BUFFERING -> PlaybackWatchdog.State.BUFFERING
                Player.STATE_READY -> PlaybackWatchdog.State.READY
                Player.STATE_ENDED -> PlaybackWatchdog.State.ENDED
                else -> PlaybackWatchdog.State.IDLE
            },
            playWhenReady = player.playWhenReady,
            isPlaying = player.isPlaying,
            live = isLiveStream,
            hasVideo = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO),
            hasAudio = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO),
            audioMuted = player.volume <= 0f,
            videoRendered = v?.renderedOutputBufferCount?.toLong() ?: 0L,
            audioRendered = a?.renderedOutputBufferCount?.toLong() ?: 0L,
            droppedTotal = v?.droppedBufferCount?.toLong() ?: 0L,
            positionMs = player.currentPosition,
            // Tunneled frames are counted (onProcessedTunneledBuffer), and the
            // watchdog ignores a counter that never moved, so video is always
            // read. Offloaded audio is fed to the DSP in multi-second bursts
            // and its counter legitimately sits still, so it is not.
            videoReliable = true,
            audioReliable = !flags.offloadFor(isLiveStream),
            bufferedMs = player.totalBufferedDuration.coerceAtLeast(0),
            silentMs = silentMs(),
            reconnecting = steady.isReconnecting,
        )
    }

    /** How long the stream's connection has delivered nothing. */
    private fun silentMs(): Long = lastTransferAtMs.let { at ->
        if (at == 0L) 0L else (android.os.SystemClock.elapsedRealtime() - at).coerceAtLeast(0)
    }

    /**
     * Hang up on a raw channel whose connection is open and dead, while there
     * is still picture left, so that the next one can be there in time.
     *
     * Quiet by itself means nothing: a panel that hands over a segment at a
     * time is quiet for most of each one. So it has to be quieter than this
     * channel has been before, with the picture about to run out.
     */
    private fun hangUpIfDead() {
        if (!steady.isActive || steady.isReconnecting || !player.playWhenReady) return
        if (player.totalBufferedDuration > DEAD_LINE_BUFFER_MS) return
        val limit = (longestQuietMs * 3 / 2).coerceIn(DEAD_LINE_MIN_MS, DEAD_LINE_MAX_MS)
        if (silentMs() < limit) return
        android.util.Log.i("PlayerEngine", "nothing for ${silentMs()} ms, hanging up")
        restarts.onEnded(LiveRestarts.Cause.WENT_QUIET)
        lastTransferAtMs = android.os.SystemClock.elapsedRealtime()
        calls.hangUp(callSession)
    }

    private fun act(decision: PlaybackWatchdog.Decision) {
        when (decision) {
            PlaybackWatchdog.Decision.None, is PlaybackWatchdog.Decision.Degraded -> Unit
            is PlaybackWatchdog.Decision.Fail -> if (keepsGoing()) rejoin(null) else failStream(
                decision.reason,
                decision.httpCode,
                PlaybackWatchdog.messageFor(decision.reason, decision.httpCode),
            )
            is PlaybackWatchdog.Decision.Recover -> recover(decision)
        }
    }

    private fun recover(r: PlaybackWatchdog.Decision.Recover) {
        android.util.Log.i("PlayerEngine", "watchdog: ${r.tier} on ${r.signal} (attempt ${r.attempt}, rescue ${r.rescue})")
        if (r.tier != PlaybackWatchdog.Tier.RESYNC) restarts.onEnded(LiveRestarts.Cause.WATCHDOG)
        when (r.tier) {
            PlaybackWatchdog.Tier.RESYNC, PlaybackWatchdog.Tier.TIER_1 -> if (
                r.signal == PlaybackWatchdog.Signal.BUFFERING_TIMEOUT && steady.isActive
            ) {
                // A raw channel that has run dry on an open connection. Going to
                // the live edge would start it over with seconds already shown.
                // Hung up on, it opens the next connection and goes on from here.
                calls.hangUp(callSession)
                watchdog.onRecoveryApplied(System.currentTimeMillis())
            } else {
                // Soft kick: the live edge on a channel, a small re-seek on a
                // film. Clears segment drift and a pinned PTS without touching
                // the connection.
                if (isLiveStream) {
                    player.seekToDefaultPosition()
                } else {
                    player.seekTo((player.currentPosition - LiveRecovery.RESUME_REWIND_MS).coerceAtLeast(0L))
                }
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
                watchdog.onRecoveryApplied(System.currentTimeMillis())
            }
            PlaybackWatchdog.Tier.TIER_2 -> scheduleRestart(r.delayMs)
            PlaybackWatchdog.Tier.TIER_3 -> {
                when (r.rescue) {
                    PlaybackWatchdog.Rescue.SKIP_VIDEO_DECODER -> DecoderBlacklist.add(videoDecoderName)
                    // Leaves the platform decoder out, so with HW+ the FFmpeg
                    // renderer behind it takes the track. FFmpeg itself is never
                    // blacklisted: there is nothing behind it to fall back to.
                    PlaybackWatchdog.Rescue.SOFTWARE_AUDIO ->
                        if (!audioDecoderName.startsWith("ffmpeg", ignoreCase = true)) {
                            DecoderBlacklist.add(audioDecoderName)
                        }
                    // Not for a channel that has been playing from this one.
                    // What has gone is the panel or the way to it, and the
                    // other source is on the same panel. Changing over would
                    // only take an HLS channel's other qualities away for good.
                    PlaybackWatchdog.Rescue.ALTERNATE_SOURCE -> if (!keepsGoing()) {
                        // Another URL shape for the same channel, or the same
                        // URL read as HLS / as raw TS. A fresh session: the
                        // tags change, so the old sockets are cancelled first.
                        val next = if (candidateQueue.isNotEmpty()) {
                            candidateQueue.removeAt(0)
                        } else {
                            currentCandidate?.let { Routing.reinterpret(it) }
                        }
                        if (next != null) {
                            triedFallback.value = true
                            countPlaylistRestart()
                            recoveryAttempt++
                            playInternal(next, candidateLive || isLiveStream, resumeStartMs(), candidateSubUrl, isRecovery = true)
                            watchdog.onRecoveryApplied(System.currentTimeMillis())
                            return
                        }
                    }
                    null -> Unit
                }
                scheduleRestart(0)
            }
        }
    }

    /**
     * Tier 2: stop, cancel this stream's calls, clear, rebuild the source and
     * prepare — after [delayMs] of backoff. [playInternal] does the last four
     * in the order [ZapSequencer] holds.
     */
    private fun scheduleRestart(delayMs: Long) {
        val candidate = currentCandidate ?: return
        val live = isLiveStream
        val at = resumeStartMs()
        reconnecting.value = true
        cancelPendingRecovery()
        val restart = Runnable {
            pendingRecovery = null
            try {
                countPlaylistRestart()
                recoveryAttempt++
                playInternal(candidate, live, at, candidateSubUrl, isRecovery = true)
                watchdog.onRecoveryApplied(System.currentTimeMillis())
            } catch (_: Throwable) { /* torn down while waiting */ }
        }
        pendingRecovery = restart
        if (delayMs <= 0) playerHandler.post(restart) else playerHandler.postDelayed(restart, delayMs)
    }

    private fun cancelPendingRecovery() {
        pendingRecovery?.let { playerHandler.removeCallbacks(it) }
        pendingRecovery = null
    }

    /**
     * Stop for good: cancel the stream's calls, drop the fallback chain, and
     * say why. Used for the terminal errors and for a watchdog that has run
     * out of attempts.
     */
    private fun failStream(reason: PlaybackWatchdog.FailReason, httpCode: Int, message: String) {
        cancelPendingReconnect()
        cancelPendingRecovery()
        candidateQueue.clear()
        runCatching { calls.cancel(callSession) }
        runCatching { player.stop() }
        reconnecting.value = false
        error.value = message
        playbackError.value = PlaybackError(reason, httpCode, message)
        watchdogState.value = watchdog.snapshot
    }

    /** True when [err] ended playback for good. See [PlaybackWatchdog.terminalFor]. */
    private fun failFastIfTerminal(err: PlaybackException): Boolean {
        val blocked = LiveRecovery.blockedIn(err)
        if (blocked != null) {
            watchdog.onTerminalError(PlaybackWatchdog.FailReason.GEO_BLOCKED, blocked.httpCode)
            failStream(
                PlaybackWatchdog.FailReason.GEO_BLOCKED,
                blocked.httpCode,
                blocked.message ?: PlaybackWatchdog.messageFor(PlaybackWatchdog.FailReason.GEO_BLOCKED, blocked.httpCode),
            )
            return true
        }
        if (LiveRecovery.certificateFailureIn(err)) {
            watchdog.onTerminalError(PlaybackWatchdog.FailReason.TLS)
            failStream(PlaybackWatchdog.FailReason.TLS, 0, PlaybackWatchdog.messageFor(PlaybackWatchdog.FailReason.TLS))
            return true
        }
        val code = LiveRecovery.httpCodeIn(err)
        // Refused at the door, seconds after this app let go of another
        // channel: the panel has not noticed yet. See LineLimits.
        if (isLiveStream && !hasPlayedThisStream && code in LiveRecovery.TERMINAL_LOAD_CODES &&
            doorTries < DOOR_WAITS_MS.size &&
            tv.enktel.app.data.net.LineLimits.mayStillBeCounted(android.os.SystemClock.elapsedRealtime())
        ) {
            scheduleRestart(DOOR_WAITS_MS[doorTries++])
            return true
        }
        val reason = PlaybackWatchdog.terminalFor(code, hasPlayed = hasPlayedThisStream) ?: return false
        // A 404 before anything played still deserves the other URL shapes —
        // panels that 404 the .m3u8 and serve the .ts are exactly what the
        // candidate chain exists for. Terminal only once that chain is empty.
        if (reason == PlaybackWatchdog.FailReason.NOT_FOUND && candidateQueue.isNotEmpty()) return false
        watchdog.onTerminalError(reason, code)
        failStream(reason, code, PlaybackWatchdog.messageFor(reason, code))
        return true
    }

    private fun publishDiagnostics() {
        val st = stats.value
        val nowMs = android.os.SystemClock.elapsedRealtime()
        if (isLiveStream) {
            lastNetBytes = -1L
            downloadBps = 0L
        } else {
            val bytes = VodCache.networkBytesRead()
            val elapsed = nowMs - lastNetSampleMs
            if (lastNetBytes >= 0 && bytes >= lastNetBytes && elapsed > 0) {
                val instant = (bytes - lastNetBytes) * 8_000 / elapsed
                // Smoothed: a parallel-range load arrives in bursts, and the
                // raw per-second figure jumps between nothing and line rate.
                downloadBps = if (downloadBps <= 0L) instant else (downloadBps * 6 + instant * 4) / 10
            }
            lastNetBytes = bytes
            lastNetSampleMs = nowMs
        }
        val window = activeWindow
        // What ParallelRangeDataSource saw for this film, if it is this film.
        val fetchInfo = ParallelRangeDataSource.lastFetch.takeIf {
            !isLiveStream && it.uri.isNotEmpty() &&
                it.uri == player.currentMediaItem?.localConfiguration?.uri?.toString()
        }
        diagnostics.value = PlaybackDiagnostics(
            videoDecoder = videoDecoderName,
            audioDecoder = audioDecoderName,
            softwareAudio = audioDecoderName.startsWith("ffmpeg", ignoreCase = true),
            videoMime = videoMime,
            audioMime = audioMime,
            container = activeContainer.value,
            width = st.width,
            height = st.height,
            hdr = videoHdr,
            frameRate = st.frameRate,
            bitrateEstimate = bandwidthMeter.bitrateEstimate,
            droppedTotal = dropped,
            droppedInWindow = watchdog.snapshot.dropsInWindow,
            bufferedMs = player.totalBufferedDuration.coerceAtLeast(0),
            cacheBytesRead = if (isLiveStream) 0L else VodCache.bytesRead(),
            cacheMissBytes = if (isLiveStream) 0L else VodCache.networkBytesRead(),
            cacheSizeBytes = if (isLiveStream) 0L else VodCache.sizeBytes(),
            net = PlaybackNetTelemetry.latest.value,
            watchdog = watchdog.snapshot,
            blacklistedDecoders = DecoderBlacklist.snapshot(),
            flags = flags,
            cancelledOnLastZap = cancelledOnLastZap,
            videoBitrate = videoBitrate,
            audioChannels = audioChannels,
            audioSampleRate = audioSampleRate,
            bufferMinMs = window?.minMs ?: 0,
            bufferMaxMs = window?.maxMs ?: 0,
            downloadBps = downloadBps,
            fileBitrate = fetchInfo?.let { StatsFormat.fileBitrate(it.totalBytes, player.duration) } ?: 0L,
            fetch = fetchInfo?.let { StatsFormat.fetch(it.connections, it.parallel, it.redirectReused) }.orEmpty(),
            stalls = stallLog.snapshot(nowMs),
            restarts = restarts.snapshot(nowMs),
            qualities = player.currentTracks.groups
                .filter { it.type == C.TRACK_TYPE_VIDEO }
                .sumOf { g -> (0 until g.length).count { g.isTrackSupported(it) } },
            qualityAuto = isQualityAuto,
            live = isLiveStream,
        )
    }

    private fun scheduleStallCheck() {
        // VOD used to be excluded here, which is why a film whose panel
        // stopped sending froze until OkHttp's 180-second read timeout: the
        // socket stays open, ExoPlayer stays in BUFFERING, and nothing else
        // in this class was watching. See LiveRecovery.stallThresholdMs.
        playerHandler.removeCallbacks(stallCheck)
        playerHandler.postDelayed(stallCheck, LiveRecovery.stallThresholdMs(isLiveStream) + 500)
    }
    /** MIME type to pin on the next MediaItem, bypassing ExoPlayer's own
     *  container auto-detection. Empty = let ExoPlayer figure it out. Set
     *  via [play]'s `forceMimeType` (used by the "Force MP4 fallback (VOD)"
     *  setting). Cleared automatically at the top of every new [play] call. */
    private var forcedMimeType: String = ""
    /** The screen-level "Force MP4 fallback" pin, kept apart from the per-candidate
     *  pin so an unpinned retry really is unpinned (it used to inherit the
     *  previous candidate's pin, which made the sniff retry a no-op). */
    private var screenForcedMimeType: String = ""

    val player: ExoPlayer

    /**
     * The window this engine was actually built with.
     *
     * Read by Diagnostics. The settings screen can only show what was
     * *requested*; a profile is adjusted for live-versus-VOD, device class and
     * available memory before it reaches the player, and "the buffer setting
     * says 90 s but live is capped at 12" is exactly the kind of thing a
     * support conversation needs to be able to see rather than infer.
     */
    var activeWindow: BufferProfiles.Window? = null
        private set

    /** True when this engine was built for live playback. */
    val isLiveEngine: Boolean get() = live

    init {
        // Buffer profiles trade zap speed vs. resilience. "auto" scales the window
        // by device class (TV keeps a bigger cushion; phones keep it lean).
        val isTv = (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK) ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        // A 1 GB Fire TV Stick Lite shares that gigabyte with the system while
        // decoding 1080p. Holding a three-minute 4K window there is an OOM
        // rather than a stall, so the ceiling is halved whatever the user
        // picked.
        val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
        val lowRam = activityManager?.isLowRamDevice == true ||
            Runtime.getRuntime().maxMemory() < 128L * 1024 * 1024
        // The heap this app may use, in MB. maxMemory is the truer figure where
        // the manifest asks for a large heap; take whichever is larger.
        val memoryClassMb = maxOf(
            activityManager?.memoryClass ?: 0,
            (Runtime.getRuntime().maxMemory() / (1024 * 1024)).toInt(),
        )
        // One engine plays one kind of stream, and `live` is already known here,
        // so only the matching window is needed: a "custom" profile supplies it
        // through vodBuffer/liveBuffer, anything else comes from BufferProfiles.
        val custom = if (live) liveBuffer else vodBuffer
        val bw = if (custom != null) {
            // Custom numbers come from settings-screen text fields, so they get
            // the same clamping a profile does. withMinOverride only normalises
            // when it is given a positive override, hence passing the window's
            // own minimum when the user has not set a separate floor —
            // DefaultLoadControl asserts rather than clamps, and an illegal
            // combination is a crash on the first frame.
            BufferProfiles.withMinOverride(
                BufferProfiles.Window(custom.minMs, custom.maxMs, custom.playbackMs, custom.rebufferMs),
                if (minBufferOverrideMs > 0) minBufferOverrideMs else custom.minMs,
            )
        } else {
            BufferProfiles.withMinOverride(
                BufferProfiles.window(bufferProfile, live = live, isTv = isTv, lowRam = lowRam),
                minBufferOverrideMs,
            )
        }
        activeWindow = bw
        // Every live-versus-VOD pipeline choice, from one table. See
        // PlaybackPipeline, and PlaybackPipelineTest for the table itself.
        val plan = PlaybackPipeline.plan(
            live = live,
            lowRam = lowRam,
            maxConnections = tv.enktel.app.data.net.LineLimits.maxConnections,
            parallelCeiling = ParallelRangeDataSource.DEFAULT_CONNECTIONS,
            nonIdrOnLive = flags.nonIdrOnLive,
        )
        // An explicit allocator rather than DefaultLoadControl's own: the
        // default chunk is 64 KB, and on a high-bitrate 4K stream that is a lot
        // of small allocations per second of video, which shows up as
        // micro-stutter. Bigger chunks, fewer of them.
        val allocator = androidx.media3.exoplayer.upstream.DefaultAllocator(
            true,
            if (allocatorSizeBytes > 0) allocatorSizeBytes else BufferProfiles.allocationChunkBytes(lowRam),
        )
        val loadControl = DefaultLoadControl.Builder()
            .setAllocator(allocator)
            .setBufferDurationsMs(BufferProfiles.loadAgainBelowMs(bw, live), bw.maxMs, bw.playMs, bw.rebufMs)
            // Keep 60 s behind the playhead so instant-rewinds inside DVR-style
            // catch-up don't force a re-fetch, and short backward skips stay
            // smooth. Not on live: a back buffer there is 60 s of memory held
            // for a rewind the stream usually cannot serve anyway, on the
            // devices least able to spare it.
            .setBackBuffer(plan.backBufferMs, true)
            // Time-priority means the player refuses to eat into the buffered window
            // just because we downloaded "enough bytes" — better on high-bitrate 4K
            // where a small byte count still represents seconds of runway.
            // Except on a low-RAM device, where the byte ceiling below has to
            // bind or a 4K film runs the heap out, and on live, which is kept
            // full. See BufferProfiles.prioritizeTime.
            .setPrioritizeTimeOverSizeThresholds(BufferProfiles.prioritizeTime(lowRam, live))
            // A byte ceiling from the heap the app is actually given, on a
            // low-RAM device only; Media3's own target everywhere else. See
            // BufferProfiles.targetBufferBytes.
            .setTargetBufferBytes(BufferProfiles.targetBufferBytes(memoryClassMb, live, lowRam))
            .build()

        // Same UA as the OkHttp client uses everywhere else — see
        // tv.enktel.app.DEFAULT_UA for the rationale (Cloudflare / WAF /
        // Xtream panel bot rules answer OkHttp's default UA with HTTP 407).
        //
        // Live gets tight timeouts: a dead live socket should fail in seconds,
        // and the watchdog then decides what to do, instead of the app-wide
        // 180-second read timeout deciding nothing for three minutes. VOD keeps
        // the shared client's own, which exist for slow first bytes on proxied
        // panels. `newBuilder()` keeps the shared pool and dispatcher, so
        // warmed sockets and the per-line request cap still apply.
        val playbackClient = plan.timeoutsS?.let { (connectS, readS, writeS) ->
            http.newBuilder()
                .connectTimeout(connectS, java.util.concurrent.TimeUnit.SECONDS)
                .readTimeout(readS, java.util.concurrent.TimeUnit.SECONDS)
                .writeTimeout(writeS, java.util.concurrent.TimeUnit.SECONDS)
                .build()
        } ?: http
        // Every call goes through PlaybackCalls so a channel change can cancel
        // this stream's sockets before the next one opens. See ZapSequencer.
        calls = PlaybackCalls(playbackClient)
        val httpFactory = OkHttpDataSource.Factory(calls).setUserAgent(tv.enktel.app.DEFAULT_UA)
        // Held so a per-channel override can be applied before the next play().
        // The factory reads its UA when it creates each data source, so setting
        // it here changes the next stream without rebuilding the player.
        streamHttpFactory = httpFactory
        // VOD: multi-connection range fetching behind a disk cache.
        //
        // ParallelRangeDataSource splits a large progressive file across four
        // OkHttp connections to get past per-connection bandwidth caps on
        // Xtream panels and CDNs; anything small or range-less degrades to a
        // single connection on its own. VodCache keeps what has been fetched
        // so backward seeks and re-buffers do not re-download it.
        // Live: no SimpleCache, ever — a channel's segments are never read
        // twice, and writing them would only wear a stick's eMMC and add
        // I/O jitter. Optionally Android's own HttpEngine instead of
        // OkHttp; see LiveHttpStack for what that gives up.
        val liveUpstream = LiveHttpStack.factory(
            context = context,
            okHttp = httpFactory,
            useHttpEngine = flags.httpEngineForLive,
            maxConnections = tv.enktel.app.data.net.LineLimits.maxConnections,
            userAgent = { streamUserAgent },
        )
        val upstream: androidx.media3.datasource.DataSource.Factory = if (!plan.diskCache) {
            liveUpstream
        } else {
            val filmUpstream = VodCache.wrap(
                context,
                ParallelRangeDataSource.Factory(
                    calls,
                    userAgent = { streamUserAgent },
                    // Was `if (lowRam) 2 else 4`, with no idea what the line
                    // allows. See ConnectionSlot.playbackConnections, which
                    // PlaybackPipeline now asks.
                    connections = plan.parallelConnections,
                    chunkBytes = if (lowRam) 2 * 1024 * 1024 else ParallelRangeDataSource.DEFAULT_CHUNK_BYTES,
                ),
                lowRam,
            )
            // Asked per stream, not per engine. An engine built for films can
            // be handed a channel: one opened while a film is still docked
            // plays on the running engine (see PlaybackSession.engine). The
            // cache files a channel under its address, and its address never
            // changes, so every time the player opened it again it read the
            // same first seconds back from disk.
            androidx.media3.datasource.DataSource.Factory {
                (if (isLiveStream) liveUpstream else filmUpstream).createDataSource()
            }
        }
        val dataSourceFactory = DefaultDataSource.Factory(context, upstream)
            .setTransferListener(streamTransfers)
        // A raw channel looks after its own connection. Asked per stream, like
        // the cache above, and only for media that is not a playlist.
        val steadyFactory = SteadyLiveSource.Factory(
            upstream = dataSourceFactory,
            status = steady,
            cancelled = { calls.current.session.let { session -> { calls.isCancelled(session) } } },
            events = steadyEvents,
        )
        val progressiveFactory = androidx.media3.datasource.DataSource.Factory {
            (if (isLiveStream) steadyFactory else dataSourceFactory).createDataSource()
        }

        val extMode = AudioDecoding.extensionRendererMode(decoderMode)
        val renderers = DefaultRenderersFactory(context)
            // "hwplus" (default): the SoC's own decoders answer first and the
            // bundled FFmpeg extension sits behind them, so it only picks up
            // what the device genuinely cannot decode (AC-3 / E-AC-3 / DTS /
            // TrueHD on the boxes that ship without them).
            // "hw": extensions OFF, platform only.
            // "sw": FFmpeg ahead of the platform, for a box that advertises a
            // decoder and returns silence from it.
            //
            // The default used to be PREFER, which put FFmpeg ahead of the
            // platform for *every* codec it claims — Opus and AAC included —
            // and that is what made an HEVC + Opus title stutter on a Fire TV
            // Stick. AudioDecoding has the full account.
            .setExtensionRendererMode(extMode)
            .setEnableDecoderFallback(true)
            // Float PCM output stays off — see AudioDecoding.floatOutput for
            // why it was on, why that reason was not real, and what it cost.
            // Pass-through to a receiver is unaffected either way: it is
            // decided by AudioCapabilities, not by this.
            .setEnableAudioFloatOutput(AudioDecoding.floatOutput())
            // Let the platform's AudioTrack apply playback-speed changes.
            //
            // This matters here specifically because live playback runs a speed
            // control loop: the live MediaItem below is configured to drift
            // between 0.97× and 1.03× to hold its target offset behind the
            // edge. ExoPlayer normally implements that with Sonic, which works
            // on PCM and cannot touch a bitstream being passed through
            // untouched to a receiver — so on a DTS or DTS-HD track the video
            // takes the speed adjustment and the audio does not, and the two
            // walk apart a little further with every correction. That is the
            // progressive desync people report on a Fire TV Cube with DTS,
            // and it is worse on long live sessions precisely because the
            // corrections accumulate.
            //
            // With this set, the speed change is handed to AudioTrack, which
            // applies it to the stream the receiver is decoding, so the two
            // stay locked. Media3 falls back to Sonic wherever the platform
            // cannot oblige, so nothing is lost on devices that do not support
            // it.
            //
            // Renamed in media3: setEnableAudioTrackPlaybackParams is now a
            // deprecated one-line delegate to this. Same flag, same field, no
            // behaviour change — only the build warning goes away.
            .setEnableAudioOutputPlaybackParameters(true)
            // Media3's own decoder list, minus anything this session watched
            // freeze. Tier 3 of the watchdog adds to the list; a stop and
            // prepare re-asks this selector, so no new player is needed. Audio
            // may come back empty only when FFmpeg sits behind the platform to
            // take the track — see DecoderBlacklist.
            .setMediaCodecSelector(
                BlacklistingCodecSelector(audioMayEmpty = extMode != AudioDecoding.EXTENSIONS_OFF),
            )

        // Tunneled HW decoding on Android TV — feeds compressed samples straight to the SoC's
        // hardware decoder for lower latency + fewer dropped frames on 4K panels.
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setTunnelingEnabled(isTv && tunneling)
            // Keep a 5.1 selection through an HDMI capability blip. Media3's
            // default, written down; see PlaybackFeatureFlags.reselectOnSinkChange.
            .setAllowInvalidateSelectionsOnRendererCapabilitiesChange(flags.reselectOnSinkChange)
            // Audio offload to the DSP, only when asked for and never on live.
            // See PlaybackFeatureFlags.audioOffload.
            .setAudioOffloadPreferences(
                androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.Builder()
                    .setAudioOffloadMode(
                        if (flags.offloadFor(live)) {
                            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_ENABLED
                        } else {
                            androidx.media3.common.TrackSelectionParameters.AudioOffloadPreferences.AUDIO_OFFLOAD_MODE_DISABLED
                        },
                    )
                    .build(),
            )
            .setPreferredAudioMimeTypes(
                androidx.media3.common.MimeTypes.AUDIO_E_AC3_JOC,
                androidx.media3.common.MimeTypes.AUDIO_E_AC3,
                androidx.media3.common.MimeTypes.AUDIO_AC3,
                androidx.media3.common.MimeTypes.AUDIO_TRUEHD,
                androidx.media3.common.MimeTypes.AUDIO_DTS_HD,
                androidx.media3.common.MimeTypes.AUDIO_DTS,
                androidx.media3.common.MimeTypes.AUDIO_OPUS,
                androidx.media3.common.MimeTypes.AUDIO_AAC,
            )
            // Prefer modern codecs when the source publishes several for the
            // same content — but only the ones this box decodes in hardware.
            // VideoCodecPreference owns the reasoning and the table; the short
            // version is that this preference outranks `usesHardwareAcceleration`
            // in DefaultTrackSelector's chain, so listing a codec the device can
            // only decode in software is an instruction to prefer the software
            // path over an available hardware one.
            //
            // Not a bitrate control, despite what the comment here used to say:
            // bitrate stays with the adaptive track selection.
            .setPreferredVideoMimeTypes(
                *VideoCodecPreference
                    .order(tv.enktel.app.data.net.DeviceProbe.hardwareVideoMimes())
                    .toTypedArray()
            )
            // Closed captions.
            //
            // Two settings, and the second one is the whole feature. The
            // language list is the obvious half. `selectUndeterminedTextLanguage`
            // is the half that was missing: captions carried inside the video as
            // CEA-608 have nowhere to record a language, so every one of them
            // arrives untagged, and a selector asked to prefer "en" rejects all
            // of them. The track was being found and then declined.
            //
            // Deliberately not touched when captions are off. This engine plays
            // VOD too, and VOD has real subtitle tracks, external subtitle files
            // and a picker of its own — none of which should change because a
            // live-TV setting exists.
            .apply {
                if (ClosedCaptions.enabled(captionMode)) {
                    val langs = ClosedCaptions.preferredLanguages(
                        captionMode,
                        java.util.Locale.getDefault().language,
                    )
                    setPreferredTextLanguages(*langs.toTypedArray())
                    setSelectUndeterminedTextLanguage(ClosedCaptions.allowUndetermined(captionMode))
                    setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                }
                // Preferred audio language, when the viewer has set one.
                // A playlist that defaults to English and buries the Spanish
                // track lower in the manifest used to need a manual track
                // picker every time; now the hint rides through to Media3's
                // DefaultTrackSelector, which selects a matching track if one
                // exists and falls back to the stream default otherwise.
                if (preferredAudioLang.isNotBlank()) {
                    setPreferredAudioLanguage(preferredAudioLang)
                }
                // Preferred subtitle language — only applied when CC is off
                // and a user has explicitly asked, to keep the "VOD subtitle
                // picker still works" promise above. When CC is on, its own
                // language list has already won.
                if (preferredSubLang.isNotBlank() && !ClosedCaptions.enabled(captionMode)) {
                    setPreferredTextLanguage(preferredSubLang)
                }
            }
            .build()

        // Extractor factory. DefaultExtractorsFactory's sniff order is
        //   MP4 → FMP4 → Matroska/WebM → FLV → MPEG-TS → OGG → AAC → …
        // so an MP4-labelled URL that actually serves MKV on the wire is
        // picked up on the third attempt. `initialCandidate` pins the MIME
        // type for known container extensions so that sniffing is skipped
        // entirely for .mkv/.webm.
        val tsCaptionFormats = if (live && ClosedCaptions.enabled(captionMode)) {
            ClosedCaptions.TS_CAPTION_MIME_TYPES.map { mime ->
                androidx.media3.common.Format.Builder().setSampleMimeType(mime).build()
            }
        } else {
            emptyList()
        }
        val extractors = androidx.media3.extractor.DefaultExtractorsFactory()
            // Approximate seeking in audio-only streams, and *only* those.
            //
            // These two used to be documented here as what made seeking work in
            // Xtream's raw .ts and index-less MP4 VOD. They do nothing of the
            // kind. `DefaultExtractorsFactory` passes the constant-bitrate flags
            // to exactly three extractors — ADTS, AMR and MP3 — and to no
            // others. Not MPEG-TS, not MP4, and (as the Matroska note below
            // already worked out for its own case) not Matroska either. The
            // claim was checkable against the factory the whole time.
            //
            // They are kept because they are right for the one thing they
            // actually reach: the radio directory serves MP3 and AAC over
            // Icecast/Shoutcast, those responses routinely arrive with no length
            // and no index, and estimating a position from the bitrate is the
            // only way to scrub them at all. "Always" is what extends that to
            // the ones whose container says it cannot seek, which is most of
            // them.
            //
            // What this leaves genuinely unsolved, stated plainly so nobody
            // reads the setting as cover for it: seeking in a raw .ts is
            // TsExtractor's own business, and it is not bitrate estimation. It
            // reads PCR timestamps from both ends of the stream and binary
            // searches — accurate, and better than anything a CBR estimate would
            // give — but only when `input.getLength()` is known, i.e. when the
            // panel answers with a Content-Length and honours range requests.
            // Without that it emits SeekMap.Unseekable and every seek does
            // restart the film from zero, exactly as the old comment described.
            // Nothing here rescues that; the fix lives at the HTTP layer.
            .setConstantBitrateSeekingEnabled(true)
            .setConstantBitrateSeekingAlwaysEnabled(true)
            // Matroska deliberately runs with *no* extra flags.
            //
            // This previously set FLAG_DISABLE_SEEK_FOR_CUES, on the belief that
            // it made the extractor fall through to sample-index seeking when an
            // MKV had no Cues element. It does the exact opposite. In
            // MatroskaExtractor the flag clears `seekForCuesEnabled`, and the
            // branch that reads it goes straight to `SeekMap.Unseekable` when it
            // is false:
            //
            //   seekForCuesEnabled = (flags & FLAG_DISABLE_SEEK_FOR_CUES) == 0
            //   if (!seekForCuesEnabled || cuesContentPosition == UNSET)
            //       output.seekMap(new SeekMap.Unseekable(durationUs))
            //
            // Almost every MKV writes its Cues at the end of the file, after the
            // first cluster, so the flag made essentially all Matroska VOD
            // unseekable — the player answered every seek by restarting from
            // zero. Nor did the constant-bitrate fallback below rescue it:
            // DefaultExtractorsFactory only passes the CBR flags to the MP3,
            // ADTS and AMR extractors, never to Matroska.
            //
            // Cleared, the extractor seeks to read the Cues element and emits a
            // real seek map, which is what turns a scrub into an HTTP range
            // request for the right byte offset.
            // Non-IDR keyframes: right for live, wrong for a film.
            //
            // The flag tells the MPEG-TS extractor to treat a non-IDR frame as a
            // point it may start decoding from. On live that is what you want —
            // a stream joined mid-GOP has no IDR to wait for, and waiting for
            // one is a second or two of black on every channel change.
            //
            // On VOD it is the wrong trade and it is visible. Starting mid-GOP
            // means decoding P-frames whose reference frames were never read, so
            // the picture opens as macroblocked mush and stays that way until
            // the next real keyframe arrives — which is exactly the "starts
            // playing and the video is choppy" report. A film has an IDR at the
            // start and nothing to gain from skipping it; the file is not going
            // anywhere while the extractor finds it.
            //
            // FLAG_DETECT_ACCESS_UNITS is on neither. It used to be on both,
            // and it cut every frame of a normal stream into pieces; see
            // WholeFrameExtractors, which wraps this factory below.
            // The flags themselves come from PlaybackPipeline, which applies the
            // same ones to HLS segments — HLS used to get none of them. There
            // is deliberately no FLAG_OVERRIDE_CAPTION_DESCRIPTORS; see the
            // caption formats below for why.
            .setTsExtractorFlags(plan.tsPayloadFlags)
            // Wider PCR search for films and recordings only. See
            // PlaybackPipeline.VOD_TS_TIMESTAMP_SEARCH_BYTES.
            .setTsExtractorTimestampSearchBytes(plan.tsTimestampSearchBytes)
            // Caption formats to fall back on when the PMT does not describe any.
            //
            // Media3 works out which caption tracks to expose by parsing the
            // caption service descriptor (ATSC A/65, tag 0x86) out of the PMT.
            // When that descriptor is present it is the better source — it names
            // one format per service *and carries a three-letter language code
            // for each*, which is how a Croatian caption track arrives correctly
            // tagged `hrv` rather than untagged.
            //
            // When it is absent, `DefaultTsPayloadReaderFactory` returns whatever
            // list it was constructed with, and that list is empty unless someone
            // supplies one. Not "one default CEA-608 track" — none at all. An
            // IPTV panel rebuilds the PMT with only what it needs to play, so the
            // descriptor is routinely gone, and a channel captioned end to end in
            // the video's SEI data therefore presents as having no subtitles
            // whatsoever. That is the actual bug behind "live channels don't
            // support subtitles".
            //
            // So: supply both standards as the fallback, and deliberately do NOT
            // set FLAG_OVERRIDE_CAPTION_DESCRIPTORS. The flag would ignore the
            // descriptor even when it is there, throwing away the per-service
            // language tags for no gain. This way a described stream keeps its
            // languages and an undescribed one still gets its captions read.
            //
            // Live only: a VOD container's descriptors are usually intact, and
            // adding fallback formats there would put empty caption entries in a
            // subtitle picker that already has real tracks in it.
            .setTsSubtitleFormats(tsCaptionFormats)
        // HLS gets its own factory, with the TS flags above. DefaultMediaSourceFactory
        // only hands `extractors` to progressive media, so every .m3u8 channel
        // used to play its segments with payload flags zero. See
        // HlsAwareMediaSourceFactory. DRM and the load-error policy below are
        // set on the wrapper, which applies them to both factories.
        val mediaSourceFactory = HlsAwareMediaSourceFactory(
            fallback = DefaultMediaSourceFactory(
                progressiveFactory,
                WholeFrameExtractors(extractors, plan.tsPayloadFlags, tsCaptionFormats, plan.tsTimestampSearchBytes),
            ),
            dataSourceFactory = dataSourceFactory,
            hlsPayloadFlags = plan.hlsPayloadFlags,
            chunkless = plan.hlsChunklessPreparation,
        ).apply {
            // Encrypted streams.
            //
            // Everything a licence *server* handles is declared on the
            // MediaItem and needs nothing here — Media3's own provider reads
            // the DrmConfiguration and does the rest. This exists for the other
            // shape a playlist uses: ClearKey with the keys written into the
            // list itself, which has no server to ask and so cannot be
            // expressed as a licence URI at all.
            val fallback = androidx.media3.exoplayer.drm.DefaultDrmSessionManagerProvider()
            setDrmSessionManagerProvider { item ->
                val drm = pendingDrm
                if (drm != null && drm.isInlineClearKey) {
                    androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
                        .setUuidAndExoMediaDrmProvider(
                            C.CLEARKEY_UUID,
                            androidx.media3.exoplayer.drm.FrameworkMediaDrm.DEFAULT_PROVIDER,
                        )
                        .build(
                            androidx.media3.exoplayer.drm.LocalMediaDrmCallback(
                                drm.clearKeyJson.toByteArray(Charsets.UTF_8),
                            ),
                        )
                } else {
                    fallback.get(item)
                }
            }
            // Absorb a dropped segment inside the media source instead of
            // letting it become a player error.
            //
            // The default schedule — three attempts backing off to five
            // seconds — was written for VOD, where waiting costs nothing but
            // time. On live it costs the entire cushion behind the edge, so
            // the retry lands after the player has already fallen out of the
            // window and the recovery becomes a visible reconnect. See
            // LiveRecovery for the whole chain.
            // Both, and deliberately opposite: live retries fast because a
            // segment it waits for rolls off the window, VOD retries slowly
            // and more often because the bytes are not going anywhere and the
            // default three-strikes schedule ended films on one bad response.
            setLoadErrorHandlingPolicy(
                if (live) LiveRecovery.LiveLoadErrorPolicy() else LiveRecovery.VodLoadErrorPolicy(),
            )
        }

        // "Change the frame rate even if the switch is not seamless."
        //
        // Media3's own C class names only OFF and ONLY_IF_SEAMLESS; there is no
        // C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ALWAYS. The setter takes any of the
        // platform's Surface.CHANGE_FRAME_RATE_* values, and "always" is one of
        // those rather than one of Media3's.
        //
        // Guarded on API 31, not 30. The comment here used to say the
        // constant arrived with Surface.setFrameRate in API 30; it did not —
        // setFrameRate came in 30, CHANGE_FRAME_RATE_ALWAYS and the overload
        // that takes it came in 31. An `int` constant is inlined by the
        // compiler, so the off-by-one never threw, which is exactly why it
        // survived: on API 30 the app asked for a strategy the platform had
        // no way to honour and quietly got the default. Below 31 the seamless
        // default stands and RefreshRateMatcher's preferredDisplayModeId path
        // does the work.
        val frameRateStrategy = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            android.view.Surface.CHANGE_FRAME_RATE_ALWAYS
        } else {
            C.VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS
        }

        player = ExoPlayer.Builder(context, renderers)
            .setMediaSourceFactory(mediaSourceFactory)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(bandwidthMeter)
            .setSeekBackIncrementMs(10_000)
            .setSeekForwardIncrementMs(30_000)
            .setUsePlatformDiagnostics(false) // trims one Google Play Services dep on Fire TV
            // Ask the display to match the source frame rate even when the
            // switch is not seamless.
            //
            // Media3 already calls Surface.setFrameRate() on API 30+ — this is
            // not a missing feature — but its default,
            // VIDEO_CHANGE_FRAME_RATE_STRATEGY_ONLY_IF_SEAMLESS, declines the
            // switch whenever the panel would blank to make it. Television
            // hardware almost always blanks, so on the devices where matching
            // matters most the default quietly never fires, and 24 fps film
            // keeps being pulled onto a 60 Hz panel with the 3:2 cadence that
            // makes pans judder.
            //
            // ALWAYS trades a brief black frame at the start of playback for a
            // correct cadence throughout, which is the right way round for a
            // film. It is also the modern half of what RefreshRateMatcher does
            // by hand through preferredDisplayModeId; that path still covers
            // devices below API 30. See frameRateStrategy above.
            .setVideoChangeFrameRateStrategy(frameRateStrategy)
            // Hold a partial wake lock + Wi-Fi lock while playing.
            //
            // The WAKE_LOCK permission was already declared and never used, so
            // nothing stopped the device dozing mid-programme: on a Fire TV
            // Stick the Wi-Fi radio powers down on idle and the stream simply
            // dies. WAKE_MODE_NETWORK is the setting that keeps a network-fed
            // player alive, and ExoPlayer drops both locks the moment playback
            // stops, so it costs nothing while paused.
            .setWakeMode(C.WAKE_MODE_NETWORK)
            // Play nicely with other audio instead of fighting it. Without
            // focus handling a notification or a second app leaves two streams
            // talking over each other; with it, playback ducks and resumes.
            .setAudioAttributes(
                androidx.media3.common.AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            // Pause when headphones are unplugged rather than switching to the
            // speaker at full volume.
            .setHandleAudioBecomingNoisy(true)
            // Sleep the playback loop until a renderer has work, instead of a
            // fixed tick. Off unless the flag is on: experimental in Media3,
            // and to be A/B'd on budget sticks before it is a default.
            .experimentalSetDynamicSchedulingEnabled(flags.dynamicScheduling)
            // How long release() waits for the playback thread before giving
            // up and moving on. Media3's default, written down because older
            // Fire TV codecs can wedge on teardown and this is what keeps that
            // from hanging the screen that is closing.
            .setReleaseTimeoutMs(RELEASE_TIMEOUT_MS)
            .build()

        player.addAnalyticsListener(EventLogger())
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                dropped += droppedFrames
                push()
            }

            // What finished the channel's connection, for LiveRestarts. Media3
            // opens the next one itself and reports nothing else.
            override fun onLoadCompleted(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
            ) {
                if (playsOverOneConnection()) restarts.onEnded(LiveRestarts.Cause.PANEL_CLOSED)
            }

            override fun onLoadError(
                eventTime: AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean,
            ) {
                if (playsOverOneConnection()) restarts.onEnded(LiveRestarts.causeOf(error))
            }

            override fun onVideoDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                stats.value = stats.value.copy(decoder = decoderName)
                videoDecoderName = decoderName
            }

            override fun onAudioDecoderInitialized(
                eventTime: AnalyticsListener.EventTime,
                decoderName: String,
                initializedTimestampMs: Long,
                initializationDurationMs: Long,
            ) {
                audioDecoderName = decoderName
            }

            override fun onVideoInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                // Held separately from stats.frameRate, which [push] also
                // writes: reading the published value back would make a
                // measured rate indistinguishable from a declared one, and the
                // measurement would then latch itself in as gospel.
                if (format.frameRate > 0) declaredFps = format.frameRate
                stats.value = stats.value.copy(
                    width = format.width.coerceAtLeast(0),
                    height = format.height.coerceAtLeast(0),
                    frameRate = if (declaredFps > 0f) declaredFps else stats.value.frameRate,
                    videoCodec = format.sampleMimeType.orEmpty().substringAfterLast('/'),
                    videoBitrate = format.bitrate.coerceAtLeast(0),
                )
                if (format.frameRate > 0) videoFrameRate.value = format.frameRate
                videoMime = format.sampleMimeType.orEmpty()
                videoBitrate = format.bitrate.coerceAtLeast(0)
                videoHdr = PlaybackDiagnostics.hdrLabel(
                    format.colorInfo?.colorTransfer ?: Format.NO_VALUE,
                    format.sampleMimeType,
                )
            }

            override fun onAudioInputFormatChanged(
                eventTime: AnalyticsListener.EventTime,
                format: Format,
                decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?,
            ) {
                stats.value = stats.value.copy(audioCodec = format.sampleMimeType.orEmpty().substringAfterLast('/'))
                audioMime = format.sampleMimeType.orEmpty()
                audioChannels = format.channelCount.coerceAtLeast(0)
                audioSampleRate = format.sampleRate.coerceAtLeast(0)
            }
        })

        watchNetwork()
        // The watchdog's one-second tick. Runs for the engine's lifetime and
        // costs a handful of field reads when nothing is playing.
        playerHandler.postDelayed(watchdogTick, WATCHDOG_TICK_MS)

        player.addListener(object : Player.Listener {
            override fun onPlayerError(err: PlaybackException) {
                // A line that is cut within seconds, over and over, is being
                // used by another device. Going on would knock that one off
                // every time as well.
                if (LiveRecovery.gaveUpIn(err) == SteadyStream.Why.CUT_SHORT) {
                    failStream(PlaybackWatchdog.FailReason.LINE_IN_USE, 0, PlaybackWatchdog.CUT_SHORT_MESSAGE)
                    return
                }
                // A channel that was playing comes back, whatever the network
                // or the panel has just said. See LivePatience.
                if (keepsGoing() && LiveRecovery.mayPass(err.errorCode) &&
                    !LiveRecovery.certificateFailureIn(err)
                ) {
                    rejoin(err)
                    return
                }
                // Fail fast first. An expired line (401/403), a line at its
                // connection cap (Xtream's 458), a stream that was never there
                // (404 before anything played), a refused certificate, or the
                // end of the failover chain: none of those changes on a retry,
                // and on a one-connection line every retry is another socket
                // against a panel that has just said no. No in-place retry, no
                // fallback candidates, no LibVLC hand-off. See PlaybackWatchdog.
                if (failFastIfTerminal(err)) return
                if (err.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    // Recorded so the overlay shows it; the branch below does
                    // the silent re-join and does not charge it to the budget.
                    watchdog.onBehindLiveWindow()
                }
                // What an error means depends on whether this is a file or a
                // channel. A 404 on a film says the film is not there; a 404 on
                // a live segment says it rolled off the sliding window while we
                // were asking for it, and the cure is to re-join at the edge.
                // Classifying the second as the first is what made live spend
                // its evening rewriting URLs instead of playing. See
                // LiveRecovery.
                // A container failure is worth one reinterpretation before the
                // chain is walked: drop a wrong extension-derived pin so the
                // bytes get sniffed, or read an extensionless URL as HLS. See
                // Routing.reinterpret.
                // Raw root-path MPEG-TS (`/user/pass/1234`, no /live/, no
                // extension) that TsExtractor cannot parse — typically a
                // malformed PAT/PMT. Reinterpreting it will not help; LibVLC's
                // demuxer tolerates these, so hot-swap straight away.
                if (err.errorCode in CONTAINER_ERRORS && isLiveStream &&
                    lastUrl?.let { Routing.isRawRootTs(it) } == true &&
                    handOffToVlc(lastUrl)
                ) return
                val hlsRetry = if (err.errorCode in CONTAINER_ERRORS) {
                    currentCandidate?.let { Routing.reinterpret(it) }
                } else null
                val action = LiveRecovery.action(
                    code = err.errorCode,
                    live = isLiveStream,
                    retries = retries,
                    hasHlsRetry = hlsRetry != null,
                    hasCandidates = candidateQueue.isNotEmpty(),
                )
                if (action == LiveRecovery.Action.HLS_RETRY && hlsRetry != null) {
                    // Same URL, read as HLS this time. Reactive rather than
                    // queued up front: reinterpreting a URL that 404'd is
                    // pointless, and doubling the candidate list would double
                    // how long a genuinely dead channel takes to report.
                    triedFallback.value = true
                    retries = 0
                    playInternal(hlsRetry, candidateLive, resumeStartMs(), candidateSubUrl)
                } else if (action == LiveRecovery.Action.RETRY_IN_PLACE && lastUrl != null) {
                    // Re-join at the live edge. On live this is the correct
                    // recovery rather than a hopeful one, so falling behind the
                    // window is not charged to the budget — otherwise a channel
                    // that drops one segment an hour eventually runs out of
                    // attempts and is declared dead mid-programme.
                    if (!LiveRecovery.isFree(isLiveStream, err.errorCode)) retries++
                    // Live re-joins the edge; VOD stays where the viewer is.
                    // `prepare()` keeps the current position by itself, so the
                    // only thing that threw a film back to zero was the
                    // unconditional seek that used to be here.
                    if (isLiveStream) player.seekToDefaultPosition()
                    player.prepare()
                    player.play()
                } else if (action == LiveRecovery.Action.NEXT_CANDIDATE) {
                    // In-place retries exhausted and we still have alternate
                    // URL shapes to try (see StreamUrlResolver) — this is
                    // what actually recovers from a panel that 404s on
                    // .m3u8 but happily serves raw .ts, or vice versa.
                    triedFallback.value = true
                    val next = candidateQueue.removeAt(0)
                    retries = 0
                    playInternal(next, candidateLive, resumeStartMs(), candidateSubUrl)
                } else if (lastUrl?.startsWith("rtmp://", ignoreCase = true) == true) {
                    // RTMP was dropped from the build — see the comment on the
                    // absent media3-datasource-rtmp dependency. Named here
                    // because the alternative is silence dressed as a codec
                    // fault: DefaultDataSource quietly falls back to the HTTP
                    // source for an unknown scheme, so the failure arrives as
                    // a parsing error about a container nobody chose. And
                    // diagnose() cannot help — it speaks HTTP, and would throw
                    // on the scheme before reaching the panel.
                    error.value = "RTMP streams are not supported by this build"
                } else if (handOffToVlc(currentCandidate?.url ?: lastUrl)) {
                    // Every Media3 reading failed; LibVLC gets one go before
                    // the viewer sees an error. onVlcFailed reports if it
                    // fails too.
                } else {
                    error.value = err.errorCodeName.removePrefix("ERROR_CODE_").replace('_', ' ')
                    // Every shape failed. Ask the panel what it is actually
                    // serving so the user gets a cause instead of a code —
                    // "PARSING CONTAINER UNSUPPORTED" tells them nothing they
                    // can act on, and the answer is usually an HTML error page
                    // about credentials or a connection limit.
                    diagnose(lastUrl)
                }
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                    reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
                ) {
                    stallLog.onSeek(android.os.SystemClock.elapsedRealtime())
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                val stallNow = android.os.SystemClock.elapsedRealtime()
                when (state) {
                    Player.STATE_READY -> stallLog.onReady(stallNow)
                    Player.STATE_BUFFERING -> stallLog.onBuffering(stallNow)
                    else -> stallLog.onStopped(stallNow)
                }
                when (state) {
                    Player.STATE_READY -> {
                        if (!hasPlayedThisStream) countPlaylistRestart() // the first one is tuning in
                        hasPlayedThisStream = true
                        retries = 0
                        error.value = null
                        reconnecting.value = false
                        bufferingSinceMs = 0L
                        doorTries = 0
                        // A stream that has played for a decent stretch has
                        // proved itself; forgive its earlier stumbles so a
                        // multi-hour session doesn't slowly exhaust its
                        // reconnect budget and die on the last one.
                        if (playingSinceMs == 0L) playingSinceMs = System.currentTimeMillis()
                        else if (System.currentTimeMillis() - playingSinceMs > GOOD_RUN_MS) {
                            liveReconnects = 0
                            playingSinceMs = System.currentTimeMillis()
                        }
                        classifySeekSupport()
                        // Idempotent: pace() re-posts itself, and the first
                        // call simply starts the loop.
                        if (live) pace()
                    }
                    Player.STATE_BUFFERING -> {
                        if (bufferingSinceMs == 0L) bufferingSinceMs = System.currentTimeMillis()
                        // The watchdog owns the buffering timeout when it is on
                        // (10 s on live, 40 s on VOD, then the ladder). This
                        // older check stays as the fallback when it is off.
                        if (!flags.watchdog) scheduleStallCheck()
                    }
                    Player.STATE_ENDED -> {
                        // The one that made live channels "stop after a while".
                        //
                        // A live MPEG-TS feed is one long-lived HTTP response.
                        // When the panel closes it — session rotation, a load
                        // balancer recycling the backend, an idle timeout — the
                        // extractor simply sees EOF. ExoPlayer treats that as
                        // the media having *finished*: STATE_ENDED, no error,
                        // no listener callback anywhere in this class. So
                        // nothing reconnected and the picture just stopped,
                        // with the app convinced everything went fine.
                        if (isLiveStream) reconnectStream()
                    }
                    else -> Unit
                }
                buffering.value = state == Player.STATE_BUFFERING
                push()
            }
        })
    }

    /**
     * Asks the panel what it actually served, and rewrites [error] with a cause.
     *
     * "PARSING CONTAINER UNSUPPORTED" is ExoPlayer telling the user it didn't
     * recognise the bytes, which is true and completely unactionable. In
     * practice the bytes are nearly always one of three things, and each has a
     * different answer for the person holding the remote.
     */
    private fun diagnose(url: String?) {
        val target = url ?: return
        diagScope.launch {
            val hint = try {
                val req = okhttp3.Request.Builder()
                    .url(target)
                    .header("User-Agent", tv.enktel.app.DEFAULT_UA)
                    .header("Range", "bytes=0-2047")
                    .build()
                http.newCall(req).execute().use { r ->
                    val head = (r.body.source().peek().readUtf8Line() ?: "").trim()
                    val body = r.body.string().take(512)
                    val text = (head + " " + body).trim()
                    when {
                        r.code == 401 || r.code == 403 ->
                            "The panel refused this stream (HTTP ${r.code}) — check the account is active and not expired."
                        r.code >= 500 ->
                            "The panel returned a server error (HTTP ${r.code}) — it's likely overloaded."
                        r.code == 404 ->
                            "The panel has no stream at this address (404) — the channel list may be stale, try re-syncing."
                        text.startsWith("#EXTM3U", ignoreCase = true) ->
                            "The panel served an HLS playlist here. EnkTel retried it as HLS and that failed too — the playlist may point at segments the panel isn't serving."
                        text.startsWith("<", ignoreCase = true) ->
                            "The panel returned a web page instead of a stream — usually an expired account, " +
                                "a device/connection limit, or the line being used elsewhere."
                        text.isBlank() ->
                            "The panel accepted the request but sent no data — the stream is probably offline."
                        else ->
                            "The panel sent data EnkTel couldn't recognise as video. Try switching " +
                                "Settings → Playback → Stream format, or pick another channel."
                    }
                }
            } catch (_: Throwable) {
                "Couldn't reach the panel to find out why — check the connection."
            }
            error.value = hint
        }
    }

    /**
     * Frames actually put on the screen in the last second.
     *
     * The declared frame rate is not available on most of what this app plays.
     * MPEG-TS carries no frame rate at the container level and an HLS variant
     * playlist rarely advertises one, so `Format.frameRate` comes back unset
     * and the readout showed `0fps` — which looked like a stalled picture on a
     * stream that was playing perfectly well.
     *
     * That was not only cosmetic. `LivePlayerScreen` only asks
     * [RefreshRateMatcher] to switch the display when it has a frame rate, so
     * an undeclared rate meant no rate matching at all: 50 fps European
     * broadcasts rendering on a 60 Hz panel with no attempt to match it, which
     * is judder, and on a marginal buffer, dropped frames.
     *
     * Counting what the renderer actually released sidesteps the container
     * entirely. It is sampled rather than declared, so it is smoothed — a raw
     * per-second count visibly wobbles between 49 and 51 — and only trusted
     * while playing, since a paused player renders nothing and would otherwise
     * report a very confident zero.
     */
    private fun sampleFrameRate() {
        val counters = player.videoDecoderCounters
        if (counters == null || !player.isPlaying) {
            // Keep the last good reading and restart the window, so a pause
            // does not produce a fictitious 0 fps on resume.
            lastRenderSampleNs = 0L
            return
        }
        counters.ensureUpdated()
        val frames = counters.renderedOutputBufferCount.toLong()
        val now = System.nanoTime()
        if (lastRenderSampleNs != 0L && frames >= lastRenderedFrames) {
            val elapsedSec = (now - lastRenderSampleNs) / 1_000_000_000.0
            if (elapsedSec >= 0.5) {
                val instant = ((frames - lastRenderedFrames) / elapsedSec).toFloat()
                // Ignore an implausible spike from a decoder flush after a seek
                // or a track change, which dumps a burst of buffers at once.
                if (instant in 1f..240f) {
                    measuredFps =
                        if (measuredFps <= 0f) instant else measuredFps * 0.6f + instant * 0.4f
                }
            } else {
                return // too short a window to divide by
            }
        }
        lastRenderedFrames = frames
        lastRenderSampleNs = now
    }

    fun push() {
        sampleFrameRate()
        // The container's own figure wins when it has one — it is exact, and a
        // measurement can only approximate it. This fills the gap rather than
        // replacing it.
        // Published once, when the measurement has settled — see FrameRates.
        // The consumer changes the display mode, which blanks a television for
        // a second or two, so a rate that is still moving must not reach it.
        if (declaredFps <= 0f && latchedFps <= 0f) {
            val settled = fpsLatch.offer(measuredFps)
            if (settled > 0f) {
                latchedFps = settled
                videoFrameRate.value = settled
            }
        }
        // The readout follows the same rule as the display: show a figure once
        // it has settled, not while it is still moving. A number flickering
        // between 24 and 25 tells a tester nothing except that we are unsure,
        // and "—" says that more honestly.
        val effectiveFps = if (declaredFps > 0f) declaredFps else latchedFps
        stats.value = stats.value.copy(
            frameRate = effectiveFps,
            bandwidthEstimate = bandwidthMeter.bitrateEstimate,
            droppedFrames = dropped,
            bufferAheadMs = (player.totalBufferedDuration).coerceAtLeast(0),
            playbackSpeed = pacedSpeed,
            rebuildingCushion = LiveBufferPacer.isRebuilding(pacedSpeed),
        )
        // Mirror to the process-wide snapshot the system monitor reads, so
        // playback health is visible from Settings without this screen being
        // on top. See PlaybackTelemetry.
        PlaybackTelemetry.publish(stats.value)
    }

    /** Play a single fixed URL — no fallback chain (used for M3U channels,
     *  VOD/catch-up assets that already resolved to one confirmed URL).
     *  [forceMimeType] pins the container so ExoPlayer skips its own
     *  auto-detection (e.g. `MimeTypes.VIDEO_MP4` to strictly parse as MP4
     *  when the "Force MP4 fallback (VOD)" setting is on). */
    fun play(
        url: String,
        live: Boolean,
        startPositionMs: Long = 0,
        externalSubUrl: String = "",
        forceMimeType: String = "",
        /**
         * What to call this, for anything outside the app that asks.
         *
         * The MediaItem carried a URI and nothing else, so `player.mediaMetadata`
         * was empty and every system surface that reads it — the Fire TV
         * transport overlay, the lock screen, Alexa's "what's playing" — had a
         * stream to control and no idea what it was. Optional so the callers
         * that genuinely have no title (diagnostics probes) need not invent one.
         */
        title: String = "",
        subtitle: String = "",
        artworkUrl: String = "",
        /**
         * What the playlist said about encryption, if anything.
         *
         * Blank for almost everything. A stream in the clear must not open a
         * DRM session — doing so fails on hardware with no provisioned
         * Widevine, which is a good deal of the cheap Android TV boxes this
         * runs on, and fails it for a stream that never needed one.
         */
        drm: tv.enktel.app.data.m3u.DrmInfo? = null,
    ) {
        candidateQueue = mutableListOf()
        streamKey = url
        hasPlayedThisStream = false
        stallLog.beginStream(android.os.SystemClock.elapsedRealtime())
        restarts.beginStream()
        patience.reset()
        doorTries = 0
        triedFallback.value = false
        forcedMimeType = forceMimeType
        screenForcedMimeType = forceMimeType
        liveReconnects = 0
        pendingDrm = drm?.takeUnless { it.isEmpty }
        pendingMetadata = buildMetadata(title, subtitle, artworkUrl)
        playInternal(Candidate(url, forceMimeType), live, startPositionMs, externalSubUrl)
    }

    /**
     * Metadata for the item currently being prepared.
     *
     * Held on the engine rather than threaded through playInternal because the
     * fallback chain re-enters playInternal for each candidate, and the title
     * does not change just because the fourth URL shape is being tried.
     */
    private var pendingMetadata: androidx.media3.common.MediaMetadata? = null

    /** Null when the caller supplied nothing worth publishing. */
    private fun buildMetadata(
        title: String,
        subtitle: String,
        artworkUrl: String,
    ): androidx.media3.common.MediaMetadata? {
        if (title.isBlank() && subtitle.isBlank() && artworkUrl.isBlank()) return null
        return androidx.media3.common.MediaMetadata.Builder()
            .setTitle(title.ifBlank { null })
            // Station reads better than artist on a live channel, and the
            // controllers that only know about artist still get something.
            .setStation(subtitle.ifBlank { null })
            .setArtist(subtitle.ifBlank { null })
            .setArtworkUri(artworkUrl.ifBlank { null }?.toUri())
            .setIsBrowsable(false)
            .setIsPlayable(true)
            .build()
    }

    /** A URL plus how to interpret it. See [expand] for why one URL can
     *  produce more than one candidate. */
    internal data class Candidate(val url: String, val mimeType: String = "")

    /**
     * Turns each resolver URL into the interpretations actually worth trying.
     *
     * ExoPlayer picks a media source from the URL's extension. `.m3u8` routes
     * to HlsMediaSource; everything else falls to ProgressiveMediaSource, which
     * identifies the container by sniffing its bytes.
     *
     * That is fine until a panel serves an HLS playlist from a URL that doesn't
     * say `.m3u8` — extensionless `/live/user/pass/12345` is the common shape,
     * and plenty of panels answer `.ts` with a playlist too. **There is no HLS
     * extractor.** HLS is a media source, not a container, so sniffing `#EXTM3U`
     * matches nothing at all and playback fails with
     * PARSING_CONTAINER_UNSUPPORTED — deterministically, every time, no matter
     * how often it is retried. The fallback chain never recovered because it
     * only ever tried each URL once, unhinted.
     *
     * So any URL that isn't explicitly `.m3u8` gets a second attempt with the
     * HLS MIME type pinned, which routes it to HlsMediaSource regardless of
     * what the path looks like.
     */
    // Thin delegates — the logic lives in [Routing] so it can be unit-tested
    // without a Context.
    private fun asHlsRetry(current: Candidate): Candidate? = Routing.asHlsRetry(current)

    private fun initialCandidate(url: String): Candidate = Routing.initialCandidate(url)

    /**
     * Play the first URL in [urls], falling through to the next candidate
     * if playback errors out after a couple of in-place retries.  This is
     * how the app recovers from a panel that serves one Xtream URL shape
     * (HLS, raw TS, extensionless, or the legacy no-`/live/` layout) but
     * 404s or resets the connection on the others — see
     * [tv.enktel.app.data.xtream.StreamUrlResolver].
     */
    fun playCandidates(
        urls: List<String>,
        live: Boolean,
        startPositionMs: Long = 0,
        externalSubUrl: String = "",
        /** See the same parameters on [play]. */
        title: String = "",
        subtitle: String = "",
        artworkUrl: String = "",
        drm: tv.enktel.app.data.m3u.DrmInfo? = null,
    ) {
        if (urls.isEmpty()) return
        pendingDrm = drm?.takeUnless { it.isEmpty }
        pendingMetadata = buildMetadata(title, subtitle, artworkUrl)
        screenForcedMimeType = ""
        val expanded = urls.distinct().map { initialCandidate(it) }
        streamKey = urls.first()
        hasPlayedThisStream = false
        stallLog.beginStream(android.os.SystemClock.elapsedRealtime())
        restarts.beginStream()
        patience.reset()
        doorTries = 0
        candidateQueue = expanded.drop(1).toMutableList()
        candidateLive = live
        candidateStartMs = startPositionMs
        candidateSubUrl = externalSubUrl
        triedFallback.value = false
        liveReconnects = 0
        playInternal(expanded.first(), live, startPositionMs, externalSubUrl)
    }

    private fun playInternal(
        candidate: Candidate,
        live: Boolean,
        startPositionMs: Long = 0,
        externalSubUrl: String = "",
        /** True when this is the watchdog restarting the same stream. */
        isRecovery: Boolean = false,
    ) {
        cancelPendingReconnect()
        cancelPendingRecovery()
        val url = candidate.url
        if (!isRecovery) {
            recoveryAttempt = 0
            playbackError.value = null
            error.value = null
            // A quality picked by hand is for what it was picked on. The next
            // channel is often sent in the same set of qualities, and would
            // have been held to the last one's without anything saying so.
            if (trackSelector.parameters.overrides.isNotEmpty()) {
                trackSelector.parameters = trackSelector.buildUponParameters()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .build()
            }
        }
        // Same channel keeps its recovery history across restarts and URL
        // shapes; a new channel starts at the bottom of the ladder. The key is
        // what the screen asked for, so walking the fallback chain is still
        // the same channel.
        watchdog.beginStream(streamKey ?: url)
        lastUrl = url
        vlcFallbackUrl.value = null
        currentCandidate = candidate
        activeContainer.value = containerLabel(url, candidate.mimeType.ifBlank { screenForcedMimeType })
        // A candidate's own hint wins over the screen-level force (which only
        // the "Force MP4 fallback (VOD)" setting sets).
        forcedMimeType = candidate.mimeType.ifBlank { screenForcedMimeType }
        retries = 0
        dropped = 0
        // A new stream is a new measurement. Carrying the old frame rate over
        // would hand RefreshRateMatcher the previous channel's rate and switch
        // the display to it before a single frame of this one has rendered.
        // The same channel again keeps its own: measuring it a second time
        // could only blank the television again.
        if (!isRecovery) {
            declaredFps = 0f
            measuredFps = 0f
            latchedFps = 0f
            fpsLatch.reset()
        }
        lastRenderedFrames = 0L
        lastRenderSampleNs = 0L
        longestQuietMs = 0L
        seekSupport.value = SeekSupport.UNKNOWN
        isLiveStream = live
        playingSinceMs = 0L
        bufferingSinceMs = 0L
        resetPacing()
        val builder = MediaItem.Builder().setUri(url).apply {
            // Pin the MIME type when the caller asked us to skip container
            // auto-detection (Force MP4 fallback etc). Media3 uses this
            // hint to select the extractor directly rather than sniffing.
            if (forcedMimeType.isNotBlank()) setMimeType(forcedMimeType)
            // What this is, for anything outside the app that asks. Carried on
            // every candidate so walking the fallback chain does not blank the
            // title on the system's transport controls. See PlaybackSession.
            pendingMetadata?.let { setMediaMetadata(it) }
            // Played at the speed it is broadcast, and as far behind the live
            // edge as the playlist asks for, which is three segments when it
            // does not say. See BufferProfiles, "How far behind the edge".
            if (live) setLiveConfiguration(
                MediaItem.LiveConfiguration.Builder()
                    .setMinPlaybackSpeed(1f)
                    .setMaxPlaybackSpeed(1f)
                    .build()
            )
            // A licence server the playlist named. Inline ClearKey is not
            // expressible here — it has no URI to fetch — and is handled by the
            // session manager provider instead.
            pendingDrm?.takeIf { it.needsLicenseServer }?.let { drm ->
                val uuid = when (drm.scheme) {
                    tv.enktel.app.data.m3u.DrmInfo.WIDEVINE -> C.WIDEVINE_UUID
                    tv.enktel.app.data.m3u.DrmInfo.PLAYREADY -> C.PLAYREADY_UUID
                    else -> C.CLEARKEY_UUID
                }
                setDrmConfiguration(
                    MediaItem.DrmConfiguration.Builder(uuid)
                        .setLicenseUri(drm.licenseUrl)
                        .setLicenseRequestHeaders(drm.licenseHeaders)
                        // One session across the whole stream. A live channel
                        // rotates keys, and a per-period session on a DASH
                        // manifest that never ends is a new licence request
                        // every few seconds.
                        .setMultiSession(true)
                        .build()
                )
            }
            if (externalSubUrl.isNotBlank()) {
                val mime = when {
                    externalSubUrl.endsWith(".vtt", true) -> androidx.media3.common.MimeTypes.TEXT_VTT
                    externalSubUrl.endsWith(".ass", true) || externalSubUrl.endsWith(".ssa", true) -> androidx.media3.common.MimeTypes.TEXT_SSA
                    else -> androidx.media3.common.MimeTypes.APPLICATION_SUBRIP
                }
                setSubtitleConfigurations(listOf(
                    MediaItem.SubtitleConfiguration.Builder(externalSubUrl.toUri())
                        .setMimeType(mime)
                        .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                        .build()
                ))
            }
        }
        val item = builder.build()
        // Hang up on the previous stream's sockets before this one dials. See
        // ZapSequencer: on a one-connection Xtream line, the old segment
        // request or TS read still in flight when the new one lands is two
        // connections, and the panel answers 458 or bans the line.
        val previousSession = callSession
        val tag = calls.begin(
            channelId = streamKey ?: url,
            streamType = if (live) "live" else "vod",
            attempt = recoveryAttempt + 1,
            nowMs = System.currentTimeMillis(),
        )
        callSession = tag.session
        cancelledOnLastZap = ZapSequencer(
            calls = { session -> calls.cancel(session) },
            player = object : ZapSequencer.Switches {
                override fun stopAndClear() {
                    player.stop()
                    player.clearMediaItems()
                }
                override fun load() {
                    player.setMediaItem(item, if (startPositionMs > 0) startPositionMs else C.TIME_UNSET)
                }
                override fun prepare() = player.prepare()
            },
        ).switch(previousSession)
        if (cancelledOnLastZap > 0) {
            tv.enktel.app.data.net.LineLimits.noteLetGo(android.os.SystemClock.elapsedRealtime())
        }
        // Coming back must not start a channel the viewer has paused meanwhile.
        if (!isRecovery) player.playWhenReady = true
    }

    /**
     * What identifies "the same stream" to the watchdog.
     *
     * Set by [play] and [playCandidates] from the first URL they were given, so
     * every candidate and every restart of one channel shares a key.
     */
    private var streamKey: String? = null

    /** Enable/disable loudness normalization via Android's LoudnessEnhancer. */
    fun setLoudnessOn(on: Boolean) {
        loudness?.release(); loudness = null
        if (!on) return
        val sessionId = player.audioSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return
        loudness = try {
            android.media.audiofx.LoudnessEnhancer(sessionId).apply { setTargetGain(600); enabled = true }
        } catch (_: Exception) { null }
    }

    private var loudness: android.media.audiofx.LoudnessEnhancer? = null

    /**
     * Dialogue boost — a multi-band DynamicsProcessing chain that lifts the
     * voice band (200–3400 Hz) so whisper-quiet dialogue stops getting
     * drowned by explosion-loud action tracks. Requires API 28 (P);
     * gracefully no-ops on older devices.
     *
     * "off" / "low" (+2 dB) / "medium" (+4 dB) / "high" (+6 dB).
     */
    fun setDialogueBoost(level: String) {
        dialogueFx?.release(); dialogueFx = null
        if (level == "off" || level.isBlank()) return
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) return
        val sessionId = player.audioSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return
        val gainDb = when (level) {
            "low" -> 2f
            "medium" -> 4f
            "high" -> 6f
            else -> 0f
        }
        if (gainDb == 0f) return
        dialogueFx = try {
            val cfg = android.media.audiofx.DynamicsProcessing.Config.Builder(
                android.media.audiofx.DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                /*channels*/ 2,
                /*preEqInUse*/ true, /*preEqBandCount*/ 3,
                /*mbcInUse*/ false, /*mbcBandCount*/ 0,
                /*postEqInUse*/ false, /*postEqBandCount*/ 0,
                /*limiterInUse*/ true,
            ).build()
            val fx = android.media.audiofx.DynamicsProcessing(0, sessionId, cfg)
            // Boost the ~200–3400 Hz voice band on both channels; leave the
            // low + high bands flat so bass rumble and cymbal air stay intact.
            for (ch in 0..1) {
                val preEq = fx.getPreEqByChannelIndex(ch)
                preEq.setEnabled(true)
                // Band 0: 0–200 Hz (flat)
                preEq.getBand(0).apply { setEnabled(true); setCutoffFrequency(200f); setGain(0f) }
                // Band 1: 200–3400 Hz (voice) → boost
                preEq.getBand(1).apply { setEnabled(true); setCutoffFrequency(3400f); setGain(gainDb) }
                // Band 2: 3400 Hz+ (flat)
                preEq.getBand(2).apply { setEnabled(true); setCutoffFrequency(20_000f); setGain(0f) }
                fx.setPreEqByChannelIndex(ch, preEq)
            }
            fx.enabled = true
            fx
        } catch (_: Throwable) { null }
    }

    private var dialogueFx: android.media.audiofx.DynamicsProcessing? = null

    /**
     * True when the loaded item can actually be seeked.
     *
     * Worth checking before every seek because Media3's failure mode is
     * actively hostile: `seekTo` on an item whose timeline says it isn't
     * seekable **seeks to the default position** — the start. So a user who
     * taps `+30s` on an Xtream MP4 whose panel serves no byte ranges, or a
     * `.ts` VOD with no index, gets thrown back to the beginning of the film.
     * That is not a hypothetical; it is what "+30s resets the stream entirely
     * from the start" means.
     */
    val seekable: Boolean
        get() = try {
            player.isCurrentMediaItemSeekable
        } catch (_: Throwable) {
            false
        }

    /** Why seeking is or isn't available on the loaded item. */
    enum class SeekSupport {
        UNKNOWN,
        OK,
        /** The server streams without a Content-Length, so nothing can map a
         *  timestamp to a byte offset. Unfixable client-side. */
        NO_LENGTH,
        /** The server won't serve byte ranges — same conclusion. */
        NO_RANGES,
        /** Ranges and length are both fine; this container just didn't publish
         *  an index. A different container from the same panel often will. */
        CONTAINER;

        companion object {
            /**
             * What the film's own request already said about seeking in [url],
             * or null when it was not the last thing fetched.
             *
             * [ParallelRangeDataSource] asks for a range every time, so the
             * answer to "does this server do ranges, and does it say how long
             * the file is" arrives with the first frame.
             */
            fun from(fetch: ParallelRangeDataSource.FetchInfo, url: String): SeekSupport? = when {
                fetch.uri != url -> null
                !fetch.ranged -> NO_RANGES
                fetch.totalBytes <= 0 -> NO_LENGTH
                else -> CONTAINER
            }
        }
    }

    val seekSupport = MutableStateFlow(SeekSupport.UNKNOWN)

    /** True when another container shape is still queued to try. */
    val hasAlternateSource: Boolean get() = candidateQueue.isNotEmpty()

    /**
     * Advance to the next candidate on demand — for "try another source" when
     * the current one plays but can't be seeked.
     *
     * @return false when nothing else is left to try.
     */
    fun tryNextCandidate(): Boolean {
        if (candidateQueue.isEmpty()) return false
        val next = candidateQueue.removeAt(0)
        triedFallback.value = true
        retries = 0
        playInternal(next, candidateLive, candidateStartMs, candidateSubUrl)
        return true
    }

    /**
     * Work out *why* an item can't be seeked, so the UI can say something the
     * user can act on.
     *
     * The distinction matters because the three causes have different answers.
     * A stream with no Content-Length cannot be seeked by any player ever
     * written — there is no way to turn a timestamp into a byte offset — so
     * the honest advice is to download it. A container with no index, on a
     * panel that does serve ranges, is often fixed by asking the same panel
     * for the same film as `.mp4` instead of `.ts`.
     *
     * The screenshot that prompted this showed a known duration (2:45:34) on
     * an unseekable item, which is exactly the TS-without-a-length shape.
     *
     * ### Asked without a second connection
     *
     * This used to send a request of its own for whatever was playing, live
     * channels included. A raw `.ts` channel is never seekable, so every
     * channel that started playing opened a second copy of itself, one with no
     * end that nothing read or hung up. A line that allows one connection
     * answers that by dropping the older copy, the one on screen. Media3 then
     * plays out what it holds and opens the channel again from the start,
     * without an error, and the panel hands out the same last segment: the
     * viewer saw the first seconds of the channel, and then saw them again.
     *
     * A channel needs no asking, and a film's answer comes with its own first
     * request. The extra request is left for a film whose bytes came from the
     * disk cache, on a line with room for it.
     */
    private fun classifySeekSupport() {
        if (seekable) { seekSupport.value = SeekSupport.OK; return }
        // A broadcast has no length. Nothing to ask.
        if (isLiveStream) { seekSupport.value = SeekSupport.NO_LENGTH; return }
        if (seekSupport.value != SeekSupport.UNKNOWN) return
        val target = lastUrl ?: return
        // A film's own first request already carried the answer.
        SeekSupport.from(ParallelRangeDataSource.lastFetch, target)?.let { seekSupport.value = it; return }
        if (!PlaybackPipeline.mayAskAboutSeeking(isLiveStream, tv.enktel.app.data.net.LineLimits.maxConnections)) return
        diagScope.launch {
            val verdict = try {
                val req = okhttp3.Request.Builder()
                    .url(target)
                    .header("User-Agent", tv.enktel.app.DEFAULT_UA)
                    .header("Range", "bytes=0-1")
                    .header("Accept-Encoding", "identity")
                    .get()
                    .build()
                // Closed without reading the body: a server that ignores the
                // range answers with the whole film.
                http.newCall(req).execute().use { r ->
                    val contentRange = r.header("Content-Range").orEmpty()
                    val totalKnown = contentRange.substringAfterLast('/', "")
                        .trim().toLongOrNull()?.takeIf { it > 0 } != null ||
                        (r.header("Content-Length")?.toLongOrNull() ?: 0L) > 2L
                    when {
                        r.code != 206 -> SeekSupport.NO_RANGES
                        !totalKnown -> SeekSupport.NO_LENGTH
                        else -> SeekSupport.CONTAINER
                    }
                }
            } catch (_: Throwable) {
                SeekSupport.UNKNOWN
            }
            // The answer is about [target]. Whatever has been opened since has
            // its own.
            if (lastUrl == target) seekSupport.value = verdict
        }
    }

    /**
     * Seek to an absolute position, refusing rather than restarting when the
     * item isn't seekable.
     *
     * @return false when the seek was refused, so the caller can say why
     *   instead of silently doing something destructive.
     */
    fun seekToSafe(positionMs: Long): Boolean {
        if (!seekable) return false
        val dur = player.duration
        val clamped = if (dur > 0) positionMs.coerceIn(0, dur) else positionMs.coerceAtLeast(0)
        player.seekTo(clamped)
        return true
    }

    /** Relative seek — the transport buttons and remote keys route through here. */
    fun seekBySafe(deltaMs: Long): Boolean =
        seekToSafe(player.currentPosition.coerceAtLeast(0) + deltaMs)

    fun tracksOf(type: Int): List<TrackChoice> {
        val out = ArrayList<TrackChoice>()
        player.currentTracks.groups.forEachIndexed { gi, group ->
            if (group.type != type) return@forEachIndexed
            for (ti in 0 until group.length) {
                if (!group.isTrackSupported(ti)) continue
                val f = group.getTrackFormat(ti)
                // The picker used to print whatever the stream happened to
                // carry: Format.label when the provider set one, and the raw
                // ISO code when it didn't. On an Xtream panel the label is
                // almost always null, so choosing a dub meant reading
                // "eng · 6ch" / "spa · 2ch" — codes and channel counts instead
                // of languages and layouts. See TrackLabels.
                val name = when (type) {
                    C.TRACK_TYPE_VIDEO -> buildString {
                        val res = if (f.height > 0) "${f.height}p" else null
                        val br = if (f.bitrate > 0) "%.1f Mbps".format(f.bitrate / 1_000_000.0) else null
                        val codec = f.sampleMimeType?.substringAfterLast('/')?.uppercase()
                        val parts = listOfNotNull(res, br, codec).filter { it.isNotBlank() }
                        if (parts.isNotEmpty()) append(parts.joinToString(" · "))
                        else append(f.label ?: "Track ${out.size + 1}")
                    }
                    C.TRACK_TYPE_AUDIO -> {
                        // Language leads, because it is what the viewer is
                        // choosing between. The provider's own label is kept as
                        // a fallback and never discarded — some panels do set
                        // something useful ("Director's commentary").
                        val lead = TrackLabels.languageName(f.language)
                            ?: f.label
                            ?: "Track ${out.size + 1}"
                        val parts = listOfNotNull(
                            lead,
                            TrackLabels.channelLayout(f.channelCount),
                            TrackLabels.codecName(f.sampleMimeType),
                        )
                        parts.joinToString(" · ")
                    }
                    else -> buildString {
                        append(
                            TrackLabels.languageName(f.language)
                                ?: f.label
                                ?: "Track ${out.size + 1}",
                        )
                        // A forced track carries only the subtitles for
                        // dialogue in another language, and picking one when
                        // you wanted full subtitles looks like the feature is
                        // broken. Saying so costs one word.
                        if (f.selectionFlags and C.SELECTION_FLAG_FORCED != 0) append(" · Forced")
                        if (f.roleFlags and C.ROLE_FLAG_DESCRIBES_MUSIC_AND_SOUND != 0) append(" · SDH")
                    }
                }
                out += TrackChoice(name, gi, ti, group.isTrackSelected(ti))
            }
        }
        return out
    }

    /**
     * Whether the player chooses the picture quality itself. False when the
     * viewer has picked one of the qualities of what is playing now.
     */
    val isQualityAuto: Boolean
        get() {
            val picked = trackSelector.parameters.overrides
            return player.currentTracks.groups.none { it.type == C.TRACK_TYPE_VIDEO && it.mediaTrackGroup in picked }
        }

    /** The quality menu's Auto row, and the line under its title. See [VideoQuality]. */
    fun qualityLabel(count: Int): String = VideoQuality.autoLabel(isQualityAuto, stats.value.height, count)
    fun qualityNote(count: Int): String? = VideoQuality.note(count, activeContainer.value)

    /** Apply a manual track override, or clear the override to fall back
     *  to the AdaptiveTrackSelection factory. For video specifically,
     *  `choice == null` means "let ExoPlayer pick adaptively" (does NOT
     *  disable video); text tracks are actually disabled when null. */
    fun selectTrack(type: Int, choice: TrackChoice?): Boolean {
        // Build from the DefaultTrackSelector's own parameters, not the
        // player's base TrackSelectionParameters. The selector carries
        // DefaultTrackSelector-specific state — the "force highest bitrate"
        // lock and video size/bitrate caps — that a base buildUpon() would
        // silently drop, and that same state is what can quietly re-steer
        // video away from a manual pick. Mutate it in place so the override
        // and the constraints are reconciled in one object.
        val builder = trackSelector.parameters.buildUpon()
        if (choice == null) {
            if (type == C.TRACK_TYPE_VIDEO) {
                // "Auto (adaptive)" row: clear the override and hand video
                // back to the AdaptiveTrackSelection factory, dropping any
                // cap a previous fixed-quality pick imposed.
                builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                    .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, false)
                    .clearVideoSizeConstraints()
                    .setMaxVideoBitrate(Int.MAX_VALUE)
            } else {
                builder.setTrackTypeDisabled(type, true)
            }
        } else {
            val group = player.currentTracks.groups.getOrNull(choice.groupIndex) ?: return false
            builder.setTrackTypeDisabled(type, false)
            if (type == C.TRACK_TYPE_VIDEO) {
                // A manual quality pick must win outright. Overrides already
                // take precedence over the adaptive caps and the force-highest
                // lock, but clearing them removes any ambiguity and stops the
                // picture snapping back on the next selection pass.
                builder.clearVideoSizeConstraints()
                    .setMaxVideoBitrate(Int.MAX_VALUE)
                    .setForceHighestSupportedBitrate(false)
            }
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, choice.trackIndex))
        }
        trackSelector.parameters = builder.build()
        return true
    }

    /**
     * Let go of the current stream, socket and all, before another is opened.
     *
     * ### Why a capped line needs this and an uncapped one does not
     *
     * On an Xtream panel an open stream is a session, and a line is sold with a
     * cap on them. A channel change momentarily wants two: the one being left
     * and the one being joined. On a cap of one there is no momentarily about
     * it — the panel sees a second request against a limit of one and answers
     * by refusing the new stream or by killing the old one, which is why a
     * single-connection line can fail to tune, or tune and then die, on a
     * channel change that would be unremarkable anywhere else.
     *
     * `setMediaItem` followed by `prepare` does eventually release the previous
     * source, but nothing says it does so before the next request goes out, and
     * the panel's own bookkeeping lags the socket regardless. This makes the
     * release explicit and ordered.
     *
     * ### The eviction is the part that is easy to miss
     *
     * Closing a response is not closing a socket. OkHttp keeps the connection
     * in its pool for reuse — which is normally the entire point, and is what
     * makes zapping fast — but a socket still open to a `/live` URL is how a
     * panel decides the session is still in use. So on a capped line the pool
     * has to be told to actually hang up. That costs the next request a fresh
     * handshake, which is exactly the trade worth making when the alternative
     * is not getting a picture at all.
     *
     * Deliberately not called on lines with room: throwing away warm
     * connections there would slow every zap to fix a problem those lines do
     * not have.
     */
    /** A short, honest label for what container [url]/[mime] will play as. */
    private fun containerLabel(url: String, mime: String): String {
        val m = mime.lowercase()
        val path = url.substringBefore('?').substringBefore('#').lowercase()
        return when {
            m.contains("mpegurl") || path.endsWith(".m3u8") -> "HLS"
            m.contains("mp2t") || path.endsWith(".ts") -> "MPEG-TS"
            m.contains("matroska") || path.endsWith(".mkv") -> "MKV"
            m.contains("webm") || path.endsWith(".webm") -> "WebM"
            m.contains("mp4") || path.endsWith(".mp4") || path.endsWith(".m4v") -> "MP4"
            m.contains("dash") || path.endsWith(".mpd") -> "DASH"
            else -> "AUTO"
        }
    }

    /**
     * Media3's scrubbing mode while a film's seek bar is being dragged.
     *
     * With it on, a seek skips work a scrub does not need — it does not wait
     * for the decoder to flush and catch up to an exact frame, and it reuses
     * the decoder across seeks — so the picture follows the thumb instead of
     * lagging a second behind it. Off again on release, so the final seek is a
     * normal, exact one. Never on live: there is nothing to scrub.
     */
    fun setScrubbing(active: Boolean) {
        if (isLiveStream && active) return
        runCatching {
            if (player.isScrubbingModeEnabled != active) player.setScrubbingModeEnabled(active)
        }
    }

    /** One preview seek during a scrub. A no-op outside scrubbing mode. */
    fun scrubTo(positionMs: Long) {
        runCatching { if (player.isScrubbingModeEnabled) player.seekTo(positionMs.coerceAtLeast(0L)) }
    }

    fun releaseStreamAndConnections() {
        cancelPendingReconnect()
        cancelPendingRecovery()
        // Cancel first: evicting the pool only reaches idle sockets, and the
        // one that holds the line's session is the one still reading.
        runCatching { calls.cancelAll() }
        runCatching {
            player.stop()
            player.clearMediaItems()
        }
        runCatching { http.connectionPool.evictAll() }
        tv.enktel.app.data.net.LineLimits.noteLetGo(android.os.SystemClock.elapsedRealtime())
    }

    fun release() {
        resetPacing()
        playerHandler.removeCallbacksAndMessages(null)
        loudness?.release(); loudness = null
        dialogueFx?.release(); dialogueFx = null
        diagScope.cancel()
        runCatching { calls.cancelAll() }
        // Guarded: some older Fire TV sticks throw from their codec teardown,
        // and a release that throws must not take the screen leaving the
        // player down with it. Media3 already bounds how long it waits for the
        // playback thread (the builder's release timeout, set above), so a
        // wedged OEM codec costs a log line rather than a hung UI.
        runCatching { player.stop() }
        tv.enktel.app.data.net.LineLimits.noteLetGo(android.os.SystemClock.elapsedRealtime())
        runCatching { player.release() }
            .onFailure { android.util.Log.w("PlayerEngine", "release failed", it) }
    }

    private companion object {
        /**
         * Reconnect attempts before a film, or a channel that has never
         * played, is declared dead. See [LivePatience] for one that has.
         */
        const val MAX_LIVE_RECONNECTS = 8

        /** How long to stay outside when a panel still counts the last channel. */
        val DOOR_WAITS_MS = longArrayOf(1_000, 2_000, 3_000, 5_000)

        /** When the network changes, a connection this quiet belongs to the old one. */
        const val NEW_NETWORK_QUIET_MS = 1_500L

        // See hangUpIfDead.
        const val DEAD_LINE_BUFFER_MS = 3_000L
        const val DEAD_LINE_MIN_MS = 12_000L
        const val DEAD_LINE_MAX_MS = 25_000L

        /** How often the watchdog samples the player. */
        const val WATCHDOG_TICK_MS = 1_000L

        /** See the builder's setReleaseTimeoutMs. */
        const val RELEASE_TIMEOUT_MS = 500L

        // How long a stall is tolerated now lives in LiveRecovery, which has
        // an answer for VOD as well — this class had only the live one, which
        // is why a frozen film waited on a 180-second HTTP read timeout.

        /** Play cleanly for this long and the reconnect budget is restored. */
        const val GOOD_RUN_MS = 120_000L

        /** Container/manifest failures specifically — the ones where the same
         *  URL may still be playable if interpreted as HLS instead. */
        val CONTAINER_ERRORS = setOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
        )

        // The old DETERMINISTIC_SOURCE_ERRORS set lived here. It is now
        // LiveRecovery.DETERMINISTIC, minus the two IO codes it used to carry:
        // a 404 or a bad status is deterministic for a file and routine for a
        // live segment, and one set could not say both. See LiveRecovery.
    }

    /**
     * URL → container routing. Pure and stateless, so it is exercised directly
     * by StreamRoutingTest rather than only through a running player.
     */
    internal object Routing {
        /**
         * The same URL again, with the container pin removed so ExoPlayer sniffs.
         *
         * ### The bug this exists to fix
         *
         * [initialCandidate] pins the MIME type when a URL's extension names its
         * container, which skips the sniff chain and saves two wasted passes on
         * every Matroska open. That is a real saving and it rests on the
         * extension telling the truth.
         *
         * Xtream panels routinely serve `/movie/user/pass/1234.mp4` that is
         * Matroska on the wire, or the reverse. Pinned, the MP4 extractor is
         * handed MKV bytes and reports the container malformed — and because
         * [asHlsRetry] declines any URL whose extension names a container, there
         * was no second attempt. The fallback chain then walked to the next
         * candidate, which carried the same extension, got the same pin, and
         * failed identically. Every shape exhausted, "PARSING CONTAINER
         * MALFORMED" on screen, for a file that plays perfectly well the moment
         * anything looks at its actual bytes.
         *
         * Unpinning restores the sniff chain, which is what every player that
         * does not optimise this gets for free.
         *
         * Null when there is no pin to remove, which also makes the retry
         * terminate: an unpinned candidate cannot produce another one.
         */
        internal fun asSniffRetry(current: Candidate): Candidate? {
            if (current.mimeType.isBlank()) return null
            // An HLS pin comes from the playlist extension, not from a guess at a
            // container, and dropping it would route a playlist to the
            // progressive source.
            if (current.mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8) return null
            return current.copy(mimeType = "")
        }

        /**
         * How to reinterpret a URL that failed to parse: drop a wrong container
         * pin first, and only then consider reading it as HLS.
         *
         * Order matters. A `.mkv` that is really MP4 needs the pin gone; an
         * extensionless URL that is really a playlist needs the HLS reading. The
         * two never apply to the same candidate, so this is a preference rather
         * than a race, but stating it keeps the caller from having to know that.
         */
        internal fun reinterpret(current: Candidate): Candidate? =
            asSniffRetry(current) ?: asHlsRetry(current)

        internal fun asHlsRetry(current: Candidate): Candidate? {
            if (current.mimeType == androidx.media3.common.MimeTypes.APPLICATION_M3U8) return null
            val path = current.url.substringBefore('?').substringBefore('#')
            if (path.endsWith(".m3u8", ignoreCase = true)) return null
            // A URL that names a progressive container is never an HLS playlist.
            // Xtream VOD is `/movie/user/pass/1234.mkv`, and reinterpreting that as
            // HLS is guaranteed to fail — it just adds a doomed round trip on top of
            // whatever the real error was, in the one place (VOD) where the user is
            // already staring at a black screen.
            if (containerMimeFor(path) != null) return null
            return current.copy(mimeType = androidx.media3.common.MimeTypes.APPLICATION_M3U8)
        }

        /**
         * MIME type for a URL whose extension names its container outright, or null
         * when the extension says nothing useful.
         *
         * Pinning this skips ExoPlayer's sniff chain (MP4 → FMP4 → Matroska → …),
         * which otherwise reads and rejects the head of the file once per candidate
         * extractor before reaching the right one. For Matroska that is two wasted
         * passes on every VOD open.
         */
        internal fun containerMimeFor(path: String): String? = when {
            path.endsWith(".mkv", true) -> androidx.media3.common.MimeTypes.VIDEO_MATROSKA
            path.endsWith(".webm", true) -> androidx.media3.common.MimeTypes.VIDEO_WEBM
            path.endsWith(".mp4", true) || path.endsWith(".m4v", true) ->
                androidx.media3.common.MimeTypes.VIDEO_MP4
            else -> null
        }

        /**
         * True for the two Xtream live MPEG-TS URL shapes:
         *   `…/live/user/pass/1234.ts` (and `…/user/pass/1234.ts`), and
         *   `…/user/pass/1234` / `…/live/user/pass/1234` with no extension.
         * VOD (`/movie/`, `/series/`) is excluded — those carry real container
         * extensions and are routed by [containerMimeFor].
         */
        internal fun isXtreamLiveTs(path: String): Boolean {
            val segs = path.substringAfter("://", path).substringAfter('/', "")
                .split('/').filter { it.isNotEmpty() }
            if (segs.size < 3) return false
            if (segs.any { it.equals("movie", true) || it.equals("series", true) }) return false
            val last = segs.last()
            if (last.endsWith(".ts", ignoreCase = true)) return true
            return last.isNotEmpty() && last.all { it.isDigit() }
        }

        /** True when [url] is the raw root-path Xtream shape (no `/live/`, no
         *  extension) — the shape most likely to carry malformed PAT/PMT tables
         *  and therefore the first to be handed to LibVLC on failure. */
        internal fun isRawRootTs(url: String): Boolean {
            val path = url.substringBefore('?').substringBefore('#')
            return isXtreamLiveTs(path) && !path.contains("/live/", ignoreCase = true) &&
                !path.endsWith(".ts", ignoreCase = true)
        }

        internal fun initialCandidate(url: String): Candidate {
            val path = url.substringBefore('?').substringBefore('#')
            return when {
                path.endsWith(".m3u8", ignoreCase = true) ->
                    Candidate(url, androidx.media3.common.MimeTypes.APPLICATION_M3U8)
                // Xtream live MPEG-TS — `/live/u/p/1234.ts` and the extensionless
                // root shape `/u/p/1234` — is pinned to VIDEO_MP2T so ExoPlayer
                // skips content sniffing. Panels routinely answer these with
                // `application/octet-stream` or `text/html` before a redirect,
                // and the sniff chain then burns several extractor passes (or
                // picks the wrong one) before reaching TsExtractor.
                //
                // This used to be left unpinned because some panels answer a .ts
                // URL with an HLS playlist. That case is still covered: a
                // container failure goes through Routing.reinterpret, which first
                // removes this pin (sniff) and on a second failure reads the same
                // URL as HLS — one extra fast failure on a rare panel, in exchange
                // for a faster, deterministic start on the common one.
                isXtreamLiveTs(path) -> Candidate(url, androidx.media3.common.MimeTypes.VIDEO_MP2T)
                else -> containerMimeFor(path)?.let { Candidate(url, it) } ?: Candidate(url)
            }
        }
    }
}
