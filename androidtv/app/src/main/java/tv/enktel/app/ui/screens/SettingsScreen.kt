package tv.enktel.app.ui.screens

import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.SportsSoccer
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavHostController
import androidx.tv.material3.Text
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.BuildConfig
import tv.enktel.app.data.TimeFormat
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.GlassChip
import tv.enktel.app.ui.components.LocalToaster
import tv.enktel.app.ui.components.PickerMissing
import tv.enktel.app.ui.components.launchOr
import tv.enktel.app.ui.components.SectionTitle
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.components.tvRailFocus

// The settings screen itself is in SettingsRedesign.kt (EnkTel 2).

/**
 * A settings section: what it is called, what it holds, and its glyph.
 *
 * The name alone was doing all the work in an eight-item chip rail, and names
 * are a poor index — "Network" and "Playback" both plausibly hold the buffer
 * settings, "Sports & Voice" reads as two unrelated things bolted together,
 * and nothing on screen resolved either guess. The subtitle is what turns the
 * list from a set of labels into a table of contents.
 */
internal data class SettingsCategory(
    val name: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val blurb: String,
    /**
     * Extra search terms for [settingsCategoryFor]. A viewer hunting for a
     * setting knows what it does ("subtitle colour", "wifi only"), not which of
     * eight tabs it lives behind — the blurb alone is too terse to match on.
     */
    val keywords: String = "",
)

internal val SETTINGS_CATEGORIES = listOf(
    // EnkTel 2: ten pages, each about one thing. The old eight tabs mixed
    // everyday settings with power-user ones (buffer allocator chunk sizes
    // under "Playlists", decoder modes under "Recording"), and the account card,
    // the menu switch, the language picker and the diagnostics buttons sat
    // above every one of them.
    SettingsCategory("Account", Icons.Rounded.AccountCircle, "Your line, playlists and sync", "login logout connection subscription expiry playlist m3u xtream url import export refresh sync user agent film library real-debrid debrid tmdb enrich metadata"),
    SettingsCategory("Playback", Icons.Rounded.PlayCircle, "Subtitles, audio, player buffer", "subtitle caption audio language loudness dialogue boost buffer autoplay next episode skip intro pip picture in picture back button mini player dock controls hide background"),
    SettingsCategory("Live TV & guide", Icons.Rounded.LiveTv, "Stream format, guide time, EPG", "stream format hls mpeg ts epg guide offset timezone categories hide epg service xmltv"),
    SettingsCategory("Downloads & recording", Icons.Rounded.Download, "Download speed, folder, DVR", "dvr record download folder storage padding wifi only parallel"),
    SettingsCategory("Sports & voice", Icons.Rounded.SportsSoccer, "Scores, teams you follow, Hey Enki", "scores livescore thesportsdb teams follow match centre voice wake word assistant"),
    SettingsCategory("Parental", Icons.Rounded.Lock, "PIN, locked categories, kids mode", "pin lock kids mode child adult password"),
    SettingsCategory("Appearance", Icons.Rounded.Palette, "Theme, language, text size", "theme dark colour color text size scale opacity startup boot screensaver language"),
    SettingsCategory("Network", Icons.Rounded.Language, "DNS, relay, proxy, mirrors", "dns doh dns-over-https proxy relay gateway mirror vpn host backup discord companion route"),
    SettingsCategory("Advanced", Icons.Rounded.Tune, "Decoders, buffers, engine options", "decoder hardware tunneling watchdog freeze hdmi surround offload scheduling http3 cronet allocator mp4 fallback minimum tuning scrubbing"),
    SettingsCategory("Help & about", Icons.Rounded.Info, "Connection check, version, reports", "version update diagnostics panel doctor speed test system monitor support crash"),
)

internal val CATEGORIES = SETTINGS_CATEGORIES.map { it.name }

/**
 * The category whose name, blurb or keywords best matches [query], or null when
 * nothing does. Pure, so the matching is unit-testable.
 */
internal fun settingsCategoryFor(query: String): String? {
    val q = query.trim().lowercase()
    if (q.length < 2) return null
    return SETTINGS_CATEGORIES.firstOrNull { c ->
        c.name.lowercase().contains(q) ||
            c.blurb.lowercase().contains(q) ||
            c.keywords.lowercase().split(' ').any { it.startsWith(q) || q.startsWith(it) && it.length >= 3 }
    }?.name
}


/**
 * The User-Agent a single provider is served with.
 *
 * A panel that answers 403 to a request carrying valid credentials is
 * filtering on agent rather than rejecting the login, and changing it is the
 * highest-yield fix there is. Until now the only way to reach that was for the
 * Panel Doctor to happen to suggest it, and the value it set was global — so a
 * viewer with two lines had one provider's workaround applied to both.
 *
 * Presented as suggestions rather than a text field on purpose. These strings
 * are long and unforgiving: a User-Agent with one character wrong does not
 * fail loudly, it just carries on getting 403 while looking correct on screen.
 * Picking from a list of known-good values is most of what makes this usable
 * from a sofa with a remote.
 */
@Composable
internal fun ProviderUserAgent(
    graph: AppGraph,
    profile: tv.enktel.app.data.db.Profile,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    var open by remember(profile.id) { mutableStateOf(false) }
    val current = profile.userAgent
    val chosen = tv.enktel.app.data.net.UserAgents.suggestionFor(current)
    val summary = when {
        current.isBlank() -> "App default"
        chosen != null -> chosen.label
        else -> "Custom"
    }

    FocusButton(
        "🕶  User-Agent: $summary",
        accent = current.isNotBlank(),
        onClick = { open = !open },
    )
    if (!open) {
        // Say which way round it is even when collapsed. "Set to Smart TV" and
        // "set to Smart TV by the global override rather than by this
        // provider" are different facts, and only the second explains why
        // changing this row can appear to do nothing.
        if (current.isBlank()) {
            Text(
                "Sent as the app default unless a global override is set. Open to change it for this provider only.",
                color = EnktelTextFaint, fontSize = 12.sp,
            )
        }
        return
    }

    Text(
        "Sent with every request to this provider. Change it when a line answers 403 " +
            "with credentials that are otherwise fine — that is agent filtering, not a bad password.",
        color = EnktelTextDim, fontSize = 13.sp,
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        tv.enktel.app.data.net.UserAgents.SUGGESTIONS.forEach { s ->
            val selected = current == s.value
            FocusButton(
                (if (selected) "✓ " else "") + s.label,
                accent = selected,
                onClick = { scope.launch { graph.playlists.setUserAgent(profile, s.value) } },
            )
            Text(s.hint, color = EnktelTextFaint, fontSize = 12.sp)
        }
        FocusButton(
            (if (current.isBlank()) "✓ " else "") + "App default",
            accent = current.isBlank(),
            onClick = { scope.launch { graph.playlists.setUserAgent(profile, "") } },
        )
        Text(
            "Clears the provider's own agent. The global override, if any, applies instead.",
            color = EnktelTextFaint, fontSize = 12.sp,
        )
    }
    if (current.isNotBlank() && chosen == null) {
        Text("Currently: $current", color = EnktelTextDim, fontSize = 12.sp)
    }
    Text(
        "Changing this takes effect on the next request — no re-sync needed. " +
            "If it makes no difference, run Diagnostics: the Panel Doctor reports what the panel " +
            "actually answered for each agent it tried.",
        color = EnktelTextFaint, fontSize = 12.sp,
    )
}

/**
 * The on-demand playlist this profile syncs films from.
 *
 * [tv.enktel.app.data.db.Profile.vodUrl] arrived with the seeded free tier and
 * nothing but the seed could set it, so a viewer with a film library of their
 * own had no way to add one short of a rebuild.
 *
 * Deliberately not the same field as the profile's M3U URL. That one is the
 * channel lineup; a catalogue of films entered there is read as a thousand
 * channels, which is the mistake this row exists to make unnecessary.
 */
@Composable
internal fun FilmLibrary(
    graph: AppGraph,
    profile: tv.enktel.app.data.db.Profile,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    var open by remember(profile.id) { mutableStateOf(false) }
    // Re-keyed on the stored value so the box shows what was actually saved
    // after a normalise — a typed `example.com/f.m3u` comes back with its
    // scheme, and silently displaying the raw text would hide that.
    var draft by remember(profile.id, profile.vodUrl) { mutableStateOf(profile.vodUrl) }
    var note by remember(profile.id) { mutableStateOf("") }
    val current = profile.vodUrl

    FocusButton(
        "🎞  Film library: " + if (current.isBlank()) "None" else "On",
        accent = current.isNotBlank(),
        onClick = { open = !open },
    )
    if (!open) return

    Text(
        "An on-demand M3U. Its titles are synced into Movies rather than into the channel " +
            "list, and they sit alongside this profile's own catalogue rather than replacing it.",
        color = EnktelTextDim, fontSize = 13.sp,
    )
    tv.enktel.app.ui.components.TvTextField(draft, { draft = it }, "Film library M3U URL")
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FocusButton("Save", accent = true, onClick = {
            scope.launch {
                val stored = graph.playlists.setVodUrl(profile, draft)
                note = when {
                    stored.isNotBlank() -> "Saved. Sync this playlist to pull the titles in."
                    draft.isBlank() -> "Film library cleared."
                    // Blank back from a non-blank entry means it was not a URL.
                    // Saying so beats a silent no-op the viewer reads as a bug.
                    else -> "That did not look like a URL, so nothing was saved."
                }
            }
        })
        if (current.isNotBlank()) {
            FocusButton("Clear", onClick = {
                scope.launch {
                    graph.playlists.setVodUrl(profile, "")
                    draft = ""
                    note = "Film library cleared."
                }
            })
        }
    }
    if (note.isNotBlank()) Text(note, color = EnktelTextDim, fontSize = 12.sp)
}

/**
 * The viewer's Real-Debrid account.
 *
 * Real-Debrid is a subscription the viewer holds. Given their token it turns a
 * link they already have into a direct one and lists what is already in their
 * account, which is what this row sets up and checks. There is deliberately no
 * search: this is a client for an account, not a way to go looking for things
 * to put in it.
 *
 * The token is theirs and personal, so it is never shown back in full once
 * stored — a television is the one screen most likely to have someone else in
 * the room, and a credential that can be read off it from the sofa is a
 * credential that has been shared.
 */
@Composable
internal fun RealDebridSection(
    graph: AppGraph,
    scope: kotlinx.coroutines.CoroutineScope,
    nav: NavHostController,
) {
    val stored by graph.settings.realDebridToken.collectAsStateWithLifecycle(initialValue = "")
    var open by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf("") }
    var status by remember(stored) { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    SettingsGroupTitle("Real-Debrid")
    FocusButton(
        "🔗  Real-Debrid: " + if (stored.isBlank()) "Not connected" else "Connected",
        accent = stored.isNotBlank(),
        onClick = { open = !open },
    )
    if (!open) return

    Text(
        "Paste the API token from real-debrid.com/apitoken. It stays on this device and is " +
            "only sent to Real-Debrid. Used to play links you already have and what is already " +
            "in your account.",
        color = EnktelTextDim, fontSize = 13.sp,
    )
    // Never prefilled with the stored value: see the note above.
    tv.enktel.app.ui.components.TvTextField(
        draft, { draft = it }, "API token", password = true,
    )
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FocusButton(if (busy) "Checking…" else "Save & check", accent = true, onClick = onClick@{
            if (busy) return@onClick
            busy = true
            status = ""
            scope.launch {
                val savedToken = graph.settings.setRealDebridToken(draft)
                if (savedToken.isBlank()) {
                    // Blank back from a non-blank paste means it was not a
                    // token. Saying so beats a silent no-op, and beats a
                    // 401 later that reads as an account problem.
                    status = if (draft.isBlank()) "Token cleared." else
                        "That does not look like a Real-Debrid token."
                    busy = false
                    return@launch
                }
                draft = ""
                status = graph.realDebrid().account().fold(
                    onSuccess = { a ->
                        tv.enktel.app.data.debrid.RealDebrid.accountLine(
                            a.username, a.type, a.expiration,
                            tv.enktel.app.data.repo.EnktelFeed.todayEpochDay(),
                        )
                    },
                    onFailure = { it.message ?: "Could not reach Real-Debrid." },
                )
                busy = false
            }
        })
        if (stored.isNotBlank()) {
            FocusButton("Check account", onClick = onClick@{
                if (busy) return@onClick
                busy = true
                scope.launch {
                    status = graph.realDebrid().account().fold(
                        onSuccess = { a ->
                            tv.enktel.app.data.debrid.RealDebrid.accountLine(
                                a.username, a.type, a.expiration,
                                tv.enktel.app.data.repo.EnktelFeed.todayEpochDay(),
                            )
                        },
                        onFailure = { it.message ?: "Could not reach Real-Debrid." },
                    )
                    busy = false
                }
            })
            FocusButton("Browse my Real-Debrid", icon = Icons.Rounded.Folder, accent = true, onClick = { nav.navigate("debrid") })
            FocusButton("Disconnect", onClick = {
                scope.launch {
                    graph.settings.setRealDebridToken("")
                    draft = ""
                    status = "Disconnected."
                }
            })
        }
    }
    if (status.isNotBlank()) Text(status, color = EnktelTextDim, fontSize = 13.sp)
}

/**
 * Which language the app draws itself in.
 *
 * Three choices rather than two, and "Follow this device" is the default: a
 * phone already set to Hrvatski should not need anyone to find this screen,
 * and most of the people this setting exists for are exactly the ones least
 * likely to go looking for it. Choosing a language explicitly pins it, so a
 * household sharing a television set to English can still watch in
 * Srpskohrvatski without changing the television.
 *
 * The note underneath is not filler. Channel names, film titles and the TV
 * guide all arrive from the provider and cannot be translated by anything in
 * this app; without saying so, switching the language and finding half the
 * screen unchanged reads as the setting being broken. It also admits that the
 * deeper screens are still English rather than letting that be discovered.
 */
@Composable
internal fun LanguagePicker(graph: AppGraph, scope: kotlinx.coroutines.CoroutineScope) {
    val t = tv.enktel.app.i18n.LocalStrings.current
    val setting by graph.settings.language
        .collectAsStateWithLifecycle(initialValue = tv.enktel.app.i18n.Lang.SYSTEM)

    Text(t.language, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
    androidx.compose.foundation.layout.FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Each option is written in its own language, never translated. A
        // picker that renders "Serbo-Croatian" while the app is in English,
        // and "Engleski" once you have switched, is unreadable precisely to
        // the person who picked the wrong one and wants back.
        GlassChip(
            t.languageFollowDevice,
            selected = setting == tv.enktel.app.i18n.Lang.SYSTEM,
            onClick = { scope.launch { graph.settings.setLanguage(tv.enktel.app.i18n.Lang.SYSTEM) } },
        )
        tv.enktel.app.i18n.AllStrings.forEach { lang ->
            GlassChip(
                lang.endonym,
                selected = setting == lang.id,
                onClick = { scope.launch { graph.settings.setLanguage(lang.id) } },
            )
        }
    }
    Text(t.languageNote, color = EnktelTextDim, fontSize = 13.sp)
}


/**
 * The heading over a group of settings.
 *
 * These were eleven lines of dim 12 sp capitals — "VOD / LIVE BUFFER TUNING" —
 * the same weight and colour as the hint text around them, so a page of
 * settings read as one undivided column. The shared section heading, with air
 * above it, is what makes a group a group.
 */
@Composable
internal fun SettingsGroupTitle(text: String) {
    tv.enktel.app.ui.components.SectionHeader(
        title = text,
        modifier = androidx.compose.ui.Modifier.padding(top = 14.dp, bottom = 2.dp),
    )
}
