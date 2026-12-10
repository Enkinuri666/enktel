package tv.enktel.app.data.metadata

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Decides whether a TMDB search result is actually the title we asked about.
 *
 * ### The rule this file is built around
 *
 * A wrong match is far worse than no match. A film left with its provider's
 * ugly name is ugly; a film relabelled as a different film is a lie, and it
 * propagates — the poster, the plot, the cast, the rating and the "more like
 * this" rail all follow the id, so one bad acceptance corrupts an entire
 * details page and the viewer has no way to tell.
 *
 * TMDB's search ranks by popularity and always answers with something, so
 * taking the first result is exactly the mistake that produces those pages.
 * `The300[FR]` searched verbatim returns films about France; a query bold
 * enough to find the real one is also bold enough to find the wrong one.
 * Hence a score, and a threshold the score has to clear.
 *
 * ### What the score is made of
 *
 * Title agreement does nearly all the work, measured two ways because the two
 * fail differently: edit distance catches a typo or a missing article but
 * punishes word order, and token overlap survives reordering but ignores
 * spelling. A year that matches is strong confirmation and a year that misses
 * by more than one is strong evidence against. Popularity is used only to
 * break ties between results that already agree, never to lift one over the
 * threshold.
 */
object TitleMatch {

    /**
     * How closely a result has to agree before its title is adopted.
     *
     * Tuned against the failure that matters: `The 300` must find *300*, and
     * nothing must relabel a film it merely resembles. Everything below this
     * is left alone — the row keeps the provider's name and will be tried
     * again on a later pass, which costs one request and risks nothing.
     */
    const val ACCEPT = 0.82

    /**
     * Enough agreement to trust the id for artwork and a plot, but not enough
     * to rename anything.
     *
     * The two decisions are not the same size. Adopting a plot that turns out
     * to belong to a near neighbour is a bad paragraph on one page; adopting
     * its title makes the film unfindable under its own name.
     */
    const val ENRICH = 0.62

    /** A result, reduced to what deciding needs. */
    data class Hit(
        val tmdbId: Long,
        val title: String,
        /** TMDB's original-language title, when it differs. Blank otherwise. */
        val originalTitle: String = "",
        val year: Int = 0,
        val popularity: Double = 0.0,
    )

    /** The chosen result and how sure we are. */
    data class Verdict(val hit: Hit, val score: Double) {
        /** Good enough to replace the provider's title with [Hit.title]. */
        val renames: Boolean get() = score >= ACCEPT

        /** Good enough to take the artwork, plot and cast from. */
        val enriches: Boolean get() = score >= ENRICH
    }

    /**
     * Strip a title down to the part worth comparing.
     *
     * Accents folded, punctuation dropped, leading articles removed, numbers
     * written as words turned into digits, everything lowercased. Both sides
     * go through this, so the conversions do not have to be the ones a human
     * would choose — only the same on both sides. That symmetry is what lets
     * `Ocean's Eleven` and `Oceans 11` compare equal without either being
     * rewritten in the database.
     */
    fun normalise(raw: String): String {
        val folded = java.text.Normalizer.normalize(raw.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{Mn}+"), "")
        val plain = folded
            // An ampersand is a word, and the two sides spell it differently
            // constantly: `Fast & Furious` against `Fast and Furious`. As a
            // space it made them disagree, which is the opposite of the job.
            .replace("&", " and ")
            // Apostrophes are deleted rather than spaced. Spacing them split
            // `Ocean's` into `ocean s`, which no longer matched `Oceans` —
            // and the possessive is exactly where the two sides differ.
            .replace(Regex("['\u2019\u02BC\u00B4]"), "")
            .replace(Regex("[^a-z0-9]+"), " ")
            .trim()
        val digits = NumberWords.digitise(plain)
        // "The", "A" and "An" at the front only. In the middle they are real
        // words, and TMDB and the provider disagree about the leading one
        // constantly — "The Thing" against "Thing", "A Quiet Place" against
        // "Quiet Place".
        return digits.replace(Regex("^(the|a|an) "), "")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /** The words of an already-normalised title, for the overlap half. */
    private fun words(normalised: String): Set<String> =
        normalised.split(' ').filter { it.isNotBlank() }.toSet()

    /**
     * How much two token sets share, 0 to 1.
     *
     * Over the smaller set rather than the union, because the two sides are
     * routinely different lengths — a provider title is often a prefix of the
     * real one, or the real one carries a subtitle the provider dropped — and
     * a Jaccard index punishes that as though it were disagreement.
     */
    internal fun overlap(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        val shared = a.count { it in b }
        return shared.toDouble() / min(a.size, b.size)
    }

    /**
     * Levenshtein distance as a 0–1 similarity.
     *
     * Two rows rather than a full matrix: these are titles, but a catalogue
     * has six figures of them and each one is compared against several
     * results, so the allocation is worth avoiding.
     */
    internal fun closeness(a: String, b: String): Double {
        if (a == b) return 1.0
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = min(min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val swap = prev; prev = cur; cur = swap
        }
        val distance = prev[b.length]
        return 1.0 - distance.toDouble() / max(a.length, b.length)
    }

    /**
     * Score [hit] against the title we were looking for, 0 to 1.
     *
     * [wantYear] is the year the catalogue claimed, or 0 when it claimed
     * none — which is common, and must not be read as "the year 0 does not
     * match", or every title on an undated line would be rejected.
     */
    fun score(want: String, wantYear: Int, hit: Hit): Double {
        val wanted = normalise(want)
        if (wanted.isBlank()) return 0.0
        // Both of TMDB's titles are tried and the better one counts. A
        // catalogue that lists a film under its original-language name is
        // right about the film and would otherwise score as a stranger.
        val titleScore = listOfNotNull(hit.title, hit.originalTitle.ifBlank { null })
            .maxOf { titleAgreement(wanted, it) }

        val yearAdjust = when {
            wantYear <= 0 || hit.year <= 0 -> 0.0
            // One year either way: release dates differ by territory, and
            // catalogues date a film by when the line got it.
            abs(wantYear - hit.year) <= 1 -> 0.06
            abs(wantYear - hit.year) <= 3 -> -0.10
            // Far enough apart to be a different film with the same
            // name — Dune 1984 against Dune 2021, Heat 1995 against a
            // remake. The penalty is sized to land such a hit below
            // [ENRICH] as well as below [ACCEPT]: taking the wrong film's
            // plot is not a smaller mistake than taking its title when
            // there is no right film in the results at all.
            else -> -0.45
        }
        // Enough to order two results that agree equally well, never enough
        // to carry one over the threshold on its own.
        val fame = min(hit.popularity, 100.0) / 100.0 * 0.02

        return (titleScore + yearAdjust + fame).coerceIn(0.0, 1.0)
    }

    private fun titleAgreement(wantedNormalised: String, candidate: String): Double {
        val other = normalise(candidate)
        if (other.isBlank()) return 0.0
        if (wantedNormalised == other) return 1.0
        val edit = closeness(wantedNormalised, other)
        val shared = overlap(words(wantedNormalised), words(other))
        // Weighted towards edit distance: it is the stricter of the two, and
        // token overlap alone would call "The Thing" and "Thing 2" the same
        // film.
        return 0.6 * edit + 0.4 * shared
    }

    /**
     * The best of [hits] for [want], or null when none is worth considering.
     *
     * Returns the verdict even when it is below [ACCEPT], so the caller can
     * take the weaker decision ([Verdict.enriches]) without searching again.
     */
    fun best(want: String, wantYear: Int, hits: List<Hit>): Verdict? =
        hits.map { Verdict(it, score(want, wantYear, it)) }
            .maxByOrNull { it.score }
            ?.takeIf { it.score > 0.0 }

    /**
     * Whether [canonical] is actually an improvement on [provider].
     *
     * A rename that only changes capitalisation or punctuation is churn: it
     * rewrites a row, invalidates a cache and shows the viewer a title they
     * cannot tell from the old one. A rename is only worth making when the
     * two differ in their words.
     */
    fun worthRenaming(provider: String, canonical: String): Boolean {
        if (canonical.isBlank()) return false
        if (provider == canonical) return false
        return normalise(provider) != normalise(canonical)
    }
}
