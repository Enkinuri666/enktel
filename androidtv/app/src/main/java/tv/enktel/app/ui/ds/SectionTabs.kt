package tv.enktel.app.ui.ds

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.navigation.NavHostController
import tv.enktel.app.ui.components.SECTION_TABS
import tv.enktel.app.ui.components.Segment
import tv.enktel.app.ui.components.SegmentedControl
import tv.enktel.app.ui.components.localLabel
import tv.enktel.app.ui.components.tvRailFocus

/**
 * The tabs along the top of a section: Channels, Guide, On now and Catch-up
 * under Live TV.
 *
 * These four were separate menu entries before EnkTel 2, three of them hidden
 * behind More, and nothing on any one of them said the others existed. Now
 * each of them carries the same strip, so moving between "what is on" views
 * is one press sideways rather than a trip through the menu.
 *
 * Choosing a tab replaces the current one rather than stacking on it, so Back
 * leaves the section instead of walking back through every tab visited.
 */
@Composable
fun SectionTabs(
    section: String,
    currentRoute: String,
    nav: NavHostController,
    modifier: Modifier = Modifier,
) {
    val tabs = SECTION_TABS[section] ?: return
    val segments = tabs.map { Segment(it.route, it.localLabel()) }
    val selected = tabs.firstOrNull { currentRoute.startsWith(it.route) }?.route ?: tabs.first().route
    Box(modifier.tvRailFocus()) {
        SegmentedControl(
            segments = segments,
            selectedId = selected,
            onSelect = { route ->
                if (route != selected) {
                    nav.navigate(route) {
                        popUpTo(currentRoute) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            },
        )
    }
}

/**
 * The two round buttons at the top right of every main screen: Search and
 * Settings. They replace the More sheet's first and last entries, and they
 * are where a phone user looks for them.
 */
@Composable
fun MainScreenActions(nav: NavHostController) {
    EnkIconButton(
        Icons.Rounded.Search,
        contentDescription = "Search",
        onClick = { nav.navigate("search") { launchSingleTop = true } },
    )
    EnkIconButton(
        Icons.Rounded.Settings,
        contentDescription = "Settings",
        onClick = { nav.navigate("settings") { launchSingleTop = true } },
    )
}

/**
 * The top of every Live TV tab: the section's name, a line about what is
 * showing, the Search and Settings buttons, and the Channels / Guide / On now
 * / Catch-up strip.
 *
 * One header for the four, so they read as one place with four views of it
 * rather than four screens that happen to be about television.
 */
@Composable
fun LiveSectionHeader(
    nav: NavHostController,
    route: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
    actions: (@Composable androidx.compose.foundation.layout.RowScope.() -> Unit)? = null,
) {
    val t = tv.enktel.app.i18n.LocalStrings.current
    androidx.compose.foundation.layout.Column(modifier) {
        EnkTopBar(
            title = t.navLive,
            subtitle = subtitle,
            actions = {
                if (actions != null) actions()
                MainScreenActions(nav)
            },
        )
        androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(12.dp))
        SectionTabs("live", route, nav)
    }
}

/**
 * The top of the Watchlist, My lists, Downloads and Recordings pages: the
 * Library's name and the strip that moves between the four.
 */
@Composable
fun LibrarySectionHeader(
    nav: NavHostController,
    route: String,
    modifier: Modifier = Modifier,
    subtitle: String = "",
) {
    val t = tv.enktel.app.i18n.LocalStrings.current
    androidx.compose.foundation.layout.Column(modifier) {
        EnkTopBar(
            title = t.navLibrary,
            subtitle = subtitle,
            actions = { MainScreenActions(nav) },
        )
        androidx.compose.foundation.layout.Spacer(androidx.compose.ui.Modifier.height(12.dp))
        SectionTabs("library", route, nav)
    }
}
