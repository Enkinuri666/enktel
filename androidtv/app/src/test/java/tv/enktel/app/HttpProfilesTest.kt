package tv.enktel.app

import okhttp3.Dispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.net.HttpProfiles
import tv.enktel.app.data.net.LineLimits

/**
 * The cap nobody configured.
 *
 * One panel serves the streams, the catalogue, the guide and the artwork, so
 * all of it is one host — and an OkHttp client allows five concurrent requests
 * per host by default. Both libraries that do the work here use `enqueue`
 * (Media3's OkHttpDataSource blocks on a future; Coil awaits a Callback), so
 * both are metered by that limit. A poster grid could hold every slot while
 * the player's next segment waited in a queue, with no call timeout to end the
 * wait: a stall that looks exactly like a slow line and is not one.
 *
 * These pin the budgets and, more importantly, the isolation — because the way
 * this fix silently fails is a derived client that shares the thing it was
 * supposed to replace.
 */
class HttpProfilesTest {

    private val marker = Interceptor { chain: Interceptor.Chain -> chain.proceed(chain.request()) }

    private fun base(): OkHttpClient = HttpProfiles
        .tuneShared(OkHttpClient.Builder().addInterceptor(marker))
        .build()

    @Test
    fun `OkHttp's own default is the five-per-host cap this exists to replace`() {
        // The premise of the whole change, pinned rather than remembered: if a
        // future OkHttp ships a different default, this test says so instead
        // of the comments quietly becoming wrong.
        assertEquals(5, Dispatcher().maxRequestsPerHost)
        assertEquals(64, Dispatcher().maxRequests)
    }

    @Test
    fun `the shared client no longer runs on OkHttp's default budget`() {
        assertEquals(HttpProfiles.SHARED_PER_HOST, base().dispatcher.maxRequestsPerHost)
        assertEquals(HttpProfiles.SHARED_TOTAL, base().dispatcher.maxRequests)
        assertTrue(HttpProfiles.SHARED_PER_HOST > 5)
    }

    @Test
    fun `playback gets a dispatcher of its own, not a share of one`() {
        // newBuilder copies the dispatcher by reference. A profile that did
        // not replace it would inherit the parent's queue, which is the exact
        // failure this is meant to prevent and would look like it worked.
        val b = base()
        val stream = HttpProfiles.forStreaming(b)
        assertNotSame(b.dispatcher, stream.dispatcher)
        assertEquals(
            HttpProfiles.streamPerHost(LineLimits.maxConnections),
            stream.dispatcher.maxRequestsPerHost,
        )
    }

    @Test
    fun `playback gets a connection pool of its own too`() {
        // The pool is copied by reference as well, and it holds five idle
        // sockets for the whole client. Sharing it means artwork evicting the
        // keep-alive connection the stream is riding on, which costs a fresh
        // handshake and another TCP slow-start per segment.
        val b = base()
        val stream = HttpProfiles.forStreaming(b)
        assertNotSame(b.connectionPool, stream.connectionPool)
        assertNotSame(
            HttpProfiles.forImages(b).connectionPool,
            stream.connectionPool,
        )
    }

    @Test
    fun `artwork and playback cannot take each other's slots`() {
        val b = base()
        assertNotSame(
            HttpProfiles.forImages(b).dispatcher,
            HttpProfiles.forStreaming(b).dispatcher,
        )
    }

    @Test
    fun `a stream can run more requests at once than a single rendition needs`() {
        // Video, audio and subtitles can be separate renditions, the playlist
        // refreshes beside them, Multi-View runs two engines and the zap
        // preloader warms a connection. Five did not cover that.
        assertTrue(HttpProfiles.STREAM_PER_HOST >= 8)
        assertTrue(HttpProfiles.STREAM_TOTAL >= HttpProfiles.STREAM_PER_HOST)
    }

    @Test
    fun `a poster never holds a connection for as long as a film`() {
        // The app-wide client waits three minutes for a read and has no call
        // timeout at all, which is right for a multi-gigabyte VOD body and
        // absurd for a logo.
        val images = HttpProfiles.forImages(base())
        assertTrue("an image call must have a deadline", images.callTimeoutMillis > 0)
        assertTrue(images.callTimeoutMillis <= 60_000)
        assertTrue(images.readTimeoutMillis < 60_000)
    }

    @Test
    fun `every profile keeps the user agent, failover and TLS policy`() {
        // Derived rather than assembled, deliberately: a stream must differ
        // from any other request in nothing but its budget. If a profile ever
        // starts building its own client, the panel whitelisting and the
        // API 23 cipher list go with it.
        val b = base()
        for (client in listOf(HttpProfiles.forStreaming(b), HttpProfiles.forImages(b))) {
            assertTrue(
                "profile dropped the base client's interceptors",
                client.interceptors.contains(marker),
            )
        }
    }

    @Test
    fun `the budgets stay within what a panel will tolerate from one address`() {
        // Ceilings, not targets — but a panel that sees dozens of sockets from
        // one address may throttle the address, which would be this fix
        // causing the problem it set out to solve.
        assertTrue(HttpProfiles.STREAM_PER_HOST <= 16)
        assertTrue(HttpProfiles.IMAGE_PER_HOST <= 16)
        assertTrue(HttpProfiles.SHARED_PER_HOST <= 16)
    }

    /**
     * The other half of the budget: twelve slots is what the app is willing to
     * *ask the panel for*, and a line that sells one or two connections will
     * not answer twelve politely — a panel that sees that many sockets from
     * one address throttles the address, which is the complaint these profiles
     * were built to fix, caused by the fix.
     */
    @Test
    fun `a narrow line narrows the stream budget`() {
        assertEquals(2, HttpProfiles.streamPerHost(1))
        assertEquals(2, HttpProfiles.streamPerHost(2))
        assertEquals(3, HttpProfiles.streamPerHost(3))
        assertEquals(6, HttpProfiles.streamPerHost(6))
    }

    /**
     * Never one, whatever the line says. A live MPEG-TS stream is one endless
     * response, so its call never completes while the channel plays; with a
     * single per-host slot the channel the viewer just pressed would queue
     * behind a call that is not going to return, and a stream client sets no
     * call timeout to end the wait. The symptom would be a zap that hangs
     * forever on exactly the lines this clamp is for.
     */
    @Test
    fun `the budget never narrows to a single slot`() {
        for (cap in 1..24) {
            assertTrue(
                "cap=$cap left no room for a channel switch",
                HttpProfiles.streamPerHost(cap) >= 2,
            )
        }
    }

    @Test
    fun `a line that publishes no cap keeps the full budget`() {
        // Most plain M3U lines publish nothing. Narrowing them on no evidence
        // would cost Multi-View and multi-track HLS for the majority.
        assertEquals(HttpProfiles.STREAM_PER_HOST, HttpProfiles.streamPerHost(0))
        assertEquals(HttpProfiles.STREAM_PER_HOST, HttpProfiles.streamPerHost(-1))
    }

    @Test
    fun `a wide line is never given more than the ceiling`() {
        assertEquals(HttpProfiles.STREAM_PER_HOST, HttpProfiles.streamPerHost(99))
    }

    /**
     * The cap arrives after the client is built — a profile is read when it
     * becomes active, the stream client is built once. So it has to land on
     * the live dispatcher, not only at construction.
     */
    @Test
    fun `publishing a cap narrows the stream client already in use`() {
        val previous = LineLimits.maxConnections
        try {
            val stream = HttpProfiles.forStreaming(base())
            LineLimits.publish(2)
            assertEquals(2, stream.dispatcher.maxRequestsPerHost)
            LineLimits.publish(0)
            assertEquals(HttpProfiles.STREAM_PER_HOST, stream.dispatcher.maxRequestsPerHost)
        } finally {
            LineLimits.publish(previous)
        }
    }
}
