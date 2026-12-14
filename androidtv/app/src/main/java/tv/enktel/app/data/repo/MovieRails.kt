package tv.enktel.app.data.repo

import tv.enktel.app.data.db.Movie

/**
 * The rules behind the home rails, as pure functions over a catalogue.
 *
 * ## Why these are not methods on [RecommendationsRepository]
 *
 * They used to be, and every rule ended up written twice: once in the
 * standalone `trending()` / `newThisWeek()` helper, and again inline in
 * `homeRails()`, which loads the catalogue once and computes everything in a
 * single pass rather than paying for thirteen full table reads.
 *
 * Two copies of a rule drift, and these had. "Trending" ordered by
 * `rating + addedAt / 1_000_000` in the helper and by `rating desc, year desc`
 * inline — so the voice assistant's "what's trending" answered with a
 * different list from the Trending rail on Home, under the same name. The mood
 * rails matched on `genre` alone in the helper and on `genre + tags` inline,
 * so one saw TMDB keywords and the other did not.
 *
 * This is the third time that shape of bug has surfaced in this codebase
 * (Coming Soon and Latest Releases were the first two). One rule, one place,
 * and it is a pure function so it can actually be tested — there is no device
 * in this build environment, so anything requiring Room or a Flow is not.
 */
object MovieRails {

    /**
     * Final tie-break for every rail.
     *
     * Rating and year both tie constantly on a real catalogue — hundreds of
     * titles share a round rating, and a decade only has ten years in it — and
     * a comparator that leaves those ties unresolved returns whatever order it
     * was handed. That is stable only for as long as the query feeding it is,
     * so a rail can silently reshuffle when an unrelated query changes. The
     * row key is unique and immutable, so ending on it makes every rail
     * deterministic for a given catalogue, whatever order it arrives in.
     */
    private val byKey = compareBy<Movie> { it.key }

    /** Titles worth putting on a rail at all: they need art to render. */
    fun renderable(all: List<Movie>): List<Movie> = all.filter { it.poster.isNotBlank() }

    /** Rating floor for [trending] — "good", not merely "rated". */
    const val TRENDING_MIN_RATING = 6.5

    /** Rating floor for [topPicks] — the curated cut. */
    const val TOP_PICKS_MIN_RATING = 7.0

    /** How recent an arrival counts as "new this week". */
    const val NEW_WINDOW_DAYS = 14L

    /**
     * Trending — well-rated first, newest as the tie-break.
     *
     * A catalogue commonly has hundreds of titles sharing a round rating, so
     * without a deterministic tie-break the rail reshuffles between reads and
     * looks broken.
     */
    fun trending(renderable: List<Movie>): List<Movie> = renderable
        .filter { it.rating >= TRENDING_MIN_RATING }
        .sortedWith(compareByDescending<Movie> { it.rating }.thenByDescending { it.year }.then(byKey))

    /**
     * Top Picks — TMDB-enriched and highly rated, regardless of recency.
     *
     * `enrichedAt > 0` matters: an un-enriched row's rating comes from the
     * panel and is frequently a placeholder, so including those would fill a
     * "best of" rail with whatever the provider happened to type.
     */
    fun topPicks(renderable: List<Movie>): List<Movie> = renderable
        .filter { it.enrichedAt > 0 && it.rating >= TOP_PICKS_MIN_RATING }
        .sortedWith(compareByDescending<Movie> { it.rating }.thenByDescending { it.year }.then(byKey))

    /**
     * New This Week — by the panel's own `added` stamp, which is in *seconds*.
     *
     * Distinct from the Just Added rail, which uses `firstSeenAt` and means
     * "new to this line". This one means "the provider says it is new", and on
     * an M3U line, where no `added` field exists at all, it is empty.
     */
    fun newThisWeek(renderable: List<Movie>, nowSec: Long): List<Movie> {
        val cutoff = nowSec - NEW_WINDOW_DAYS * 24 * 60 * 60
        return renderable
            .filter { it.addedAt > cutoff }
            .sortedWith(compareByDescending<Movie> { it.addedAt }.then(byKey))
    }

    /**
     * Latest Releases — newest by *release year*, not by arrival.
     *
     * Sorting this by `addedAt` is what made it a third name for the
     * recently-added query and put the same handful of titles in three rails
     * at once. Year is the only release signal a catalogue row carries; ties
     * break on arrival so the freshest within a year leads.
     */
    fun latestReleases(renderable: List<Movie>): List<Movie> = renderable
        .filter { it.year > 0 }
        .sortedWith(compareByDescending<Movie> { it.year }.thenByDescending { it.addedAt }.then(byKey))

    /**
     * Coming Soon — release year strictly in the future.
     *
     * Usually empty, and correctly so: everything in a catalogue is already
     * playable. `year >= currentYear` was the old rule and it matched every
     * film released earlier the same year, which is how a "coming soon" rail
     * filled up with things you could watch immediately. The genuine
     * upcoming-titles feed lives in [EnktelFeed].
     */
    fun comingSoon(renderable: List<Movie>, currentYear: Int): List<Movie> = renderable
        .filter { it.year > currentYear }
        .sortedWith(compareByDescending<Movie> { it.year }.thenByDescending { it.addedAt }.then(byKey))

    /** Top Rated — purely by rating. "Genuinely good", ignoring recency. */
    fun topRated(renderable: List<Movie>): List<Movie> = renderable
        .filter { it.rating > 0 }
        .sortedWith(compareByDescending<Movie> { it.rating }.thenByDescending { it.year }.then(byKey))

    /**
     * Documentaries, by genre rather than by subject keyword.
     *
     * The keyword-matched version only ever surfaced documentaries about one
     * specific topic, so it was empty on most catalogues.
     */
    fun documentaries(renderable: List<Movie>): List<Movie> = renderable
        .filter { it.genre.contains("documentar", ignoreCase = true) }
        .sortedWith(compareByDescending<Movie> { it.year }.thenByDescending { it.addedAt }.then(byKey))

    /**
     * A mood rail: keyword match over genre *and* TMDB tags, above a floor.
     *
     * Searching tags as well as genre is the point — IPTV genre metadata is
     * patchy and often a single word, so a genre-only match leaves most mood
     * rails empty on a real catalogue.
     */
    fun mood(renderable: List<Movie>, keywords: List<String>, minRating: Double): List<Movie> =
        renderable
            .filter { it.rating >= minRating }
            .filter { m ->
                val hay = (m.genre + " " + m.tags).lowercase()
                keywords.any { it in hay }
            }
            .sortedWith(compareByDescending<Movie> { it.rating }.thenByDescending { it.year }.then(byKey))

    // ---- the v1.109 home refresh ------------------------------------------

    /** How many titles the Top 10 rail claims. The name is the promise. */
    const val TOP_10 = 10

    /** Rating floor for [top10]: a chart of the good, not of the rated. */
    const val TOP_10_MIN_RATING = 6.5

    /**
     * Top 10 — the ten best-rated *recent* films on this line.
     *
     * Trending used to be every title rated 6.5 or more, best first, which on a
     * real line is several hundred films and is the same list as Top Rated with
     * a different name. A chart is short and current: the last three release
     * years, best first. A classics-heavy line with fewer than ten recent
     * titles falls back to the all-time order so the rail still fills.
     */
    fun top10(renderable: List<Movie>, currentYear: Int): List<Movie> {
        val rated = renderable.filter { it.rating >= TOP_10_MIN_RATING }
        val recent = rated.filter { it.year >= currentYear - 2 }
        val pool = if (recent.size >= TOP_10) recent else rated
        return pool
            .sortedWith(compareByDescending<Movie> { it.rating }.thenByDescending { it.year }.then(byKey))
            .take(TOP_10)
    }

    /**
     * Words in a category name that mark it as from the former Yugoslavia.
     *
     * Panels label regional content in their own shorthand — "EX-YU | FILMOVI",
     * "EXYU SERIJE", "HR | Domaći filmovi", "BALKAN MOVIES", "SRB FILMOVI" —
     * so this is a list of whole words rather than one spelling. Two-letter
     * country codes are matched as whole words only, so "HR" does not fire on
     * "THRILLER" and "BA" does not fire on "BASKETBALL".
     */
    private val EX_YU_WORDS = setOf(
        "EXYU", "YU", "BALKAN", "BALKANS", "BALKANSKI", "HR", "CRO", "HRV", "SRB", "RS", "BIH",
        "MKD", "SLO", "MNE", "CG", "HRVATSKA", "HRVATSKI", "SRBIJA", "BOSNA", "CROATIA", "SERBIA",
        "BOSNIA", "SLOVENIJA", "MAKEDONIJA", "DOMACI", "DOMACE", "DOMACA",
    )

    /**
     * Is this catalogue category regional (ex-Yu) content?
     *
     * Diacritics are folded first ("Domaći" → "DOMACI") and "EX-YU", "EX YU"
     * and "EX.YU" are joined, so every spelling meets the same word list.
     */
    fun isExYuCategory(name: String): Boolean {
        val folded = java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
            .replace('Đ', 'D').replace('đ', 'd')
            .uppercase()
            .replace(Regex("EX[\\s.\\-_]*YU"), "EXYU")
        return folded.split(Regex("[^A-Z]+")).any { it in EX_YU_WORDS }
    }

    /**
     * From the Balkans — regional films, best and newest first.
     *
     * [exYuCategoryIds] are the vod category ids whose names pass
     * [isExYuCategory]; the catalogue row carries only the id.
     */
    fun exYu(renderable: List<Movie>, exYuCategoryIds: Set<String>): List<Movie> =
        if (exYuCategoryIds.isEmpty()) emptyList() else renderable
            .filter { it.categoryId in exYuCategoryIds }
            .sortedWith(
                compareByDescending<Movie> { it.year }
                    .thenByDescending { it.rating }
                    .thenByDescending { it.firstSeenAt }
                    .then(byKey),
            )

    /** How many titles the Featured banner rotates through. */
    const val FEATURED = 6

    /**
     * What the Featured banner shows, picked fresh each day.
     *
     * It was the viewer's favourites followed by the most recently added
     * films, so anyone with a favourite saw the same film lead Home every day
     * for as long as it stayed a favourite. Now:
     *
     * 1. Two titles new to the line since the last sync ([justAdded]), because
     *    "what's new" is why people open the app.
     * 2. Well-rated recent films (7+ from the last three release years),
     *    rotated by [dayOfYear] so the set changes every day but holds still
     *    for the day.
     * 3. One favourite, last, so it is still there without leading every time.
     * 4. Anything well rated, to fill a thin catalogue.
     *
     * Within each source, titles with real 16:9 backdrop art come first: a
     * banner cropped out of a portrait poster is the weakest thing on Home.
     */
    fun featured(
        renderable: List<Movie>,
        justAdded: List<Movie>,
        favourites: List<Movie>,
        currentYear: Int,
        dayOfYear: Int,
        limit: Int = FEATURED,
    ): List<Movie> {
        val out = LinkedHashMap<String, Movie>()
        val artFirst = compareByDescending<Movie> { it.backdrop.isNotBlank() }
        fun take(list: List<Movie>, n: Int) {
            var added = 0
            for (m in list) {
                if (out.size >= limit || added >= n) return
                if (m.poster.isBlank() || m.key in out) continue
                out[m.key] = m
                added++
            }
        }
        take(justAdded.sortedWith(artFirst), 2)
        val best = renderable
            .filter { it.rating >= 7.0 && it.year >= currentYear - 2 }
            .sortedWith(artFirst.thenByDescending { it.rating }.then(byKey))
        if (best.isNotEmpty()) {
            // Rotate inside the art-first half so the daily turn never swaps a
            // backdrop for a cropped poster.
            val withArt = best.filter { it.backdrop.isNotBlank() }
            val head = withArt.ifEmpty { best }
            val shift = Math.floorMod(dayOfYear * 3, head.size)
            take(head.drop(shift) + head.take(shift) + (best - head.toSet()), limit - 1 - out.size)
        }
        take(favourites.sortedWith(artFirst), 1)
        take(topRated(renderable).sortedWith(artFirst), limit)
        return out.values.toList()
    }

    // The mood keyword sets, named so both the rail and any future caller use
    // the same definition of what "gritty" means.
    val MOOD_FAST_PACED = listOf("action", "adventure", "thriller", "war", "crime")
    val MOOD_GRITTY = listOf("crime", "thriller", "noir", "mystery", "drama")
    val MOOD_MIND_BENDING = listOf("sci-fi", "science", "mystery", "thriller", "fantasy")
    val MOOD_LATE_NIGHT = listOf("comedy", "sitcom", "family", "romance", "animation")
    val MOOD_FEEL_GOOD = listOf("animation", "family", "romance", "music", "biography")
}
