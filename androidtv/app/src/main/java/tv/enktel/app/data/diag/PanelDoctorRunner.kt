package tv.enktel.app.data.diag

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.enktel.app.AppGraph
import tv.enktel.app.data.catchup.CatchupUrls
import tv.enktel.app.data.db.Profile

/**
 * Owns a Panel Doctor run for as long as the process lives.
 *
 * The run used to belong to the screen: its "running" flag was composable
 * state and its coroutine came from the screen's scope. Leaving Diagnostics
 * part-way through forgot the flag, coming back showed an idle button, and a
 * second press started a second run alongside the first — two sets of stream
 * checks on one line. Held here, there is one run, it survives navigation, and
 * the screen only reads its progress.
 */
// PlaybackSession is @UnstableApi, as everything that touches media3 is; the
// lint check wants androidx.annotation.OptIn rather than Kotlin's.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object PanelDoctorRunner {

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running.asStateFlow()

    private val _status = MutableStateFlow("")
    val status: StateFlow<String> = _status.asStateFlow()

    /** Why the last press did not run, when it did not. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()

    /**
     * Starts a run unless one is already going.
     *
     * [stopPlaybackFirst] is the viewer's own choice from the button that says
     * so: it hands this device's stream back before checking, because checking
     * alongside it would be the second connection.
     */
    fun start(graph: AppGraph, profile: Profile, force: Boolean, stopPlaybackFirst: Boolean = false) {
        if (_running.value) return
        _running.value = true
        _notice.value = null
        _status.value = "Starting…"
        graph.appScope.launch {
            try {
                if (stopPlaybackFirst) {
                    _status.value = "Stopping playback…"
                    // The player lives on the main thread.
                    withContext(Dispatchers.Main) { graph.playback.releaseConnectionSlot() }
                    // Let the panel notice the socket closed before the first check.
                    delay(PanelDoctor.SETTLE_MS)
                }
                val ran = DiagnosticLine.tryHold("Panel Doctor") { runOnce(graph, profile, force) }
                if (ran == null) {
                    _notice.value = "The connection test is using the line. Run Panel Doctor once it finishes."
                }
            } catch (e: Exception) {
                // A diagnostic that throws when the thing it diagnoses is
                // broken is useless exactly when it is needed.
                DiagnosticsCache.store(
                    PanelReport(
                        profileId = profile.id,
                        ranAtMs = System.currentTimeMillis(),
                        error = e.message ?: e.javaClass.simpleName,
                    ),
                    DiagnosticsCache.lineHash(profile.server, profile.username),
                    runCatching { currentSettings(graph) }.getOrDefault(PlaybackSettings()),
                )
            } finally {
                _running.value = false
                _status.value = ""
            }
        }
    }

    suspend fun currentSettings(graph: AppGraph) = PlaybackSettings(
        streamFormat = graph.settings.streamFormat.first(),
        bufferProfile = graph.settings.bufferProfile.first(),
        decoderMode = graph.settings.decoderMode.first(),
        vodForceMp4 = graph.settings.vodForceMp4.first(),
        liveShiftEnabled = graph.settings.liveShiftEnabled.first(),
        customUserAgent = graph.settings.customUserAgent.first(),
        vodBufferProfile = graph.settings.vodBufferProfile.first(),
        liveBufferProfile = graph.settings.liveBufferProfile.first(),
        vodMinBufferMs = graph.settings.vodMinBufferMs.first(),
        vodMaxBufferMs = graph.settings.vodMaxBufferMs.first(),
        vodPlaybackMs = graph.settings.vodPlaybackMs.first(),
        vodRebufferMs = graph.settings.vodRebufferMs.first(),
        liveMinBufferMs = graph.settings.liveMinBufferMs.first(),
        liveMaxBufferMs = graph.settings.liveMaxBufferMs.first(),
        livePlaybackMs = graph.settings.livePlaybackMs.first(),
        liveRebufferMs = graph.settings.liveRebufferMs.first(),
        allocatorSizeKb = graph.settings.allocatorSizeKb.first(),
    )

    private suspend fun runOnce(graph: AppGraph, profile: Profile, force: Boolean) {
        val settings = currentSettings(graph)
        val channels = runCatching { graph.content.channels(profile.id).first() }
            .getOrDefault(emptyList())
            .filter { !it.isRadio }
        val lastKey = runCatching { graph.settings.lastChannel.first() }.getOrDefault("")

        // The channel the viewer last watched is the best sample there is: it
        // is known to exist and known to matter. The first channel in the
        // playlist was the old choice, and on a line whose list opens with an
        // off-air feed it made a healthy panel look broken.
        val liveCh = channels.firstOrNull { it.key == lastKey } ?: channels.firstOrNull()
        val liveUrl = liveCh?.let {
            runCatching { graph.content.liveUrl(profile, it, settings.streamFormat) }.getOrNull()
        }

        val movie = runCatching { graph.content.recentMovies(profile.id, 1).first().firstOrNull() }
            .getOrNull()
            ?: runCatching { graph.content.movies(profile.id).first().firstOrNull() }.getOrNull()
        val vodUrl = movie?.let { runCatching { graph.content.vodUrl(profile, it) }.getOrNull() }

        // Catch-up through the player's own URL builder, so the check tries
        // exactly what pressing play on an archived programme would.
        val archiveChannels = channels.filter { it.archiveDays > 0 || it.hasArchive }
        val catchCh = archiveChannels.firstOrNull { it.key == lastKey && CatchupUrls.isSupported(profile, it) }
            ?: archiveChannels.firstOrNull { CatchupUrls.isSupported(profile, it) }
        val nowMs = System.currentTimeMillis()
        val catchStart = (nowMs - 30 * 60_000L) / 60_000L * 60_000L
        val catchupUrls = catchCh?.let {
            runCatching { CatchupUrls.candidates(profile, it, catchStart, catchStart + 5 * 60_000L) }
                .getOrDefault(emptyList())
        }.orEmpty()

        val samples = PanelDoctor.Samples(
            liveUrl = liveUrl,
            liveName = liveCh?.name.orEmpty(),
            vodUrl = vodUrl,
            vodName = movie?.name.orEmpty(),
            catchupUrls = catchupUrls,
            catchupChannel = catchCh?.name.orEmpty(),
            catchupScheme = catchCh?.let { CatchupUrls.schemeOf(profile, it) } ?: CatchupScheme.UNKNOWN,
            channelsWithArchive = archiveChannels.size,
        )

        // Cache is keyed on the line actually being probed, so it is only
        // consultable once the sample URLs are known.
        val hash = DiagnosticsCache.lineHash(
            profile.server, profile.username, liveUrl, vodUrl, catchupUrls.firstOrNull(),
        )
        if (!force && DiagnosticsCache.cached(hash, settings) != null) return

        // Sample what the guide claims is on air right now across a handful of
        // channels — enough for a median, cheap enough not to matter.
        val nowProgrammes = mutableListOf<Pair<Long, Long>>()
        runCatching {
            channels.filter { it.epgId.isNotBlank() }.take(8).forEach { ch ->
                graph.db.epgDao().nowNext(profile.id, ch.epgId, nowMs, 1)
                    .forEach { nowProgrammes += it.startMs to it.endMs }
            }
        }

        val r = PanelDoctor.run(
            // Diagnostics client: a 403 from the panel is a finding to report,
            // not a condition to fail over out of. See AppGraph.diagHttp.
            http = graph.diagHttp,
            profile = profile,
            xtream = graph.xtream,
            samples = samples,
            nowProgrammes = nowProgrammes,
            settings = settings,
            playbackHoldsLine = { tv.enktel.app.data.net.LineLimits.playbackHoldsLine.value },
            downloadsActive = { runCatching { graph.downloads.hasActiveTransfers() }.getOrDefault(false) },
            onProgress = { _status.value = it },
        )
        DiagnosticsCache.store(r, hash, settings)
    }
}
