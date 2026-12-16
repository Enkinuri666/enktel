package tv.enktel.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.data.db.Profile
import tv.enktel.app.data.repo.EpgRepository
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.LocalToaster
import tv.enktel.app.ui.components.SectionTitle
import tv.enktel.app.ui.components.TvTextField
import tv.enktel.app.ui.components.rememberScreenShape
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelSurface
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint

/**
 * EPG Finder — a diagnostic + repair surface for the TV guide.
 *
 * Two questions this screen answers that users have been asking in other
 * ways for a while:
 *
 *   1. "How many of my channels actually carry a programme guide?" The
 *      Guide screen only shows one row at a time, so a line that covers
 *      30 of 900 channels looks indistinguishable from one that covers
 *      all of them until the viewer scrolls past the first page.
 *   2. "The Panel's XMLTV is incomplete — can I add my own?" An M3U
 *      profile already has an `epgUrl` field, but there is nowhere in
 *      the app to set it after onboarding.
 *
 * Reads [EpgRepository.coverage] once per visit and once per refresh,
 * which under the hood is one Channels query + one chunked EPG window
 * query — the same calls the Guide screen already does, so there is no
 * new load against the panel or the database.
 */
@Suppress("ProduceStateDoesNotAssignValue")
@Composable
fun EpgFinderScreen(graph: AppGraph, nav: NavHostController) {
    val profile by produceState<Profile?>(initialValue = null) {
        value = try { graph.playlists.activeProfile() } catch (_: Throwable) { null }
    }
    val p = profile ?: return
    val scope = rememberCoroutineScope()
    val toaster = LocalToaster.current
    val shape = rememberScreenShape()

    var tick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var matching by remember { mutableStateOf(false) }
    var autoResult by remember { mutableStateOf<EpgRepository.AutoFillResult?>(null) }
    val coverage by produceState<EpgRepository.Coverage?>(initialValue = null, tick, p.id) {
        value = try { graph.epg.coverage(p.id) } catch (_: Throwable) { null }
    }
    // Local echo of profile.epgUrl so the field survives a recomposition
    // mid-typing. Primed from the stored value once per profile.
    var supplementalUrl by remember(p.id) { mutableStateOf(p.epgUrl) }

    // The profile as stored now. Save and Clear write the supplemental URL
    // straight to the database, so a refresh after them must not use the copy
    // this screen was opened with.
    suspend fun fresh(): Profile =
        runCatching { graph.db.profileDao().byId(p.id) }.getOrNull() ?: p

    // Community XMLTV guides to offer, this line's own country first (read from
    // its tvg-ids). Lets a thin-guide line fill its gaps in one tap instead of
    // hunting for a URL. See EpgSources.
    val noSuggestions = tv.enktel.app.data.epg.EpgSources.Suggestions(emptyList(), emptyList())
    val suggestionSet by produceState(noSuggestions, p.id) {
        value = runCatching { graph.epg.epgSourceSuggestions(p.id) }.getOrDefault(noSuggestions)
    }
    val suggestions = suggestionSet.sources
    // One tap: adopt a suggested guide as this profile's supplemental source and
    // pull it straight away, so programmes appear without a second trip to Save +
    // Refresh. Shares `busy` with Refresh so neither can run over the other.
    fun useSource(src: tv.enktel.app.data.epg.EpgSources.Source) {
        if (busy) return
        supplementalUrl = src.url
        busy = true
        scope.launch {
            runCatching {
                val updated = p.copy(epgUrl = src.url)
                graph.db.profileDao().update(updated)
                // With the match after it, so channels the new guide names but
                // the panel left without an id pick it up straight away.
                graph.epg.refreshAndAutoFix(updated)
            }.onSuccess { tick++; toaster.success("Using the ${src.label} guide.") }
                .onFailure { toaster.error("Couldn't load that guide: ${it.message ?: "unknown"}") }
            busy = false
        }
    }

    Column(
        Modifier.fillMaxSize()
            .background(tv.enktel.app.ui.theme.EnktelBg)
            .padding(horizontal = shape.padH, vertical = shape.padV),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SectionTitle("EPG Finder")
        Text(
            "Which channels have a programme guide, and how to fill in the gaps.",
            color = EnktelTextDim, fontSize = 13.sp,
        )

        val c = coverage
        Column(
            Modifier.fillMaxWidth()
                .background(EnktelSurface.copy(0.6f), RoundedCornerShape(12.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (c == null) {
                Text("Loading coverage…", color = Color.White)
            } else {
                val pct = if (c.totalChannels > 0) {
                    (c.channelsWithEpg * 100 / c.totalChannels)
                } else 0
                val pctColor = when {
                    c.totalChannels == 0 -> EnktelTextDim
                    pct >= 80 -> EnktelOk
                    pct >= 40 -> EnktelBlue
                    else -> EnktelLive
                }
                Text(
                    "${c.channelsWithEpg} / ${c.totalChannels} channels have EPG right now",
                    color = pctColor, fontSize = 15.sp, fontWeight = FontWeight.Bold,
                )
                // Hours under two days: "1 day" used to stand for anything from
                // 24 to 47 hours, which hid how short a thin panel guide is.
                // The app keeps eight days of whatever it is given, so a short
                // reach is the guide's own, and a supplemental one can extend it.
                val hoursAhead = if (c.horizonMs > 0) {
                    ((c.horizonMs - System.currentTimeMillis()) / 3_600_000L).coerceAtLeast(0)
                } else 0L
                Text(
                    when {
                        hoursAhead == 0L -> "No programmes loaded ahead yet."
                        hoursAhead < 48 -> "Guide reaches $hoursAhead hour${if (hoursAhead == 1L) "" else "s"} ahead — that is as far as this line's guide goes. A supplemental guide below can add more days."
                        else -> "Guide reaches ${hoursAhead / 24} days ahead."
                    },
                    color = EnktelTextDim, fontSize = 12.sp,
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FocusButton(
                    if (busy) "Refreshing…" else "Refresh EPG now",
                    icon = Icons.Rounded.Refresh, accent = true,
                    onClick = {
                        if (busy) return@FocusButton
                        busy = true
                        scope.launch {
                            // Refresh, then match the channels still without a
                            // guide, the same pass the background refresh runs.
                            // The stored profile, not the one this screen opened
                            // with: a supplemental URL saved since is in it.
                            runCatching { graph.epg.refreshAndAutoFix(fresh()) }
                                .onSuccess { r ->
                                    tick++
                                    toaster.success(
                                        if (r.idsFixed > 0) "EPG refreshed, ${r.idsFixed} more channels matched" else "EPG refreshed",
                                    )
                                }
                                .onFailure { toaster.error("EPG refresh failed: ${it.message ?: "unknown"}") }
                            busy = false
                        }
                    },
                )
                FocusButton(
                    "Open Guide", icon = Icons.Rounded.Search,
                    onClick = { nav.navigate("guide") },
                )
            }
            // Auto-match: fetch the guide's channel directory and give every
            // gapped channel the tvg-id whose name matches it, writing the
            // confident matches straight onto the saved playlist. Then refresh,
            // so programmes land on the ids it just assigned.
            FocusButton(
                if (matching) "Matching channels…" else "Auto-match missing EPG",
                icon = Icons.Rounded.Search,
                onClick = {
                    if (matching || busy) return@FocusButton
                    matching = true
                    scope.launch {
                        runCatching { graph.epg.autoFillEpgIds(fresh()) }
                            .onSuccess { res ->
                                autoResult = res
                                when {
                                    res.noSource -> toaster.error(
                                        "No guide to match against — add a Supplemental XMLTV URL below first.",
                                    )
                                    res.directorySize == 0 -> toaster.error(
                                        "That guide published no channel list to match against.",
                                    )
                                    res.applied > 0 -> {
                                        toaster.success(
                                            "Matched ${res.applied} channel${if (res.applied == 1) "" else "s"} — refreshing guide…",
                                        )
                                        runCatching { graph.epg.refresh(fresh()) }
                                        tick++
                                    }
                                    // Nothing changed because the gapped channels
                                    // already point at the guide's own ids — the
                                    // guide just has no programmes for them. The
                                    // fix is a richer source, not another match.
                                    res.alreadyCorrect > 0 -> toaster.info(
                                        "Those channels already use this guide's ids — it just has no programmes for them. Add a richer Supplemental XMLTV URL below.",
                                    )
                                    else -> toaster.info("No confident matches found for the gapped channels.")
                                }
                            }
                            .onFailure { toaster.error("Auto-match failed: ${it.message ?: "unknown"}") }
                        matching = false
                    }
                },
            )
            autoResult?.let { res ->
                if (!res.noSource && res.directorySize > 0) {
                    Text(
                        buildString {
                            // Every gapped channel lands in exactly one of these,
                            // so the numbers add up to the first one.
                            append("Matched ${res.applied} of ${res.scannedMissing} gapped channel")
                            append(if (res.scannedMissing == 1) "" else "s")
                            append(" against ${res.directorySize} guide channels")
                            if (res.fromSiblings > 0) {
                                append(" (${res.fromSiblings} to another feed of the same channel on this line)")
                            }
                            append(".")
                            if (res.alreadyCorrect > 0) {
                                append(" ${res.alreadyCorrect} already use this guide's ids but it has no programmes for them.")
                            }
                            if (res.loose > 0) {
                                append(" ${res.loose} had only a loose match, left alone.")
                            }
                            if (res.noMatch > 0) {
                                append(" ${res.noMatch} found no name match.")
                            }
                        },
                        color = EnktelTextDim, fontSize = 12.sp,
                    )
                }
            }
        }

        // Per-profile supplemental XMLTV URL. An Xtream line already carries
        // one via XtreamClient; an M3U profile stores its own. This is where
        // the viewer adds a community XMLTV source (e.g. iptv-org) to fill
        // in a panel whose EPG is thin.
        Column(
            Modifier.fillMaxWidth()
                .background(EnktelSurface.copy(0.6f), RoundedCornerShape(12.dp))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                "Supplemental XMLTV URL",
                color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            )
            Text(
                "Used by this profile when its panel does not carry EPG, or to top it up.",
                color = EnktelTextDim, fontSize = 12.sp,
            )
            TvTextField(
                supplementalUrl, { supplementalUrl = it }, "https://.../guide.xml.gz",
                Modifier.widthIn(max = 560.dp).fillMaxWidth(),
            )
            // One-tap community guides, this line's country first. Tapping one
            // adopts it and fetches straight away.
            if (suggestions.isNotEmpty()) {
                Text(
                    "Or pick a community guide (this line looks like: " +
                        "${suggestionSet.countries.take(3).joinToString(", ").ifBlank { suggestions.first().label }})",
                    color = EnktelTextDim, fontSize = 12.sp,
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    suggestions.take(12).forEach { src ->
                        tv.enktel.app.ui.components.GlassChip(
                            src.label,
                            selected = supplementalUrl == src.url,
                            accent = EnktelBlue,
                            onClick = { useSource(src) },
                        )
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FocusButton(
                    "Save", accent = true,
                    onClick = {
                        scope.launch {
                            runCatching {
                                graph.db.profileDao().update(p.copy(epgUrl = supplementalUrl.trim()))
                                toaster.success("Saved")
                            }.onFailure { toaster.error("Save failed: ${it.message}") }
                        }
                    },
                )
                FocusButton(
                    "Clear",
                    onClick = {
                        supplementalUrl = ""
                        scope.launch {
                            runCatching { graph.db.profileDao().update(p.copy(epgUrl = "")) }
                                .onSuccess { toaster.success("Cleared") }
                                .onFailure { toaster.error("Clear failed: ${it.message}") }
                        }
                    },
                )
            }
            Text(
                "After saving, press Refresh EPG now to fetch programmes from the new URL.",
                color = EnktelTextFaint, fontSize = 11.sp,
            )
        }

        // Channels without a programme guide right now. Rendered as a plain
        // list so a D-pad user reads it the same as everything else; a
        // repair for a specific channel means editing its epgId on the
        // panel's side, which this screen can't do — the list is the
        // diagnostic, not the fix.
        if (c != null && c.missing.isNotEmpty()) {
            Text(
                "Channels missing EPG (${c.missing.size} shown)",
                color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
            )
            LazyColumn(
                Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(c.missing, key = { it.key }) { m ->
                    Column(
                        Modifier.fillMaxWidth()
                            .background(EnktelSurface.copy(0.4f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Text(m.name, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        val reason = if (m.epgId.isBlank()) "no epg-id on channel" else "epg-id '${m.epgId}' not in guide"
                        Text(
                            "${m.categoryName.ifBlank { "Uncategorised" }}  ·  $reason",
                            color = EnktelTextDim, fontSize = 11.sp,
                        )
                    }
                }
            }
        } else if (c != null) {
            Text(
                "Every channel this line carries has EPG for the next 24 hours.",
                color = EnktelOk, fontSize = 12.sp,
            )
        }

        Spacer(Modifier.height(10.dp))
    }
}
