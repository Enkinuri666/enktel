package tv.enktel.app.data.metadata

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import tv.enktel.app.EnktelApp
import tv.enktel.app.data.xtream.XtreamClient
import tv.enktel.app.data.get
import tv.enktel.app.data.long
import tv.enktel.app.data.str
import java.util.concurrent.TimeUnit

/**
 * Background enrichment pass that walks movies + series from the local DB
 * whose `enrichedAt` is stale (or zero), calls Xtream's `get_vod_info` /
 * `get_series_info` to extract each item's `tmdb_id`, then pings TMDB
 * for the full metadata blob and stashes it via
 * [tv.enktel.app.data.db.ContentDao.enrichMovie].
 *
 * Rate-limiting: TMDB's free tier is 40 requests / 10 seconds, so we sleep
 * 300 ms between HTTP calls (~33 req/s upper bound after Xtream fetch).
 * No-op when the user hasn't supplied a TMDB API key (setting blank) —
 * the worker returns SUCCESS immediately so the sync chain doesn't fail.
 *
 * Schedule with [enqueueFor]; the WorkManager unique name means duplicate
 * requests coalesce, so re-triggering after a sync doesn't stack workers.
 */
class MetadataEnrichmentWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext.applicationContext as? EnktelApp
            ?: return Result.success()
        val graph = app.graph
        // Blank is not "off" any more: TmdbClient falls back to our own keyed
        // proxy, so enrichment runs on a fresh install with nothing configured.
        // A viewer who sets their own key in Settings talks to TMDB directly.
        val apiKey = graph.settings.tmdbApiKey.first()

        val profileId = inputData.getLong(KEY_PROFILE_ID, graph.settings.activeProfileIdNow())
        if (profileId <= 0) return Result.success()
        val profile = graph.playlists.byId(profileId) ?: return Result.success()
        // Any line with a catalogue, not only a panel. An M3U playlist carries
        // films too — refreshM3u files every entry it recognises as VOD into
        // the same movies table — and gating this on "xtream" meant those films
        // kept the provider's raw title, no artwork, no plot and no IMDb rating
        // however the viewer had signed in. Neither client needs a key the
        // viewer has to supply: TmdbClient falls back to our keyed proxy and
        // OmdbClient always goes through it, so this works on a fresh install
        // with nothing configured. The queries below are LIMITed per run, so a
        // line with nothing to enrich costs one empty query.

        val client = TmdbClient(graph.http, apiKey)
        // Always via our own service: OMDb has no per-viewer key to fall back
        // to, the way TMDB does.
        val omdb = OmdbClient(graph.http)
        val dao = graph.db.contentDao()
        val xtream = graph.xtream
        // One-off, before any batch is picked: a library enriched under the
        // old matcher is full of provider titles that will never be looked at
        // again inside the stale window, so the correction that shipped with
        // it would only ever reach newly added films. Clearing the stamps
        // walks the whole catalogue past the new matcher exactly once.
        if (graph.settings.titlePassNow() < TITLE_PASS_VERSION) {
            dao.resetMovieEnrichment()
            dao.resetSeriesEnrichment()
            graph.settings.setTitlePass(TITLE_PASS_VERSION)
            Log.d(TAG, "title pass $TITLE_PASS_VERSION: re-enriching the whole catalogue")
        }

        val staleBefore = System.currentTimeMillis() - MAX_AGE_MS
        var enriched = 0
        var renamed = 0
        var panelIds = 0

        val movies = dao.moviesNeedingEnrichment(profileId, staleBefore, MOVIES_PER_RUN)
        for (m in movies) {
            // Stamp the attempt before anything can bail out.
            //
            // The queries below are ORDER BY … LIMIT n, so a row that fails to
            // resolve and keeps enrichedAt = 0 comes back at the top of the
            // very next run. A catalogue whose newest fifty titles have no
            // tmdb_id — extremely common, panels rarely fill it in — pinned the
            // worker on those fifty forever and enriched nothing, no matter how
            // many times the user re-synced. Recording that we tried is what
            // lets the cursor move on.
            dao.markMovieEnrichAttempt(m.key, System.currentTimeMillis())
            // Panel id first (authoritative when present), then title search.
            // Most panels never publish tmdb_id, so without the fallback this
            // loop resolved nothing at all for a typical catalogue.
            val panelId = (if (profile.kind == "xtream") lookupTmdbId(xtream, profile, "vod", m.streamId) else null)
                ?.also { panelIds++ }
            // A ladder of queries, each answer scored, instead of one search
            // whose first result was taken on trust. A provider's title is
            // very often unsearchable as sent — `The300[FR]`,
            // `the_threehundred(Eng)` — and TMDB answers every query with
            // something, so the old shape resolved nothing for a line full
            // of those and resolved the wrong film for some of the rest.
            val match = if (panelId == null) {
                client.resolve(m.name, m.year, isSeries = false)
            } else {
                null
            }
            val tmdbId = panelId ?: match?.takeIf { it.enriches }?.tmdbId ?: continue
            val e = client.movie(tmdbId) ?: continue
            enriched++
            val tags = computeTags(m.name, e.genres, e.keywords)
            val cleanName = TitleSanitizer.clean(m.name)
            // The panel naming an id is an identity claim, so its canonical
            // title can be adopted outright. A title search has to have
            // earned it.
            val canonical = canonicalTitle(m.name, e.title, panelId != null, match)
            dao.enrichMovie(
                canonicalTitle = canonical,
                key = m.key,
                tmdbId = e.tmdbId,
                studios = e.studios.joinToString(","),
                tags = tags,
                genre = e.genres.joinToString(", ").ifBlank { m.genre },
                year = if (e.releaseYear > 0) e.releaseYear else m.year,
                cast = e.cast.joinToString(", ").ifBlank { m.cast },
                director = e.directors.joinToString(", ").ifBlank { m.director },
                plot = e.overview,
                poster = TmdbImages.poster(e.posterPath),
                backdrop = TmdbImages.backdrop(e.backdropPath),
                runtimeMins = e.runtimeMinutes,
                releaseDate = e.releaseDate,
                now = System.currentTimeMillis(),
            )
            applyImdb(omdb, e.imdbId, m.imdbRating) { id, rating, votes ->
                dao.setMovieImdb(m.key, id, rating, votes)
            }
            // Also normalise the title if the sanitizer produced a
            // materially cleaner form; skip if unchanged so we don't
            // churn the Movie row on every run.
            // Only when nothing better was found. The canonical title was
            // written by the enrichment above, and the sanitised provider
            // title is a worse version of the same thing — applying it after
            // would undo the correction, which is what it did until this
            // guard existed.
            if (canonical.isBlank() && cleanName != m.name) {
                dao.renameMovie(m.key, cleanName)
            }
            if (canonical.isNotBlank()) {
                renamed++
                // The index is otherwise only rebuilt by a full sync, so
                // without this a film renamed to `300` stayed unfindable
                // under that name until the next refresh.
                reindexMovie(graph, profileId, m.key)
            }
            delay(RATE_LIMIT_DELAY_MS)
            // retry, not success. Being stopped mid-catalogue is routine on a
            // TV stick — the battery-not-low constraint drops, or the ten
            // minute execution window runs out. Reporting success meant
            // skipping the enqueueNext below, so the chain died where it stood
            // and the rest of the catalogue stayed un-enriched until the user
            // happened to re-sync. Retry hands the run back to WorkManager,
            // which restarts it when the constraints hold again.
            if (isStopped) return Result.retry()
        }

        val series = dao.seriesNeedingEnrichment(profileId, staleBefore, SERIES_PER_RUN)
        for (s in series) {
            dao.markSeriesEnrichAttempt(s.key, System.currentTimeMillis())
            val panelId = (if (profile.kind == "xtream") lookupTmdbId(xtream, profile, "series", s.seriesId) else null)
                ?.also { panelIds++ }
            val match = if (panelId == null) {
                client.resolve(s.name, s.year, isSeries = true)
            } else {
                null
            }
            val tmdbId = panelId ?: match?.takeIf { it.enriches }?.tmdbId ?: continue
            val e = client.series(tmdbId) ?: continue
            enriched++
            val tags = computeTags(s.name, e.genres, e.keywords)
            val cleanName = TitleSanitizer.clean(s.name)
            val canonical = canonicalTitle(s.name, e.title, panelId != null, match)
            dao.enrichSeries(
                canonicalTitle = canonical,
                key = s.key,
                tmdbId = e.tmdbId,
                studios = e.studios.joinToString(","),
                tags = tags,
                genre = e.genres.joinToString(", ").ifBlank { s.genre },
                year = if (e.releaseYear > 0) e.releaseYear else s.year,
                cast = e.cast.joinToString(", ").ifBlank { s.cast },
                director = e.directors.joinToString(", ").ifBlank { s.director },
                plot = e.overview,
                poster = TmdbImages.poster(e.posterPath),
                backdrop = TmdbImages.backdrop(e.backdropPath),
                runtimeMins = e.runtimeMinutes,
                releaseDate = e.releaseDate,
                lastAirDate = e.lastAirDate,
                now = System.currentTimeMillis(),
            )
            applyImdb(omdb, e.imdbId, s.imdbRating) { id, rating, votes ->
                dao.setSeriesImdb(s.key, id, rating, votes)
            }
            // Only when nothing better was found. The canonical title was
            // written by the enrichment above, and the sanitised provider
            // title is a worse version of the same thing — applying it after
            // would undo the correction, which is what it did until this
            // guard existed.
            if (canonical.isBlank() && cleanName != s.name) {
                dao.renameSeries(s.key, cleanName)
            }
            if (canonical.isNotBlank()) {
                renamed++
                reindexSeries(graph, profileId, s.key)
            }
            delay(RATE_LIMIT_DELAY_MS)
            if (isStopped) return Result.retry()
        }

        // Keep going until the backlog is actually gone.
        //
        // One run handles 50 movies and 30 series. A typical Xtream catalogue
        // has tens of thousands of titles, and the worker was only enqueued
        // once per sync — so a user who entered a TMDB key, re-synced, and
        // looked for a difference was seeing about 0.4% of their library
        // enriched and concluding, correctly, that nothing had happened.
        // Chaining a follow-up run drains the whole catalogue in the
        // background instead.
        val remaining = dao.moviesPendingCount(profileId, staleBefore) +
            dao.seriesPendingCount(profileId, staleBefore)
        if (remaining > 0 && (movies.isNotEmpty() || series.isNotEmpty())) {
            enqueueNext(applicationContext, profileId, graph.settings.enrichWifiOnlyNow())
        }
        android.util.Log.i(
            TAG,
            "enrichment run: +$enriched enriched ($panelIds by panel id), " +
                "$renamed retitled, $remaining still pending",
        )
        return Result.success()
    }

    /**
     * The title to store as the corrected one, or blank to leave it alone.
     *
     * Blank is the common and correct answer. A rename is only made when
     * there is real confidence behind it, because its failure mode is the
     * worst one in this file: a film relabelled as a different film carries
     * that name into search, the rails and the details page, and the viewer
     * has no way to tell it happened. Everything short of confident keeps
     * the provider's name and will be tried again on a later pass, which
     * costs one request and risks nothing.
     *
     * [byPanelId] is the one case that needs no score. The panel naming a
     * `tmdb_id` for a stream is an identity claim about that stream, so the
     * canonical title of that id is simply its title.
     */
    private fun canonicalTitle(
        providerName: String,
        tmdbTitle: String,
        byPanelId: Boolean,
        match: TmdbClient.Resolved?,
    ): String {
        val confident = byPanelId || match?.renames == true
        if (!confident) return ""
        if (!TitleMatch.worthRenaming(providerName, tmdbTitle)) return ""
        return tmdbTitle
    }

    /**
     * Put one film back into the search index under both its names.
     *
     * Read back rather than built from the row in hand: the row in hand is
     * the one from before the enrichment write, so indexing it would file
     * the title under the genre, cast and tags it had a moment ago.
     */
    private suspend fun reindexMovie(graph: tv.enktel.app.AppGraph, profileId: Long, key: String) {
        runCatching {
            val row = graph.db.contentDao().movie(key) ?: return
            val search = graph.db.searchDao()
            search.unindexMovie(key)
            search.indexMovies(
                listOf(
                    tv.enktel.app.data.db.MovieFts(
                        rowId = 0L,
                        itemKey = row.key,
                        profileId = profileId,
                        body = listOf(
                            row.name, row.providerName, row.genre, row.cast, row.director,
                            row.studios, row.tags,
                            if (row.year > 0) row.year.toString() else "",
                        ).filter { it.isNotBlank() }.joinToString(" "),
                    ),
                ),
            )
        }
    }

    private suspend fun reindexSeries(graph: tv.enktel.app.AppGraph, profileId: Long, key: String) {
        runCatching {
            val row = graph.db.contentDao().oneSeries(key) ?: return
            val search = graph.db.searchDao()
            search.unindexSeries(key)
            search.indexSeries(
                listOf(
                    tv.enktel.app.data.db.SeriesFts(
                        rowId = 0L,
                        itemKey = row.key,
                        profileId = profileId,
                        body = listOf(
                            row.name, row.providerName, row.genre, row.cast, row.director,
                            row.studios, row.tags, row.plot,
                            if (row.year > 0) row.year.toString() else "",
                        ).filter { it.isNotBlank() }.joinToString(" "),
                    ),
                ),
            )
        }
    }

    /**
     * Record IMDb's id and, when OMDb knows one, its rating.
     *
     * Best-effort by design: this runs after the TMDB write has already
     * landed, so a title whose rating cannot be fetched keeps everything else
     * it just gained. Nothing here can fail the enrichment of a row.
     */
    private suspend fun applyImdb(
        omdb: OmdbClient,
        imdbId: String,
        knownRating: Double,
        write: suspend (String, Double, Int) -> Unit,
    ) {
        if (!TmdbClient.looksLikeImdbId(imdbId)) return
        // Already rated, so ask nobody. The ratings arrive through one shared
        // server-side key with a daily budget, and a sync now preserves what
        // was learned last time (see ContentRepository), so re-asking spends
        // that budget on an answer already held. IMDb ratings move by
        // hundredths over years — not data worth refreshing on a schedule.
        if (knownRating > 0) return
        val r = runCatching { omdb.rating(imdbId) }.getOrNull()
        write(imdbId, r?.rating ?: 0.0, r?.votes ?: 0)
    }

    private suspend fun lookupTmdbId(
        xtream: XtreamClient,
        profile: tv.enktel.app.data.db.Profile,
        kind: String,
        id: Long,
    ): Long? = runCatching {
        val info = when (kind) {
            "vod" -> xtream.vodInfo(profile, id).get("info")
            else -> xtream.seriesInfo(profile, id).get("info")
        }
        // Xtream sometimes returns tmdb / tmdb_id / imdb — try all.
        info.long("tmdb_id") ?: info.long("tmdb") ?: info.str("tmdb")?.toLongOrNull()
    }.getOrNull()

    private fun computeTags(title: String, genres: List<String>, keywords: List<String>): String {
        val tokens = buildList {
            addAll(TitleSanitizer.keywords(title))
            addAll(genres.map { it.lowercase() })
            addAll(keywords.map { it.lowercase() })
        }.distinct()
        val hits = UfoKeywords.matched(tokens)
        // Store the full keyword set (bounded) plus explicit UFO tag hits so
        // both the themed rails and general search can query the tags column.
        return (hits + keywords.map { it.lowercase() }).distinct().take(30).joinToString(",")
    }

    companion object {
        private const val TAG = "EnktelEnrich"
        const val WORK_NAME = "enktel_metadata_enrichment"
        private const val KEY_PROFILE_ID = "profile_id"
        private const val MOVIES_PER_RUN = 50
        private const val SERIES_PER_RUN = 30
        // Re-enrich anything older than 60 days so long-lived catalogues
        // still absorb TMDB updates (release date corrections, new keywords).
        private const val MAX_AGE_MS = 60L * 24 * 3600 * 1000

        /**
         * Bump this whenever the title matcher changes in a way that should
         * re-examine titles already enriched.
         *
         * 1 — the scored candidate ladder that replaced "search once, take
         * the first result", which is what makes `The300[FR]` resolve to
         * *300* and keeps `Taken` from becoming *Taken 2*.
         */
        private const val TITLE_PASS_VERSION = 1
        private const val RATE_LIMIT_DELAY_MS = 300L

        /**
         * The network the enrichment walk is allowed to run on.
         *
         * [wifiOnly] true pins it to an **unmetered** connection, so a phone
         * never spends its cellular allowance quietly enriching the whole
         * catalogue; false keeps the old "any connection" behaviour, which is
         * right for a mains-powered TV stick on a fixed line. Pure and public so
         * the policy is unit-testable without WorkManager.
         */
        fun networkTypeFor(wifiOnly: Boolean): androidx.work.NetworkType =
            if (wifiOnly) androidx.work.NetworkType.UNMETERED else androidx.work.NetworkType.CONNECTED

        /**
         * [wifiOnly] defaults to the mobile flavour's Wi-Fi-only policy. Callers
         * in a coroutine should pass `settings.enrichWifiOnlyNow()` so a user
         * override is honoured; the default keeps non-suspend callers correct
         * per flavour.
         */
        fun enqueueFor(
            context: Context,
            profileId: Long,
            wifiOnly: Boolean = tv.enktel.app.BuildConfig.FLAVOR == "mobile",
        ) = enqueue(context, profileId, delaySeconds = 3, policy = ExistingWorkPolicy.REPLACE, wifiOnly = wifiOnly)

        /** Continuation run. KEEP, not REPLACE — a REPLACE here would cancel
         *  the run that is scheduling it and the chain would stop dead. */
        private fun enqueueNext(context: Context, profileId: Long, wifiOnly: Boolean) =
            enqueue(context, profileId, delaySeconds = 20, policy = ExistingWorkPolicy.KEEP, wifiOnly = wifiOnly)

        private fun enqueue(
            context: Context,
            profileId: Long,
            delaySeconds: Long,
            policy: ExistingWorkPolicy,
            wifiOnly: Boolean,
        ) {
            val req = OneTimeWorkRequestBuilder<MetadataEnrichmentWorker>()
                .setInputData(Data.Builder().putLong(KEY_PROFILE_ID, profileId).build())
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setConstraints(
                    androidx.work.Constraints.Builder()
                        // CONNECTED, or UNMETERED when the user (or the mobile
                        // flavour's default) wants enrichment held to Wi-Fi. On
                        // the TV stick this stays CONNECTED: it is on a fixed
                        // line and "connected" is the only thing standing
                        // between the catalogue walk and a 1 GB device that is
                        // already low on memory or busy decoding a 1080p stream.
                        //
                        // Deliberately *not* requiresDeviceIdle: a TV stick is
                        // idle-by-OS-definition only when nobody is watching,
                        // and enrichment that only ever runs when the user is
                        // away never finishes on a box that gets unplugged.
                        // Storage and battery pressure are the real signals.
                        .setRequiredNetworkType(networkTypeFor(wifiOnly))
                        .setRequiresStorageNotLow(true)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(WORK_NAME, policy, req)
        }
    }
}
