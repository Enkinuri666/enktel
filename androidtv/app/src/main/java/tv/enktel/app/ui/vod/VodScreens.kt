package tv.enktel.app.ui.vod

import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Theaters
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import tv.enktel.app.ui.components.modalFocusTrap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import coil3.compose.AsyncImage
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import kotlinx.coroutines.launch
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import tv.enktel.app.AppGraph
import tv.enktel.app.data.db.Profile
import tv.enktel.app.ui.components.CenterMessage
import tv.enktel.app.ui.components.PosterCard
import tv.enktel.app.ui.components.SectionTitle
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.components.tvRailFocus
import tv.enktel.app.ui.components.tvGridFocus
import tv.enktel.app.ui.components.browseContentEntry

/** Shared PIN gate for locked VOD/series categories. */
class ParentalGateState {
    var isLockedImpl: (String) -> Boolean = { false }
    var pinHash: String = ""
    var prompting by androidx.compose.runtime.mutableStateOf(false)
    val isLocked: (String) -> Boolean get() = isLockedImpl
    val prompt: (String) -> Unit = { prompting = true }

    @Composable
    fun Dialog() {
        if (!prompting) return
        val toaster = tv.enktel.app.ui.components.LocalToaster.current
        tv.enktel.app.ui.components.PinDialog(
            title = "Locked category — enter PIN",
            onSubmit = { pin ->
                if (tv.enktel.app.util.Pin.matches(pin, pinHash)) {
                    tv.enktel.app.util.UnlockSession.unlocked = true
                    prompting = false
                    toaster.success("Unlocked")
                } else {
                    toaster.error("Wrong PIN")
                }
            },
            onDismiss = { prompting = false },
        )
    }
}

@Composable
fun rememberParentalGate(graph: AppGraph, kind: String): ParentalGateState {
    val pinHash by graph.settings.parentalPinHash.collectAsStateWithLifecycle(initialValue = "")
    val locked by graph.settings.lockedCategories.collectAsStateWithLifecycle(initialValue = emptySet())
    val state = remember { ParentalGateState() }
    state.pinHash = pinHash
    state.isLockedImpl = { catId ->
        pinHash.isNotBlank() && !tv.enktel.app.util.UnlockSession.unlocked && "$kind:$catId" in locked
    }
    return state
}

/**
 * The top of the film and series browsers.
 *
 * EnkTel 2 puts the four ways into the library in one strip: Movies, Series,
 * Platforms and Coming soon. Before, Platforms and Coming soon were only on
 * the More sheet and the Discover screen repeated the films' own rows, so the
 * same posters turned up in three places under three names.
 *
 * Categories are a single row of chips on every screen size. Provider names
 * are cleaned up the same way the live channel list does it, so a phone no
 * longer shows "|EN| ● NETFLIX MOVIES" as a button.
 */
@Composable
private fun VodHeader(
    title: String,
    route: String,
    count: Int?,
    nav: NavHostController,
    categories: List<tv.enktel.app.data.db.Category>,
    cat: String?,
    isLocked: (String) -> Boolean,
    onLocked: (String) -> Unit,
    onCat: (String?) -> Unit,
    searchOpen: Boolean,
    onToggleSearch: () -> Unit,
) {
    val tvLayout = tv.enktel.app.BuildConfig.FLAVOR == "tv"
    val gutter = if (tvLayout) tv.enktel.app.ui.ds.EnkGutterTv else tv.enktel.app.ui.ds.EnkGutterPhone
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        tv.enktel.app.ui.ds.EnkTopBar(
            title = title,
            subtitle = when (count) {
                null -> ""
                1 -> "1 title"
                else -> "%,d titles".format(count)
            },
            modifier = Modifier.padding(horizontal = gutter),
            actions = {
                tv.enktel.app.ui.ds.EnkIconButton(
                    androidx.compose.material.icons.Icons.Rounded.Search,
                    contentDescription = "Search $title",
                    onClick = onToggleSearch,
                    container = if (searchOpen) tv.enktel.app.ui.theme.EnktelText.copy(alpha = 0.16f) else EnktelSurfaceHigh,
                )
                tv.enktel.app.ui.ds.EnkIconButton(
                    androidx.compose.material.icons.Icons.Rounded.Settings,
                    contentDescription = "Settings",
                    onClick = { nav.navigate("settings") { launchSingleTop = true } },
                )
            },
        )
        Spacer(Modifier.height(12.dp))
        Box(Modifier.padding(horizontal = gutter)) {
            tv.enktel.app.ui.ds.SectionTabs("vod", route, nav)
        }
        if (categories.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            androidx.compose.foundation.lazy.LazyRow(
                modifier = Modifier.tvRailFocus(),
                contentPadding = PaddingValues(horizontal = gutter),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    tv.enktel.app.ui.components.GlassChip(
                        "All", selected = cat == null,
                        onClick = { onCat(null) },
                    )
                }
                items(categories, key = { it.categoryId }) { c ->
                    val locked = isLocked(c.categoryId)
                    val label = tv.enktel.app.data.repo.ChannelFilters.categoryLabel(c.name).ifBlank { c.name }
                    tv.enktel.app.ui.components.GlassChip(
                        (if (locked) "🔒 " else "") + label,
                        selected = cat == c.categoryId,
                        onClick = { if (locked) onLocked(c.categoryId) else onCat(c.categoryId) },
                    )
                }
            }
        }
    }
}

/**
 * Shared backdrop shell for the Movies and Series browsers.
 *
 * Installs the [tv.enktel.app.ui.components.FocusedPosterState] every
 * [PosterCard] reports into, then layers, back to front:
 *   1. the Ambilight colour wash pulled from the focused poster,
 *   2. the grid itself.
 *
 * The backdrop sits below the content in Z order and takes no input, so D-pad
 * focus and touch behave exactly as they did before.
 */
@Composable
private fun VodBrowseShell(content: @Composable () -> Unit) {
    val focusedPoster = tv.enktel.app.ui.components.rememberFocusedPosterState()
    androidx.compose.runtime.CompositionLocalProvider(
        tv.enktel.app.ui.components.LocalFocusedPoster provides focusedPoster,
    ) {
        Box(Modifier.fillMaxSize()) {
            tv.enktel.app.ui.components.AmbilightGlow(
                imageUrl = focusedPoster.currentUrl,
                modifier = Modifier.align(Alignment.TopCenter),
            )
            content()
        }
    }
}

@Composable
fun MoviesScreen(graph: AppGraph, nav: NavHostController) {
    val profile by produceState<Profile?>(initialValue = null) { value = graph.playlists.activeProfile() }
    val p = profile ?: return
    // rememberSaveable, not remember: opening a film disposes this screen, and
    // with a plain remember the category, the decade and the search box came
    // back empty — so "back" from a film you did not want meant picking
    // Ex-Yu movies and 2010+ and scrolling down again, every time. See
    // BrowsePosition, which does the same job for how far down the grid was.
    var cat by rememberSaveable { mutableStateOf<String?>(null) }
    val categories by remember(p.id) { graph.content.categories(p.id, "vod") }.collectAsStateWithLifecycle(initialValue = emptyList())
    // null until the query has answered. An empty list here used to mean two
    // different things — "still reading the table" and "nothing in it" — and
    // the grid drew "No movies in this category" for both, so that message
    // flashed up on every visit for as long as the database took.
    val raw by remember(p.id, cat) {
        if (cat == null) graph.content.movies(p.id) else graph.content.moviesIn(p.id, cat!!)
    }.collectAsStateWithLifecycle<List<tv.enktel.app.data.db.Movie>?>(initialValue = null)
    val sort by graph.settings.vodSort.collectAsStateWithLifecycle(initialValue = "added")
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var genreFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var decadeFilter by rememberSaveable { mutableStateOf<Int?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    // Indexed once when the library arrives, arranged again when a filter
    // changes, and neither on the UI thread. This was a filter and a sort of
    // the whole table inside remember { }, which froze the screen for as long
    // as it took: over a second on a Fire TV Stick for a large library on
    // A–Z, again for every chip and every typed letter. See VodShelf.
    val index by tv.enktel.app.ui.components.rememberComputed<tv.enktel.app.data.repo.VodShelf.Index<tv.enktel.app.data.db.Movie>?>(
        null, raw,
    ) { raw?.let { tv.enktel.app.data.repo.VodShelf.movies(it) } }
    val arranged by tv.enktel.app.ui.components.rememberComputed<List<tv.enktel.app.data.db.Movie>?>(
        null, index, sort, genreFilter, decadeFilter, query,
    ) { index?.let { tv.enktel.app.data.repo.VodShelf.arrange(it, sort, genreFilter, decadeFilter, query) } }
    val genres = index?.genres.orEmpty()
    val movies = arranged.orEmpty()
    val loading = arranged == null
    val gate = rememberParentalGate(graph, "vod")

    // Pull-to-refresh (phone only — see PullRefreshBox). Re-syncs the catalogue;
    // the grid is a Flow and redraws as the new rows land.
    var vodRefreshing by remember(p.id) { mutableStateOf(false) }
    val onVodRefresh = {
        if (!vodRefreshing) {
            vodRefreshing = true
            scope.launch {
                try { graph.content.refreshAll(p) }
                catch (ce: kotlinx.coroutines.CancellationException) { throw ce }
                catch (_: Exception) { /* best-effort */ }
                vodRefreshing = false
            }
        }
        Unit
    }

    // v1.26.0 — phone portrait uses chip-row + full-width grid instead of a
    // vertical sidebar, so the poster grid isn't squeezed into a single
    // column on ~410 dp handsets. TV and tablet/landscape keep the sidebar.
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val narrow = tv.enktel.app.BuildConfig.FLAVOR == "mobile" && shape.narrow
    // Smaller tiles when the viewport is short. A landscape phone was handed
    // the full 118 dp cell, so the grid showed one and a bit rows of posters
    // between the header and the nav bar — wide, and almost nothing in it.
    val cellSize = when {
        shape.short -> 92.dp
        narrow -> 104.dp
        // The category list is a button now, not a column, so the grid has the
        // whole width — the posters can be the size a television wants rather
        // than the size left over beside a sidebar.
        else -> 150.dp
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val gridEntry = remember { FocusRequester() }

    VodBrowseShell {
        val contentReady = !loading && movies.isNotEmpty()
        Column(Modifier.fillMaxSize().browseContentEntry(gridEntry, contentReady)) {
            VodHeader(
                title = tv.enktel.app.i18n.LocalStrings.current.navLabel("movies") ?: "Movies",
                route = "movies",
                count = arranged?.size,
                nav = nav,
                categories = categories,
                cat = cat,
                isLocked = gate.isLocked,
                onLocked = gate.prompt,
                onCat = { cat = it },
                searchOpen = searchOpen || query.isNotEmpty(),
                onToggleSearch = { if (searchOpen && query.isNotEmpty()) query = ""; searchOpen = !searchOpen },
            )
            MoviesGrid(
                movies = movies, loading = loading, categories = categories, cat = cat, nav = nav,
                cellSize = cellSize, sort = sort, genres = genres,
                genreFilter = genreFilter, onGenre = { genreFilter = it },
                decadeFilter = decadeFilter, onDecade = { decadeFilter = it },
                onSort = { scope.launch { graph.settings.setVodSort(it) } },
                query = query, onQuery = { query = it },
                searchOpen = searchOpen || query.isNotEmpty(),
                refreshing = vodRefreshing, onRefresh = onVodRefresh,
                gridEntry = gridEntry,
            )
        }
    }
    gate.Dialog()
}

@Composable
private fun MoviesGrid(
    movies: List<tv.enktel.app.data.db.Movie>,
    loading: Boolean,
    categories: List<tv.enktel.app.data.db.Category>,
    cat: String?,
    nav: NavHostController,
    cellSize: androidx.compose.ui.unit.Dp,
    sort: String,
    genres: List<String>,
    genreFilter: String?,
    onGenre: (String?) -> Unit,
    decadeFilter: Int?,
    onDecade: (Int?) -> Unit,
    onSort: (String) -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    searchOpen: Boolean = false,
    refreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    gridEntry: FocusRequester,
) {
    Column(Modifier.fillMaxSize()) {
        FilterBar(
            sort = sort,
            sortOptions = listOf("name" to "A–Z", "rating" to "Top rated", "added" to "Recently added", "year" to "Newest"),
            onSort = onSort,
            genres = genres,
            genreFilter = genreFilter,
            onGenre = onGenre,
            decadeFilter = decadeFilter,
            onDecade = onDecade,
            query = query,
            onQuery = onQuery,
            searchOpen = searchOpen,
        )
        if (loading) {
            ShelfSkeleton(cellSize)
        } else if (movies.isEmpty()) {
            CenterMessage(if (query.isNotEmpty() || genreFilter != null || decadeFilter != null) "No movies match these filters." else "No movies in this category yet.", icon = androidx.compose.material.icons.Icons.Rounded.Movie)
        } else {
            // Hoisted out of the grid's content so the restored position can
            // count it: the hero occupies the grid's first slot, so every
            // poster sits one index further along than it does in `movies`.
            val hero = movies.firstOrNull { it.poster.isNotBlank() && it.rating >= 6.0 }
                ?: movies.firstOrNull { it.poster.isNotBlank() }
            val heroSlots = if (hero != null) 1 else 0
            // Comes back where the viewer left it after they open a film and
            // decide against it — see BrowsePosition. The signature is
            // everything that decides what is in this list, so changing a
            // filter starts its own list at the top rather than halfway down
            // someone else's.
            val pos = tv.enktel.app.ui.components.rememberBrowsePosition(
                signature = listOf(cat, genreFilter, decadeFilter, query, sort).joinToString("\u0001"),
                itemCount = movies.size + heroSlots,
            )
            tv.enktel.app.ui.components.PullRefreshBox(
                refreshing = refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
                enabled = tv.enktel.app.BuildConfig.FLAVOR == "mobile",
            ) {
            LazyVerticalGrid(
                // v1.25.0/v1.26.0 — denser adaptive grid: 104-118 dp cells.
                columns = GridCells.Adaptive(cellSize),
                state = pos.state,
                contentPadding = PaddingValues(horizontal = if (tv.enktel.app.BuildConfig.FLAVOR == "tv") 40.dp else 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize().focusRequester(gridEntry).tvGridFocus(pos.focusEntry),
            ) {
                    if (hero != null) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            CategoryHero(
                                title = hero.name,
                                poster = hero.poster,
                                rating = hero.rating,
                                year = hero.year,
                                genre = hero.genre,
                                subtitle = if (cat != null) categories.firstOrNull { it.categoryId == cat }?.name ?: "Featured" else "Top pick in this library",
                                onOpen = { nav.navigate("movie/${hero.key}") },
                            )
                        }
                    }
                itemsIndexed(movies, key = { _, m -> m.key }) { index, m ->
                    PosterCard(
                        title = m.name,
                        imageUrl = m.poster,
                        subtitle = buildString {
                            if (m.year > 0) append(m.year)
                            if (m.rating > 0) { if (isNotEmpty()) append(" · "); append("★ ${"%.1f".format(m.rating)}") }
                        },
                        onClick = { nav.navigate("movie/${m.key}") },
                        // Where a remote re-enters the grid. See BrowsePosition.
                        modifier = pos.anchor(index + heroSlots),
                        // Enriched rows carry a TMDB id, which is all the hover
                        // auto-trailer needs to find the clip.
                    )
                }
            }
            }
        }
    }
}

@Composable
private fun SeriesGrid(
    series: List<tv.enktel.app.data.db.Series>,
    loading: Boolean,
    categories: List<tv.enktel.app.data.db.Category>,
    cat: String?,
    nav: NavHostController,
    cellSize: androidx.compose.ui.unit.Dp,
    sort: String,
    genres: List<String>,
    genreFilter: String?,
    onGenre: (String?) -> Unit,
    decadeFilter: Int?,
    onDecade: (Int?) -> Unit,
    onSort: (String) -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    searchOpen: Boolean = false,
    refreshing: Boolean = false,
    onRefresh: () -> Unit = {},
    gridEntry: FocusRequester,
) {
    Column(Modifier.fillMaxSize()) {
        FilterBar(
            sort = sort,
            sortOptions = listOf("name" to "A–Z", "rating" to "Top rated", "year" to "Newest"),
            onSort = onSort,
            genres = genres,
            genreFilter = genreFilter,
            onGenre = onGenre,
            decadeFilter = decadeFilter,
            onDecade = onDecade,
            query = query,
            onQuery = onQuery,
            searchOpen = searchOpen,
        )
        if (loading) {
            ShelfSkeleton(cellSize)
        } else if (series.isEmpty()) {
            CenterMessage(if (query.isNotEmpty() || genreFilter != null || decadeFilter != null) "No series match these filters." else "No series in this category yet.", icon = androidx.compose.material.icons.Icons.Rounded.Theaters)
        } else {
            // Hoisted for the same reason as the film grid: the hero takes the
            // grid's first slot, so the posters are offset by one.
            val hero = series.firstOrNull { it.poster.isNotBlank() && it.rating >= 6.0 }
                ?: series.firstOrNull { it.poster.isNotBlank() }
            val heroSlots = if (hero != null) 1 else 0
            // Same as the film grid: back from a box set returns to the row it
            // was opened from. See BrowsePosition.
            val pos = tv.enktel.app.ui.components.rememberBrowsePosition(
                signature = listOf(cat, genreFilter, decadeFilter, query, sort).joinToString("\u0001"),
                itemCount = series.size + heroSlots,
            )
            tv.enktel.app.ui.components.PullRefreshBox(
                refreshing = refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize(),
                enabled = tv.enktel.app.BuildConfig.FLAVOR == "mobile",
            ) {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(cellSize),
                state = pos.state,
                contentPadding = PaddingValues(horizontal = if (tv.enktel.app.BuildConfig.FLAVOR == "tv") 40.dp else 18.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize().focusRequester(gridEntry).tvGridFocus(pos.focusEntry),
            ) {
                if (hero != null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        CategoryHero(
                            title = hero.name,
                            poster = hero.poster,
                            rating = hero.rating,
                            year = hero.year,
                            genre = hero.genre,
                            subtitle = if (cat != null) categories.firstOrNull { it.categoryId == cat }?.name ?: "Featured" else "Top pick in this library",
                            onOpen = { nav.navigate("seriesDetails/${hero.key}") },
                        )
                    }
                }
                itemsIndexed(series, key = { _, s -> s.key }) { index, s ->
                    PosterCard(
                        modifier = pos.anchor(index + heroSlots),
                        title = s.name,
                        imageUrl = s.poster,
                        subtitle = buildString {
                            if (s.year > 0) append(s.year)
                            if (s.rating > 0) { if (isNotEmpty()) append(" · "); append("★ ${"%.1f".format(s.rating)}") }
                        },
                        onClick = { nav.navigate("seriesDetails/${s.key}") },
                    )
                }
            }
            }
        }
    }
}

@Composable
fun SeriesScreen(graph: AppGraph, nav: NavHostController) {
    val profile by produceState<Profile?>(initialValue = null) { value = graph.playlists.activeProfile() }
    val p = profile ?: return
    // Same reason as MoviesScreen: a browse screen that forgets where you were
    // the moment you open something makes browsing a chore.
    var cat by rememberSaveable { mutableStateOf<String?>(null) }
    val categories by remember(p.id) { graph.content.categories(p.id, "series") }.collectAsStateWithLifecycle(initialValue = emptyList())
    // null until the query has answered; see MoviesScreen.
    val raw by remember(p.id, cat) {
        if (cat == null) graph.content.series(p.id) else graph.content.seriesIn(p.id, cat!!)
    }.collectAsStateWithLifecycle<List<tv.enktel.app.data.db.Series>?>(initialValue = null)
    val gate = rememberParentalGate(graph, "series")
    val sort by graph.settings.vodSort.collectAsStateWithLifecycle(initialValue = "added")
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var genreFilter by rememberSaveable { mutableStateOf<String?>(null) }
    var decadeFilter by rememberSaveable { mutableStateOf<Int?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    // Same reasoning as the film list: off the UI thread, and indexed once.
    val index by tv.enktel.app.ui.components.rememberComputed<tv.enktel.app.data.repo.VodShelf.Index<tv.enktel.app.data.db.Series>?>(
        null, raw,
    ) { raw?.let { tv.enktel.app.data.repo.VodShelf.series(it) } }
    val arranged by tv.enktel.app.ui.components.rememberComputed<List<tv.enktel.app.data.db.Series>?>(
        null, index, sort, genreFilter, decadeFilter, query,
    ) { index?.let { tv.enktel.app.data.repo.VodShelf.arrange(it, sort, genreFilter, decadeFilter, query) } }
    val genres = index?.genres.orEmpty()
    val series = arranged.orEmpty()
    val loading = arranged == null

    // Pull-to-refresh (phone only — see PullRefreshBox). Re-syncs the catalogue.
    var vodRefreshing by remember(p.id) { mutableStateOf(false) }
    val onVodRefresh = {
        if (!vodRefreshing) {
            vodRefreshing = true
            scope.launch {
                try { graph.content.refreshAll(p) }
                catch (ce: kotlinx.coroutines.CancellationException) { throw ce }
                catch (_: Exception) { /* best-effort */ }
                vodRefreshing = false
            }
        }
        Unit
    }

    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val narrow = tv.enktel.app.BuildConfig.FLAVOR == "mobile" && shape.narrow
    // Smaller tiles when the viewport is short. A landscape phone was handed
    // the full 118 dp cell, so the grid showed one and a bit rows of posters
    // between the header and the nav bar — wide, and almost nothing in it.
    val cellSize = when {
        shape.short -> 92.dp
        narrow -> 104.dp
        // The category list is a button now, not a column, so the grid has the
        // whole width — the posters can be the size a television wants rather
        // than the size left over beside a sidebar.
        else -> 150.dp
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val gridEntry = remember { FocusRequester() }

    VodBrowseShell {
        val contentReady = !loading && series.isNotEmpty()
        Column(Modifier.fillMaxSize().browseContentEntry(gridEntry, contentReady)) {
            VodHeader(
                title = tv.enktel.app.i18n.LocalStrings.current.navLabel("series") ?: "Series",
                route = "series",
                count = arranged?.size,
                nav = nav,
                categories = categories,
                cat = cat,
                isLocked = gate.isLocked,
                onLocked = gate.prompt,
                onCat = { cat = it },
                searchOpen = searchOpen || query.isNotEmpty(),
                onToggleSearch = { if (searchOpen && query.isNotEmpty()) query = ""; searchOpen = !searchOpen },
            )
            SeriesGrid(
                series = series, loading = loading, categories = categories, cat = cat, nav = nav,
                cellSize = cellSize, sort = sort, genres = genres,
                genreFilter = genreFilter, onGenre = { genreFilter = it },
                decadeFilter = decadeFilter, onDecade = { decadeFilter = it },
                onSort = { scope.launch { graph.settings.setVodSort(it) } },
                query = query, onQuery = { query = it },
                searchOpen = searchOpen || query.isNotEmpty(),
                refreshing = vodRefreshing, onRefresh = onVodRefresh,
                gridEntry = gridEntry,
            )
        }
    }
    gate.Dialog()
}

/**
 * Sort, and the genre and year filters, for the film and series grids.
 *
 * One row: the sort modes on the left and a Filters button on the right that
 * opens the genre and year chips underneath. Before EnkTel 2 this was up to
 * five stacked rows (search, sort, genre label, genres, year label, years)
 * above the first poster. Search now sits behind the round button in the
 * header and only takes a row while it is open; a filter that is switched
 * on shows on the button, so the grid is never quietly narrowed with nothing
 * on screen saying so.
 */
@Composable
private fun FilterBar(
    sort: String,
    sortOptions: List<Pair<String, String>>,
    onSort: (String) -> Unit,
    genres: List<String>,
    genreFilter: String?,
    onGenre: (String?) -> Unit,
    decadeFilter: Int?,
    onDecade: (Int?) -> Unit,
    query: String,
    onQuery: (String) -> Unit,
    searchOpen: Boolean,
) {
    val tvLayout = tv.enktel.app.BuildConfig.FLAVOR == "tv"
    val gutter = if (tvLayout) tv.enktel.app.ui.ds.EnkGutterTv else tv.enktel.app.ui.ds.EnkGutterPhone
    var expanded by rememberSaveable { mutableStateOf(false) }
    val activeFilters = listOfNotNull(genreFilter, decadeFilter?.toString()).size

    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        if (searchOpen) {
            Row(
                verticalAlignment = Alignment.Bottom,
                modifier = Modifier.fillMaxWidth().padding(horizontal = gutter).padding(bottom = 10.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    tv.enktel.app.ui.components.TvTextField(
                        value = query,
                        onValueChange = onQuery,
                        label = "Title, actor or director",
                        leadingIcon = androidx.compose.material.icons.Icons.Rounded.Search,
                    )
                }
                if (query.isNotEmpty()) {
                    Spacer(Modifier.width(8.dp))
                    FocusButton("Clear", kind = tv.enktel.app.ui.components.ButtonKind.Ghost, onClick = { onQuery("") })
                }
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = gutter),
        ) {
            // Sort is a mode, not a filter: exactly one applies and it reorders
            // the same set, so it is a segmented control and not more chips.
            tv.enktel.app.ui.components.SegmentedControl(
                segments = sortOptions.map { (id, label) -> tv.enktel.app.ui.components.Segment(id, label) },
                selectedId = sort,
                onSelect = onSort,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(10.dp))
            FocusButton(
                if (activeFilters > 0) "Filters · $activeFilters" else "Filters",
                icon = androidx.compose.material.icons.Icons.Rounded.Tune,
                accent = activeFilters > 0 || expanded,
                onClick = { expanded = !expanded },
            )
        }
        if (expanded) {
            if (genres.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                androidx.compose.foundation.lazy.LazyRow(
                    modifier = Modifier.tvRailFocus(),
                    contentPadding = PaddingValues(horizontal = gutter),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        tv.enktel.app.ui.components.GlassChip(
                            "Every genre", selected = genreFilter == null,
                            onClick = { onGenre(null) },
                        )
                    }
                    items(genres) { g ->
                        tv.enktel.app.ui.components.GlassChip(
                            g, selected = genreFilter == g,
                            onClick = { onGenre(if (genreFilter == g) null else g) },
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            androidx.compose.foundation.lazy.LazyRow(
                modifier = Modifier.tvRailFocus(),
                contentPadding = PaddingValues(horizontal = gutter),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    tv.enktel.app.ui.components.GlassChip(
                        "Any year", selected = decadeFilter == null,
                        onClick = { onDecade(null) },
                    )
                }
                // Chips and their captions both come from VodFilters, which is
                // also what evaluates them.
                items(tv.enktel.app.data.repo.VodFilters.YEAR_CHIPS) { d ->
                    tv.enktel.app.ui.components.GlassChip(
                        tv.enktel.app.data.repo.VodFilters.label(d),
                        selected = decadeFilter == d,
                        onClick = { onDecade(if (decadeFilter == d) null else d) },
                    )
                }
            }
        }
    }
}

/**
 * The grid, before there is anything to put in it.
 *
 * Shown while the library is being read and arranged. It has the grid's own
 * columns, spacing and card shape, so when the posters arrive they replace
 * these in place rather than the page rearranging itself around them — and so
 * a slow database reads as "loading" instead of as the empty-category message
 * it used to flash.
 */
@Composable
private fun ShelfSkeleton(cellSize: androidx.compose.ui.unit.Dp) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(cellSize),
        contentPadding = PaddingValues(horizontal = if (tv.enktel.app.BuildConfig.FLAVOR == "tv") 40.dp else 18.dp, vertical = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
        userScrollEnabled = false,
        modifier = Modifier.fillMaxSize(),
    ) {
        items(18) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(12.dp))
                    .background(EnktelSurfaceHigh),
            )
        }
    }
}

/** Full-width Netflix-style spotlight card shown at the top of the Movies/Series grid. */
@Composable
private fun CategoryHero(
    title: String,
    poster: String,
    rating: Double,
    year: Int,
    genre: String,
    subtitle: String,
    onOpen: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .height(if (tv.enktel.app.BuildConfig.FLAVOR == "tv") 260.dp else 220.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(EnktelSurfaceHigh)
            .tapClick(onOpen),
    ) {
        if (poster.isNotBlank()) {
            AsyncImage(
                model = poster, contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(
            Modifier.fillMaxSize().background(
                Brush.horizontalGradient(
                    listOf(Color.Black.copy(alpha = 0.88f), Color.Transparent),
                ),
            ),
        )
        Column(
            Modifier.align(Alignment.CenterStart).padding(24.dp).fillMaxWidth(0.62f).widthIn(max = 500.dp),
        ) {
            Text(
                subtitle,
                color = Color.White.copy(alpha = 0.78f),
                style = tv.enktel.app.ui.theme.EnktelType.label,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                title, color = tv.enktel.app.ui.theme.EnktelTextOnArt,
                style = tv.enktel.app.ui.theme.EnktelType.headline,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Row(
                Modifier.padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (rating > 0) Text("★ ${"%.1f".format(rating)}", color = EnktelOk, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (year > 0) Text("$year", color = Color.White.copy(0.8f), fontSize = 13.sp)
                if (genre.isNotBlank()) Text("· ${genre.take(30)}", color = Color.White.copy(0.65f), fontSize = 13.sp, maxLines = 1)
            }
            Spacer(Modifier.height(14.dp))
            FocusButton(
                "More info",
                icon = androidx.compose.material.icons.Icons.Rounded.PlayArrow,
                kind = tv.enktel.app.ui.components.ButtonKind.Primary,
                onClick = onOpen,
            )
        }
    }
}
