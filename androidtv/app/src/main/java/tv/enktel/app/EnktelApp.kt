package tv.enktel.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import coil3.ImageLoader
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import tv.enktel.app.data.db.AppDatabase
import tv.enktel.app.data.download.DownloadHub
import tv.enktel.app.data.prefs.SettingsStore
import tv.enktel.app.data.repo.ContentRepository
import tv.enktel.app.data.repo.EpgRepository
import tv.enktel.app.data.repo.PlaylistRepository
import tv.enktel.app.data.repo.RecommendationsRepository
import tv.enktel.app.data.repo.ScoresRepository
import tv.enktel.app.data.repo.SportsRepository
import tv.enktel.app.data.repo.WatchlistRepository
import tv.enktel.app.data.xtream.XtreamClient
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * AGP 9 ships a newer lint that flags the *type* of an exposed property, not
 * only the call that builds it. [playback] is a `PlaybackSession`, which is
 * itself `@UnstableApi`, so opting in at the assignment was no longer enough —
 * the declaration exposing that type has to opt in too. Marked here rather
 * than baselined: AppGraph really is the thing consuming media3's unstable
 * surface, and saying so is the point of the annotation.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class AppGraph(app: Application) {
    // ── what is built when ────────────────────────────────────────────
    //
    // This class was eighteen eager `val`s, so `Application.onCreate` built
    // the database handle, every repository, the download hub and the
    // playback session before the first frame could be drawn — on the main
    // thread, on a Fire TV Stick, whether or not the viewer was ever going to
    // open a film. DownloadHub was the worst of them: its `defaultRoot`
    // calls `getExternalFilesDir(...).mkdirs()`, which is disk I/O, at
    // construction.
    //
    // Everything below that is not needed to reach a first frame is `by lazy`
    // now. `settings`, `http`, `diagHttp` and `appScope` stay eager because
    // `init` uses them directly; the rest are built the first time a screen
    // asks. AppGraphLazinessTest pins the split, because the failure mode of
    // getting it wrong is invisible — nothing breaks, start-up just gets
    // slower again one `val` at a time.
    val db by lazy { AppDatabase.build(app) }
    val settings = SettingsStore(app)
    // Volatile so the health interceptor can read the latest without a Flow
    // subscription — updated whenever the setting flow emits (see below).
    @Volatile private var backupGatewaysSnapshot: List<String> = emptyList()

    /**
     * The viewer's own relay endpoint, or blank for the built-in one.
     *
     * Same reason as the gateways above: read on the failure path of any
     * request, so it cannot be a Flow subscription there.
     */
    @Volatile private var relayBaseSnapshot: String = ""

    // Read on every request by UserAgentInterceptor, so changing it in
    // Settings (or via the Panel Doctor's auto-tune) takes effect immediately
    // rather than needing the OkHttp client rebuilt.
    /**
     * The active provider's User-Agent, or blank.
     *
     * Held beside the global one rather than folded into it, so the two stay
     * separable: Settings shows which of them is actually in force, and
     * switching provider must not leave the previous provider's agent behind.
     */
    @Volatile private var profileUserAgent: String = ""
    @Volatile private var userAgentOverride: String = ""
    val http: OkHttpClient = OkHttpClient.Builder()
        // Wider timeouts so slower IPTV proxy layers (Cloudflare, IPTV-Editor,
        // reseller relays) don't trip the "unable to measure throughput" or
        // ExoPlayer's own read-timeout error before the first byte lands.
        .connectTimeout(45, TimeUnit.SECONDS)
        .readTimeout(180, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .callTimeout(0, TimeUnit.SECONDS) // unlimited overall — long VOD downloads shouldn't be capped
        .retryOnConnectionFailure(true)
        // No inherited proxy: an OS- or JVM-level one applied to every call
        // without credentials produces a 407 loop, and picking one up silently
        // is worse than refusing all of them.
        //
        // A viewer's own exit is deliberately *not* an exception here. It was,
        // briefly, via a ProxySelector — and that silently did nothing. A
        // geo-block is a healthy exchange that leaves a pooled connection
        // behind, the retry's Address compares equal, so the pooled direct
        // connection is reused and the selector is never consulted. Proxied
        // requests go out on a client of their own instead; see ProxyRoute.
        .proxy(java.net.Proxy.NO_PROXY)
        // System DNS unless the viewer turned on DNS-over-HTTPS in Settings →
        // Network. Switchable in place, so turning it on never rebuilds a
        // client or drops a warm socket; falls back to system DNS if the DoH
        // resolver itself is unreachable. See SwitchableDns.
        .dns(tv.enktel.app.data.net.SwitchableDns)
        // Negotiate with old panels *and* old devices.
        //
        // MODERN_TLS alone (OkHttp's default) restricts the cipher list, and
        // this app supports API 23 — Marshmallow-era Fire TV hardware, whose
        // TLS stack predates most of it. Plenty of IPTV panels sit behind
        // equally dated nginx builds. Offering COMPATIBLE_TLS as a fallback
        // widens the overlap at both ends. CLEARTEXT is listed because a great
        // many panels are http-only.
        //
        // This does not weaken certificate verification: the trust manager and
        // hostname verifier are untouched, only the cipher/protocol menu is
        // broader.
        .connectionSpecs(
            listOf(
                okhttp3.ConnectionSpec.MODERN_TLS,
                okhttp3.ConnectionSpec.COMPATIBLE_TLS,
                okhttp3.ConnectionSpec.CLEARTEXT,
            )
        )
        // Send a well-known media UA on every request. Many Cloudflare WAFs +
        // IPTV panels block "okhttp/*" or empty UAs with a proxy challenge
        // (which surfaces here as an unauthenticated 407). VLC's UA is the
        // industry-standard "just let it through" string for IPTV endpoints.
        .addInterceptor(
            tv.enktel.app.data.net.UserAgentInterceptor(DEFAULT_UA) {
                // Provider first, then the device-wide override. See UserAgents.
                tv.enktel.app.data.net.UserAgents.effective(
                    profile = profileUserAgent, global = userAgentOverride, default = "",
                )
            },
        )
        .addInterceptor(
            tv.enktel.app.data.net.StreamHealthInterceptor(
                gateways = { backupGatewaysSnapshot },
                // Every message this produced used to go into the default
                // empty lambda, so a stream that failed over and a stream that
                // never tried looked identical — to the viewer and to anyone
                // trying to work out which had happened.
                notify = { tv.enktel.app.data.net.StreamHealth.note(it) },
                relayBase = {
                    relayBaseSnapshot.ifBlank { tv.enktel.app.data.net.RelayUrls.DEFAULT_BASE }
                },
                streamOf = { it.tag(tv.enktel.app.player.PlaybackCalls.Tag::class.java)?.liveChannel },
                mayStillBeCounted = {
                    tv.enktel.app.data.net.LineLimits.mayStillBeCounted(android.os.SystemClock.elapsedRealtime())
                },
            )
        )
        // Adds ISRG Root X1/X2 as trust anchors on pre-7.1.1 Android, where the
        // system store predates Let's Encrypt. No-op from API 25 up. See
        // LegacyTls — system anchors are still tried first, and nothing else
        // becomes trusted.
        .let { tv.enktel.app.data.net.LegacyTls.install(it) }
        // Explicit request limits instead of OkHttp's five-per-host default,
        // which is a cap this app cannot afford on a panel that serves the
        // streams, the catalogue, the guide and the artwork from one host.
        // See HttpProfiles — this is the budget for everything that is not
        // playback or artwork, and both of those get a client of their own.
        .let { tv.enktel.app.data.net.HttpProfiles.tuneShared(it) }
        .build()

    /**
     * The same client, minus the automatic failover — for anything whose job
     * is to *report* what the panel did rather than to get a stream playing.
     *
     * [tv.enktel.app.data.net.StreamHealthInterceptor] turns a 403 into a
     * thrown `IOException` when no backup gateway is configured. That is right
     * for playback: a blocked request should fail over or fail fast, and the
     * user wants a picture, not a status code. It is exactly wrong for a
     * diagnostic. `SystemMonitor.probeLatency` documents that "403 and 404 are
     * successful round trips here" — and then never sees one, because the
     * interceptor has already converted it to a transport error. The panel
     * answers, the ping reports no reply, and the tester is sent looking for a
     * network fault that does not exist. The speed test's probes had the same
     * blind spot, which is how a reply became `HTTP 0` in the report.
     *
     * Built by removing one interceptor rather than by assembling a second
     * client, so the timeouts, TLS/cipher fallbacks, NO_PROXY and user agent
     * cannot drift from the client whose behaviour these tools exist to
     * measure.
     */
    val diagHttp: OkHttpClient = http.newBuilder()
        .apply { interceptors().removeAll { it is tv.enktel.app.data.net.StreamHealthInterceptor } }
        .build()

    /**
     * Playback's own client: the player, the zap preloader and the recorder.
     *
     * Separate from [http] for the reason [HttpProfiles] sets out — Media3
     * enqueues every media request, so a segment shares the per-host budget
     * with whatever else is talking to the same panel, and a poster grid could
     * leave the picture waiting in a queue. Derived, so it keeps the user
     * agent, the failover and the TLS policy.
     *
     * Everything that reads a stream must use *this* client and not [http].
     * The pool is what makes a warmed connection warm, and a warm-up landing
     * in a different pool from the player is a no-op nothing reports.
     */
    val streamHttp: OkHttpClient by lazy {
        tv.enktel.app.data.net.HttpProfiles.forStreaming(http)
    }

    /** Artwork's own client — bounded, and with timeouts a poster deserves. */
    val imageHttp: OkHttpClient by lazy {
        tv.enktel.app.data.net.HttpProfiles.forImages(http)
    }

    val xtream by lazy { XtreamClient(http) }
    val playlists by lazy { PlaylistRepository(db.profileDao(), settings, xtream, db.contentDao()) }
    // settings passed so a sync also folds in whatever playlist files the
    // viewer imported — they attach to a profile rather than replacing it.
    val content by lazy { ContentRepository(app, db, xtream, http, settings) }
    // settings passed so the "EPG timezone offset" chips in Settings actually
    // move the guide — before this they were written and read by nothing.
    val epg by lazy { EpgRepository(db, xtream, http, settings) }
    val sports by lazy { SportsRepository(content, epg) }
    val watchlist by lazy { WatchlistRepository(db.watchlistDao()) }
    val recommendations by lazy { RecommendationsRepository(content) }
    val mediaHub by lazy { tv.enktel.app.data.hub.MediaHubRepository(content, epg) }
    @Volatile private var sportsDbKeySnapshot: String = ScoresRepository.FREE_KEY
    val scores by lazy { ScoresRepository(http) { sportsDbKeySnapshot } }
    val trailers by lazy { tv.enktel.app.data.repo.TrailerRepository(http, settings) }
    val feed by lazy { tv.enktel.app.data.repo.EnktelFeed(http) }
    val updates by lazy { tv.enktel.app.data.update.UpdateChecker(http) }
    val downloads by lazy { DownloadHub(app, db.downloadDao(), db.profileDao(), settings, http) }

    /**
     * A client for the viewer's Real-Debrid account, built per call.
     *
     * Not a held instance: the token is a setting the viewer can change or
     * clear at any time, and a client constructed once at startup would keep
     * presenting the old one — including after they removed it.
     */
    suspend fun realDebrid(): tv.enktel.app.data.debrid.RealDebridClient =
        tv.enktel.app.data.debrid.RealDebridClient(http, settings.realDebridTokenNow())
    val discord by lazy { tv.enktel.app.data.net.DiscordAnnouncer(http, settings) }

    /**
     * Owns the ExoPlayer instance for the whole process, so playback survives
     * navigation and can keep running in the docked mini window while the user
     * browses the rest of the app. See [tv.enktel.app.player.PlaybackSession].
     */
    /**
     * Built on first use, which is always a composable.
     *
     * Its scope is `Dispatchers.Main.immediate` and the engine it later builds
     * wants a Looper, so the first touch has to be on the main thread. Every
     * call site is one — the player screens and the guide's inline preview —
     * and there is nothing in `init` or in any background worker that reaches
     * for it. Worth stating, because a future caller touching this from a
     * coroutine on IO would not fail here but several frames later, inside
     * ExoPlayer.
     */
    val playback by lazy {
        tv.enktel.app.player.PlaybackSession(
            app, streamHttp, settings,
            kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate,
            ),
        )
    }

    /**
     * Lives as long as the process. For work that must outlive the composable
     * that started it — saving a resume point as the player screen goes away,
     * for instance, where a composition-scoped scope would be cancelled at
     * exactly the wrong moment.
     */
    val appScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO,
    )

    /**
     * The start-up sweep in `init` below, as something that can be waited for.
     *
     * The sweep closes every row that says RECORDING, on the reasoning that a
     * new process cannot be recording anything yet. That stopped being safe
     * the moment an alarm could *start* the process in order to record: the
     * recorder marks its row RECORDING within milliseconds of launch, and a
     * sweep that had not run yet would find that row and mark it failed while
     * it was being written. The recorder waits for this before it touches the
     * database, so the sweep only ever sees rows from a process that is gone.
     */
    val staleRecordingsClosed: kotlinx.coroutines.Job

    init {
        // Modelled on the client that has no StreamHealthInterceptor, so a
        // proxied request differs from a direct one in nothing but its route —
        // and so a failure through the exit cannot recover into itself.
        tv.enktel.app.data.net.ProxyRoute.attach(diagHttp)

        val bgScope = appScope
        bgScope.launch {
            settings.backupGateways.collect { backupGatewaysSnapshot = it }
        }
        bgScope.launch {
            settings.relayBase.collect { relayBaseSnapshot = it }
        }
        bgScope.launch {
            settings.proxyConfig.collect { (endpoint, user, pass) ->
                tv.enktel.app.data.net.ProxyRoute.configure(
                    tv.enktel.app.data.net.ProxyRoute.parse(endpoint, user, pass),
                )
            }
        }
        bgScope.launch {
            settings.customUserAgent.collect { userAgentOverride = it }
        }
        bgScope.launch {
            settings.dnsOverHttps.collect { tv.enktel.app.data.net.SwitchableDns.mode = it }
        }
        // Follow the active provider's agent, so switching line switches it.
        bgScope.launch {
            settings.activeProfileId.collect { id ->
                profileUserAgent = runCatching {
                    db.profileDao().byId(id)?.userAgent.orEmpty()
                }.getOrDefault("")
            }
        }
        bgScope.launch {
            settings.sportsDbKey.collect {
                sportsDbKeySnapshot = it.ifBlank { ScoresRepository.FREE_KEY }
            }
        }
        // Social presence: pushes PresenceTracker.state to a user-configured
        // Discord webhook — no-op when the URL is blank.  Debounces at 15 s
        // so scrubbing doesn't spam the channel.
        tv.enktel.app.data.net.DiscordWebhookPublisher(
            http, settings.discordWebhook,
        ).startIn(bgScope)
        // Keep the NavSounds master flag mirrored to the ui-sounds pref so
        // navigation earcons instantly go silent when the toggle is off.
        bgScope.launch {
            settings.uiSoundsEnabled.collect {
                tv.enktel.app.ui.components.NavSounds.enabled = it
            }
        }
        // Recordings can't survive the process dying — the foreground service
        // goes with it. Rows left claiming RECORDING would otherwise show a
        // permanent "● REC" badge and a Stop button with nothing to stop.
        // A partial recording with real content is still watchable, so anything
        // that got past the service's own 5 MB "worth keeping" threshold is
        // closed as DONE rather than thrown away as FAILED.
        staleRecordingsClosed = bgScope.launch {
            try {
                val dao = db.recordingDao()
                dao.inFlight().forEach { rec ->
                    val bytes = runCatching {
                        if (rec.filePath.isNotBlank()) java.io.File(rec.filePath).length() else 0L
                    }.getOrDefault(0L)
                    dao.update(
                        rec.copy(
                            status = if (bytes > 5L shl 20) "DONE" else "FAILED",
                            sizeBytes = bytes,
                        )
                    )
                }
            } catch (_: Throwable) { /* best effort — never block start-up */ }
            // Alarms do not survive a reboot. Whatever started this process,
            // put back the ones for recordings still waiting for their time.
            try {
                tv.enktel.app.dvr.RecordingAlarms.rearmAll(app, db.recordingDao())
            } catch (_: Throwable) { /* likewise */ }
        }
    }
}

/**
 * [SingletonImageLoader.Factory] so Coil's shared loader is built here rather
 * than discovered.
 *
 * Coil 3 splits the network fetcher into its own artifact and finds it
 * through a `META-INF/services` entry. That works, but R8 renames both the
 * interface and the file, and a fetcher that fails to register does not throw
 * — every poster and channel logo simply resolves to nothing, in release
 * builds only. Registering it explicitly takes that whole question off the
 * table.
 *
 * Handing it [AppGraph.imageHttp] matters for its own sake: that client is
 * derived from the app-wide one, so it carries the VLC user agent panels are
 * whitelisted against, the NO_PROXY setting that avoids 407 loops, and the TLS
 * list that keeps API 23 hardware working. A Coil-built client would have none
 * of it, and artwork hosted on the same panel as the streams would fail for
 * reasons nothing in the app could explain.
 *
 * It is *derived* rather than shared because Coil enqueues every fetch, and a
 * shared dispatcher meant thirty posters could hold every per-host slot the
 * player needed for its next segment. See [tv.enktel.app.data.net.HttpProfiles].
 */
class EnktelApp : Application(), SingletonImageLoader.Factory {
    lateinit var graph: AppGraph
        private set

    override fun newImageLoader(context: PlatformContext): ImageLoader =
        ImageLoader.Builder(context)
            .components {
                add(OkHttpNetworkFetcherFactory(callFactory = { graph.imageHttp }))
            }
            // Fade artwork in rather than letting it snap.
            //
            // This app draws thousands of channel logos and VOD posters, all
            // arriving at different moments over a domestic connection, and
            // every one of them appeared as an instant pop from the placeholder
            // to the image. A grid settling in is a dozen unrelated pops, which
            // is a large part of why a fully-populated screen looked cheap even
            // when every individual element was fine.
            //
            // 220 ms: long enough to register as a fade, short enough that a
            // cached image still feels immediate on a Fire TV Stick.
            .crossfade(220)
            // Memory budget, sized for the device this actually runs on.
            //
            // A Fire TV Stick Lite has 1 GB of RAM for the entire system, and
            // Coil's default memory cache takes a fifth of what the app is
            // allowed. A catalogue browse pulls thousands of posters and
            // channel logos through that cache, and the app is simultaneously
            // holding an ExoPlayer, its buffers and a Room database — so the
            // default is a slow walk towards an OOM on exactly the hardware
            // this is built for. 15 % leaves room for the player, which is the
            // part the user will actually notice failing.
            .memoryCache {
                coil3.memory.MemoryCache.Builder()
                    .maxSizePercent(context, 0.15)
                    .build()
            }
            // allowRgb565, *not* bitmapConfig(RGB_565).
            //
            // The obvious way to halve the bytes per pixel is to set
            // bitmapConfig directly, and it is wrong here. Coil applies an
            // explicit bitmapConfig with no alpha guard at all — it goes
            // straight to inPreferredConfig — and RGB_565 has no alpha channel.
            // Channel logos are overwhelmingly PNGs with transparency, so a
            // blanket RGB_565 would have flattened every one of them onto
            // whatever happened to be behind it. (Checked in the decoder
            // bytecode rather than assumed; the alpha branch only exists on the
            // allowRgb565 path.)
            //
            // allowRgb565 asks Coil to downgrade only where it is safe: JPEGs,
            // which are opaque by definition. That is posters and backdrops —
            // the large images that actually dominate the cache — while logos
            // keep their alpha. Half the memory on the half that matters.
            .allowRgb565(true)
            .build()

    override fun onCreate() {
        super.onCreate()
        // First, before the object graph exists. A crash while building the
        // graph is exactly the case that leaves a tester with a dead app and
        // nothing to send us, so the black box has to be running before
        // anything that could fail.
        tv.enktel.app.data.diag.CrashLog.install(this)
        graph = AppGraph(this)

        // Re-sync the playlist and the guide when the app comes to the front.
        //
        // "Each time the app is opened after closing it" is a cold start for a
        // killed process — but a stick often keeps the process and just brings
        // the activity back, which to the viewer is the same "opening the app"
        // and should refresh the same way. One foreground detector covers
        // both: the first activity to start fires it on a cold launch, and the
        // 0 -> 1 transition fires it on every return from the background.
        // AutoRefresh decides whether anything is actually due.
        registerActivityLifecycleCallbacks(ForegroundWatcher { onAppForegrounded() })

        // Everything below is optional infrastructure: thermal monitoring,
        // network classification, the system monitor's context, the EPG
        // refresh schedule and the DVR notification channel. None of it is
        // needed to show a screen, and each one talks to a platform service
        // whose behaviour differs across the eight Android versions this app
        // supports — the app runs on Fire OS 6 and on current phones from the
        // same binary.
        //
        // They were called bare, so a throw in any of them killed the app
        // before the first frame, on the devices where that platform service
        // behaves unusually. That is the worst possible failure mode for the
        // least important code: an app that will not start at all because its
        // temperature sensor hookup did not like something.
        //
        // Each is isolated and its failure named in the log. If one of these is
        // ever the reason a device misbehaves, `adb logcat -s EnktelApp` says
        // which — and the app still starts.
        //
        // And each now runs once the main thread has gone idle, which is after
        // the first frame. They were called inline here, so five platform
        // hookups — one of them a WorkManager enqueue, which opens its own
        // database — sat between `onCreate` and anything being drawn. Nothing
        // in the list is needed to draw a screen: the thermal guard and the
        // network classifier are consulted during playback, the system monitor
        // does not sample until its screen asks, the EPG schedule is a
        // once-a-day job, and the notification channel is needed the first
        // time a recording starts.
        //
        // An idle handler rather than a background thread: these are the same
        // calls on the same thread as before, just later, so nothing that was
        // relying on being on the main thread stops doing so. Returning false
        // takes it off the queue, so this runs once.
        android.os.Looper.myQueue().addIdleHandler {
            startupStep("thermal guard") { tv.enktel.app.data.net.ThermalGuard.install(this) }
            startupStep("network class") { tv.enktel.app.data.net.NetworkClass.install(this) }
            // Hands the monitor an application Context. It doesn't sample until
            // the System Monitor screen asks it to — see SystemMonitor.start().
            startupStep("system monitor") { tv.enktel.app.data.net.SystemMonitor.install(this) }
            startupStep("epg schedule") { tv.enktel.app.data.epg.EpgRefreshWorker.schedule(this) }
            // Built here rather than left to the Downloads screen.
            //
            // DownloadHub's constructor is not just allocation: it reconciles
            // downloads the last process was killed mid-way through, and it
            // starts watching for unmetered Wi-Fi so a "wait for Wi-Fi" queue
            // resumes on its own. Making it `by lazy` moved both of those to
            // "whenever the viewer next opens Downloads", which for a queue
            // waiting on Wi-Fi is indistinguishable from the feature not
            // working. It is still off the first-frame path — it just happens
            // a few hundred milliseconds later instead of never.
            startupStep("downloads") { graph.downloads }
            startupStep("dvr channel") {
                if (Build.VERSION.SDK_INT >= 26) {
                    val nm = getSystemService(NotificationManager::class.java)
                    nm.createNotificationChannel(
                        NotificationChannel(DVR_CHANNEL, "DVR Recordings", NotificationManager.IMPORTANCE_LOW)
                    )
                }
            }
            false
        }
    }

    /**
     * Runs one optional piece of startup wiring, and lets the app live if it
     * fails. Deliberately not silent — a swallowed exception that nobody can
     * see is how a real fault turns into a mystery.
     */
    /**
     * Last time [onAppForegrounded] launched a refresh attempt. A cheap
     * in-memory debounce so a flurry of activity transitions does not start a
     * storm of coroutines; the real floor that bounds network cost lives in
     * [tv.enktel.app.data.repo.AutoRefresh].
     */
    @Volatile private var lastForegroundRefreshMs = 0L

    private fun onAppForegrounded() {
        val now = System.currentTimeMillis()
        if (now - lastForegroundRefreshMs < 60_000) return
        lastForegroundRefreshMs = now
        graph.appScope.launch { autoRefreshOnOpen() }
    }

    /**
     * Re-sync the catalogue and the guide if the viewer's interval says they
     * are due. See [tv.enktel.app.data.repo.AutoRefresh] for the decision and
     * why "every open" is a safe default.
     *
     * Entirely best-effort and off the first-frame path: a panel that cannot
     * be reached leaves what is already stored, and the next foreground or the
     * periodic worker tries again.
     */
    private suspend fun autoRefreshOnOpen() {
        try {
            val profile = graph.playlists.activeProfile() ?: return
            // The very first sync belongs to onboarding and Home, which show a
            // progress message; starting a second download behind that one
            // helps nobody.
            if (profile.lastSync == 0L) return
            val interval = graph.settings.autoRefreshHoursNow()
            if (interval == tv.enktel.app.data.repo.AutoRefresh.OFF) return
            val now = System.currentTimeMillis()

            val catalogueEmpty = graph.db.contentDao().channelCount(profile.id) == 0
            if (tv.enktel.app.data.repo.AutoRefresh.due(profile.lastSync, now, interval, catalogueEmpty)) {
                runCatching {
                    graph.content.refreshAll(profile)
                    graph.playlists.markSynced(profile)
                }
            }

            // Re-read the profile before the guide: an M3U sync writes the
            // playlist's guide URL onto it, so the `profile` captured above may
            // still carry the blank it was created with.
            val synced = graph.playlists.byId(profile.id) ?: profile
            val epgLast = graph.settings.epgLastSync()
            val epgEmpty = graph.db.epgDao().count(profile.id) == 0
            if (tv.enktel.app.data.repo.AutoRefresh.due(epgLast, now, interval, epgEmpty)) {
                runCatching {
                    graph.epg.refreshAndAutoFix(synced)
                    graph.settings.setEpgLastSync(System.currentTimeMillis())
                }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best effort — the next foreground or the periodic worker retries.
        }
    }

    private inline fun startupStep(name: String, block: () -> Unit) {
        runCatching(block).onFailure {
            android.util.Log.w("EnktelApp", "startup step '$name' failed; continuing without it", it)
            // Recorded as well as logged. "The app starts now" is only half an
            // answer — a caught failure here means a subsystem is quietly off,
            // and the tester who can see which one is the tester who can tell
            // us. Settings ▸ About shows this without needing a computer.
            tv.enktel.app.data.diag.CrashLog.noteStartupFailure(name, it)
        }
    }

    companion object {
        const val DVR_CHANNEL = "dvr"
    }
}

/** Public so the ExoPlayer HTTP data source and the SpeedTestEngine probe
 *  can send the exact same UA the OkHttp client sends. Kept identical to
 *  what VLC 3 ships as its default network UA — WAF profiles that whitelist
 *  IPTV traffic universally allow it. */
const val DEFAULT_UA: String = "VLC/3.0.20 LibVLC/3.0.20"
