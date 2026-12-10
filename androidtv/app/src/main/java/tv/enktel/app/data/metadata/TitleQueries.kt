package tv.enktel.app.data.metadata

/**
 * Turns a provider's title into the handful of strings worth asking TMDB for.
 *
 * ### Why a ladder rather than one clean-up
 *
 * [TitleSanitizer] exists to make a title readable, and it is deliberately
 * cautious: a wrong strip renames a film, so it only removes what is provably
 * junk. That is the right rule for the name on screen and the wrong one for a
 * search query, where a failed search costs nothing and can simply be
 * followed by a bolder one.
 *
 * So this produces an ordered list. The first entry is the most faithful
 * reading of the title, each one after it is more aggressive, and the caller
 * stops at the first that comes back with a confident match. The titles that
 * motivated this —
 *
 * ```
 * The300[FR]              → "The300", "The 300", "the 300"
 * the_threehundred(Eng)   → "the threehundred", "the 300"
 * Interstellar.2014.1080p → "Interstellar 2014", "Interstellar"
 * ```
 *
 * — are each unsearchable as sent and each findable two or three rungs down.
 *
 * ### What is deliberately not here
 *
 * No attempt to guess a franchise, pick a "likelier" film or reach for a
 * second provider. The queries are mechanical transformations of the string in
 * hand; deciding whether an answer is the right one is [TitleMatch]'s job, and
 * keeping the two apart is what stops a bold query from quietly adopting a
 * wrong film.
 */
object TitleQueries {

    /** Years outside this are not release years; they are resolutions, ids or noise. */
    private const val FIRST_FILM_YEAR = 1888

    /**
     * A year in the title, or 0.
     *
     * Bracketed first — `(2014)` is unambiguous — then a bare four-digit run
     * that is not part of a longer number. The upper bound is generous
     * because catalogues list films before they are released, and the lower
     * bound is the first film ever made, so `1080` and `2160` cannot be read
     * as years however they are punctuated.
     */
    fun yearIn(raw: String, thisYear: Int): Int {
        val ceiling = thisYear + 2
        bracketedYear.findAll(raw).forEach { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return@forEach
            if (y in FIRST_FILM_YEAR..ceiling) return y
        }
        bareYear.findAll(raw).forEach { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return@forEach
            if (y in FIRST_FILM_YEAR..ceiling) return y
        }
        return 0
    }

    private val bracketedYear = Regex("""[\[(](\d{4})[\])]""")
    private val bareYear = Regex("""(?<!\d)(\d{4})(?!\d)""")

    /**
     * A bracketed or delimited tag of up to five letters, anywhere in the
     * title: `[FR]`, `(Eng)`, `|MULTI|`, `{AR}`.
     *
     * [TitleSanitizer] only strips these at the start, because that is where
     * a country prefix goes and because a leading strip cannot swallow the
     * title's last word. Here the whole string is fair game — the two titles
     * that prompted this feature both carry the tag at the end — and the
     * length cap is what keeps it from eating a real parenthetical.
     */
    private val shortBracketTag = Regex("""[\[({|]\s*[A-Za-z]{1,5}\s*[\])}|]""")

    /** A trailing year in brackets, dropped once the year has been read off it. */
    private val bracketedAnything = Regex("""[\[({][^\])}]{0,24}[\])}]""")

    /**
     * A short tag fenced off at the end by a pipe or a slash: `Arrival |EN`.
     *
     * Needed because [TitleSanitizer] strips a trailing `|` as stray
     * punctuation, which leaves the tag unbalanced and invisible to
     * [shortBracketTag] — `Arrival |EN|` became `Arrival |EN` and got no
     * further.
     *
     * A pipe or a slash only, never a hyphen or a dash: those are title
     * characters, and `Mad Max - Fury` would lose its last word. The
     * preceding space is required too, so `Spider-Man` is not a candidate
     * for it in the first place.
     */
    private val trailingFencedTag = Regex("""\s[|/]\s*[A-Za-z]{1,5}\s*$""")

    /**
     * Digits glued to the end of a word: `The300`, `Rocky4`, `Apollo13`.
     *
     * Only when the digits run to the end of the token. That one condition is
     * what protects `Se7en`, `Ni3ht` and every other title with a digit
     * standing in for a letter — in those the digits sit inside the word, so
     * the boundary this looks for is not there.
     */
    private val gluedTrailingDigits = Regex("""\b([A-Za-z]{2,})(\d{1,4})\b""")

    /**
     * The queries to try, in order, most faithful first.
     *
     * Never empty while [raw] has any letters or digits in it: the last
     * resort is the sanitised title itself.
     */
    fun candidates(raw: String, thisYear: Int): List<String> {
        val out = LinkedHashSet<String>()

        fun offer(s: String) {
            val t = s.replace(Regex("\\s{2,}"), " ").trim().trim('-', '|', ':', '.', ',', '_')
            if (t.length >= 2 && t.any { it.isLetterOrDigit() }) out += t
        }

        val sanitised = TitleSanitizer.clean(raw)
        offer(sanitised)

        // Underscores and dots as word separators, with none of
        // TitleSanitizer's "at least two of them" caution. It needs that
        // caution because it is renaming something; a query does not.
        val despaced = sanitised
            .replace('_', ' ')
            .let { if (' ' !in it && it.count { c -> c == '.' } >= 1) it.replace('.', ' ') else it }
        offer(despaced)

        // The year the title carries is better passed as TMDB's year filter
        // than left in the query, where it is just two more tokens to match.
        val year = yearIn(despaced, thisYear)
        val withoutTags = shortBracketTag.replace(despaced, " ")
        offer(withoutTags)

        val withoutBrackets = trailingFencedTag
            .replace(bracketedAnything.replace(withoutTags, " "), " ")
        offer(withoutBrackets)

        val withoutYear = if (year > 0) {
            withoutBrackets.replace(Regex("""(?<!\d)$year(?!\d)"""), " ")
        } else {
            withoutBrackets
        }
        offer(withoutYear)

        val split = gluedTrailingDigits.replace(withoutYear) { m ->
            "${m.groupValues[1]} ${m.groupValues[2]}"
        }
        offer(split)

        offer(NumberWords.digitise(split.lowercase()))

        // Last resort: the first few words. Providers append things no rule
        // anticipates — a reseller's name, a package label — and a title's
        // own words come first, so a prefix is the one query that is still
        // worth a try. Gated on there being enough words that a prefix is
        // actually shorter, or it is a duplicate of the line above.
        val words = split.split(' ').filter { it.isNotBlank() }
        if (words.size > 4) offer(words.take(4).joinToString(" "))

        return out.toList()
    }
}
