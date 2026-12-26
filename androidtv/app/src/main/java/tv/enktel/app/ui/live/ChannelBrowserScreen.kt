package tv.enktel.app.ui.live

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.data.db.Channel
import tv.enktel.app.data.db.EpgProgram
import tv.enktel.app.data.db.Profile
import tv.enktel.app.data.net.ChannelStatus
import tv.enktel.app.data.epg.NowPlaying
import tv.enktel.app.data.repo.ChannelFilters
import tv.enktel.app.ui.components.CenterMessage
import tv.enktel.app.ui.components.GlassChip
import tv.enktel.app.ui.components.SectionTitle
import tv.enktel.app.ui.components.TvTextField
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.components.tvGridFocus
import tv.enktel.app.ui.components.tvRailFocus
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelBrandGradient
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelSurface
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelTextDim

/**
 * The Live TV landing screen: a browsable grid of channels, grouped by
 * category.
 *
 * Selecting "Live TV" used to jump straight into the player on whatever was
 * last watched, which makes the whole channel list unreachable unless you
 * already know how to get out of a running stream. Browsing first is how
 * every set-top box works, and it is what the nav rail's "Live TV" label
 * implies.
 *
 * Filtering is shared with the guide via [ChannelFilters] so both screens
 * agree about what a category contains and what a search matches. Every chip
 * carries its own count, so a filter that would show nothing says so before
 * you select it rather than after.
 */
@Composable
fun ChannelBrowserScreen(graph: AppGraph, nav: NavHostController) {
    val profile by produceState<Profile?>(initialValue = null) { value = graph.playlists.activeProfile() }
    val p = profile ?: return
    val scope = rememberCoroutineScope()

    // null until the query has answered, so "still reading" and "no channels"
    // stop being the same state — the grid used to say "No channels yet — add
    // a playlist in Settings" on every visit, for as long as the table took
    // to load, to people who had ten thousand of them.
    val loadedChannels by remember(p.id) { graph.content.channels(p.id) }
        .collectAsStateWithLifecycle<List<tv.enktel.app.data.db.Channel>?>(initialValue = null)
    val allChannels = loadedChannels.orEmpty()
    val hidden by graph.settings.hiddenChannels.collectAsStateWithLifecycle(initialValue = emptySet())
    val favouriteChannels by remember(p.id) { graph.content.favoriteChannels(p.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val favouriteKeys = remember(favouriteChannels) { favouriteChannels.map { it.key }.toSet() }

    // All saveable rather than remembered: playing a channel disposes this
    // screen, and coming back to "All channels", no search and no filters
    // meant finding your way back to the same shelf every time. The same
    // complaint as the film grid — see BrowsePosition.
    var categoryId by rememberSaveable { mutableStateOf(ChannelFilters.ALL) }
    var query by rememberSaveable { mutableStateOf("") }
    var favouritesOnly by rememberSaveable { mutableStateOf(false) }
    var radioOnly by rememberSaveable { mutableStateOf<Boolean?>(false) }
    var showHidden by rememberSaveable { mutableStateOf(false) }

    // Internet radio, fetched the first time the Radio view is opened.
    //
    // Most lines carry a token handful of radio streams, so this view used to
    // be all but empty. The directory supplies real stations already tagged
    // with a genre and a country, which is what the category chips group by.
    // Kept out of the channels table on purpose: a playlist refresh clears
    // that for the profile, and these have nothing to do with the playlist.
    var directoryRadio by remember { mutableStateOf<List<tv.enktel.app.data.db.Channel>>(emptyList()) }
    var radioLoading by remember { mutableStateOf(false) }
    var radioError by remember { mutableStateOf("") }
    LaunchedEffect(radioOnly, p.id) {
        if (radioOnly != true || directoryRadio.isNotEmpty() || radioLoading) return@LaunchedEffect
        radioLoading = true
        radioError = ""
        tv.enktel.app.data.net.RadioDirectory.fetch(graph.http).fold(
            onSuccess = { stations ->
                directoryRadio = with(tv.enktel.app.data.net.RadioDirectory) {
                    stations.mapIndexed { i, s -> s.toChannel(p.id, i) }
                }
            },
            onFailure = { radioError = it.message ?: "Could not reach the radio directory" },
        )
        radioLoading = false
    }

    // The line's own radio streams come first — they are what the subscription
    // paid for — with the directory appended behind them.
    val sourceChannels = remember(allChannels, directoryRadio, radioOnly) {
        if (radioOnly == true) allChannels + directoryRadio else allChannels
    }

    // Everything below was worked out inside remember { }, on the UI thread,
    // from the whole channel list: on a 20,000-channel line a single letter
    // typed into the search cost about half a second on a Fire TV Stick, and
    // the box could not show the letter until it was done. The words each
    // channel is found by are now built once, off the UI thread, and a
    // keystroke filters against them there too. See ChannelFilters.index.
    val categories by tv.enktel.app.ui.components.rememberComputed(
        emptyList<Pair<String, String>>(), sourceChannels,
    ) { ChannelFilters.categoriesOf(sourceChannels) }
    val counts by tv.enktel.app.ui.components.rememberComputed(
        emptyMap<String, Int>(), sourceChannels, hidden,
    ) { ChannelFilters.categoryCounts(sourceChannels, hidden) }
    val indexed by tv.enktel.app.ui.components.rememberComputed<List<ChannelFilters.Indexed>?>(
        null, sourceChannels,
    ) { ChannelFilters.index(sourceChannels) }
    val filtered by tv.enktel.app.ui.components.rememberComputed<List<tv.enktel.app.data.db.Channel>?>(
        null, indexed, categoryId, query, favouriteKeys, hidden, favouritesOnly, radioOnly, showHidden,
    ) {
        indexed?.let { rows ->
            ChannelFilters.apply(
                indexed = rows,
                categoryId = categoryId,
                query = query,
                favourites = favouriteKeys,
                // "Manage hidden" is the one view where hidden channels have to
                // be visible — otherwise there is no way to ever unhide one.
                hidden = if (showHidden) emptySet() else hidden,
                favouritesOnly = favouritesOnly,
                radioOnly = radioOnly,
            ).let { list -> if (showHidden) list.filter { it.key in hidden } else list }
        }
    }
    val channels = filtered.orEmpty()
    // Still reading the table, or still arranging what came out of it.
    val loading = loadedChannels == null || filtered == null

    // The showcase only stands in for the plain grid when the viewer has not
    // asked for something narrower. The moment they pick a category, search,
    // or switch to favourites/hidden/radio they have said what they want, and
    // reels of everything else would be in the way of it.
    val recentKeys by graph.settings.recentChannels.collectAsStateWithLifecycle(initialValue = emptyList())
    val showcase = categoryId == ChannelFilters.ALL && query.isBlank() &&
        !favouritesOnly && !showHidden && radioOnly != true
    // Off the UI thread, like everything else derived from the channel list:
    // this walks every channel twice to theme and place it, and on a large
    // line that is not work to do between a key going down and coming up.
    val reels by tv.enktel.app.ui.components.rememberComputed(
        emptyList<tv.enktel.app.data.repo.ChannelReels.Reel>(),
        channels, favouriteKeys, recentKeys, showcase,
    ) {
        if (!showcase) emptyList()
        else tv.enktel.app.data.repo.ChannelReels.build(channels, favouriteKeys, recentKeys)
    }

    // Now-playing titles for the visible page, one query rather than one per card.
    var nowTitles by remember { mutableStateOf<Map<String, EpgProgram>>(emptyMap()) }
    LaunchedEffect(channels, p.id) {
        val ids = channels.take(60).map { it.epgId }.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) { nowTitles = emptyMap(); return@LaunchedEffect }
        val now = System.currentTimeMillis()
        nowTitles = graph.epg.window(p.id, ids, now - 4 * 3_600_000L, now + 3_600_000L)
            .mapNotNull { (id, list) ->
                list.firstOrNull { now in it.startMs..it.endMs }?.let { id to it }
            }.toMap()
    }

    // One clock for the whole grid. A progress bar that only moves when
    // something else recomposes is a still image of a progress bar; sixty
    // cards each running their own timer is sixty recompositions a minute.
    var nowMs by remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(30_000)
            nowMs = System.currentTimeMillis()
        }
    }

    val userLists by remember(p.id) { graph.db.userListDao().lists(p.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val statuses by ChannelStatus.states.collectAsStateWithLifecycle()
    LaunchedEffect(channels, p.id) {
        ChannelStatus.watch(graph, p, channels.take(ChannelStatus.MAX_WATCHED))
    }

    val isMobile = tv.enktel.app.BuildConfig.FLAVOR == "mobile"
    // Padding from the viewport rather than the flavour — a landscape phone
    // has a TV's width and a third of its height, and was getting a TV's
    // margins on both axes. See ScreenShape.
    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val hPad = shape.padH

    // Pull-to-refresh (phone only; a D-pad can't over-scroll). Re-pulls the
    // lineup and guide and re-checks reachability, the "my channels look stale"
    // gesture every phone user reaches for.
    var refreshing by remember(p.id) { mutableStateOf(false) }
    val onRefresh = {
        if (!refreshing) {
            refreshing = true
            scope.launch {
                try {
                    graph.content.refreshAll(p)
                    runCatching { graph.epg.refreshAndAutoFix(graph.playlists.byId(p.id) ?: p) }
                    runCatching { ChannelStatus.watch(graph, p, channels.take(ChannelStatus.MAX_WATCHED)) }
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    throw ce
                } catch (_: Exception) { /* best-effort; the grid is a Flow and redraws */ }
                refreshing = false
            }
        }
        Unit
    }

    // EnkTel 2 opens on the viewer's favourites when they have any. Opening on
    // "All" put the first forty channels of the provider's order on screen,
    // which on most lines is a column of identical flag logos for a country
    // the viewer does not watch. Applied once per visit; choosing All again
    // sticks.
    var defaultApplied by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(favouriteKeys) {
        if (!defaultApplied && favouriteKeys.isNotEmpty()) {
            favouritesOnly = true
            defaultApplied = true
        }
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    val t = tv.enktel.app.i18n.LocalStrings.current

    Column(Modifier.fillMaxSize().padding(top = shape.padV)) {
        tv.enktel.app.ui.ds.EnkTopBar(
            title = t.navLive,
            subtitle = "%,d channels".format(counts[ChannelFilters.ALL] ?: 0),
            modifier = Modifier.padding(horizontal = hPad),
            actions = {
                tv.enktel.app.ui.ds.EnkIconButton(
                    androidx.compose.material.icons.Icons.Rounded.Search,
                    contentDescription = "Search channels",
                    onClick = { searchOpen = !searchOpen },
                )
                tv.enktel.app.ui.ds.EnkIconButton(
                    androidx.compose.material.icons.Icons.Rounded.Settings,
                    contentDescription = "Settings",
                    onClick = { nav.navigate("settings") { launchSingleTop = true } },
                )
            },
        )
        Spacer(Modifier.height(12.dp))
        tv.enktel.app.ui.ds.SectionTabs(
            section = "live", currentRoute = "channels", nav = nav,
            modifier = Modifier.padding(horizontal = hPad),
        )
        Spacer(Modifier.height(12.dp))

        if (searchOpen || query.isNotBlank()) {
            Box(Modifier.padding(horizontal = hPad)) {
                TvTextField(query, { query = it }, "Channel name, number or category")
            }
            Spacer(Modifier.height(10.dp))
        }

        // One row of filters. It was two (modes, then categories) above a
        // search box, three bands of controls before the first channel.
        LazyRow(
            modifier = Modifier.tvRailFocus(),
            contentPadding = PaddingValues(horizontal = hPad),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                GlassChip(
                    "★ Favourites · ${favouriteKeys.size}",
                    selected = favouritesOnly,
                    onClick = {
                        favouritesOnly = !favouritesOnly; showHidden = false; defaultApplied = true
                        if (favouritesOnly) categoryId = ChannelFilters.ALL
                    },
                )
            }
            item {
                GlassChip(
                    "All · ${counts[ChannelFilters.ALL] ?: 0}",
                    selected = categoryId == ChannelFilters.ALL && !favouritesOnly && !showHidden,
                    onClick = {
                        categoryId = ChannelFilters.ALL; favouritesOnly = false; showHidden = false
                        defaultApplied = true
                    },
                )
            }
            items(categories, key = { it.first }) { (id, name) ->
                GlassChip(
                    "${ChannelFilters.categoryLabel(name)} · ${counts[id] ?: 0}",
                    selected = categoryId == id && !favouritesOnly,
                    onClick = {
                        favouritesOnly = false; defaultApplied = true
                        categoryId = if (categoryId == id) ChannelFilters.ALL else id
                    },
                )
            }
            item {
                GlassChip(
                    "📻 Radio",
                    selected = radioOnly == true,
                    onClick = { radioOnly = if (radioOnly == true) false else true },
                )
            }
            if (hidden.isNotEmpty()) {
                item {
                    GlassChip(
                        "🚫 Hidden · ${hidden.size}",
                        selected = showHidden,
                        onClick = { showHidden = !showHidden; favouritesOnly = false },
                    )
                }
            }
        }
        Spacer(Modifier.height(12.dp))

        if (loading) {
            // Nothing, rather than a message that is about to be untrue.
            return
        }
        if (allChannels.isEmpty()) {
            CenterMessage("No channels yet — add a playlist in Settings.", icon = androidx.compose.material.icons.Icons.Rounded.LiveTv)
            return
        }
        if (channels.isEmpty()) {
            CenterMessage(
                when {
                    // Radio has a network step the other views do not, so it
                    // gets to say which of the three states it is in rather
                    // than showing "nothing here" while a fetch is running.
                    radioOnly == true && radioLoading -> "Loading radio stations…"
                    radioOnly == true && radioError.isNotBlank() ->
                        "Your line's radio channels are shown here. The station directory " +
                            "could not be reached — $radioError"
                    showHidden -> "Nothing hidden."
                    query.isNotBlank() -> "No channel matches \"$query\" in this filter."
                    favouritesOnly -> "No favourites yet — press and hold a channel to star it."
                    else -> "Nothing in this category."
                },
            )
            return
        }

        // Back from a channel lands on the row it was started from rather than
        // at the top of the list, and on a remote focus re-enters there too.
        // See BrowsePosition.
        val pos = tv.enktel.app.ui.components.rememberBrowsePosition(
            signature = listOf(categoryId, query, favouritesOnly, radioOnly, showHidden)
                .joinToString("\u0001"),
            itemCount = channels.size,
        )
        tv.enktel.app.ui.components.PullRefreshBox(
            refreshing = refreshing,
            onRefresh = onRefresh,
            modifier = Modifier.fillMaxSize(),
            enabled = isMobile,
        ) {
        // EnkTel 2 lists channels as rows (logo, name, what is on and how far
        // through) rather than as tiles of logos. One column on a phone held
        // upright, two or three on a television.
        val cardWidth = if (shape.narrow) 300.dp else 340.dp
        // Declared once and used by both the reels and the grid: the card
        // needs a dozen pieces of this screen's state, and writing that call
        // out twice is how the two drift apart.
        val cardFor: @androidx.compose.runtime.Composable (tv.enktel.app.data.db.Channel, Modifier) -> Unit =
            { ch, cardModifier ->
                ChannelCard(
                    modifier = cardModifier,
                    channel = ch,
                    favourite = ch.key in favouriteKeys,
                    isHidden = ch.key in hidden,
                    status = statuses[ch.key] ?: ChannelStatus.State.UNKNOWN,
                    now = nowTitles[ch.epgId],
                    nowMs = nowMs,
                    onPlay = {
                        scope.launch { graph.settings.setLastChannel(ch.key) }
                        nav.navigate("live?ch=${ch.key}")
                    },
                    onToggleFavourite = {
                        scope.launch { graph.content.toggleFavorite(p.id, "live", ch.streamId) }
                    },
                    onToggleHidden = { scope.launch { graph.settings.toggleHiddenChannel(ch.key) } },
                    lists = userLists,
                    onAddToList = { listId ->
                        scope.launch {
                            graph.db.userListDao().addItem(
                                tv.enktel.app.data.db.UserListItem(
                                    key = "$listId:${ch.key}", listId = listId, kind = "live",
                                    itemKey = ch.key, name = ch.name, poster = ch.logo,
                                ),
                            )
                        }
                    },
                )
            }
        LazyVerticalGrid(
            columns = GridCells.Adaptive(cardWidth),
            state = pos.state,
            modifier = Modifier.fillMaxSize().tvGridFocus(pos.focusEntry),
            contentPadding = PaddingValues(horizontal = hPad, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // A reel is one full-width row holding its own horizontal list.
            // The grid stays the root — a vertical list inside a vertical list
            // cannot be measured — and a LazyRow inside it scrolls the other
            // way, which is fine.
            reels.forEach { reel ->
                item(
                    key = "reel:${reel.title}",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    Column(Modifier.fillMaxWidth()) {
                        ReelHeader(reel.title, reel.channels.size)
                        LazyRow(
                            modifier = Modifier.tvRailFocus(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(reel.channels, key = { it.key }) { ch ->
                                Box(Modifier.width(cardWidth)) { cardFor(ch, Modifier) }
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                    }
                }
            }
            if (reels.isNotEmpty()) {
                item(key = "reel:all", span = { GridItemSpan(maxLineSpan) }) {
                    ReelHeader("All channels", channels.size)
                }
            }
            itemsIndexed(channels, key = { _, ch -> ch.key }) { index, ch ->
                cardFor(ch, pos.anchor(index))
            }
        }
        }
    }
}

/** A reel's heading: what the row is, and how many are in it. */
@Composable
private fun ReelHeader(title: String, count: Int) {
    Row(
        Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 8.dp),
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
    ) {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Spacer(Modifier.width(8.dp))
        Text("$count", color = EnktelTextDim, fontSize = 12.sp)
    }
}

/**
 * One channel tile: logo, number, what is on now, and a reachability dot.
 *
 * The logo gets a plate of its own rather than being drawn on the card
 * background — channel logos are a mix of transparent PNGs and white-on-white
 * JPEGs, and without the plate half a provider's line renders as blank tiles.
 */
@Composable
private fun ChannelCard(
    /** Where a remote re-enters the grid — see BrowsePosition. */
    modifier: Modifier = Modifier,
    channel: Channel,
    favourite: Boolean,
    isHidden: Boolean,
    status: ChannelStatus.State,
    /** What is on this channel right now, or null when the guide has nothing. */
    now: EpgProgram?,
    /** Shared clock — see the ticker in the grid above. */
    nowMs: Long,
    onPlay: () -> Unit,
    onToggleFavourite: () -> Unit,
    onToggleHidden: () -> Unit,
    lists: List<tv.enktel.app.data.db.UserList>,
    onAddToList: (Long) -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val shareToaster = tv.enktel.app.ui.components.LocalToaster.current
    val shape = RoundedCornerShape(16.dp)
    Surface(
        onClick = { if (menuOpen) menuOpen = false else onPlay() },
        onLongClick = { menuOpen = !menuOpen },
        // tv-material's own onClick/onLongClick only fire on D-pad SELECT, so
        // touch needs its own gesture detector — the same split the rest of
        // the app handles with `tapClick`, extended here to long-press.
        modifier = modifier
            .fillMaxWidth()
            .pointerInput(channel.key) {
                detectTapGestures(
                    onTap = { if (menuOpen) menuOpen = false else onPlay() },
                    onLongPress = { menuOpen = !menuOpen },
                )
            },
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = EnktelSurface,
            focusedContainerColor = EnktelSurfaceHigh,
            contentColor = tv.enktel.app.ui.theme.EnktelText,
            focusedContentColor = tv.enktel.app.ui.theme.EnktelText,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.02f),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = Border(
                border = androidx.compose.foundation.BorderStroke(
                    tv.enktel.app.ui.theme.EnktelFocusRingWidth,
                    EnktelBlue,
                ),
                shape = shape,
            ),
        ),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The logo on a plate of its own: channel logos are a mix of
                // transparent PNGs and white-boxed JPEGs, and without the plate
                // half a provider's line renders as blank tiles.
                Box(
                    Modifier
                        .width(84.dp)
                        .height(54.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF0D0D12)),
                    contentAlignment = Alignment.Center,
                ) {
                    if (channel.logo.isNotBlank()) {
                        AsyncImage(
                            model = channel.logo,
                            contentDescription = channel.name,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize().padding(7.dp),
                        )
                    } else {
                        tv.enktel.app.ui.components.Monogram(channel.name)
                    }
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (channel.num > 0) {
                            Text(
                                "${channel.num}",
                                color = tv.enktel.app.ui.theme.EnktelTextFaint,
                                fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            )
                            Spacer(Modifier.width(7.dp))
                        }
                        Text(
                            // The provider's country prefix off the front — see
                            // ChannelFilters.displayName.
                            ChannelFilters.displayName(channel.name),
                            fontSize = 15.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        now?.title?.ifBlank { null }
                            ?: ChannelFilters.categoryLabel(channel.categoryName).ifBlank { " " },
                        color = if (now != null) EnktelTextDim else tv.enktel.app.ui.theme.EnktelTextFaint,
                        fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    // How far through, and how long is left. The title alone
                    // says what is on; this says whether you have missed it.
                    if (now != null) {
                        Spacer(Modifier.height(6.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            tv.enktel.app.ui.ds.EnkProgress(
                                NowPlaying.progress(now.startMs, now.endMs, nowMs),
                                modifier = Modifier.weight(1f),
                            )
                            NowPlaying.remaining(now.endMs, nowMs)?.let { left ->
                                Spacer(Modifier.width(8.dp))
                                Text(left, color = tv.enktel.app.ui.theme.EnktelTextFaint, fontSize = 11.sp, maxLines = 1)
                            }
                        }
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        Modifier.size(8.dp).clip(CircleShape).background(
                            when (status) {
                                ChannelStatus.State.UP -> EnktelOk
                                ChannelStatus.State.DOWN -> EnktelLive
                                ChannelStatus.State.UNKNOWN -> EnktelTextDim.copy(alpha = 0.35f)
                            },
                        ),
                    )
                    if (favourite) {
                        androidx.tv.material3.Icon(
                            Icons.Rounded.Star, contentDescription = "Favourite",
                            tint = EnktelBlue, modifier = Modifier.size(16.dp),
                        )
                    }
                    if (isHidden) tv.enktel.app.ui.components.GlyphIcon("🚫", tint = EnktelTextDim, size = 14.dp)
                }
            }

            // Per-card overflow: long-press (or hold SELECT) reveals the two
            // actions that would otherwise need a separate management screen.
            if (menuOpen) {
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OverflowAction(
                        if (favourite) "★ Unstar" else "☆ Star",
                        Modifier.weight(1f),
                    ) { onToggleFavourite(); menuOpen = false }
                    OverflowAction(
                        if (isHidden) "Unhide" else "Hide",
                        Modifier.weight(1f),
                    ) { onToggleHidden(); menuOpen = false }
                }
                Spacer(Modifier.height(3.dp))
                // Send this channel to somebody. The link opens the same
                // channel in their EnkTel, or tells them plainly that their
                // line does not carry it — see ContentRepository.resolveShared.
                OverflowAction("↗ Share channel", Modifier.fillMaxWidth()) {
                    menuOpen = false
                    val shared = tv.enktel.app.ui.components.shareTarget(
                        context,
                        tv.enktel.app.DeepLink.Target.Channel(channel.streamId, channel.name),
                    )
                    if (!shared) shareToaster.info("Link copied to the clipboard")
                }
                // Themed lists, when the user has any. No "create list" here on
                // purpose — a naming field inside a grid tile is a bad place to
                // type, and My Lists already owns that.
                if (lists.isNotEmpty()) {
                    Spacer(Modifier.height(4.dp))
                    lists.take(4).forEach { l ->
                        OverflowAction("+ ${l.name}", Modifier.fillMaxWidth()) {
                            onAddToList(l.id); menuOpen = false
                        }
                        Spacer(Modifier.height(3.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun OverflowAction(label: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(28.dp).tapClick(onClick),
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.White.copy(alpha = 0.08f),
            focusedContainerColor = EnktelBlue,
            contentColor = EnktelTextDim,
            focusedContentColor = tv.enktel.app.ui.theme.EnktelOnPrimary,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            tv.enktel.app.ui.components.GlyphText(
                label,
                style = tv.enktel.app.ui.theme.EnktelType.overline.copy(letterSpacing = 0.2.sp),
                maxLines = 1,
            )
        }
    }
}
