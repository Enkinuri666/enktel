package tv.enktel.app.data.repo

import tv.enktel.app.data.epg.ChannelCountry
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
 * Both sides go through the same normalisation before they are compared:
 *  - styling folded away: small capitals, superscript "ᴴᴰ", accents, full-width
 *    letters ([ChannelCountry.fold]);
 *  - every leading country/group prefix removed ("AU||", "|EX-YU|", "HR:",
 *    "[UK]", "VIP|"), and remembered as a country hint;
 *  - quality and packaging words dropped (HD, FHD, 4K, UHD, HEVC, 50fps, RAW…);
 *  - number words read as numbers ("Channel Nine" = "Channel 9", "BBC One" =
 *    "BBC 1") and letters split from digits ("HRT1" = "HRT 1");
 *  - a tvg-id is read as a name too: "Channel9.au" is "Channel 9", in "au".
 *
 * It reports how sure it is, because the EPG Finder applies the confident
 * matches on its own and must not write a wrong guide onto a channel:
 *  - [Tier.EXACT]  — the names are the same once case and punctuation go.
 *  - [Tier.STRONG] — the meaningful words are identical once the noise goes.
 *  - [Tier.FUZZY]  — nearly identical (most words shared, every number the
 *                    same, no other guide channel as close, country agrees).
 *  - [Tier.WEAK]   — a partial overlap, or the right name in the wrong country;
 *                    a guess to show, never to apply unasked.
 *
 * When several guide channels share a name, the one from the channel's own
 * country wins, then one that actually carries programmes, then the first
 * listed. Pure and built from a name list, so all of this is a unit test rather
 * than something only a real guide and a real playlist together can exercise.
 */
object EpgIdMatcher {

    enum class Tier { EXACT, STRONG, FUZZY, WEAK }

    data class Match(val epgId: String, val tier: Tier) {
        /** EXACT, STRONG and FUZZY are safe to apply automatically; WEAK is a suggestion. */
        val confident: Boolean get() = tier != Tier.WEAK
    }

    /**
     * Noise that names the feed's packaging, not the channel. Dropped before the
     * comparison so "Sky Sports F1 HD" and "Sky Sports F1" are the same station.
     * Kept deliberately small — a word that distinguishes two real channels
     * ("extra", "2", "west") must survive.
     */
    private val NOISE = setOf(
        "hd", "sd", "fhd", "uhd", "qhd", "hdr", "hq", "lq", "4k", "8k", "hevc", "h264",
        "h265", "x264", "x265", "raw", "backup", "alt", "vip", "tv", "channel", "the",
        "and", "live", "multi", "geo", "blocked", "fps", "hdtv", "sdtv", "uhdtv", "4kuhd",
    )

    /**
     * The part of [NOISE] that is only picture quality. Dropped from the
     * compact form too, where words like "tv" and "channel" have to stay:
     * "redbulltv.au" is "Red Bull TV", and "channel9brisbane.au" is "Channel 9
     * Brisbane".
     */
    private val QUALITY = setOf(
        "hd", "sd", "fhd", "uhd", "qhd", "hdr", "hq", "lq", "4k", "8k", "hevc", "h264",
        "h265", "x264", "x265", "raw", "backup", "alt", "vip", "fps", "4kuhd",
    )

    /** Packaging written as a number: 1080p, 720i, 50fps, 2160p, 60hz. */
    /** "AMC+", "Disney+": the plus is part of the brand. */
    private val PLUS_AFTER_WORD = Regex("""(?<=[a-z])\+""")
    private val NUMERIC_NOISE = Regex("""^\d{3,4}[pi]$|^\d{2,3}(fps|hz)$|^[hx]26[45]$|^[48]k$""")

    private val NUMBER_WORDS = mapOf(
        "one" to "1", "two" to "2", "three" to "3", "four" to "4", "five" to "5",
        "six" to "6", "seven" to "7", "eight" to "8", "nine" to "9", "ten" to "10",
    )

    /**
     * Country codes read off the end of a name. Not every code: "me", "no",
     * "it", "in", "is", "my" and "be" end plenty of real channel names as words.
     */
    private val TRAILING_CODES = setOf(
        "hr", "rs", "ba", "si", "mk", "al", "uk", "gb", "us", "au", "ca", "nz", "ie", "de",
        "fr", "es", "pt", "nl", "pl", "hu", "ro", "bg", "gr", "tr", "ch", "se", "dk", "fi",
        "cro", "srb", "bih", "exyu", "usa",
    )

    /** A quality tag welded onto the end of an id: "hrt1hd", "skynews4k". */
    private val QUALITY_TAIL = Regex("""(?<=[a-z0-9])(hd|fhd|uhd|sd|4k)$""")

    private val CAMEL = Regex("""(?<=[a-z])(?=[A-Z])""")
    private val LETTER_DIGIT = Regex("""(?<=[a-z])(?=\d)|(?<=\d)(?=[a-z])""")

    /** One guide channel, as the index holds it. */
    internal class Entry(val id: String, val country: String?, val order: Int)

    /** One spelling of a guide channel: a display-name, or its id read as a name. */
    internal class Alias(val entry: Entry, val tokens: Set<String>, val numbers: Set<String>)

    class Index internal constructor(
        internal val byExact: Map<String, List<Entry>>,
        internal val byTokens: Map<String, List<Entry>>,
        internal val byCompact: Map<String, List<Entry>>,
        internal val aliases: List<Alias>,
        internal val postings: Map<String, IntArray>,
    ) {
        /** How many guide channels the index was built from. */
        val size: Int get() = aliases.asSequence().map { it.entry }.distinct().count()
    }

    /**
     * Builds the lookup from a guide's channel directory.
     *
     * Each channel contributes its id and every display-name, so a match can
     * land on any spelling the guide publishes. When two guides (or a guide and
     * the line's own working channels) are combined, pass them in preference
     * order: an earlier entry wins a collision that nothing else settles.
     */
    fun buildIndex(guide: List<GuideChannel>): Index {
        val byExact = LinkedHashMap<String, MutableList<Entry>>()
        val byTokens = LinkedHashMap<String, MutableList<Entry>>()
        val byCompact = LinkedHashMap<String, MutableList<Entry>>()
        val aliases = ArrayList<Alias>(guide.size * 2)
        val seen = HashMap<String, Entry>()
        for (ch in guide) {
            if (ch.id.isBlank()) continue
            // One entry per id, however many guides list it.
            val entry = seen.getOrPut(ch.id) { Entry(ch.id, ChannelCountry.fromEpgId(ch.id), seen.size) }
            val spellings = ArrayList<Pair<String, Boolean>>(ch.names.size + 1)
            spellings += ch.id to true
            ch.names.forEach { spellings += it to false }
            for ((spelling, isId) in spellings) {
                for (key in exactKeys(spelling, isId)) addTo(byExact, key, entry)
                val norm = normalise(spelling, isId)
                if (norm.compact.length >= 2) addTo(byCompact, norm.compact, entry)
                if (norm.tokens.isEmpty()) continue
                addTo(byTokens, tokenKey(norm.tokens), entry)
                aliases += Alias(entry, norm.tokens, norm.numbers)
            }
        }
        val postingLists = HashMap<String, MutableList<Int>>()
        aliases.forEachIndexed { i, a -> a.tokens.forEach { postingLists.getOrPut(it) { ArrayList() }.add(i) } }
        return Index(byExact, byTokens, byCompact, aliases, postingLists.mapValues { it.value.toIntArray() })
    }

    private fun addTo(map: MutableMap<String, MutableList<Entry>>, key: String, entry: Entry) {
        val list = map.getOrPut(key) { ArrayList(1) }
        if (list.none { it === entry }) list += entry
    }

    /**
     * The best guide id for [channelName], or null when nothing is close.
     *
     * [countryHints] are the countries the channel is known to be from (read
     * with [ChannelCountry.hints] from its name and category); the name's own
     * prefix is always read as well. [preferred] are ids known to carry
     * programmes, used to break a tie. [weakThreshold] is the word overlap below
     * which a loose match is not even worth showing.
     */
    fun match(
        channelName: String,
        index: Index,
        weakThreshold: Double = 0.6,
        countryHints: Set<String> = emptySet(),
        preferred: Set<String> = emptySet(),
    ): Match? {
        val norm = normalise(channelName, isId = false)
        val hints = LinkedHashSet<String>().apply { addAll(norm.countries); addAll(countryHints) }

        for (key in exactKeys(channelName, isId = false)) {
            index.byExact[key]?.let { pick(it, hints, preferred, Tier.EXACT)?.let { m -> return m } }
        }
        if (norm.tokens.isEmpty()) return null
        index.byTokens[tokenKey(norm.tokens)]?.let { pick(it, hints, preferred, Tier.STRONG)?.let { m -> return m } }
        // The words run together, as a guide that publishes only ids spells
        // them: "|CRO| HRT 1 ᴴᴰ" is "hrt1", which is "hrt1.hr".
        if (norm.compact.length >= 3) {
            index.byCompact[norm.compact]?.let { pick(it, hints, preferred, Tier.STRONG)?.let { m -> return m } }
        }
        return fuzzy(norm, index, hints, preferred, weakThreshold)
    }

    /**
     * Chooses among guide channels that all match the name equally well.
     *
     * Country first: one from the channel's own country, else one whose id names
     * no country. When every candidate names a *different* country, the name is
     * right but the station is not — "Channel 9" on an Australian line is not
     * "Channel9.ca" — so it comes back WEAK and is not applied. Then a channel
     * that carries programmes over one that does not, then guide order.
     */
    private fun pick(candidates: List<Entry>, hints: Set<String>, preferred: Set<String>, tier: Tier): Match? {
        if (candidates.isEmpty()) return null
        fun best(list: List<Entry>): Entry = list.firstOrNull { it.id in preferred } ?: list.first()
        if (hints.isEmpty()) return Match(best(candidates).id, tier)
        val local = candidates.filter { it.country != null && it.country in hints }
        if (local.isNotEmpty()) return Match(best(local).id, tier)
        val neutral = candidates.filter { it.country == null }
        if (neutral.isNotEmpty()) return Match(best(neutral).id, tier)
        return Match(best(candidates).id, Tier.WEAK)
    }

    private fun fuzzy(
        norm: Normalised,
        index: Index,
        hints: Set<String>,
        preferred: Set<String>,
        weakThreshold: Double,
    ): Match? {
        // Only aliases that share at least one word, found through the postings
        // rather than a scan of the whole guide: a line of 9 000 channels against
        // a guide of 7 000 is otherwise 63 million comparisons.
        //
        // A word half the guide shares ("sport", "news") adds nothing to find
        // candidates with when the name has a rarer one, so it is left out of
        // the search — but still counted in the score below.
        val present = norm.tokens.mapNotNull { t -> index.postings[t]?.let { t to it } }
        if (present.isEmpty()) return null
        val rare = present.filter { it.second.size <= COMMON_WORD }
        val shared = HashMap<Int, Int>()
        for ((_, list) in rare.ifEmpty { present }) {
            for (i in list) {
                if (i in shared) continue
                shared[i] = index.aliases[i].tokens.count { it in norm.tokens }
            }
        }

        data class Scored(val alias: Alias, val score: Double, val sameNumbers: Boolean)
        val bestPerEntry = HashMap<Entry, Scored>()
        for ((i, inter) in shared) {
            val a = index.aliases[i]
            val union = norm.tokens.size + a.tokens.size - inter
            val score = inter.toDouble() / union
            val prev = bestPerEntry[a.entry]
            if (prev == null || score > prev.score) {
                bestPerEntry[a.entry] = Scored(a, score, a.numbers == norm.numbers)
            }
        }
        val ranked = bestPerEntry.values.sortedWith(
            compareByDescending<Scored> { it.score }
                .thenByDescending { countryRank(it.alias.entry, hints) }
                .thenByDescending { it.alias.entry.id in preferred }
                .thenBy { it.alias.entry.order },
        )
        val top = ranked.first()
        if (top.score < weakThreshold) return null
        val entry = top.alias.entry
        val countryOk = hints.isEmpty() || entry.country == null || entry.country in hints
        // A rival from a different guide channel that is nearly as close means
        // the name does not single one out — show it, do not apply it.
        val rival = ranked.drop(1).firstOrNull { it.score >= top.score - 0.1 && countryRank(it.alias.entry, hints) >= countryRank(entry, hints) }
        val confident = top.score >= FUZZY_THRESHOLD && top.sameNumbers && countryOk && rival == null &&
            norm.tokens.size >= 2
        return Match(entry.id, if (confident) Tier.FUZZY else Tier.WEAK)
    }

    private fun countryRank(e: Entry, hints: Set<String>): Int = when {
        e.country != null && e.country in hints -> 2
        e.country == null -> 1
        hints.isEmpty() -> 1
        else -> 0
    }

    /** A word on more guide spellings than this is too common to search by. */
    private const val COMMON_WORD = 1500

    /** Word overlap at or above which a near-identical name is applied. */
    private const val FUZZY_THRESHOLD = 0.75

    /** What a name comes down to once the noise is gone. */
    internal class Normalised(
        val tokens: Set<String>,
        val numbers: Set<String>,
        val countries: Set<String>,
        /** Every word but picture quality, run together in order: "channel9brisbane". */
        val compact: String,
    )

    internal fun normalise(raw: String, isId: Boolean): Normalised {
        var s = raw
        var countries: Set<String> = emptySet()
        if (isId) {
            s = s.substringBefore('@')
            ChannelCountry.fromEpgId(s)?.let { cc ->
                countries = setOf(cc)
                s = s.substringBeforeLast('.')
            }
            s = CAMEL.replace(s, " ")
        }
        s = ChannelCountry.fold(s)
        if (!isId) {
            val (stripped, found) = ChannelCountry.stripPrefixes(s)
            s = stripped
            countries = found
        }
        s = spellSymbols(s)
        val words = s.map { if (it.isLetterOrDigit()) it else ' ' }.joinToString("")
            .split(' ').filter { it.isNotBlank() }.toMutableList()
        if (!isId) {
            // A country code as the last word: "HRT 1 HR", "Sky Sports F1 UK".
            val last = words.lastOrNull()
            if (last != null && words.size >= 2 && last in TRAILING_CODES) {
                val cc = ChannelCountry.codeCountries(last)
                if (cc.isNotEmpty()) {
                    countries = countries + cc
                    words.removeAt(words.size - 1)
                }
            }
        }
        val compact = buildString {
            for (w in words) {
                if (w in QUALITY || NUMERIC_NOISE.matches(w)) continue
                append(w)
            }
        }.let { c -> if (isId) QUALITY_TAIL.replace(c, "") else c }
        val tokens = LinkedHashSet<String>()
        for (w in words) {
            if (w in NOISE || NUMERIC_NOISE.matches(w)) continue
            for (part in LETTER_DIGIT.split(w)) {
                if (part.isBlank() || part in NOISE) continue
                tokens += NUMBER_WORDS[part] ?: part
            }
        }
        val numbers = tokens.filterTo(HashSet()) { t -> t.all { it.isDigit() } }
        return Normalised(tokens, numbers, countries, compact)
    }

    /**
     * Lower-case alphanumerics, for the EXACT tier. A name yields its raw form
     * and its form without a country prefix; an id its raw form only, so
     * "espn.us" still matches itself exactly.
     */
    private fun exactKeys(raw: String, isId: Boolean): List<String> {
        val folded = ChannelCountry.fold(raw)
        val full = spellSymbols(folded).filter { it.isLetterOrDigit() }
        if (isId) return listOfNotNull(full.takeIf { it.isNotEmpty() })
        val bare = spellSymbols(ChannelCountry.stripPrefixes(folded).first).filter { it.isLetterOrDigit() }
        return listOf(full, bare).filter { it.isNotEmpty() }.distinct()
    }

    /** Symbols that are part of a name, spelled out so they survive: "+1", "&", "AMC+". */
    private fun spellSymbols(s: String): String =
        PLUS_AFTER_WORD.replace(s.replace("+1", " plus1 ").replace("&", " and "), " plus ")

    /** A stable key for a token set: sorted and joined, so order never matters. */
    private fun tokenKey(tokens: Set<String>): String = tokens.sorted().joinToString(" ")
}
