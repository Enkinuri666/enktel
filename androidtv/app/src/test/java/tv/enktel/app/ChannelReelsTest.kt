package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.db.Channel
import tv.enktel.app.data.repo.ChannelReels

/**
 * The shape of the Live TV showcase: the viewer's own channels first, then what
 * a channel is, then where it is from.
 */
class ChannelReelsTest {

    private var next = 0L
    private fun ch(name: String, category: String = ""): Channel {
        next += 1
        return Channel(key = "p:$next", profileId = 1, streamId = next, name = name, categoryName = category)
    }

    private fun titles(reels: List<ChannelReels.Reel>) = reels.map { it.title }

    @Test
    fun `the viewer's own channels lead`() {
        val sky = ch("Sky Sports Main Event", "UK | SPORTS")
        val cnn = ch("CNN", "UK | NEWS")
        val reels = ChannelReels.build(
            channels = listOf(sky, cnn),
            favouriteKeys = setOf(cnn.key),
            recentKeys = listOf(sky.key),
        )
        assertEquals(listOf("Favourites", "Recently watched"), titles(reels).take(2))
        assertEquals(listOf(cnn.key), reels[0].channels.map { it.key })
        assertEquals(listOf(sky.key), reels[1].channels.map { it.key })
    }

    @Test
    fun `recently watched is in the order they were watched`() {
        val a = ch("A"); val b = ch("B"); val c = ch("C")
        val reels = ChannelReels.build(
            channels = listOf(a, b, c),
            favouriteKeys = emptySet(),
            recentKeys = listOf(c.key, a.key),
        )
        val recent = reels.first { it.title == "Recently watched" }
        assertEquals(listOf(c.key, a.key), recent.channels.map { it.key })
    }

    @Test
    fun `a key that is no longer on the line is skipped, not crashed on`() {
        val a = ch("A")
        val reels = ChannelReels.build(listOf(a), emptySet(), listOf("p:gone", a.key))
        assertEquals(listOf(a.key), reels.first { it.title == "Recently watched" }.channels.map { it.key })
    }

    @Test
    fun `theme reels keep the enum's order whatever the line's mix`() {
        val reels = ChannelReels.build(
            channels = listOf(ch("MTV", "MUSIC"), ch("CNN", "NEWS"), ch("Sky Sports", "SPORTS")),
            favouriteKeys = emptySet(),
            recentKeys = emptyList(),
        )
        // Sports before News before Music, as declared.
        assertEquals(listOf("Sports", "News", "Music"), titles(reels))
    }

    @Test
    fun `a channel can appear in more than one reel`() {
        val sky = ch("Sky Sports Main Event", "UK | SPORTS")
        val reels = ChannelReels.build(listOf(sky), setOf(sky.key), listOf(sky.key))
        assertTrue(titles(reels).containsAll(listOf("Favourites", "Recently watched", "Sports")))
    }

    @Test
    fun `a country needs a few channels before it earns a reel`() {
        // Two strays are noise; the grid below still carries them.
        val two = listOf(ch("One", "EX | ALBANIA"), ch("Two", "EX | ALBANIA"))
        assertTrue("Albania" !in titles(ChannelReels.build(two, emptySet(), emptyList())))

        val three = two + ch("Three", "EX | ALBANIA")
        assertTrue("Albania" in titles(ChannelReels.build(three, emptySet(), emptyList())))
    }

    @Test
    fun `the country a line mostly carries comes first`() {
        val channels = List(5) { ch("HRT $it", "EX | CROATIA") } + List(3) { ch("ORF $it", "EX | AUSTRIA") }
        val countries = titles(ChannelReels.build(channels, emptySet(), emptyList()))
            .filter { it == "Croatia" || it == "Austria" }
        assertEquals(listOf("Croatia", "Austria"), countries)
    }

    @Test
    fun `a reel is a glance, not the whole catalogue`() {
        val many = List(ChannelReels.MAX_PER_REEL + 15) { ch("Sport $it", "SPORTS") }
        val reels = ChannelReels.build(many, emptySet(), emptyList())
        assertEquals(ChannelReels.MAX_PER_REEL, reels.first { it.title == "Sports" }.channels.size)
    }

    @Test
    fun `no channels means no reels`() {
        assertEquals(emptyList<ChannelReels.Reel>(), ChannelReels.build(emptyList(), setOf("x"), listOf("x")))
    }
}
