package tv.enktel.app.data.metadata

import tv.enktel.app.data.repo.EpisodeInfo

/**
 * Replaces a panel's episode titles with the real ones.
 *
 * ### What arrives from a line
 *
 * At best, the actual episode name. More often one of:
 *
 * ```
 * Episode 1              — the number, which the row already carries
 * S02E03                 — the same, spelled differently
 * Deadwood               — the series name, twelve times over
 * Deadwood.S02E03.1080p  — the filename
 * (blank)
 * ```
 *
 * None of those tells a viewer picking a show up halfway what they are about
 * to watch, and the last two actively mislead a search.
 *
 * ### Why TMDB wins outright here
 *
 * A film's title has to earn a rename, because identifying the film is a
 * guess that can be wrong. An episode's identity is not a guess: once the
 * series is identified, season 2 episode 3 is season 2 episode 3 on both
 * sides. So where TMDB has a name for a numbered episode, that name is
 * right, and this does not score anything.
 *
 * The plot follows the opposite rule, the same one the rest of enrichment
 * uses: it only fills a gap. A panel that wrote its own synopsis wrote it
 * about the cut it is serving.
 */
object EpisodeTitles {

    /**
     * Fold TMDB's season data into the panel's episode list.
     *
     * [facts] is keyed by episode number, as [TmdbClient.season] returns it.
     * An episode TMDB has nothing for keeps everything the panel sent, so an
     * empty map returns [episodes] unchanged — which is what every failure
     * path upstream produces, deliberately.
     */
    fun merge(
        episodes: List<EpisodeInfo>,
        facts: Map<Int, TmdbClient.EpisodeFacts>,
    ): List<EpisodeInfo> {
        if (facts.isEmpty()) return episodes
        return episodes.map { ep ->
            val fact = facts[ep.episode] ?: return@map ep
            val title = chooseTitle(ep.title, fact.title)
            val plot = if (ep.plot.isBlank()) fact.overview else ep.plot
            val poster = if (ep.poster.isBlank()) TmdbImages.still(fact.stillPath) else ep.poster
            if (title == ep.title && plot == ep.plot && poster == ep.poster) {
                ep
            } else {
                ep.copy(title = title, plot = plot, poster = poster)
            }
        }
    }

    /**
     * Which of the two names to show.
     *
     * TMDB's, whenever it has one. There is no scoring and no preference for
     * a panel title that happens to look informative: `Deadwood.S02E03.1080p`
     * looks informative and is not, and no rule written here can tell it
     * apart from a real episode name. The number is the match, and on the
     * number TMDB is right.
     *
     * The panel's is kept only when TMDB has nothing — and then it is kept
     * even if it is junk, because `S02E03` at least agrees with what the row
     * says, and a blank line agrees with nothing.
     */
    internal fun chooseTitle(panel: String, tmdb: String): String =
        tmdb.ifBlank { panel }
}
