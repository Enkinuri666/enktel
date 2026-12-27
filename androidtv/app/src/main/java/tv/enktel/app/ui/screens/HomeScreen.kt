package tv.enktel.app.ui.screens

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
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
    val top10 = rails?.top10 ?: emptyList()
    val exYu = rails?.exYu ?: emptyList()
    val exYuSeries = rails?.exYuSeries ?: emptyList()

    // Sport today. Its own load rather than part of homeRails: it reads the
    // guide, not the catalogue, and a slow guide should not hold the film
    // rails back.
    var sportToday by remember(p.id) {
        mutableStateOf<List<tv.enktel.app.data.repo.SportsRepository.SportsFixture>>(emptyList())
    }
    LaunchedEffect(p.id, today) {
        try {
            sportToday = graph.sports.today(p.id)
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (_: Throwable) {}
    }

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

    // Featured: today's picks from homeRails (new arrivals, then well-rated
    // recent films rotated daily, then one favourite; see MovieRails.featured).
    // Until those land, or on a line too thin to fill them, it falls back to
    // the old favourites-then-newest set so Home never opens without a banner
    // it could have had.
    val heroItems = remember(rails, favMovies, recentMovies) {
        rails?.featured?.takeIf { it.isNotEmpty() }
            ?: (favMovies + recentMovies).distinctBy { it.key }.filter { it.poster.isNotBlank() }.take(5)
    }
    val top10Rank = remember(top10) { top10.mapIndexed { i, m -> m.key to i + 1 }.toMap() }
    // Titles already given prime placement in the hero should not turn up again
    // three rows further down. The rails dedupe against each other, but the hero
    // is built separately, so nothing used to stop it repeating itself.
    val heroKeys = remember(heroItems) { heroItems.map { it.key }.toHashSet() }
    // Favourites only. The fallback was the head of the provider's lineup,
    // which on most lines is a row of identical flag logos for channels the
    // viewer never watches. Without favourites the row is simply not shown;
    // Live TV is one tab away.
    val liveNow = remember(favChannels) { favChannels.take(15) }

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
                    top10Rank = top10Rank,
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
                    if (!shape.narrow) {
                        Text(clock, color = EnktelTextDim, style = tv.enktel.app.ui.theme.EnktelType.body)
                    } else {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            tv.enktel.app.ui.ds.MainScreenActions(nav)
                        }
                    }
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
        // EnkTel 2: no category tiles. Live TV, Movies, Series and Sports
        // are the tab bar a thumb's width below; four tiles repeating it were
        // the first thing on the page and pushed Continue watching down.
        // v1.109: Jump back in leads, ahead of what is on now. Someone who
        // stopped a film half way wants that film, and on a television it was
        // a full screen down, under a rail of channels.

        if (continueWatching.isNotEmpty()) {
            item(key = "rail-0", contentType = "rail") {
                ContentRail(
                    "Continue watching", continueWatching,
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
                ContentRail("Your channels, on now", liveNow, key = { it.key }) { ch ->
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
        // Sport today: what is live and what kicks off in the next twelve
        // hours, read from the guide the same way the Sports Hub reads it.
        // Sits under the channels in "On now", so the page answers "is the
        // match on" without a trip to the hub.
        if (sportToday.isNotEmpty()) {
            item(key = "rail-sport-today", contentType = "rail") {
                val nowMs = System.currentTimeMillis()
                ContentRail(
                    "Sport today", sportToday,
                    key = { "${it.event.channel.key}:${it.event.startMs}" },
                ) { fx ->
                    tv.enktel.app.ui.components.SportTodayCard(
                        fixture = fx,
                        nowMs = nowMs,
                        onClick = { nav.navigate("live?ch=${fx.event.channel.key}") },
                    )
                }
            }
        }

        // Today on EnkTel: the chart, then what is from home.
        //
        // Top 10 is the one ranked rail now. It replaces Trending, which was
        // the same best-rated list as Top Rated under another name, and it is
        // drawn the way a chart is drawn, with the position beside the poster
        // at the poster's own height. The Balkan rails come from the panel's
        // own ex-Yu categories, so a line that carries none shows neither.

        if (top10.isNotEmpty()) {
            item(key = "rail-top10", contentType = "rail") {
                tv.enktel.app.ui.components.ContentRailIndexed(
                    "Top 10 films today", top10,
                    key = { it.key },
                ) { i, m ->
                    tv.enktel.app.ui.components.Top10Card(
                        rank = i + 1,
                        title = m.name,
                        imageUrl = m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                        platformHint = m.categoryId,
                        onClick = { nav.navigate("movie/${m.key}") },
                    )
                }
            }
        }
        if (exYu.isNotEmpty()) {
            item(key = "rail-exyu", contentType = "rail") {
                ContentRail(
                    "Balkan films", exYu,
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
        if (exYuSeries.isNotEmpty()) {
            item(key = "rail-exyu-series", contentType = "rail") {
                ContentRail(
                    "Balkan series", exYuSeries,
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

        // Sits above Latest Releases on purpose: this is the one rail that is
        // literally "what turned up in the last playlist refresh", which is
        // what people open the app to find. It is empty on a first sync (see
        // FreshCatalogue) and empty when a refresh added nothing — both of
        // which are true statements, so it just hides.
        // New films: one rail. It was three (Just Added, Latest Releases, New
        // This Week) one under another, and the same new film turned up in
        // all three. Merged here newest-first, without repeats.
        val newFilms = (justAdded + newThisWeek + latestReleases)
            .distinctBy { it.key }
            .filterNot { it.key in heroKeys }
            .take(30)
        if (newFilms.isNotEmpty()) {
            item(key = "rail-new-films", contentType = "rail") {
                ContentRail("New films", newFilms, key = { it.key }) { m ->
                    PosterCard(
                        m.name, m.poster,
                        subtitle = if (m.year > 0) "${m.year}" else m.genre.take(24),
                        onClick = { nav.navigate("movie/${m.key}") },
                        platformHint = m.categoryId,
                    )
                }
            }
        }
        // New Series and New This Week moved here from "Recommended": both
        // are about what is new, and under a "for you" heading they read as
        // picks made for the viewer, which they are not.
        if (newSeries.isNotEmpty()) {
            item(key = "rail-5", contentType = "rail") {
                ContentRail(
                    "New series", newSeries,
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
        // Recommended for you: the rails that are picks rather than news.
        // Because You Watched leads, as the only one built from this viewer's
        // own history. Ranked rails keep their corner numeral for the first
        // ten; Top 10 above is the chart.

        if (becauseYouWatched.isNotEmpty()) {
            item(key = "rail-7", contentType = "rail") {
                ContentRail("Because you watched", becauseYouWatched, key = { it.key }) { m ->
                    PosterCard(m.name, m.poster, subtitle = m.genre.take(20),
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        // Top rated: one ranked rail. Top Picks and Top Rated were the same
        // best-rated films under two names.
        val bestRated = (topPicks + topRated).distinctBy { it.key }.filterNot { it.key in heroKeys }.take(30)
        if (bestRated.isNotEmpty()) {
            item(key = "rail-4", contentType = "rail") {
                tv.enktel.app.ui.components.ContentRailIndexed(
                    "Top rated", bestRated,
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
        if (documentaries.isNotEmpty()) {
            item(key = "rail-6", contentType = "rail") {
                ContentRail(
                    "Documentaries", documentaries,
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
        // --- Mood / vibe rails ---
        // Rendered as its own group so users who "just want a vibe" can
        // browse the way they actually think about content instead of
        // hunting through raw genre grids.
        if (moodFastPaced.isNotEmpty() || moodGritty.isNotEmpty() || moodMindBending.isNotEmpty() ||
            moodLateNight.isNotEmpty() || moodFeelGood.isNotEmpty()
        ) {
            item(key = "hdr-browse-by-mood", contentType = "sectionHeader") { HomeSectionHeader("By mood", gutter) }
        }
        if (moodFastPaced.isNotEmpty()) {
            item(key = "rail-11", contentType = "rail") {
                ContentRail(
                    "Fast-paced thrillers", moodFastPaced,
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
                    "Gritty and tense", moodGritty,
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
                    "Mind-bending", moodMindBending,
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
                    "Late-night, easy watching", moodLateNight,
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
                    "Feel-good", moodFeelGood,
                    key = { it.key },
                ) { m ->
                    PosterCard(m.name, m.poster,
                        subtitle = if (m.rating > 0) "★ ${"%.1f".format(m.rating)}" else "",
                        onClick = { nav.navigate("movie/${m.key}") })
                }
            }
        }
        // EnkTel 2: recordings and favourite films live in Library, favourite
        // channels lead Live TV, and the "All Channels" rail (the provider's
        // first thirty channels, again) is gone.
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
    top10Rank: Map<String, Int> = emptyMap(),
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
    //
    // v1.109: bigger again, 70 % on a television and 56 % on a phone. Jump
    // back in now sits straight under the banner, and its heading still shows
    // at the bottom edge, so the cue that the page goes on is kept.
    val heroHeight = when {
        isMobile -> (shape.heightDp * 0.56f).dp.coerceIn(320.dp, 500.dp)
        // v1.113.1: 76 % on a television. At 70 % a 1080p TV (540 dp high)
        // left too little room under the logo, and a two-line synopsis pushed
        // the "No. 1 in films today" line up over the EnkTel logo.
        else -> (shape.heightDp * 0.76f).dp.coerceIn(320.dp, 600.dp)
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
            } else {
                // Search and Settings over the artwork, where every other main
                // screen has them at the top right.
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tv.enktel.app.ui.ds.EnkIconButton(
                        Icons.Rounded.Search, "Search",
                        onClick = { nav.navigate("search") { launchSingleTop = true } },
                        size = 40.dp, container = Color.Black.copy(alpha = 0.38f), tint = Color.White,
                    )
                    tv.enktel.app.ui.ds.EnkIconButton(
                        Icons.Rounded.Settings, "Settings",
                        onClick = { nav.navigate("settings") { launchSingleTop = true } },
                        size = 40.dp, container = Color.Black.copy(alpha = 0.38f), tint = Color.White,
                    )
                }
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
        // The text block grows upwards from the bottom of the banner. Its top
        // padding keeps it under the logo row (padding + logo height + a gap),
        // so on a short screen it runs out of room at the bottom instead of
        // drawing over the logo.
        val logoRowHeight = shape.padV + (if (isMobile) 38.dp else 47.dp) + 12.dp
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .padding(start = gutter, end = gutter, top = logoRowHeight, bottom = if (isMobile) 20.dp else 24.dp)
                .then(contentWidth),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                // Why this title is here, in a word. The old "#1 TOP 10" was
                // the slide's place in this carousel, not a chart, and was
                // drawn in the red kept for LIVE. The rank here is the real
                // Top 10 rail's, and it is in the brand colour.
                val rank = top10Rank[current.key]
                val isNew = tv.enktel.app.data.repo.FreshCatalogue.isNew(current.firstSeenAt, System.currentTimeMillis())
                Text(
                    when {
                        rank != null -> "No. $rank in films today"
                        isNew -> "New on EnkTel"
                        else -> "Featured"
                    },
                    style = tv.enktel.app.ui.theme.EnktelType.label,
                    color = Color.White.copy(alpha = 0.9f),
                )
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
                    // One line on a television, where the banner is shortest
                    // for what it holds; two on a phone, where it is narrow.
                    maxLines = if (isMobile) 2 else 1,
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
                // Secondary actions as round buttons: the one labelled button
                // on the banner is Play.
                tv.enktel.app.ui.ds.EnkIconButton(
                    Icons.Rounded.Add, "Add to my list",
                    onClick = {
                        scope.launch {
                            graph.watchlist.toggle(profile.id, "vod", current.streamId, current.name, current.poster)
                        }
                    },
                    container = Color.White.copy(alpha = 0.16f), tint = Color.White,
                )
                tv.enktel.app.ui.ds.EnkIconButton(
                    Icons.Rounded.Info, "More about this film",
                    onClick = { nav.navigate("movie/${current.key}") },
                    container = Color.White.copy(alpha = 0.16f), tint = Color.White,
                )
            }
            // On a television, today's Featured titles as a strip of their
            // artwork in place of the dots. See FeaturedStrip.
            if (items.size > 1 && !isMobile) {
                Spacer(Modifier.height(16.dp))
                tv.enktel.app.ui.components.FeaturedStrip(
                    images = items.map { it.backdrop.ifBlank { it.poster } },
                    current = index.coerceIn(0, items.lastIndex),
                )
            }
            if (items.size > 1 && isMobile) {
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
