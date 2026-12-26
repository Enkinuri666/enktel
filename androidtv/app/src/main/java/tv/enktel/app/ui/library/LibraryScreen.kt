package tv.enktel.app.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Dvr
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import tv.enktel.app.AppGraph
import tv.enktel.app.data.db.Profile
import tv.enktel.app.ui.components.ContentRail
import tv.enktel.app.ui.components.PosterCard
import tv.enktel.app.ui.components.RowFocus
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.components.tvRailFocus
import tv.enktel.app.ui.ds.EnkEmptyState
import tv.enktel.app.ui.ds.EnkTopBar
import tv.enktel.app.ui.ds.MainScreenActions
import tv.enktel.app.ui.theme.EnktelSurface
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.vodPlayerRoute

/**
 * Library: the viewer's own things, in one place.
 *
 * Before EnkTel 2 these were four separate destinations behind More
 * (Watchlist, My Lists, Downloads, Recordings), and Home repeated two of them
 * as rails at the bottom of a very long page. Library is a tab of its own:
 * four shortcuts with a count on each, then what the viewer was in the middle
 * of, what they saved, and their favourites.
 */
@Composable
fun LibraryScreen(graph: AppGraph, nav: NavHostController) {
    val profile by produceState<Profile?>(initialValue = null) { value = graph.playlists.activeProfile() }
    val p = profile ?: return
    val t = tv.enktel.app.i18n.LocalStrings.current

    val continueWatching by remember(p.id) { graph.content.continueWatching(p.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val watchlist by remember(p.id) { graph.watchlist.all(p.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val lists by remember(p.id) { graph.db.userListDao().lists(p.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val downloads by remember { graph.downloads.observe() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val recordings by remember { graph.db.recordingDao().all() }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val favChannels by remember(p.id) { graph.content.favoriteChannels(p.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val favMovies by remember(p.id) { graph.content.favoriteMovies(p.id) }
        .collectAsStateWithLifecycle(initialValue = emptyList())

    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val gutter = shape.padH
    val doneRecordings = remember(recordings) {
        recordings.filter { it.status == "DONE" && it.filePath.isNotBlank() }
            .sortedByDescending { it.startMs }
    }

    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = shape.padV, bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        item(key = "top") {
            EnkTopBar(
                title = t.navLibrary,
                modifier = Modifier.padding(horizontal = gutter),
                actions = { MainScreenActions(nav) },
            )
        }
        item(key = "shortcuts") {
            val tiles = listOf(
                Shortcut(t.navWatchlist, Icons.Rounded.BookmarkBorder, watchlist.size, "watchlist", Color(0xFFA796FF)),
                Shortcut(t.navLists, Icons.AutoMirrored.Rounded.PlaylistPlay, lists.size, "lists", Color(0xFF2ED3F5)),
                Shortcut(t.navDownloads, Icons.Rounded.Download, downloads.size, "downloads", Color(0xFF34D399)),
                Shortcut(t.navRecordings, Icons.AutoMirrored.Rounded.Dvr, recordings.size, "recordings", Color(0xFFFF8A65)),
            )
            val perRow = if (shape.narrow) 2 else 4
            Column(
                Modifier.padding(horizontal = gutter).tvRailFocus(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                tiles.chunked(perRow).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        row.forEach { s ->
                            ShortcutTile(
                                s,
                                modifier = Modifier.weight(1f),
                                onClick = { nav.navigate(s.route) { launchSingleTop = true } },
                            )
                        }
                    }
                }
            }
        }
        if (continueWatching.isNotEmpty()) {
            item(key = "continue") {
                ContentRail("Continue watching", continueWatching, key = { it.key }) { cw ->
                    val frac = tv.enktel.app.data.repo.ResumePolicy
                        .percent(cw.positionMs, cw.durationMs)
                        ?.let { it / 100f } ?: 0f
                    PosterCard(
                        title = cw.name,
                        imageUrl = cw.poster,
                        subtitle = if (cw.seriesName.isNotBlank()) cw.seriesName else "Resume",
                        wide = true,
                        progress = frac,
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
            item(key = "watchlist") {
                ContentRail(t.navWatchlist, watchlist.take(20), key = { it.key }) { w ->
                    PosterCard(
                        title = w.name, imageUrl = w.poster,
                        subtitle = if (w.kind == "series") "Series" else "Film",
                        onClick = {
                            if (w.kind == "vod") nav.navigate("movie/${w.profileId}:${w.refId}")
                            else nav.navigate("seriesDetails/${w.profileId}:${w.refId}")
                        },
                    )
                }
            }
        }
        if (favChannels.isNotEmpty()) {
            item(key = "favChannels") {
                ContentRail("Favourite channels", favChannels, key = { it.key }) { ch ->
                    PosterCard(
                        title = tv.enktel.app.data.repo.ChannelFilters.displayName(ch.name),
                        imageUrl = ch.logo,
                        subtitle = if (ch.num > 0) "Channel ${ch.num}" else "",
                        wide = true,
                        onClick = { nav.navigate("live?ch=${ch.key}") },
                    )
                }
            }
        }
        if (favMovies.isNotEmpty()) {
            item(key = "favMovies") {
                ContentRail("Favourite films", favMovies, key = { it.key }) { m ->
                    PosterCard(
                        title = m.name,
                        imageUrl = m.poster,
                        subtitle = if (m.year > 0) "${m.year}" else "",
                        onClick = { nav.navigate("movie/${m.key}") },
                    )
                }
            }
        }
        if (doneRecordings.isNotEmpty()) {
            item(key = "recordings") {
                ContentRail("Recent recordings", doneRecordings.take(12), key = { it.id }) { rec ->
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
        if (continueWatching.isEmpty() && watchlist.isEmpty() && favChannels.isEmpty() &&
            favMovies.isEmpty() && doneRecordings.isEmpty()
        ) {
            item(key = "empty") {
                EnkEmptyState(
                    title = "Nothing saved yet",
                    message = "Films you start, titles you add to your watchlist and channels you " +
                        "star all collect here.",
                    icon = Icons.Rounded.VideoLibrary,
                )
            }
        }
    }
}

private data class Shortcut(
    val label: String,
    val icon: ImageVector,
    val count: Int,
    val route: String,
    val tint: Color,
)

@Composable
private fun ShortcutTile(s: Shortcut, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        onClick = onClick,
        modifier = modifier.tapClick(onClick),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = RowFocus.colors(container = EnktelSurface),
        border = RowFocus.border(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 72.dp).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(40.dp).clip(CircleShape).background(s.tint.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(s.icon, contentDescription = null, tint = s.tint, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.size(12.dp))
            Column {
                Text(s.label, color = EnktelText, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                Spacer(Modifier.height(2.dp))
                Text(
                    if (s.count == 1) "1 item" else "${s.count} items",
                    color = EnktelTextFaint, fontSize = 12.sp,
                )
            }
        }
    }
}
