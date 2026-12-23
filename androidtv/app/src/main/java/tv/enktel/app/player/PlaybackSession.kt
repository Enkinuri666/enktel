package tv.enktel.app.player

import android.content.Context
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import tv.enktel.app.data.net.NetworkClass
import tv.enktel.app.data.prefs.SettingsStore

/**
 * Process-scoped owner of the one and only [PlayerEngine].
 *
 * ### Why this exists (v1.38.0)
 *
 * Playback used to be owned by the player *screens*. `LivePlayerScreen` and
 * `VodPlayerScreen` are NavHost destinations, each doing
 * `remember { PlayerEngine(...) }` and releasing it in `onDispose` — so
 * navigating anywhere else tore the player down. That is why the app had no
 * way to check a download, look something up in the guide, or glance at the
 * Sports Hub without abandoning what you were watching, and why the old
 * `backAction == "guide_dock"` setting could only navigate to the guide and
 * hope (its own comment admitted the mini-player was "a follow-up piece of
 * work" — this is that work).
 *
 * Hoisting the engine here decouples *playback* from *what's on screen*. The
 * engine outlives every composable; screens borrow it. Two presentations draw
 * the same engine:
 *
 *  - **Fullscreen** — the player routes, unchanged, with their full OSD.
 *  - **Docked** — a small always-on-top window ([tv.enktel.app.ui.player.MiniPlayer])
 *    drawn over whatever the user navigated to.
 *
 * ### The invariant that matters
 *
 * An engine nobody can see is the bug this app has shipped twice (v1.35.1's
 * audio-after-exit, and the duplicate engine before it). The rule is therefore
 * explicit rather than emergent: **a player screen that goes away while the
 * session is not docked calls [stop]**. Docking is the only way to keep audio
 * alive without a visible player, and docking always draws the mini window.
 */
@UnstableApi
class PlaybackSession(
    private val app: Context,
    private val http: OkHttpClient,
    settings: SettingsStore,
    scope: CoroutineScope,
) {
    enum class Kind { LIVE, VOD }

    enum class Mode {
        /** The player route is on top and owns the whole screen. */
        FULLSCREEN,

        /** Playback continues in the mini window while the user browses. */
        DOCKED,
    }

    /**
     * What the mini window shows. Screens keep this current so the dock can
     * label itself without reaching back into the repositories.
     */
    data class NowPlaying(
        val kind: Kind,
        /**
         * Stable identity for what is loaded — a channel key for live, the
         * stream URL for VOD.
         *
         * This is what stops expanding the dock from restarting the stream.
         * A player screen re-mounting has no way of knowing whether the engine
         * is already playing the thing it was asked to play, so without an
         * identity to compare it would dutifully call `play()` again and the
         * user would watch their programme re-buffer from scratch every time
         * they came back from checking a download.
         */
        val contentId: String,
        val title: String,
        val subtitle: String = "",
        val logo: String = "",
        /** Route that re-opens the fullscreen player for this content. */
        val returnRoute: String,
    )

    /**
     * The subset of settings baked into an engine at construction. ExoPlayer
     * takes these in its builder, so changing one means a new engine — which is
     * why they're snapshotted rather than collected per-screen.
     */
    private data class EngineConfig(
        val bufferProfile: String = "balanced",
        val decoderMode: String = "hwplus",
        val minBufferMs: Int = 0,
        val lockToTopBitrate: Boolean = false,
        val dialogueBoost: String = "off",
        val vodBuffer: BufferConfig? = null,
        val liveBuffer: BufferConfig? = null,
        val allocatorSizeBytes: Int = 0,
        val tunneling: Boolean = true,
        val captionMode: String = ClosedCaptions.OFF,
        val preferredAudioLang: String = "",
        val preferredSubLang: String = "",
        val flags: PlaybackFeatureFlags = PlaybackFeatureFlags(),
    )

    @Volatile
    private var config = EngineConfig()

    private val _now = MutableStateFlow<NowPlaying?>(null)
    val now: StateFlow<NowPlaying?> = _now.asStateFlow()

    private val _mode = MutableStateFlow(Mode.FULLSCREEN)
    val mode: StateFlow<Mode> = _mode.asStateFlow()

    /**
     * True while a screen is showing the picture inline in its own layout —
     * currently the TV Guide's dock.
     *
     * There is one engine and one surface, but two things want to draw it: the
     * floating mini window that follows you around the app, and an inline
     * preview belonging to a screen. Both were rendering at once, so the guide
     * showed its preview *and* the mini window floated over the corner — two
     * docked players, one of them fighting for a surface it could not keep.
     *
     * A screen that draws the picture itself claims it here for as long as it
     * is composed; the mini window stands down while anything is claiming.
     */
    private val _inlinePreview = MutableStateFlow(false)
    val inlinePreview: StateFlow<Boolean> = _inlinePreview.asStateFlow()

    /** Claim/release the inline surface. Balanced by the caller's DisposableEffect. */
    fun setInlinePreview(active: Boolean) {
        _inlinePreview.value = active
    }

    private var engineRef: PlayerEngine? = null

    /** The "Background audio" setting, mirrored for [attachMediaSession]. */
    @Volatile
    private var backgroundAudio = false

    init {
        // Background audio needs a foreground service to survive Fire OS
        // reclaiming the process; see BackgroundPlaybackService. Kept in step
        // with the setting so turning it off ends the service at once.
        scope.launch {
            settings.backgroundAudio.collect { on ->
                backgroundAudio = on
                BackgroundPlaybackService.sync(app, sessionRef, on)
            }
        }
        scope.launch {
            val baseFlow = combine(
                settings.bufferProfile,
                settings.decoderMode,
                settings.minBufferMs,
                settings.companionMode,
                settings.dialogueBoost,
            ) { profile, decoder, minBuffer, companion, dialogue ->
                EngineConfig(
                    bufferProfile = profile,
                    decoderMode = decoder,
                    // Companion Mode holds a 30 s floor so a Discord viewer
                    // never sees the stall a local rebuffer causes.
                    minBufferMs = if (companion) maxOf(minBuffer, 30_000) else minBuffer,
                    lockToTopBitrate = companion,
                    dialogueBoost = dialogue,
                )
            }
            val vodBufFlow = combine(
                settings.vodBufferProfile,
                settings.vodMinBufferMs,
                settings.vodMaxBufferMs,
                settings.vodPlaybackMs,
                settings.vodRebufferMs,
            ) { profile, min, max, play, rebuf ->
                if (profile == "custom") BufferConfig(min, max, play, rebuf) else null
            }
            val liveBufFlow = combine(
                settings.liveBufferProfile,
                settings.liveMinBufferMs,
                settings.liveMaxBufferMs,
                settings.livePlaybackMs,
                settings.liveRebufferMs,
            ) { profile, min, max, play, rebuf ->
                if (profile == "custom") BufferConfig(min, max, play, rebuf) else null
            }
            // Four-way combine keeps everything the engine builder reads
             // out of settings on one dispatch tick. combine's 5-flow limit
             // is why these are packed into one record rather than passed
             // individually.
            data class PlaybackBag(
                val tunneling: Boolean,
                val captionMode: String,
                val audioLang: String,
                val subLang: String,
            )
            val playbackFlow = combine(
                settings.tunneling,
                settings.captionMode,
                settings.preferredAudioLang,
                settings.preferredSubLang,
            ) { t, c, a, s -> PlaybackBag(t, c, a, s) }
            combine(
                baseFlow, vodBufFlow, liveBufFlow, settings.allocatorSizeKb, playbackFlow,
            ) { base, vod, live, allocKb, playback ->
                base.copy(
                    vodBuffer = vod,
                    liveBuffer = live,
                    allocatorSizeBytes = allocKb * 1024,
                    tunneling = playback.tunneling,
                    captionMode = playback.captionMode,
                    preferredAudioLang = playback.audioLang,
                    preferredSubLang = playback.subLang,
                )
            }.combine(settings.playbackFlags) { c, flags -> c.copy(flags = flags) }
                .collect { next ->
                val prev = config
                config = next
                // Dialogue boost is an audio effect on the existing session, so
                // it can move under a playing engine. Everything else is
                // constructor state.
                if (prev.dialogueBoost != next.dialogueBoost) {
                    engineRef?.setDialogueBoost(next.dialogueBoost)
                }
                // Rebuilding a live engine would kill playback the instant a
                // user touched a slider. Drop an idle one instead, so the next
                // thing they play picks the new settings up.
                if (_now.value == null && prev.copy(dialogueBoost = next.dialogueBoost) != next) {
                    releaseEngine()
                }
            }
        }
    }

    /**
     * The engine, built on first use. Safe to call from composition on every
     * recomposition — it returns the same instance until something releases it.
     *
     * @param live what the *caller* is about to play. Live and VOD need
     *   opposite buffering (see BufferProfiles) and the window is fixed when
     *   the ExoPlayer is built, so an engine built for the wrong kind has to be
     *   replaced rather than reconfigured.
     *
     *   An engine built for the wrong kind is replaced only while nothing is
     *   playing. That guard is the same one the settings watcher above uses,
     *   for the same reason: both player screens call this from their
     *   composition body, and during a navigation transition the outgoing
     *   screen still recomposes while the incoming one mounts. Rebuilding
     *   unconditionally would have the two tearing down each other's engine,
     *   and the outgoing screen's `stop()` on dispose would land on the
     *   incoming screen's brand-new engine.
     *
     *   Idle is when it matters anyway: you reach a player from a browse
     *   screen, so the swap happens before anything is on screen to interrupt.
     *   Switching kind mid-playback — starting a film while live TV is docked —
     *   keeps the running engine and its window until that playback ends,
     *   which is a slightly wrong buffer rather than a dead player.
     */
    fun engine(live: Boolean = false): PlayerEngine {
        engineRef?.let { current ->
            if (current.isLiveEngine == live || _now.value != null) return current
            releaseEngine()
        }
        return build(live)
    }

    private fun build(live: Boolean): PlayerEngine {
        val c = config
        val profile =
            if (c.bufferProfile == "auto") NetworkClass.suggestedBufferProfile else c.bufferProfile
        val created = PlayerEngine(
            app, http, profile,
            decoderMode = c.decoderMode,
            minBufferOverrideMs = c.minBufferMs,
            lockToTopBitrate = c.lockToTopBitrate,
            live = live,
            vodBuffer = c.vodBuffer,
            liveBuffer = c.liveBuffer,
            allocatorSizeBytes = c.allocatorSizeBytes,
            tunneling = c.tunneling,
            captionMode = c.captionMode,
            preferredAudioLang = c.preferredAudioLang,
            preferredSubLang = c.preferredSubLang,
            flags = c.flags,
        )
        created.setDialogueBoost(c.dialogueBoost)
        tv.enktel.app.voice.ActivePlayerRef.register(created.player)
        engineRef = created
        // The line now has one of its sessions spoken for. See LineLimits.
        tv.enktel.app.data.net.LineLimits.publishPlayback(true)
        attachMediaSession(created)
        return created
    }

    /** The engine if one exists, without building one. */
    fun engineOrNull(): PlayerEngine? = engineRef

    /*
     * There is deliberately no bind/unbind pair here any more.
     *
     * It existed because a PlayerView has to be handed the player explicitly,
     * and the fullscreen player, the mini window and the guide dock hand that
     * one surface between them with no guaranteed ordering — Compose may mount
     * the new host before disposing the old one, or the other way round, and a
     * late detach from the loser left a black rectangle. Routing both sides
     * through this class made the order irrelevant.
     *
     * Every host now renders through ContentFrame, which attaches and detaches
     * with the composition, and ExoPlayer already guards the losing side:
     * clearVideoSurfaceView and clearVideoTextureView both compare against the
     * view that currently owns the surface and no-op otherwise. That is the
     * same invariant, enforced one layer down, so keeping a second copy of it
     * here would only be a thing to forget to update.
     */

    /** Screens call this as the content they're playing changes. */
    fun setNowPlaying(value: NowPlaying) {
        _now.value = value
    }

    private val claims = PlaybackClaims()

    /**
     * Take ownership of the session. Called from a player screen's composition,
     * paired with [stopIfOwner] on the way out.
     *
     * The comment on [engine] notes that during a navigation transition the
     * outgoing screen still exists while the incoming one mounts, and that the
     * outgoing screen's `stop()` on dispose would land on the incoming screen's
     * engine. It guarded the engine against that and left the teardown
     * unguarded, so player-to-player navigation — the next-episode card — still
     * released the engine the new screen was already playing on. This is the
     * other half.
     */
    fun claim(): Long = claims.claim()

    /** [stop], unless another player screen has taken the session over. */
    fun stopIfOwner(token: Long): Boolean {
        if (!claims.isOwner(token)) return false
        stop()
        return true
    }

    /**
     * True when a live engine is already loaded with [contentId] — i.e. a
     * screen is mounting over a running stream rather than starting one.
     *
     * Must be read *before* [setNowPlaying] overwrites the answer.
     */
    fun isLoaded(contentId: String): Boolean =
        engineRef != null && _now.value?.contentId == contentId

    /** Shrink to the mini window and let the user browse. No-op when nothing
     *  is playing — docking an empty session would strand an unclosable
     *  window with no content. */
    fun dock(): Boolean {
        if (_now.value == null || engineRef == null) return false
        _mode.value = Mode.DOCKED
        return true
    }

    /** Called by a fullscreen player screen as it mounts. */
    fun expand() {
        _mode.value = Mode.FULLSCREEN
    }

    /** End playback and drop the engine. */
    fun stop() {
        _now.value = null
        _mode.value = Mode.FULLSCREEN
        releaseEngine()
        tv.enktel.app.data.net.PresenceTracker.clear()
    }

    /**
     * Hand the panel's session back without necessarily ending playback.
     *
     * Exposed so the Account screen can offer it directly. When something is
     * playing this stops it — a session cannot be handed back and kept — and
     * when nothing is, it still evicts the pool, because the socket outlives
     * the player and is the thing the panel is counting.
     *
     * Returns whether this device was holding a stream at the time, which is
     * the difference between "freed it" and "we were not the one holding it"
     * and is the only honest thing to tell the viewer. See
     * [ConnectionSlot.canFreeFromHere].
     */
    fun releaseConnectionSlot(): Boolean {
        val wasPlaying = engineRef != null
        engineRef?.releaseStreamAndConnections()
        stop()
        return wasPlaying
    }

    private fun releaseEngine() {
        // Session first: it holds a reference to the player, and releasing the
        // player out from under a live session is how you get a controller
        // talking to a dead object.
        BackgroundPlaybackService.stop(app)
        runCatching { sessionRef?.release() }
        sessionRef = null
        engineRef?.let {
            tv.enktel.app.voice.ActivePlayerRef.unregister(it.player)
            // Socket included, not just the player.
            //
            // PlayerEngine.release() ends the player and leaves the connection
            // in OkHttp's pool, which is normally right — the pool is shared
            // with the catalogue and the EPG and throwing it away costs them a
            // fresh handshake. It is wrong here. A pooled socket still open to
            // a /live URL is how an Xtream panel decides the session is in use,
            // so stopping playback while leaving it pooled means the line stays
            // occupied by a device nobody is watching, and the next device is
            // refused until the panel's own timeout notices.
            //
            // That is the whole "it won't play on my phone" complaint, and it
            // is why this is on the shared teardown path rather than on the one
            // caller who happened to need it first: every route out of playback
            // has to give the session back, not just a channel change.
            it.releaseStreamAndConnections()
            it.release()
        }
        engineRef = null
        tv.enktel.app.data.net.LineLimits.publishPlayback(false)
    }

    /**
     * The session that publishes playback to the rest of the system.
     *
     * The app owned a player and told nothing outside itself about it. That is
     * why the Fire TV transport overlay had nothing to control, why a paired
     * remote's play/pause key did nothing while the app was in the background,
     * and why asking Alexa what was playing got silence — all of those read a
     * MediaSession, and there was not one.
     *
     * A bare MediaSession, which publishes state and accepts transport
     * commands for as long as the app is running. When the viewer has turned
     * on Background audio, [BackgroundPlaybackService] also holds it, which is
     * what keeps playback alive with a notification once the app is in the
     * background; with the setting off, nothing runs in the background.
     *
     * Guarded, and deliberately so. A session that cannot be built — a
     * duplicate id after a fast rebuild, a manufacturer's media stack in an odd
     * state — must never be the reason a stream does not play. Nothing here is
     * on the path to a picture.
     */
    private var sessionRef: androidx.media3.session.MediaSession? = null

    private fun attachMediaSession(engine: PlayerEngine) {
        runCatching {
            sessionRef = androidx.media3.session.MediaSession.Builder(app, engine.player)
                // Distinct per engine: PlaybackSession rebuilds the engine when
                // the stream kind changes, and two sessions sharing an id throw.
                .setId("enktel-" + System.nanoTime())
                .build()
        }
        BackgroundPlaybackService.sync(app, sessionRef, backgroundAudio)
    }
}
