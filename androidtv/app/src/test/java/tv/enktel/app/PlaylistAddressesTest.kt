package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.enktel.app.player.PlaylistAddresses

class PlaylistAddressesTest {

    private val panel = "http://panel.example/live/u/p/1.m3u8"
    private fun server(token: Int) = "http://server.example/live/1.m3u8?token=$token"

    @Test
    fun aPlaylistOutlivesItsAddress() {
        val a = PlaylistAddresses()
        assertEquals(panel, a.currentFor(panel))
        a.landed(panel, server(1))

        // The player calls it by where it landed from now on.
        assertEquals(server(1), a.currentFor(server(1)))
        a.landed(server(1), server(1))

        // An evening of tokens that run out.
        for (n in 2..50) {
            assertEquals(panel, a.renewalFor(server(1)))
            a.landed(server(1), server(n))
            assertEquals(server(n), a.currentFor(server(1)))
        }
        // And when the player starts the channel again, it is the panel that is asked.
        assertEquals(panel, a.currentFor(panel))
        a.landed(panel, server(51))
        assertEquals(panel, a.renewalFor(server(51)))
    }

    @Test
    fun anAddressThatNeverMovedHasNoOther() {
        val a = PlaylistAddresses()
        a.landed(panel, panel)
        assertEquals(panel, a.currentFor(panel))
        assertNull(a.renewalFor(panel))
        assertNull(a.renewalFor(server(9)))
    }
}
