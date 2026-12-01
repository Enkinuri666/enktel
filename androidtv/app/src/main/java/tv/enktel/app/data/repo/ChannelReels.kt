package tv.enktel.app.data.repo

import tv.enktel.app.data.db.Channel

/**
 * The Live TV browser's showcase, as a list of reels.
 *
 * A line's channels arrive in whatever order the provider sent them, and the
 * browser showed exactly that: one flat grid, nine thousand tiles long. This
 * turns the same channels into something that can be browsed rather than only
 * searched — the viewer's own channels first, then by what a channel is, then
 * by where it is from.
 *
 * Pure, and separate from the screen, so the shape of the showcase is a unit
 * test instead of something you can only check by scrolling a real line.
 */
object ChannelReels {

    data class Reel(val title: String, val channels: List<Channel>)

    /** A reel is a glance, not a catalogue; the grid below carries the rest. */
    const val MAX_PER_REEL = 30

    /**
     * Below this a country is noise rather than a section.
     *
     * Lines routinely carry one or two strays from a country they do not really
     * serve, and a reel holding a single channel is a heading with nothing
     * under it — worse than leaving it to the grid.
     */
    const val MIN_COUNTRY_REEL = 3

    /**
     * Builds the showcase.
     *
     * A channel may appear in more than one reel — a starred sports channel is
     * in Favourites and in Sports — which is the point of a showcase rather
     * than a filing system: each reel answers its own question, and the full
     * grid underneath is where every channel appears exactly once.
     *
     * @param channels the already-filtered, already-ordered list the grid shows.
     * @param favouriteKeys channel keys the viewer has starred.
     * @param recentKeys channel keys most-recently-watched first.
     */
    fun build(
        channels: List<Channel>,
        favouriteKeys: Set<String>,
        recentKeys: List<String>,
    ): List<Reel> {
        if (channels.isEmpty()) return emptyList()
        val out = ArrayList<Reel>()
        val byKey = channels.associateBy { it.key }

        // The viewer's own, first — the two reels that need no guessing at all.
        channels.filter { it.key in favouriteKeys }
            .take(MAX_PER_REEL)
            .takeIf { it.isNotEmpty() }
            ?.let { out += Reel("Favourites", it) }

        // In the order they were watched, not the order the line lists them.
        recentKeys.mapNotNull { byKey[it] }
            .take(MAX_PER_REEL)
            .takeIf { it.isNotEmpty() }
            ?.let { out += Reel("Recently watched", it) }

        // What a channel is. Enum order, so the reels always appear in the
        // same sequence rather than reshuffling as a line's mix changes.
        val byTheme = channels.groupBy { ChannelThemes.themeOf(it) }
        for (theme in ChannelThemes.Theme.values()) {
            val list = byTheme[theme].orEmpty()
            if (list.isNotEmpty()) out += Reel(theme.label, list.take(MAX_PER_REEL))
        }

        // Where it is from. Biggest first: on a line sold as one country with a
        // few imports, the country the viewer actually bought leads.
        channels.groupBy { ChannelThemes.countryOf(it) }
            .entries
            .mapNotNull { (country, list) -> country?.let { it to list } }
            .filter { (_, list) -> list.size >= MIN_COUNTRY_REEL }
            .sortedByDescending { (_, list) -> list.size }
            .forEach { (country, list) -> out += Reel(country, list.take(MAX_PER_REEL)) }

        return out
    }
}
