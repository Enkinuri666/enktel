package tv.enktel.app.ui.live

import tv.enktel.app.ui.components.frostedGlass
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Bedtime
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ClosedCaption
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Insights
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.Replay5
import androidx.compose.material.icons.rounded.Sensors
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.Stop
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.focus.onFocusChanged
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_SURFACE_VIEW
import androidx.navigation.NavHostController
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.data.TimeFormat
import tv.enktel.app.data.db.Category
import tv.enktel.app.data.db.Channel
import tv.enktel.app.data.db.Profile
import tv.enktel.app.data.repo.ChannelFilters
import tv.enktel.app.data.repo.NowNext
import tv.enktel.app.data.xtream.XtreamClient
import tv.enktel.app.ui.components.glassSurface
import tv.enktel.app.util.Pin
import tv.enktel.app.util.UnlockSession
import tv.enktel.app.dvr.RecordScheduler
import tv.enktel.app.player.PlayerEngine
import tv.enktel.app.player.StreamStats
import tv.enktel.app.player.TrackChoice
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.input.pointer.pointerInput
import tv.enktel.app.ui.player.AspectMode
import tv.enktel.app.ui.player.SubtitleOverlay
import tv.enktel.app.ui.components.Badge
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.ProgressBarThin
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelSurface
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.components.tvRailFocus
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.ClickableSurfaceDefaults
import tv.enktel.app.ui.components.tvGridFocus
import tv.enktel.app.ui.theme.EnktelBorder
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelType

private fun hhmm(ms: Long): String = TimeFormat.format("HH:mm", ms)


/** Said when Android will not start the recorder — it happens, and "Recording…" would be a lie. */
private const val RECORD_REFUSED = "Couldn't start recording. Try again in a moment."

@UnstableApi
@Composable
fun LivePlayerScreen(graph: AppGraph, nav: NavHostController, initialChannelKey: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()

    val profile by produceState<Profile?>(initialValue = null) { value = graph.playlists.activeProfile() }
    val p = profile ?: return

    val bufferProfileRaw by graph.settings.bufferProfile.collectAsStateWithLifecycle(initialValue = "balanced")
    // Auto-mode: let NetworkClass pick the profile based on the active
    // network (WIRED → large, WIFI → balanced, MOBILE → large for resilience).
    val bufferProfile = if (bufferProfileRaw == "auto")
        tv.enktel.app.data.net.NetworkClass.suggestedBufferProfile
    else bufferProfileRaw
    val streamFormat by graph.settings.streamFormat.collectAsStateWithLifecycle(initialValue = "hls")
    val relayPlayback by graph.settings.relayPlayback.collectAsStateWithLifecycle(initialValue = false)
    // Blank means the built-in endpoint. A viewer who runs their own — the
    // answer for a country this project cannot deploy into — points it here.
    val relayBase by graph.settings.relayBase.collectAsStateWithLifecycle(initialValue = "")
    val hudAutoHideSec by graph.settings.hudAutoHideSec.collectAsStateWithLifecycle(initialValue = 8)
    val decoderMode by graph.settings.decoderMode.collectAsStateWithLifecycle(initialValue = "hwplus")
    val minBufferMsRaw by graph.settings.minBufferMs.collectAsStateWithLifecycle(initialValue = 0)
    val companionMode by graph.settings.companionMode.collectAsStateWithLifecycle(initialValue = false)
    // v1.26.0 — Streaming Companion Mode raises the min-buffer floor to
    // 30 s and pins the top bitrate so Discord viewers don't see quality
    // flapping or micro-stalls during a screen-share.
    val minBufferMs = if (companionMode) maxOf(minBufferMsRaw, 30_000) else minBufferMsRaw
    val dialogueBoost by graph.settings.dialogueBoost.collectAsStateWithLifecycle(initialValue = "off")
    val subScalePct by graph.settings.subScalePct.collectAsStateWithLifecycle(initialValue = 100)
    val subColor by graph.settings.subColor.collectAsStateWithLifecycle(initialValue = "white")
    val subEdge by graph.settings.subEdge.collectAsStateWithLifecycle(initialValue = "outline")
    val subBgAlpha by graph.settings.subBgAlpha.collectAsStateWithLifecycle(initialValue = 0)

    // v1.38.0 — the engine belongs to the process, not to this screen, so
    // navigating away can dock the stream into the mini window instead of
    // tearing it down. See PlaybackSession.
    val session = graph.playback
    // live = true: this screen's buffering has to stay near the live edge.
    // Time-shift on this same screen plays an archive URL through the same
    // engine and keeps the live window — a catch-up stream comes off the same
    // provider with the same segment retention, so the live shape is the safe
    // one there too.
    val engine = session.engine(live = true)
    // Coming back from the dock means this screen is re-mounting on top of a
    // stream that is already running. `expand()` flips the session out of
    // docked mode so the mini window gets out of the way.
    LaunchedEffect(Unit) { session.expand() }
    val zapPreloader = remember(p.id) { tv.enktel.app.player.ZapPreloader(graph.streamHttp) }
    /** Which way the last zap went: +1 up, -1 down, 0 before any zap. */
    var lastZapDirection by remember(p.id) { mutableIntStateOf(0) }
    DisposableEffect(zapPreloader) { onDispose { zapPreloader.cancel() } }
    val ctxForRefresh = androidx.compose.ui.platform.LocalContext.current
    androidx.compose.runtime.LaunchedEffect(engine) {
        engine.videoFrameRate.collect { fps ->
            if (fps > 0f) {
                (ctxForRefresh as? android.app.Activity)?.let {
                    tv.enktel.app.player.RefreshRateMatcher.match(it, fps)
                }
            }
        }
    }
    // Leaving this screen ends playback — unless we deliberately docked, which
    // is the one case where audio without a fullscreen player is legitimate
    // (the mini window is on screen and can be closed from there).
    //
    // Stated as an explicit rule rather than left to fall out of composable
    // lifetimes: an engine nobody can see is exactly the defect shipped in
    // v1.35.1, and hoisting the engine out of the screen removes the automatic
    // teardown that used to mask it.
    //
    // Gated on still owning the session, for the same reason the VOD player is:
    // when one player screen replaces another, Compose mounts the incoming one
    // first, so an unconditional stop() here would release the engine the new
    // screen is already playing on. See PlaybackClaims.
    val claim = remember { session.claim() }
    DisposableEffect(Unit) {
        onDispose {
            if (session.mode.value != tv.enktel.app.player.PlaybackSession.Mode.DOCKED) {
                if (session.stopIfOwner(claim)) {
                    (ctxForRefresh as? android.app.Activity)?.let {
                        tv.enktel.app.player.RefreshRateMatcher.reset(it)
                    }
                }
            }
        }
    }

    val channels by remember(p.id) { graph.content.channels(p.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val categories by remember(p.id) { graph.content.categories(p.id, "live") }.collectAsStateWithLifecycle(initialValue = emptyList())

    var current by remember { mutableStateOf<Channel?>(null) }
    // Previous channel for STB-style "last channel" swap. Written when a new
    // channel is tuned, so a one-press swap returns whichever stream was on
    // before — the common remote dance of flipping between two matches on
    // different networks without walking the whole channel list.
    var prevChannel by remember { mutableStateOf<Channel?>(null) }
    var nowNext by remember { mutableStateOf(NowNext(null, null)) }
    // Deliberately not collected here.
    //
    // push() rewrites StreamStats once a second — bandwidth and buffer depth
    // change every time — so collecting it in this scope recomposed the entire
    // live screen every second for the whole of playback. Every consumer of it
    // is behind `showStats` or `showInfo`, so the flow is handed down and
    // collected inside them: with no overlay up, nothing collects and nothing
    // recomposes.
    val playError by engine.error.collectAsStateWithLifecycle()

    // Overlay state
    var showInfo by remember { mutableStateOf(true) }
    var showChannels by remember { mutableStateOf(false) }
    var showQuickMenu by remember { mutableStateOf(false) }
    var showStats by remember { mutableStateOf(false) }
    // Controls lock: a one-tap "my pocket keeps changing the channel" guard. An
    // overlay swallows every touch and the key handler ignores the remote, so
    // nothing but the unlock button does anything until it is cleared.
    var locked by remember { mutableStateOf(false) }
    var showUnlock by remember { mutableStateOf(false) }
    var trackMenu by remember { mutableStateOf("") } // "" | audio | subs
    var aspect by remember { mutableStateOf(AspectMode.FIT) }
    // Remember the Fit/Stretch/Zoom choice across channels and sessions, instead
    // of snapping back to Fit on every tune. Load once, then persist each change.
    var aspectLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        aspect = AspectMode.fromName(graph.settings.liveAspectModeNow()); aspectLoaded = true
    }
    LaunchedEffect(aspect, aspectLoaded) {
        if (aspectLoaded) graph.settings.setLiveAspectMode(aspect.name)
    }
    var numberBuffer by remember { mutableStateOf("") }
    var recordingId by remember { mutableLongStateOf(0L) }
    var isFav by remember { mutableStateOf(false) }
    var infoTick by remember { mutableIntStateOf(0) }
    // Time-shift: 0 = watching live, otherwise the archive timestamp playback started from.
    var shiftedFrom by remember { mutableLongStateOf(0L) }
    var sleepUntil by remember { mutableLongStateOf(0L) }
    var pinPrompt by remember { mutableStateOf(false) }
    var pendingCategory by remember { mutableStateOf<String?>(null) }
    val toaster = tv.enktel.app.ui.components.LocalToaster.current
    val pinHash by graph.settings.parentalPinHash.collectAsStateWithLifecycle(initialValue = "")
    val lockedCats by graph.settings.lockedCategories.collectAsStateWithLifecycle(initialValue = emptySet())
    val hiddenChannels by graph.settings.hiddenChannels.collectAsStateWithLifecycle(initialValue = emptySet())

    /**
     * Whether [ch] sits in a PIN-locked category that has not been unlocked
     * this session. The channel list always asked; channel up/down, number
     * entry and voice did not, so a child holding CH+ walked straight into a
     * locked category.
     */
    fun isLockedChannel(ch: Channel): Boolean =
        pinHash.isNotBlank() && !UnlockSession.unlocked && "live:${ch.categoryId}" in lockedCats

    // The one pending "start the stream after the panel lets go" job. Holding
    // CH+ on a one-connection line used to queue a start per press, so every
    // channel passed on the way opened a session of its own and the panel
    // refused or kicked the line. Only the last channel asked for opens now.
    val pendingStart = remember { java.util.concurrent.atomic.AtomicReference<kotlinx.coroutines.Job?>(null) }

    val anyOverlay = showChannels || showQuickMenu || trackMenu.isNotEmpty() || pinPrompt

    /** Keeps the dock's label in step with whatever is actually tuned. */
    fun publishNowPlaying(ch: Channel, programme: String) {
        session.setNowPlaying(
            tv.enktel.app.player.PlaybackSession.NowPlaying(
                kind = tv.enktel.app.player.PlaybackSession.Kind.LIVE,
                contentId = ch.key,
                title = ch.name,
                subtitle = programme,
                logo = ch.logo,
                returnRoute = "live?ch=${ch.key}",
            )
        )
    }

    fun tune(ch: Channel) {
        // Record the stream the viewer is leaving — but only when actually
        // switching away from a real previous one, so a re-tune of the same
        // channel (a retry, say) does not overwrite the swap target with
        // itself.
        current?.takeIf { it.key != ch.key }?.let { prevChannel = it }
        current = ch
        showChannels = false
        showInfo = true
        infoTick++
        shiftedFrom = 0L
        publishNowPlaying(ch, "")
        // Universal URL resolver: try the preferred format first, then walk
        // the fallback chain (other format, extensionless, legacy no-/live/
        // shape) if the panel rejects the primary candidate.  Covers the
        // wide variance in how Xtream-compatible panels actually serve a
        // stream behind the same API.
        // Shape variants first, then other hosts entirely.
        //
        // StreamUrlResolver produces different *spellings* of the same stream —
        // HLS, raw TS, extensionless, the legacy no-/live/ layout — which is
        // what a panel that serves one shape and 404s the rest needs. None of
        // that helps when the host itself refuses this country or has gone
        // down: every spelling points at the same machine. The alternates are
        // different machines carrying the same channel, so they go last, once
        // asking this one differently has been exhausted.
        val shapes = tv.enktel.app.data.xtream.StreamUrlResolver.forChannel(
            p, ch, preferHls = streamFormat != "ts",
        )
        val candidates = tv.enktel.app.data.net.RelayUrls.wrapAll(
            shapes + tv.enktel.app.data.net.AlternateSources.decode(ch.altUrls),
            base = relayBase.ifBlank { tv.enktel.app.data.net.RelayUrls.DEFAULT_BASE },
            enabled = relayPlayback,
        )
        // Applied before the stream opens, not after: the data source reads the
        // UA when it is created. Blank resets to the app default so one
        // channel's override never leaks onto the next.
        engine.setStreamUserAgent(ch.userAgent)
        val startStream = {
            engine.playCandidates(
                candidates, live = true,
                // Published to the system's transport controls and to whatever
                // asks what is playing. The channel is the stable half; the
                // programme comes from the guide and may not be known yet.
                title = ch.name,
                subtitle = nowNext.now?.title.orEmpty(),
                artworkUrl = ch.logo,
                // What the playlist declared about encryption. Blank for
                // almost everything, and blank is what keeps a stream in the
                // clear from opening a DRM session it does not need.
                drm = tv.enktel.app.data.m3u.DrmInfo(ch.drmScheme, ch.drmLicense),
            )
        }
        if (tv.enktel.app.player.ZapPlan.needsReleaseBeforeAcquire(p.maxConnections)) {
            // On a line that permits one or two sessions there is no room for a
            // channel change's momentary overlap, and the panel resolves the
            // shortfall by refusing the new stream or killing the old one. On a
            // cap of one that is every zap. So let go first, socket included,
            // and give the panel a moment to notice before asking again. See
            // PlayerEngine.releaseStreamAndConnections.
            engine.releaseStreamAndConnections()
            pendingStart.getAndSet(
                scope.launch {
                    kotlinx.coroutines.delay(tv.enktel.app.player.ZapPlan.RELEASE_GRACE_MS)
                    startStream()
                }
            )?.cancel()
        } else {
            pendingStart.getAndSet(null)?.cancel()
            startStream()
        }
        scope.launch {
            graph.settings.setLastChannel(ch.key)
            graph.settings.pushRecentChannel(ch.key)
            nowNext = graph.epg.nowNext(p.id, ch.epgId)
        }
    }

    /** Jump into the channel's archive at [startMs] (restart programme / rewind live TV). */
    fun playShifted(startMs: Long) {
        val ch = current ?: return
        if (!tv.enktel.app.data.catchup.CatchupUrls.isSupported(p, ch)) {
            toaster.error("This channel has no catch-up archive")
            return
        }
        // Ask for the window from the requested start to a few hours out, so a
        // restart plays through the end of the programme rather than stopping
        // at "now". Candidates rather than one URL: panels serve the same
        // archive from at least three different paths.
        val now = System.currentTimeMillis()
        val endMs = now + 3 * 60 * 60_000L
        val urls = tv.enktel.app.data.catchup.CatchupUrls.candidates(p, ch, startMs, endMs, now)
        if (urls.isEmpty()) {
            toaster.error("This channel has no catch-up archive")
            return
        }
        engine.playCandidates(urls, live = false)
        shiftedFrom = startMs
        showInfo = true; infoTick++
        toaster.info("Time-shift · ${hhmm(startMs)}")
    }

    fun zap(delta: Int) {
        // Hidden channels and locked categories are stepped over, the same
        // as the channel list leaves them out. The current channel stays in
        // so its position is known.
        val list = channels.filter {
            it.key == current?.key || (it.key !in hiddenChannels && !isLockedChannel(it))
        }
        if (list.isEmpty()) return
        // Which way the viewer is travelling. Somebody who has just pressed
        // channel-up is far likelier to press it again than to reverse, so the
        // next warm-up follows them instead of warming both directions at
        // twice the session cost.
        lastZapDirection = delta
        // Whatever is being warmed is now the wrong guess, or is about to
        // compete with the stream being opened. Either way, stop it.
        zapPreloader.cancel()
        val idx = list.indexOfFirst { it.key == current?.key }
        val next = list[((idx + delta) % list.size + list.size) % list.size]
        tune(next)
    }

    // Re-tune when the stream-format preference changes while a channel is
    // playing. Without this, flipping HLS⇄MPEG-TS in Settings did nothing
    // visible until the next channel change — the resolver's ordering only runs
    // inside tune() — which is exactly the "switching formats makes no
    // difference" report. Skips the first value (the one the channel already
    // opened with) so arriving on the screen does not double-tune.
    var lastFormat by remember { mutableStateOf(streamFormat) }
    LaunchedEffect(streamFormat) {
        if (streamFormat != lastFormat) {
            lastFormat = streamFormat
            current?.let { tune(it) }
        }
    }

    // v1.30.0 — expose channel zap + favorite-toggle to the global
    // hardware-key router in MainActivity.dispatchKeyEvent. Cleared on
    // dispose so keys pass through to the OS when the live screen exits.
    DisposableEffect(Unit) {
        tv.enktel.app.voice.ActivePlayerRef.channelZapHandler = { delta -> zap(delta) }
        tv.enktel.app.voice.ActivePlayerRef.toggleFavHandler = {
            val ch = current
            if (ch != null) scope.launch { graph.content.toggleFavorite(p.id, "live", ch.streamId) }
        }
        onDispose {
            tv.enktel.app.voice.ActivePlayerRef.channelZapHandler = null
            tv.enktel.app.voice.ActivePlayerRef.toggleFavHandler = null
        }
    }

    // Rapid-zapping latency hider: open a second connection to the channel the
    // viewer is most likely to select next, so the handshake is already paid
    // for when they press the button. See ZapPreloader and ZapPlan.
    LaunchedEffect(current?.key, channels, lastZapDirection) {
        // Only where the line has room to hold it.
        //
        // A request to a stream URL is a session on an Xtream panel, and a zap
        // already overlaps two of them — the outgoing stream has not always let
        // go by the time the incoming one opens. So warming needs a cap of
        // three, not two. The previous rule excluded only single-connection
        // lines, which left a two-connection line warming *two* neighbours:
        // three sessions against a cap of two before the viewer touched
        // anything. Panels answer that by dropping the session in progress,
        // and that presents as the stream cutting out while they sit still.
        //
        // 0 means the panel did not say — every M3U line and plenty of Xtream
        // panels report nothing — so the benefit of the doubt goes to warming.
        if (!tv.enktel.app.player.ZapPlan.shouldWarm(p.maxConnections)) return@LaunchedEffect
        val list = channels
        val cur = current
        if (list.isEmpty() || cur == null) return@LaunchedEffect
        val idx = list.indexOfFirst { it.key == cur.key }
        val target = tv.enktel.app.player.ZapPlan.target(list.size, idx, lastZapDirection)
            ?: return@LaunchedEffect
        val url = tv.enktel.app.data.xtream.StreamUrlResolver
            .forChannel(p, list[target], preferHls = streamFormat != "ts")
            .firstOrNull() ?: return@LaunchedEffect
        zapPreloader.warm(this, listOf(url))
    }

    // Initial tune
    LaunchedEffect(channels, p.id) {
        if (current != null || channels.isEmpty()) return@LaunchedEffect
        val lastKey = graph.settings.lastChannel.first()
        // What the session is already playing, if anything. Expanding the dock
        // re-mounts this screen on top of a running stream; re-tuning it would
        // make the programme re-buffer from scratch every time the user came
        // back from checking a download.
        val running = session.now.value
            ?.takeIf {
                it.kind == tv.enktel.app.player.PlaybackSession.Kind.LIVE &&
                    session.isLoaded(it.contentId)
            }
            ?.contentId
        val target = channels.firstOrNull { it.key == initialChannelKey }
            ?: channels.firstOrNull { it.key == running }
            ?: channels.firstOrNull { it.key == lastKey }
            ?: channels.first()
        if (target.key == running) {
            current = target
            nowNext = graph.epg.nowNext(p.id, target.epgId)
            publishNowPlaying(target, nowNext.now?.title.orEmpty())
        } else {
            tune(target)
        }
    }

    // Favorite state
    LaunchedEffect(current?.key) {
        val ch = current ?: return@LaunchedEffect
        graph.content.isFavoriteFlow(p.id, "live", ch.streamId).collect { isFav = it }
    }

    // Presence: keep the tracker in sync with the currently-tuned channel +
    // now-playing EPG program.
    LaunchedEffect(current?.key, nowNext.now?.title) {
        val ch = current ?: return@LaunchedEffect
        publishNowPlaying(ch, nowNext.now?.title.orEmpty())
        tv.enktel.app.data.net.PresenceTracker.setLive(
            channelName = ch.name,
            channelLogo = ch.logo,
            programTitle = nowNext.now?.title,
            programEndMs = nowNext.now?.endMs ?: 0L,
        )
    }

    // Auto-hide info bar — honours the user's setting. 0 = never fade
    // (stays until the user dismisses with Back / Up), otherwise the
    // configured seconds elapse before the overlay vanishes.
    LaunchedEffect(infoTick, anyOverlay, hudAutoHideSec) {
        if (showInfo && !anyOverlay && hudAutoHideSec > 0) {
            delay(hudAutoHideSec * 1000L)
            showInfo = false
        }
    }

    // Periodic refresh of stats + EPG progress
    LaunchedEffect(current?.key) {
        while (true) {
            engine.push()
            val ch = current
            if (ch != null && (nowNext.now?.endMs ?: Long.MAX_VALUE) < System.currentTimeMillis()) {
                nowNext = graph.epg.nowNext(p.id, ch.epgId)
            }
            delay(1000)
        }
    }

    // Sleep timer
    LaunchedEffect(sleepUntil) {
        if (sleepUntil <= 0) return@LaunchedEffect
        delay((sleepUntil - System.currentTimeMillis()).coerceAtLeast(0))
        if (sleepUntil > 0) {
            engine.player.pause()
            nav.popBackStack()
        }
    }

    // Number zapping
    LaunchedEffect(numberBuffer) {
        if (numberBuffer.isEmpty()) return@LaunchedEffect
        delay(1600)
        val num = numberBuffer.toIntOrNull()
        numberBuffer = ""
        if (num != null) {
            graph.content.channelByNum(p.id, num)?.let { ch ->
                if (isLockedChannel(ch)) {
                    pendingCategory = ch.categoryId
                    pinPrompt = true
                } else {
                    tune(ch)
                }
            }
        }
    }

    /**
     * Shrink to the mini window and open [route], so playback keeps running
     * while the rest of the app is used.
     *
     * Docking before navigating is load-bearing: the dispose handler above
     * reads the session mode to decide whether leaving means "stop", so the
     * flip has to happen first or the stream dies on the way out.
     */
    fun dockAndBrowse(route: String) {
        if (!session.dock()) { nav.navigate(route) { launchSingleTop = true }; return }
        showChannels = false
        showQuickMenu = false
        trackMenu = ""
        nav.navigate(route) { launchSingleTop = true }
    }

    val backAction by graph.settings.backAction.collectAsStateWithLifecycle(initialValue = "exit")
    BackHandler {
        when {
            // The PIN box sits on top of everything, so Back closes it first.
            // It used to close the channel list underneath and leave the PIN
            // box on screen, then leave the player with it still showing.
            pinPrompt -> { pinPrompt = false; pendingCategory = null }
            // Locked against pocket presses: Back only shows how to unlock.
            locked -> showUnlock = true
            trackMenu.isNotEmpty() -> trackMenu = ""
            showQuickMenu -> showQuickMenu = false
            showChannels -> showChannels = false
            showInfo -> showInfo = false
            backAction == "pip" -> {
                val entered = (context as? android.app.Activity)?.let { tv.enktel.app.player.PictureInPicture.enter(it) } ?: false
                if (!entered) nav.popBackStack()
            }
            // v1.38.0 — this used to jump to the guide and drop playback on the
            // floor. It now docks, so Back gets you out of the player without
            // getting you out of the programme.
            backAction == "dock" -> dockAndBrowse("guide")
            else -> nav.popBackStack()
        }
    }

    val rootFocus = remember { FocusRequester() }
    // runCatching, like every other focus request in the app: requestFocus()
    // throws when its target is not on screen at that instant, and "the
    // player did not take focus this once" is not worth the player.
    LaunchedEffect(anyOverlay) { if (!anyOverlay) runCatching { rootFocus.requestFocus() } }

    // Vertical-swipe volume + brightness state. Left half of the screen tunes
    // brightness, right half tunes volume — the standard modern-player convention
    // (YouTube, VLC, MX Player). The little `gestureLevel` triple carries the
    // label, the 0-1 fraction, and whether it's brightness so the on-screen
    // indicator can render either flavour from the same slot.
    var gestureLevel by remember { mutableStateOf<Triple<String, Float, Boolean>?>(null) }
    LaunchedEffect(gestureLevel) {
        if (gestureLevel != null) { delay(900); gestureLevel = null }
    }
    var dragBrightness by remember { mutableStateOf(true) }
    var boxWidthPx by remember { mutableFloatStateOf(1f) }
    var boxHeightPx by remember { mutableFloatStateOf(1f) }
    // Snapshot at drag-start + accumulated Y delta lets us set an absolute target
    // on each drag event. Per-event nudging via adjustVolume() got truncated to
    // zero by Android's integer-quantised stream volume API (typically 0-15
    // steps), so short drags did nothing — this is the same start-snapshot
    // pattern PlayerGestureLayer already uses.
    var dragStartVolume by remember { mutableFloatStateOf(0f) }
    var dragStartBrightness by remember { mutableFloatStateOf(0.5f) }
    var accumulatedFraction by remember { mutableFloatStateOf(0f) }
    // While locked, a touch or a key press flashes the unlock button for a few
    // seconds and then hides it again, so the screen stays clean.
    LaunchedEffect(showUnlock) { if (showUnlock) { delay(2500); showUnlock = false } }

    Box(
        Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(Unit) {
                detectVerticalDragGestures(
                    onDragStart = { off ->
                        boxWidthPx = size.width.toFloat().coerceAtLeast(1f)
                        boxHeightPx = size.height.toFloat().coerceAtLeast(1f)
                        dragBrightness = off.x < boxWidthPx / 2f
                        accumulatedFraction = 0f
                        dragStartVolume = tv.enktel.app.player.PlayerGestures.currentVolumeFraction(context)
                        dragStartBrightness = (context as? android.app.Activity)
                            ?.let { tv.enktel.app.player.PlayerGestures.currentBrightness(it) } ?: 0.5f
                    },
                    onVerticalDrag = { _, dy ->
                        // 1.5x multiplier so a modest thumb swipe covers the full range —
                        // matches MX Player / VLC on Android.
                        accumulatedFraction += -dy / boxHeightPx * 1.5f
                        if (dragBrightness) {
                            (context as? android.app.Activity)?.let { act ->
                                val target = (dragStartBrightness + accumulatedFraction).coerceIn(0.05f, 1f)
                                val next = tv.enktel.app.player.PlayerGestures.setBrightness(act, target)
                                gestureLevel = Triple("☀ Brightness", next, true)
                            }
                        } else {
                            val target = (dragStartVolume + accumulatedFraction).coerceIn(0f, 1f)
                            val next = tv.enktel.app.player.PlayerGestures.setVolumeFraction(context, target)
                            gestureLevel = Triple("🔊 Volume", next, false)
                        }
                    },
                )
            }
            .focusRequester(rootFocus)
            .focusable()
            // Touchscreen support: tap shows the info bar, long-press opens the channel list.
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { showInfo = true; infoTick++ },
                    onLongPress = { showChannels = true },
                )
            }
            .onPreviewKeyEvent { ev ->
                if (ev.type != KeyEventType.KeyDown || anyOverlay) return@onPreviewKeyEvent false
                // Locked: swallow the remote and just flash the unlock button.
                if (locked) { showUnlock = true; return@onPreviewKeyEvent true }
                when (ev.key.nativeKeyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_UP, AndroidKeyEvent.KEYCODE_CHANNEL_UP -> { zap(1); true }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN, AndroidKeyEvent.KEYCODE_CHANNEL_DOWN -> { zap(-1); true }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER -> {
                        if (showInfo) showChannels = true else { showInfo = true; infoTick++ }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> { showChannels = true; true }
                    // STB-style previous-channel swap. KEYCODE_LAST_CHANNEL
                    // (229) is on most remotes; the red PROG key stands in
                    // for the many handsets that don't carry it.
                    AndroidKeyEvent.KEYCODE_LAST_CHANNEL,
                    AndroidKeyEvent.KEYCODE_PROG_RED -> {
                        prevChannel?.let { tune(it) }
                        true
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT, AndroidKeyEvent.KEYCODE_MENU -> { showQuickMenu = true; true }
                    AndroidKeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                        if (engine.player.isPlaying) engine.player.pause() else engine.player.play(); true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_REWIND -> {
                        // Rewind on live = jump into the archive 5 minutes back (if supported).
                        if (shiftedFrom > 0) engine.player.seekBack()
                        else playShifted(System.currentTimeMillis() - 5 * 60_000)
                        true
                    }
                    AndroidKeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (shiftedFrom > 0) engine.player.seekForward()
                        true
                    }
                    in AndroidKeyEvent.KEYCODE_0..AndroidKeyEvent.KEYCODE_9 -> {
                        numberBuffer += ('0' + (ev.key.nativeKeyCode - AndroidKeyEvent.KEYCODE_0))
                        showInfo = true; infoTick++
                        true
                    }
                    else -> false
                }
            },
    ) {
        // SURFACE_VIEW, unlike every other surface in the app.
        //
        // This one is full-bleed, never clipped, never animated and never
        // moved, which is exactly the case a SurfaceView is for: it composites
        // in the display pipeline instead of round-tripping through the GPU as
        // a texture. On a Fire TV Stick that is the difference between a clean
        // first frame on a zap and a visible hitch, and channel-surfing is the
        // single most-repeated interaction in the app.
        //
        // The overlays above it — info bar, channel list, quick menu — are
        // ordinary Compose siblings drawn after it in this Box, so they land on
        // top. A SurfaceView only outranks its siblings when it is asked to
        // z-order itself above the window, which this is not.
        ContentFrame(
            player = engine.player,
            surfaceType = SURFACE_TYPE_SURFACE_VIEW,
            contentScale = aspect.scale,
            keepContentOnReset = true,
            modifier = Modifier.fillMaxSize(),
        )
        // LibVLC fallback: drawn over Media3's surface while the engine has
        // handed this stream off. Media3 is stopped underneath. See VlcFallback.
        val vlcUrl by engine.vlcFallbackUrl.collectAsStateWithLifecycle()
        vlcUrl?.let { url ->
            tv.enktel.app.player.VlcFallbackSurface(
                url = url,
                userAgent = engine.vlcUserAgent,
                onError = { engine.onVlcFailed() },
                modifier = Modifier.fillMaxSize(),
            )
        }

        // Captions, which PlayerView used to draw for free.
        //
        // They were never styled here: the live player fed a PlayerView and let
        // it build its own SubtitleView, so the four caption settings applied
        // on the VOD player did nothing on live TV. Routing through
        // SubtitleOverlay renders them and honours the settings, which is a fix
        // rather than a straight port.
        SubtitleOverlay(
            player = engine.player,
            scalePct = subScalePct,
            color = subColor,
            edge = subEdge,
            bgAlpha = subBgAlpha,
            modifier = Modifier.fillMaxSize(),
        )

        val stillTrying by engine.reconnecting.collectAsStateWithLifecycle()
        if (playError != null) {
            Box(Modifier.align(Alignment.Center)) {
                Column(
                    Modifier.background(EnktelSurface.copy(0.9f), RoundedCornerShape(12.dp)).padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (stillTrying) playError.orEmpty() else "Playback error: $playError",
                        color = if (stillTrying) EnktelText else EnktelLive, fontSize = 14.sp,
                    )
                    Spacer(Modifier.height(10.dp))
                    Text(
                        if (tv.enktel.app.BuildConfig.FLAVOR == "mobile")
                            "Tap ☰ Channels to pick another · long-press video to zap"
                        else "Press OK for channel list · UP/DOWN to zap",
                        color = EnktelTextDim, fontSize = 12.sp,
                    )
                }
            }
        }

        // Branded animated buffering overlay — shows while ExoPlayer is BUFFERING.
        val isBuffering by engine.buffering.collectAsStateWithLifecycle()
        val isReconnecting by engine.reconnecting.collectAsStateWithLifecycle()
        if ((isBuffering || isReconnecting) && playError == null) {
            tv.enktel.app.ui.components.BufferingLoader(
                modifier = Modifier.align(Alignment.Center),
                // A dropped feed being picked back up is a different thing from
                // a slow one, and takes longer — saying so stops it reading as
                // a freeze.
                label = if (isReconnecting) "Reconnecting" else "Buffering",
            )
        }

        if (numberBuffer.isNotEmpty()) {
            Text(
                numberBuffer,
                fontSize = 46.sp,
                fontFamily = tv.enktel.app.ui.theme.EnktelDisplayFamily,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(32.dp)
                    .background(Color.Black.copy(0.55f), RoundedCornerShape(8.dp))
                    .padding(horizontal = 18.dp, vertical = 8.dp),
            )
        }

        if (showStats) {
            val actualContainer by engine.activeContainer.collectAsStateWithLifecycle()
            StatsOverlay(
                engine.stats,
                engine.diagnostics,
                // The container actually playing, not just the setting — they
                // differ whenever the resolver falls back from the chosen format.
                actualContainer.ifBlank { if (streamFormat == "ts") "MPEG-TS" else "HLS" },
                Modifier.align(Alignment.TopStart).padding(24.dp),
            )
        }

        // Volume / brightness on-screen indicator (auto-hides after 900ms).
        gestureLevel?.let { (label, frac, isBright) ->
            Column(
                Modifier
                    .align(Alignment.Center)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.Black.copy(alpha = 0.72f))
                    .padding(horizontal = 22.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(label, color = Color.White.copy(0.9f), fontSize = 12.sp, fontWeight = FontWeight.Black)
                Spacer(Modifier.height(10.dp))
                Box(
                    Modifier
                        .height(90.dp)
                        .width(6.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color.White.copy(alpha = 0.18f)),
                    contentAlignment = Alignment.BottomCenter,
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height((90f * frac.coerceIn(0f, 1f)).dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isBright) EnktelOk else EnktelBlue),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("${(frac * 100).toInt()}%", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }

        // Stream-health chip — only surface it when the info HUD is up (or
        // an overlay is open). It was showing on top of the picture all the
        // time even when quality was fine and users complained about the
        // bubble obstructing content; scoping it to the HUD keeps the
        // diagnostic visible when the user *asks* for it (opens the overlay)
        // without persistently painting over the video.
        if (showInfo || anyOverlay) {
            tv.enktel.app.ui.components.StreamHealthChip(
                modifier = Modifier.align(Alignment.TopStart).padding(
                    start = 16.dp,
                    // Under the phone's top bar rather than on it.
                    top = if (tv.enktel.app.BuildConfig.FLAVOR == "mobile" && showInfo) 84.dp else 16.dp,
                ),
            )
        }

        // InfoBar + action strip are for fullscreen playback only. When the user opens
        // the info + actions they need in that mode.
        // The TV overlay is a full-bleed cinematic layout; mobile keeps the
        // compact glass card, which is the right shape for a phone in
        // landscape where the picture is most of the screen. Both show the
        // same facts.
        if (showInfo && current != null && tv.enktel.app.BuildConfig.FLAVOR != "mobile") {
            LiveInfoOverlay(
                channel = current!!,
                nowNext = nowNext,
                statsFlow = engine.stats,
                playlistName = p.name,
                recording = recordingId != 0L,
                shiftedFrom = shiftedFrom,
                sleepUntil = sleepUntil,
                modifier = Modifier.align(Alignment.BottomCenter),
                // The same actions the ⋯ / MENU quick menu offers, surfaced as
                // the overlay pills from the redesign. "Watch from start" only
                // shows when the channel actually carries a catch-up archive.
                onWatchFromStart = if (tv.enktel.app.data.catchup.CatchupUrls.isSupported(p, current!!)) {
                    {
                        val start = nowNext.now?.startMs
                        if (start != null) playShifted(start)
                        else toaster.error("No EPG data for this programme")
                    }
                } else null,
                onMultiView = { nav.navigate("multi?left=${current?.key.orEmpty()}&right=") },
                onAudioSubtitles = { trackMenu = "audio" },
                onEpg = { nav.navigate("guide") },
            )
        }
        if (showInfo && current != null && tv.enktel.app.BuildConfig.FLAVOR == "mobile") {
            // EnkTel 2 phone controls: what is on at the top, six named
            // buttons at the bottom, everything else behind More. This was a
            // glass card over the lower third of the picture plus a sideways-
            // scrolling strip of thirteen text buttons.
            val shareScope = androidx.compose.runtime.rememberCoroutineScope()
            val discordUrl by graph.settings.discordWebhook.collectAsStateWithLifecycle(initialValue = "")
            val voiceChan by graph.settings.discordVoiceChannel.collectAsStateWithLifecycle(initialValue = "")
            MobileLiveHud(
                channel = current!!,
                nowNext = nowNext,
                statsFlow = engine.stats,
                recording = recordingId != 0L,
                shiftedFrom = shiftedFrom,
                sleepUntil = sleepUntil,
                isFav = isFav,
                shareLabel = if (discordUrl.isNotBlank()) "Share to ${voiceChan.ifBlank { "Discord" }}" else null,
                onMinimise = { dockAndBrowse("guide") },
                onChannels = { showChannels = true },
                onGuide = { nav.navigate("guide") },
                onRecord = {
                    val ch = current!!
                    scope.launch {
                        if (recordingId == 0L) {
                            recordingId = tv.enktel.app.dvr.RecordScheduler.recordNow(
                                context, p.id,
                                title = nowNext.now?.title ?: ch.name,
                                channelName = ch.name,
                                streamUrl = graph.content.liveUrl(p, ch, "ts"),
                            )
                            if (recordingId != 0L) toaster.success("Recording ${ch.name}")
                            else toaster.error(RECORD_REFUSED)
                        } else {
                            tv.enktel.app.dvr.RecordScheduler.cancel(context, recordingId); recordingId = 0L
                            toaster.info("Recording stopped")
                        }
                    }
                },
                onFavourite = {
                    scope.launch { graph.content.toggleFavorite(p.id, "live", current!!.streamId) }
                },
                onTracks = { trackMenu = "audio" },
                onMore = { showQuickMenu = true },
                onCast = {
                    val ok = tv.enktel.app.player.CastToTv.open(context)
                    if (!ok) toaster.error("Cast picker not available on this device")
                },
                onPip = {
                    val ok = (context as? android.app.Activity)?.let { tv.enktel.app.player.PictureInPicture.enter(it) } ?: false
                    if (!ok) toaster.error("Picture-in-Picture not supported here")
                },
                onShare = {
                    val cur = current
                    if (cur != null) {
                        graph.discord.share(
                            shareScope,
                            tv.enktel.app.data.net.DiscordAnnouncer.Kind.Live(
                                channelName = cur.name,
                                logo = cur.logo,
                                programTitle = "",
                            ),
                        )
                        toaster.success("Shared to Discord")
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }

        if (showChannels) {
            ChannelPanel(
                categories = categories,
                channels = channels,
                currentKey = current?.key,
                graph = graph,
                profileId = p.id,
                isCategoryLocked = { catId ->
                    pinHash.isNotBlank() && !UnlockSession.unlocked && "live:$catId" in lockedCats
                },
                onLockedCategory = { catId -> pendingCategory = catId; pinPrompt = true },
                onPick = { tune(it) },
                onClose = { showChannels = false },
            )
        }

        if (pinPrompt) {
            tv.enktel.app.ui.components.PinDialog(
                title = "Locked category — enter PIN",
                onSubmit = { pin ->
                    if (Pin.matches(pin, pinHash)) {
                        UnlockSession.unlocked = true
                        pinPrompt = false
                        toaster.success("Unlocked")
                    } else {
                        toaster.error("Wrong PIN")
                    }
                },
                onDismiss = { pinPrompt = false; pendingCategory = null },
            )
        }

        if (showQuickMenu && current != null) {
            QuickMenu(
                profile = p,
                channel = current!!,
                isFav = isFav,
                recording = recordingId != 0L,
                showStats = showStats,
                shifted = shiftedFrom > 0,
                canShift = tv.enktel.app.data.catchup.CatchupUrls.isSupported(p, current!!),
                sleepUntil = sleepUntil,
                onRestartProgram = {
                    val start = nowNext.now?.startMs
                    if (start != null) { showQuickMenu = false; playShifted(start) }
                    else toaster.error("No EPG data for this programme")
                },
                onRewindLive = {
                    showQuickMenu = false
                    playShifted(if (shiftedFrom > 0) shiftedFrom - 5 * 60_000 else System.currentTimeMillis() - 5 * 60_000)
                },
                onBackToLive = { showQuickMenu = false; current?.let { tune(it) } },
                onSleep = {
                    sleepUntil = when {
                        sleepUntil <= 0 -> System.currentTimeMillis() + 30 * 60_000
                        sleepUntil - System.currentTimeMillis() < 35 * 60_000 -> System.currentTimeMillis() + 60 * 60_000
                        sleepUntil - System.currentTimeMillis() < 65 * 60_000 -> System.currentTimeMillis() + 90 * 60_000
                        sleepUntil - System.currentTimeMillis() < 95 * 60_000 -> System.currentTimeMillis() + 120 * 60_000
                        else -> 0L
                    }
                    toaster.info(
                        if (sleepUntil <= 0) "Sleep timer off"
                        else "Sleep in ${(sleepUntil - System.currentTimeMillis()) / 60_000} min"
                    )
                },
                onVideo = { trackMenu = "video"; showQuickMenu = false },
                onAudio = { trackMenu = "audio"; showQuickMenu = false },
                onSubs = { trackMenu = "subs"; showQuickMenu = false },
                onAspect = {
                    aspect = aspect.next()
                    toaster.info("Aspect: ${aspect.label}")
                },
                onStats = { showStats = !showStats },
                onFavorite = {
                    scope.launch { graph.content.toggleFavorite(p.id, "live", current!!.streamId) }
                },
                onRecord = {
                    val ch = current!!
                    scope.launch {
                        if (recordingId == 0L) {
                            recordingId = RecordScheduler.recordNow(
                                context, p.id,
                                title = nowNext.now?.title ?: ch.name,
                                channelName = ch.name,
                                streamUrl = graph.content.liveUrl(p, ch, "ts"),
                                channelLogo = ch.logo,
                            )
                            if (recordingId != 0L) toaster.success("Recording ${ch.name}")
                            else toaster.error(RECORD_REFUSED)
                        } else {
                            RecordScheduler.cancel(context, recordingId)
                            recordingId = 0L
                            toaster.info("Recording stopped")
                        }
                    }
                },
                onCatchup = {
                    showQuickMenu = false
                    nav.navigate("catchup/${current!!.key}")
                },
                onGuide = { showQuickMenu = false; nav.navigate("guide") },
                onSettings = {
                    showQuickMenu = false
                    // Dock rather than stop: leaving the player to change a
                    // setting should not end the programme.
                    graph.playback.dock()
                    nav.navigate("settings")
                },
                onPip = {
                    showQuickMenu = false
                    val ok = (context as? android.app.Activity)?.let { tv.enktel.app.player.PictureInPicture.enter(it) } ?: false
                    if (!ok) toaster.info("Picture-in-Picture not supported here")
                },
                onMultiView = {
                    showQuickMenu = false
                    nav.navigate("multi?left=${current?.key.orEmpty()}&right=")
                },
                onLock = { showQuickMenu = false; locked = true; showUnlock = true },
                onClose = { showQuickMenu = false },
            )
        }

        if (trackMenu.isNotEmpty()) {
            val type = when (trackMenu) {
                "audio" -> C.TRACK_TYPE_AUDIO
                "video" -> C.TRACK_TYPE_VIDEO
                else -> C.TRACK_TYPE_TEXT
            }
            val title = when (trackMenu) {
                "audio" -> "Audio Track"
                "video" -> "Video Quality"
                else -> "Subtitles"
            }
            val tracks = engine.tracksOf(type)
            val auto = engine.isQualityAuto
            TrackPicker(
                title = title,
                // Video: "Auto" resets to adaptive; Subs: "Off" disables text
                // rendering; Audio: no off option (a track must be selected).
                allowOff = trackMenu == "subs" || trackMenu == "video",
                offLabel = if (trackMenu == "video") {
                    tv.enktel.app.player.VideoQuality.autoLabel(auto, engine.stats.value.height, tracks.size)
                } else {
                    "Off"
                },
                offSelected = if (trackMenu == "video") auto else tracks.none { it.selected },
                note = if (trackMenu == "video") {
                    tv.enktel.app.player.VideoQuality.note(tracks.size, engine.activeContainer.value)
                } else {
                    null
                },
                tracks = if (trackMenu == "video") tv.enktel.app.player.VideoQuality.rows(tracks, auto) else tracks,
                onPick = { choice ->
                    engine.selectTrack(type, choice)
                    toaster.info(
                        when (type) {
                            C.TRACK_TYPE_VIDEO -> "Quality · ${choice?.name ?: "Auto"}"
                            C.TRACK_TYPE_AUDIO -> "Audio · ${choice?.name ?: "Off"}"
                            else -> "Subtitles · ${choice?.name ?: "Off"}"
                        },
                    )
                    trackMenu = ""
                },
                onClose = { trackMenu = "" },
            )
        }

        // Controls lock sits above everything and captures every touch, so no
        // underlying gesture fires; a tap reveals the unlock button.
        if (locked) {
            LockOverlay(
                showUnlock = showUnlock,
                onReveal = { showUnlock = true },
                onUnlock = { locked = false; showUnlock = false },
            )
        }
    }
}

/**
 * Full-screen touch guard for the controls lock. It consumes taps so nothing
 * beneath it reacts; the first tap flashes an unlock button, a tap on that
 * clears the lock.
 */
@Composable
private fun LockOverlay(
    showUnlock: Boolean,
    onReveal: () -> Unit,
    onUnlock: () -> Unit,
) {
    androidx.compose.foundation.layout.Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { onReveal() } },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.animation.AnimatedVisibility(
            visible = showUnlock,
            enter = androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.fadeOut(),
        ) {
            androidx.compose.foundation.layout.Row(
                Modifier
                    .clip(RoundedCornerShape(24.dp))
                    .background(Color.Black.copy(alpha = 0.6f))
                    .pointerInput(Unit) { detectTapGestures { onUnlock() } }
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                androidx.tv.material3.Icon(
                    androidx.compose.material.icons.Icons.Rounded.LockOpen,
                    contentDescription = "Unlock controls",
                    tint = Color.White,
                    modifier = Modifier.size(22.dp),
                )
                androidx.tv.material3.Text(
                    "Tap to unlock",
                    color = Color.White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

/**
 * The live player's controls on a phone.
 *
 * Top: a button to shrink the picture into the mini player and keep browsing,
 * the channel and what is on, and Cast and picture-in-picture. Bottom: how far
 * through the programme is and what follows, then six named buttons. The rest
 * (quality, aspect, sleep timer, restart, multi-view, lock and so on) is the
 * quick menu behind More, which already held all of it.
 *
 * Both halves sit on a fade to black rather than a card, so the picture runs
 * edge to edge under them.
 */
@Composable
private fun MobileLiveHud(
    channel: Channel,
    nowNext: NowNext,
    statsFlow: kotlinx.coroutines.flow.StateFlow<StreamStats>,
    recording: Boolean,
    shiftedFrom: Long,
    sleepUntil: Long,
    isFav: Boolean,
    shareLabel: String?,
    onMinimise: () -> Unit,
    onChannels: () -> Unit,
    onGuide: () -> Unit,
    onRecord: () -> Unit,
    onFavourite: () -> Unit,
    onTracks: () -> Unit,
    onMore: () -> Unit,
    onCast: () -> Unit,
    onPip: () -> Unit,
    onShare: () -> Unit,
    modifier: Modifier,
) {
    // Collected here: this only exists while the controls are up, so a
    // per-second stats emission cannot reach the whole player.
    val stats by statsFlow.collectAsStateWithLifecycle()
    val now = nowNext.now
    val next = nowNext.next
    val clock = System.currentTimeMillis()
    Box(modifier) {
        Column(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.78f), Color.Transparent)))
                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 28.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                tv.enktel.app.ui.ds.EnkIconButton(
                    Icons.Rounded.KeyboardArrowDown,
                    contentDescription = "Keep watching while you browse",
                    onClick = onMinimise,
                    size = 40.dp,
                    tint = Color.White,
                    container = Color.White.copy(alpha = 0.14f),
                )
                Spacer(Modifier.width(10.dp))
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Color(0xFF0D0D12)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (channel.logo.isNotBlank()) {
                        AsyncImage(model = channel.logo, contentDescription = null, modifier = Modifier.fillMaxSize().padding(4.dp))
                    } else {
                        tv.enktel.app.ui.components.Monogram(channel.name)
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (channel.num > 0) {
                            Text("${channel.num}", color = Color.White.copy(alpha = 0.7f), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        }
                        Text(
                            tv.enktel.app.data.repo.ChannelFilters.displayName(channel.name),
                            color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Text(
                        now?.title ?: "No guide for this channel",
                        color = Color.White.copy(alpha = 0.78f), fontSize = 13.sp,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
                if (shareLabel != null) {
                    tv.enktel.app.ui.ds.EnkIconButton(
                        Icons.Rounded.Headphones, contentDescription = shareLabel, onClick = onShare,
                        size = 40.dp, tint = Color.White, container = Color.Transparent,
                    )
                }
                tv.enktel.app.ui.ds.EnkIconButton(
                    Icons.Rounded.Cast, contentDescription = "Cast to a TV", onClick = onCast,
                    size = 40.dp, tint = Color.White, container = Color.Transparent,
                )
                tv.enktel.app.ui.ds.EnkIconButton(
                    Icons.Rounded.PictureInPictureAlt, contentDescription = "Picture in picture", onClick = onPip,
                    size = 40.dp, tint = Color.White, container = Color.Transparent,
                )
            }
            // State, in words: on air, recording, rewound, sleep timer, picture size.
            Row(
                Modifier.padding(start = 50.dp, top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (shiftedFrom > 0) {
                    tv.enktel.app.ui.ds.EnkPill("From ${hhmm(shiftedFrom)}", container = Color.White.copy(alpha = 0.16f), content = Color.White)
                } else {
                    tv.enktel.app.ui.ds.LivePill()
                }
                if (recording) tv.enktel.app.ui.ds.EnkPill("Recording", container = EnktelLive, content = Color.White)
                if (sleepUntil > 0) {
                    tv.enktel.app.ui.ds.EnkPill(
                        "Sleep in ${((sleepUntil - clock) / 60_000).coerceAtLeast(0)} min",
                        container = Color.White.copy(alpha = 0.16f), content = Color.White,
                    )
                }
                if (stats.height > 0) {
                    tv.enktel.app.ui.ds.EnkPill("${stats.height}p", container = Color.White.copy(alpha = 0.16f), content = Color.White)
                }
            }
        }
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.86f))))
                .padding(start = 16.dp, end = 16.dp, top = 40.dp, bottom = 14.dp),
        ) {
            if (now != null) {
                val frac = ((clock - now.startMs).toFloat() / (now.endMs - now.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(hhmm(now.startMs), color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.width(10.dp))
                    tv.enktel.app.ui.ds.EnkProgress(frac, Modifier.weight(1f))
                    Spacer(Modifier.width(10.dp))
                    Text(hhmm(now.endMs), color = Color.White.copy(alpha = 0.8f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Spacer(Modifier.height(6.dp))
                val minsLeft = ((now.endMs - clock) / 60_000).coerceAtLeast(0)
                Text(
                    buildString {
                        append("$minsLeft min left")
                        if (next != null) append("  ·  Next at ${hhmm(next.startMs)}: ${next.title}")
                    },
                    color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp,
                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(14.dp))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                tv.enktel.app.ui.ds.PlayerAction(Icons.AutoMirrored.Rounded.List, "Channels", onChannels)
                tv.enktel.app.ui.ds.PlayerAction(Icons.Rounded.CalendarMonth, "Guide", onGuide)
                tv.enktel.app.ui.ds.PlayerAction(
                    if (recording) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord,
                    if (recording) "Stop" else "Record", onRecord,
                    active = recording, activeColor = EnktelLive,
                )
                tv.enktel.app.ui.ds.PlayerAction(
                    if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                    "Favourite", onFavourite, active = isFav,
                )
                tv.enktel.app.ui.ds.PlayerAction(Icons.Rounded.ClosedCaption, "Sound & subs", onTracks)
                tv.enktel.app.ui.ds.PlayerAction(Icons.Rounded.MoreHoriz, "More", onMore)
            }
        }
    }
}

@Composable
private fun StatsOverlay(
    statsFlow: kotlinx.coroutines.flow.StateFlow<StreamStats>,
    diagnosticsFlow: kotlinx.coroutines.flow.StateFlow<tv.enktel.app.player.PlaybackDiagnostics>,
    format: String,
    modifier: Modifier,
) {
    val s by statsFlow.collectAsStateWithLifecycle()
    val d by diagnosticsFlow.collectAsStateWithLifecycle()
    // The frame and the number formats are shared with the films and series
    // overlay (VodStatsOverlay), so the two read as one tool.
    tv.enktel.app.ui.player.StatsPanel(modifier) {
        // Unknown is "—", not "0". Every other row here already said so; frame
        // rate printed the unset value as a number, and "0fps" on a stream that
        // is visibly playing reads as a fault rather than as missing metadata.
        val fps = if (s.frameRate > 0f) "%.0f".format(s.frameRate) + "fps" else "—"
        Text("Resolution  ${s.width}×${s.height} @ $fps", color = Color.White, fontSize = 12.sp)
        Text("Video  ${s.videoCodec.ifBlank { "—" }}  ·  Audio  ${s.audioCodec.ifBlank { "—" }}", color = Color.White, fontSize = 12.sp)
        Text("Bitrate  ${if (s.videoBitrate > 0) "${s.videoBitrate / 1000} kbps" else "—"}", color = Color.White, fontSize = 12.sp)
        Text(
            "Quality  ${tv.enktel.app.player.VideoQuality.describe(d.qualities, d.qualityAuto)}",
            color = Color.White, fontSize = 12.sp,
        )
        // Six figures of kbps is not a readable number. Anything at or above
        // 10 Mbps reads as Mbps, which is how a person would say it.
        val netLabel = tv.enktel.app.player.StatsFormat.bitrate(s.bandwidthEstimate)
        Text("Network  $netLabel est.", color = Color.White, fontSize = 12.sp)
        // The buffer, and — when it is being rebuilt — what is being done
        // about it. A live cushion that is recovering and a connection that is
        // merely slow look identical from a single number, which is how a
        // missing cushion on every raw-TS channel stayed invisible. See
        // LiveBufferPacer.
        val cushion = if (s.rebuildingCushion) {
            "  ·  rebuilding at %.2f×".format(s.playbackSpeed)
        } else {
            ""
        }
        Text(
            "Buffer  ${s.bufferAheadMs / 1000}.${s.bufferAheadMs % 1000 / 100}s ahead$cushion",
            color = if (s.rebuildingCushion) EnktelBlue else Color.White,
            fontSize = 12.sp,
        )
        // How often the channel had to be opened again, and why. Media3 does it
        // without an error, so a channel that kept starting over used to show
        // nothing here at all. See LiveRestarts.
        Text(
            "Restarts  ${tv.enktel.app.player.LiveRestarts.describe(d.restarts)}",
            color = if (d.restarts.recent > 0 && d.restarts.unseen < d.restarts.count) tv.enktel.app.ui.theme.EnktelLive else Color.White,
            fontSize = 12.sp,
        )
        tv.enktel.app.ui.player.WatchdogLine(d.watchdog)
        Text("Dropped frames  ${s.droppedFrames}", color = Color.White, fontSize = 12.sp)
        Text("Decoder  ${s.decoder.ifBlank { "—" }}  ·  ${format.uppercase()}", color = Color.White, fontSize = 12.sp)
        // Network health, surfaced straight from the shared OkHttp
        // interceptor's rolling 60-s window: mean fetch latency and any
        // 403/timeout counts in that window. Answers the "is it the Wi-Fi
        // or the upstream?" question at a glance, without opening the
        // Diagnostics screen. [tv.enktel.app.data.net.StreamHealth].
        val health by tv.enktel.app.data.net.StreamHealth.state.collectAsStateWithLifecycle()
        val latency = if (health.meanLatencyMs > 0) "${health.meanLatencyMs} ms" else "—"
        Text("HTTP latency  $latency (last 60s)", color = Color.White, fontSize = 12.sp)
        if (health.blocked403 > 0 || health.timeouts > 0) {
            Text(
                "HTTP errors  ${health.blocked403}× 403  ·  ${health.timeouts}× timeout",
                color = tv.enktel.app.ui.theme.EnktelLive, fontSize = 12.sp,
            )
            health.lastError?.takeIf { it.isNotBlank() }?.let { err ->
                Text("Last error  $err", color = tv.enktel.app.ui.theme.EnktelTextDim, fontSize = 11.sp)
            }
        }
    }
}

@Composable
private fun ChannelPanel(
    categories: List<Category>,
    channels: List<Channel>,
    currentKey: String?,
    graph: AppGraph,
    profileId: Long,
    isCategoryLocked: (String) -> Boolean = { false },
    onLockedCategory: (String) -> Unit = {},
    onPick: (Channel) -> Unit,
    onClose: () -> Unit,
) {
    var selectedCat by remember { mutableStateOf<String?>(null) }
    // Whatever the highlight is resting on, which is what the EPG pane
    // describes. Distinct from currentKey: that is what is playing.
    var previewed by remember { mutableStateOf<Channel?>(null) }
    val filtered = remember(channels, selectedCat) {
        if (selectedCat == null) channels else channels.filter { it.categoryId == selectedCat }
    }
    val listState = rememberLazyListState()
    LaunchedEffect(filtered) {
        val idx = filtered.indexOfFirst { it.key == currentKey }
        if (idx > 0) listState.scrollToItem(idx)
    }

    // v1.25.0 — the live browser overlay used to eat 210 + 400 = 610 dp of
    // horizontal space (32 % of a 1080p TV, 48 % of 720p). Shrunk to
    // 168 + 320 = 488 dp so the video pane behind the overlay stays
    // meaningfully visible.
    Row(Modifier.fillMaxHeight()) {
        Column(
            Modifier
                .width(168.dp)
                .fillMaxHeight()
                .background(Color.Black.copy(0.80f))
                .padding(vertical = 16.dp),
        ) {
            Text("CATEGORIES", color = EnktelTextDim, fontSize = 11.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 14.dp))
            Spacer(Modifier.height(8.dp))
            LazyColumn {
                item {
                    PanelRow("All channels (${channels.size})", selected = selectedCat == null) { selectedCat = null }
                }
                items(categories, key = { it.key }) { cat ->
                    val locked = isCategoryLocked(cat.categoryId)
                    PanelRow(
                        (if (locked) "🔒 " else "") + cat.name,
                        selected = selectedCat == cat.categoryId,
                    ) {
                        if (locked) onLockedCategory(cat.categoryId) else selectedCat = cat.categoryId
                    }
                }
            }
        }
        Column(
            Modifier
                .width(380.dp)
                .fillMaxHeight()
                .padding(vertical = 20.dp, horizontal = 12.dp)
                .frostedGlass(corner = 24.dp, alpha = 0.80f, overVideo = true)
                .padding(vertical = 14.dp),
        ) {
            Text("QUICK CHANNEL SURF", color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp, modifier = Modifier.padding(horizontal = 16.dp))
            Spacer(Modifier.height(10.dp))
            LazyColumn(state = listState) {
                items(filtered, key = { it.key }) { ch ->
                    ChannelRow(
                        ch, active = ch.key == currentKey, graph = graph, profileId = profileId,
                        onFocused = { previewed = ch },
                    ) { onPick(ch) }
                }
            }
        }
        // The EPG side panel. Browsing a line of several hundred channels off
        // names alone means tuning each one to find out what is on it — and
        // every tune costs a connection slot and a few seconds of buffering.
        // Showing the schedule for whatever the highlight is resting on turns
        // that into reading.
        (previewed ?: filtered.firstOrNull { it.key == currentKey })?.let { ch ->
            ChannelEpgPane(ch, graph, profileId, Modifier.width(360.dp).fillMaxHeight())
        }
    }
}

/**
 * Right-hand detail pane for the channel browser: what is on the highlighted
 * channel now, how far through it is, and what follows it today.
 */
@Composable
private fun ChannelEpgPane(
    channel: Channel,
    graph: AppGraph,
    profileId: Long,
    modifier: Modifier = Modifier,
) {
    var schedule by remember(channel.key) { mutableStateOf<List<tv.enktel.app.data.db.EpgProgram>>(emptyList()) }
    LaunchedEffect(channel.key) {
        if (channel.epgId.isBlank()) { schedule = emptyList(); return@LaunchedEffect }
        val from = System.currentTimeMillis() - 30 * 60_000L
        schedule = runCatching {
            graph.epg.window(profileId, listOf(channel.epgId), from, from + 12 * 3_600_000L)[channel.epgId]
                .orEmpty().sortedBy { it.startMs }
        }.getOrDefault(emptyList())
    }
    val nowMs = System.currentTimeMillis()
    val current = schedule.firstOrNull { it.startMs <= nowMs && it.endMs > nowMs }
    val upcoming = schedule.filter { it.startMs > nowMs }.take(6)

    Column(
        modifier
            .background(Color.Black.copy(0.92f))
            .padding(horizontal = 18.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(8.dp)).background(EnktelSurface),
                contentAlignment = Alignment.Center,
            ) {
                if (channel.logo.isNotBlank()) {
                    AsyncImage(model = channel.logo, contentDescription = null, modifier = Modifier.fillMaxSize().padding(3.dp))
                } else {
                    tv.enktel.app.ui.components.Monogram(channel.name)
                }
            }
            Spacer(Modifier.width(10.dp))
            Text(
                TimeFormat.now("HH:mm"),
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                TimeFormat.now("EEE d MMM"),
                color = EnktelTextDim, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(
            channel.name, color = Color.White, fontSize = 19.sp, fontWeight = FontWeight.Bold,
            maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(10.dp))
        if (current != null) {
            Text(
                "${hhmm(current.startMs)} – ${hhmm(current.endMs)}",
                color = EnktelBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                current.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(8.dp))
            val frac = ((nowMs - current.startMs).toFloat() /
                (current.endMs - current.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
            ProgressBarThin(frac, Modifier.fillMaxWidth())
            if (current.desc.isNotBlank()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    current.desc, color = Color.White.copy(0.72f), fontSize = 12.sp,
                    maxLines = 6, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
            }
        } else {
            Text(
                if (channel.epgId.isBlank()) "No guide data for this channel"
                else "Nothing scheduled right now",
                color = EnktelTextDim, fontSize = 12.sp,
            )
        }
        if (upcoming.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Text("LATER TODAY", color = EnktelTextDim, fontSize = 10.sp, fontWeight = FontWeight.Black, letterSpacing = 1.2.sp)
            Spacer(Modifier.height(6.dp))
            upcoming.forEach { prog ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                    Text(
                        hhmm(prog.startMs), color = EnktelTextDim, fontSize = 11.sp,
                        fontWeight = FontWeight.Bold, modifier = Modifier.width(46.dp),
                    )
                    Text(
                        prog.title, color = Color.White.copy(0.85f), fontSize = 11.sp,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun PanelRow(text: String, selected: Boolean, onClick: () -> Unit) {
    androidx.tv.material3.Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().tapClick(onClick),
        // Square corners and a flat fill made this list the one place in the app
        // that still looked like a plain listview. Same 8 dp radius and the same
        // translucent-fill-plus-ring focus treatment as everything else.
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = if (selected) EnktelBlue.copy(0.25f) else Color.Transparent,
            focusedContainerColor = EnktelBlue.copy(0.32f),
            focusedContentColor = Color.White,
            contentColor = if (selected) Color.White else EnktelTextDim,
        ),
        border = androidx.tv.material3.ClickableSurfaceDefaults.border(
            focusedBorder = androidx.tv.material3.Border(
                border = androidx.compose.foundation.BorderStroke(1.5.dp, EnktelBlue),
                shape = RoundedCornerShape(8.dp),
            ),
        ),
    ) {
        Text(
            text, fontSize = 13.sp, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun ChannelRow(
    ch: Channel,
    active: Boolean,
    graph: AppGraph,
    profileId: Long,
    onFocused: () -> Unit = {},
    onClick: () -> Unit,
) {
    var nowProg by remember(ch.key) { mutableStateOf<tv.enktel.app.data.db.EpgProgram?>(null) }
    LaunchedEffect(ch.key) {
        nowProg = graph.epg.nowNext(profileId, ch.epgId).now
    }
    androidx.tv.material3.Surface(
        onClick = onClick,
        shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = androidx.tv.material3.ClickableSurfaceDefaults.colors(
            containerColor = if (active) Color.White.copy(0.10f) else Color.Transparent,
            focusedContainerColor = Color.White.copy(0.16f),
            focusedContentColor = Color.White,
            contentColor = Color.White,
        ),
        border = androidx.tv.material3.ClickableSurfaceDefaults.border(
            focusedBorder = androidx.tv.material3.Border(
                border = androidx.compose.foundation.BorderStroke(2.dp, EnktelBlue),
                shape = RoundedCornerShape(12.dp),
            ),
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp, vertical = 2.dp)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .tapClick(onClick),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.width(104.dp)) {
                Box(
                    Modifier.fillMaxWidth().height(58.dp).clip(RoundedCornerShape(8.dp))
                        .background(EnktelSurface),
                    contentAlignment = Alignment.Center,
                ) {
                    if (ch.logo.isNotBlank()) {
                        AsyncImage(
                            model = ch.logo, contentDescription = null,
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(6.dp),
                        )
                    } else {
                        tv.enktel.app.ui.components.Monogram(ch.name)
                    }
                    if (ch.num > 0) {
                        Text(
                            "${ch.num}", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.align(Alignment.BottomStart)
                                .background(Color.Black.copy(0.6f), RoundedCornerShape(topEnd = 8.dp))
                                .padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
                nowProg?.let { pr ->
                    val t = System.currentTimeMillis()
                    Spacer(Modifier.height(4.dp))
                    tv.enktel.app.ui.components.FrostProgress(
                        tv.enktel.app.data.epg.NowPlaying.progress(pr.startMs, pr.endMs, t),
                        color = if (active) EnktelBlue else Color(0xFF2DD4BF),
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    ch.name + if (nowProg != null) ":" else "",
                    fontSize = 14.sp, color = EnktelTextDim, maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    nowProg?.title ?: "No listing",
                    fontSize = 16.sp, maxLines = 1,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.SemiBold,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                )
                Text(
                    if (active) "Playing" else "Current",
                    fontSize = 12.sp, color = if (active) EnktelBlue else EnktelTextDim, maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun QuickMenu(
    profile: Profile,
    channel: Channel,
    isFav: Boolean,
    recording: Boolean,
    showStats: Boolean,
    shifted: Boolean,
    canShift: Boolean,
    sleepUntil: Long,
    onRestartProgram: () -> Unit,
    onRewindLive: () -> Unit,
    onBackToLive: () -> Unit,
    onSleep: () -> Unit,
    onVideo: () -> Unit,
    onAudio: () -> Unit,
    onSubs: () -> Unit,
    onAspect: () -> Unit,
    onStats: () -> Unit,
    onFavorite: () -> Unit,
    onRecord: () -> Unit,
    onCatchup: () -> Unit,
    onGuide: () -> Unit,
    onSettings: () -> Unit,
    onPip: () -> Unit,
    onMultiView: () -> Unit,
    onLock: () -> Unit,
    onClose: () -> Unit,
) {
    val sleepLabel = if (sleepUntil <= 0) "Sleep timer: off"
    else "Sleep in ${((sleepUntil - System.currentTimeMillis()) / 60_000).coerceAtLeast(0)} min"

    // On a television this is a strip along the bottom rather than a drawer
    // down the right-hand edge. The drawer covered a third of the picture and
    // stacked fifteen equally-weighted buttons in a column, which on a D-pad
    // means counting presses to reach anything. A strip leaves the programme
    // visible and puts the common actions one left/right move apart.
    //
    // Mobile keeps the drawer: a bottom strip would land on top of the
    // compact info bar and the touch action row that already live there.
    if (tv.enktel.app.BuildConfig.FLAVOR != "mobile") {
        val actions = buildList {
            add(QuickAction(Icons.AutoMirrored.Rounded.List, "Channels", onClose))
            add(QuickAction(Icons.Rounded.CalendarMonth, "TV Guide", onGuide))
            if (shifted) add(QuickAction(Icons.Rounded.Sensors, "Back to live", onBackToLive, active = true))
            if (canShift) {
                add(QuickAction(Icons.Rounded.SkipPrevious, "Restart", onRestartProgram))
                add(QuickAction(Icons.Rounded.Replay5, "Back 5 min", onRewindLive))
            }
            add(QuickAction(if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder, "Favourite", onFavorite, active = isFav))
            add(
                QuickAction(
                    if (recording) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord,
                    if (recording) "Stop rec" else "Record",
                    onRecord,
                    active = recording,
                ),
            )
            if (tv.enktel.app.data.catchup.CatchupUrls.isSupported(profile, channel)) {
                add(QuickAction(Icons.Rounded.History, "Catch-up", onCatchup))
            }
            add(QuickAction(Icons.Rounded.HighQuality, "Video", onVideo))
            add(QuickAction(Icons.AutoMirrored.Rounded.VolumeUp, "Audio", onAudio))
            add(QuickAction(Icons.Rounded.ClosedCaption, "Subtitles", onSubs))
            add(QuickAction(Icons.Rounded.AspectRatio, "Aspect", onAspect))
            add(QuickAction(Icons.Rounded.PictureInPictureAlt, "PiP", onPip))
            add(QuickAction(Icons.Rounded.GridView, "Multi-view", onMultiView))
            add(
                QuickAction(
                    Icons.Rounded.Bedtime,
                    sleepLabel.substringBefore(':').ifBlank { "Sleep" },
                    onSleep,
                    active = sleepUntil > 0,
                ),
            )
            add(QuickAction(Icons.Rounded.Insights, "Stats", onStats, active = showStats))
            // A touch-screen guard. A remote cannot tap the unlock button, so
            // on a TV the lock left no way back except the Home key.
            if (tv.enktel.app.BuildConfig.FLAVOR == "mobile") add(QuickAction(Icons.Rounded.Lock, "Lock", onLock))
            // There was no way out of the player to Settings at all — not from
            // the strip, not from the drawer. On a Firestick, where Back exits
            // playback, that made every player-adjacent setting unreachable
            // without abandoning what you were watching.
            add(QuickAction(Icons.Rounded.Settings, "Settings", onSettings))
        }
        Box(Modifier.fillMaxSize()) {
            QuickMenuBar(actions, Modifier.align(Alignment.BottomCenter))
        }
        return
    }

    val menuScroll = rememberScrollState()
    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .align(Alignment.CenterEnd)
                .width(280.dp)
                .fillMaxHeight()
                .background(Color.Black.copy(0.92f))
                .padding(20.dp)
                .verticalScroll(menuScroll),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                channel.name,
                color = tv.enktel.app.ui.theme.EnktelTextOnArt,
                style = tv.enktel.app.ui.theme.EnktelType.title,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(4.dp))
            // Every row carries an icon. Half of them used to — whichever ones
            // had been written with a character in front — so the labels
            // started at two different left edges down the same column.
            val row = Modifier.fillMaxWidth()
            if (shifted) {
                FocusButton("Back to live", icon = Icons.Rounded.Sensors, accent = true, onClick = onBackToLive, modifier = row)
            }
            if (canShift) {
                FocusButton("Restart programme", icon = Icons.Rounded.SkipPrevious, onClick = onRestartProgram, modifier = row)
                FocusButton("Back 5 minutes", icon = Icons.Rounded.Replay5, onClick = onRewindLive, modifier = row)
            }
            FocusButton(
                if (isFav) "Remove favourite" else "Add favourite",
                icon = if (isFav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                accent = isFav, onClick = onFavorite, modifier = row,
            )
            FocusButton(
                if (recording) "Stop recording" else "Record now",
                icon = if (recording) Icons.Rounded.Stop else Icons.Rounded.FiberManualRecord,
                accent = recording, onClick = onRecord, modifier = row,
            )
            if (tv.enktel.app.data.catchup.CatchupUrls.isSupported(profile, channel)) {
                FocusButton("Catch-up archive", icon = Icons.Rounded.History, onClick = onCatchup, modifier = row)
            }
            FocusButton(sleepLabel, icon = Icons.Rounded.Bedtime, accent = sleepUntil > 0, onClick = onSleep, modifier = row)
            FocusButton("Video quality", icon = Icons.Rounded.HighQuality, onClick = onVideo, modifier = row)
            FocusButton("Audio track", icon = Icons.AutoMirrored.Rounded.VolumeUp, onClick = onAudio, modifier = row)
            FocusButton("Subtitles", icon = Icons.Rounded.ClosedCaption, onClick = onSubs, modifier = row)
            FocusButton("Aspect ratio", icon = Icons.Rounded.AspectRatio, onClick = onAspect, modifier = row)
            FocusButton(
                if (showStats) "Hide stream stats" else "Stream stats",
                icon = Icons.Rounded.Insights, accent = showStats, onClick = onStats, modifier = row,
            )
            FocusButton("Picture-in-picture", icon = Icons.Rounded.PictureInPictureAlt, onClick = onPip, modifier = row)
            FocusButton("Multi-view", icon = Icons.Rounded.GridView, onClick = onMultiView, modifier = row)
            FocusButton("TV Guide", icon = Icons.Rounded.CalendarMonth, onClick = onGuide, modifier = row)
            FocusButton("Lock screen", icon = Icons.Rounded.Lock, onClick = onLock, modifier = row)
            FocusButton("Settings", icon = Icons.Rounded.Settings, onClick = onSettings, modifier = row)
            FocusButton(
                "Close", icon = Icons.Rounded.Close,
                kind = tv.enktel.app.ui.components.ButtonKind.Ghost, onClick = onClose, modifier = row,
            )
        }
    }
}

@Composable
fun TrackPicker(
    title: String,
    allowOff: Boolean,
    tracks: List<TrackChoice>,
    onPick: (TrackChoice?) -> Unit,
    onClose: () -> Unit,
    offLabel: String = "Off",
    offSelected: Boolean = tracks.none { it.selected },
    /** Said once under the title. */
    note: String? = null,
) {
    // Two things were wrong with this dialog beyond how it looked.
    //
    // It claimed no focus when it opened, so the first D-pad press after
    // asking for the audio menu went nowhere — the same fault that made the
    // player's quick menu feel unresponsive, and the reason "I can't change
    // the audio track" is a plausible thing to conclude from a working build.
    //
    // And it laid the tracks out in a plain Column. A multi-language stream
    // with a dozen audio tracks — routine on an international IPTV line — ran
    // straight off the bottom of the screen with no way to reach the tracks
    // underneath, so the languages a viewer was most likely to be hunting for
    // were the ones they could not select.
    val first = remember { FocusRequester() }
    LaunchedEffect(title) {
        repeat(20) {
            if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect
            kotlinx.coroutines.delay(50)
        }
    }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(0.72f)), contentAlignment = Alignment.Center) {
        Column(
            Modifier
                .padding(horizontal = 24.dp, vertical = 32.dp)
                .widthIn(max = 420.dp)
                .fillMaxWidth()
                .background(EnktelSurface, RoundedCornerShape(16.dp))
                .border(1.dp, EnktelBorder, RoundedCornerShape(16.dp))
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(title, color = EnktelText, style = EnktelType.title)
            if (note != null) {
                Text(note, color = EnktelTextDim, style = EnktelType.body)
            }
            if (tracks.isEmpty()) {
                Text("No tracks available", color = EnktelTextDim, style = EnktelType.body)
            }
            LazyColumn(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .tvGridFocus(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // For video-quality, the "Off" row means "let ExoPlayer pick
                // adaptively" — clearing the override falls back to the
                // AdaptiveTrackSelection factory the engine is wired with.
                if (allowOff) {
                    item {
                        TrackRow(
                            label = offLabel,
                            selected = offSelected,
                            onClick = { onPick(null) },
                            modifier = Modifier.focusRequester(first),
                        )
                    }
                }
                itemsIndexed(tracks) { i, t ->
                    TrackRow(
                        label = t.name,
                        selected = t.selected,
                        onClick = { onPick(t) },
                        modifier = if (!allowOff && i == 0) Modifier.focusRequester(first) else Modifier,
                    )
                }
            }
            FocusButton("Cancel", onClick = onClose, modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * One track in the picker.
 *
 * The list used to be uniform FocusButtons with a "✓ " prefix glued onto the
 * selected one's text, which put the only indication of what you are currently
 * listening to inside the label, at the same weight as the label, in a column
 * of identically-styled buttons. The current track now carries the accent and
 * a check in its own column, so "which one is on" and "which one am I about to
 * choose" are answered by two different signals instead of competing for one.
 */
@Composable
private fun TrackRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    androidx.tv.material3.Surface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().tapClick(onClick),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) EnktelBlue.copy(alpha = 0.18f) else EnktelSurfaceHigh,
            focusedContainerColor = EnktelBlue,
            contentColor = if (selected) EnktelBlue else EnktelText,
            focusedContentColor = tv.enktel.app.ui.theme.EnktelOnPrimary,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                label,
                style = EnktelType.label,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (selected) {
                Spacer(Modifier.width(10.dp))
                Text("✓", style = EnktelType.subtitle)
            }
        }
    }
}
