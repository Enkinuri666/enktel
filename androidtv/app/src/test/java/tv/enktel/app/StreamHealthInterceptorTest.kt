package tv.enktel.app

import java.io.IOException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import tv.enktel.app.data.net.StreamBlockedException
import tv.enktel.app.data.net.StreamHealthInterceptor

/** A refusal in the middle of a programme is not about where the viewer is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class StreamHealthInterceptorTest {

    private class Stream(val name: String)

    private val asked = mutableListOf<String>()
    private var panel: () -> Int = { 200 }
    private var stillCounted = false
    private var gateways = emptyList<String>()

    private val http = OkHttpClient.Builder()
        .addInterceptor(
            StreamHealthInterceptor(
                gateways = { gateways },
                relayBase = { "https://relay.example/api/relay" },
                streamOf = { it.tag(Stream::class.java)?.name },
                mayStillBeCounted = { stillCounted },
            ),
        )
        .addInterceptor(
            Interceptor { chain ->
                val host = chain.request().url.host
                asked += host
                val code = if (host == "panel.example") panel() else 200
                if (code == 0) throw IOException("reset")
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(code).message("").body("".toResponseBody()).build()
            },
        )
        .build()

    private fun get(stream: String?): Int {
        asked.clear()
        val request = Request.Builder().url("http://panel.example/live/u/p/1.ts")
            .apply { if (stream != null) tag(Stream::class.java, Stream(stream)) }
            .build()
        return http.newCall(request).execute().use { it.code }
    }

    @Test
    fun aBlockedChannelStillGoesThroughTheRelay() {
        panel = { 403 }
        assertEquals(200, get("one"))
        assertTrue("$asked", asked.size > 1)
    }

    @Test
    fun aChannelThatWasPlayingIsRefusedAsItIs() {
        assertEquals(200, get("one"))
        panel = { 403 }
        assertEquals("the player decides what a 403 means", 403, get("one"))
        assertEquals("and no other country is asked", listOf("panel.example"), asked)
        // Another channel may well be blocked.
        assertEquals(200, get("two"))
        assertTrue(asked.size > 1)
    }

    @Test
    fun aConnectionThatBreaksIsNotReplacedByOneFromElsewhere() {
        assertEquals(200, get("one"))
        panel = { 0 }
        try {
            get("one")
            fail("the player opens it again itself")
        } catch (e: IOException) {
            assertEquals("reset", e.message)
        }
        assertEquals(listOf("panel.example"), asked)
    }

    @Test
    fun theViewersOwnBackupIsStillTried() {
        assertEquals(200, get("one"))
        gateways = listOf("backup.example")
        for (code in listOf(0, 403)) {
            panel = { code }
            assertEquals(200, get("one"))
            assertEquals(listOf("panel.example", "backup.example"), asked)
        }
    }

    @Test
    fun aRefusalWhileThePanelStillCountsTheLastChannel() {
        panel = { 403 }
        stillCounted = true
        assertEquals(403, get("one"))
        assertEquals(listOf("panel.example"), asked)
    }

    @Test
    fun whatIsNotPlaybackIsAsBefore() {
        assertEquals(200, get(null))
        panel = { 403 }
        try {
            assertEquals(200, get(null))
            assertTrue(asked.size > 1)
        } catch (_: StreamBlockedException) {
            fail("the relay answers")
        }
    }
}
