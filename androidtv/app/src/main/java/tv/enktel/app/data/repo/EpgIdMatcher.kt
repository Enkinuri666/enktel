package tv.enktel.app.data.repo

import tv.enktel.app.data.epg.XmltvParser.GuideChannel

/**
 * Matches a playlist channel to a guide's tvg-id by name.
 *
 * A line's channels and a guide's `<channel>` entries describe the same
 * stations in different words — "Sky Sports Main Event", "UK: SKY SPORTS MAIN
 * EVENT FHD", "sky.sports.main.event.uk" — so a channel with no tvg-id, or one
 * whose id the guide never mentions, shows no programmes even when the guide
 * plainly carries it. This decides which guide id a channel should adopt, by
 * comparing the channel's name to every display-name (and the id itself) the
 * guide publishes.
 *
 * It reports how sure it is, because the EPG Finder applies the confident
 * matches on its own and must not write a wrong guide onto a channel:
 *  - [Tier.EXACT]  — the names are the same once case and punctuation go.
 *  - [Tier.STRONG] — the same once quality/packaging noise ("HD", "1080p") and
 *                    country prefixes go too; the meaningful words are identical.
 *  - [Tier.WEAK]   — a strong overlap but not an identity; a good guess to show,
 *                    not to apply unasked.
 *
 * Pure and built from a name list, so the tiering is a unit test rather than
 * something only a real guide and a real playlist together can exercise.
 */
object EpgIdMatcher {

    enum class Tier { EXACT, STRONG, WEAK }

    data class Match(val epgId: String, val tier: Tier) {
        /** EXACT and STRONG are safe to apply automatically; WEAK is a suggestion. */
        val confident: Boolean get() = tier == Tier.EXACT || tier == Tier.STRONG
    }

    /**
     * Noise that names the feed's packaging, not the channel. Dropped before the
     * STRONG comparison so "Sky Sports F1 HD" and "Sky Sports F1" are the same
     * station. Kept deliberately small — a word that distinguishes two real
     * channels ("extra", "2", "west") must survive.
     */
    private val NOISE = setOf(
        "hd", "sd", "fhd", "uhd", "qhd", "4k", "8k", "1080p", "1080", "720p", "720",
        "2160p", "hevc", "h264", "h265", "x264", "x265", "raw", "backup", "alt",
        "vip", "tv", "channel", "the",
    )

    /** A leading country/group code providers hang on everything: "UK:", "|US|", "EN -". */
    private val PREFIX = Regex(
        """^\s*(?:[\[|(]\s*[a-z]{2,4}\s*[\]|)]|[a-z]{2,4}\s*[:\-|])\s*""",
        RegexOption.IGNORE_CASE,
    )

    class Index internal constructor(
        internal val byExact: Map<String, String>,
        internal val byTokens: Map<String, String>,
        internal val tokenSets: List<Pair<String, Set<String>>>,
    )

    /**
     * Builds the lookup from a guide's channel directory.
     *
     * Each channel contributes its id and every display-name to the name maps,
     * so a match can land on any spelling the guide publishes. Earlier entries
     * win a collision, which keeps the result stable and favours the first,
     * usually canonical, listing.
     */
    fun buildIndex(guide: List<GuideChannel>): Index {
        val byExact = LinkedHashMap<String, String>()
        val byTokens = LinkedHashMap<String, String>()
        val tokenSets = ArrayList<Pair<String, Set<String>>>(guide.size)
        for (ch in guide) {
            val aliases = buildList {
                add(ch.id)
                addAll(ch.names)
            }
            var channelTokens: Set<String> = emptySet()
            for (alias in aliases) {
                // Not Map.putIfAbsent: that is API 24 and the app ships to 23.
                // `if (key !in map) map[key] = …` is the same "first spelling of
                // a channel wins" rule, on every supported device.
                val exact = exactKey(alias)
                if (exact.isNotEmpty() && exact !in byExact) byExact[exact] = ch.id
                val toks = significantTokens(alias)
                if (toks.isNotEmpty()) {
                    val tk = tokenKey(toks)
                    if (tk !in byTokens) byTokens[tk] = ch.id
                    if (toks.size > channelTokens.size) channelTokens = toks
                }
            }
            if (channelTokens.isNotEmpty()) tokenSets += ch.id to channelTokens
        }
        return Index(byExact, byTokens, tokenSets)
    }

    /**
     * The best guide id for [channelName], or null when nothing is close.
     *
     * [weakThreshold] is the Jaccard overlap below which a fuzzy match is not
     * even worth showing.
     */
    fun match(channelName: String, index: Index, weakThreshold: Double = 0.6): Match? {
        index.byExact[exactKey(channelName)]?.let { return Match(it, Tier.EXACT) }
        val toks = significantTokens(channelName)
        if (toks.isEmpty()) return null
        index.byTokens[tokenKey(toks)]?.let { return Match(it, Tier.STRONG) }
        // No identity — fall back to the closest token overlap.
        var bestId: String? = null
        var bestScore = 0.0
        for ((id, set) in index.tokenSets) {
            val inter = toks.count { it in set }
            if (inter == 0) continue
            val union = toks.size + set.size - inter
            val score = inter.toDouble() / union
            if (score > bestScore) { bestScore = score; bestId = id }
        }
        return if (bestId != null && bestScore >= weakThreshold) Match(bestId, Tier.WEAK) else null
    }

    /** Lowercased, alphanumerics only — "Sky Sports F1 HD" and "sky sports f1 hd". */
    private fun exactKey(raw: String): String =
        raw.lowercase().filter { it.isLetterOrDigit() }

    /** Meaningful, lowercased words: prefix and packaging noise removed. */
    private fun significantTokens(raw: String): Set<String> {
        val stripped = PREFIX.replace(raw, "")
        return stripped.lowercase()
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("")
            .split(' ')
            .filterTo(HashSet()) { it.isNotBlank() && it !in NOISE }
    }

    /** A stable key for a token set: sorted and joined, so order never matters. */
    private fun tokenKey(tokens: Set<String>): String = tokens.sorted().joinToString(" ")
}
