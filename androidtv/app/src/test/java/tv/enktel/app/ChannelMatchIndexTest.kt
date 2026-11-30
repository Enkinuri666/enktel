package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.enktel.app.data.repo.ChannelMatchIndex
import tv.enktel.app.data.repo.FixtureTeams

/**
 * The Sports Hub's team→channel lookup, which used to be a full scan of the
 * lineup per card and is now an index.
 *
 * The index has to give the *same* answer the old `channels.firstOrNull {
 * FixtureTeams.mentions(it.name, team) }` gave — including which channel wins
 * when several match — or a card tunes somewhere different than it used to. The
 * cross-check against FixtureTeams.mentions below is the real guarantee; the
 * named cases pin the behaviour that matters.
 */
class ChannelMatchIndexTest {

    private data class Ch(val key: String, val name: String)

    private fun index(vararg names: String) =
        ChannelMatchIndex.build(names.mapIndexed { i, n -> Ch("c$i", n) }) { it.name }

    @Test
    fun `finds the channel whose name carries the team`() {
        val idx = index("BBC One", "UK: Sky Sports Arsenal TV", "Movies 24")
        assertEquals("c1", idx.firstMentioningAny("Arsenal")?.key)
    }

    @Test
    fun `matches either side of a fixture`() {
        val idx = index("Chelsea TV HD", "Random News")
        assertEquals("c0", idx.firstMentioningAny("Arsenal", "Chelsea")?.key)
    }

    @Test
    fun `returns the first matching channel in lineup order`() {
        // Two lines carry the team; the earlier one wins, as firstOrNull did.
        val idx = index("News", "PPV 01 | Arsenal vs Chelsea", "PPV 02 | Arsenal vs Spurs")
        assertEquals("c1", idx.firstMentioningAny("Arsenal")?.key)
    }

    @Test
    fun `no match is null, not the first channel`() {
        val idx = index("BBC One", "ITV", "Channel 4")
        assertNull(idx.firstMentioningAny("Arsenal", "Chelsea"))
    }

    @Test
    fun `whole-word matching, like mentions - Roma is not Romania`() {
        val idx = index("Romania 1", "AS Roma Club")
        assertEquals("c1", idx.firstMentioningAny("Roma")?.key)
    }

    @Test
    fun `a club suffix in the stored name still matches a plain channel`() {
        val idx = index("Arsenal Live")
        assertEquals("c0", idx.firstMentioningAny("Arsenal FC")?.key)
    }

    @Test
    fun `an empty lineup matches nothing`() {
        assertNull(index().firstMentioningAny("Arsenal"))
    }

    @Test
    fun `the index agrees with FixtureTeams-mentions across a mixed lineup`() {
        val names = listOf(
            "BBC One", "UK: Sky Sports Main Event FHD", "Arsenal TV",
            "Romania Sport 1", "PPV 04 | Arsenal vs Chelsea", "Chelsea FC HD",
            "beIN Sports 1", "Manchester City TV", "Manchester United TV",
        )
        val channels = names.mapIndexed { i, n -> Ch("c$i", n) }
        val idx = ChannelMatchIndex.build(channels) { it.name }
        val teams = listOf(
            "Arsenal", "Chelsea", "Roma", "Manchester United", "Manchester City",
            "Sky Sports Main Event", "Liverpool", "beIN Sports 1",
        )
        for (team in teams) {
            val expected = channels.firstOrNull { FixtureTeams.mentions(it.name, team) }?.key
            assertEquals("index disagrees for '$team'", expected, idx.firstMentioningAny(team)?.key)
        }
    }
}
