package tv.enktel.app.data.epg

/**
 * A short, curated list of free community XMLTV guides, and the logic to put
 * the one that fits a line first.
 *
 * The EPG Finder can match a channel to a guide id, but it cannot invent
 * programmes a guide does not carry — a thin panel leaves most of a line with
 * no guide whatever the ids say. The answer is a richer source, and until now
 * that meant the viewer knew to go and find an XMLTV URL and paste it. These are
 * known-good ones (per-country files from the iptv-org community mirror), so the
 * Finder can offer the right one as a single tap.
 *
 * [detectCountries] reads the country from the line's own tvg-ids ("axn.hr" →
 * "hr"), so a Croatian line is offered the Croatian guide first rather than a
 * list of two dozen countries to scroll. Pure, so the ordering and the
 * detection are unit-tested rather than guessed.
 */
object EpgSources {

    data class Source(
        val label: String,
        val url: String,
        /** ISO country code, lowercased, or null for the all-countries file. */
        val cc: String?,
    )

    private const val BASE = "https://epgshare01.online/epgshare01/epg_ripper_"

    /** A file on the mirror, by its exact name between the shared prefix and suffix. */
    private fun file(name: String): String = "$BASE$name.xml.gz"

    /** The per-country file for a two-letter code as the mirror names it (upper-case + "1"). */
    private fun ripper(code: String): String = file("${code.uppercase()}1")

    /**
     * The catalogue. Only codes verified to serve a real XMLTV file are listed,
     * so a chip never points at a 404. Order here is the fallback order when a
     * line's country can't be read from its ids.
     */
    val ALL: List<Source> = listOf(
        Source("Croatia", ripper("hr"), "hr"),
        Source("United Kingdom", ripper("uk"), "uk"),
        // The United States is split across several files on the mirror rather
        // than one per-country file, and a US line wants all of them: the
        // network feeds, the local affiliates and the sports channels are three
        // different halves of the same lineup. They all carry cc "us", which
        // rank() lifts together.
        Source("United States", file("US2"), "us"),
        Source("United States - local stations", file("US_LOCALS1"), "us"),
        Source("United States - sports", file("US_SPORTS1"), "us"),
        Source("Australia", ripper("au"), "au"),
        Source("Germany", ripper("de"), "de"),
        Source("Italy", ripper("it"), "it"),
        Source("France", ripper("fr"), "fr"),
        Source("Spain", ripper("es"), "es"),
        Source("Netherlands", ripper("nl"), "nl"),
        Source("Poland", ripper("pl"), "pl"),
        Source("Austria", ripper("at"), "at"),
        Source("Serbia", ripper("rs"), "rs"),
        Source("Bosnia & Herzegovina", ripper("ba"), "ba"),
        Source("Hungary", ripper("hu"), "hu"),
        Source("Romania", ripper("ro"), "ro"),
        Source("Bulgaria", ripper("bg"), "bg"),
        Source("Greece", ripper("gr"), "gr"),
        Source("Turkey", ripper("tr"), "tr"),
        Source("Portugal", ripper("pt"), "pt"),
        Source("Ireland", ripper("ie"), "ie"),
        Source("Albania", ripper("al"), "al"),
        Source("Sweden", ripper("se"), "se"),
        Source("Norway", ripper("no"), "no"),
        Source("Denmark", ripper("dk"), "dk"),
        Source("Finland", ripper("fi"), "fi"),
        Source("All countries (very large)", "${BASE}ALL_SOURCES1.xml.gz", null),
    )

    /** The country codes we actually have a guide for. */
    private val KNOWN_CC: Set<String> = ALL.mapNotNull { it.cc }.toSet()

    /**
     * The countries a line covers, most common first, read from the trailing
     * code of its tvg-ids.
     *
     * "axn.hr", "HTV1.HD.hr" and "rtl.de" all end in a country code; a blank or
     * code-less id contributes nothing. Only codes we have a guide for are
     * returned, so the caller can offer every one of them.
     */
    fun detectCountries(epgIds: Collection<String>): List<String> {
        val freq = HashMap<String, Int>()
        for (id in epgIds) {
            val tld = id.substringAfterLast('.', "").lowercase()
            if (tld.length == 2 && tld.all { it.isLetter() } && tld in KNOWN_CC) {
                freq[tld] = (freq[tld] ?: 0) + 1
            }
        }
        return freq.entries.sortedByDescending { it.value }.map { it.key }
    }

    /**
     * The suggestions to show, the line's own countries first (in [detected]
     * order), then the rest of the catalogue in its listed order, the
     * all-countries file always last.
     */
    fun rank(detected: List<String>): List<Source> {
        // Every source for a detected country, not just the first: the United
        // States is three files and a US line should be offered all of them.
        val matched = detected.flatMap { cc -> ALL.filter { it.cc == cc } }
        val rest = ALL.filter { it !in matched }
        return matched + rest
    }

    /** Convenience: detect from [epgIds] and rank in one step. */
    fun suggestionsFor(epgIds: Collection<String>): List<Source> = rank(detectCountries(epgIds))

    /** What the Finder needs of a channel to tell which country it is from. */
    data class LineChannel(val epgId: String, val name: String, val category: String)

    /** The guides to offer, and the countries (by label) they were ordered by. */
    data class Suggestions(val sources: List<Source>, val countries: List<String>)

    /**
     * The countries a whole line covers, most channels first.
     *
     * Each channel counts once, for the country its tvg-id ends in when it has
     * one, otherwise for what its name prefix and category say
     * ([ChannelCountry.hints]). The tvg-ids alone were the old reading, and on a
     * panel that gives ids to only a tenth of its channels — usually the
     * American ones — it called a Balkan and Australian line "United States".
     * A region like "EX-YU" counts toward each of its countries.
     */
    fun detectLineCountries(channels: Collection<LineChannel>): List<String> {
        val freq = HashMap<String, Int>()
        // Category hints are the same for thousands of channels; read each once.
        val catHints = HashMap<String, Set<String>>()
        for (ch in channels) {
            val fromId = ChannelCountry.fromEpgId(ch.epgId)
            val ccs: Collection<String> = if (fromId != null) listOf(fromId) else {
                val own = ChannelCountry.hints(ch.name)
                own.ifEmpty { catHints.getOrPut(ch.category) { ChannelCountry.hints("", ch.category) } }
            }
            for (cc in ccs) if (cc in KNOWN_CC) freq[cc] = (freq[cc] ?: 0) + 1
        }
        return freq.entries.sortedByDescending { it.value }.map { it.key }
    }

    /** Detect from the whole line and rank, keeping the countries for the label. */
    fun suggestionsForLine(channels: Collection<LineChannel>): Suggestions {
        val detected = detectLineCountries(channels)
        return Suggestions(rank(detected), detected.mapNotNull { labelFor(it) })
    }

    /** A country's name as the catalogue lists it: "us" → "United States". */
    fun labelFor(cc: String): String? = ALL.firstOrNull { it.cc == cc }?.label
}
