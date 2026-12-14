package tv.enktel.app.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import kotlinx.coroutines.launch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import tv.enktel.app.AppGraph
import tv.enktel.app.R
import tv.enktel.app.data.TimeFormat
import tv.enktel.app.data.db.Movie
import tv.enktel.app.data.db.Profile
import tv.enktel.app.ui.components.ContentRail
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.PosterCard
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.vodPlayerRoute

// Lint false-positive: produceState's vararg-keys overload isn't recognized by the
// ProduceStateDoesNotAssignValue detector even though every producer below assigns `value`.
@Suppress("ProduceStateDoesNotAssignValue")
/** How many channels Home's "All Channels" rail shows. */
private const val HOME_CHANNEL_RAIL = 30

@Composable
fun HomeScreen(graph: AppGraph, nav: NavHostController) {
    val profile by produceState<Profile?>(initialValue = null) {
        value = graph.playlists.activeProfile()
    }
    val p = profile ?: return
    val homeScope = androidx.compose.runtime.rememberCoroutineScope()

    val continueWatching by remember(p.id) { graph.content.continueWatching(p.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    // Resume points written before the player carried artwork have no poster,
    // and this is the screen that shows them. Films can be matched back to the
    // catalogue; the rail redraws itself when the UPDATE lands, because the
    // query above is a Flow. See UserDao.backfillProgressArtwork.
    LaunchedEffect(p.id) { graph.content.backfillProgressArtwork(p.id) }
    val favChannels by remember(p.id) { graph.content.favoriteChannels(p.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val recentMovies by remember(p.id) { graph.content.recentMovies(p.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val favMovies by remember(p.id) { graph.content.favoriteMovies(p.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    // Thirty rows, because thirty is what the rail shows. This collected the
    // whole channel table — twenty thousand full rows on a large line — to
    // call `.take(30)` on it.
    val allChannels by remember(p.id) { graph.content.channelsHead(p.id, HOME_CHANNEL_RAIL) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val recordings by remember() { graph.db.recordingDao().all() }.collectAsStateWithLifecycle(initialValue = emptyList())
    val recentRecordings = remember(recordings) {
        recordings.filter { it.status == "DONE" && it.filePath.isNotBlank() }.sortedByDescending { it.startMs }.take(10)
    }

    val watchlist by remember(p.id) { graph.watchlist.all(p.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    // v1.25.0 — one aggregated computation with cross-rail dedup so a
    // single title no longer shows up in five rails at once. See
    // RecommendationsRepository.homeRails().
    var rails by remember { mutableStateOf<tv.enktel.app.data.repo.RecommendationsRepository.HomeRails?>(null) }
    val today = remember { java.util.Calendar.getInstance().get(java.util.Calendar.DAY_OF_YEAR) }
    LaunchedEffect(p.id, today) {
        try {
            rails = graph.recommendations.homeRails(p.id)
        } catch (_: Throwable) {}
    }
    val becauseYouWatched = rails?.becauseYouWatched ?: emptyList()
    val trending = rails?.trending ?: emptyList()
    val topPicks = rails?.topPicks ?: emptyList()
    val newThisWeek = rails?.newThisWeek ?: emptyList()
    val justAdded = rails?.justAdded ?: emptyList()
    val latestReleases = rails?.latestReleases ?: emptyList()
    val moodGritty = rails?.moodGritty ?: emptyList()
    val moodLateNight = rails?.moodLateNight ?: emptyList()
    val moodFastPaced = rails?.moodFastPaced ?: emptyList()
    val moodMindBending = rails?.moodMindBending ?: emptyList()
    val moodFeelGood = rails?.moodFeelGood ?: emptyList()
    val topRated = rails?.topRated ?: emptyList()
    val documentaries = rails?.documentaries ?: emptyList()
    val newSeries = rails?.newSeries ?: emptyList()

    // If the profile has never finished its first sync (e.g. onboarding was interrupted),
    // kick off content + EPG sync in the background. Only key on p.id — depending on
    // allChannels.size caused the LaunchedEffect to restart mid-sync, which cancelled the
    // EPG download and (because runCatching also swallows CancellationException) left an
    // "EPG failed: The coroutine scope left the composition" banner stuck on-screen forever.
    var syncing by remember(p.id) { mutableStateOf(false) }
    var syncStatus by remember(p.id) { mutableStateOf("") }
    var syncTriggered by remember(p.id) { mutableStateOf(false) }
    LaunchedEffect(p.id) {
        if (syncTriggered || p.lastSync != 0L) return@LaunchedEffect
        syncTriggered = true
        syncing = true
        syncStatus = "Downloading your playlist…"
        // Whether the *catalogue* came down. The guide below is allowed to fail
        // on its own without costing the channels their sync stamp.
        var catalogueOk = false
        try {
            runCatching { graph.feed.invalidate() }
            val summary = graph.content.refreshAll(p)
            catalogueOk = true
            syncStatus = "Downloading TV guide… ($summary)"
        } catch (ce: kotlinx.coroutines.CancellationException) { throw ce
        } catch (e: Exception) { syncStatus = "Sync failed: ${e.message ?: "unknown"}" }
        try {
            // Re-read the row rather than reusing `p`. An M3U playlist declares
            // its guide in the header, and refreshM3u writes that onto the
            // profile as it parses — so on a first sync the `p` captured up
            // there still has the blank epgUrl it was created with, and
            // EpgRepository.refresh returns 0 without fetching anything. The
            // guide then stayed empty for good, because this whole block only
            // runs while lastSync is 0.
            val synced = graph.playlists.byId(p.id) ?: p
            graph.epg.refreshAndAutoFix(synced)
            syncStatus = "Ready"
        } catch (ce: kotlinx.coroutines.CancellationException) { throw ce
        } catch (e: Exception) { syncStatus = "EPG failed: ${e.message ?: "unknown"}" }
        // Only a sync that actually landed gets the stamp. This block is gated
        // on `p.lastSync != 0L`, so stamping a failure retired the profile from
        // ever syncing again: one bad download and the app opened on an empty
        // catalogue for good, with nothing on screen to say why or any way to
        // retry short of re-adding the playlist.
        if (catalogueOk) runCatching { graph.playlists.markSynced(p) }
        kotlinx.coroutines.delay(1600)
        syncing = false
        syncStatus = ""
    }

    val heroItems = remember(favMovies, recentMovies) {
        (favMovies + recentMovies).distinctBy { it.key }.filter { it.poster.isNotBlank() }.take(5)
    }
    // Titles already given prime placement in the hero should not turn up again
    // three rows further down. The rails dedupe against each other, but the hero
    // is built separately, so nothing used to stop it repeating itself.
    val heroKeys = remember(heroItems) { heroItems.map { it.key }.toHashSet() }
    val liveNow = remember(favChannels, allChannels) { favChannels.ifEmpty { allChannels }.take(12) }

    // Rails are built from the panel's own VOD data — titles, years,
    // ratings and the provider's `added` timestamp all arrive with the
    // catalogue. The enktel.tv published feed used to drive Latest
    // Releases and Coming Soon, and that was the bug: it advertised films
    // from the wider world that this line does not carry, so the rails
    // showed titles the subscriber did not have and could not open.
    val todayEpochDay = remember { tv.enktel.app.data.repo.EnktelFeed.todayEpochDay() }

    var clock by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        while (true) {
            clock = TimeFormat.now("HH:mm · EEE d MMM")
            delay(30_000)
        }
    }

    // v1.28.0 — install a shared FocusedPosterState so every PosterCard on
    // this screen can crossfade the Ambilight backdrop to its own artwork
    // after a 220 ms dwell. Falls back to the current hero when nothing is
    // focused (fresh screen, empty rail, etc.).
    val focusedPoster = tv.enktel.app.ui.components.rememberFocusedPosterState()

    // Pull-to-refresh (phone only — a D-pad can't over-scroll). Re-runs the same
    // catalogue + guide sync the first-run effect above does, so the gesture
    // every phone user reaches for actually fetches the latest.
    var manualRefreshing by remember(p.id) { mutableStateOf(false) }
    val onPullRefresh = {
        if (!manualRefreshing && !syncing) {
            manualRefreshing = true
            homeScope.launch {
                try {
                    runCatching { graph.feed.invalidate() }
                    graph.content.refreshAll(p)
                    val synced = graph.playlists.byId(p.id) ?: p
                    graph.epg.refreshAndAutoFix(synced)
                    runCatching { graph.playlists.markSynced(p) }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Exception) { /* best-effort; rails are Flows and redraw */ }
                manualRefreshing = false
            }
        }
        Unit
    }

    androidx.compose.runtime.CompositionLocalProvider(
        tv.enktel.app.ui.components.LocalFocusedPoster provides focusedPoster,
    ) {
    // Ambilight glow: extract dominant colour from the currently-focused
    // poster (or the hero banner if nothing is focused yet) and bleed it
    // behind the whole Home layout as a soft radial wash.  Sits in a Box
    // below the LazyColumn so it never intercepts touches.
    tv.enktel.app.ui.components.PullRefreshBox(
        refreshing = manualRefreshing,
        onRefresh = onPullRefresh,
        modifier = Modifier.fillMaxSize(),
        enabled = tv.enktel.app.BuildConfig.FLAVOR == "mobile",
    ) {
        val heroPoster = heroItems.firstOrNull()?.poster
        val backdropUrl = focusedPoster.currentUrl ?: heroPoster
        tv.enktel.app.ui.components.AmbilightGlow(
            imageUrl = backdropUrl,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    // One left edge for the page. The logo row and the tiles were pinned at
    // 48 dp, the rails took their gutter from ScreenShape (58 dp on a
    // television, 16 dp on a phone), and the footer was back at 48 — so on a
    // handset the logo sat 32 dp to the right of everything under it, and on a
    // television the rail headings sat 10 dp to the right of the tiles above.
    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val gutter = shape.padH
    LazyColumn(
        Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(if (shape.narrow) 22.dp else 26.dp),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 28.dp),
    ) {
        if (heroItems.isNotEmpty()) {
            item(key = "hero", contentType = "hero") {
                HeroBanner(
                    items = heroItems, clock = clock, nav = nav, graph = graph, profile = p,
                    resumeKeys = remember(continueWatching) {
                        continueWatching.filter { it.kind == "vod" }.map { "${it.profileId}:${it.refId}" }.toHashSet()
                    },
                )
            }
        } else {
            item(key = "masthead", contentType = "masthead") {
                Row(
                    Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = shape.padV, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = painterResource(R.drawable.logo_full),
                        contentDescription = "EnkTel",
                        modifier = Modifier.width(if (shape.narrow) 132.dp else 170.dp),
                    )
                    Spacer(Modifier.weight(1f))
                    // A phone has a clock in its status bar, an inch above
                    // this one. A television has no other.
                    if (!shape.narrow) Text(clock, color = EnktelTextDim, style = tv.enktel.app.ui.theme.EnktelType.body)
                }
            }
        }
        // Four categories and a search, above Continue Watching.
        //
        // See CategoryTiles for why this is back after the eleven-pill row was
        // removed: the rail is six entries now rather than fourteen, so this
        // is no longer a second copy of the menu — and every IPTV app these
        // subscribers came from opens on exactly this.
        // v1.89: the redesign goes hero → Live Now → Continue Watching on TV,
        // so the category tiles stay on mobile only.
        if (tv.enktel.app.BuildConfig.FLAVOR == "mobile") item(key = "tiles", contentType = "tiles") {
            val mobile = true
            CategoryTiles(
                padHoriz = gutter,
                compact = mobile,
                expiry = tv.enktel.app.data.repo.Subscribe.expiryNotice(
                    daysLeft = if (p.expiresAt > 0) {
                        ((p.expiresAt - System.currentTimeMillis()) / 86_400_000L).toInt()
                    } else {
                        -1
                    },
                    expired = p.expiresAt in 1..System.currentTimeMillis(),
                    t = tv.enktel.app.i18n.LocalStrings.current,
                ),
                onSelect = { route -> nav.navigate(route) { launchSingleTop = true } },
            )
        }

        // The eleven-pill hub row that used to sit here is still gone.
        //
        // It was eleven pill cards — Live TV, TV Guide, Movies, Series, Sports,
        // Watchlist, Downloads, Recordings, Catch-Up, Search, Settings — and
        // every single one of them is already a permanent entry in the shell's
        // navigation: the rail on TV, the tab bar plus its More sheet on mobile.
        // So Home opened with a complete second copy of the menu that was
        // visible three centimetres to its left, and the first thing a D-pad
        // met on the screen was a row of shortcuts rather than the user's
        // content.
        //
        // Nothing is lost by removing it (the nav reaches all eleven from every
        // screen, not just this one) and two things are gained: Home starts on
        // Continue Watching, and a screenful of vertical space comes back —
        // which is most of what made Home feel cramped in landscape.
        // Live Now — Trending Channels: favourites first, otherwise the head of
        // the lineup, each with what is on and how far through it is.
        if (liveNow.isNotEmpty()) {
            item(key = "hdr-on-now", contentType = "sectionHeader") { HomeSectionHeader("On now", gutter) }
        }
        if (liveNow.isNotEmpty()) {
            item(key = "liveNow", contentType = "liveNow") {
                var nowByEpg by remember { mutableStateOf<Map<String, tv.enktel.app.data.db.EpgProgram>>(emptyMap()) }
                LaunchedEffect(liveNow, p.id) {
                    val ids = liveNow.map { it.epgId }.filter { it.isNotBlank() }.distinct()
                    if (ids.isEmpty()) return@LaunchedEffect
                    val t = System.currentTimeMillis()
                    nowByEpg = runCatching {
                        graph.epg.window(p.id, ids, t - 4 * 3_600_000L, t + 3_600_000L)
                            .mapNotNull { (id, list) -> list.firstOrNull { t in it.startMs..it.endMs }?.let { id to it } }
                            .toMap()
                    }.getOrDefault(emptyMap())
                }
                val nowMs = System.currentTimeMillis()
                ContentRail("Live Now — Trending Channels", liveNow, key = { it.key }) { ch ->
                    val prog = nowByEpg[ch.epgId]
                    tv.enktel.app.ui.components.LiveNowCard(
                        name = ch.name,
                        logo = ch.logo,
                        nowTitle = prog?.title,
                        progress = prog?.let {
                            tv.enktel.app.data.epg.NowPlaying.progress(it.startMs, it.endMs, nowMs)
                        },
                        onClick = { nav.navigate("live?ch=${ch.key}") },
                    )
                }
            }
        }
        if (continueWatching.isNotEmpty() || watchlist.isNotEmpty()) {
            item(key = "hdr-jump-back-in", contentType = "sectionHeader") { HomeSectionHeader("Jump back in", gutter) }
        }
        if (continueWatching.isNotEmpty()) {
            item(key = "rail-0", contentType = "rail") {
                ContentRail(
                    "Continue Watching", continueWatching,
                    subtitle = "pick up where you left off",
                    key = { it.key },
                ) { cw ->
                    // The percentage used to be appended to the subtitle as
                    // text. It is now the bar along the bottom of the card,
                    // which is the same fact stated in a form that survives a
                    // ten-foot viewing distance, so the subtitle goes back to
                    // saying what the action is.
                    val frac = tv.enktel.app.data.repo.ResumePolicy
                        .percent(cw.positionMs, cw.durationMs)
                        ?.let { it / 100f } ?: 0f
                    PosterCard(
                        title = cw.name,
                        imageUrl = cw.poster,
                        subtitle = "Resume",
                        wide = true,
                        progress = frac,
                        // The series identity travels with the row, so resuming
                        // an episode here rolls into the next one the same way
                        // starting it from the series screen does. Films carry
                        // 0 and are unaffected.
                        onClick = {
                            nav.navigate(
                                vodPlayerRoute(
                                    cw.url, cw.name, cw.key, poster = cw.poster,
                                    seriesId = cw.seriesId,
                                    episodeId = if (cw.seriesId != 0L) cw.refId else 0L,
                                    seriesName = cw.seriesName,
                                ),
                            )
                        },
                    )
                }
            }
        }
        if (watchlist.isNotEmpty()) {
            item(key = "rail-1", contentType = "rail") {
                ContentRail(
                    "My Watchlist", watchlist.take(15),
                    key = { it.key },
                ) { w ->
                    PosterCard(
                        title = w.name, imageUrl = w.poster,
                        subtitle = if (w.kind == "series") "Series" else "Movie",
                        onClick = {
                            if (w.kind == "vod") nav.navigate("movie/${w.profileId}:${w.refId}")
                            else nav.navigate("seriesDetails/${w.profileId}:${w.refId}")
                        },
                    )
                }
            }
        }
        // Sits above Latest Releases on purpose: this is the one rail that is
        // literally "what turned up in the last playlist refresh", which is
        // what people open the app to find. It is empty on a first sync (see
        // FreshCatalogue) and empty when a refresh added nothing — both of
        // which are true statements, so it just hides.
        if (justAdded.isNotEmpty() || latestReleases.isNotEmpty()) {
            item(key = "hdr-new-fresh", contentType = "sectionHeader") { HomeSectionHeader("New & fresh", gutter) }
        }
        if (justAdded.isNotEmpty()) {
            item(key = "rail-2", contentType = "rail") {
                ContentRail(
                    "⚡  Just Added", justAdded.filterNot { it.key in heroKeys },
                    subtitle = "new to your line since the last sync",
                    key = { it.key },
                ) { m ->
                    val ageDays = ((System.currentTimeMillis() - m.firstSeenAt) / 86_400_000L)
                        .coerceAtLeast(0)
                    PosterCard(
                        m.name, m.poster,
                        subtitle = when {
                            ageDays < 1 -> "Today"
                            ageDays < 2 -> "Yesterday"
                            else -> "${ageDays}d ago"
                        },
                        onClick = { nav.navigate("movie/${m.key}") },
                        platformHint = m.categoryId,
                    )
                }
            }
        }
        if (latestReleases.isNotEmpty()) {
            item(key = "rail-3", contentType = "rail") {
                ContentRail(
                    "🆕  Latest Releases", latestReleases.filterNot { it.key in heroKeys },
                    subtitle = "newest by release year",
                    key = { it.key },
                ) { m ->
                    val ageDays = ((System.currentTimeMillis() / 1000 - m.addedAt) / 86_400).coerceAtLeast(0)
                    val sub = when {
                        m.addedAt <= 0 && m.year > 0 -> "${m.year}"
                        ageDays <= 1 -> "Just added"
                        ageDays < 7 -> "${ageDays}d ago"
                        m.year > 0 -> "${m.year}"
                        else -> ""
                    }
                    PosterCard(
                        m.name, m.poster, subtitle = sub,
                        onClick = { nav.navigate("movie/${m.key}") },
                        platformHint = m.categoryId,
                    )
                }
            }
        }
        // General-interest rails, surfaced above "Because You Watched" so
        // engaged viewers meet fresh content first. Each is skipped when its
        // query yields nothing, so a catalogue that lacks one does not render
        // an empty section header.
        //
        // These replace three keyword-matched UFO/disclosure rails. Those
        // filtered on one narrow subject, so on most catalogues they were
        // either empty or repeated the same handful of titles — occupying the
        // top of Home without earning it.
        // Ranked rails carry their numeral.
        //
        // Top Rated, Trending and Top Picks are orderings — the position of a
        // title in them is the whole point — and until now that order was
        // invisible: thirty identical cards whose sequence a viewer had no
        // reason to read as meaningful. The hero banner had been saying
        // "#3 TOP 10" since v1.27; the rails that actually are a top ten said
        // nothing. Only the first ten get a numeral, because that is the claim
        // the rail can honestly make.
        if (topRated.isNotEmpty() || newSeries.isNotEmpty() || documentaries.isNotEmpty() ||
            becauseYouWatched.isNotEmpty() || trending.isNotEmpty() || topPicks.isNotEmpty() ||
            newThisWeek.isNotEmpty()
        ) {
            item(key = "hdr-recommended-for-you", contentType = "sectionHeader") { HomeSectionHeader("Recommended for you", gutter) }
        }
        if (topRated.isNotEmpty()) {
            item(key = "rail-4", contentType = "rail") {
                tv.enktel.app.ui.components.ContentRailIndexed(
                    "★  Top Rated", topRated,
                    subtitle = "highest rated in your playlist",
                    key = { it.key },
                ) { i, m ->
                    PosterCard(
                        m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else m.genre.take(24),
                        onClick = { nav.navigate("movie/${m.key}") },
                        rank = if (i < 10) i + 1 else 0,
                        platformHint = m.categoryId,
                    )
                }
            }
        }
        if (newSeries.isNotEmpty()) {
            item(key = "rail-5", contentType = "rail") {
                ContentRail(
                    "📺  New Series", newSeries,
                    subtitle = "newest shows in your playlist",
                    key = { it.key },
                ) { sr ->
                    PosterCard(
                        sr.name, sr.poster,
                        subtitle = if (sr.year > 0) "${sr.year}" else sr.genre.take(24),
                        onClick = { nav.navigate("seriesDetails/${sr.key}") },
                    )
                }
            }
        }
        if (documentaries.isNotEmpty()) {
            item(key = "rail-6", contentType = "rail") {
                ContentRail(
                    "📚  Documentaries", documentaries,
                    subtitle = "factual and long-form",
                    key = { it.key },
                ) { m ->
                    PosterCard(
                        m.name, m.poster,
                        subtitle = if (m.year > 0) "${m.year}" else m.genre.take(24),
                        onClick = { nav.navigate("movie/${m.key}") },
                    )
                }
            }
        }
        // "Recently Added" (recentMovies, by the provider's addedAt) used to
        // sit here. It was a fourth recency rail next to Just Added, Latest
        // Releases and New This Week, built from a separate query that was never
        // deduped against the others — so it repeated the same titles under a
        // near-identical name, which is the "same films throughout the lists"
        // report. Removed: Just Added already answers "new to your line", and
        // recentMovies still feeds the hero. One recency rail of each distinct
        // meaning, no overlaps.
        if (becauseYouWatched.isNotEmpty()) {
            item(key = "rail-7", contentType = "rail") {
                ContentRail("Because You Watched", becauseYouWatched, key = { it.key }) { m ->
                    PosterCard(m.name, m.poster, subtitle = m.genre.take(20),
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        if (trending.isNotEmpty()) {
            item(key = "rail-8", contentType = "rail") {
                tv.enktel.app.ui.components.ContentRailIndexed(
                    "Trending on EnkTel", trending,
                    subtitle = "everyone's watching",
                    key = { it.key },
                ) { i, m ->
                    PosterCard(
                        m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                        onClick = { nav.navigate("movie/${m.key}") },
                        rank = if (i < 10) i + 1 else 0,
                        platformHint = m.categoryId,
                    )
                }
            }
        }
        if (topPicks.isNotEmpty()) {
            item(key = "rail-9", contentType = "rail") {
                tv.enktel.app.ui.components.ContentRailIndexed(
                    "⭐  Top Picks", topPicks,
                    subtitle = "TMDB-rated highlights from your library",
                    key = { it.key },
                ) { i, m ->
                    PosterCard(
                        m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else m.genre.take(20),
                        onClick = { nav.navigate("movie/${m.key}") },
                        rank = if (i < 10) i + 1 else 0,
                        platformHint = m.categoryId,
                    )
                }
            }
        }
        if (newThisWeek.isNotEmpty()) {
            item(key = "rail-10", contentType = "rail") {
                ContentRail("New This Week", newThisWeek, subtitle = "flagged new by your provider", key = { it.key }) { m ->
                    PosterCard(m.name, m.poster, subtitle = "New",
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        // --- Mood / vibe rails ---
        // Rendered as its own group so users who "just want a vibe" can
        // browse the way they actually think about content instead of
        // hunting through raw genre grids.
        if (moodFastPaced.isNotEmpty() || moodGritty.isNotEmpty() || moodMindBending.isNotEmpty() ||
            moodLateNight.isNotEmpty() || moodFeelGood.isNotEmpty()
        ) {
            item(key = "hdr-browse-by-mood", contentType = "sectionHeader") { HomeSectionHeader("Browse by mood", gutter) }
        }
        if (moodFastPaced.isNotEmpty()) {
            item(key = "rail-11", contentType = "rail") {
                ContentRail(
                    "🔥 Fast-Paced Thrillers", moodFastPaced,
                    subtitle = "keep the adrenaline high",
                    key = { it.key },
                ) { m ->
                    PosterCard(m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        if (moodGritty.isNotEmpty()) {
            item(key = "rail-12", contentType = "rail") {
                ContentRail(
                    "🌒 Gritty & Tension-Filled", moodGritty,
                    subtitle = "shadowy, morally grey",
                    key = { it.key },
                ) { m ->
                    PosterCard(m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        if (moodMindBending.isNotEmpty()) {
            item(key = "rail-13", contentType = "rail") {
                ContentRail(
                    "🧠 Mind-Bending Plots", moodMindBending,
                    subtitle = "sci-fi and mystery, top-rated",
                    key = { it.key },
                ) { m ->
                    PosterCard(m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        if (moodLateNight.isNotEmpty()) {
            item(key = "rail-14", contentType = "rail") {
                ContentRail(
                    "🌙 Late-Night Background Watch", moodLateNight,
                    accent = tv.enktel.app.ui.theme.EnktelTextDim,
                    subtitle = "easy, comforting picks",
                    key = { it.key },
                ) { m ->
                    PosterCard(m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        if (moodFeelGood.isNotEmpty()) {
            item(key = "rail-15", contentType = "rail") {
                ContentRail(
                    "☀️ Feel-Good & Warm-Fuzzy", moodFeelGood,
                    subtitle = "wholesome vibes",
                    key = { it.key },
                ) { m ->
                    PosterCard(m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        if (recentRecordings.isNotEmpty() || favChannels.isNotEmpty() ||
            favMovies.isNotEmpty() || allChannels.isNotEmpty()
        ) {
            item(key = "hdr-your-library", contentType = "sectionHeader") { HomeSectionHeader("Your library", gutter) }
        }
        if (recentRecordings.isNotEmpty()) {
            item(key = "rail-16", contentType = "rail") {
                ContentRail(
                    "Recent Recordings", recentRecordings,
                    subtitle = "saved to your library",
                    key = { it.id },
                ) { rec ->
                    PosterCard(
                        title = rec.title,
                        imageUrl = rec.channelLogo,
                        subtitle = rec.channelName,
                        wide = true,
                        onClick = { nav.navigate(vodPlayerRoute("file://${rec.filePath}", rec.title)) },
                    )
                }
            }
        }
        if (favChannels.isNotEmpty()) {
            item(key = "rail-17", contentType = "rail") {
                ContentRail("Favorite Channels", favChannels, key = { it.key }) { ch ->
                    PosterCard(
                        title = ch.name,
                        imageUrl = ch.logo,
                        subtitle = if (ch.num > 0) "CH ${ch.num}" else "",
                        wide = true,
                        onClick = { nav.navigate("live?ch=${ch.key}") },
                    )
                }
            }
        }
        if (favMovies.isNotEmpty()) {
            item(key = "rail-18", contentType = "rail") {
                ContentRail("Favorite Movies", favMovies, key = { it.key }) { m ->
                    PosterCard(
                        title = m.name,
                        imageUrl = m.poster,
                        onClick = { nav.navigate("movie/${m.key}") },
                    )
                }
            }
        }
        item(key = "rail-19", contentType = "rail") {
            ContentRail("All Channels", allChannels, key = { it.key }) { ch ->
                PosterCard(
                    title = ch.name,
                    imageUrl = ch.logo,
                    subtitle = ch.categoryName,
                    wide = true,
                    onClick = { nav.navigate("live?ch=${ch.key}") },
                )
            }
        }
        item(key = "footer", contentType = "footer") {
            Text(
                "${p.name} · synced ${if (p.lastSync > 0) TimeFormat.format("d MMM HH:mm", p.lastSync) else "never"}",
                color = tv.enktel.app.ui.theme.EnktelTextFaint,
                style = tv.enktel.app.ui.theme.EnktelType.caption,
                modifier = Modifier.padding(horizontal = gutter),
            )
        }
    }
        // First sync only (the effect above bails out unless lastSync == 0L), so
        // there is no content behind this yet — a full-screen branded splash
        // reads better than a thin banner floating over an empty Home.
        tv.enktel.app.ui.components.RefreshSplash(visible = syncing, status = syncStatus)
    } // close ambilight wrapper Box

    } // close CompositionLocalProvider (FocusedPosterState)
}


/**
 * A single hero metadata pill (rating, year, genre). The rating pill is drawn
 * with a brand-gradient outline so the headline fact carries the identity;
 * the rest are quiet glass.
 */
@Composable
private fun HeroPill(text: String, accent: Boolean = false) {
    Box(
        Modifier
            .clip(RoundedCornerShape(8.dp))
            .then(
                if (accent) {
                    Modifier.border(
                        1.dp,
                        Brush.horizontalGradient(tv.enktel.app.ui.theme.EnktelBrandGradient),
                        RoundedCornerShape(8.dp),
                    )
                } else {
                    Modifier.background(Color.White.copy(alpha = 0.14f))
                },
            )
            .padding(horizontal = 9.dp, vertical = 4.dp),
    ) {
        Text(
            text,
            style = tv.enktel.app.ui.theme.EnktelType.caption,
            color = Color.White,
            maxLines = 1,
        )
    }
}

/**
 * A band heading for the home page.
 *
 * Home had grown to ~20 rails in a flat stack, so the structure was carried
 * entirely by each rail's own title and the viewer had to read all twenty to
 * find the shape of the page. Grouping them under a few headings — Jump back
 * in, On now, New & fresh, Recommended, Browse by mood, Your library — turns
 * the scroll into a table of contents. Each heading only renders when its band
 * has at least one rail, so an empty catalogue never shows an orphan label.
 */
@Composable
private fun HomeSectionHeader(title: String, gutter: androidx.compose.ui.unit.Dp) {
    Text(
        title,
        style = tv.enktel.app.ui.theme.EnktelType.title,
        color = tv.enktel.app.ui.theme.EnktelText,
        modifier = Modifier.padding(start = gutter, end = gutter, top = 6.dp, bottom = 2.dp),
    )
}

/**
 * Full-width rotating hero banner (Netflix-style): large backdrop art with a readability
 * scrim, title/logo overlay, and Play / More Info actions. Auto-advances through up to
 * 5 featured titles (favorites first, then latest additions).
 */
@Composable
private fun HeroBanner(
    items: List<Movie>, clock: String, nav: NavHostController, graph: AppGraph, profile: Profile,
    resumeKeys: Set<String> = emptySet(),
) {
    var index by remember { mutableIntStateOf(0) }
    LaunchedEffect(items) {
        index = 0
        while (items.size > 1) {
            delay(7_000)
            index = (index + 1) % items.size
        }
    }
    val current = items.getOrNull(index.coerceIn(0, items.lastIndex)) ?: return
    val resumable = current.key in resumeKeys

    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val isMobile = shape.narrow
    // Sized against the screen it is on, not against a constant.
    //
    // It was 480 dp on a television, and a television is 540 dp tall: the
    // banner took 89 % of the first screen, so Home opened as one picture with
    // no sign that anything lay below it — the category tiles, Continue
    // Watching and every rail were a D-pad press away with nothing saying so.
    // At 62 % the banner still leads, and the top of the next row is in view,
    // which is the cue that the page goes on.
    val heroHeight = when {
        isMobile -> (shape.heightDp * 0.5f).dp.coerceIn(300.dp, 440.dp)
        else -> (shape.heightDp * 0.62f).dp.coerceIn(300.dp, 520.dp)
    }
    val gutter = shape.padH
    Box(Modifier.fillMaxWidth().height(heroHeight)) {
        Crossfade(targetState = current, animationSpec = tween(700), label = "hero") { movie ->
            // The backdrop, not the poster. A hero is a wide 16:9 box and the
            // poster is 2:3 box art — cropping the poster to fill the banner
            // keeps only its vertical middle third and routinely slices the
            // title's head off. The entity documents the split: backdrop is
            // "16:9 and is what the details page and the ambient glow behind a
            // rail actually want". Falls back to the poster where there is no
            // backdrop, biased to the top so the crop keeps the subject.
            val art = movie.backdrop.ifBlank { movie.poster }
            AsyncImage(
                model = art,
                contentDescription = movie.name,
                contentScale = ContentScale.Crop,
                alignment = if (movie.backdrop.isBlank()) Alignment.TopCenter else Alignment.Center,
                modifier = Modifier.fillMaxSize(),
            )
        }
        // Stacked scrims: darker top and bottom, and a readability strip down
        // the leading edge where the title sits.
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = 0.7f),
                    0.28f to Color.Transparent,
                    0.5f to Color.Transparent,
                    1f to tv.enktel.app.ui.theme.EnktelBg,
                )
            ),
        )
        val scrimStop = if (isMobile) 0.8f else 0.55f
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    0f to Color.Black.copy(alpha = 0.85f),
                    scrimStop to Color.Transparent,
                )
            ),
        )

        Row(
            Modifier.fillMaxWidth().padding(start = gutter, end = gutter, top = shape.padV),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                painter = painterResource(R.drawable.logo_full),
                contentDescription = "EnkTel",
                modifier = Modifier.width(if (isMobile) 120.dp else 150.dp),
            )
            Spacer(Modifier.weight(1f))
            if (!isMobile) {
                Text(clock, color = Color.White.copy(alpha = 0.85f), style = tv.enktel.app.ui.theme.EnktelType.body)
            }
        }

        // Format badges, top right, from what the listing itself says.
        val tags = remember(current.key) {
            tv.enktel.app.ui.components.FormatTags.of(current.name, current.categoryId, current.genre)
        }
        tv.enktel.app.ui.components.QualityBadges(
            tags,
            Modifier.align(Alignment.TopEnd).padding(top = shape.padV + 36.dp, end = gutter),
        )
        val contentWidth = if (isMobile) Modifier.fillMaxWidth() else Modifier.width(560.dp)
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = gutter, end = gutter, bottom = if (isMobile) 20.dp else 24.dp)
                .then(contentWidth),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "FEATURED",
                    style = tv.enktel.app.ui.theme.EnktelType.overline,
                    color = tv.enktel.app.ui.theme.EnktelBlue,
                )
                // No "#1 TOP 10" here: it was the slide's place in this
                // carousel, not a chart, and it was drawn in the red kept for
                // LIVE.
            }
            Spacer(Modifier.height(6.dp))
            Text(
                current.name,
                style = tv.enktel.app.ui.theme.EnktelType.display.copy(
                    fontSize = if (isMobile) 26.sp else 34.sp,
                    lineHeight = if (isMobile) 30.sp else 38.sp,
                ),
                color = tv.enktel.app.ui.theme.EnktelTextOnArt,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (current.genre.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    current.genre.split(',', '/').take(2).joinToString(" ") { it.trim() }.replaceFirstChar { it.uppercase() },
                    color = Color.White.copy(alpha = 0.85f),
                    fontSize = if (isMobile) 15.sp else 19.sp,
                    maxLines = 1,
                )
            }
            if (current.year > 0 || current.categoryId.isNotBlank() || current.rating > 0) {
                Spacer(Modifier.height(10.dp))
                // Metadata as pills rather than a dotted text line: the same
                // facts, but they read as a premium hero rather than a caption.
                // Genre already has its own line above, so the pills are the
                // numbers — rating and year — rather than repeating it.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (current.rating > 0) HeroPill("★ ${"%.1f".format(current.rating)}", accent = true)
                    if (current.year > 0) HeroPill("${current.year}")
                }
            }
            // One-line synopsis under the metadata — a featured title that says
            // what it is beats one that only shows its name.
            if (current.plot.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(
                    current.plot,
                    color = Color.White.copy(alpha = 0.78f),
                    fontSize = if (isMobile) 13.sp else 15.sp,
                    lineHeight = if (isMobile) 18.sp else 21.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(if (isMobile) 14.dp else 16.dp))
            val scope = androidx.compose.runtime.rememberCoroutineScope()
            // The three actions were three hand-rolled Surfaces, each with its
            // own colours and a character for an icon. They are the same
            // buttons the details page opens with, so they are now literally
            // the same buttons.
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                tv.enktel.app.ui.components.FocusButton(
                    if (resumable) "Resume" else "Play",
                    icon = Icons.Rounded.PlayArrow,
                    kind = tv.enktel.app.ui.components.ButtonKind.Primary,
                    onClick = {
                        nav.navigate(vodPlayerRoute(graph.content.vodUrl(profile, current), current.name, current.key))
                    },
                )
                tv.enktel.app.ui.components.FocusButton(
                    "My List",
                    icon = Icons.Rounded.Add,
                    onClick = {
                        scope.launch {
                            graph.watchlist.toggle(profile.id, "vod", current.streamId, current.name, current.poster)
                        }
                    },
                )
                tv.enktel.app.ui.components.FocusButton(
                    "Info",
                    icon = Icons.Rounded.Info,
                    onClick = { nav.navigate("movie/${current.key}") },
                )
            }
            if (items.size > 1) {
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items.indices.forEach { i ->
                        Box(
                            Modifier
                                .height(3.dp)
                                .width(if (i == index) 24.dp else 10.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .then(
                                    if (i == index) {
                                        Modifier.background(Brush.horizontalGradient(tv.enktel.app.ui.theme.EnktelBrandGradient))
                                    } else {
                                        Modifier.background(Color.White.copy(alpha = 0.35f))
                                    },
                                ),
                        )
                    }
                }
            }
        }
    }
}
