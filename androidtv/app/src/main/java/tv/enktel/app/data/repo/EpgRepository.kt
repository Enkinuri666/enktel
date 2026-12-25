package tv.enktel.app.data.repo

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.enktel.app.data.net.gunzipIfNeeded
import tv.enktel.app.data.db.AppDatabase
import tv.enktel.app.data.db.EpgProgram
import tv.enktel.app.data.db.Profile
import tv.enktel.app.data.xtream.XtreamClient
import java.io.IOException
import java.util.concurrent.TimeUnit
import tv.enktel.app.data.epg.EpgService
import tv.enktel.app.data.epg.EpgServiceClient
import tv.enktel.app.data.epg.XmltvParser

data class NowNext(val now: EpgProgram?, val next: EpgProgram?)

class EpgRepository(
    private val db: AppDatabase,
    private val xtream: XtreamClient,
    private val http: OkHttpClient,
    /**
     * Settings, for the viewer's EPG timezone correction.
     *
     * Nullable so the repository can still be built without one — the
     * correction then reads as zero, which is what it was before it existed.
     */
    private val settings: tv.enktel.app.data.prefs.SettingsStore? = null,
) {
    private val epg get() = db.epgDao()

    /**
     * The viewer's guide correction, in minutes.
     *
     * Read per call rather than cached, so changing the chip in Settings moves
     * the guide on the next redraw. It is one DataStore read against an
     * in-memory cache, against a query that is about to touch hundreds of rows.
     */
    private suspend fun offsetMin(): Int = settings?.epgOffsetMinNow() ?: 0

    /**
     * Community XMLTV guides to suggest for this line, its own countries first,
     * and the countries that ordering was read from.
     *
     * Read from every channel — its tvg-id where it has one, else the country
     * its name prefix or category names ("AU| …", "|EX-YU| …", "HRVATSKA") —
     * so a line whose panel gave ids only to its American channels is not
     * mistaken for an American line. See EpgSources.detectLineCountries.
     */
    suspend fun epgSourceSuggestions(profileId: Long): tv.enktel.app.data.epg.EpgSources.Suggestions =
        withContext(Dispatchers.IO) {
            val line = db.contentDao().channels(profileId).first().map {
                tv.enktel.app.data.epg.EpgSources.LineChannel(it.epgId, it.name, it.categoryName)
            }
            tv.enktel.app.data.epg.EpgSources.suggestionsForLine(line)
        }

    /**
     * Every XMLTV source for a profile, the panel's own first.
     *
     * An Xtream line has its panel's `xmltv.php`; any profile can also have a
     * supplemental guide (typed into the EPG Finder or picked from its
     * community list). Both are used: the panel's for the channels it covers,
     * the supplemental one to fill in the rest. This used to return the panel
     * URL alone for an Xtream line, so a supplemental guide saved on one was
     * silently never read.
     */
    private fun xmltvUrlsFor(p: Profile): List<String> {
        val urls = ArrayList<String>(2)
        if (p.kind == "xtream") urls += XtreamClient.xmltvUrl(p)
        val extra = p.epgUrl.trim()
        if (extra.isNotBlank() && extra !in urls) urls += extra
        return urls
    }

    /**
     * What an auto-match run did, for the Finder to report.
     *
     * The counts add up: every gapped channel is exactly one of [applied],
     * [alreadyCorrect], [loose] or [noMatch], and [scannedMissing] is their sum.
     *
     * [noSource] separates "this line has no guide to match against" (an M3U with
     * no supplemental URL) from "the guide had no channels / nothing matched",
     * because the fix for the first is to add a URL and for the second is not.
     */
    data class AutoFillResult(
        val applied: Int,
        val scannedMissing: Int,
        val directorySize: Int,
        /** A sample of the names nothing matched, for the Finder to show. Capped. */
        val stillMissing: List<String>,
        /**
         * Gapped channels whose confident name-match is the id they already
         * carry — so there was nothing to change, and the reason they show no
         * guide is that the guide itself has no programmes for them, not a wrong
         * id. This is the signal to point the viewer at a richer XMLTV source
         * rather than imply auto-match fell short.
         */
        val alreadyCorrect: Int = 0,
        val noSource: Boolean = false,
        /** Gapped channels with only a loose guess (a partial name, the wrong country): shown, not applied. */
        val loose: Int = 0,
        /** Gapped channels no guide name came close to. The full count, not the sample's size. */
        val noMatch: Int = 0,
        /** Of [applied], how many were matched to another channel on the same line that has a guide. */
        val fromSiblings: Int = 0,
    )

    /**
     * Find tvg-ids for channels that have no programme guide and write the
     * confident matches onto the saved channels.
     *
     * "Gapped" is the same thing the Finder's coverage list shows — a channel
     * with no programmes in the next day — not merely one whose id the guide
     * omits: a thin guide routinely *declares* a `<channel>` and carries no
     * `<programme>` for it, and that channel needs help just as much as one with
     * a blank id.
     *
     * Matched against three directories, best first:
     *  1. the panel's own guide (`xmltv.php`), its `<channel>` list only;
     *  2. the profile's supplemental guide, when it has one;
     *  3. the line's own channels that already show a guide — on a big panel
     *     "HR: HRT 1 FHD" often has an id while "HR: HRT 1 HD" and
     *     "|EX-YU| HRT 1 HEVC" do not, and those are the same station.
     * Each channel's country is read from its name prefix and category so a
     * same-named station from another country is not applied (EpgIdMatcher).
     *
     * A match is applied only when it is confident and actually changes the
     * id. The caller refreshes the guide afterwards so programmes land on the
     * newly-assigned ids; a catalogue sync keeps them (ContentRepository
     * .restoreMatchedEpgIds).
     */
    suspend fun autoFillEpgIds(p: Profile): AutoFillResult = withContext(Dispatchers.IO) {
        val urls = xmltvUrlsFor(p)
        if (urls.isEmpty()) return@withContext AutoFillResult(0, 0, 0, emptyList(), noSource = true)
        // Each source best-effort, but not silently: when none answers at all,
        // that is an error worth showing, not "nothing matched".
        val failures = ArrayList<Throwable>()
        val guide = ArrayList<XmltvParser.GuideChannel>()
        for (url in urls) {
            runCatching {
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("EPG returned HTTP ${resp.code}")
                    XmltvParser.parseChannels(gunzipIfNeeded(resp.body.byteStream()))
                }
            }.onSuccess { guide += it }.onFailure { failures += it }
        }
        if (guide.isEmpty() && failures.size == urls.size) throw failures.first()

        val channels = db.contentDao().channels(p.id).first()

        // Which ids actually carry programmes right now — the same test the
        // coverage card uses, so "gapped" here and "missing EPG" there agree.
        val covered = coveredIds(p.id, channels)
        val guideIds = guide.mapTo(HashSet()) { it.id }
        // The line's own working channels, as one more directory.
        val siblings = channels.asSequence()
            .filter { it.epgId.isNotBlank() && it.epgId in covered }
            .map { XmltvParser.GuideChannel(it.epgId, listOf(it.name)) }
            .toList()
        if (guide.isEmpty() && siblings.isEmpty()) return@withContext AutoFillResult(0, 0, 0, emptyList())

        val index = EpgIdMatcher.buildIndex(guide + siblings)
        val gapped = channels.filter { it.epgId.isBlank() || it.epgId !in covered }

        val updates = ArrayList<tv.enktel.app.data.db.Channel>()
        val stillMissing = ArrayList<String>()
        var alreadyCorrect = 0
        var loose = 0
        var noMatch = 0
        var fromSiblings = 0
        for (ch in gapped) {
            val hints = tv.enktel.app.data.epg.ChannelCountry.hints(ch.name, ch.categoryName)
            val m = EpgIdMatcher.match(ch.name, index, countryHints = hints, preferred = covered)
            when {
                m == null -> {
                    noMatch++
                    if (stillMissing.size < MISSING_SAMPLE) stillMissing += ch.name
                }
                !m.confident -> loose++
                m.epgId == ch.epgId -> alreadyCorrect++
                else -> {
                    updates += ch.copy(epgId = m.epgId)
                    if (m.epgId !in guideIds) fromSiblings++
                }
            }
        }
        updates.chunked(500).forEach { db.contentDao().upsertChannels(it) }
        AutoFillResult(
            applied = updates.size,
            scannedMissing = gapped.size,
            directorySize = index.size,
            stillMissing = stillMissing,
            alreadyCorrect = alreadyCorrect,
            loose = loose,
            noMatch = noMatch,
            fromSiblings = fromSiblings,
        )
    }

    /** Ids among [channels]' that have a programme in the next day. */
    private suspend fun coveredIds(profileId: Long, channels: List<tv.enktel.app.data.db.Channel>): Set<String> {
        val now = System.currentTimeMillis()
        val to = now + TimeUnit.DAYS.toMillis(1)
        val activeIds = channels.asSequence()
            .mapNotNull { it.epgId.takeIf { s -> s.isNotBlank() } }.distinct().toList()
        if (activeIds.isEmpty()) return emptySet()
        return activeIds.chunked(400).flatMap { chunk ->
            epg.windowMany(profileId, chunk, now, to).asSequence().map { it.epgId }.distinct().toList()
        }.toSet()
    }

    private companion object {
        /** How many unmatched names the Finder is given to show. */
        const val MISSING_SAMPLE = 60
    }

    /** What a guide sync did, when it also repaired tvg-ids along the way. */
    data class SyncResult(val programmes: Int, val idsFixed: Int)

    /**
     * Pull the guide and, in the same pass, give any channel still without one
     * the tvg-id this guide knows it by.
     *
     * The automatic form of the EPG Finder's Auto-match button, for the paths
     * nobody presses anything on: the background refresh, and the first sync
     * after a line is added. The order is the point — the guide is fetched
     * first, so "has no programmes" is judged against what this guide actually
     * carries rather than against yesterday's; and it is fetched a second time
     * only when ids were actually changed, so the programmes land on the ids
     * just assigned.
     *
     * Every step past the first is best-effort: a line whose ids cannot be
     * improved, or a mirror that will not answer, still ends up with the guide
     * it would have had anyway.
     */
    suspend fun refreshAndAutoFix(p: Profile): SyncResult = withContext(Dispatchers.IO) {
        val first = refresh(p)
        val fixed = runCatching { autoFillEpgIds(p) }.getOrNull()?.applied ?: 0
        val total = if (fixed > 0) runCatching { refresh(p) }.getOrDefault(first) else first
        SyncResult(programmes = total, idsFixed = fixed)
    }

    suspend fun refresh(p: Profile): Int = withContext(Dispatchers.IO) {
        val urls = xmltvUrlsFor(p)
        // Read once and kept: the EPG Service pass needs the display names as
        // well as the ids, because the service is matched on name.
        val channels = db.contentDao().channels(p.id).first()
        val wanted = channels
            .mapNotNull { it.epgId.takeIf { id -> id.isNotBlank() } }
            .toHashSet()
        // No longer "no XMLTV URL means no guide": a line can have no guide of
        // its own and still be covered by EPG Service, which is exactly the
        // case the integration exists for.
        if (urls.isEmpty() && !epgServiceReady()) return@withContext 0

        val now = System.currentTimeMillis()
        val from = now - TimeUnit.DAYS.toMillis(8)
        val to = now + TimeUnit.DAYS.toMillis(8)

        // Clear on the first batch, not before the parse.
        //
        // This used to wipe the guide the moment the response headers looked
        // right, so a panel that 200s and then dies mid-body — or serves gzip
        // that turns out to be an error page — left the viewer with no guide
        // at all until the next successful fetch. That was survivable while
        // the only refresh was a button someone chose to press. It is not now
        // the app refreshes on launch: a flaky panel would blank the guide
        // every time the app opened.
        //
        // Deferring it costs one boolean and means a failed refresh leaves
        // yesterday's guide in place, which is worth a great deal more than an
        // empty one. Shared across sources, so the second never wipes the first.
        var cleared = false
        // Hoisted so the EPG Service pass clears on its first batch too. Both
        // passes must share one flag: whichever produces data first wipes the
        // old guide, and the other must not wipe what the first just wrote.
        val clearOnce: suspend () -> Unit = {
            if (!cleared) {
                epg.clear(p.id)
                cleared = true
            }
        }
        // Ids a source has already filled. A later source only fills the rest,
        // so a channel both guides carry is not listed twice over.
        val filled = HashSet<String>()
        var total = 0
        /** The line's own guide's failure, raised only if nothing loads at all. */
        var primaryError: Throwable? = null
        urls.forEachIndexed { i, url ->
            val want = if (i == 0) wanted else wanted.filterTo(HashSet()) { it !in filled }
            if (want.isEmpty()) return@forEachIndexed
            val result = runCatching {
                http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                    if (!resp.isSuccessful) throw IOException("EPG returned HTTP ${resp.code}")
                    XmltvParser.parse(gunzipIfNeeded(resp.body.byteStream()), p.id, want, from, to) { batch ->
                        clearOnce()
                        batch.forEach { filled += it.epgId }
                        epg.insertAll(batch)
                    }
                }
            }
            // The first source is the line's own guide: when it fails, keep
            // yesterday's rather than replace it with a supplement alone. A
            // supplement that fails costs only what it would have added.
            //
            // The failure is held rather than thrown here so the EPG Service
            // pass below still runs. A panel that stops serving XMLTV is the
            // very moment a paid supplement earns its keep, and throwing on
            // the spot meant the supplement was never reached. It is still
            // raised if nothing at all was loaded, so a wholly failed refresh
            // is still an error rather than a silent zero.
            if (i == 0) {
                result.exceptionOrNull()?.let { primaryError = it }
                total += result.getOrDefault(0)
            } else {
                total += result.getOrDefault(0)
            }
        }

        total += fillFromEpgService(
            p = p,
            channels = channels,
            wanted = wanted,
            filled = filled,
            from = from,
            to = to,
            clearOnce = clearOnce,
        )

        primaryError?.let { if (total == 0) throw it }
        epg.prune(now - TimeUnit.DAYS.toMillis(9))
        total
    }

    /** Whether EPG Service is configured and switched on. */
    private suspend fun epgServiceReady(): Boolean {
        val st = settings ?: return false
        return st.epgServiceEnabledNow() && EpgService.isConfigured(st.epgServiceTokenNow())
    }

    /**
     * Fill whatever guide gaps are left from EPG Service.
     *
     * Runs last, and only for ids no earlier source covered, so the line's own
     * guide always wins and the paid service is spent on the channels that
     * actually need it. Returns the number of programmes inserted.
     *
     * Three things make this different from the XMLTV sources above, and all
     * three are why it is a separate pass rather than another URL in the list:
     *
     * - It is one request per channel per week, not one file, so it is capped
     *   ([EpgService.MAX_CHANNELS_PER_PASS]) and throttled
     *   ([EpgService.MIN_REFRESH_INTERVAL_MS]).
     * - Its channel ids are its own ("000000050"), so every programme is filed
     *   under the line's id instead before it is stored.
     * - A week it has not published yet answers 404, which is ordinary and
     *   must not stop the channel, let alone the pass.
     *
     * Never throws: a supplement that fails costs only what it would have
     * added, and the guide the viewer already has must survive it.
     */
    private suspend fun fillFromEpgService(
        p: Profile,
        channels: List<tv.enktel.app.data.db.Channel>,
        wanted: Set<String>,
        filled: MutableSet<String>,
        from: Long,
        to: Long,
        clearOnce: suspend () -> Unit,
    ): Int {
        val st = settings ?: return 0
        if (!epgServiceReady()) return 0

        val now = System.currentTimeMillis()
        val sinceLast = now - st.epgServiceLastRunNow()
        // Throttled only when there is already a guide to fall back on. A
        // first run, or a line whose guide is empty, is worth the requests
        // however recently the last pass ran.
        if (sinceLast in 0 until EpgService.MIN_REFRESH_INTERVAL_MS && epg.count(p.id) > 0) return 0

        // The gaps, in the line's own order, so the cap keeps the channels
        // nearest the top of the list the viewer scrolls.
        val candidates = channels
            .filter { it.epgId.isNotBlank() && it.epgId in wanted && it.epgId !in filled }
            .map { it.epgId to it.name }
        if (candidates.isEmpty()) return 0

        val client = EpgServiceClient(
            http = http,
            baseUrl = st.epgServiceBaseUrlNow(),
            token = st.epgServiceTokenNow(),
        )

        val index = runCatching { client.index() }.getOrElse { return 0 }
        if (index.isEmpty()) return 0

        val mappings = EpgServiceMap.map(candidates, index, limit = EpgService.MAX_CHANNELS_PER_PASS)
        if (mappings.isEmpty()) return 0

        val weeks = EpgService.weeksCovering(now, daysBack = 8, daysAhead = 8)
        var total = 0
        for (m in mappings) {
            for (week in weeks) {
                val outcome = runCatching {
                    client.schedule(m.serviceId, week) { stream ->
                        // Parsed with the service's own id as the wanted set,
                        // then re-filed under the line's id: the rest of the
                        // app looks programmes up by the line's epgId and
                        // knows nothing about this service.
                        total += XmltvParser.parse(
                            stream, p.id, setOf(m.serviceId), from, to,
                        ) { batch ->
                            clearOnce()
                            val remapped = batch.map { it.copy(epgId = m.epgId) }
                            filled += m.epgId
                            epg.insertAll(remapped)
                        }
                    }
                }
                val problem = outcome.getOrNull()
                if (outcome.isFailure) {
                    // A dropped connection on one week; try the next.
                    continue
                }
                if (problem != null) {
                    EpgServiceClient.logProblem(m.serviceId, week, problem)
                    // A bad token fails identically for every channel, so one
                    // is enough to know the rest are wasted requests.
                    if (EpgService.isFatal(problem)) return total
                }
            }
        }
        st.setEpgServiceLastRun(now)
        return total
    }


    // Every read below applies the viewer's timezone correction: the bounds go
    // into the database's frame, the results come back into the viewer's. See
    // EpgShift for why it is done here and not at import, and for why doing
    // only half of it silently drops an hour of guide at the edges.

    /**
     * Snapshot of how well the loaded guide actually covers this line.
     *
     * The Guide screen asks "is my EPG healthy?" in indirect ways —
     * empty rows across channels, stale "Now" on a programme that ended
     * yesterday, no show titles in Catch-Up. The viewer's version of the
     * question is "how many channels on my line carry a programme guide
     * right now, and which ones don't?", and the answer is in the
     * catalogue + epg tables already. This helper is the one place the
     * Guide-side gap-finder is built from, so both the headline count
     * and the list of channel keys without coverage come from the same
     * SQL query rather than from two drifting ones.
     */
    data class Coverage(
        val totalChannels: Int,
        val channelsWithEpg: Int,
        val horizonMs: Long,
        /** Channel keys with blank epgId or no programmes in the active
         *  window. Capped so a 2 000-channel line's diagnostic screen
         *  stays small. */
        val missing: List<MissingChannel>,
    )

    data class MissingChannel(
        val key: String,
        val name: String,
        val epgId: String,
        val categoryName: String,
    )

    suspend fun coverage(profileId: Long, limit: Int = 60): Coverage = withContext(Dispatchers.IO) {
        val channels = db.contentDao().channels(profileId).first()
        val total = channels.size
        // The epg table is indexed by epgId; ask for the distinct ids
        // that have any programme crossing the next 24 h window, then
        // compare against the channels' declared epgIds. A channel with
        // a blank epgId is unambiguously missing. One with an id that
        // doesn't appear in the window is either stale or unmatched by
        // the XMLTV feed.
        val covered = coveredIds(profileId, channels)
        val missing = channels.asSequence()
            .filter { it.epgId.isBlank() || it.epgId !in covered }
            .take(limit)
            .map { ch ->
                MissingChannel(
                    key = ch.key, name = ch.name,
                    epgId = ch.epgId, categoryName = ch.categoryName,
                )
            }
            .toList()
        Coverage(
            totalChannels = total,
            // Channels, not ids: several channels share one id (the HD, FHD
            // and backup feeds of a station), and the headline reads
            // "N / total channels", so both sides must count the same thing.
            channelsWithEpg = channels.count { it.epgId.isNotBlank() && it.epgId in covered },
            horizonMs = epg.horizonMs(profileId) ?: 0L,
            missing = missing,
        )
    }

    suspend fun nowNext(profileId: Long, epgId: String): NowNext {
        if (epgId.isBlank()) return NowNext(null, null)
        val off = offsetMin()
        val now = System.currentTimeMillis()
        val list = EpgShift.shift(epg.nowNext(profileId, epgId, EpgShift.toStored(now, off), 2), off)
        val current = list.firstOrNull { it.startMs <= now && it.endMs > now }
        val next = list.firstOrNull { it.startMs > now }
        return NowNext(current, next)
    }

    suspend fun upcoming(profileId: Long, epgId: String, n: Int = 8): List<EpgProgram> {
        if (epgId.isBlank()) return emptyList()
        val off = offsetMin()
        val now = EpgShift.toStored(System.currentTimeMillis(), off)
        return EpgShift.shift(epg.nowNext(profileId, epgId, now, n), off)
    }

    suspend fun window(profileId: Long, epgIds: List<String>, from: Long, to: Long): Map<String, List<EpgProgram>> {
        if (epgIds.isEmpty()) return emptyMap()
        val off = offsetMin()
        val f = EpgShift.toStored(from, off)
        val t = EpgShift.toStored(to, off)
        return epgIds.chunked(400).flatMap { chunk -> epg.windowMany(profileId, chunk, f, t) }
            .let { EpgShift.shift(it, off) }
            .groupBy { it.epgId }
    }

    /**
     * Up to [n] channels with something on air right now, in playlist order.
     * See EpgDao.channelsOnAir. A programme that started more than a day ago
     * is not looked for; guides split their day long before that.
     */
    suspend fun channelsOnAir(profileId: Long, n: Int): List<tv.enktel.app.data.db.Channel> {
        if (n <= 0) return emptyList()
        val now = EpgShift.toStored(System.currentTimeMillis(), offsetMin())
        return epg.channelsOnAir(profileId, now, now - TimeUnit.DAYS.toMillis(1), n)
    }

    suspend fun archive(profileId: Long, epgId: String, daysBack: Int): List<EpgProgram> {
        if (epgId.isBlank()) return emptyList()
        val off = offsetMin()
        val now = EpgShift.toStored(System.currentTimeMillis(), off)
        val from = now - TimeUnit.DAYS.toMillis(daysBack.toLong().coerceAtLeast(1))
        return EpgShift.shift(epg.archive(profileId, epgId, from, now), off)
    }

    suspend fun hasData(profileId: Long) = epg.count(profileId) > 0
}
