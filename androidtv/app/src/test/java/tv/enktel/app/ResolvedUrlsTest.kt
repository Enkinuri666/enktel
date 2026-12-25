package tv.enktel.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import tv.enktel.app.player.ResolvedUrls

/** Where a film's address redirects to, remembered so ranges skip the panel. */
class ResolvedUrlsTest {

    private val film = "http://panel.example/movie/u/p/123.mkv"
    private val cdn = "http://cdn.example/movie/123.mkv?token=abc"

    @Before fun clean() = ResolvedUrls.clear()
    @After fun tidy() = ResolvedUrls.clear()

    @Test fun `a redirect is remembered and handed back`() {
        ResolvedUrls.remember(film, cdn, nowMs = 1_000)
        assertEquals(cdn, ResolvedUrls.lookup(film, nowMs = 2_000))
    }

    @Test fun `an address that did not redirect is not kept`() {
        ResolvedUrls.remember(film, film, nowMs = 1_000)
        assertNull(ResolvedUrls.lookup(film, nowMs = 1_000))
    }

    @Test fun `a remembered address expires`() {
        ResolvedUrls.remember(film, cdn, nowMs = 0)
        assertEquals(cdn, ResolvedUrls.lookup(film, nowMs = ResolvedUrls.TTL_MS))
        assertNull(ResolvedUrls.lookup(film, nowMs = ResolvedUrls.TTL_MS + 1))
    }

    @Test fun `a failed address is not reused for that film again`() {
        // A single-use token: one failed request, then always the panel.
        ResolvedUrls.remember(film, cdn, nowMs = 0)
        ResolvedUrls.forget(film)
        assertNull(ResolvedUrls.lookup(film, nowMs = 1))
        assertFalse(ResolvedUrls.isReusable(film))
        ResolvedUrls.remember(film, "$cdn&again", nowMs = 2)
        assertNull(ResolvedUrls.lookup(film, nowMs = 3))
    }

    @Test fun `another film is unaffected`() {
        val other = "http://panel.example/movie/u/p/456.mkv"
        ResolvedUrls.remember(film, cdn, nowMs = 0)
        ResolvedUrls.forget(film)
        assertTrue(ResolvedUrls.isReusable(other))
        ResolvedUrls.remember(other, "http://cdn.example/456.mkv", nowMs = 0)
        assertEquals("http://cdn.example/456.mkv", ResolvedUrls.lookup(other, nowMs = 1))
    }

    @Test fun `the table stays small`() {
        for (i in 0 until ResolvedUrls.MAX_ENTRIES + 10) {
            ResolvedUrls.remember("http://panel.example/movie/$i.mkv", "http://cdn.example/$i.mkv", nowMs = i.toLong())
        }
        // The oldest went first; the newest is there.
        assertNull(ResolvedUrls.lookup("http://panel.example/movie/0.mkv", nowMs = 100))
        val last = ResolvedUrls.MAX_ENTRIES + 9
        assertEquals("http://cdn.example/$last.mkv", ResolvedUrls.lookup("http://panel.example/movie/$last.mkv", nowMs = 100))
    }
}
