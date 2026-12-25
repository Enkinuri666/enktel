package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.db.Channel
import tv.enktel.app.data.hub.HubLineup

/**
 * The Media Hub's lineup.
 *
 * The hub came up as a heading over an empty screen because it read only the
 * head of the channel list (Australian channels on the EnkTel line) and threw
 * away every channel with nothing airing. These cases pin the replacement:
 * the viewer's own channels first, then what the guide says is on air.
 */
class HubLineupTest {

    private fun ch(
        key: String,
        epgId: String = "$key.id",
        categoryId: String = "1",
        radio: Boolean = false,
    ) = Channel(
        key = key, profileId = 1, streamId = key.hashCode().toLong(), name = key,
        categoryId = categoryId, epgId = epgId, isRadio = radio,
    )

    private fun keys(list: List<Channel>) = list.map { it.key }

    @Test
    fun `favourites come first, then recently watched, then what is on air`() {
        val out = HubLineup.build(
            favourites = listOf(ch("hrt1")),
            recent = listOf(ch("rtl")),
            onAir = listOf(ch("nova"), ch("hrt1"), ch("rtl"), ch("n1")),
        )
        assertEquals(listOf("hrt1", "rtl", "nova", "n1"), keys(out))
    }

    @Test
    fun `channels on air fill the hub when the viewer has no favourites or history`() {
        val onAir = (1..40).map { ch("c$it") }
        val out = HubLineup.build(favourites = emptyList(), recent = emptyList(), onAir = onAir, limit = 30)
        assertEquals(30, out.size)
        assertEquals("c1", out.first().key)
    }

    @Test
    fun `channels without a guide id and radio are left out`() {
        val out = HubLineup.build(
            favourites = listOf(ch("blank", epgId = ""), ch("spaces", epgId = "  ")),
            recent = listOf(ch("radio", radio = true)),
            onAir = listOf(ch("tv")),
        )
        assertEquals(listOf("tv"), keys(out))
    }

    @Test
    fun `hidden channels and locked categories are left out`() {
        val out = HubLineup.build(
            favourites = listOf(ch("hidden")),
            recent = emptyList(),
            onAir = listOf(ch("adult", categoryId = "99"), ch("news")),
            hidden = setOf("hidden"),
            isLocked = { it.categoryId == "99" },
        )
        assertEquals(listOf("news"), keys(out))
    }

    @Test
    fun `one card per station when several feeds share a guide id`() {
        val out = HubLineup.build(
            favourites = emptyList(),
            recent = emptyList(),
            onAir = listOf(
                ch("seven flix", epgId = "7flix.au"),
                ch("sevenflix", epgId = "7flix.au"),
                ch("seven flix hd", epgId = "7FLIX.AU"),
                ch("abc", epgId = "abc.au"),
            ),
        )
        assertEquals(listOf("seven flix", "abc"), keys(out))
    }

    @Test
    fun `a zero limit gives nothing`() {
        assertTrue(HubLineup.build(emptyList(), emptyList(), listOf(ch("a")), limit = 0).isEmpty())
    }
}
