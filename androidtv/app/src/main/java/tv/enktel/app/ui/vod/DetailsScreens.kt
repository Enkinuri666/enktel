package tv.enktel.app.ui.vod

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkAdd
import androidx.compose.material.icons.rounded.BookmarkAdded
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Downloading
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import tv.enktel.app.ui.components.ButtonKind
import androidx.core.net.toUri
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.data.db.Movie
import tv.enktel.app.data.db.Profile
import tv.enktel.app.data.db.Series
import tv.enktel.app.data.repo.MovieDetails
import tv.enktel.app.data.repo.SeriesDetails
import tv.enktel.app.data.xtream.XtreamClient
import tv.enktel.app.ui.components.Badge
import tv.enktel.app.ui.components.CenterMessage
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.KeyValue
import tv.enktel.app.ui.components.PosterCard
import tv.enktel.app.ui.components.cinematicScrim
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.theme.EnktelBg
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.vodPlayerRoute
import tv.enktel.app.ui.components.tvRailFocus

// Lint false-positive: produceState's vararg-keys overload isn't recognized by the
// ProduceStateDoesNotAssignValue detector even though every producer below assigns `value`.
@Suppress("ProduceStateDoesNotAssignValue")
@Composable
fun MovieDetailsScreen(graph: AppGraph, nav: NavHostController, key: String) {
    val profile by produceState<Profile?>(initialValue = null) { value = graph.playlists.activeProfile() }
    val p = profile ?: return
    val movie by produceState<Movie?>(initialValue = null, key) { value = graph.content.movie(key) }
    val m = movie ?: return
    val details by produceState<MovieDetails?>(initialValue = null, m.key) {
        if (p.kind == "xtream") value = runCatching { graph.content.movieDetails(p, m.streamId) }.getOrNull()
    }
    val scope = rememberCoroutineScope()
    var resumeMs by remember { mutableLongStateOf(0L) }
    val progressKey = "${p.id}:vod:${m.streamId}"
    androidx.compose.runtime.LaunchedEffect(progressKey) {
        resumeMs = graph.content.progress(progressKey)?.positionMs ?: 0L
    }
    val url = graph.content.vodUrl(p, m)

    // The panel's backdrop when it has one, otherwise the one enrichment
    // stored from TMDB. `details` is a live fetch that only runs for Xtream
    // profiles and only lands if the panel answers, so on an M3U line — or any
    // time the panel is slow or down — the hero image was simply absent and
    // the page opened on flat background. The enriched copy is already in the
    // local row, so it costs nothing and is always there.
    //
    // And when neither has a backdrop, the poster. Most of an IPTV catalogue
    // has never been near TMDB, so "backdrop or nothing" meant most titles
    // opened on a flat black page with a small rectangle in one corner. A
    // poster cropped to the screen and dimmed this far is no longer a picture
    // of anything — it is the film's own colours behind its own page, which
    // is all a backdrop is for.
    val hero = details?.backdrop?.takeIf { it.isNotBlank() }
        ?: m.backdrop.takeIf { it.isNotBlank() }
        ?: m.poster
    Box(Modifier.fillMaxSize()) {
        if (hero.isNotBlank()) {
            AsyncImage(
                model = hero, contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
                alpha = 0.25f,
            )
            Box(Modifier.fillMaxSize().cinematicScrim(maxAlpha = 1f, base = EnktelBg))
        }
        // v1.28.1 — phone portrait was hard-wired to Row(220 dp poster +
        // 32 dp gap + 48 dp side padding), leaving ~62 dp for the metadata
        // column on a 410 dp handset — so "Documentary" wrapped one letter
        // per line and the title stacked "The / Age / of / Disclo / sure".
        // On narrow mobile we now stack the poster above the metadata; TV
        // and tablet/landscape keep the side-by-side Row.
        // ScreenShape, not Configuration: the latter reports the whole
        // display, so this read "roomy" for a phone pane in split-screen and
        // laid the poster beside the metadata in 300 dp. See ScreenShape.
        val narrow = tv.enktel.app.BuildConfig.FLAVOR == "mobile" &&
            tv.enktel.app.ui.components.rememberScreenShape().narrow
        // The page's gutter, from the same place every other screen takes it.
        val outerPad = tv.enktel.app.ui.components.rememberScreenShape().let {
            if (narrow) it.padH + 4.dp else it.padH
        }
        // Composed before the page rather than after it, and lifted above it
        // with zIndex. Drawing order would have been the obvious way round —
        // last child, on top — and it is how the arrow went missing on the
        // series page: a composable that returns early while its episodes load
        // never reaches anything written below that point. A way out has to
        // exist most of all on a page that is still waiting for a panel.
        BackArrowOverlay(showBack = showBackOn(), nav = nav)
        // A visible way out, on the flavour that has no Back button of its
        // own. The band is added to the content's top padding rather than the
        // arrow being floated over it: an arrow sitting on the poster is a
        // control the viewer has to find twice. See BackArrow for why
        // television is left alone.
        val backBand = if (showBackOn()) tv.enktel.app.ui.components.BACK_ARROW_BAND else 0.dp
        if (narrow) Column(
            Modifier.fillMaxSize().padding(outerPad).padding(top = backBand)
                .verticalScroll(rememberScrollState()),
        ) {
            Box(Modifier.width(180.dp).height(260.dp).align(Alignment.CenterHorizontally).clip(RoundedCornerShape(16.dp)).background(EnktelSurfaceHigh)) {
                if (m.poster.isNotBlank()) {
                    AsyncImage(model = m.poster, contentDescription = m.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.height(20.dp))
            MovieDetailsBody(
                graph = graph, nav = nav, p = p, m = m, details = details,
                url = url, progressKey = progressKey, resumeMs = resumeMs,
            )
        } else Row(Modifier.fillMaxSize().padding(outerPad).padding(top = backBand)) {
            Box(Modifier.width(220.dp).height(320.dp).clip(RoundedCornerShape(16.dp)).background(EnktelSurfaceHigh)) {
                if (m.poster.isNotBlank()) {
                    AsyncImage(model = m.poster, contentDescription = m.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.width(32.dp))
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                MovieDetailsBody(
                    graph = graph, nav = nav, p = p, m = m, details = details,
                    url = url, progressKey = progressKey, resumeMs = resumeMs,
                )
            }
        }
    }
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun MovieDetailsBody(
    graph: AppGraph,
    nav: NavHostController,
    p: Profile,
    m: tv.enktel.app.data.db.Movie,
    details: tv.enktel.app.data.repo.MovieDetails?,
    url: String,
    progressKey: String,
    resumeMs: Long,
) {
    Text(
        m.name,
        color = tv.enktel.app.ui.theme.EnktelTextOnArt,
        style = tv.enktel.app.ui.theme.EnktelType.display.copy(fontSize = 30.sp, lineHeight = 35.sp),
    )
    Spacer(Modifier.height(10.dp))
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // IMDb's number and the panel's are shown side by side rather than one
        // replacing the other. They are computed from different audiences and
        // routinely disagree, and for a title IMDb has never heard of the
        // panel's is the only one there is.
        // The vote count rides along with the rating: 9.4 from forty people
        // and 9.4 from two million were the same badge without it, and only
        // one of them is a recommendation. The count was already fetched and
        // stored — it had simply never been shown.
        tv.enktel.app.data.metadata.RatingRank.badge(m.imdbRating, m.imdbVotes)
            .takeIf { it.isNotEmpty() }
            ?.let { Badge(it, color = ImdbYellow) }
        if (m.rating > 0) Badge("★ ${"%.1f".format(m.rating)}")
        if (details?.genre?.isNotBlank() == true) Badge(details.genre.take(30))
        // Same fallback as the hero image: TMDB's runtime is in the row
        // already, so a panel that does not report a duration no longer means
        // the badge disappears.
        val mins = ((details?.durationSecs ?: 0L) / 60).toInt().takeIf { it > 0 } ?: m.runtimeMins
        if (mins > 0) Badge("$mins min")
    }
    Spacer(Modifier.height(14.dp))
    var trailerKey by remember { mutableStateOf<String?>(null) }
    // Through the repository, not a bare TmdbClient: the repository falls back
    // to enktel.tv's server-side key, so the button appears without the user
    // having pasted a TMDB key into Settings first. It also resolves by title
    // when the panel published no TMDB id, which is most of the catalogue —
    // the old `if (m.tmdbId > 0)` guard is why the button was usually absent.
    // The rest of the uploads TMDB knows about, so the player has somewhere to
    // go when the first one turns out to be embed-disabled.
    var trailerAlts by remember { mutableStateOf<List<String>>(emptyList()) }
    androidx.compose.runtime.LaunchedEffect(m.tmdbId, m.name) {
        val keys = runCatching {
            graph.trailers.trailerKeys(m.tmdbId, m.name, isSeries = false)
        }.getOrDefault(emptyList())
        trailerKey = keys.firstOrNull()
            ?: runCatching {
                graph.trailers.trailerKey(m.tmdbId, m.name, isSeries = false)
            }.getOrNull()
        trailerAlts = keys.drop(1)
    }
    // EnkTel 2: Play on its own, the full width of a phone, and the other
    // actions as a row of named round buttons under it.
    FocusButton(
        if (resumeMs > 60_000) "Resume · ${resumeMs / 60000} min in" else "Play",
        icon = Icons.Rounded.PlayArrow,
        kind = ButtonKind.Primary,
        onClick = { nav.navigate(vodPlayerRoute(url, m.name, progressKey, poster = m.poster)) },
        modifier = if (tv.enktel.app.BuildConfig.FLAVOR == "mobile") Modifier.fillMaxWidth() else Modifier,
    )
    Spacer(Modifier.height(16.dp))
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        WatchlistButton(graph, p.id, "vod", m.streamId, m.name, m.poster)
        FavButton(graph, p.id, "vod", m.streamId)
        trailerKey?.let { key ->
            tv.enktel.app.ui.ds.EnkActionTile(Icons.Rounded.Movie, "Trailer", onClick = {
                // In-app, not an ACTION_VIEW at the YouTube app: a sideloaded
                // Fire TV Stick has neither YouTube nor a browser installed.
                nav.navigate(
                    "trailer?key=$key&title=${tv.enktel.app.encode(m.name)}" +
                        "&alts=${trailerAlts.joinToString(",")}",
                )
            })
        }
        DownloadButton(
            graph = graph,
            id = "${p.id}:movie:${m.streamId}",
            profileId = p.id,
            kind = "movie",
            refId = m.streamId,
            title = m.name,
            poster = m.poster,
            sourceUrl = url,
            tile = true,
        )
        ShareTile(tv.enktel.app.DeepLink.Target.Movie(m.streamId, m.name))
        ImdbButton(m.imdbId)
    }
    Spacer(Modifier.height(18.dp))
    val plot = details?.plot?.takeIf { it.isNotBlank() } ?: m.plot
    if (plot.isNotBlank()) {
        Text(
            plot,
            color = tv.enktel.app.ui.theme.EnktelTextOnArt.copy(alpha = 0.9f),
            style = tv.enktel.app.ui.theme.EnktelType.body.copy(fontSize = 15.sp, lineHeight = 22.sp),
            // A paragraph the full width of a television is a line 150
            // characters long, which nobody reads to the end of.
            modifier = Modifier.widthIn(max = 620.dp),
        )
        Spacer(Modifier.height(16.dp))
    }
    if (details != null) {
        if (details.cast.isNotBlank()) KeyValue("Cast", details.cast.take(160))
        if (details.director.isNotBlank()) KeyValue("Director", details.director)
        if (details.releaseDate.isNotBlank()) KeyValue("Released", details.releaseDate)
    }

    // Somewhere to go. The page used to describe a title and stop: whoever had
    // decided against it had only Back, and whoever liked it had no way to
    // find its neighbours — while the app knew exactly what else was on the
    // line and never said.
    //
    // Read and ranked off the UI thread, from eight columns rather than whole
    // rows. This used to collect `movies(p.id)` — every film on the line, as
    // full rows, kept live for as long as the page was open — and rank them
    // inside remember { }, which is the UI thread. On a large library that is
    // a details page that takes seconds to become responsive after it opens,
    // and tens of megabytes held to draw a rail of twenty posters.
    val similar by tv.enktel.app.ui.components.rememberComputed(
        emptyList<tv.enktel.app.data.db.TitleFacets>(), p.id, m.key,
    ) {
        tv.enktel.app.data.repo.SimilarTitles.rank(
            seed = tv.enktel.app.data.repo.SimilarTitles.of(m),
            pool = graph.content.movieFacets(p.id),
            facets = { tv.enktel.app.data.repo.SimilarTitles.of(it) },
        )
    }
    SimilarRail(
        titles = similar,
        poster = { it.poster },
        label = { it.name },
        subtitle = { if (it.year > 0) it.year.toString() else "" },
        onOpen = { nav.navigate("movie/${it.key}") },
    )
}

/**
 * "More like this", for either kind of title.
 *
 * Drawn only when there is something to draw — a heading over an empty row
 * reads as a fault, and a title with nothing in common with anything is a
 * perfectly ordinary thing for a catalogue to contain.
 */
@Composable
private fun <T> SimilarRail(
    titles: List<T>,
    poster: (T) -> String,
    label: (T) -> String,
    subtitle: (T) -> String,
    onOpen: (T) -> Unit,
) {
    if (titles.isEmpty()) return
    Spacer(Modifier.height(24.dp))
    tv.enktel.app.ui.components.SectionHeader("More like this")
    Spacer(Modifier.height(12.dp))
    LazyRow(
        modifier = Modifier.tvRailFocus(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        items(titles.size) { i ->
            val t = titles[i]
            PosterCard(
                title = label(t),
                imageUrl = poster(t),
                subtitle = subtitle(t),
                onClick = { onOpen(t) },
            )
        }
    }
    Spacer(Modifier.height(8.dp))
}

@Composable
fun WatchlistButton(graph: AppGraph, profileId: Long, kind: String, refId: Long, name: String, poster: String) {
    val saved by remember(profileId, kind, refId) { graph.watchlist.isSavedFlow(profileId, kind, refId) }.collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    tv.enktel.app.ui.ds.EnkActionTile(
        if (saved) Icons.Rounded.BookmarkAdded else Icons.Rounded.BookmarkAdd,
        "Watchlist",
        active = saved,
        onClick = { scope.launch { graph.watchlist.toggle(profileId, kind, refId, name, poster) } },
    )
}

@Composable
fun FavButton(graph: AppGraph, profileId: Long, kind: String, refId: Long) {
    val fav by remember(profileId, kind, refId) { graph.content.isFavoriteFlow(profileId, kind, refId) }
        .collectAsStateWithLifecycle(initialValue = false)
    val scope = rememberCoroutineScope()
    tv.enktel.app.ui.ds.EnkActionTile(
        if (fav) Icons.Rounded.Star else Icons.Rounded.StarBorder,
        "Favourite",
        active = fav,
        onClick = { scope.launch { graph.content.toggleFavorite(profileId, kind, refId) } },
    )
}

/**
 * Download / offline-status button. Reads liveness from the downloads DAO so
 * the label reflects state changes as the queue progresses ("⬇ Download" →
 * "⏳ Queued" → "✓ Saved") without a manual refresh.
 */
@Composable
fun DownloadButton(
    graph: AppGraph,
    id: String,
    profileId: Long,
    kind: String, // "movie" | "episode"
    refId: Long,
    title: String,
    poster: String,
    sourceUrl: String,
    seriesKey: String = "",
    seriesName: String = "",
    season: Int = 0,
    episode: Int = 0,
    tile: Boolean = false,
) {
    val exists by remember(id) { graph.db.downloadDao().existsFlow(id) }.collectAsStateWithLifecycle(initialValue = false)
    val done by remember(id) { graph.db.downloadDao().completedFlow(id) }.collectAsStateWithLifecycle(initialValue = false)
    val label = when {
        done -> "Saved offline"
        exists -> "Downloading…"
        else -> "Download"
    }
    val icon = when {
        done -> Icons.Rounded.DownloadDone
        exists -> Icons.Rounded.Downloading
        else -> Icons.Rounded.Download
    }
    val press: () -> Unit = press@{
        if (done) return@press
        if (exists) {
            graph.downloads.cancel(id)
        } else {
            graph.downloads.enqueue(
                tv.enktel.app.data.db.DownloadEntry(
                    id = id,
                    profileId = profileId,
                    kind = kind,
                    refId = refId,
                    seriesKey = seriesKey,
                    seriesName = seriesName,
                    season = season,
                    episode = episode,
                    title = title,
                    poster = poster,
                    sourceUrl = sourceUrl,
                )
            )
        }
    }
    if (tile) {
        tv.enktel.app.ui.ds.EnkActionTile(
            icon,
            when {
                done -> "Saved"
                exists -> "Saving…"
                else -> "Download"
            },
            active = done || exists,
            onClick = press,
        )
    } else {
        FocusButton(label, icon = icon, accent = done, onClick = press)
    }
}

@Suppress("ProduceStateDoesNotAssignValue")
@Composable
fun SeriesDetailsScreen(graph: AppGraph, nav: NavHostController, key: String) {
    val profile by produceState<Profile?>(initialValue = null) { value = graph.playlists.activeProfile() }
    val p = profile ?: return
    val series by produceState<Series?>(initialValue = null, key) { value = graph.content.oneSeries(key) }
    val s = series ?: return
    val details by produceState<SeriesDetails?>(initialValue = null, s.key) {
        value = runCatching { graph.content.seriesDetails(p, s.seriesId) }.getOrNull()
    }
    var season by remember { mutableIntStateOf(-1) }
    val seasons = details?.seasons ?: emptyMap()
    if (season == -1 && seasons.isNotEmpty()) season = seasons.keys.first()

    // Where the viewer has got to, episode by episode. Read once and keyed on
    // the episode id, so the rows can show a resume bar / watched tick and a
    // single "Continue" button can jump to the right episode. Re-read whenever
    // we return to this screen (resumeTick), so finishing an episode and
    // backing out updates the marks without reopening the series.
    var resumeTick by remember { mutableIntStateOf(0) }
    val epMarks by produceState(emptyMap<Long, tv.enktel.app.data.repo.EpisodeProgress.Mark>(), p.id, s.key, resumeTick) {
        value = graph.content.episodeProgress(p.id).associate { wp ->
            wp.refId to tv.enktel.app.data.repo.EpisodeProgress.mark(wp.positionMs, wp.durationMs)
        }
    }
    // Refresh the marks when this screen comes back to the foreground (e.g. after
    // playing an episode), by observing the nav lifecycle.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // Other series on this line that resemble this one. The catalogue itself,
    // not a recommendation service — a rail of titles the playlist does not
    // carry would be an advert for somebody else's library.
    // Off the UI thread and from a projection; see the film page.
    val similarSeries by tv.enktel.app.ui.components.rememberComputed(
        emptyList<tv.enktel.app.data.db.TitleFacets>(), p.id, s.key,
    ) {
        tv.enktel.app.data.repo.SimilarTitles.rank(
            seed = tv.enktel.app.data.repo.SimilarTitles.of(s),
            pool = graph.content.seriesFacets(p.id),
            facets = { tv.enktel.app.data.repo.SimilarTitles.of(it) },
        )
    }

    // v1.28.1 — narrower horizontal padding on phones so the metadata column
    // isn't squeezed to ~180 dp with 48 dp side gutters.
    val narrow = tv.enktel.app.BuildConfig.FLAVOR == "mobile" &&
        tv.enktel.app.ui.components.rememberScreenShape().narrow
    val hPad = tv.enktel.app.ui.components.rememberScreenShape().padH
    val posterW = if (narrow) 90.dp else 120.dp
    val posterH = if (narrow) 130.dp else 176.dp
    val gap = if (narrow) 14.dp else 24.dp
    // The poster stands in when TMDB has no backdrop; see the film page.
    val seriesHero = s.backdrop.ifBlank { s.poster }
    Box(Modifier.fillMaxSize()) {
    if (seriesHero.isNotBlank()) {
        // Series never had a hero image at all — only films did, and only when
        // the panel supplied one. This is the enriched TMDB backdrop, so it is
        // there for every series TMDB knows.
        AsyncImage(
            model = seriesHero, contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
            alpha = 0.25f,
        )
        Box(Modifier.fillMaxSize().cinematicScrim(maxAlpha = 1f, base = EnktelBg))
    }
    // Same as the film page, and composed before the content for the reason
    // given there: this page returns early while its episodes load, so
    // anything written after that point is not drawn in the one state where
    // leaving is most likely to be what the viewer wants.
    BackArrowOverlay(showBack = showBackOn(), nav = nav)
    val backBand = if (showBackOn()) tv.enktel.app.ui.components.BACK_ARROW_BAND else 0.dp
    Column(
        Modifier.fillMaxSize()
            .padding(horizontal = hPad, vertical = 20.dp)
            .padding(top = backBand),
    ) {
        // Playing an episode, in one place: the per-row tap, the "Continue"
        // button and anywhere else all open the player the same way, seeding
        // the first roll-over so autoplay has somewhere to go without a network
        // round-trip. See the per-episode comment below for why only the first
        // hop is seeded.
        val playEpisode = fun(ep: tv.enktel.app.data.repo.EpisodeInfo) {
            val epUrl = XtreamClient.episodeUrl(p, ep.id, ep.ext)
            val pk = "${p.id}:episode:${ep.id}"
            val next = tv.enktel.app.data.repo.NextEpisode.after(seasons, ep.id)
            val nextRoute = next?.let {
                vodPlayerRoute(
                    XtreamClient.episodeUrl(p, it.id, it.ext),
                    tv.enktel.app.data.repo.NextEpisode.title(s.name, it),
                    "${p.id}:episode:${it.id}",
                    poster = s.poster,
                    seriesId = s.seriesId,
                    episodeId = it.id,
                    seriesName = s.name,
                )
            }.orEmpty()
            val nextLabel = next?.let { tv.enktel.app.data.repo.NextEpisode.label(it) }.orEmpty()
            nav.navigate(
                vodPlayerRoute(
                    epUrl, tv.enktel.app.data.repo.NextEpisode.title(s.name, ep), pk,
                    nextRoute = nextRoute, nextLabel = nextLabel, poster = s.poster,
                    seriesId = s.seriesId, episodeId = ep.id, seriesName = s.name,
                ),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(posterW).height(posterH).clip(RoundedCornerShape(16.dp)).background(EnktelSurfaceHigh)) {
                if (s.poster.isNotBlank()) {
                    AsyncImage(model = s.poster, contentDescription = s.name, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                }
            }
            Spacer(Modifier.width(gap))
            Column(Modifier.weight(1f)) {
                Text(
                    s.name,
                    color = tv.enktel.app.ui.theme.EnktelTextOnArt,
                    style = tv.enktel.app.ui.theme.EnktelType.headline,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    tv.enktel.app.data.metadata.RatingRank.badge(s.imdbRating, s.imdbVotes)
                        .takeIf { it.isNotEmpty() }
                        ?.let { Badge(it, color = ImdbYellow) }
                    if (s.rating > 0) Badge("★ ${"%.1f".format(s.rating)}")
                    if (s.genre.isNotBlank()) Badge(s.genre.take(30))
                    // Not until the episodes are in. This read "0 seasons" for
                    // as long as the panel took to answer, which on a slow one
                    // is long enough to believe it.
                    if (details != null) {
                        Badge("${seasons.size} season${if (seasons.size == 1) "" else "s"}")
                    }
                }
                Spacer(Modifier.height(8.dp))
                val plot = details?.plot?.ifBlank { s.plot } ?: s.plot
                if (plot.isNotBlank()) {
                    Text(
                        plot,
                        color = tv.enktel.app.ui.theme.EnktelTextOnArt.copy(alpha = 0.88f),
                        style = tv.enktel.app.ui.theme.EnktelType.body,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.widthIn(max = 620.dp),
                    )
                }
                Spacer(Modifier.height(8.dp))
                // Series had no trailer button at all — only films did, for no
                // reason other than nobody having added one.
                var seriesTrailer by remember { mutableStateOf<String?>(null) }
                var seriesAlts by remember { mutableStateOf<List<String>>(emptyList()) }
                androidx.compose.runtime.LaunchedEffect(s.tmdbId, s.name) {
                    val keys = runCatching {
                        graph.trailers.trailerKeys(s.tmdbId, s.name, isSeries = true)
                    }.getOrDefault(emptyList())
                    seriesTrailer = keys.firstOrNull()
                        ?: runCatching {
                            graph.trailers.trailerKey(s.tmdbId, s.name, isSeries = true)
                        }.getOrNull()
                    seriesAlts = keys.drop(1)
                }
                // Wraps. As a plain Row, Trailer + IMDb + Favorite + Watchlist +
                // Share is wider than a phone, and Share was left as a sliver
                // of button against the right-hand edge.
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    // One button that picks up the series where the viewer left
                    // it — resuming a part-watched episode, or starting the one
                    // after the last they finished. The per-episode list below
                    // still lets them jump anywhere; this is the "just keep
                    // going" control a series page was missing. Only shown once
                    // the episodes are in (so it can resolve a real episode) and
                    // only when there is a sensible one to play — a brand-new
                    // series falls through to the episode list's own first row.
                    if (details != null) {
                        val resumeEp = tv.enktel.app.data.repo.EpisodeProgress.nextToWatch(seasons, epMarks)
                        if (resumeEp != null) {
                            FocusButton(
                                tv.enktel.app.data.repo.EpisodeProgress.label(resumeEp, epMarks[resumeEp.id]),
                                icon = Icons.Rounded.PlayArrow,
                                kind = ButtonKind.Primary,
                                onClick = { playEpisode(resumeEp) },
                            )
                        }
                    }
                }
                Spacer(Modifier.height(14.dp))
                androidx.compose.foundation.layout.FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    WatchlistButton(graph, p.id, "series", s.seriesId, s.name, s.poster)
                    FavButton(graph, p.id, "series", s.seriesId)
                    seriesTrailer?.let { key ->
                        tv.enktel.app.ui.ds.EnkActionTile(Icons.Rounded.Movie, "Trailer", onClick = {
                            nav.navigate(
                                "trailer?key=$key&title=${tv.enktel.app.encode(s.name)}" +
                                    "&alts=${seriesAlts.joinToString(",")}",
                            )
                        })
                    }
                    ShareTile(tv.enktel.app.DeepLink.Target.Series(s.seriesId, s.name))
                    ImdbButton(s.imdbId)
                }
            }
        }
        Spacer(Modifier.height(20.dp))
        if (details == null) {
            CenterMessage("Loading episodes…")
            return
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            tv.enktel.app.ui.components.ChipRowLabel("Season")
            Spacer(Modifier.weight(1f))
            FocusButton("Download season", icon = Icons.Rounded.Download, onClick = {
                val entries = seasons[season].orEmpty().map { ep ->
                    tv.enktel.app.data.db.DownloadEntry(
                        id = "${p.id}:episode:${ep.id}",
                        profileId = p.id,
                        kind = "episode",
                        refId = ep.id,
                        seriesKey = s.key,
                        seriesName = s.name,
                        season = ep.season,
                        episode = ep.episode,
                        title = "${s.name} S${ep.season}E${ep.episode} · ${ep.title}",
                        poster = s.poster,
                        sourceUrl = XtreamClient.episodeUrl(p, ep.id, ep.ext),
                    )
                }
                graph.downloads.enqueueMany(entries)
            })
            FocusButton("Download all", icon = Icons.Rounded.Download, onClick = {
                val entries = seasons.values.flatten().map { ep ->
                    tv.enktel.app.data.db.DownloadEntry(
                        id = "${p.id}:episode:${ep.id}",
                        profileId = p.id,
                        kind = "episode",
                        refId = ep.id,
                        seriesKey = s.key,
                        seriesName = s.name,
                        season = ep.season,
                        episode = ep.episode,
                        title = "${s.name} S${ep.season}E${ep.episode} · ${ep.title}",
                        poster = s.poster,
                        sourceUrl = XtreamClient.episodeUrl(p, ep.id, ep.ext),
                    )
                }
                graph.downloads.enqueueMany(entries)
            })
        }
        Spacer(Modifier.height(6.dp))
        LazyRow(modifier = Modifier.tvRailFocus(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            items(seasons.keys.toList()) { sn ->
                tv.enktel.app.ui.components.GlassChip(
                    "S$sn", selected = sn == season,
                    onClick = { season = sn },
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(seasons[season].orEmpty(), key = { it.id }) { ep ->
                val mark = epMarks[ep.id]
                val onPlay = { playEpisode(ep) }
                androidx.tv.material3.Surface(
                    onClick = onPlay,
                    modifier = Modifier.fillMaxWidth().tapClick(onPlay),
                    colors = tv.enktel.app.ui.components.RowFocus.colors(),
                    border = tv.enktel.app.ui.components.RowFocus.border(RoundedCornerShape(12.dp)),
                    scale = tv.enktel.app.ui.components.RowFocus.scale(),
                    shape = androidx.tv.material3.ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
                ) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        // The episode's own still, when the panel carried one.
                        // A 16:9 thumbnail makes a long season scannable by sight
                        // the way the E-number alone never did; it falls back to
                        // the number tile when there is no image, so M3U lines
                        // that carry no stills look exactly as before.
                        if (ep.poster.isNotBlank()) {
                            Box(
                                Modifier.width(72.dp).height(40.dp)
                                    .clip(RoundedCornerShape(4.dp)).background(EnktelSurfaceHigh),
                            ) {
                                AsyncImage(
                                    model = ep.poster, contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                // A finished episode is dimmed under a tick, in
                                // place over its still, so a read-through season
                                // shows at a glance what is left.
                                if (mark?.finished == true) {
                                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "E${ep.episode}",
                                color = tv.enktel.app.ui.theme.EnktelBlue, fontWeight = FontWeight.Bold, fontSize = 13.sp,
                                modifier = Modifier.width(34.dp),
                            )
                        } else {
                            Text(
                                "E${ep.episode}",
                                color = tv.enktel.app.ui.theme.EnktelBlue, fontWeight = FontWeight.Bold, fontSize = 14.sp,
                                modifier = Modifier.width(48.dp),
                            )
                        }
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (mark?.finished == true) {
                                    Text(
                                        "✓ ",
                                        color = tv.enktel.app.ui.theme.EnktelBlue,
                                        fontSize = 13.sp, fontWeight = FontWeight.Bold,
                                    )
                                }
                                Text(
                                    ep.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = if (mark?.finished == true) EnktelTextDim
                                        else tv.enktel.app.ui.theme.EnktelTextOnArt,
                                )
                            }
                            // A thin resume bar for a part-watched episode — the
                            // same cue the Continue Watching rail uses, so "where
                            // was I in this season" reads off the list directly.
                            val pct = mark?.takeIf { it.inProgress }?.percent
                            if (pct != null) {
                                Spacer(Modifier.height(5.dp))
                                Box(
                                    Modifier.fillMaxWidth().height(3.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .background(tv.enktel.app.ui.theme.EnktelTextOnArt.copy(alpha = 0.18f)),
                                ) {
                                    Box(
                                        Modifier.fillMaxWidth(pct / 100f).height(3.dp)
                                            .clip(RoundedCornerShape(4.dp))
                                            .background(tv.enktel.app.ui.theme.EnktelBlue),
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                            } else if (ep.plot.isNotBlank()) {
                                Text(ep.plot, fontSize = 11.sp, color = EnktelTextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        if (ep.durationSecs > 0) {
                            Spacer(Modifier.width(10.dp))
                            Text("${ep.durationSecs / 60} min", fontSize = 12.sp, color = EnktelTextDim)
                        }
                        Spacer(Modifier.width(10.dp))
                        DownloadButton(
                            graph = graph,
                            id = "${p.id}:episode:${ep.id}",
                            profileId = p.id,
                            kind = "episode",
                            refId = ep.id,
                            title = "${s.name} S${ep.season}E${ep.episode} · ${ep.title}",
                            poster = s.poster,
                            sourceUrl = XtreamClient.episodeUrl(p, ep.id, ep.ext),
                            seriesKey = s.key,
                            seriesName = s.name,
                            season = ep.season,
                            episode = ep.episode,
                        )
                    }
                }
            }
            // Inside the list rather than under it: the episode list already
            // owns the remaining height, so anything placed after it would be
            // squeezed to nothing. As the last item it simply scrolls into
            // view once the season has been read through, which is also when
            // somebody is most likely to want the next thing to watch.
            item {
                SimilarRail(
                    titles = similarSeries,
                    poster = { it.poster },
                    label = { it.name },
                    subtitle = { if (it.year > 0) it.year.toString() else "" },
                    // Was "seriesDetails/${'$'}{it.key}", which is not an
                    // interpolation: `${'$'}` is a literal dollar sign, so the
                    // route was the text "seriesDetails/$" + "{it.key}" and every
                    // card in this rail opened a series that does not exist — a
                    // blank page. See DetailRoutesTest.
                    onOpen = { nav.navigate(seriesDetailsRoute(it.key)) },
                )
            }
        }
    }
    }
}

/** Whether this build draws its own way back. See BackArrow. */
private fun showBackOn(): Boolean = tv.enktel.app.BuildConfig.FLAVOR == "mobile"

/**
 * The corner arrow, lifted above the page it sits on.
 *
 * zIndex rather than composition order, so it cannot be skipped by a page
 * that returns early — see the call sites.
 */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.BackArrowOverlay(
    showBack: Boolean,
    nav: NavHostController,
) {
    if (!showBack) return
    tv.enktel.app.ui.components.BackArrow(
        onClick = { nav.popBackStack() },
        modifier = Modifier
            .align(Alignment.TopStart)
            .zIndex(1f)
            .padding(12.dp),
    )
}

/** IMDb's brand yellow. A fixed mark, so it does not follow the theme accent. */
private val ImdbYellow = Color(0xFFF5C518)

/**
 * "IMDb ↗", but only when the device can actually get there.
 *
 * The device is asked before the button is offered, rather than after it is
 * pressed. A sideloaded Fire TV Stick frequently has neither the IMDb app nor
 * a browser installed, and firing an `ACTION_VIEW` at one is then a no-op that
 * `runCatching` swallows — the button does nothing, reports nothing, and looks
 * broken. That is exactly the fault the trailer button had before it was
 * replaced by the in-app player, and it is not worth repeating.
 *
 * `resolveActivity` can only see a handler because the manifest declares both
 * schemes under `<queries>`; from API 30 an undeclared intent resolves to null
 * however many browsers are installed.
 */
@Composable
private fun ImdbButton(imdbId: String) {
    val context = androidx.compose.ui.platform.LocalContext.current
    // Keyed on the id: a details screen is reused as the viewer moves between
    // titles, and the answer changes with the id, not with the recomposition.
    val target = androidx.compose.runtime.remember(imdbId) {
        tv.enktel.app.data.metadata.ImdbLinks.targets(imdbId).firstOrNull { url ->
            val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri())
            context.packageManager.resolveActivity(intent, 0) != null
        }
    } ?: return

    tv.enktel.app.ui.ds.EnkActionTile(Icons.AutoMirrored.Rounded.OpenInNew, "IMDb", onClick = {
        runCatching {
            context.startActivity(
                android.content.Intent(android.content.Intent.ACTION_VIEW, target.toUri())
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    })
}

/** Share, as a titled round button for the details pages. */
@Composable
private fun ShareTile(target: tv.enktel.app.DeepLink.Target) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val toaster = tv.enktel.app.ui.components.LocalToaster.current
    tv.enktel.app.ui.ds.EnkActionTile(Icons.Rounded.Share, "Share", onClick = {
        if (!tv.enktel.app.ui.components.shareTarget(context, target)) toaster.info("Link copied to the clipboard")
    })
}

/**
 * The route that opens a box set's page.
 *
 * A function rather than a string at each call site because the one place
 * that wrote it by hand got it wrong in a way a compiler cannot see: a string
 * template with a stray `${'$'}` in it is still a valid string.
 */
internal fun seriesDetailsRoute(key: String): String = "seriesDetails/$key"

