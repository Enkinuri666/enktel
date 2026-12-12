package tv.enktel.app.ui.guide

import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.FiberManualRecord
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.focus.focusRequester
import tv.enktel.app.ui.components.modalFocusTrap
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.compose.ContentFrame
import androidx.media3.ui.compose.SURFACE_TYPE_TEXTURE_VIEW
import androidx.navigation.NavHostController
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.data.TimeFormat
import tv.enktel.app.data.db.Channel
import tv.enktel.app.data.db.EpgProgram
import tv.enktel.app.data.db.Profile
import tv.enktel.app.data.repo.ChannelFilters
import tv.enktel.app.data.xtream.XtreamClient
import tv.enktel.app.dvr.MatchReminderScheduler
import tv.enktel.app.dvr.RecordScheduler
import tv.enktel.app.ui.components.Badge
import tv.enktel.app.ui.components.CenterMessage
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.LocalToaster
import tv.enktel.app.ui.components.SectionTitle
import tv.enktel.app.ui.components.tapClick
import tv.enktel.app.ui.theme.EnktelBlue
import tv.enktel.app.ui.theme.EnktelBrandGradient
import tv.enktel.app.ui.theme.EnktelGenre
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelSurface
import tv.enktel.app.ui.theme.EnktelSurfaceHigh
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.vodPlayerRoute
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import tv.enktel.app.ui.components.tvRailFocus

private val HOUR = 3_600_000L
private val DP_PER_HOUR = 220.dp

/** How far in from the left edge of the timeline "now" is parked. */
private const val GUIDE_NOW_LEAD_DP = 150f

/**
 * Where to scroll the timeline so that [nowMs] sits [GUIDE_NOW_LEAD_DP] in
 * from its left edge, in the pixels `ScrollState.scrollTo` takes.
 *
 * ## The bug this replaces
 *
 * The grid is laid out at 220 **dp** an hour. The scroll was computed as
 * `hours * 220 - 300` and handed straight to `scrollTo`, which takes
 * **pixels** — so the sum was only right on a screen where one dp is one
 * pixel, and no device this app runs on is one.
 *
 * On a 1080p television a dp is two pixels, so the guide scrolled half as far
 * as it meant to: opened at four in the afternoon it showed eight in the
 * morning, with "now" eight hours off the right-hand edge. On a 4K panel it
 * scrolled a third of the way. And the NOW button — the control that exists
 * to fix exactly this — called the same function and landed in the same
 * wrong place, which is why pressing it appeared to do nothing useful.
 *
 * Pure, and outside the composable, so the arithmetic can be tested at the
 * densities it actually has to work at.
 */
internal fun guideScrollPx(nowMs: Long, dayStartMs: Long, density: Float): Int {
    val hours = (nowMs - dayStartMs).toFloat() / HOUR
    val dp = DP_PER_HOUR.value * hours - GUIDE_NOW_LEAD_DP
    return (dp * density).toInt().coerceAtLeast(0)
}

/**
 * What the dock describes before the viewer has moved anywhere.
 *
 * It described nothing: a black box saying "Nothing playing" beside one line
 * of instructions, in a band a fifth of the screen tall, until focus happened
 * to land on a programme. The guide is opened to find out what is on, so it
 * opens on the answer — whatever is airing now on the channel being watched,
 * or failing that on the first channel that has a programme airing.
 */
internal fun guideDefaultHighlight(
    channels: List<Channel>,
    programs: Map<String, List<EpgProgram>>,
    nowMs: Long,
    playingKey: String?,
): Pair<Channel, EpgProgram>? {
    fun airing(ch: Channel): EpgProgram? =
        programs[ch.epgId]?.firstOrNull { it.startMs <= nowMs && it.endMs > nowMs }
    val playing = playingKey?.let { key -> channels.firstOrNull { it.key == key } }
    playing?.let { ch -> airing(ch)?.let { return ch to it } }
    for (ch in channels) airing(ch)?.let { return ch to it }
    return null
}

/** Where [nowMs] is drawn on the timeline, in pixels from its start. */
internal fun guideNowPx(nowMs: Long, dayStartMs: Long, density: Float): Float =
    DP_PER_HOUR.value * ((nowMs - dayStartMs).toFloat() / HOUR) * density

/**
 * A faint genre wash behind each programme cell.
 *
 * The grid was one flat surface colour for every cell, so a wall of a hundred
 * programmes carried no information until you read each title. A tint lets the
 * eye find the sport or the film before the text resolves — and at these
 * alphas it stays subordinate to the live/past/future states, which are what
 * actually matter.
 *
 * Derived from the *channel's* category, not the programme's: EpgProgram has no
 * category column, and adding one means an XMLTV parser change plus a schema
 * migration. The channel group is a decent proxy on an IPTV line — a channel in
 * "Sports" is showing sport — and it is available today with no migration. If
 * per-programme genres are wanted later, this function is where they plug in.
 *
 * Anything unrecognised gets no tint at all, rather than a wrong one.
 */
internal fun genreTint(category: String): Color? = EnktelGenre.genreTintFor(category)

@Composable
fun GuideScreen(graph: AppGraph, nav: NavHostController) {
    // Narrow phone viewport (Galaxy S25 Ultra portrait, standard 6" phones): a
    // seven-day multi-column grid is unusable at that width.  Bounce to a
    // single-channel vertical timeline so scrolling stays 1-dimensional.
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val isNarrow = shape.narrow
    if (isNarrow) {
        MobileGuideScreen(graph, nav)
        return
    }
    // Broadcast packs the grid tighter: shorter rows, so a television shows two or three more channels at once
    // without any text getting smaller. Every other look keeps its spacing.
    val dense = tv.enktel.app.ui.theme.EnktelSolid
    val rowHeight = if (dense) 50.dp else 56.dp
    // The column keeps its width: at 184 dp every "AU | Channel 7 HD" wrapped
    // onto a second line, which cost more than the 26 dp gained.
    val channelWidth = 210.dp
    // Channel column plus the 6 dp gap before the programmes: where the
    // timeline and the "now" line are anchored.
    val gridLead = channelWidth + 6.dp
    val cellPadV = if (dense) 4.dp else 6.dp
    val titleLine = if (dense) 17.sp else androidx.compose.ui.unit.TextUnit.Unspecified
    val timeLine = if (dense) 15.sp else androidx.compose.ui.unit.TextUnit.Unspecified
    val profile by produceState<Profile?>(initialValue = null) { value = graph.playlists.activeProfile() }
    val p = profile ?: return
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    val toaster = LocalToaster.current

    val channels0 by remember(p.id) { graph.content.channels(p.id) }.collectAsStateWithLifecycle(initialValue = emptyList())
    // Category filter — a line usually carries hundreds of channels and the
    // Guide is unreadable at that scale. A chip row lets the viewer narrow
    // to Sport, Movies, News, etc., without leaving the screen. Empty means
    // "All", which is the default and the cheapest render.
    var categoryFilter by remember { mutableStateOf("") }
    val channels = remember(channels0, categoryFilter) {
        if (categoryFilter.isBlank()) channels0
        else channels0.filter { it.categoryName.equals(categoryFilter, ignoreCase = true) }
    }
    // Which categories the line actually carries, sorted by how many
    // channels sit under each. Capped so a line with sixty niche categories
    // doesn't paint a scroll bar's worth of chips.
    val categoryChips = remember(channels0) {
        channels0.asSequence()
            .map { it.categoryName }
            .filter { it.isNotBlank() }
            .groupingBy { it }.eachCount()
            .entries.sortedByDescending { it.value }
            .take(12)
            .map { it.key }
    }
    var dayOffset by remember { mutableIntStateOf(0) }
    var programs by remember { mutableStateOf<Map<String, List<EpgProgram>>>(emptyMap()) }
    var selected by remember { mutableStateOf<Pair<Channel, EpgProgram>?>(null) }
    // Reminders the viewer has set, so the dialog's bell reads as on/off and a
    // second press clears instead of stacking a duplicate — the same source the
    // sports hub uses.
    val openedAt = remember { System.currentTimeMillis() }
    val reminders by remember(openedAt) { graph.db.sportsDao().upcomingReminders(openedAt) }
        .collectAsStateWithLifecycle(initialValue = emptyList())
    val remindedKeys = remember(reminders) { reminders.mapTo(HashSet()) { it.key } }
    // What the dock above the grid is describing. Driven by *focus*, not by
    // clicking: on a D-pad the highlight is the cursor, so the detail panel
    // should follow it as you travel. Clicking still opens the full dialog.
    var highlighted by remember { mutableStateOf<Pair<Channel, EpgProgram>?>(null) }

    val dayStart = remember(dayOffset) {
        Calendar.getInstance().apply {
            add(Calendar.DAY_OF_YEAR, dayOffset)
            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }
    val dayEnd = dayStart + 24 * HOUR

    LaunchedEffect(channels, dayOffset) {
        if (channels.isEmpty()) return@LaunchedEffect
        // Off the main thread: a day of programmes for every channel is
        // shifted and grouped after the query, and on a big line that froze
        // the guide for a moment as it opened.
        programs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            graph.epg.window(p.id, channels.map { it.epgId }.filter { it.isNotBlank() }.distinct(), dayStart, dayEnd)
        }
    }

    val hScroll = rememberScrollState()
    // Observable read, so the day chips re-label if the device language changes.
    val dayLocale = TimeFormat.currentLocale()
    // Live clock — updates once a minute so the NOW marker on the timeline stays
    // accurate without spinning up a per-second recomposition.
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            // Under thermal load, stretch the guide's now-tick refresh so
            // recomposition of the timeline doesn't add to CPU pressure.
            val mult = tv.enktel.app.data.net.ThermalGuard.level.value.pollIntervalMultiplier
            val wait = (60_000L * mult).toLong().coerceAtMost(600_000L)
            kotlinx.coroutines.delay(wait)
        }
    }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    suspend fun scrollToNow() {
        hScroll.scrollTo(guideScrollPx(now, dayStart, density))
    }
    LaunchedEffect(dayOffset, channels.isEmpty()) {
        if (dayOffset == 0) scrollToNow() else hScroll.scrollTo(0)
    }

    Column(Modifier.fillMaxSize().padding(top = shape.padV)) {
        Row(
            Modifier.padding(horizontal = shape.padH),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            SectionTitle("EPG")
            Spacer(Modifier.weight(1f))
            tv.enktel.app.ui.components.FocusIconButton(
                androidx.compose.material.icons.Icons.Rounded.ChevronLeft, "Previous day",
                onClick = { dayOffset-- },
            )
            Text(
                TimeFormat.format("EEEE d MMMM", dayStart),
                color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold,
            )
            // A chevron, not a play triangle: this moves a day forward, and
            // "▶" beside a programme guide says "start playing".
            tv.enktel.app.ui.components.FocusIconButton(
                androidx.compose.material.icons.Icons.Rounded.ChevronRight, "Next day",
                onClick = { dayOffset++ },
            )
            Spacer(Modifier.width(6.dp))
            // Snap-back to right now. If you're on a different day it jumps you back
            // to today first. Coloured accent so it's the "safe home" like on an STB.
            FocusButton(
                "⏱  NOW",
                accent = true,
                onClick = { dayOffset = 0; scope.launch { scrollToNow() } },
            )
            // "Tonight" — jump to today 20:00, which is when prime-time
            // programming lands on most lines. A viewer opening the Guide
            // after dinner is usually asking that question, and reaching
            // 20:00 from NOW on a late-afternoon open took a lot of
            // horizontal scrolling.
            FocusButton(
                "Tonight",
                onClick = {
                    dayOffset = 0
                    scope.launch {
                        val todayStart = Calendar.getInstance().apply {
                            set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
                            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                        }.timeInMillis
                        val eveningMs = todayStart + 20L * HOUR
                        hScroll.scrollTo(guideScrollPx(eveningMs, todayStart, density))
                    }
                },
            )
        }
        Spacer(Modifier.height(shape.headerGap))
        // The dock: a live preview and the highlighted programme's detail,
        // above the grid. Without it the guide is a wall of two-line blocks
        // and the only way to read a synopsis is to open a dialog, which
        // means losing your place in the grid to find out whether a
        // programme is worth stopping on.
        if (channels.isNotEmpty()) GuideDock(
            graph = graph,
            // Passed as a lambda so only the dock reads it. Read here, every
            // focus move in the grid recomposed the whole guide.
            highlighted = { highlighted },
            opening = { playingKey -> guideDefaultHighlight(channels, programs, now, playingKey) },
            openingKey = Triple(channels, programs, now),
            playlistName = p.name,
            profileId = p.id,
            onOpen = { c, pr -> selected = c to pr },
            onWatchVod = { route -> nav.navigate(route) },
            modifier = Modifier.padding(horizontal = shape.padH),
        )
        Spacer(Modifier.height(14.dp))

        // Quick-jump chip strip: Today, +1, +2, ... makes navigating a week's worth of EPG
        // a single click instead of six D-pad presses.
        androidx.compose.foundation.lazy.LazyRow(
            modifier = Modifier.tvRailFocus(),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = shape.padH),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // Backward chips for catch-up: -2 and -1 (Yesterday). The dock's
            // dialog gates catch-up playback per-programme (CatchupUrls
            // checks the per-channel window), so the chips always show; a
            // past programme on a channel without catch-up just opens the
            // programme detail dialog without a Catch-Up button, same as
            // today's behaviour.
            items(listOf(-2, -1)) { d ->
                val label = if (d == -1) "Yesterday" else TimeFormat.format(
                    "EEE d", System.currentTimeMillis() + d * 86_400_000L, dayLocale,
                )
                tv.enktel.app.ui.components.GlassChip(
                    label, selected = dayOffset == d, onClick = { dayOffset = d },
                )
            }
            item {
                tv.enktel.app.ui.components.GlassChip(
                    "Today", selected = dayOffset == 0, onClick = { dayOffset = 0 },
                )
            }
            items((1..6).toList()) { d ->
                val label = TimeFormat.format(
                    "EEE d", System.currentTimeMillis() + d * 86_400_000L, dayLocale,
                )
                tv.enktel.app.ui.components.GlassChip(
                    label, selected = dayOffset == d, onClick = { dayOffset = d },
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        if (channels.isEmpty()) {
            CenterMessage("No channels yet — add a playlist in Settings.", icon = androidx.compose.material.icons.Icons.Rounded.LiveTv)
            return
        }

        // v1.89 layout: categories as a column down the left of the grid,
        // the way the redesign has it, instead of a chip strip above it.
        Row(Modifier.fillMaxSize()) {
        if (categoryChips.isNotEmpty()) {
            GuideCategoryColumn(
                categories = categoryChips,
                selected = categoryFilter,
                onSelect = { categoryFilter = it },
                modifier = Modifier.padding(start = shape.padH, end = 12.dp).width(170.dp).fillMaxHeight(),
            )
        }
        Column(Modifier.weight(1f).fillMaxHeight()) {
        // Timeline header with a live NOW marker: red vertical line at current time
        // if we're viewing today. Scrolls with hScroll so it always aligns.
        val nowOffsetDp = if (dayOffset == 0 && now in dayStart..dayEnd) {
            (DP_PER_HOUR.value * ((now - dayStart).toFloat() / HOUR)).dp
        } else null
        Row(Modifier.fillMaxWidth()) {
            Spacer(Modifier.width(gridLead))
            Box {
                Row(Modifier.horizontalScroll(hScroll, enabled = false)) {
                    repeat(24) { h ->
                        Box(Modifier.width(DP_PER_HOUR).height(24.dp)) {
                            Text(
                                String.format(Locale.US, "%02d:00", h),
                                color = EnktelTextDim, fontSize = 11.sp,
                                modifier = Modifier.padding(start = 4.dp),
                            )
                        }
                    }
                }
                nowOffsetDp?.let { off ->
                    Box(
                        Modifier
                            .horizontalScroll(hScroll, enabled = false)
                            .width(off + 8.dp)
                            .height(24.dp),
                        contentAlignment = Alignment.CenterEnd,
                    ) {
                        Text(
                            "NOW",
                            color = EnktelBlue, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(end = 0.dp),
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))

        // Grid + full-height "now" vertical line.
        //
        // The timeline header above already draws a short red dash at the
        // current time. Extending it into a full-height line across the grid
        // tells the viewer at a glance which programme on every channel is
        // the one playing right now — the question most people have when
        // they open the Guide. The overlay shares the same horizontal scroll
        // state as the rows, so a scroll of the grid carries the line with
        // it; the channel column plus its gap (gridLead) is a fixed anchor, and
        // the line is positioned at gridLead + nowOffset relative to the scroll
        // viewport. A 1-dp inset keeps the 2-dp line centred on the moment.
        Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 24.dp)) {
            items(channels, key = { it.key }) { ch ->
                Row(Modifier.fillMaxWidth().height(rowHeight).padding(vertical = 2.dp)) {
                    Surface(
                        onClick = { nav.navigate("live?ch=${ch.key}") },
                        modifier = Modifier.width(channelWidth).fillMaxSize()
                            // Landing on the channel name should describe what
                            // is on it right now, not leave the dock showing
                            // whatever row you came from.
                            .onFocusChanged { f ->
                                if (f.isFocused) {
                                    val nowProg = programs[ch.epgId].orEmpty()
                                        .firstOrNull { it.startMs <= now && it.endMs > now }
                                    if (nowProg != null) highlighted = ch to nowProg
                                }
                            }
                            .tapClick { nav.navigate("live?ch=${ch.key}") },
                        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
                        colors = ClickableSurfaceDefaults.colors(
                            containerColor = EnktelSurface,
                            focusedContainerColor = EnktelBlue,
                            focusedContentColor = tv.enktel.app.ui.theme.EnktelOnPrimary,
                            contentColor = tv.enktel.app.ui.theme.EnktelText,
                        ),
                        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
                    ) {
                        Row(Modifier.padding(horizontal = 10.dp).fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                Modifier.size(34.dp).clip(RoundedCornerShape(8.dp))
                                    .background(EnktelSurfaceHigh),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (ch.logo.isNotBlank()) {
                                    AsyncImage(model = ch.logo, contentDescription = null, modifier = Modifier.fillMaxSize().padding(2.dp))
                                } else {
                                    tv.enktel.app.ui.components.Monogram(ch.name)
                                }
                            }
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                // The channel number was nowhere in the guide,
                                // so the one identifier people actually navigate
                                // by — and type on the remote — was missing from
                                // the screen built for navigating.
                                if (ch.num > 0) {
                                    Text(
                                        "${ch.num}", fontSize = 11.sp, fontWeight = FontWeight.Black,
                                        color = EnktelBlue, letterSpacing = 0.6.sp,
                                    )
                                }
                                Text(
                                    ch.name, fontSize = 14.sp, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                                    lineHeight = 16.sp,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(6.dp))
                    Row(Modifier.horizontalScroll(hScroll, enabled = true).fillMaxSize()) {
                        val progs = programs[ch.epgId].orEmpty()
                        if (progs.isEmpty()) {
                            Box(
                                Modifier.width(DP_PER_HOUR * 24).fillMaxSize()
                                    .padding(end = 2.dp)
                                    .background(EnktelSurface.copy(0.4f), RoundedCornerShape(8.dp)),
                                contentAlignment = Alignment.CenterStart,
                            ) {
                                Text("  No guide data", color = EnktelTextDim.copy(0.6f), fontSize = 11.sp)
                            }
                        } else {
                            var cursor = dayStart
                            progs.forEach { prog ->
                                val start = prog.startMs.coerceAtLeast(dayStart)
                                val end = prog.endMs.coerceAtMost(dayEnd)
                                if (end <= start) return@forEach
                                if (start > cursor) {
                                    Spacer(Modifier.width(DP_PER_HOUR * ((start - cursor).toFloat() / HOUR)))
                                }
                                val w = DP_PER_HOUR * ((end - start).toFloat() / HOUR)
                                val isNow = prog.startMs <= now && prog.endMs > now
                                // Three states, not two.
                                //
                                // The grid drew everything the same except for
                                // a tint on the live cell, so a programme that
                                // finished four hours ago was as visually loud
                                // as one starting next — the eye had nothing to
                                // anchor to and the whole grid read as an
                                // undifferentiated wall of grey rectangles.
                                val isPast = prog.endMs <= now
                                Surface(
                                    onClick = { selected = ch to prog },
                                    modifier = Modifier.width(w - 3.dp).fillMaxSize().padding(end = 3.dp)
                                        .onFocusChanged { if (it.isFocused) highlighted = ch to prog }
                                        .tapClick { selected = ch to prog },
                                    shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(8.dp)),
                                    colors = ClickableSurfaceDefaults.colors(
                                        containerColor = when {
                                            isNow -> EnktelBlue.copy(0.30f)
                                            isPast -> EnktelSurface.copy(0.55f)
                                            // A whole grid of one surface colour
                                            // carried no information until you
                                            // read every title. The wash is
                                            // deliberately faint: it must stay
                                            // subordinate to live/past/future,
                                            // which are the states that matter.
                                            else -> genreTint(ch.categoryName)
                                                ?.copy(alpha = 0.13f)
                                                ?: EnktelSurfaceHigh
                                        },
                                        focusedContainerColor = EnktelBlue,
                                        focusedContentColor = tv.enktel.app.ui.theme.EnktelOnPrimary,
                                        contentColor = if (isPast) EnktelTextDim else tv.enktel.app.ui.theme.EnktelText,
                                    ),
                                    // Full-width-ish cells have nowhere to grow;
                                    // scaling one inside a tight grid overlaps
                                    // its neighbours. Focus is the fill.
                                    scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
                                ) {
                                    Box(Modifier.fillMaxSize()) {
                                    Row(Modifier.fillMaxSize()) {
                                        // Live marker on the leading edge, so
                                        // "what's on now" is findable by shape
                                        // rather than by reading every cell.
                                        if (isNow) {
                                            Box(
                                                Modifier
                                                    .width(3.dp)
                                                    .fillMaxHeight()
                                                    .background(EnktelLive),
                                            )
                                        }
                                        Column(
                                            Modifier.padding(
                                                start = if (isNow) 7.dp else 9.dp,
                                                end = 6.dp, top = cellPadV, bottom = cellPadV,
                                            ),
                                        ) {
                                            Text(
                                                // 14 sp, not 12. A viewer is
                                                // three metres away; 12 sp on a
                                                // 540 dp-tall layout is about
                                                // 8 pt at that distance, and
                                                // washes out entirely on the
                                                // cheaper panels this runs on.
                                                prog.title, fontSize = 14.sp, maxLines = 1,
                                                lineHeight = titleLine,
                                                overflow = TextOverflow.Ellipsis,
                                                fontWeight = if (isNow) FontWeight.Bold else FontWeight.Medium,
                                            )
                                            // A 15-minute programme is ~55 dp
                                            // wide. Both lines used to render
                                            // regardless, so short cells showed
                                            // two clipped fragments stacked on
                                            // each other and read as noise.
                                            if (w >= 96.dp) {
                                                Spacer(Modifier.height(2.dp))
                                                Text(
                                                    "${TimeFormat.format("HH:mm", prog.startMs)} – ${TimeFormat.format("HH:mm", prog.endMs)}",
                                                    fontSize = 12.sp,
                                                    lineHeight = timeLine,
                                                    color = if (isPast) EnktelTextFaint else EnktelTextDim,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    }
                                    // How far through the airing programme we
                                    // are: a brand-gradient line along the foot
                                    // of the live cell, so the grid shows time
                                    // passing, not just which cell is on.
                                    if (isNow) {
                                        val frac = ((now - prog.startMs).toFloat() /
                                            (prog.endMs - prog.startMs).coerceAtLeast(1))
                                            .coerceIn(0f, 1f)
                                        Box(
                                            Modifier
                                                .align(Alignment.BottomStart)
                                                .fillMaxWidth(frac)
                                                .height(3.dp)
                                                .background(Brush.horizontalGradient(EnktelBrandGradient)),
                                        )
                                    }
                                    }
                                }
                                cursor = end
                            }
                        }
                    }
                }
            }
        }
        nowOffsetDp?.let { off ->
            Row(
                Modifier
                    .matchParentSize()
                    .horizontalScroll(hScroll, enabled = false),
                verticalAlignment = Alignment.Top,
            ) {
                Spacer(Modifier.width(gridLead + off - 1.dp))
                Box(
                    Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .background(EnktelBlue.copy(alpha = 0.85f)),
                )
            }
        }
        }
        }
        }
    }

    selected?.let { (ch, prog) ->
        ProgramDialog(
            channel = ch, prog = prog, profile = p,
            onWatchLive = { selected = null; nav.navigate("live?ch=${ch.key}") },
            onCatchup = {
                selected = null
                // Was a single guessed Xtream timeshift URL — the last copy of
                // the bug fixed everywhere else. Goes through the resolver now,
                // which walks the shapes the panel might serve and says so when
                // none of them answer.
                scope.launch {
                    val url = tv.enktel.app.data.catchup.CatchupUrls.resolve(
                        graph.http, p, ch, prog.startMs, prog.endMs,
                    )
                    if (url == null) {
                        toaster.error("The provider has no recording of that programme")
                    } else {
                        nav.navigate(vodPlayerRoute(url, "${ch.name} · ${prog.title}"))
                    }
                }
            },
            onRecord = {
                selected = null
                scope.launch {
                    // Said out loud, and guarded. This used to schedule in
                    // silence — the dialog closed and nothing confirmed that
                    // anything had happened — and an exception from the
                    // database or the scheduler ended the app from here.
                    try {
                        val url = if (p.kind == "m3u") ch.url else XtreamClient.liveUrl(p, ch.streamId, hls = false)
                        RecordScheduler.schedule(context, p.id, prog.title, ch.name, url, prog.startMs, prog.endMs, channelLogo = ch.logo)
                        toaster.success(RecordScheduler.scheduledMessage(context))
                    } catch (ce: kotlinx.coroutines.CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        toaster.error(e.message ?: "Couldn't schedule that recording")
                    }
                }
            },
            reminded = MatchReminderScheduler.keyFor(ch.key, prog.startMs) in remindedKeys,
            onRemind = {
                val wasReminded = MatchReminderScheduler.keyFor(ch.key, prog.startMs) in remindedKeys
                selected = null
                scope.launch {
                    val key = MatchReminderScheduler.keyFor(ch.key, prog.startMs)
                    try {
                        if (wasReminded) {
                            MatchReminderScheduler.cancel(context, key)
                            toaster.info("Reminder cleared")
                        } else {
                            MatchReminderScheduler.schedule(context, ch.key, ch.name, prog.title, prog.startMs, prog.endMs)
                            toaster.success("Reminder set — ${MatchReminderScheduler.LEAD_MIN} min before it starts")
                        }
                    } catch (e: Exception) {
                        toaster.error(e.message ?: "Reminder failed")
                    }
                }
            },
            onDismiss = { selected = null },
        )
    }
}

@Composable
private fun ProgramDialog(
    channel: Channel,
    prog: EpgProgram,
    profile: Profile,
    onWatchLive: () -> Unit,
    onCatchup: () -> Unit,
    onRecord: () -> Unit,
    reminded: Boolean,
    onRemind: () -> Unit,
    onDismiss: () -> Unit,
) {
    val now = System.currentTimeMillis()
    val isPast = prog.endMs <= now
    val isFuture = prog.startMs > now
    val isNow = !isPast && !isFuture
    // Not "is this an Xtream profile" — an M3U line that declares a catch-up
    // scheme has working catch-up, and the old gate refused it on paperwork.
    val canCatchup = isPast &&
        tv.enktel.app.data.catchup.CatchupUrls.isSupported(profile, channel) &&
        tv.enktel.app.data.catchup.CatchupUrls.isWithinWindow(channel, prog.startMs, now)

    val first = tv.enktel.app.ui.components.rememberModalFocus(onDismiss)
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(0.65f)),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            Modifier.padding(horizontal = 24.dp).widthIn(max = 480.dp).fillMaxWidth()
                .background(EnktelSurface, RoundedCornerShape(12.dp)).padding(24.dp)
                .modalFocusTrap()
                .focusRequester(first)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(prog.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                if (isNow) Badge("ON AIR", EnktelLive)
                if (canCatchup) Badge("CATCH-UP", EnktelOk)
            }
            Text(
                buildString {
                    append(channel.name)
                    append(" · ")
                    append(TimeFormat.format("EEE d MMM HH:mm", prog.startMs))
                    append("–")
                    append(TimeFormat.format("HH:mm", prog.endMs))
                    // Appended rather than given its own row: it is metadata
                    // like the time, not a status like ON AIR, and most
                    // programmes have none — an always-present empty row would
                    // push the description down for nothing.
                    if (prog.genre.isNotBlank()) {
                        append(" · ")
                        append(prog.genre)
                    }
                },
                color = EnktelTextDim, fontSize = 12.sp,
            )
            // For what's on now, how far through it is and how long is left —
            // the one thing the dialog couldn't say, and the thing that decides
            // whether "Watch live" means catching the start or the last ten
            // minutes. Same arithmetic and wording the channel grid uses.
            if (isNow) {
                tv.enktel.app.ui.components.ProgressBarThin(
                    tv.enktel.app.data.epg.NowPlaying.progress(prog.startMs, prog.endMs, now),
                    Modifier.fillMaxWidth(),
                )
                tv.enktel.app.data.epg.NowPlaying.remaining(prog.endMs, now)?.let { left ->
                    Text(left, color = EnktelTextDim, fontSize = 11.sp)
                }
            }
            if (prog.desc.isNotBlank()) {
                Text(prog.desc, color = Color.White.copy(0.85f), fontSize = 13.sp, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.height(4.dp))
            if (isNow) FocusButton("▶ Watch live", accent = true, onClick = onWatchLive, modifier = Modifier.fillMaxWidth())
            if (canCatchup) FocusButton("⏪ Play from start (catch-up)", onClick = onCatchup, modifier = Modifier.fillMaxWidth())
            if (isFuture || isNow) FocusButton("● Record${if (isFuture) " (scheduled)" else ""}", onClick = onRecord, modifier = Modifier.fillMaxWidth())
            if (isFuture) FocusButton(
                if (reminded) "✓ Reminder set — clear it" else "🔔 Remind me before it starts",
                onClick = onRemind, modifier = Modifier.fillMaxWidth(),
            )
            FocusButton("Close", onClick = onDismiss, modifier = Modifier.fillMaxWidth())
        }
    }
}

/**
 * Live preview plus the highlighted programme's detail, docked above the grid.
 *
 * The preview binds the shared [tv.enktel.app.player.PlaybackSession] surface
 * rather than starting a second player. There is only ever one ExoPlayer in
 * the process and only one view may hold its surface, so the session hands it
 * between whoever is on screen — the fullscreen player, the floating mini
 * window, and now this. Binding here takes the picture over while the guide is
 * open and `unbind` returns it on the way out; starting an independent player
 * would double the decode load and fight the dock for the same stream.
 *
 * When nothing is playing there is no surface to show, so the panel falls back
 * to the highlighted channel's own artwork.
 */
// PlaybackSession is @UnstableApi (it owns an ExoPlayer), and lint flags the
// property read, not just the construction — the same rule that caught
// AppGraph.playback during the AGP 9 move. Opting in here rather than
// baselining: this really is the thing consuming media3's unstable surface.
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun GuideDock(
    graph: AppGraph,
    highlighted: () -> Pair<Channel, EpgProgram>?,
    /** What to describe while nothing is highlighted, given the channel being watched. */
    opening: (playingKey: String?) -> Pair<Channel, EpgProgram>?,
    /** Whatever [opening] depends on, so its answer is recomputed only when that changes. */
    openingKey: Any,
    playlistName: String,
    profileId: Long,
    /** Opens the programme dialog (record, catch-up, watch). */
    onOpen: (Channel, EpgProgram) -> Unit = { _, _ -> },
    /** Opens an on-demand route (`movie/…` or `seriesDetails/…`) for a matched programme. */
    onWatchVod: (route: String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val nowPlaying by graph.playback.now.collectAsStateWithLifecycle()
    val playingKey = nowPlaying?.contentId
    val shown = highlighted() ?: remember(openingKey, playingKey) { opening(playingKey) }
    val ch = shown?.first
    val prog = shown?.second

    // Claim the picture for as long as this dock is composed, so the floating
    // mini window does not draw a second copy over the corner of the guide.
    // Released on the way out, which hands the surface back to the mini window
    // for whatever screen comes next.
    DisposableEffect(Unit) {
        graph.playback.setInlinePreview(true)
        onDispose { graph.playback.setInlinePreview(false) }
    }
    // The dock is a fixed 184 dp tall over a grid that also wants room. On a
    // landscape phone that is half the viewport spent on a preview, leaving
    // two channel rows underneath — the "docked TV guide is cramped" report.
    // It scales with the height available instead.
    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    val dockHeight = if (shape.short) 116.dp else 184.dp
    val previewWidth = if (shape.short) 202.dp else 320.dp
    Row(modifier.fillMaxWidth().height(dockHeight)) {
        Column(Modifier.weight(1f).fillMaxHeight()) {
            if (prog == null || ch == null) {
                Text(
                    "Move through the guide to see programme details here.",
                    color = EnktelTextDim, fontSize = 13.sp,
                )
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    prog.title, color = Color.White, fontSize = 23.sp,
                    fontWeight = FontWeight.Bold, maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                Spacer(Modifier.width(14.dp))
                Text(
                    TimeFormat.now("HH:mm") + "  |  " + TimeFormat.now("EEE, d MMM yyyy"),
                    color = EnktelTextDim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                )
            }
            Spacer(Modifier.height(4.dp))
            Text(
                "${TimeFormat.format("HH:mm", prog.startMs)} – ${TimeFormat.format("HH:mm", prog.endMs)}" +
                    "   ·   ${ch.name}" +
                    if (ch.categoryName.isNotBlank()) "   ·   $playlistName, Group: ${ch.categoryName}" else "",
                color = EnktelTextDim, fontSize = 12.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(9.dp))
            // Progress only means anything for something currently airing;
            // on a programme three days out a half-full bar would be a lie.
            val nowMs = System.currentTimeMillis()
            if (prog.startMs <= nowMs && prog.endMs > nowMs) {
                val frac = ((nowMs - prog.startMs).toFloat() /
                    (prog.endMs - prog.startMs).coerceAtLeast(1)).coerceIn(0f, 1f)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.width(260.dp).height(6.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(0.18f)),
                    ) {
                        Box(
                            Modifier.fillMaxWidth(frac).height(6.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Brush.horizontalGradient(EnktelBrandGradient)),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Text(
                        "${((prog.endMs - nowMs) / 60_000).coerceAtLeast(0)} Minutes Left",
                        color = EnktelTextDim, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
                Spacer(Modifier.height(9.dp))
            }
            if (prog.genre.isNotBlank()) {
                Text(prog.genre, color = EnktelTextDim, fontSize = 11.sp, maxLines = 1)
                Spacer(Modifier.height(4.dp))
            }
            // The redesign's action chips: format (when the channel name says
            // so), Catch-Up when the channel archives, and Record. Both actions
            // open the programme dialog, which owns record and catch-up.
            // Discovery enrichment: is this live programme also in the library
            // on demand? Match on the highlighted programme (title + year +
            // type) and, when found, offer a jump straight to it.
            var vodMatch by remember(ch.key, prog.title) {
                mutableStateOf<tv.enktel.app.data.hub.MediaHubRepository.Match?>(null)
            }
            LaunchedEffect(ch.key, prog.title) {
                vodMatch = runCatching { graph.mediaHub.match(profileId, prog) }.getOrNull()
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                val tags = remember(ch.key) { tv.enktel.app.ui.components.FormatTags.of(ch.name, ch.categoryName) }
                val fps = if (Regex("""\b(50|60) ?FPS\b""", RegexOption.IGNORE_CASE).containsMatchIn(ch.name)) " 60FPS" else ""
                if (tags.uhd) tv.enktel.app.ui.components.InfoChip("4K$fps")
                vodMatch?.let { m ->
                    tv.enktel.app.ui.components.FocusButton(
                        "Watch on demand",
                        icon = androidx.compose.material.icons.Icons.Rounded.PlayArrow,
                        accent = true,
                        onClick = { onWatchVod(m.key) },
                    )
                }
                if (ch.hasArchive) {
                    tv.enktel.app.ui.components.FocusButton(
                        "Catch-Up",
                        icon = androidx.compose.material.icons.Icons.Rounded.History,
                        onClick = { onOpen(ch, prog) },
                    )
                }
                tv.enktel.app.ui.components.FocusButton(
                    "Record",
                    icon = androidx.compose.material.icons.Icons.Rounded.FiberManualRecord,
                    onClick = { onOpen(ch, prog) },
                )
            }
            Spacer(Modifier.height(8.dp))
            if (prog.desc.isNotBlank()) {
                Text(
                    prog.desc, color = Color.White.copy(0.78f), fontSize = 12.sp,
                    maxLines = 4, overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(18.dp))
        Box(
            Modifier
                .width(previewWidth)
                .fillMaxHeight()
                .clip(RoundedCornerShape(12.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            val engine = graph.playback.engineOrNull()
            if (nowPlaying != null && engine != null) {
                // First migrated surface that shares the session's engine.
                //
                // No bind/unbind here any more. Those exist because a
                // PlayerView has to be handed the player explicitly, and two
                // hosts mounting in an unpredictable order could leave the
                // wrong one holding it. PlayerSurface attaches and detaches
                // with the composition instead, so the ordering problem the
                // hand-off was solving does not arise for this host.
                //
                // What still matters is that only one surface targets the
                // engine at a time — two would fight and one would go black.
                // That is already guaranteed: this dock claims inlinePreview
                // for as long as it is composed (see the DisposableEffect
                // above) and the floating mini window stands down while
                // anything is claiming.
                //
                // TEXTURE_VIEW, despite this being a single static panel where
                // SURFACE_VIEW would be cheaper: the dock is clipped to a
                // 10 dp rounded rectangle, and a SurfaceView is a separate
                // window layer that ignores its parent's clip. It would draw
                // square corners over a rounded frame. A TextureView is an
                // ordinary view and clips normally.
                //
                // ContentFrame rather than a bare PlayerSurface because the
                // PlayerView this replaces letterboxed (RESIZE_MODE_FIT, its
                // default) and kept the last frame across a player reset.
                // PlayerSurface on its own does neither: it fills whatever box
                // it is given, so a 4:3 channel would come out stretched, and
                // it goes black the moment the engine re-prepares. ContentFrame
                // is the composable that carries both behaviours.
                ContentFrame(
                    player = engine.player,
                    surfaceType = SURFACE_TYPE_TEXTURE_VIEW,
                    contentScale = ContentScale.Fit,
                    keepContentOnReset = true,
                    modifier = Modifier.fillMaxSize(),
                )
            } else if (ch != null && ch.logo.isNotBlank()) {
                AsyncImage(
                    model = ch.logo, contentDescription = null,
                    modifier = Modifier.fillMaxSize().padding(34.dp),
                )
            } else if (ch != null) {
                // No picture and no logo: the channel's own plate, rather than
                // a black box announcing that nothing is playing.
                tv.enktel.app.ui.components.Monogram(ch.name)
            } else {
                Text("Nothing playing", color = EnktelTextDim, fontSize = 12.sp)
            }
        }
    }
}


/**
 * The redesign's category column: "All Channels" then each group, the
 * selected one filled with the accent.
 */
@Composable
private fun GuideCategoryColumn(
    categories: List<String>,
    selected: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        item { GuideCategoryItem("All Channels", selected.isBlank()) { onSelect("") } }
        items(categories) { cat ->
            GuideCategoryItem(cat, selected.equals(cat, ignoreCase = true)) { onSelect(cat) }
        }
    }
}

@Composable
private fun GuideCategoryItem(label: String, selected: Boolean, onClick: () -> Unit) {
    // Under Broadcast the unselected groups step back to the dim text colour,
    // so the one that is picked is the only bright thing in the column.
    val quiet = tv.enktel.app.ui.theme.EnktelSolid && !selected
    Surface(
        onClick = onClick,
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(12.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = if (selected) EnktelBlue else Color.Transparent,
            contentColor = when {
                selected -> tv.enktel.app.ui.theme.EnktelOnPrimary
                quiet -> EnktelTextDim
                else -> tv.enktel.app.ui.theme.EnktelText
            },
            focusedContainerColor = if (selected) EnktelBlue else EnktelSurfaceHigh,
            focusedContentColor = if (selected) tv.enktel.app.ui.theme.EnktelOnPrimary else tv.enktel.app.ui.theme.EnktelText,
        ),
        border = ClickableSurfaceDefaults.border(
            focusedBorder = androidx.tv.material3.Border(
                androidx.compose.foundation.BorderStroke(2.dp, EnktelBlue),
            ),
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.03f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            label, fontSize = 17.sp, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
        )
    }
}
