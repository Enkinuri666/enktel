package tv.enktel.app.data.epg

/**
 * Reads which country a channel belongs to from the words a panel hangs on it.
 *
 * An Xtream panel rarely gives a channel a tvg-id, but it nearly always tells
 * you where the channel is from: "AU| CHANNEL 9 HD", "|EX-YU| HRT 1",
 * "HR: NOVA TV", a category called "|AU| ✪ AUSTRALIA" or "HRVATSKA". That is
 * worth two things:
 *  - the guide matcher can prefer "Channel9.au" over a "Channel 9" from another
 *    country when both are in the guide, and refuse a match that is plainly the
 *    wrong country;
 *  - the EPG Finder can suggest the community guides for the countries the line
 *    really carries, rather than whatever the handful of tvg-ids it does have
 *    happen to point at.
 *
 * Pure, so what counts as a country prefix is a unit test.
 */
object ChannelCountry {

    /**
     * Codes accepted as a country prefix. "gb" and "en"/"eng" are folded onto
     * "uk", which is how the guide sources name the United Kingdom.
     */
    private val CODES: Map<String, String> = buildMap {
        listOf(
            "hr", "rs", "ba", "si", "me", "mk", "al", "xk", "bg", "ro", "hu", "at", "de",
            "ch", "it", "fr", "es", "pt", "nl", "be", "pl", "cz", "sk", "gr", "tr", "uk",
            "ie", "us", "ca", "au", "nz", "se", "no", "dk", "fi", "ru", "ua", "in", "pk",
            "br", "mx", "za", "ae", "sa", "eg", "ma", "il", "jp", "kr", "ph", "lu", "cy",
            "lt", "lv", "ee", "is", "hk", "tw", "sg", "my", "th", "vn", "cl", "co", "pe",
            "lb", "qa", "kw", "ng", "ke", "gh", "dz", "tn", "ir", "iq", "af", "bd", "lk",
        ).forEach { put(it, it) }
        put("gb", "uk"); put("eng", "uk"); put("usa", "us"); put("can", "ca")
        put("aus", "au"); put("ger", "de"); put("ita", "it"); put("fra", "fr")
        put("esp", "es"); put("cro", "hr"); put("srb", "rs"); put("bih", "ba")
        put("slo", "si"); put("mkd", "mk"); put("mne", "me"); put("alb", "al")
        put("hrv", "hr"); put("nzl", "nz"); put("irl", "ie")
    }

    /** Regions panels use as a prefix, read as every country they stand for. */
    private val REGIONS: Map<String, List<String>> = mapOf(
        "exyu" to EX_YU, "ex-yu" to EX_YU, "yu" to EX_YU, "balkan" to EX_YU,
        "balkans" to EX_YU, "jugo" to EX_YU,
    )

    /** Country names as they turn up in category names, in English and locally. */
    private val NAMES: List<Pair<String, List<String>>> = listOf(
        "australia" to listOf("au"), "croatia" to listOf("hr"), "hrvatska" to listOf("hr"),
        "serbia" to listOf("rs"), "srbija" to listOf("rs"), "bosnia" to listOf("ba"),
        "slovenia" to listOf("si"), "slovenija" to listOf("si"), "montenegro" to listOf("me"),
        "crna gora" to listOf("me"), "macedonia" to listOf("mk"), "makedonija" to listOf("mk"),
        "albania" to listOf("al"), "kosovo" to listOf("xk"),
        "united kingdom" to listOf("uk"), "england" to listOf("uk"), "britain" to listOf("uk"),
        "united states" to listOf("us"), "america" to listOf("us"), "canada" to listOf("ca"),
        "new zealand" to listOf("nz"), "ireland" to listOf("ie"), "germany" to listOf("de"),
        "deutschland" to listOf("de"), "austria" to listOf("at"), "switzerland" to listOf("ch"),
        "italy" to listOf("it"), "italia" to listOf("it"), "france" to listOf("fr"),
        "spain" to listOf("es"), "espana" to listOf("es"), "portugal" to listOf("pt"),
        "netherlands" to listOf("nl"), "holland" to listOf("nl"), "belgium" to listOf("be"),
        "poland" to listOf("pl"), "polska" to listOf("pl"), "hungary" to listOf("hu"),
        "romania" to listOf("ro"), "bulgaria" to listOf("bg"), "greece" to listOf("gr"),
        "turkey" to listOf("tr"), "turkiye" to listOf("tr"), "sweden" to listOf("se"),
        "norway" to listOf("no"), "denmark" to listOf("dk"), "finland" to listOf("fi"),
        "ex-yu" to EX_YU, "exyu" to EX_YU, "balkan" to EX_YU, "yugoslavia" to EX_YU,
    )

    private val NAME_PATTERNS: List<Pair<Regex, List<String>>> = NAMES.map { (word, ccs) ->
        Regex("""(^|[^a-z])${Regex.escape(word)}($|[^a-z])""") to ccs
    }

    /**
     * A leading code and the separator after it: "au|", "|ex-yu|", "[hr]",
     * "hr:", "uk - ". Run on folded, lower-case text.
     */
    private val LEADING = Regex(
        """^[\s|\[(✪★•#]*([a-z0-9]{2,5}(?:-[a-z]{1,3})?)\s*(\|+|:|]|\)|\s-\s|-\s)\s*""",
    )

    /**
     * Codes panels also write bare, with no separator: "CRO HRT 1", "EXYU HRT 1".
     * Only three letters or more, and none that starts a real channel name
     * ("USA Network", "ME TV"), so a bare word is stripped only when it can
     * mean nothing but a country.
     */
    private val BARE = setOf("cro", "srb", "bih", "exyu", "hrv", "slo", "mkd", "mne", "alb", "aus", "ger", "ita", "fra", "esp", "nzl", "irl")

    /** A trailing "(HR)" / "[UK]". */
    private val TRAILING = Regex("""[\[(]\s*([a-z]{2,3})\s*[\])]\s*$""")

    /**
     * Strips every leading country / group prefix from an already folded,
     * lower-case name and reports the countries they named.
     *
     * A code followed by ":" or " - " is only a prefix when it is a known
     * country, so "espn: deportes" keeps its "espn". One followed by "|" or in
     * brackets is a prefix whatever it says ("vip|", "4k|"), because nothing
     * names a channel that way.
     */
    fun stripPrefixes(folded: String): Pair<String, Set<String>> {
        var s = folded
        val found = LinkedHashSet<String>()
        repeat(4) {
            val m = LEADING.find(s) ?: return@repeat
            val code = m.groupValues[1]
            val sep = m.groupValues[2]
            if (code.contains('-') && codeCountries(code).isEmpty()) {
                // "us-s|", "uk-p|": a country with a panel's own sub-group code.
                found += codeCountries(code.substringBefore('-'))
            }
            val bracketed = m.value.trimStart().let { v -> v.startsWith("|") || v.startsWith("[") || v.startsWith("(") }
            val known = codeCountries(code)
            val loose = sep.startsWith("|") || sep == "]" || sep == ")" || bracketed
            if (known.isEmpty() && !loose) return@repeat
            // Never strip the whole name away.
            if (s.length - m.value.length < 1) return@repeat
            found += known
            s = s.substring(m.value.length)
        }
        // Bare codes, after any bracketed ones: "|ExYu| CRO HRT 1".
        run {
            val first = s.trimStart().substringBefore(' ')
            val rest = s.trimStart().substringAfter(' ', "")
            if (first in BARE && rest.isNotBlank()) {
                found += codeCountries(first)
                s = rest
            }
        }
        TRAILING.find(s)?.let { m ->
            val cc = codeCountries(m.groupValues[1])
            if (cc.isNotEmpty() && m.range.first > 0) {
                found += cc
                s = s.substring(0, m.range.first)
            }
        }
        return s to found
    }

    /** The countries a code stands for, or empty when it is not one. */
    fun codeCountries(code: String): List<String> {
        val c = code.lowercase()
        REGIONS[c]?.let { return it }
        CODES[c]?.let { return listOf(it) }
        return emptyList()
    }

    /**
     * The country a tvg-id ends in: "Channel9.au" → "au", "HTV1.HD.hr" → "hr".
     * Only a real country code counts, so "Nova.HD" names no country.
     */
    fun fromEpgId(id: String): String? {
        val base = id.substringBefore('@')
        val tld = base.substringAfterLast('.', "").lowercase()
        if (tld.length != 2) return null
        return CODES[tld]
    }

    /**
     * Every country a channel's name and category point at, strongest first:
     * the name's own prefix, then the category's prefix, then a country named
     * anywhere in the category.
     */
    fun hints(name: String, category: String = ""): Set<String> {
        val out = LinkedHashSet<String>()
        out += stripPrefixes(fold(name)).second
        if (category.isNotBlank()) {
            val cat = fold(category)
            out += stripPrefixes(cat).second
            for ((pattern, ccs) in NAME_PATTERNS) {
                if (pattern.containsMatchIn(cat)) out += ccs
            }
        }
        return out
    }

    /**
     * Lower-case, accents and styling gone: "ʜʀᴛ ᴴᴰ" → "hrt hd", "Đ" → "d",
     * "ＨＲＴ" → "hrt". Panels decorate names with small capitals and
     * superscript quality tags, and a guide never does.
     */
    fun fold(raw: String): String {
        val nfkd = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFKD)
        val sb = StringBuilder(nfkd.length)
        for (ch in nfkd) {
            if (Character.getType(ch) == Character.NON_SPACING_MARK.toInt()) continue
            val mapped = SMALL_CAPS[ch]
            when {
                mapped != null -> sb.append(mapped)
                ch == 'đ' || ch == 'Đ' || ch == 'ð' || ch == 'Ð' -> sb.append('d')
                ch == 'ł' || ch == 'Ł' -> sb.append('l')
                ch == 'ø' || ch == 'Ø' -> sb.append('o')
                ch == 'æ' || ch == 'Æ' -> sb.append("ae")
                ch == 'ß' -> sb.append("ss")
                else -> sb.append(ch)
            }
        }
        return sb.toString().lowercase()
    }

    private val SMALL_CAPS: Map<Char, Char> = run {
        val caps = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡʏᴢ"
        val plain = "abcdefghijklmnopqrstuvwyz"
        caps.indices.associate { caps[it] to plain[it] }
    }
}

/** The former Yugoslav states, which panels group as one "EX-YU" region. */
private val EX_YU = listOf("hr", "rs", "ba", "si", "me", "mk")
