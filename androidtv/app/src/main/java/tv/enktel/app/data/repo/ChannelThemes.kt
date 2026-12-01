package tv.enktel.app.data.repo

import tv.enktel.app.data.db.Channel

/**
 * What a channel is about, and where it is from.
 *
 * The Live TV browser showed one flat grid of every channel a line carries,
 * ordered by whatever the provider happened to send. On a nine-thousand-channel
 * line that is not a list anyone browses — it is a list you search, and only if
 * you already know the name you want. The grid has its place and keeps it, but
 * above it the same channels now read as showcase reels: what is on, what the
 * viewer watches, then sport, films, news, children's, music, documentaries,
 * and then by country.
 *
 * Both questions are answered from the two pieces of text a line always has —
 * the provider's category and the channel's own name — because that is all a
 * playlist is required to carry. Pure, so the guesses are a unit test rather
 * than something only a real 9,000-channel line can exercise.
 */
object ChannelThemes {

    enum class Theme(val label: String) {
        SPORTS("Sports"),
        MOVIES("Movies"),
        SERIES("Shows & series"),
        NEWS("News"),
        KIDS("Kids"),
        DOCUMENTARY("Documentaries"),
        MUSIC("Music"),
        ENTERTAINMENT("Entertainment"),
    }

    /**
     * Words that place a channel in a theme, most specific theme first.
     *
     * Order is the whole of the accuracy here. "Sky Sports News" is sport
     * before it is news; a "Kids Movies" category is children's before it is
     * film. Testing in declaration order and stopping at the first hit is what
     * encodes that, so the list below is sorted by how strongly a match means
     * what it says rather than alphabetically.
     */
    private val RULES: List<Pair<Theme, List<String>>> = listOf(
        Theme.KIDS to listOf(
            "kids", "kid", "cartoon", "child", "children", "junior", "baby",
            "nickelodeon", "nick jr", "disney", "boomerang", "cbeebies", "cartoonito",
        ),
        Theme.SPORTS to listOf(
            "sport", "sports", "espn", "bein", "dazn", "eurosport", "supersport",
            "football", "futbol", "soccer", "nba", "nfl", "nhl", "mlb", "golf",
            "tennis", "cricket", "rugby", "ufc", "boxing", "wwe", "motogp",
            "formula", "f1 ", "racing", "fight", "arena sport", "sportklub",
        ),
        Theme.DOCUMENTARY to listOf(
            "documentary", "documentaries", "docu", "discovery", "history",
            "nat geo", "natgeo", "national geographic", "animal planet",
            "viasat explore", "viasat nature", "science", "crime investigation",
        ),
        Theme.NEWS to listOf(
            "news", "cnn", "msnbc", "al jazeera", "euronews", "sky news",
            "bbc news", "fox news", "bloomberg", "cnbc", "rt ", "france 24",
        ),
        Theme.MUSIC to listOf(
            "music", "mtv", "vh1", "kiss tv", "hits", "radio", "trace", "clubbing",
        ),
        Theme.MOVIES to listOf(
            "movie", "movies", "cinema", "cine", "film", "filmbox", "hbo",
            "starz", "showtime", "mgm", "paramount", "cinemax",
        ),
        Theme.SERIES to listOf(
            "series", "shows", "tv show", "sitcom", "drama", "novela",
        ),
        Theme.ENTERTAINMENT to listOf(
            "entertainment", "general", "variety", "lifestyle", "comedy",
        ),
    )

    /** Country markers a provider writes, as a code or as the word itself. */
    private val COUNTRIES: List<Pair<String, List<String>>> = listOf(
        "United Kingdom" to listOf("uk", "gb", "gbr", "united kingdom", "britain", "british", "england"),
        "United States" to listOf("us", "usa", "united states", "america", "american"),
        "Australia" to listOf("au", "aus", "australia", "australian"),
        "Croatia" to listOf("hr", "hrv", "croatia", "croatian", "hrvatska"),
        "Serbia" to listOf("rs", "srb", "serbia", "serbian", "srbija"),
        "Bosnia & Herzegovina" to listOf("ba", "bih", "bosnia", "bosna"),
        "Germany" to listOf("de", "ger", "deu", "germany", "german", "deutschland"),
        "Italy" to listOf("it", "ita", "italy", "italian", "italia"),
        "France" to listOf("fr", "fra", "france", "french"),
        "Spain" to listOf("es", "esp", "spain", "spanish", "espana"),
        "Netherlands" to listOf("nl", "nld", "netherlands", "dutch", "holland"),
        "Poland" to listOf("pl", "pol", "poland", "polish", "polska"),
        "Portugal" to listOf("pt", "prt", "portugal", "portuguese"),
        "Ireland" to listOf("ie", "irl", "ireland", "irish"),
        "Austria" to listOf("at", "aut", "austria", "austrian"),
        "Turkey" to listOf("tr", "tur", "turkey", "turkish", "turkiye"),
        "Greece" to listOf("gr", "grc", "greece", "greek"),
        "Albania" to listOf("al", "alb", "albania", "albanian", "shqip"),
        "Hungary" to listOf("hu", "hun", "hungary", "hungarian", "magyar"),
        "Romania" to listOf("ro", "rou", "romania", "romanian"),
        "Bulgaria" to listOf("bg", "bgr", "bulgaria", "bulgarian"),
        "Sweden" to listOf("se", "swe", "sweden", "swedish"),
        "Norway" to listOf("no", "nor", "norway", "norwegian"),
        "Denmark" to listOf("dk", "dnk", "denmark", "danish"),
        "Finland" to listOf("fi", "fin", "finland", "finnish"),
        "Canada" to listOf("ca", "can", "canada", "canadian"),
    )

    /** Lowercased, punctuation flattened to spaces, padded so " f1 " can match an edge. */
    internal fun haystack(categoryName: String, channelName: String): String =
        " " + "$categoryName $channelName".lowercase()
            .map { if (it.isLetterOrDigit()) it else ' ' }
            .joinToString("") + " "

    /** The whole words of a string, lowercased — how a country code is recognised. */
    private fun words(text: String): List<String> =
        text.split(' ').filter { it.isNotBlank() }

    /**
     * The theme this channel belongs in, or null when nothing in its category
     * or name says. A channel with no theme is not lost: it is still in its
     * country's reel and in the full grid.
     */
    fun themeOf(categoryName: String, channelName: String): Theme? {
        val hay = haystack(categoryName, channelName)
        for ((theme, markers) in RULES) {
            if (markers.any { matches(hay, it) }) return theme
        }
        return null
    }

    /**
     * Whether a marker is present in a flattened, space-padded haystack.
     *
     * A marker always counts as a whole word. A marker of five characters or
     * more also counts at the start of one, so "movie" finds "movies" and
     * "sport" finds "sportklub" — while "us" cannot find "music" and "it"
     * cannot find every "hits", which is the whole reason the short ones are
     * held to the stricter test.
     */
    internal fun matches(hay: String, markerRaw: String): Boolean {
        val marker = markerRaw.trim()
        if (marker.isEmpty()) return false
        if (hay.contains(" $marker ")) return true
        return marker.length >= 5 && hay.contains(" $marker")
    }

    /**
     * The country this channel is from, as a label, or null when nothing says.
     *
     * The category is tried before the name: providers put the country on the
     * category ("EX | CROATIA") far more reliably than on every channel, and a
     * channel called "Discovery" sitting in a Croatian category is Croatian
     * whatever its own name suggests.
     */
    fun countryOf(categoryName: String, channelName: String): String? =
        fromText(categoryName) ?: fromText(ChannelFilters.groupPrefix(channelName))

    private fun fromText(text: String): String? {
        if (text.isBlank()) return null
        val flattened = haystack(text, "")
        val tokens = words(flattened)
        for ((label, markers) in COUNTRIES) {
            for (m in markers) {
                // A two-letter code only counts as a whole word — "us" must not
                // match "music", and "it" must not match every "hit".
                if (m.length <= 3) {
                    if (tokens.any { it == m }) return label
                } else if (flattened.contains(" $m")) {
                    return label
                }
            }
        }
        return null
    }

    /** Convenience for the browser: the theme of a stored channel. */
    fun themeOf(channel: Channel): Theme? = themeOf(channel.categoryName, channel.name)

    /** Convenience for the browser: the country of a stored channel. */
    fun countryOf(channel: Channel): String? = countryOf(channel.categoryName, channel.name)
}
