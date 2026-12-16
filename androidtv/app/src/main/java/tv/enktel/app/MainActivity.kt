package tv.enktel.app

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import androidx.compose.ui.platform.LocalConfiguration
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.enktel.app.ui.components.FirstRunTour
import tv.enktel.app.ui.components.ToastHost
import tv.enktel.app.ui.guide.GuideScreen
import tv.enktel.app.ui.live.LivePlayerScreen
import tv.enktel.app.ui.multi.MultiViewScreen
import tv.enktel.app.ui.player.DockCorner
import tv.enktel.app.ui.player.MiniPlayer
import tv.enktel.app.ui.player.DockPlacement
import tv.enktel.app.ui.screens.CatchupScreen
import tv.enktel.app.ui.screens.HomeScreen
import tv.enktel.app.ui.screens.OnboardingScreen
import tv.enktel.app.ui.screens.RecordingsScreen
import tv.enktel.app.ui.screens.SearchScreen
import tv.enktel.app.ui.screens.SettingsScreen
import tv.enktel.app.ui.screensaver.ScreensaverHost
import tv.enktel.app.ui.sports.SportsHubScreen
import tv.enktel.app.ui.theme.EnktelBg
import tv.enktel.app.ui.theme.EnktelTheme
import tv.enktel.app.ui.vod.MovieDetailsScreen
import tv.enktel.app.ui.vod.MoviesScreen
import tv.enktel.app.ui.vod.SeriesDetailsScreen
import tv.enktel.app.ui.vod.SeriesScreen
import tv.enktel.app.ui.vod.VodPlayerScreen
import tv.enktel.app.ui.watchlist.WatchlistScreen
import java.net.URLDecoder
import java.net.URLEncoder

fun encode(s: String): String = URLEncoder.encode(s, "UTF-8")
fun decode(s: String): String = URLDecoder.decode(s, "UTF-8")

class MainActivity : ComponentActivity() {
    @OptIn(UnstableApi::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        val graph = (application as EnktelApp).graph

        setContent {
            val themeId by graph.settings.theme.collectAsStateWithLifecycle(initialValue = "broadcast")
            val opacityPct by graph.settings.uiOpacityPct.collectAsStateWithLifecycle(initialValue = 92)
            val textPct by graph.settings.textScalePct.collectAsStateWithLifecycle(initialValue = 100)
            // "system" is the default and is resolved here rather than stored,
            // so a device that changes its own locale later follows along.
            // LocalConfiguration is read inside the composition so a locale
            // change while the app is open recomposes with the new answer.
            val langSetting by graph.settings.language.collectAsStateWithLifecycle(initialValue = tv.enktel.app.i18n.Lang.SYSTEM)
            val cfg = androidx.compose.ui.platform.LocalConfiguration.current
            val lang = remember(langSetting, cfg) {
                // ConfigurationCompat, not Configuration.getLocales(): that is
                // API 24 and minSdk here is 23, so the direct call is a crash
                // on Marshmallow. Lint caught it; nothing else would have,
                // because every device this gets tested on is newer.
                val locales = androidx.core.os.ConfigurationCompat.getLocales(cfg)
                tv.enktel.app.i18n.Lang.resolve(
                    langSetting,
                    (0 until locales.size()).mapNotNull { locales.get(it)?.toLanguageTag() },
                )
            }
            EnktelTheme(
                themeId = themeId,
                overlayOpacity = opacityPct / 100f,
                textScalePct = textPct,
                lang = lang,
            ) {
                val voiceBus = remember { tv.enktel.app.voice.VoiceCommandBus() }
                val wakeWordEnabled by graph.settings.wakeWordEnabled.collectAsStateWithLifecycle(initialValue = false)
                ToastHost {
                    // ActivePlayerRef.active flips true whenever a player screen
                    // (live or VOD) is mounted; passing it here means the
                    // screensaver overlay + the device-level idle countdown both
                    // stay dormant during playback, which is what the user
                    // expects for a TV/movie viewing session.
                    ScreensaverHost(
                        graph,
                        isPlaying = { tv.enktel.app.voice.ActivePlayerRef.active.value },
                    ) {
                        tv.enktel.app.voice.VoiceHost(voiceBus, wakeWordEnabled = wakeWordEnabled) {
                            MainNav(
                                graph,
                                voiceBus = voiceBus,
                                initialChannelKey = intent?.getStringExtra("channel_key"),
                                deepLink = DeepLink.from(intent),
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent) // let composable pick up new channel_key from notification taps
    }

    /**
     * v1.30.0 — global media hardware-key handler so a Fire TV / Android TV
     * remote's dedicated media buttons work everywhere, not just inside a
     * player-owned focus. Routes through ActivePlayerRef so we only act
     * when a player is actually mounted; otherwise falls through to the
     * default handler (letting menu / OS zoom / launcher shortcuts keep
     * their normal behavior).
     *
     * Also handles KEYCODE_CHANNEL_UP / KEYCODE_CHANNEL_DOWN — hardware
     * PVR-style channel keys — by invoking the zap handler that
     * LivePlayerScreen registers on mount. Non-live screens leave the
     * handler null and the key falls through.
     */
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        // Only claim transport keys while something is actually playing.
        //
        // These branches used to return true unconditionally, so play/pause,
        // rewind and fast-forward were swallowed app-wide even with no player
        // — the Fire TV remote's dedicated media buttons did nothing anywhere
        // in the app, and never reached the OS either.
        // Welcome splash takes precedence over everything: a remote has nothing
        // to tap, so without this a TV user would have to sit through all ten
        // seconds with no way out.
        val skipWelcome = tv.enktel.app.ui.components.WelcomeSplash.skipHandler
        if (skipWelcome != null && event.action == android.view.KeyEvent.ACTION_DOWN) {
            skipWelcome.invoke()
            return true
        }

        val playerLive = tv.enktel.app.voice.ActivePlayerRef.player != null
        if (playerLive && event.action == android.view.KeyEvent.ACTION_DOWN && !event.isCanceled) {
            when (event.keyCode) {
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    tv.enktel.app.voice.ActivePlayerRef.resume(); return true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    tv.enktel.app.voice.ActivePlayerRef.pause(); return true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    if (tv.enktel.app.voice.ActivePlayerRef.isPlaying()) tv.enktel.app.voice.ActivePlayerRef.pause()
                    else tv.enktel.app.voice.ActivePlayerRef.resume()
                    return true
                }
                android.view.KeyEvent.KEYCODE_MEDIA_STOP -> {
                    tv.enktel.app.voice.ActivePlayerRef.pause(); return true
                }
                // The full-screen live player has its own rewind (jump into
                // the archive) and fast-forward. It is the screen that
                // registers a zap handler, so while that handler is set the
                // keys go on to Compose instead of becoming a plain 10 s seek
                // on a live stream.
                android.view.KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (tv.enktel.app.voice.ActivePlayerRef.channelZapHandler == null) {
                        tv.enktel.app.voice.ActivePlayerRef.seekForward(30); return true
                    }
                }
                android.view.KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (tv.enktel.app.voice.ActivePlayerRef.channelZapHandler == null) {
                        tv.enktel.app.voice.ActivePlayerRef.seekBack(10); return true
                    }
                }
                // Next / previous only mean "change channel" on live TV. In a
                // film they used to be swallowed and do nothing.
                android.view.KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (tv.enktel.app.voice.ActivePlayerRef.channelZapHandler != null) {
                        tv.enktel.app.voice.ActivePlayerRef.channelZap(+1); return true
                    }
                }
                android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (tv.enktel.app.voice.ActivePlayerRef.channelZapHandler != null) {
                        tv.enktel.app.voice.ActivePlayerRef.channelZap(-1); return true
                    }
                }
                android.view.KeyEvent.KEYCODE_CHANNEL_UP -> {
                    tv.enktel.app.voice.ActivePlayerRef.channelZap(+1); return true
                }
                android.view.KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                    tv.enktel.app.voice.ActivePlayerRef.channelZap(-1); return true
                }
                android.view.KeyEvent.KEYCODE_DPAD_CENTER,
                android.view.KeyEvent.KEYCODE_ENTER,
                android.view.KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    // Long-press OK on the D-Pad center toggles the current
                    // channel's favorite. Short-press falls through to Compose
                    // so cards, buttons, etc. still get their normal click —
                    // returning true here would break every button in the app.
                    if (event.isLongPress && tv.enktel.app.voice.ActivePlayerRef.toggleFavHandler != null) {
                        tv.enktel.app.voice.ActivePlayerRef.toggleFavorite()
                        return true
                    }
                    // The repeats after a long-press would otherwise reach the
                    // player as fresh OK presses and open the channel list on
                    // top of the favourite toast.
                    if (event.repeatCount > 0 && tv.enktel.app.voice.ActivePlayerRef.toggleFavHandler != null) {
                        return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // If the user hits Home while a player is on-screen and they've opted into
        // Auto-PiP-on-home in Settings, hand off to Picture-in-Picture instead of
        // just backgrounding — so playback keeps going in a floating window.
        val pip = tv.enktel.app.player.PictureInPicture
        if (pip.playerActive && pip.userWantsPipOnBack) {
            pip.enter(this)
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun MainNav(
    graph: AppGraph,
    voiceBus: tv.enktel.app.voice.VoiceCommandBus,
    initialChannelKey: String?,
    /** Set when Fire OS / Alexa launched us at a specific title. See [DeepLink]. */
    deepLink: DeepLink.Target? = null,
) {
    val nav = rememberNavController()
    val activeId by graph.settings.activeProfileId.collectAsStateWithLifecycle(initialValue = -1L)
    val profiles by graph.playlists.profiles.collectAsStateWithLifecycle(initialValue = null)
    val firstRunDone by graph.settings.firstRunDone.collectAsStateWithLifecycle(initialValue = true)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var tourVisible by remember { mutableStateOf(false) }

    // Where to start is decided *after* the default line has had its one
    // chance to sign in, and by re-asking the database rather than by reading
    // the profiles flow. Both matter: `start` is a NavHost start destination,
    // read once, so a profile that arrives a frame later leaves the viewer
    // sitting on the onboarding form with an account already configured. The
    // flow emits on its own schedule; a direct query does not.
    var start by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        // Imports made before attachments existed are profiles, and a profile
        // is shown instead of the lineup rather than alongside it. Converted
        // here, before anything reads the profile list, so the viewer never
        // meets the half-migrated state.
        val migrated = runCatching { graph.playlists.migrateImportedProfiles() }.getOrNull()

        if (graph.playlists.activeProfile() == null) {
            runCatching { graph.playlists.seedDefaultProfile() }
        }
        start = if (graph.playlists.activeProfile() == null) "onboarding" else "home"

        // A converted file only becomes channels when its new host syncs.
        // Deliberately after `start` is set: this reaches the network, and a
        // slow or offline sync must not hold up the first screen.
        if (migrated != null && migrated.converted > 0) {
            graph.playlists.byId(migrated.hostId)?.let { host ->
                runCatching { graph.content.refreshAll(host) }
                    .onSuccess { runCatching { graph.playlists.markSynced(host) } }
            }
        }
    }

    if (profiles == null || activeId < 0 || start == null) return

    LaunchedEffect(firstRunDone, profiles) {
        if (!firstRunDone && profiles!!.isNotEmpty()) {
            tourVisible = true
            // Recorded when the tour is *shown*, not when it is completed.
            //
            // This flag is what turned the v1.58.0 crash from a bad bug into
            // an unusable app. It was written by onFinish; a tour that crashed
            // could never reach onFinish; so every relaunch met the same
            // condition and crashed identically, with no way out from the
            // device. Writing it up front breaks that loop for good — whatever
            // goes wrong in this overlay in future, it gets one chance to do
            // it rather than an unbounded number.
            //
            // The cost is that force-quitting mid-tour means not seeing the
            // rest of it. A first-run walkthrough is a nicety; an app that
            // cannot be started is not, and that is not a close trade.
            runCatching { graph.settings.setFirstRunDone(true) }
        }
    }
    // A catalog row or an Alexa "play X on EnkTel" arrives here.
    //
    // The ids in the feed are the panel's stream ids, not our composite row
    // keys — the feed generator has no profile id — so they are resolved
    // against the active profile at navigation time. A title the line no
    // longer carries lands on Home rather than on a dead detail screen.
    LaunchedEffect(deepLink, activeId) {
        val target = deepLink ?: return@LaunchedEffect
        if (activeId <= 0) return@LaunchedEffect
        if (target is DeepLink.Target.Search) {
            nav.navigate("search?q=${encode(target.query)}")
            return@LaunchedEffect
        }
        // Resolved before navigating, not after.
        //
        // The comment that used to sit here claimed a title the line no longer
        // carries "lands on Home rather than on a dead detail screen". It did
        // not: the detail screens return early when their row is null, so an
        // unresolvable link opened a blank page and stayed there. That is the
        // worst possible answer to a link a friend sent you, and it is the one
        // the app gave.
        //
        // The id is tried first because it is exact. The name is the fallback,
        // for a line numbered differently from the sender's — and when neither
        // finds anything, the app says which title it was and that this line
        // does not carry it, rather than showing nothing and letting the
        // viewer conclude the app is broken.
        val resolved = graph.content.resolveShared(activeId, target)
        if (resolved != null) {
            nav.navigate(resolved)
        } else {
            val kind = when (target) {
                is DeepLink.Target.Series -> "series"
                is DeepLink.Target.Channel -> "channel"
                else -> "film"
            }
            nav.navigate("unavailable?n=${encode(target.name)}&k=$kind")
        }
    }
    LaunchedEffect(initialChannelKey) {
        if (!initialChannelKey.isNullOrBlank()) nav.navigate("live?ch=$initialChannelKey")
    }

    val ctx = androidx.compose.ui.platform.LocalContext.current
    val appCtx = ctx.applicationContext

    // Voice-command navigation handler. Player-scoped commands (Pause/Resume/etc)
    // are consumed by whichever player screen is currently mounted; we take the
    // ones that navigate.
    val routeEntry by nav.currentBackStackEntryAsState()
    val intentRoute = routeEntry?.destination?.route
    LaunchedEffect(voiceBus) {
        voiceBus.intents.collect { intent ->
            when (intent) {
                is tv.enktel.app.voice.VoiceIntent.OpenHome -> nav.navigate("home")
                is tv.enktel.app.voice.VoiceIntent.OpenGuide -> nav.navigate("guide")
                is tv.enktel.app.voice.VoiceIntent.OpenLiveTv -> nav.navigate("live?ch=")
                is tv.enktel.app.voice.VoiceIntent.OpenMovies -> nav.navigate("movies")
                is tv.enktel.app.voice.VoiceIntent.OpenSeries -> nav.navigate("series")
                is tv.enktel.app.voice.VoiceIntent.SearchMovies -> {
                    // Route through the global search screen — it renders
                    // Movies and Series results in separate rails, so the
                    // scope is visible without needing a bespoke filter UI.
                    nav.navigate("search")
                    kotlinx.coroutines.delay(150)
                    voiceBus.searchQueries.emit(intent.query)
                }
                is tv.enktel.app.voice.VoiceIntent.SearchSeries -> {
                    nav.navigate("search")
                    kotlinx.coroutines.delay(150)
                    voiceBus.searchQueries.emit(intent.query)
                }
                is tv.enktel.app.voice.VoiceIntent.OpenWatchlist -> nav.navigate("watchlist")
                is tv.enktel.app.voice.VoiceIntent.OpenRecordings -> nav.navigate("recordings")
                is tv.enktel.app.voice.VoiceIntent.OpenSettings -> nav.navigate("settings")
                is tv.enktel.app.voice.VoiceIntent.FindSports -> nav.navigate("sports")
                is tv.enktel.app.voice.VoiceIntent.Search -> {
                    nav.navigate("search")
                    // Push the spoken query onto the bus so SearchScreen (which
                    // collects it in a LaunchedEffect) can populate its input.
                    // Kick after a short delay so the destination has time to
                    // mount its collector.
                    kotlinx.coroutines.delay(150)
                    voiceBus.searchQueries.emit(intent.query)
                }
                is tv.enktel.app.voice.VoiceIntent.TuneChannel -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val match = try {
                        val all = graph.content.channels(p.id).first()
                        val q = intent.query.lowercase()
                        all.firstOrNull { it.name.equals(intent.query, ignoreCase = true) }
                            ?: all.firstOrNull { q in it.name.lowercase() }
                            ?: intent.query.toIntOrNull()?.let { num ->
                                all.firstOrNull { it.num == num }
                            }
                    } catch (_: Throwable) { null }
                    if (match != null) nav.navigate("live?ch=${match.key}")
                }
                is tv.enktel.app.voice.VoiceIntent.TuneChannelWithAudio -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val match = try {
                        val all = graph.content.channels(p.id).first()
                        val q = intent.channel.lowercase()
                        all.firstOrNull { it.name.equals(intent.channel, ignoreCase = true) }
                            ?: all.firstOrNull { q in it.name.lowercase() }
                    } catch (_: Throwable) { null }
                    if (match != null) {
                        nav.navigate("live?ch=${match.key}")
                        // Give the new player a moment to register + report
                        // its track list before we try to apply the language
                        // preference — otherwise trackSelectionParameters
                        // would be set on the OLD (about-to-be-torn-down)
                        // player instance.
                        kotlinx.coroutines.delay(900)
                        tv.enktel.app.voice.ActivePlayerRef.setAudioLanguage(intent.language)
                    }
                }
                is tv.enktel.app.voice.VoiceIntent.SetAudioLanguage ->
                    tv.enktel.app.voice.ActivePlayerRef.setAudioLanguage(intent.language)
                is tv.enktel.app.voice.VoiceIntent.Suggest -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val pick = try {
                        graph.recommendations.trending(p.id).firstOrNull()
                            ?: graph.recommendations.newThisWeek(p.id).firstOrNull()
                            ?: graph.recommendations.latestReleases(p.id).firstOrNull()
                    } catch (_: Throwable) { null }
                    if (pick != null) nav.navigate("movie/${pick.key}")
                    else nav.navigate("home")
                }
                is tv.enktel.app.voice.VoiceIntent.Pause -> tv.enktel.app.voice.ActivePlayerRef.pause()
                is tv.enktel.app.voice.VoiceIntent.Resume -> tv.enktel.app.voice.ActivePlayerRef.resume()
                is tv.enktel.app.voice.VoiceIntent.SetVolume -> {
                    val am = appCtx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                    val max = am.getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC)
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, (intent.fraction * max).toInt().coerceIn(0, max), 0)
                }
                is tv.enktel.app.voice.VoiceIntent.VolumeUp -> {
                    val am = appCtx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                    am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_RAISE, 0)
                }
                is tv.enktel.app.voice.VoiceIntent.VolumeDown -> {
                    val am = appCtx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                    am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC, android.media.AudioManager.ADJUST_LOWER, 0)
                }
                is tv.enktel.app.voice.VoiceIntent.Mute -> {
                    val am = appCtx.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
                    am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0)
                }
                is tv.enktel.app.voice.VoiceIntent.RecordNow, is tv.enktel.app.voice.VoiceIntent.ChannelUp,
                is tv.enktel.app.voice.VoiceIntent.ChannelDown, is tv.enktel.app.voice.VoiceIntent.Fullscreen -> Unit
                is tv.enktel.app.voice.VoiceIntent.Unknown -> {
                    // Contextual fallback prompt: what would a user probably
                    // have meant from THIS screen?  Softer than "I didn't
                    // understand" and gives them a viable retry.
                    val hint = when {
                        intentRoute == "movies" ->
                            "I missed that.  Try \"play random movie\" or \"search for a movie\"."
                        intentRoute == "series" ->
                            "I missed that.  Try \"play random series\" or \"more like\" a show name."
                        intentRoute == "sports" ->
                            "I missed that.  Try \"what live sports is on\"."
                        intentRoute == "guide" ->
                            "I missed that.  Try \"what's on tonight\" or a channel name."
                        intentRoute == "search" ->
                            "I missed that.  Try \"search for\" a title."
                        intentRoute?.startsWith("live?ch") == true ->
                            "I missed that.  Try \"pause\", \"channel up\", or \"turn to\" a channel."
                        intentRoute?.startsWith("vodPlayer") == true ->
                            "I missed that.  Try \"pause\", \"skip forward 30 seconds\", or \"restart\"."
                        else ->
                            "I missed that.  Try \"what should I watch\" or \"what's on now\"."
                    }
                    voiceBus.answers.emit(
                        tv.enktel.app.voice.VoiceAnswer(
                            eyebrow = "Didn't catch that",
                            heading = intent.heard.ifBlank { "Say again?" },
                            lines = emptyList(),
                            spoken = hint,
                        )
                    )
                }

                // ---- Query intents: answer back with a card + TTS ---------------
                is tv.enktel.app.voice.VoiceIntent.WhatSportsIsOn -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val events = try { graph.sports.load(p.id) } catch (_: Throwable) { emptyMap() }
                    // The lead feed of each fixture, not every feed: the hub
                    // folds its duplicates now, and "five live matches right
                    // now" when it is one match on five lines is the same
                    // wrong answer read aloud.
                    val live = events["LIVE"].orEmpty().map { it.event }
                    val lines = live.take(6).map { ev ->
                        tv.enktel.app.voice.VoiceAnswerLine(
                            title = ev.title,
                            subtitle = "${ev.sport} · ${ev.channel.name}",
                            route = "live?ch=${ev.channel.key}",
                        )
                    }
                    val summary = when {
                        live.isEmpty() -> "No live sports on your channels right now."
                        live.size == 1 -> "One live match: ${live[0].title} on ${live[0].channel.name}."
                        else -> "${live.size} live matches right now. Top pick: ${live[0].title} on ${live[0].channel.name}."
                    }
                    voiceBus.answers.emit(
                        tv.enktel.app.voice.VoiceAnswer(
                            eyebrow = "🔴 Live sports right now",
                            heading = if (live.isEmpty()) "Nothing live" else "${live.size} match${if (live.size == 1) "" else "es"} on",
                            lines = lines, spoken = summary,
                        )
                    )
                }

                is tv.enktel.app.voice.VoiceIntent.LatestMovies -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val list = try { graph.recommendations.latestReleases(p.id, 8) } catch (_: Throwable) { emptyList() }
                    val lines = list.take(6).map { m ->
                        tv.enktel.app.voice.VoiceAnswerLine(
                            title = m.name,
                            subtitle = listOfNotNull(
                                if (m.year > 0) "${m.year}" else null,
                                m.genre.takeIf { it.isNotBlank() }?.take(28),
                                if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else null,
                            ).joinToString(" · "),
                            route = "movie/${m.key}",
                        )
                    }
                    val summary = if (list.isEmpty())
                        "No new movies in your library yet."
                    else "Fresh in: ${list.take(3).joinToString(", ") { it.name }}."
                    voiceBus.answers.emit(
                        tv.enktel.app.voice.VoiceAnswer(
                            eyebrow = "🆕 Latest movies",
                            heading = "Just added to EnkTel",
                            lines = lines, spoken = summary,
                        )
                    )
                }

                is tv.enktel.app.voice.VoiceIntent.UpcomingMovies -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val list = try { graph.recommendations.comingSoon(p.id, 8) } catch (_: Throwable) { emptyList() }
                    val lines = list.take(6).map { m ->
                        tv.enktel.app.voice.VoiceAnswerLine(
                            title = m.name,
                            subtitle = if (m.year > 0) "${m.year}" else m.genre.take(28),
                            route = "movie/${m.key}",
                        )
                    }
                    val summary = if (list.isEmpty())
                        "Nothing marked as coming soon yet."
                    else "Coming soon: ${list.take(3).joinToString(", ") { it.name }}."
                    voiceBus.answers.emit(
                        tv.enktel.app.voice.VoiceAnswer(
                            eyebrow = "🎬 Coming soon",
                            heading = "Upcoming titles",
                            lines = lines, spoken = summary,
                        )
                    )
                }

                is tv.enktel.app.voice.VoiceIntent.LatestSeries -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    // Latest N series by addedAt from the DAO.
                    val list = try {
                        graph.db.searchDao().searchSeriesDeep(p.id, "").take(8)
                    } catch (_: Throwable) { emptyList() }
                    val sortedList = list.sortedByDescending { it.year }.take(6)
                    val lines = sortedList.map { s ->
                        tv.enktel.app.voice.VoiceAnswerLine(
                            title = s.name,
                            subtitle = if (s.year > 0) "${s.year}" else s.genre.take(28),
                            route = "seriesDetails/${s.key}",
                        )
                    }
                    val summary = if (lines.isEmpty())
                        "No series in your library yet."
                    else "Recent series: ${sortedList.take(3).joinToString(", ") { it.name }}."
                    voiceBus.answers.emit(
                        tv.enktel.app.voice.VoiceAnswer(
                            eyebrow = "📺 Latest series",
                            heading = "Recent TV shows",
                            lines = lines, spoken = summary,
                        )
                    )
                }

                is tv.enktel.app.voice.VoiceIntent.WhatsOnNow -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val favs = try { graph.content.favoriteChannels(p.id).first() } catch (_: Throwable) { emptyList() }
                    val pool = if (favs.isNotEmpty()) favs
                    else try { graph.content.channels(p.id).first().take(30) } catch (_: Throwable) { emptyList() }
                    val entries = pool.take(8).mapNotNull { ch ->
                        val nn = try { graph.epg.nowNext(p.id, ch.epgId) } catch (_: Throwable) { null }
                        nn?.now?.let { prog -> ch to prog }
                    }
                    val lines = entries.map { (ch, prog) ->
                        tv.enktel.app.voice.VoiceAnswerLine(
                            title = prog.title,
                            subtitle = ch.name,
                            route = "live?ch=${ch.key}",
                        )
                    }
                    val summary = when {
                        entries.isEmpty() -> "No EPG data for your favourites right now."
                        entries.size == 1 -> "On now: ${entries[0].second.title} on ${entries[0].first.name}."
                        else -> "On your favourites now: ${entries.take(3).joinToString(", ") { it.second.title }}."
                    }
                    voiceBus.answers.emit(
                        tv.enktel.app.voice.VoiceAnswer(
                            eyebrow = "📡 On now",
                            heading = if (favs.isNotEmpty()) "Your favourite channels" else "Popular channels",
                            lines = lines, spoken = summary,
                        )
                    )
                }

                is tv.enktel.app.voice.VoiceIntent.WhatsOnChannel -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val all = try { graph.content.channels(p.id).first() } catch (_: Throwable) { emptyList() }
                    val q = intent.channel.lowercase()
                    val ch = all.firstOrNull { it.name.equals(intent.channel, ignoreCase = true) }
                        ?: all.firstOrNull { q in it.name.lowercase() }
                        ?: intent.channel.toIntOrNull()?.let { num -> all.firstOrNull { it.num == num } }
                    if (ch == null) {
                        voiceBus.answers.emit(
                            tv.enktel.app.voice.VoiceAnswer(
                                eyebrow = "❓ Not found",
                                heading = "No channel named \"${intent.channel}\"",
                                lines = emptyList(),
                                spoken = "I couldn't find a channel called ${intent.channel}.",
                            )
                        )
                        return@collect
                    }
                    val upcoming = try { graph.epg.upcoming(p.id, ch.epgId, 6) } catch (_: Throwable) { emptyList() }
                    val now = System.currentTimeMillis()
                    val lines = upcoming.map { prog ->
                        val isNow = prog.startMs <= now && prog.endMs > now
                        val time = tv.enktel.app.data.TimeFormat.format("HH:mm", prog.startMs)
                        tv.enktel.app.voice.VoiceAnswerLine(
                            title = (if (isNow) "🔴  " else "$time  ") + prog.title,
                            subtitle = if (isNow) "Now" else "",
                            route = "live?ch=${ch.key}",
                        )
                    }
                    val nowShow = upcoming.firstOrNull { it.startMs <= now && it.endMs > now }
                    val summary = if (nowShow != null) "On ${ch.name} now: ${nowShow.title}."
                        else if (upcoming.isNotEmpty()) "Next on ${ch.name}: ${upcoming[0].title}."
                        else "No guide data for ${ch.name}."
                    voiceBus.answers.emit(
                        tv.enktel.app.voice.VoiceAnswer(
                            eyebrow = "📡 ${ch.name}",
                            heading = "What's on next",
                            lines = lines, spoken = summary,
                        )
                    )
                }

                is tv.enktel.app.voice.VoiceIntent.TellMeAbout -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    if (hit != null) {
                        voiceBus.answers.emit(
                            tv.enktel.app.voice.VoiceAnswer(
                                eyebrow = "About",
                                heading = hit.name,
                                lines = listOf(
                                    tv.enktel.app.voice.VoiceAnswerLine(
                                        title = hit.name,
                                        subtitle = kb.describe(hit).take(120),
                                        route = kb.route(hit),
                                    )
                                ),
                                spoken = kb.describe(hit),
                            )
                        )
                    } else {
                        voiceBus.answers.emit(
                            tv.enktel.app.voice.VoiceAnswer(
                                eyebrow = "About",
                                heading = intent.query,
                                lines = emptyList(),
                                spoken = "I couldn't find ${intent.query} in your library. Try refreshing the playlist.",
                            )
                        )
                    }
                }

                // ---- Playback transport ---------------------------------------
                is tv.enktel.app.voice.VoiceIntent.SeekForward ->
                    tv.enktel.app.voice.ActivePlayerRef.seekForward(intent.seconds)
                is tv.enktel.app.voice.VoiceIntent.SeekBack ->
                    tv.enktel.app.voice.ActivePlayerRef.seekBack(intent.seconds)
                is tv.enktel.app.voice.VoiceIntent.SeekTo ->
                    tv.enktel.app.voice.ActivePlayerRef.seekToMinutes(intent.minutes)
                is tv.enktel.app.voice.VoiceIntent.Restart ->
                    tv.enktel.app.voice.ActivePlayerRef.restart()
                is tv.enktel.app.voice.VoiceIntent.SkipIntro ->
                    // Best-effort: 90 s ahead, roughly one intro's worth.
                    tv.enktel.app.voice.ActivePlayerRef.seekForward(90)
                is tv.enktel.app.voice.VoiceIntent.NextEpisode ->
                    tv.enktel.app.voice.ActivePlayerRef.next()
                is tv.enktel.app.voice.VoiceIntent.PreviousEpisode ->
                    tv.enktel.app.voice.ActivePlayerRef.previous()
                is tv.enktel.app.voice.VoiceIntent.EnterPip -> {
                    if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                        try {
                            (ctx as? android.app.Activity)?.enterPictureInPictureMode(
                                android.app.PictureInPictureParams.Builder().build()
                            )
                        } catch (_: Throwable) {}
                    }
                }
                is tv.enktel.app.voice.VoiceIntent.CastNow ->
                    tv.enktel.app.player.CastToTv.open(appCtx)

                // ---- Content actions -------------------------------------------
                is tv.enktel.app.voice.VoiceIntent.PlayRandomMovie -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val all = try { graph.db.searchDao().searchMoviesDeep(p.id, "") } catch (_: Throwable) { emptyList() }
                    all.randomOrNull()?.let { nav.navigate("movie/${it.key}") }
                }
                is tv.enktel.app.voice.VoiceIntent.PlayRandomSeries -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val all = try { graph.db.searchDao().searchSeriesDeep(p.id, "") } catch (_: Throwable) { emptyList() }
                    all.randomOrNull()?.let { nav.navigate("seriesDetails/${it.key}") }
                }
                is tv.enktel.app.voice.VoiceIntent.ResumeLast,
                is tv.enktel.app.voice.VoiceIntent.ContinueWatching -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val last = try {
                        graph.db.userDao().continueWatching(p.id, 1).first().firstOrNull()
                    } catch (_: Throwable) { null }
                    val route = last?.key?.let { k ->
                        // key convention: "$profileId:vod:$id" / "$profileId:series:$id" / "live:$id"
                        when {
                            "vod" in k -> "movie/$k"
                            "series" in k -> "seriesDetails/$k"
                            else -> "home"
                        }
                    } ?: "home"
                    nav.navigate(route)
                }
                is tv.enktel.app.voice.VoiceIntent.AddToWatchlist -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    if (hit != null) {
                        val (kind, refId, name, poster) = when (hit) {
                            is tv.enktel.app.voice.VoiceKnowledgeBase.Hit.MovieHit ->
                                Quadruple("vod", hit.m.streamId, hit.m.name, hit.m.poster)
                            is tv.enktel.app.voice.VoiceKnowledgeBase.Hit.SeriesHit ->
                                Quadruple("series", hit.s.seriesId, hit.s.name, hit.s.poster)
                            else -> Quadruple("vod", 0L, hit.name, hit.poster)
                        }
                        val p = graph.playlists.activeProfile() ?: return@collect
                        try {
                            graph.db.watchlistDao().add(
                                tv.enktel.app.data.db.WatchlistItem(
                                    key = "${p.id}:$kind:$refId",
                                    profileId = p.id, kind = kind, refId = refId,
                                    name = name, poster = poster,
                                )
                            )
                            voiceBus.answers.emit(
                                tv.enktel.app.voice.VoiceAnswer(
                                    eyebrow = "☆ Watchlist",
                                    heading = "Added $name",
                                    lines = emptyList(),
                                    spoken = "Added $name to your watchlist.",
                                )
                            )
                        } catch (_: Throwable) {}
                    } else {
                        voiceBus.answers.emit(
                            tv.enktel.app.voice.VoiceAnswer(
                                eyebrow = "☆ Watchlist",
                                heading = "Not found",
                                lines = emptyList(),
                                spoken = "I couldn't find ${intent.query}.",
                            )
                        )
                    }
                }
                is tv.enktel.app.voice.VoiceIntent.RemoveFromWatchlist -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    val p = graph.playlists.activeProfile() ?: return@collect
                    if (hit != null) {
                        val (kind, refId) = when (hit) {
                            is tv.enktel.app.voice.VoiceKnowledgeBase.Hit.MovieHit -> "vod" to hit.m.streamId
                            is tv.enktel.app.voice.VoiceKnowledgeBase.Hit.SeriesHit -> "series" to hit.s.seriesId
                            else -> "vod" to 0L
                        }
                        try { graph.db.watchlistDao().remove("${p.id}:$kind:$refId") } catch (_: Throwable) {}
                        voiceBus.answers.emit(
                            tv.enktel.app.voice.VoiceAnswer(
                                eyebrow = "☆ Watchlist",
                                heading = "Removed ${hit.name}",
                                lines = emptyList(),
                                spoken = "Removed ${hit.name} from your watchlist.",
                            )
                        )
                    }
                }
                is tv.enktel.app.voice.VoiceIntent.MoreLike -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    if (hit != null) {
                        val sims = kb.similar(hit)
                        val lines = sims.take(6).map { h ->
                            tv.enktel.app.voice.VoiceAnswerLine(
                                title = h.name,
                                subtitle = kb.genre(h)?.take(28).orEmpty(),
                                route = kb.route(h),
                            )
                        }
                        voiceBus.answers.emit(
                            tv.enktel.app.voice.VoiceAnswer(
                                eyebrow = "Similar to ${hit.name}",
                                heading = "You might also like",
                                lines = lines,
                                spoken = if (sims.isEmpty()) "I couldn't find anything similar."
                                else "Here are ${sims.size} titles similar to ${hit.name}.",
                            )
                        )
                    }
                }

                // ---- Info / IMDb-style ----------------------------------------
                is tv.enktel.app.voice.VoiceIntent.WhoIsIn -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    val cast = hit?.let { kb.cast(it) }
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "Cast", heading = hit?.name ?: intent.query,
                        spoken = when {
                            hit == null -> "I couldn't find ${intent.query}."
                            cast == null -> "I don't have cast information for ${hit.name}."
                            else -> "${hit.name} stars ${cast.take(200)}."
                        }
                    ))
                }
                is tv.enktel.app.voice.VoiceIntent.WhoDirected -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    val d = hit?.let { kb.director(it) }
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "Director", heading = hit?.name ?: intent.query,
                        spoken = when {
                            hit == null -> "I couldn't find ${intent.query}."
                            d == null -> "I don't have director information for ${hit.name}."
                            else -> "${hit.name} was directed by $d."
                        }
                    ))
                }
                is tv.enktel.app.voice.VoiceIntent.WhatYear -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    val y = hit?.let { kb.year(it) }
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "Year", heading = hit?.name ?: intent.query,
                        spoken = when {
                            hit == null -> "I couldn't find ${intent.query}."
                            y == null -> "I don't have a year for ${hit.name}."
                            else -> "${hit.name} came out in $y."
                        }
                    ))
                }
                is tv.enktel.app.voice.VoiceIntent.WhatRating -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    val r = hit?.let { kb.rating(it) }
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "Rating", heading = hit?.name ?: intent.query,
                        spoken = when {
                            hit == null -> "I couldn't find ${intent.query}."
                            r == null -> "I don't have a rating for ${hit.name}."
                            else -> "${hit.name} is rated ${"%.1f".format(r)} out of ten."
                        }
                    ))
                }
                is tv.enktel.app.voice.VoiceIntent.WhatGenre -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    val g = hit?.let { kb.genre(it) }
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "Genre", heading = hit?.name ?: intent.query,
                        spoken = when {
                            hit == null -> "I couldn't find ${intent.query}."
                            g == null -> "I don't have a genre for ${hit.name}."
                            else -> "${hit.name} is $g."
                        }
                    ))
                }
                is tv.enktel.app.voice.VoiceIntent.PlotOf -> {
                    val kb = tv.enktel.app.voice.VoiceKnowledgeBase(graph)
                    val hit = kb.findTitle(intent.query)
                    val plot = hit?.let { kb.plot(it) ?: kb.describe(it) }
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "Plot", heading = hit?.name ?: intent.query,
                        spoken = plot ?: "I couldn't find ${intent.query}.",
                    ))
                }

                // ---- Discovery / EPG ------------------------------------------
                is tv.enktel.app.voice.VoiceIntent.WhatsOnTonight,
                is tv.enktel.app.voice.VoiceIntent.WhatsOnTomorrow -> {
                    // Reuse the existing WhatsOnNow rail — a proper time-window
                    // EPG scan lands with the next TV-guide refresh.
                    nav.navigate("guide")
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "TV Guide", heading = "Opening the guide",
                        spoken = "Opening the guide so you can browse tonight's schedule.",
                    ))
                }
                is tv.enktel.app.voice.VoiceIntent.WhenIsOn -> {
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "When is on", heading = intent.query,
                        spoken = "Opening the guide — try searching for ${intent.query} there.",
                    ))
                    nav.navigate("guide")
                }
                is tv.enktel.app.voice.VoiceIntent.TrendingNow -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val list = try { graph.recommendations.trending(p.id) } catch (_: Throwable) { emptyList() }
                    val lines = list.take(6).map { m ->
                        tv.enktel.app.voice.VoiceAnswerLine(
                            title = m.name,
                            subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                            route = "movie/${m.key}",
                        )
                    }
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "🔥 Trending",
                        heading = "Popular right now",
                        lines = lines,
                        spoken = if (list.isEmpty()) "Nothing marked as trending yet."
                        else "Top of the charts: ${list.take(3).joinToString(", ") { it.name }}.",
                    ))
                }

                // ---- Sync ------------------------------------------------------
                is tv.enktel.app.voice.VoiceIntent.RefreshPlaylist -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    try { graph.content.refreshAll(p) } catch (_: Throwable) {}
                }
                is tv.enktel.app.voice.VoiceIntent.RefreshEpg -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    try { graph.epg.refreshAndAutoFix(p) } catch (_: Throwable) {}
                }
                is tv.enktel.app.voice.VoiceIntent.ToggleTheme ->
                    nav.navigate("settings")
                is tv.enktel.app.voice.VoiceIntent.OpenSports ->
                    nav.navigate("sports")

                // ---- IPTV-specific --------------------------------------------
                is tv.enktel.app.voice.VoiceIntent.ShowChannelKind -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val chans = try { graph.content.channels(p.id).first() } catch (_: Throwable) { emptyList() }
                    val kw = intent.keyword.lowercase()
                    val hit = chans.firstOrNull { kw in it.name.lowercase() }
                        ?: chans.firstOrNull { kw in it.categoryId.lowercase() }
                    if (hit != null) nav.navigate("live?ch=${hit.key}") else nav.navigate("live?ch=")
                }
                is tv.enktel.app.voice.VoiceIntent.PlayTeamGame -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val events = try { graph.sports.load(p.id) } catch (_: Throwable) { emptyMap() }
                    val all = events.values.flatten().map { it.event }
                    // Whole words, so "play the Roma game" does not tune to a
                    // Romanian channel. See FixtureTeams.
                    val hit = all.firstOrNull {
                        tv.enktel.app.data.repo.FixtureTeams.mentions(it.title, intent.team)
                    }
                    if (hit != null) {
                        nav.navigate("live?ch=${hit.channel.key}")
                        voiceBus.answers.emit(voiceCard(
                            eyebrow = "⚽ ${intent.team}",
                            heading = hit.title,
                            spoken = "Tuning to ${hit.channel.name} for ${hit.title}.",
                        ))
                    } else {
                        // Not every "play X game" is a fixture. The phrase
                        // shape is identical for a team and for a title —
                        // "play the arsenal game", "play squid game" — and no
                        // pattern can separate them, so the live guide is
                        // asked first and the catalogue answers when it has
                        // nothing. Dead-ending here instead was the whole
                        // command failing over an ambiguity the viewer had no
                        // way to see.
                        voiceBus.answers.emit(voiceCard(
                            eyebrow = "⚽ ${intent.team}",
                            heading = "No live match — searching instead",
                            spoken = "I couldn't find a live ${intent.team} match, so I'm searching for it.",
                        ))
                        nav.navigate("search?q=${encode(intent.team)}")
                    }
                }
                is tv.enktel.app.voice.VoiceIntent.RemindWhenOn -> {
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "⏰ Reminder", heading = intent.query,
                        spoken = "Opening the guide — pick a time slot to schedule a reminder.",
                    ))
                    nav.navigate("guide")
                }
                is tv.enktel.app.voice.VoiceIntent.FilteredMovieSearch -> {
                    val p = graph.playlists.activeProfile() ?: return@collect
                    val g = intent.genre
                    val yr = intent.year
                    val dec = intent.decade
                    val actor = intent.actor
                    val seed = actor?.lowercase() ?: g?.lowercase() ?: ""
                    val pool = try { graph.db.searchDao().searchMoviesDeep(p.id, seed) }
                        catch (_: Throwable) { emptyList() }
                    val filtered = pool.filter { m ->
                        (g == null || m.genre.contains(g, ignoreCase = true)) &&
                        (yr == null || m.year == yr) &&
                        (dec == null || m.year in dec..(dec + 9)) &&
                        (actor == null || m.cast.contains(actor, ignoreCase = true))
                    }.take(12)
                    val lines = filtered.take(6).map { m ->
                        tv.enktel.app.voice.VoiceAnswerLine(
                            title = m.name,
                            subtitle = listOfNotNull(
                                m.year.takeIf { it > 0 }?.toString(),
                                m.genre.takeIf { it.isNotBlank() }?.take(24),
                            ).joinToString(" · "),
                            route = "movie/${m.key}",
                        )
                    }
                    val label = listOfNotNull(
                        g, yr?.toString(), dec?.let { "${it}s" }, actor,
                    ).joinToString(" · ")
                    voiceBus.answers.emit(voiceCard(
                        eyebrow = "🎬 Filtered movies", heading = label,
                        lines = lines,
                        spoken = if (filtered.isEmpty()) "I couldn't find any movies matching $label."
                        else "Found ${filtered.size} movies. Top pick: ${filtered[0].name}.",
                    ))
                }
            }
        }
    }

    // Mobile flavor gets a bottom-tab shell; the TV flavor renders the NavHost bare
    // and relies on the in-screen navigation you'd steer with a remote.
    val isMobileShell = BuildConfig.FLAVOR == "mobile" ||
        (LocalConfiguration.current.uiMode and Configuration.UI_MODE_TYPE_MASK) != Configuration.UI_MODE_TYPE_TELEVISION &&
        BuildConfig.FLAVOR != "tv"

    val entry by nav.currentBackStackEntryAsState()
    val currentRoute = entry?.destination?.route

    // Give every destination a focus origin on TV.
    //
    // Nothing outside the player screens requested focus, so Compose started
    // each destination with no focused node — and a D-pad press with no origin
    // to search from does nothing at all. That is why the remote felt dead.
    // Requesting focus on a focusGroup enters the group and lands on its first
    // focusable child, so this covers every screen at once rather than needing
    // each one to nominate a control.
    // First-run welcome video. Drawn above everything so it covers the shell
    // while it plays, and dismissed permanently once seen. Reads the flag with
    // `null` as "not yet known" so the splash never flashes on a later launch
    // during the moment before DataStore answers.
    //
    // Declared here rather than beside the splash itself because the focus
    // request below has to know about it: on a first run the shell underneath
    // is Onboarding, whose first focusable is a text field, and focusing that
    // raises the soft keyboard on top of the playing video.
    val welcomeSeen by graph.settings.welcomeSeen
        .collectAsStateWithLifecycle(initialValue = null as Boolean?)
    var welcomeDone by remember { mutableStateOf(false) }
    val showWelcome = welcomeSeen == false && !welcomeDone

    // Suppressed while anything modal is covering the shell. The welcome video
    // was already handled; the first-run tour was not, and that was half of why
    // its buttons could not be reached — the shell kept claiming focus back
    // into the nav rail underneath the dialog. Both flags are in the key set,
    // so focus is re-claimed the moment the overlay goes.
    val modalOverlay = showWelcome || tourVisible
    // Keyed on the back-stack entry, not only the route pattern: "More like
    // this" opens movie/{key} from movie/{key}, and with the pattern alone the
    // new page never got focus claimed for it.
    val contentFocus = tv.enktel.app.ui.components.rememberScreenFocus(
        currentRoute, entry?.id, isMobileShell,
        enabled = !modalOverlay,
    )

    val navHost = @Composable { padding: androidx.compose.foundation.layout.PaddingValues ->
    NavHost(
        navController = nav,
        startDestination = start!!,
        modifier = Modifier
            .fillMaxSize()
            .background(EnktelBg)
            .padding(padding)
            .then(
                // Touch builds must not take focus on mount: it pops the
                // soft keyboard on text fields and draws focus rings nobody
                // asked for.
                if (isMobileShell) Modifier
                else Modifier.focusRequester(contentFocus).focusGroup()
            ),
    ) {
        composable("onboarding") {
            val scope = rememberCoroutineScope()
            OnboardingScreen(
                graph,
                onDone = {
                    // A first run has no old menu to be surprised by, and is
                    // already being shown a tour. See simpleMenuNoticeSeen.
                    scope.launch { graph.settings.setSimpleMenuNoticeSeen(true) }
                    nav.navigate("home") { popUpTo(0) }
                },
            )
        }
        composable("home") {
            val kidsMode by graph.settings.kidsModeEnabled.collectAsStateWithLifecycle(initialValue = false)
            if (kidsMode) tv.enktel.app.ui.screens.KidsModeScreen(graph, nav) else HomeScreen(graph, nav)
        }
        // "channels" is where the nav rail's Live TV entry lands: browse first,
        // then play. "live?ch=" is the player itself, reached from a card here,
        // from the guide, or from a deep link.
        composable("channels") { tv.enktel.app.ui.live.ChannelBrowserScreen(graph, nav) }
        composable("lists") { tv.enktel.app.ui.lists.UserListsScreen(graph, nav) }
        composable("live?ch={ch}") { back ->
            LivePlayerScreen(graph, nav, initialChannelKey = back.arguments?.getString("ch").orEmpty())
        }
        composable("guide") { GuideScreen(graph, nav) }
        composable("discover") { tv.enktel.app.ui.discover.DiscoverScreen(graph, nav) }
        composable("movies") { MoviesScreen(graph, nav) }
        composable("movie/{key}") { back ->
            MovieDetailsScreen(graph, nav, key = back.arguments?.getString("key").orEmpty())
        }
        composable("series") { SeriesScreen(graph, nav) }
        composable("seriesDetails/{key}") { back ->
            SeriesDetailsScreen(graph, nav, key = back.arguments?.getString("key").orEmpty())
        }
        composable(
            "vodPlayer?url={url}&title={title}&pk={pk}&live={live}&nr={nr}&nl={nl}&ps={ps}" +
                "&sid={sid}&eid={eid}&sn={sn}",
        ) { back ->
            val a = back.arguments
            VodPlayerScreen(
                graph,
                nav,
                url = decode(a?.getString("url").orEmpty()),
                title = decode(a?.getString("title").orEmpty()),
                progressKey = a?.getString("pk").orEmpty(),
                isLive = a?.getString("live") == "1",
                nextRoute = decode(a?.getString("nr").orEmpty()),
                nextLabel = decode(a?.getString("nl").orEmpty()),
                posterUrl = decode(a?.getString("ps").orEmpty()),
                seriesId = a?.getString("sid")?.toLongOrNull() ?: 0L,
                episodeId = a?.getString("eid")?.toLongOrNull() ?: 0L,
                seriesName = decode(a?.getString("sn").orEmpty()),
            )
        }
        composable("search") { SearchScreen(graph, nav, voiceBus = voiceBus) }
        // Separate route rather than an optional arg on "search": the nav rail
        // and the tab bar both match on the bare "search" route, and giving it
        // a query placeholder would stop them lighting up.
        composable("search?q={q}") { back ->
            SearchScreen(
                graph, nav, voiceBus = voiceBus,
                initialQuery = decode(back.arguments?.getString("q").orEmpty()),
            )
        }
        composable("settings") { SettingsScreen(graph, nav) }
        // The other half of the short menu. Registered unconditionally: the
        // rail only offers it in simple mode, but a route that exists in one
        // mode and 404s in the other is how a back-stack entry survives a
        // settings change and lands nowhere.
        composable("more") {
            tv.enktel.app.ui.screens.MoreScreen(
                onSelect = { route -> nav.navigate(route) { launchSingleTop = true } },
            )
        }
        composable("manageCategories") { tv.enktel.app.ui.screens.ManageCategoriesScreen(graph, nav) }
        composable("speedTest") { tv.enktel.app.ui.screens.SpeedTestScreen(graph, nav) }
        composable("recordings") { RecordingsScreen(graph, nav) }
        composable("downloads") { tv.enktel.app.ui.downloads.DownloadsScreen(graph, nav) }
        composable("debrid") { tv.enktel.app.ui.debrid.RealDebridScreen(graph, nav) }
        composable("catchup/{ch}") { back ->
            CatchupScreen(graph, nav, channelKey = back.arguments?.getString("ch").orEmpty())
        }
        // Catch-Up used to be reachable only from the quick menu of a channel
        // you were already watching, so nothing in the app could answer "which
        // channels have an archive?" — the commonest question about it.
        composable("catchup") { tv.enktel.app.ui.screens.CatchupBrowseScreen(graph, nav) }
        composable("trailer?key={key}&title={title}&alts={alts}") { back ->
            // `alts` carries the other uploads TMDB knows about, comma-joined.
            // The player falls through them when one refuses to embed, which is
            // a thing studios do to individual uploads routinely — see
            // TrailerRepository.trailerKeys.
            tv.enktel.app.ui.screens.TrailerScreen(
                nav,
                videoId = back.arguments?.getString("key").orEmpty(),
                title = decode(back.arguments?.getString("title").orEmpty()),
                alternates = back.arguments?.getString("alts")
                    .orEmpty()
                    .split(',')
                    .map(String::trim)
                    .filter { it.isNotBlank() },
            )
        }
        composable("sports") { SportsHubScreen(graph, nav) }
        composable("mediaHub") { tv.enktel.app.ui.hub.MediaHubScreen(graph, nav) }
        composable("sportsFinder") { tv.enktel.app.ui.sports.ChannelFinderScreen(graph, nav) }
        composable("matchCenter?event={event}&title={title}") { back ->
            tv.enktel.app.ui.sports.MatchCenterScreen(
                graph, nav,
                eventId = back.arguments?.getString("event").orEmpty(),
                fallbackTitle = back.arguments?.getString("title").orEmpty(),
            )
        }
        // Where a shared link lands when this line does not carry what it
        // points at. See ContentRepository.resolveShared.
        composable("unavailable?n={n}&k={k}") { back ->
            tv.enktel.app.ui.screens.UnavailableScreen(
                nav,
                name = decode(back.arguments?.getString("n").orEmpty()),
                kind = back.arguments?.getString("k").orEmpty(),
            )
        }
        composable("comingSoon") { tv.enktel.app.ui.screens.ComingSoonScreen(graph, nav) }
        composable("systemMonitor") { tv.enktel.app.ui.screens.SystemMonitorScreen(graph, nav) }
        composable("epgFinder") { tv.enktel.app.ui.screens.EpgFinderScreen(graph, nav) }
        composable("watchlist") { WatchlistScreen(graph, nav) }
        composable("multi?left={left}&right={right}&more={more}&quad={quad}") { back ->
            val more = back.arguments?.getString("more").orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotBlank() }
            MultiViewScreen(
                graph, nav,
                leftKey = back.arguments?.getString("left").orEmpty(),
                rightKey = back.arguments?.getString("right").orEmpty(),
                moreKeys = more,
                quad = more.isNotEmpty() || back.arguments?.getString("quad") == "1",
            )
        }
    }
    }

    // ---- Docked playback (v1.38.0) -----------------------------------------
    //
    // The mini window is drawn here, above the NavHost, precisely because it
    // must outlive whatever destination is showing — that is the feature. A
    // player screen sets the session docked on its way out; this overlay picks
    // it up and keeps the picture on screen while the user browses.
    val nowPlaying by graph.playback.now.collectAsStateWithLifecycle()
    val playbackMode by graph.playback.mode.collectAsStateWithLifecycle()
    // A screen drawing the picture inline (the TV Guide's dock) owns the
    // surface while it is on screen, so the floating window stands down —
    // otherwise both render and you get two docked players at once.
    val inlinePreview by graph.playback.inlinePreview.collectAsStateWithLifecycle()
    val docked = nowPlaying != null &&
        playbackMode == tv.enktel.app.player.PlaybackSession.Mode.DOCKED &&
        !inlinePreview
    val backgroundAudio by graph.settings.backgroundAudio.collectAsStateWithLifecycle(initialValue = false)
    val dockCornerName by graph.settings.dockCorner.collectAsStateWithLifecycle(initialValue = "BOTTOM_END")
    val dockSizeStep by graph.settings.dockSizeStep.collectAsStateWithLifecycle(initialValue = 1)

    // Hold the display awake for as long as *something is playing*, not for as
    // long as a player screen is mounted. Both screens used to own their own
    // copy of this flag, which was equivalent while they owned the engine and
    // wrong the moment playback could outlive them: a docked stream would let
    // the panel sleep mid-programme.
    //
    // "Background audio" opts out deliberately — the point of that setting is
    // commentary continuing with the screen dark.
    val playbackActive = nowPlaying != null
    DisposableEffect(playbackActive, backgroundAudio) {
        val activity = ctx as? android.app.Activity
        val flag = android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (playbackActive && !backgroundAudio) activity?.window?.addFlags(flag)
        else activity?.window?.clearFlags(flag)
        onDispose { activity?.window?.clearFlags(flag) }
    }

    // Same reasoning for auto-PiP-on-home: it should follow playback, not the
    // VOD screen that happened to declare it.
    val pipOn by graph.settings.pipEnabled.collectAsStateWithLifecycle(initialValue = true)
    val autoPipOnHome by graph.settings.autoPipOnHome.collectAsStateWithLifecycle(initialValue = true)
    DisposableEffect(playbackActive, pipOn, autoPipOnHome) {
        tv.enktel.app.player.PictureInPicture.playerActive = playbackActive
        tv.enktel.app.player.PictureInPicture.userWantsPipOnBack = playbackActive && pipOn && autoPipOnHome
        // Push the flags to the system. setAutoEnterEnabled only takes effect
        // once the params are actually handed over, so setting the booleans
        // without this left auto-enter permanently off.
        (ctx as? android.app.Activity)?.let { tv.enktel.app.player.PictureInPicture.update(it) }
        onDispose {
            tv.enktel.app.player.PictureInPicture.playerActive = false
            tv.enktel.app.player.PictureInPicture.userWantsPipOnBack = false
            (ctx as? android.app.Activity)?.let { tv.enktel.app.player.PictureInPicture.update(it) }
        }
    }

    // Give the panel's session back when the viewer leaves, so the next device
    // can start.
    //
    // Every plan this app ships against is sold with one simultaneous session,
    // so a television that has been walked away from is a phone that cannot
    // play. Nothing used to release on leaving the app: playback carried on
    // holding the line, and even a full stop left the socket in OkHttp's pool,
    // which is what the panel actually counts. The result is a line occupied by
    // a device nobody is watching until the panel's own timeout notices.
    //
    // ON_STOP rather than ON_PAUSE: pause fires for a transient dialog or the
    // recents overlay, and tearing the stream down for those would make coming
    // straight back re-tune for nothing. Stop means gone.
    //
    // The three ways playback legitimately continues off-screen are all the
    // viewer's explicit choice, and ConnectionSlot.shouldReleaseOnBackground
    // owns that rule. PiP is read from the activity rather than from our own
    // flag because the system can put us there without asking.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, backgroundAudio, docked) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event != androidx.lifecycle.Lifecycle.Event.ON_STOP) return@LifecycleEventObserver
            val activity = ctx as? android.app.Activity
            val inPip = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N &&
                activity?.isInPictureInPictureMode == true
            if (tv.enktel.app.player.ConnectionSlot.shouldReleaseOnBackground(
                    backgroundAudio = backgroundAudio,
                    pictureInPicture = inPip,
                    docked = docked,
                )
            ) {
                graph.playback.releaseConnectionSlot()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // The NavHost is reached from three places (immersive, inside the rail
    // shell, inside the mobile scaffold) and the shell from two (beside the
    // dock or alone). Called directly, every switch between them (opening a
    // player, closing it, docking) disposed the NavHost and with it every
    // screen's saved state: back from a film, Movies was on "All" at the top.
    // Movable content keeps one NavHost that moves between the call sites.
    val navHostLatest = androidx.compose.runtime.rememberUpdatedState(navHost)
    val movableNavHost = remember {
        androidx.compose.runtime.movableContentOf { p: androidx.compose.foundation.layout.PaddingValues ->
            navHostLatest.value(p)
        }
    }

    val expandDock = {
        nowPlaying?.let { np ->
            graph.playback.expand()
            // singleTop, or a dock/expand/dock/expand loop stacks a fresh entry
            // every round and Back turns into an archaeology dig.
            nav.navigate(np.returnRoute) { launchSingleTop = true }
        }
        Unit
    }

    // A phone held upright gets the docked player as a bar above its tabs; a
    // wide screen (television, tablet, a phone on its side) keeps the column
    // beside the content. A column takes width, which a portrait phone has
    // none of: it squeezed every screen into half the display and left a
    // full-height strip of black under the picture. See MiniPlayerBar.
    val screenShape = tv.enktel.app.ui.components.rememberScreenShape()
    val dockAsBar = isMobileShell && screenShape.narrow

    val shell = @Composable {
    if (isMobileShell) {
        val kidsModeOnRoot by graph.settings.kidsModeEnabled.collectAsStateWithLifecycle(initialValue = false)
        val barNow = nowPlaying?.takeIf { docked && dockAsBar }
        tv.enktel.app.ui.mobile.MobileScaffold(
            nav = nav, currentRoute = currentRoute, voiceBus = voiceBus,
            kidsModeActive = kidsModeOnRoot && currentRoute == "home",
            miniBar = barNow?.let { np ->
                {
                    tv.enktel.app.ui.player.MiniPlayerBar(
                        session = graph.playback,
                        now = np,
                        onExpand = expandDock,
                        onClose = { graph.playback.stop() },
                    )
                }
            },
        ) { padding ->
            movableNavHost(padding)
        }
    } else {
        // v1.29.0 TV cinematic phase 3 — collapsible left rail. Immersive
        // routes (players, onboarding, first-run) render bare; everything
        // else gets the rail (auto-expands on focus, collapses to 64 dp
        // icon strip when focus is in the content area).
        val kidsModeOnRoot by graph.settings.kidsModeEnabled.collectAsStateWithLifecycle(initialValue = false)
        val immersive = currentRoute == null ||
            currentRoute.startsWith("vodPlayer") ||
            currentRoute.startsWith("live?") ||
            currentRoute == "onboarding" ||
            (currentRoute == "home" && kidsModeOnRoot)
        if (immersive) {
            movableNavHost(androidx.compose.foundation.layout.PaddingValues(0.dp))
        } else {
            // The rail's contents follow the "simple menu" preference, which
            // defaults on. See SettingsStore.simpleMenu and navItemsFor.
            val simpleMenu by graph.settings.simpleMenu
                .collectAsStateWithLifecycle(initialValue = true)

            // Told once, to the people who had the long menu yesterday. See
            // SettingsStore.simpleMenuNoticeSeen for why it is not shown to a
            // fresh install.
            val menuNoticeSeen by graph.settings.simpleMenuNoticeSeen
                .collectAsStateWithLifecycle(initialValue = true)
            val toaster = tv.enktel.app.ui.components.LocalToaster.current
            LaunchedEffect(simpleMenu, menuNoticeSeen) {
                if (simpleMenu && !menuNoticeSeen) {
                    toaster.info("The menu is shorter now — everything else is under More.")
                    graph.settings.setSimpleMenuNoticeSeen(true)
                }
            }
            tv.enktel.app.ui.components.TvNavShell(
                items = tv.enktel.app.ui.components.navItemsFor(simpleMenu),
                currentRoute = currentRoute,
                focusKey = entry?.id,
                // A TV remote can't tap a floating window, and letting the dock
                // compete for D-pad focus with the grid behind it makes both
                // worse. The rail is where a TV user already goes to move
                // around, so that's where "back to what I was watching" lives.
                nowPlayingLabel = nowPlaying?.takeIf { docked }?.title,
                onNowPlaying = expandDock,
                onSelect = { route ->
                    if (currentRoute != route) {
                        // Same as the phone tab bar: sections replace each
                        // other instead of stacking, so Back from any section
                        // goes to Home rather than through every section
                        // visited, and each section comes back as it was left.
                        nav.navigate(route) {
                            popUpTo("home") { saveState = true }
                            launchSingleTop = true
                            restoreState = true
                        }
                    }
                },
            ) { padding ->
                movableNavHost(padding)
            }
        }
    }
    }
    val shellLatest = androidx.compose.runtime.rememberUpdatedState(shell)
    val movableShell = remember { androidx.compose.runtime.movableContentOf { shellLatest.value() } }

    // No focus modifier here, deliberately.
    //
    // This wrapped the shell in a focus group that was deactivated whenever an
    // overlay was up, to stop the D-pad reaching the nav rail behind the tour.
    // It crashed the app at launch on a first run — the one moment the tour is
    // visible — and because the tour could not then be dismissed, firstRunDone
    // was never written and every relaunch crashed the same way.
    //
    // The overlay now confines the D-pad itself (see FirstRunTour), which is
    // where that responsibility belongs: a component governing its own input
    // rather than reaching across the app to switch off everyone else's.
    // The docked window sits *beside* the shell, not on top of it.
    //
    // It used to be the second child of a Box, floating over whatever screen
    // was underneath. On Discover that meant a video window across the end of
    // the mood chips — the last genre unreadable and unreachable — and no
    // screen could lay itself out around it, because nothing below the
    // overlay could know it was there.
    //
    // Giving it a column of its own means the shell is measured against the
    // width that is actually left, so nothing is covered, and no screen has
    // to learn about the dock to stay out of its way. The dock still lives
    // out here rather than inside the NavHost, which is what lets playback
    // survive a change of destination.
    val np = nowPlaying
    if (docked && np != null && !dockAsBar) {
        val corner = runCatching {
            DockCorner.valueOf(dockCornerName)
        }.getOrDefault(DockCorner.BOTTOM_END)
        val dock: @Composable () -> Unit = {
            Column(
                Modifier
                    .fillMaxHeight()
                    .padding(
                        start = 12.dp, end = 12.dp, top = 12.dp,
                        // Clear the mobile tab bar rather than sitting behind it.
                        bottom = 12.dp + if (isMobileShell) 78.dp else 0.dp,
                    ),
                // The corner picks the end of the column as well as the side.
                verticalArrangement = if (DockPlacement.atBottom(corner)) {
                    Arrangement.Bottom
                } else {
                    Arrangement.Top
                },
            ) {
                MiniPlayer(
                    session = graph.playback,
                    now = np,
                    interactive = isMobileShell,
                    sizeStep = dockSizeStep,
                    corner = corner,
                    onCornerChange = { c: DockCorner -> scope.launch { graph.settings.setDockCorner(c.name) } },
                    onExpand = expandDock,
                    onClose = { graph.playback.stop() },
                )
            }
        }
        Row(Modifier.fillMaxSize()) {
            if (DockPlacement.atStart(corner)) dock()
            Box(Modifier.weight(1f).fillMaxHeight()) { movableShell() }
            if (!DockPlacement.atStart(corner)) dock()
        }
    } else {
        Box(Modifier.fillMaxSize()) { movableShell() }
    }

    // The tour waits for the welcome video — stacking a coach-mark overlay on
    // top of a playing intro would show neither properly.
    if (tourVisible && !showWelcome) {
        FirstRunTour(onFinish = {
            tourVisible = false
            scope.launch { graph.settings.setFirstRunDone(true) }
        })
    }

    if (showWelcome) {
        tv.enktel.app.ui.components.WelcomeSplash(onDone = {
            welcomeDone = true
            scope.launch { graph.settings.setWelcomeSeen(true) }
        })
    }
}

fun vodPlayerRoute(
    url: String,
    title: String,
    progressKey: String = "",
    live: Boolean = false,
    /**
     * The episode to roll into when this one ends, as a route of its own.
     *
     * Seeded by the caller when it already holds the season map, so the first
     * roll-over needs no network. It cannot carry the hop after that: the route
     * is a query string, and a route nested inside a route inside a route grows
     * unusable within three episodes. That is why [seriesId] exists — the
     * player resolves every later hop for itself. Empty for films, for the last
     * episode of a series, and for every hop the player resolved.
     */
    nextRoute: String = "",
    /** "S2 E4 · The Bells" — what the countdown card announces. */
    nextLabel: String = "",
    /**
     * Artwork for this title, carried so the player can store it with the
     * resume point.
     *
     * The player has never had it, so every `WatchProgress` row it wrote left
     * `poster` empty and the Continue Watching rail on Home rendered cards
     * with no image. It cannot be looked up afterwards either: a film's key is
     * "profileId:streamId" and could be rebuilt from the progress key, but an
     * episode's progress key carries the episode id and not the series id, so
     * there is nothing to join a series poster back to. The caller has the
     * artwork in hand; passing it is the only route that covers both.
     */
    poster: String = "",
    /**
     * The series this episode belongs to, or 0 for a film.
     *
     * Carried so the player can work out what follows the episode after next.
     * [nextRoute] only ever reaches one hop, so before this a binge stopped
     * dead after a single automatic roll-over — which from the sofa is
     * indistinguishable from autoplay not working.
     */
    seriesId: Long = 0,
    /** Which episode of [seriesId] is playing, so the successor can be found. */
    episodeId: Long = 0,
    /** The series' own name, to title the episodes the player resolves. */
    seriesName: String = "",
): String =
    "vodPlayer?url=${encode(url)}&title=${encode(title)}&pk=$progressKey&live=${if (live) 1 else 0}" +
        "&nr=${encode(nextRoute)}&nl=${encode(nextLabel)}&ps=${encode(poster)}" +
        "&sid=$seriesId&eid=$episodeId&sn=${encode(seriesName)}"

private data class Quadruple<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

/** Compact voice-answer builder shared across the many small info intents. */
private fun voiceCard(
    eyebrow: String,
    heading: String,
    lines: List<tv.enktel.app.voice.VoiceAnswerLine> = emptyList(),
    spoken: String,
): tv.enktel.app.voice.VoiceAnswer = tv.enktel.app.voice.VoiceAnswer(
    eyebrow = eyebrow, heading = heading, lines = lines, spoken = spoken,
)
