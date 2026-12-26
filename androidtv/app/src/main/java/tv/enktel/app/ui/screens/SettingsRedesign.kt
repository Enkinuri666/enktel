package tv.enktel.app.ui.screens

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Category
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.SportsSoccer
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.BuildConfig
import tv.enktel.app.ui.components.ButtonKind
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.GlassChip
import tv.enktel.app.ui.components.LocalToaster
import tv.enktel.app.ui.components.PickerMissing
import tv.enktel.app.ui.components.RowFocus
import tv.enktel.app.ui.components.TvTextField
import tv.enktel.app.ui.components.launchOr
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.components.tvRailFocus
import tv.enktel.app.ui.ds.Choice
import tv.enktel.app.ui.ds.EnkIconButton
import tv.enktel.app.ui.ds.EnkTopBar
import tv.enktel.app.ui.ds.SettingsChoiceRow
import tv.enktel.app.ui.ds.SettingsDivider
import tv.enktel.app.ui.ds.SettingsGroup
import tv.enktel.app.ui.ds.SettingsInfoRow
import tv.enktel.app.ui.ds.SettingsNote
import tv.enktel.app.ui.ds.SettingsPanel
import tv.enktel.app.ui.ds.SettingsRow
import tv.enktel.app.ui.ds.SettingsSwitchRow
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelSurface
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.ui.theme.EnktelType

/**
 * Settings, EnkTel 2.
 *
 * ## What was wrong with the old page
 *
 * Every tab carried the same header: a search box, the account card, the menu
 * switch, the language picker and three diagnostics buttons. On a phone that
 * was a full screen before the first setting, on all eight tabs. Under it,
 * settings were rows of pill buttons that read "Freeze watchdog: ON", each
 * with a paragraph, and the tabs mixed everyday choices with power-user ones:
 * "Playlists" held the memory allocator's chunk size, "Recording" held the
 * audio decoder mode.
 *
 * ## What it is now
 *
 * A list of ten pages, each about one thing. On a phone the list is the first
 * screen and a page opens over it; on a television and a tablet the list sits
 * on the left and the page beside it. The account card appears only on the
 * Account page. On/off settings are switches, multiple choice settings show
 * their value and open in place, and the long explanations are one line,
 * except on Advanced, which is the page for the people who want them.
 */
@Composable
fun SettingsScreen(
    graph: AppGraph,
    nav: NavHostController,
    /** Opens straight onto a page. For deep links and the screenshot harness. */
    initialPage: String? = null,
) {
    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val twoPane = !shape.narrow && !shape.short
    var page by rememberSaveable { mutableStateOf(initialPage) }
    var query by rememberSaveable { mutableStateOf("") }
    val t = tv.enktel.app.i18n.LocalStrings.current

    // One page open at a time on a phone; Back closes it before leaving.
    BackHandler(enabled = !twoPane && page != null) { page = null }

    val shown = remember(query) {
        val q = query.trim().lowercase()
        if (q.length < 2) {
            SETTINGS_CATEGORIES
        } else {
            SETTINGS_CATEGORIES.filter { c ->
                c.name.lowercase().contains(q) || c.blurb.lowercase().contains(q) ||
                    c.keywords.lowercase().split(' ').any { it.startsWith(q) }
            }
        }
    }

    if (twoPane) {
        val current = page ?: SETTINGS_CATEGORIES.first().name
        Row(Modifier.fillMaxSize().padding(start = shape.padH, end = shape.padH, top = shape.padV)) {
            Column(
                Modifier
                    .width(290.dp)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .tvRailFocus(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                EnkTopBar(title = t.settingsTitle)
                Spacer(Modifier.height(10.dp))
                TvTextField(query, { query = it }, "Find a setting")
                Spacer(Modifier.height(10.dp))
                shown.forEach { c ->
                    SettingsNavEntry(c, selected = c.name == current, onClick = { page = c.name })
                }
            }
            Spacer(Modifier.width(28.dp))
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                PageTitle(current)
                SettingsPageContent(current, graph, nav)
            }
        }
        return
    }

    val open = page
    if (open == null) {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = shape.padH, vertical = shape.padV),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            EnkTopBar(title = t.settingsTitle)
            TvTextField(query, { query = it }, "Find a setting")
            AccountSummaryRow(graph, onClick = { page = "Account" })
            SettingsGroup {
                shown.forEachIndexed { i, c ->
                    if (i > 0) SettingsDivider(inset = 64.dp)
                    SettingsRow(
                        title = c.name,
                        subtitle = c.blurb,
                        icon = c.icon,
                        onClick = { page = c.name },
                    )
                }
            }
            Text(
                "EnkTel ${BuildConfig.VERSION_NAME}",
                style = EnktelType.caption,
                color = EnktelTextFaint,
                modifier = Modifier.padding(start = 6.dp, bottom = 24.dp),
            )
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = shape.padH, vertical = shape.padV),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                EnkIconButton(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "Back to settings",
                    onClick = { page = null },
                )
                Spacer(Modifier.width(12.dp))
                PageTitle(open)
            }
            SettingsPageContent(open, graph, nav)
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun PageTitle(name: String) {
    Text(
        name,
        style = EnktelType.headline.copy(fontSize = 24.sp, lineHeight = 30.sp),
        color = EnktelText,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )
}

/** A page in the left-hand list on a television or tablet. */
@Composable
private fun SettingsNavEntry(c: SettingsCategory, selected: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().tapClick(onClick),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = RowFocus.colors(
            container = if (selected) EnktelSurfaceHigh else Color.Transparent,
            content = if (selected) EnktelText else EnktelTextDim,
        ),
        border = RowFocus.border(shape),
        scale = RowFocus.scale(),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                c.icon, contentDescription = null,
                tint = if (selected) EnktelBlue else EnktelTextDim,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    c.name, fontSize = 15.sp,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    c.blurb, fontSize = 12.sp, color = EnktelTextFaint,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * The one line about the account on the settings list: which line, whether
 * it is active, and how long is left. Tapping it opens the Account page.
 */
@Composable
private fun AccountSummaryRow(graph: AppGraph, onClick: () -> Unit) {
    val profiles by graph.playlists.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeId by graph.settings.activeProfileId.collectAsStateWithLifecycle(initialValue = 0L)
    val p = profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull() ?: return
    val daysLeft = if (p.expiresAt > 0) ((p.expiresAt - System.currentTimeMillis()) / 86_400_000L).toInt() else -1
    val shape = RoundedCornerShape(16.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().tapClick(onClick),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = RowFocus.colors(container = EnktelSurface),
        border = RowFocus.border(shape),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.01f),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(46.dp).clip(CircleShape).background(EnktelBlue.copy(alpha = 0.18f)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    p.name.take(1).uppercase(),
                    color = EnktelBlue, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold,
                )
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    p.name, color = EnktelText, fontSize = 16.sp, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    buildString {
                        append(p.username.ifBlank { if (p.kind == "m3u") "M3U playlist" else "Xtream Codes" })
                        if (daysLeft >= 0) append(" · $daysLeft days left")
                    },
                    color = EnktelTextDim, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
            val expired = p.expiresAt in 1..System.currentTimeMillis()
            tv.enktel.app.ui.ds.EnkPill(
                if (expired) "Expired" else "Active",
                container = (if (expired) EnktelLive else EnktelOk).copy(alpha = 0.18f),
                content = if (expired) EnktelLive else EnktelOk,
            )
        }
    }
}

/** The page body for a category name. */
@Composable
internal fun SettingsPageContent(name: String, graph: AppGraph, nav: NavHostController) {
    val scope = rememberCoroutineScope()
    when (name) {
        "Account" -> AccountPage(graph, nav, scope)
        "Playback" -> PlaybackPage(graph, scope)
        "Live TV & guide" -> LiveGuidePage(graph, nav, scope)
        "Downloads & recording" -> DownloadsPage(graph, scope)
        "Sports & voice" -> SportsVoicePage(graph, nav, scope)
        "Parental" -> ParentalPage(graph, scope)
        "Appearance" -> AppearancePage(graph, scope)
        "Network" -> NetworkPage(graph, scope)
        "Advanced" -> AdvancedPage(graph, scope)
        "Help & about" -> HelpPage(graph, nav)
        else -> Unit
    }
}

// ---------------------------------------------------------------------------
// Account
// ---------------------------------------------------------------------------

@Composable
private fun AccountPage(graph: AppGraph, nav: NavHostController, scope: CoroutineScope) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val toaster = LocalToaster.current
    val profiles by graph.playlists.profiles.collectAsStateWithLifecycle(initialValue = emptyList())
    val activeId by graph.settings.activeProfileId.collectAsStateWithLifecycle(initialValue = 0L)
    val importedPlaylists by graph.playlists.importedPlaylists.collectAsStateWithLifecycle(initialValue = emptyList())
    val active = profiles.firstOrNull { it.id == activeId } ?: profiles.firstOrNull()

    // The account card lives here and nowhere else.
    AccountBanner(graph, active)
    AccountsPanel(graph, active, nav)

    SettingsGroup("Playlists", footer = "Switching playlist keeps each one's favourites and watch history apart.") {
        profiles.forEachIndexed { i, p ->
            if (i > 0) SettingsDivider()
            val isActive = p.id == (active?.id ?: -1L)
            SettingsRow(
                title = p.name,
                subtitle = buildString {
                    append(if (p.kind == "xtream") "Xtream Codes" else "M3U")
                    if (p.expiresAt > 0) {
                        append(" · expires ")
                        append(tv.enktel.app.data.TimeFormat.format("d MMM yyyy", p.expiresAt))
                    }
                    if (p.maxConnections > 0) append(" · ${p.maxConnections} connection(s)")
                },
                value = if (isActive) "In use" else "Use",
                icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                onClick = { if (!isActive) scope.launch { graph.playlists.switchTo(p.id) } },
            )
        }
        if (profiles.isNotEmpty()) SettingsDivider()
        SettingsRow(
            title = "Add a playlist",
            subtitle = "Another Xtream line or an M3U address",
            icon = Icons.Rounded.Add,
            onClick = { nav.navigate("onboarding") },
        )
    }

    active?.let { p ->
        SettingsGroup("This playlist") {
            SettingsRow(
                title = "Sync now",
                subtitle = "Download the channel list, films and series again",
                icon = Icons.Rounded.Refresh,
                onClick = {
                    scope.launch {
                        toaster.info("Syncing ${p.name}…")
                        runCatching { graph.feed.invalidate() }
                        runCatching { graph.content.refreshAll(p) }.fold(
                            { toaster.success("Synced: $it") },
                            { toaster.error("Sync failed: ${it.message ?: "unknown"}") },
                        )
                        graph.playlists.markSynced(p)
                    }
                },
            )
            SettingsDivider()
            SettingsRow(
                title = "Refresh the TV guide",
                subtitle = "Download programme times again",
                icon = Icons.Rounded.Refresh,
                onClick = {
                    scope.launch {
                        toaster.info("Downloading the guide…")
                        runCatching { graph.epg.refresh(p) }.fold(
                            { toaster.success("Guide updated: $it programmes") },
                            { toaster.error("Guide failed: ${it.message ?: "unknown"}") },
                        )
                    }
                },
            )
            SettingsDivider()
            val autoHours by graph.settings.autoRefreshHours
                .collectAsStateWithLifecycle(initialValue = tv.enktel.app.data.repo.AutoRefresh.EVERY_OPEN)
            SettingsChoiceRow(
                title = "Refresh automatically",
                subtitle = "Playlist and guide, measured from the last sync",
                choices = tv.enktel.app.data.repo.AutoRefresh.CHOICES.map {
                    Choice(it, tv.enktel.app.data.repo.AutoRefresh.label(it))
                },
                selected = autoHours,
                onSelect = { scope.launch { graph.settings.setAutoRefreshHours(it) } },
            )
        }

        SettingsGroup("Playlist details") {
            SettingsPanel {
                ProviderUserAgent(graph, p, scope)
                FilmLibrary(graph, p, scope)
            }
        }
    }

    // Files: import, export, and what was imported.
    val playlistPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) scope.launch {
            toaster.info("Importing…")
            graph.playlists.importM3u(ctx, uri).fold({ result ->
                val p = result.profile
                runCatching { graph.content.refreshAll(p) }.fold(
                    { summary ->
                        runCatching { graph.playlists.markSynced(p) }
                        toaster.success("Imported ${result.attached?.name ?: p.name}: $summary")
                    },
                    { e -> toaster.error("Imported, but sync failed: ${e.message ?: "unknown"}") },
                )
            }, { e -> toaster.error("Import failed: ${e.message ?: "unknown"}") })
        }
    }
    val exportPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.CreateDocument("audio/x-mpegurl"),
    ) { uri ->
        if (uri != null) scope.launch {
            val msg = runCatching {
                val p = graph.playlists.activeProfile() ?: error("No playlist selected")
                val channels = graph.content.channels(p.id).first()
                val text = tv.enktel.app.data.m3u.M3uWriter.write(
                    channels,
                    epgUrl = p.epgUrl,
                    // An exported Xtream playlist necessarily contains the
                    // line's username and password; treat the file as a key.
                    urlOf = { ch ->
                        if (p.kind == "m3u") ch.url
                        else tv.enktel.app.data.xtream.StreamUrlResolver
                            .forChannel(p, ch, preferHls = true).firstOrNull().orEmpty()
                    },
                )
                ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) }
                    ?: error("Could not open the file for writing")
                val warning = if (p.kind == "xtream") ". The file contains your line's password." else ""
                "Exported ${channels.size} channels$warning"
            }.getOrElse { e -> "Export failed: ${e.message ?: "unknown"}" }
            toaster.info(msg)
        }
    }
    SettingsGroup("Files") {
        SettingsRow(
            title = "Import a playlist file",
            subtitle = "Adds its channels to this playlist",
            icon = Icons.Rounded.Upload,
            onClick = {
                playlistPicker.launchOr(arrayOf("*/*")) { toaster.error(PickerMissing.IMPORT) }
            },
        )
        SettingsDivider()
        SettingsRow(
            title = "Export channels",
            subtitle = "Save this playlist as an M3U file",
            icon = Icons.Rounded.Folder,
            onClick = {
                exportPicker.launchOr("enktel.m3u") { toaster.error(PickerMissing.EXPORT) }
            },
        )
        val hostId = activeId.takeIf { it != 0L } ?: profiles.firstOrNull()?.id ?: 0L
        importedPlaylists.filter { it.profileId == hostId }.forEach { file ->
            SettingsDivider()
            SettingsRow(
                title = file.name,
                subtitle = "Imported file · press to remove",
                danger = true,
                chevron = false,
                onClick = {
                    scope.launch {
                        graph.playlists.removeImportedPlaylist(file.id)
                        val p = graph.playlists.activeProfile()
                        if (p != null) runCatching { graph.content.refreshAll(p) }
                        toaster.info("Removed ${file.name}")
                    }
                },
            )
        }
    }

    SettingsGroup("Services") {
        SettingsPanel { RealDebridSection(graph, scope, nav) }
        SettingsDivider()
        MetadataSection(graph, scope)
    }
}

/** TMDB enrichment: artwork and details for the whole catalogue. */
@Composable
private fun MetadataSection(graph: AppGraph, scope: CoroutineScope) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val toaster = LocalToaster.current
    val tmdbKey by graph.settings.tmdbApiKey.collectAsStateWithLifecycle(initialValue = "")
    var newTmdb by remember { mutableStateOf(tmdbKey) }
    LaunchedEffect(tmdbKey) { if (newTmdb.isBlank()) newTmdb = tmdbKey }
    val enrichWifi by graph.settings.enrichWifiOnly.collectAsStateWithLifecycle(
        initialValue = BuildConfig.FLAVOR == "mobile",
    )
    SettingsRow(
        title = "Fetch artwork and details now",
        subtitle = "Posters, ratings and plots from TMDB",
        icon = Icons.Rounded.Refresh,
        onClick = {
            scope.launch {
                val pid = graph.settings.activeProfileIdNow()
                if (pid > 0) {
                    tv.enktel.app.data.metadata.MetadataEnrichmentWorker.enqueueFor(
                        ctx, pid, graph.settings.enrichWifiOnlyNow(),
                    )
                    toaster.info("Artwork and details are being fetched")
                }
            }
        },
    )
    SettingsDivider()
    SettingsSwitchRow(
        title = "Only on Wi-Fi",
        subtitle = "Keeps the background fetch off mobile data",
        checked = enrichWifi,
        onCheckedChange = { scope.launch { graph.settings.setEnrichWifiOnly(it) } },
    )
    SettingsDivider()
    SettingsPanel {
        Text("Your own TMDB key (optional)", style = EnktelType.subtitle, color = EnktelText)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f).widthIn(max = 380.dp)) {
                TvTextField(newTmdb, { newTmdb = it }, "TMDB v3 key or v4 token", password = true)
            }
            FocusButton("Save", onClick = {
                scope.launch {
                    graph.settings.setTmdbApiKey(newTmdb)
                    toaster.info(if (newTmdb.isBlank()) "Using EnkTel's own TMDB access" else "TMDB key saved")
                }
            })
        }
        SettingsNote(
            "Without a key, lookups go through EnkTel's own TMDB access. Your own key sends them straight to TMDB.",
            Modifier.padding(horizontal = 0.dp),
        )
    }
}

// ---------------------------------------------------------------------------
// Playback
// ---------------------------------------------------------------------------

private val LANGUAGE_CHOICES = listOf(
    "" to "Automatic", "hr" to "Croatian", "sr" to "Serbian", "bs" to "Bosnian", "sl" to "Slovenian",
    "mk" to "Macedonian", "en" to "English", "de" to "German", "it" to "Italian", "fr" to "French",
    "es" to "Spanish", "pt" to "Portuguese", "ru" to "Russian", "tr" to "Turkish", "ar" to "Arabic",
    "ro" to "Romanian", "hi" to "Hindi",
).map { (code, label) -> Choice(code, label) }

@Composable
private fun PlaybackPage(graph: AppGraph, scope: CoroutineScope) {
    val ctx = androidx.compose.ui.platform.LocalContext.current

    // Languages and subtitles.
    val preferredAudio by graph.settings.preferredAudioLang.collectAsStateWithLifecycle(initialValue = "")
    val preferredSub by graph.settings.preferredSubLang.collectAsStateWithLifecycle(initialValue = "")
    val captionMode by graph.settings.captionMode
        .collectAsStateWithLifecycle(initialValue = tv.enktel.app.player.ClosedCaptions.OFF)
    SettingsGroup("Languages and subtitles", footer = "Language choices take effect on the next stream you open.") {
        SettingsChoiceRow(
            title = "Audio language",
            choices = LANGUAGE_CHOICES,
            selected = preferredAudio,
            onSelect = { scope.launch { graph.settings.setPreferredAudioLang(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Subtitle language",
            subtitle = "Films and series, and live TV when captions are off",
            choices = LANGUAGE_CHOICES,
            selected = preferredSub,
            onSelect = { scope.launch { graph.settings.setPreferredSubLang(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Live TV captions",
            subtitle = "Reads captions sent inside the broadcast",
            choices = tv.enktel.app.player.ClosedCaptions.MODES.map {
                Choice(it, tv.enktel.app.player.ClosedCaptions.label(it))
            },
            selected = captionMode,
            onSelect = { scope.launch { graph.settings.setCaptionMode(it) } },
        )
        SettingsDivider()
        SettingsRow(
            title = "Captions for streams that have none",
            subtitle = "Opens Android's Live Caption, which transcribes on the device",
            onClick = { tv.enktel.app.player.LiveCaption.openSettings(ctx) },
        )
    }

    val subColor by graph.settings.subColor.collectAsStateWithLifecycle(initialValue = "white")
    val subEdge by graph.settings.subEdge.collectAsStateWithLifecycle(initialValue = "outline")
    val subBg by graph.settings.subBgAlpha.collectAsStateWithLifecycle(initialValue = 0)
    val extSub by graph.settings.extSubUrl.collectAsStateWithLifecycle(initialValue = "")
    var newSub by remember { mutableStateOf("") }
    SettingsGroup("Subtitle style") {
        SettingsChoiceRow(
            title = "Colour",
            choices = listOf("white" to "White", "yellow" to "Yellow", "cyan" to "Cyan", "green" to "Green")
                .map { Choice(it.first, it.second) },
            selected = subColor,
            onSelect = { scope.launch { graph.settings.setSubColor(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Edge",
            choices = listOf("none" to "None", "outline" to "Outline", "shadow" to "Shadow", "raised" to "Raised", "depressed" to "Sunken")
                .map { Choice(it.first, it.second) },
            selected = subEdge,
            onSelect = { scope.launch { graph.settings.setSubEdge(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Background",
            choices = listOf(0 to "None", 128 to "50 %", 200 to "78 %", 255 to "Solid").map { Choice(it.first, it.second) },
            selected = subBg,
            onSelect = { scope.launch { graph.settings.setSubBgAlpha(it) } },
        )
        SettingsDivider()
        SettingsPanel {
            Text("Subtitle file from a web address", style = EnktelType.subtitle, color = EnktelText)
            if (extSub.isNotBlank()) Text("Loaded: $extSub", style = EnktelType.caption, color = EnktelTextDim)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).widthIn(max = 340.dp)) {
                    TvTextField(newSub, { newSub = it }, ".srt, .vtt or .ass address")
                }
                FocusButton("Load", onClick = { scope.launch { graph.settings.setExtSubUrl(newSub.trim()) } })
                if (extSub.isNotBlank()) {
                    FocusButton("Clear", kind = ButtonKind.Ghost, onClick = { scope.launch { graph.settings.setExtSubUrl("") } })
                }
            }
        }
    }

    // Sound.
    val loud by graph.settings.loudnessOn.collectAsStateWithLifecycle(initialValue = false)
    val dlg by graph.settings.dialogueBoost.collectAsStateWithLifecycle(initialValue = "off")
    val bgAudio by graph.settings.backgroundAudio.collectAsStateWithLifecycle(initialValue = false)
    SettingsGroup("Sound") {
        SettingsSwitchRow(
            title = "Even out loudness",
            subtitle = "Keeps adverts and quiet films at a similar volume",
            checked = loud,
            onCheckedChange = { scope.launch { graph.settings.setLoudnessOn(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Dialogue boost",
            subtitle = "Lifts voices over music and effects (Android 9 and later)",
            choices = listOf("off" to "Off", "low" to "Low", "medium" to "Medium", "high" to "High")
                .map { Choice(it.first, it.second) },
            selected = dlg,
            onSelect = { scope.launch { graph.settings.setDialogueBoost(it) } },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Keep live TV playing with the screen off",
            subtitle = "For news, sport and radio in the background",
            checked = bgAudio,
            onCheckedChange = { scope.launch { graph.settings.setBackgroundAudio(it) } },
        )
    }

    // The player.
    val autoplay by graph.settings.autoplayNextEp.collectAsStateWithLifecycle(initialValue = true)
    val skipIntro by graph.settings.skipIntroSec.collectAsStateWithLifecycle(initialValue = 0)
    val hudSec by graph.settings.hudAutoHideSec.collectAsStateWithLifecycle(initialValue = 8)
    val bufferProfile by graph.settings.bufferProfile.collectAsStateWithLifecycle(initialValue = "balanced")
    SettingsGroup("Player") {
        SettingsSwitchRow(
            title = "Play the next episode automatically",
            checked = autoplay,
            onCheckedChange = { scope.launch { graph.settings.setAutoplayNextEp(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Skip intro",
            subtitle = "Jump past the opening of each episode",
            choices = listOf(0 to "Off", 30 to "30 seconds", 60 to "1 minute", 90 to "90 seconds", 120 to "2 minutes")
                .map { Choice(it.first, it.second) },
            selected = skipIntro,
            onSelect = { scope.launch { graph.settings.setSkipIntroSec(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Hide the controls after",
            choices = listOf(3 to "3 seconds", 5 to "5 seconds", 8 to "8 seconds", 15 to "15 seconds", 30 to "30 seconds", 0 to "Never")
                .map { Choice(it.first, it.second) },
            selected = hudSec,
            onSelect = { scope.launch { graph.settings.setHudAutoHideSec(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Buffering",
            subtitle = "Live TV stays close to the broadcast; films keep more in reserve",
            choices = listOf(
                Choice("auto", "Automatic", "Chosen for this device"),
                Choice("low", "Fast start", "Least delay on live TV"),
                Choice("balanced", "Balanced"),
                Choice("large", "Steady", "Most reserve, for slow connections"),
            ),
            selected = bufferProfile,
            onSelect = { scope.launch { graph.settings.setBufferProfile(it) } },
        )
    }

    // Leaving the player.
    val backAction by graph.settings.backAction.collectAsStateWithLifecycle(initialValue = "exit")
    val pip by graph.settings.pipEnabled.collectAsStateWithLifecycle(initialValue = true)
    val autoPipHome by graph.settings.autoPipOnHome.collectAsStateWithLifecycle(initialValue = true)
    val dockSize by graph.settings.dockSizeStep.collectAsStateWithLifecycle(initialValue = 1)
    val dockCorner by graph.settings.dockCorner.collectAsStateWithLifecycle(initialValue = "BOTTOM_END")
    SettingsGroup(
        "Leaving the player",
        footer = "Picture-in-picture needs Android 8 or later and the system's picture-in-picture permission for EnkTel.",
    ) {
        SettingsChoiceRow(
            title = "Back button",
            choices = listOf(
                Choice("exit", "Close the player"),
                Choice("pip", "Picture-in-picture"),
                Choice("dock", "Mini player", "Keep watching in a small window while you browse"),
            ),
            selected = backAction,
            onSelect = {
                scope.launch {
                    graph.settings.setBackAction(it)
                    // Back into picture-in-picture is the same switch the old
                    // "PiP on back" button set; keep the two in step.
                    graph.settings.setAutoPipOnBack(it == "pip")
                }
            },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Picture-in-picture",
            checked = pip,
            onCheckedChange = { scope.launch { graph.settings.setPipEnabled(it) } },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Picture-in-picture on Home",
            subtitle = "Pressing Home while watching keeps the video in a window",
            checked = autoPipHome,
            onCheckedChange = { scope.launch { graph.settings.setAutoPipOnHome(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Mini player size",
            choices = listOf(0 to "Small", 1 to "Medium", 2 to "Large").map { Choice(it.first, it.second) },
            selected = dockSize,
            onSelect = { scope.launch { graph.settings.setDockSizeStep(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Mini player corner",
            choices = listOf(
                "TOP_START" to "Top left", "TOP_END" to "Top right",
                "BOTTOM_START" to "Bottom left", "BOTTOM_END" to "Bottom right",
            ).map { Choice(it.first, it.second) },
            selected = dockCorner,
            onSelect = { scope.launch { graph.settings.setDockCorner(it) } },
        )
    }
}

// ---------------------------------------------------------------------------
// Live TV & guide
// ---------------------------------------------------------------------------

@Composable
private fun LiveGuidePage(graph: AppGraph, nav: NavHostController, scope: CoroutineScope) {
    val streamFormat by graph.settings.streamFormat.collectAsStateWithLifecycle(initialValue = "hls")
    val epgOff by graph.settings.epgOffsetMin.collectAsStateWithLifecycle(initialValue = 0)
    SettingsGroup("Channels") {
        SettingsChoiceRow(
            title = "Stream format",
            choices = listOf(
                Choice("ts", "MPEG-TS", "Starts faster on most panels"),
                Choice("hls", "HLS", "Adapts quality to the connection"),
            ),
            selected = streamFormat,
            onSelect = { scope.launch { graph.settings.setStreamFormat(it) } },
        )
        SettingsDivider()
        SettingsRow(
            title = "Show, hide and order categories",
            subtitle = "Choose which groups appear in Live TV, films and series",
            icon = Icons.Rounded.Category,
            onClick = { nav.navigate("manageCategories") },
        )
    }
    SettingsGroup("TV guide") {
        SettingsChoiceRow(
            title = "Guide time correction",
            subtitle = "Use when programmes start earlier or later than the guide says",
            choices = listOf(-180, -120, -60, -30, 0, 30, 60, 120, 180).map { m ->
                Choice(
                    m,
                    when {
                        m == 0 -> "None"
                        m % 60 == 0 -> "${if (m > 0) "+" else "−"}${kotlin.math.abs(m) / 60} h"
                        else -> "${if (m > 0) "+" else "−"}${kotlin.math.abs(m)} min"
                    },
                )
            },
            selected = epgOff,
            onSelect = { scope.launch { graph.settings.setEpgOffsetMin(it) } },
        )
        SettingsDivider()
        SettingsRow(
            title = "Find a guide for a channel",
            subtitle = "Match channels that show no programmes",
            onClick = { nav.navigate("epgFinder") },
        )
    }
    EpgServiceGroup(graph, scope)
}

/** The paid EPG Service, used only where the line's own guide has gaps. */
@Composable
private fun EpgServiceGroup(graph: AppGraph, scope: CoroutineScope) {
    val toaster = LocalToaster.current
    val epgSvcToken by graph.settings.epgServiceToken.collectAsStateWithLifecycle(initialValue = "")
    val epgSvcBase by graph.settings.epgServiceBaseUrl.collectAsStateWithLifecycle(initialValue = "")
    val epgSvcOn by graph.settings.epgServiceEnabled.collectAsStateWithLifecycle(initialValue = true)
    var newEpgSvc by remember { mutableStateOf(epgSvcToken) }
    var newEpgBase by remember { mutableStateOf(epgSvcBase) }
    var epgSvcStatus by remember { mutableStateOf("") }
    LaunchedEffect(epgSvcToken) { if (newEpgSvc.isBlank()) newEpgSvc = epgSvcToken }
    LaunchedEffect(epgSvcBase) { if (newEpgBase.isBlank()) newEpgBase = epgSvcBase }
    SettingsGroup(
        "Extra guide (EPG Service)",
        footer = "A paid guide used only where your line's own guide has gaps. Your line always wins.",
    ) {
        if (epgSvcToken.isNotBlank()) {
            SettingsSwitchRow(
                title = "Fill gaps from EPG Service",
                checked = epgSvcOn,
                onCheckedChange = { scope.launch { graph.settings.setEpgServiceEnabled(it) } },
            )
            SettingsDivider()
        }
        SettingsPanel {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).widthIn(max = 380.dp)) {
                    TvTextField(newEpgSvc, { newEpgSvc = it }, "EPG Service token", password = true)
                }
                FocusButton("Save", onClick = {
                    scope.launch {
                        graph.settings.setEpgServiceToken(newEpgSvc)
                        graph.settings.setEpgServiceBaseUrl(newEpgBase)
                        graph.settings.setEpgServiceLastRun(0L)
                        toaster.info(if (newEpgSvc.isBlank()) "EPG Service off" else "Token saved; used on the next guide refresh")
                    }
                })
                if (epgSvcToken.isNotBlank() || newEpgSvc.isNotBlank()) {
                    FocusButton("Check", onClick = {
                        scope.launch {
                            epgSvcStatus = "Checking…"
                            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                tv.enktel.app.data.epg.EpgServiceClient(
                                    http = graph.http, baseUrl = newEpgBase, token = newEpgSvc,
                                ).check()
                            }
                            epgSvcStatus = result.fold(
                                onSuccess = { n ->
                                    if (n == 0) "The token works, but the account reaches no channels"
                                    else "The token works: $n channel${if (n == 1) "" else "s"}"
                                },
                                onFailure = { e ->
                                    (e as? tv.enktel.app.data.epg.EpgServiceClient.Failure)
                                        ?.let { tv.enktel.app.data.epg.EpgService.messageFor(it.problem) }
                                        ?: "Could not reach EPG Service"
                                },
                            )
                        }
                    })
                }
            }
            Box(Modifier.fillMaxWidth().widthIn(max = 480.dp)) {
                TvTextField(
                    newEpgBase, { newEpgBase = it },
                    "Address (blank = ${tv.enktel.app.data.epg.EpgService.DEFAULT_BASE_URL})",
                )
            }
            if (epgSvcStatus.isNotBlank()) Text(epgSvcStatus, style = EnktelType.caption, color = EnktelTextDim)
        }
    }
}

// ---------------------------------------------------------------------------
// Downloads & recording
// ---------------------------------------------------------------------------

@Composable
private fun DownloadsPage(graph: AppGraph, scope: CoroutineScope) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val toaster = LocalToaster.current
    val dlEngine by graph.settings.downloadEngine.collectAsStateWithLifecycle(initialValue = "auto")
    val overCap by graph.settings.downloadOverCap.collectAsStateWithLifecycle(initialValue = false)
    val refusedLines by graph.settings.overCapRefused.collectAsStateWithLifecycle(initialValue = emptySet())
    val wifiOnly by graph.settings.downloadsWifiOnly.collectAsStateWithLifecycle(
        initialValue = BuildConfig.FLAVOR == "mobile",
    )
    val dlFolderUri by graph.settings.downloadFolderUri.collectAsStateWithLifecycle(initialValue = "")
    val folderPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri != null) {
            // Keep the grant across restarts so tomorrow's download can still write there.
            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            try { ctx.contentResolver.takePersistableUriPermission(uri, flags) } catch (_: Throwable) {}
            scope.launch {
                graph.settings.setDownloadFolderUri(uri.toString())
                toaster.success("New downloads will be saved in that folder")
            }
        }
    }
    SettingsGroup("Downloads") {
        SettingsSwitchRow(
            title = "Only on Wi-Fi",
            subtitle = "A film can be several GB. Queued downloads wait for Wi-Fi.",
            checked = wifiOnly,
            onCheckedChange = { scope.launch { graph.settings.setDownloadsWifiOnly(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Download method",
            choices = listOf(
                Choice("auto", "Automatic", "Several connections where your line allows"),
                Choice("parallel", "Parallel", "Always split a film into parts"),
                Choice("system", "Android's downloader", "One connection, with a system notification"),
            ),
            selected = dlEngine,
            onSelect = { scope.launch { graph.settings.setDownloadEngine(it) } },
        )
        SettingsDivider()
        SettingsRow(
            title = "Download folder",
            subtitle = if (dlFolderUri.isBlank()) "Inside the app (removed if you uninstall it)"
            else dlFolderUri.substringAfterLast("%3A").replace("%2F", "/").take(60),
            icon = Icons.Rounded.Folder,
            onClick = { folderPicker.launchOr(null) { toaster.error(PickerMissing.FOLDER) } },
        )
        if (dlFolderUri.isNotBlank()) {
            SettingsDivider()
            SettingsRow(
                title = "Use the app's own folder again",
                chevron = false,
                onClick = {
                    scope.launch {
                        graph.settings.setDownloadFolderUri("")
                        toaster.info("Downloads are kept inside the app again")
                    }
                },
            )
        }
        SettingsDivider()
        SettingsSwitchRow(
            title = "Try one connection beyond the line's limit",
            subtitle = if (!overCap) {
                "Experimental. Some panels only enforce the limit on live TV. It may be against your provider's terms."
            } else if (refusedLines.isEmpty()) {
                "On. No provider has refused the extra connection yet."
            } else {
                "On. ${refusedLines.size} line(s) refused it and are no longer tried."
            },
            checked = overCap,
            onCheckedChange = { on ->
                scope.launch {
                    if (on) graph.settings.clearOverCapRefused()
                    graph.settings.setDownloadOverCap(on)
                }
            },
        )
    }

    val recPrefix by graph.settings.recPrefixMin.collectAsStateWithLifecycle(initialValue = 2)
    val recSuffix by graph.settings.recSuffixMin.collectAsStateWithLifecycle(initialValue = 5)
    SettingsGroup("Recording", footer = "Programmes rarely start and end on time, so a little extra is recorded either side.") {
        SettingsChoiceRow(
            title = "Start early by",
            choices = listOf(0, 2, 5, 10).map { Choice(it, if (it == 0) "No margin" else "$it minutes") },
            selected = recPrefix,
            onSelect = { scope.launch { graph.settings.setRecPrefixMin(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Stop late by",
            choices = listOf(0, 5, 10, 15).map { Choice(it, if (it == 0) "No margin" else "$it minutes") },
            selected = recSuffix,
            onSelect = { scope.launch { graph.settings.setRecSuffixMin(it) } },
        )
    }
}

// ---------------------------------------------------------------------------
// Sports & voice
// ---------------------------------------------------------------------------

@Composable
private fun SportsVoicePage(graph: AppGraph, nav: NavHostController, scope: CoroutineScope) {
    val toaster = LocalToaster.current
    val scoresOn by graph.settings.scoresEnabled.collectAsStateWithLifecycle(initialValue = false)
    val matchCenterOn by graph.settings.matchCenterEnabled.collectAsStateWithLifecycle(initialValue = true)
    val wakeWord by graph.settings.wakeWordEnabled.collectAsStateWithLifecycle(initialValue = false)
    SettingsGroup("Sport") {
        SettingsSwitchRow(
            title = "Live scores",
            subtitle = "Scores on match cards and in the player",
            checked = scoresOn,
            onCheckedChange = { scope.launch { graph.settings.setScoresEnabled(it) } },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Match centre and highlights",
            subtitle = "Stats, timelines, broadcasters and highlight clips",
            checked = matchCenterOn,
            onCheckedChange = { scope.launch { graph.settings.setMatchCenterEnabled(it) } },
        )
        SettingsDivider()
        SettingsRow(
            title = "Find a channel showing a match",
            icon = Icons.Rounded.SportsSoccer,
            onClick = { nav.navigate("sportsFinder") },
        )
    }

    FollowingGroup(graph, scope)

    val sportsKey by graph.settings.sportsDbKey.collectAsStateWithLifecycle(initialValue = "")
    var newSportsKey by remember { mutableStateOf(sportsKey) }
    LaunchedEffect(sportsKey) { if (newSportsKey.isBlank()) newSportsKey = sportsKey }
    SettingsGroup(
        "Sports data key",
        footer = "Everything works on the built-in free key. It is shared, so on a busy day a feed can come back empty for a while; a personal key from thesportsdb.com raises the limit.",
    ) {
        SettingsPanel {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).widthIn(max = 320.dp)) {
                    TvTextField(newSportsKey, { newSportsKey = it }, "TheSportsDB key (optional)", password = true)
                }
                FocusButton("Save", onClick = {
                    scope.launch {
                        graph.settings.setSportsDbKey(newSportsKey)
                        toaster.info(if (newSportsKey.isBlank()) "Using the free key" else "Key saved")
                    }
                })
            }
        }
    }

    SettingsGroup("Voice") {
        SettingsSwitchRow(
            title = "\"Hey Enki\"",
            subtitle = "Listen for the wake word, then act on what you say. Uses more battery.",
            checked = wakeWord,
            onCheckedChange = { scope.launch { graph.settings.setWakeWordEnabled(it) } },
        )
    }
}

/** Teams and leagues the viewer follows: their fixtures go to the top of Sports. */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun FollowingGroup(graph: AppGraph, scope: CoroutineScope) {
    val followed by remember { graph.db.sportsDao().followed() }.collectAsStateWithLifecycle(initialValue = emptyList())
    var newTeam by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var suggestions by remember {
        mutableStateOf<List<tv.enktel.app.data.repo.ScoresRepository.Followable>>(emptyList())
    }
    var followNote by remember { mutableStateOf("") }

    fun addFollow(displayName: String, kind: String) {
        scope.launch {
            graph.db.sportsDao().follow(
                tv.enktel.app.data.db.FollowedTeam(
                    name = displayName.lowercase().trim(),
                    displayName = displayName.trim(),
                    kind = kind,
                ),
            )
            newTeam = ""
            suggestions = emptyList()
            followNote = "Following $displayName"
        }
    }

    SettingsGroup(
        "Teams and leagues you follow",
        footer = "Their matches go to the top of Sports. Teams and leagues work; player names do not.",
    ) {
        followed.forEachIndexed { i, team ->
            if (i > 0) SettingsDivider()
            SettingsRow(
                title = team.displayName,
                subtitle = "Press to stop following",
                chevron = false,
                onClick = {
                    scope.launch {
                        graph.db.sportsDao().unfollow(team.name)
                        followNote = "Stopped following ${team.displayName}"
                    }
                },
            )
        }
        if (followed.isNotEmpty()) SettingsDivider()
        SettingsPanel {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).widthIn(max = 300.dp)) {
                    TvTextField(newTeam, { newTeam = it }, "Team or league")
                }
                FocusButton(if (checking) "Looking…" else "Find", kind = ButtonKind.Primary, onClick = {
                    val q = newTeam.trim()
                    if (q.isBlank() || checking) return@FocusButton
                    scope.launch {
                        checking = true
                        followNote = ""
                        val found = try { graph.scores.searchFollowable(q) } catch (_: Throwable) { null }
                        checking = false
                        suggestions = found.orEmpty()
                        followNote = when {
                            found == null -> "Could not reach the sports database. You can still add it as typed."
                            found.isEmpty() -> "Nothing found for \"$q\". Add it as typed if your guide spells it that way."
                            else -> "Pick the one you meant:"
                        }
                    }
                })
                FocusButton("Add as typed", kind = ButtonKind.Ghost, onClick = {
                    if (newTeam.isNotBlank()) addFollow(newTeam.trim(), "team")
                })
            }
            if (followNote.isNotBlank()) Text(followNote, style = EnktelType.caption, color = EnktelTextDim)
            if (suggestions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    suggestions.forEach { s ->
                        GlassChip(
                            "＋ ${s.name}" + if (s.detail.isNotBlank()) " · ${s.detail}" else "",
                            selected = false,
                            onClick = { addFollow(s.name, s.kind) },
                        )
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Parental
// ---------------------------------------------------------------------------

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun ParentalPage(graph: AppGraph, scope: CoroutineScope) {
    val toaster = LocalToaster.current
    val pinHash by graph.settings.parentalPinHash.collectAsStateWithLifecycle(initialValue = "")
    val lockedCats by graph.settings.lockedCategories.collectAsStateWithLifecycle(initialValue = emptySet())
    val activeId by graph.settings.activeProfileId.collectAsStateWithLifecycle(initialValue = 0L)
    val kidsModeOn by graph.settings.kidsModeEnabled.collectAsStateWithLifecycle(initialValue = false)
    var newPin by remember { mutableStateOf("") }

    SettingsGroup(
        "PIN",
        footer = "The PIN protects locked categories and turning Kids mode off. At least four digits.",
    ) {
        SettingsPanel {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).widthIn(max = 220.dp)) {
                    TvTextField(
                        newPin, { newPin = it.filter(Char::isDigit).take(8) },
                        if (pinHash.isBlank()) "New PIN" else "Change PIN", password = true,
                    )
                }
                FocusButton("Save", kind = ButtonKind.Primary, onClick = {
                    if (newPin.length >= 4) {
                        scope.launch {
                            graph.settings.setParentalPin(tv.enktel.app.util.Pin.hash(newPin))
                            newPin = ""
                            toaster.success("PIN saved")
                        }
                    } else {
                        toaster.error("The PIN needs at least four digits")
                    }
                })
            }
        }
        if (pinHash.isNotBlank()) {
            SettingsDivider()
            SettingsRow(
                title = "Remove the PIN",
                subtitle = "Also unlocks every category",
                danger = true,
                chevron = false,
                onClick = {
                    scope.launch {
                        graph.settings.setParentalPin("")
                        graph.settings.setLockedCategories(emptySet())
                        toaster.info("Parental controls are off")
                    }
                },
            )
        }
    }

    SettingsGroup("Kids mode") {
        SettingsSwitchRow(
            title = "Kids mode",
            subtitle = if (pinHash.isBlank()) "A simple Home with family content only"
            else "A simple Home with family content only. Turning it off asks for the PIN.",
            checked = kidsModeOn,
            onCheckedChange = { on ->
                scope.launch {
                    if (on) {
                        graph.settings.setKidsModeEnabled(true)
                        toaster.info("Kids mode is on")
                    } else if (pinHash.isBlank()) {
                        graph.settings.setKidsModeEnabled(false)
                    } else {
                        toaster.info("Turn Kids mode off from its own lock button, with the PIN")
                    }
                }
            },
        )
    }

    if (pinHash.isNotBlank()) {
        val liveCats by remember(activeId) { graph.content.categories(activeId, "live") }
            .collectAsStateWithLifecycle(initialValue = emptyList())
        val vodCats by remember(activeId) { graph.content.categories(activeId, "vod") }
            .collectAsStateWithLifecycle(initialValue = emptyList())
        val seriesCats by remember(activeId) { graph.content.categories(activeId, "series") }
            .collectAsStateWithLifecycle(initialValue = emptyList())
        listOf("Live TV" to liveCats, "Films" to vodCats, "Series" to seriesCats).forEach { (label, cats) ->
            if (cats.isEmpty()) return@forEach
            SettingsGroup("Lock $label categories") {
                SettingsPanel {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        cats.forEach { cat ->
                            val lockKey = "${cat.kind}:${cat.categoryId}"
                            val locked = lockKey in lockedCats
                            GlassChip(
                                (if (locked) "🔒 " else "") +
                                    tv.enktel.app.data.repo.ChannelFilters.categoryLabel(cat.name),
                                selected = locked,
                                onClick = {
                                    scope.launch {
                                        graph.settings.setLockedCategories(
                                            if (locked) lockedCats - lockKey else lockedCats + lockKey,
                                        )
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Appearance
// ---------------------------------------------------------------------------

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
private fun AppearancePage(graph: AppGraph, scope: CoroutineScope) {
    val themeId by graph.settings.theme.collectAsStateWithLifecycle(initialValue = tv.enktel.app.ui.theme.DEFAULT_PALETTE_ID)
    val resolvedTheme = tv.enktel.app.ui.theme.paletteFor(themeId).id
    val textPct by graph.settings.textScalePct.collectAsStateWithLifecycle(initialValue = 100)
    val opacityPct by graph.settings.uiOpacityPct.collectAsStateWithLifecycle(initialValue = 92)
    val ss by graph.settings.screensaverMin.collectAsStateWithLifecycle(initialValue = 5)

    SettingsGroup("Colour") {
        SettingsPanel {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                tv.enktel.app.ui.theme.ALL_PALETTES.forEach { pal ->
                    ThemeSwatch(
                        label = pal.label,
                        accent = pal.primary,
                        second = pal.brandGradientOrDefault.last(),
                        page = pal.bg,
                        selected = resolvedTheme == pal.id,
                        onClick = { scope.launch { graph.settings.setTheme(pal.id) } },
                    )
                }
            }
        }
    }

    SettingsGroup("Language") {
        SettingsPanel { LanguagePicker(graph, scope) }
    }

    SettingsGroup("Display") {
        SettingsChoiceRow(
            title = "Text size",
            choices = listOf(85 to "Small", 100 to "Normal", 115 to "Large", 130 to "Largest").map { Choice(it.first, it.second) },
            selected = textPct,
            onSelect = { scope.launch { graph.settings.setTextScalePct(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Panels over video",
            subtitle = "How see-through the player's panels are",
            choices = listOf(72 to "Light", 82 to "Medium", 92 to "Standard", 100 to "Solid").map { Choice(it.first, it.second) },
            selected = listOf(72, 82, 92, 100).minByOrNull { kotlin.math.abs(it - opacityPct) } ?: 92,
            onSelect = { scope.launch { graph.settings.setUiOpacityPct(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Screensaver",
            choices = listOf(0 to "Off", 3 to "After 3 minutes", 5 to "After 5 minutes", 10 to "After 10 minutes", 20 to "After 20 minutes")
                .map { Choice(it.first, it.second) },
            selected = ss,
            onSelect = { scope.launch { graph.settings.setScreensaverMin(it) } },
        )
    }

    if (BuildConfig.FLAVOR == "tv") {
        val sob by graph.settings.startOnBoot.collectAsStateWithLifecycle(initialValue = false)
        SettingsGroup("Startup", footer = "Some Fire TV models also need \"Allow launch on boot\" in the device's own settings.") {
            SettingsSwitchRow(
                title = "Open EnkTel when the TV starts",
                checked = sob,
                onCheckedChange = { scope.launch { graph.settings.setStartOnBoot(it) } },
            )
        }
    }
}

/** One colourway in Appearance: the page colour with the accent sweep across it. */
@Composable
private fun ThemeSwatch(
    label: String,
    accent: Color,
    second: Color,
    page: Color,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        onClick = onClick,
        modifier = Modifier.width(108.dp).tapClick(onClick),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = RowFocus.colors(container = if (selected) EnktelSurfaceHigh else Color.Transparent),
        border = RowFocus.border(
            shape,
            rest = if (selected) androidx.compose.foundation.BorderStroke(2.dp, EnktelText) else null,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.04f),
    ) {
        Column(Modifier.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(page),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .width(62.dp)
                        .height(18.dp)
                        .clip(RoundedCornerShape(percent = 50))
                        .background(androidx.compose.ui.graphics.Brush.horizontalGradient(listOf(accent, second))),
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                label, fontSize = 13.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                color = EnktelText, maxLines = 1,
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Network
// ---------------------------------------------------------------------------

@Composable
private fun NetworkPage(graph: AppGraph, scope: CoroutineScope) {
    val relayPlayback by graph.settings.relayPlayback.collectAsStateWithLifecycle(initialValue = false)
    val relayBase by graph.settings.relayBase.collectAsStateWithLifecycle(initialValue = "")
    var relayBaseField by remember { mutableStateOf("") }
    LaunchedEffect(relayBase) { if (relayBaseField.isBlank() && relayBase.isNotBlank()) relayBaseField = relayBase }
    val proxyEndpoint by graph.settings.proxyEndpoint.collectAsStateWithLifecycle(initialValue = "")
    var proxyField by remember { mutableStateOf("") }
    LaunchedEffect(proxyEndpoint) { if (proxyField.isBlank() && proxyEndpoint.isNotBlank()) proxyField = proxyEndpoint }
    val doh by graph.settings.dnsOverHttps
        .collectAsStateWithLifecycle(initialValue = tv.enktel.app.data.net.SwitchableDns.OFF)

    SettingsGroup("Getting through") {
        SettingsChoiceRow(
            title = "Encrypted DNS",
            subtitle = "Gets past internet providers that block IPTV by name",
            choices = listOf(
                Choice(tv.enktel.app.data.net.SwitchableDns.OFF, "Off"),
                Choice(tv.enktel.app.data.net.SwitchableDns.CLOUDFLARE, "Cloudflare"),
                Choice(tv.enktel.app.data.net.SwitchableDns.QUAD9, "Quad9"),
            ),
            selected = doh,
            onSelect = { scope.launch { graph.settings.setDnsOverHttps(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Route",
            subtitle = "Relay fetches through enktel.tv when this network can't reach the host",
            choices = listOf(Choice(false, "Direct"), Choice(true, "Relay")),
            selected = relayPlayback,
            onSelect = { scope.launch { graph.settings.setRelayPlayback(it) } },
        )
        SettingsDivider()
        SettingsPanel {
            TvTextField(
                value = relayBaseField,
                onValueChange = { relayBaseField = it; scope.launch { graph.settings.setRelayBase(it) } },
                label = "Your own relay (blank = enktel.tv)",
            )
            SettingsNote(
                "Any address that takes ?u=<stream address> and fetches it. Useful for a channel locked to one country.",
                Modifier.padding(0.dp),
            )
            TvTextField(
                value = proxyField,
                onValueChange = { proxyField = it; scope.launch { graph.settings.setProxyEndpoint(it) } },
                label = "Proxy for blocked hosts (socks5://… or http://…)",
            )
            SettingsNote(
                "Used only for hosts that have already refused this device; everything else stays direct.",
                Modifier.padding(0.dp),
            )
        }
    }

    BackupGatewaysGroup(graph, scope)

    val discordWebhook by graph.settings.discordWebhook.collectAsStateWithLifecycle(initialValue = "")
    val discordVoice by graph.settings.discordVoiceChannel.collectAsStateWithLifecycle(initialValue = "")
    val companionOn by graph.settings.companionMode.collectAsStateWithLifecycle(initialValue = false)
    SettingsGroup("Watching together on Discord") {
        SettingsSwitchRow(
            title = "Screen-share mode",
            subtitle = "Holds quality steady so viewers on a Discord share see no changes in quality",
            checked = companionOn,
            onCheckedChange = { scope.launch { graph.settings.setCompanionMode(it) } },
        )
        SettingsDivider()
        SettingsPanel {
            TvTextField(
                value = discordWebhook,
                onValueChange = { scope.launch { graph.settings.setDiscordWebhook(it) } },
                label = "Webhook (Discord channel, Edit, Integrations, Webhooks)",
            )
            TvTextField(
                value = discordVoice,
                onValueChange = { scope.launch { graph.settings.setDiscordVoiceChannel(it) } },
                label = "Voice channel name for the share message",
            )
        }
    }
}

@Composable
private fun BackupGatewaysGroup(graph: AppGraph, scope: CoroutineScope) {
    val backupGw by graph.settings.backupGateways.collectAsStateWithLifecycle(initialValue = emptyList())
    var newGw by remember { mutableStateOf("") }
    SettingsGroup(
        "Panel mirrors",
        footer = "When your panel can't be reached, the same stream is tried on each mirror in turn. A mirror must serve your panel's own paths; a VPN or proxy belongs above.",
    ) {
        backupGw.forEachIndexed { i, host ->
            if (i > 0) SettingsDivider()
            SettingsRow(
                title = host,
                subtitle = "Press to remove",
                chevron = false,
                onClick = { scope.launch { graph.settings.setBackupGateways(backupGw - host) } },
            )
        }
        if (backupGw.isNotEmpty()) SettingsDivider()
        SettingsPanel {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    TvTextField(newGw, { newGw = it }, "Mirror address, e.g. http://mirror.example.com:8080")
                }
                FocusButton("Add", onClick = {
                    val trimmed = newGw.trim()
                    if (trimmed.isNotEmpty() && trimmed !in backupGw) {
                        scope.launch { graph.settings.setBackupGateways(backupGw + trimmed) }
                        newGw = ""
                    }
                })
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Advanced
// ---------------------------------------------------------------------------

@Composable
private fun AdvancedPage(graph: AppGraph, scope: CoroutineScope) {
    val pbFlags by graph.settings.playbackFlags
        .collectAsStateWithLifecycle(initialValue = tv.enktel.app.player.PlaybackFeatureFlags())
    val vodScrubbing by graph.settings.vodScrubbing.collectAsStateWithLifecycle(initialValue = true)
    val decMode by graph.settings.decoderMode.collectAsStateWithLifecycle(initialValue = "hwplus")

    Text(
        "These change how the player works inside. The defaults are right for almost everyone; " +
            "change one only to fix a specific problem, and each takes effect on the next thing you play.",
        style = EnktelType.body,
        color = EnktelTextDim,
    )

    SettingsGroup("Engine") {
        SettingsSwitchRow(
            title = "Freeze watchdog",
            subtitle = "Restarts a stream whose picture or sound has stopped. Turn off only to rule it out.",
            checked = pbFlags.watchdog,
            onCheckedChange = { scope.launch { graph.settings.setPlaybackWatchdog(it) } },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Fast channel start",
            subtitle = "Starts from the first frame that arrives. Off if channels start blocky.",
            checked = pbFlags.nonIdrOnLive,
            onCheckedChange = { scope.launch { graph.settings.setNonIdrOnLive(it) } },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Keep surround sound after HDMI changes",
            subtitle = "Off if you switch an AV receiver on after playback starts",
            checked = !pbFlags.reselectOnSinkChange,
            onCheckedChange = { scope.launch { graph.settings.setReselectOnSinkChange(!it) } },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Smooth seeking in films",
            checked = vodScrubbing,
            onCheckedChange = { scope.launch { graph.settings.setVodScrubbing(it) } },
        )
        if (BuildConfig.FLAVOR == "tv") {
            val tunneling by graph.settings.tunneling.collectAsStateWithLifecycle(initialValue = true)
            SettingsDivider()
            SettingsSwitchRow(
                title = "Tunnelled video",
                subtitle = "Usually smoother 4K. Off if a title stutters here but plays on a phone.",
                checked = tunneling,
                onCheckedChange = { scope.launch { graph.settings.setTunneling(it) } },
            )
        }
    }

    SettingsGroup("Decoding") {
        SettingsChoiceRow(
            title = "Audio decoding",
            subtitle = "Video decoding is unaffected",
            choices = listOf(
                Choice("hwplus", "Hardware first", "FFmpeg only for what the box can't decode (default)"),
                Choice("hw", "Hardware only"),
                Choice("sw", "Software first", "Try if a track plays silent"),
            ),
            selected = decMode,
            onSelect = { scope.launch { graph.settings.setDecoderMode(it) } },
        )
        SettingsDivider()
        val vodForceMp4 by graph.settings.vodForceMp4.collectAsStateWithLifecycle(initialValue = false)
        SettingsSwitchRow(
            title = "Read films as MP4",
            subtitle = "Skips format detection. Only for a title that fails with a format error.",
            checked = vodForceMp4,
            onCheckedChange = { scope.launch { graph.settings.setVodForceMp4(it) } },
        )
    }

    val minBuf by graph.settings.minBufferMs.collectAsStateWithLifecycle(initialValue = 0)
    val allocKb by graph.settings.allocatorSizeKb.collectAsStateWithLifecycle(initialValue = 0)
    SettingsGroup("Buffers") {
        SettingsChoiceRow(
            title = "Minimum buffer",
            subtitle = "A floor under the buffer, for connections that keep dropping",
            choices = listOf(0 to "Off", 2_000 to "2 seconds", 5_000 to "5 seconds", 8_000 to "8 seconds", 12_000 to "12 seconds")
                .map { Choice(it.first, it.second) },
            selected = minBuf,
            onSelect = { scope.launch { graph.settings.setMinBufferMs(it) } },
        )
        SettingsDivider()
        SettingsChoiceRow(
            title = "Memory chunk size",
            subtitle = "Larger chunks help with 4K and large MKV files",
            choices = listOf(0 to "Default (16 KB)", 256 to "256 KB", 1024 to "1 MB", 2048 to "2 MB")
                .map { Choice(it.first, it.second) },
            selected = allocKb,
            onSelect = { scope.launch { graph.settings.setAllocatorSizeKb(it) } },
        )
        SettingsDivider()
        BufferTuningRows(graph, scope)
    }

    SettingsGroup("Experimental", footer = "Off by default and safe to leave off.") {
        SettingsSwitchRow(
            title = "Audio offload (films)",
            subtitle = "Hands film audio to the TV's sound chip to save power",
            checked = pbFlags.audioOffload,
            onCheckedChange = { scope.launch { graph.settings.setAudioOffload(it) } },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "Dynamic scheduling",
            subtitle = "Lets the player sleep between frames",
            checked = pbFlags.dynamicScheduling,
            onCheckedChange = { scope.launch { graph.settings.setDynamicScheduling(it) } },
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "HTTP/3 for live TV",
            subtitle = "Android 14 and later. Skips EnkTel's one-connection safety, so not for single-connection lines.",
            checked = pbFlags.httpEngineForLive,
            onCheckedChange = { scope.launch { graph.settings.setHttpEngineForLive(it) } },
        )
    }
}

/**
 * The separate film and live buffer profiles. "Custom" exposes the four
 * numbers for each, which only someone tuning a specific line should touch.
 */
@Composable
private fun BufferTuningRows(graph: AppGraph, scope: CoroutineScope) {
    val vodProf by graph.settings.vodBufferProfile.collectAsStateWithLifecycle(initialValue = "auto")
    val liveProf by graph.settings.liveBufferProfile.collectAsStateWithLifecycle(initialValue = "auto")
    fun secs(ms: Int) = if (ms % 1000 == 0) "${ms / 1000} s" else if (ms >= 1000) "${ms / 1000.0} s" else "$ms ms"
    SettingsChoiceRow(
        title = "Film buffer",
        choices = listOf(Choice("auto", "Automatic"), Choice("custom", "Custom")),
        selected = vodProf,
        onSelect = { scope.launch { graph.settings.setVodBufferProfile(it) } },
    )
    if (vodProf == "custom") {
        val vMin by graph.settings.vodMinBufferMs.collectAsStateWithLifecycle(initialValue = 25_000)
        val vMax by graph.settings.vodMaxBufferMs.collectAsStateWithLifecycle(initialValue = 120_000)
        val vPlay by graph.settings.vodPlaybackMs.collectAsStateWithLifecycle(initialValue = 2_000)
        val vRebuf by graph.settings.vodRebufferMs.collectAsStateWithLifecycle(initialValue = 5_000)
        SettingsChoiceRow("Film: least held", listOf(10_000, 15_000, 20_000, 25_000, 30_000).map { Choice(it, secs(it)) }, vMin,
            { scope.launch { graph.settings.setVodMinBufferMs(it) } })
        SettingsChoiceRow("Film: most held", listOf(60_000, 90_000, 120_000, 180_000).map { Choice(it, secs(it)) }, vMax,
            { scope.launch { graph.settings.setVodMaxBufferMs(it) } })
        SettingsChoiceRow("Film: start after", listOf(1_000, 1_500, 2_000, 3_000).map { Choice(it, secs(it)) }, vPlay,
            { scope.launch { graph.settings.setVodPlaybackMs(it) } })
        SettingsChoiceRow("Film: resume after a stall", listOf(3_000, 4_000, 5_000, 7_000).map { Choice(it, secs(it)) }, vRebuf,
            { scope.launch { graph.settings.setVodRebufferMs(it) } })
    }
    SettingsDivider()
    SettingsChoiceRow(
        title = "Live TV buffer",
        choices = listOf(Choice("auto", "Automatic"), Choice("custom", "Custom")),
        selected = liveProf,
        onSelect = { scope.launch { graph.settings.setLiveBufferProfile(it) } },
    )
    if (liveProf == "custom") {
        val lMin by graph.settings.liveMinBufferMs.collectAsStateWithLifecycle(initialValue = 2_000)
        val lMax by graph.settings.liveMaxBufferMs.collectAsStateWithLifecycle(initialValue = 8_000)
        val lPlay by graph.settings.livePlaybackMs.collectAsStateWithLifecycle(initialValue = 500)
        val lRebuf by graph.settings.liveRebufferMs.collectAsStateWithLifecycle(initialValue = 1_500)
        SettingsChoiceRow("Live: least held", listOf(1_000, 1_500, 2_000, 3_000, 5_000).map { Choice(it, secs(it)) }, lMin,
            { scope.launch { graph.settings.setLiveMinBufferMs(it) } })
        SettingsChoiceRow("Live: most held", listOf(5_000, 8_000, 10_000, 15_000).map { Choice(it, secs(it)) }, lMax,
            { scope.launch { graph.settings.setLiveMaxBufferMs(it) } })
        SettingsChoiceRow("Live: start after", listOf(300, 500, 800, 1_000).map { Choice(it, secs(it)) }, lPlay,
            { scope.launch { graph.settings.setLivePlaybackMs(it) } })
        SettingsChoiceRow("Live: resume after a stall", listOf(1_000, 1_500, 2_000, 3_000).map { Choice(it, secs(it)) }, lRebuf,
            { scope.launch { graph.settings.setLiveRebufferMs(it) } })
    }
}

// ---------------------------------------------------------------------------
// Help & about
// ---------------------------------------------------------------------------

@Composable
private fun HelpPage(graph: AppGraph, nav: NavHostController) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    SettingsGroup("When something isn't working") {
        SettingsRow(
            title = "Check the connection",
            subtitle = "Tests your line, the panel and this network, and suggests fixes",
            icon = Icons.Rounded.NetworkCheck,
            onClick = { nav.navigate("speedTest") },
        )
        SettingsDivider()
        SettingsRow(
            title = "System monitor",
            subtitle = "Memory, decoders and network on this device",
            icon = Icons.Rounded.MonitorHeart,
            onClick = { nav.navigate("systemMonitor") },
        )
    }

    var update by remember { mutableStateOf<tv.enktel.app.data.update.UpdateChecker.UpdateInfo?>(null) }
    var updateChecking by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        update = graph.updates.check(
            currentVersion = BuildConfig.VERSION_NAME,
            flavor = BuildConfig.FLAVOR,
        )
        updateChecking = false
    }
    SettingsGroup("About") {
        SettingsInfoRow("Version", "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
        SettingsDivider()
        SettingsInfoRow("Build", "${BuildConfig.FLAVOR} · ${BuildConfig.GIT_SHA}")
        SettingsDivider()
        val info = update
        if (info != null) {
            SettingsRow(
                title = "Update available: ${info.latestVersion}",
                subtitle = "Opens the release page",
                icon = Icons.Rounded.Refresh,
                iconTint = EnktelOk,
                onClick = {
                    val url = info.assetUrl ?: info.releaseUrl
                    runCatching {
                        ctx.startActivity(
                            Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                        )
                    }
                },
            )
        } else {
            SettingsInfoRow("Updates", if (updateChecking) "Checking…" else "You have the latest version")
        }
    }

    // Startup steps that failed and were survived, and the last crash.
    val startupIssues = remember { tv.enktel.app.data.diag.CrashLog.startupFailures() }
    var crash by remember { mutableStateOf(tv.enktel.app.data.diag.CrashLog.read(ctx)) }
    if (startupIssues.isNotEmpty()) {
        SettingsGroup(
            "Startup warnings",
            footer = "The app is usable, but these parts did not start. Please send these lines to t.me/EnkTel.",
        ) {
            SettingsPanel { ReportLines(startupIssues.joinToString("\n") { "• $it" }) }
        }
    }
    crash?.let { report ->
        SettingsGroup(
            "Last crash",
            footer = "Send these lines to t.me/EnkTel. The full report is also saved to " +
                (tv.enktel.app.data.diag.CrashLog.externalPath(ctx) ?: "the app's files folder") + ".",
        ) {
            SettingsPanel { ReportLines(report.lineSequence().take(14).joinToString("\n")) }
            SettingsDivider()
            SettingsRow(
                title = "Clear the crash report",
                chevron = false,
                onClick = {
                    tv.enktel.app.data.diag.CrashLog.clear(ctx)
                    crash = null
                },
            )
        }
    }
}

@Composable
private fun ReportLines(text: String) {
    Text(
        text,
        color = EnktelText,
        fontSize = 12.sp,
        lineHeight = 15.sp,
        fontFamily = FontFamily.Monospace,
    )
}
