package tv.enktel.app.data.repo

import tv.enktel.app.data.epg.XmltvParser

/**
 * Works out which EPG Service channel, if any, belongs to each channel on the
 * line — and does it without a second matching algorithm.
 *
 * The app already matches line channels to guide channels: [EpgIdMatcher]
 * normalises both sides, strips the packaging words a reseller adds ("HD",
 * "VIP", a country prefix) and reports how confident it is. EPG Service
 * publishes its index as XMLTV channels, which is exactly what that matcher
 * indexes, so the mapping is a reuse rather than a rewrite. What this file
 * adds is the two things the matcher cannot know about this particular
 * service: its ids carry no meaning, and its names are in Russian.
 *
 * ## Why transliteration
 *
 * The service names a channel `Дом кино`. A line almost never does. Resellers
 * label Russian channels in Latin — `RU: Dom Kino`, `DOM KINO HD`, `Дом Кино`
 * — and a viewer whose line uses the Latin spelling would otherwise get no
 * guide at all, with nothing on screen to explain why. Offering the matcher a
 * transliterated spelling alongside the Cyrillic one costs a few dozen
 * characters of table and turns "no match" into "match" for the common case.
 *
 * Transliteration is one-way and lossy on purpose: it exists to be compared,
 * never to be shown. `щ` → `shch` is right for matching even though no one
 * writes it that way.
 */
object EpgServiceMap {

    /**
     * Russian letters to a Latin spelling a reseller plausibly uses.
     *
     * Chosen for how channel names are actually written rather than by any
     * transliteration standard: `ю` as `yu`, `я` as `ya`, the soft and hard
     * signs dropped entirely, because `Дом кино` wants to meet `Dom Kino` and
     * not `Dom Kinoʹ`.
     */
    private val CYRILLIC = mapOf(
        'а' to "a", 'б' to "b", 'в' to "v", 'г' to "g", 'д' to "d", 'е' to "e",
        'ё' to "e", 'ж' to "zh", 'з' to "z", 'и' to "i", 'й' to "y", 'к' to "k",
        'л' to "l", 'м' to "m", 'н' to "n", 'о' to "o", 'п' to "p", 'р' to "r",
        'с' to "s", 'т' to "t", 'у' to "u", 'ф' to "f", 'х' to "h", 'ц' to "ts",
        'ч' to "ch", 'ш' to "sh", 'щ' to "shch", 'ъ' to "", 'ы' to "y",
        'ь' to "", 'э' to "e", 'ю' to "yu", 'я' to "ya",
    )

    /**
     * A Latin spelling of [raw], or the input unchanged when it holds no
     * Cyrillic.
     *
     * Case is folded first because the table is lower-case only; the matcher
     * lower-cases everything anyway, so nothing is lost.
     */
    fun transliterate(raw: String): String {
        if (raw.none { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }) return raw
        return buildString(raw.length + 8) {
            for (ch in raw.lowercase()) append(CYRILLIC[ch]?.toString() ?: ch.toString())
        }
    }

    /**
     * The service's channels with a transliterated alias added to each.
     *
     * The matcher indexes every name a guide channel carries, so an extra
     * spelling is simply another way in. A channel already named in Latin
     * gains no duplicate: [transliterate] returns such a name unchanged and
     * the set drops it.
     */
    fun withAliases(channels: List<XmltvParser.GuideChannel>): List<XmltvParser.GuideChannel> =
        channels.map { ch ->
            val names = LinkedHashSet(ch.names)
            ch.names.forEach { n -> transliterate(n).takeIf { it != n && it.isNotBlank() }?.let { names += it } }
            if (names.size == ch.names.size) ch else ch.copy(names = names.toList())
        }

    /** One line channel paired with the service channel that will fill its guide. */
    data class Mapping(
        /** The guide id the app files programmes under — the line's own. */
        val epgId: String,
        /** The service's channel id, which only this integration ever sees. */
        val serviceId: String,
        val tier: EpgIdMatcher.Tier,
    )

    /**
     * Match a line's channels against the service index.
     *
     * [candidates] are the channels wanting a guide, as (epgId, displayName)
     * pairs, in the order they should be tried — the caller puts the ones the
     * viewer is most likely to open first, because [limit] cuts the tail.
     *
     * Only confident matches are returned. A weak match here is worse than no
     * match: it would fill a channel's guide with another station's
     * programmes, and a wrong guide is harder to notice, and more annoying,
     * than an empty one. A viewer who disagrees can still set the id by hand
     * in the EPG Finder.
     */
    fun map(
        candidates: List<Pair<String, String>>,
        serviceIndex: List<XmltvParser.GuideChannel>,
        limit: Int = Int.MAX_VALUE,
    ): List<Mapping> {
        if (candidates.isEmpty() || serviceIndex.isEmpty()) return emptyList()
        val index = EpgIdMatcher.buildIndex(withAliases(serviceIndex))
        val out = ArrayList<Mapping>(minOf(candidates.size, 64))
        val taken = HashSet<String>()
        for ((epgId, name) in candidates) {
            if (out.size >= limit) break
            if (epgId.isBlank() || name.isBlank()) continue
            val m = EpgIdMatcher.match(name, index) ?: continue
            if (!m.confident) continue
            // One service channel per line channel. Two spellings of the same
            // station on a line ("Дом кино" and "DOM KINO HD") would otherwise
            // each fetch the same week twice, doubling the requests to fill
            // one guide. The first spelling wins, which is the order the
            // caller chose.
            if (!taken.add(m.epgId)) continue
            out += Mapping(epgId = epgId, serviceId = m.epgId, tier = m.tier)
        }
        return out
    }
}
