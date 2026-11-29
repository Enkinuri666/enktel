package tv.enktel.app.data.repo

/**
 * Finds the channel that carries a fixture, without walking the whole lineup
 * for every card.
 *
 * The Sports Hub matches team names to channel names with [FixtureTeams.mentions]
 * — "does this channel's name contain every word of the team" — and it did it
 * the obvious way: `channels.firstOrNull { mentions(it.name, home) || … }`, once
 * per scoreboard card, once per multi-view tile and again on every tap. On a
 * playlist of fifteen thousand lines that is a fifteen-thousand-row scan per
 * card, run during composition on the main thread, and it is why the hub
 * hitched and went slow to answer the remote as those rails scrolled.
 *
 * This preprocesses the lineup once: each channel's name is tokenised to a word
 * set, and an inverted index maps each word to the channels that contain it. A
 * lookup then starts from one word the team must contain and checks only those
 * few channels, instead of all of them — the same answer [FixtureTeams.mentions]
 * would give, in a fraction of the work.
 *
 * Generic over the channel type and built from a name accessor, so it is a
 * plain unit test with no Android types, the way [BroadcastMatcher] is.
 */
class ChannelMatchIndex<T> private constructor(
    private val items: List<T>,
    private val wordSets: List<Set<String>>,
    private val byWord: Map<String, List<Int>>,
) {

    /**
     * The first channel, in the lineup's own order, whose name mentions any of
     * [teams] — or null when none does.
     *
     * Order is preserved because the per-word lists hold channel positions in
     * lineup order and the lowest position across the candidate words wins, so
     * this returns exactly what `items.firstOrNull { … }` returned before.
     */
    fun firstMentioningAny(vararg teams: String): T? {
        val i = firstIndexMentioningAny(teams.asList())
        return if (i < 0) null else items[i]
    }

    /** As [firstMentioningAny], for a list of candidate team names. */
    fun firstMentioningAny(teams: List<String>): T? {
        val i = firstIndexMentioningAny(teams)
        return if (i < 0) null else items[i]
    }

    private fun firstIndexMentioningAny(teams: List<String>): Int {
        var best = Int.MAX_VALUE
        for (team in teams) {
            val want = FixtureTeams.significantWords(team)
            if (want.isEmpty()) continue
            // Any one word the team needs will do as the pivot: a channel that
            // mentions the team must contain all of them, so it is certainly in
            // this word's list. Picking the rarest keeps the candidate set
            // smallest.
            val pivot = want.minByOrNull { byWord[it]?.size ?: 0 } ?: continue
            val candidates = byWord[pivot] ?: continue
            for (idx in candidates) {
                if (idx >= best) break // lists are ascending; nothing better left
                if (wordSets[idx].containsAll(want)) { best = idx; break }
            }
        }
        return if (best == Int.MAX_VALUE) -1 else best
    }

    companion object {
        fun <T> build(items: List<T>, name: (T) -> String): ChannelMatchIndex<T> {
            val wordSets = items.map { FixtureTeams.wordsOf(name(it)) }
            val byWord = HashMap<String, MutableList<Int>>()
            wordSets.forEachIndexed { i, ws ->
                ws.forEach { w -> byWord.getOrPut(w) { ArrayList() }.add(i) }
            }
            return ChannelMatchIndex(items, wordSets, byWord)
        }
    }
}
