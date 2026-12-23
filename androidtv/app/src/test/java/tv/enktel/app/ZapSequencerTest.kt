package tv.enktel.app

import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.player.PlaybackCalls
import tv.enktel.app.player.ZapSequencer
import java.io.IOException
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * A one-connection Xtream line answers two overlapping sockets with HTTP 458
 * or a temporary ban, so a channel change has to hang up on the old stream
 * before it dials the new one. These pin that order, first with fakes and then
 * against a real OkHttp call held open by a server that never answers.
 */
class ZapSequencerTest {

    @Test
    fun cancelsTheOldSessionBeforeAnythingElse() {
        val log = mutableListOf<String>()
        val seq = ZapSequencer(
            calls = { session -> log += "cancel:$session"; 2 },
            player = object : ZapSequencer.Switches {
                override fun stopAndClear() { log += "stop" }
                override fun load() { log += "load" }
                override fun prepare() { log += "prepare" }
            },
        )
        val cancelled = seq.switch(previousSession = 7)
        assertEquals(2, cancelled)
        assertEquals(listOf("cancel:7", "stop", "load", "prepare"), log)
    }

    @Test
    fun prepareNeverRunsBeforeTheCancelReturns() {
        var cancelDone = false
        var prepareSawCancel = false
        val seq = ZapSequencer(
            calls = { Thread.sleep(20); cancelDone = true; 1 },
            player = object : ZapSequencer.Switches {
                override fun stopAndClear() = Unit
                override fun load() = Unit
                override fun prepare() { prepareSawCancel = cancelDone }
            },
        )
        seq.switch(previousSession = 1)
        assertTrue(prepareSawCancel)
    }

    @Test
    fun cancelsOnlyTheOldSessionsCalls() {
        ServerSocket(0).use { server ->
            // Accept and hold every connection, never answering: the shape of a
            // live TS response that is still streaming when the viewer zaps.
            val held = mutableListOf<java.net.Socket>()
            val acceptor = thread(isDaemon = true) {
                try { while (true) synchronized(held) { held += server.accept() } } catch (_: IOException) {}
            }
            val client = OkHttpClient.Builder().readTimeout(30, TimeUnit.SECONDS).build()
            val calls = PlaybackCalls(client)
            val url = "http://127.0.0.1:${server.localPort}/live/u/p/1.ts"

            val old = calls.begin("ch-1", "live", 1, 0)
            val oldFailed = CountDownLatch(1)
            thread(isDaemon = true) {
                try { calls.newCall(Request.Builder().url(url).build()).execute() } catch (_: IOException) { oldFailed.countDown() }
            }
            // Wait until the old call is actually on the wire.
            val deadline = System.currentTimeMillis() + 5_000
            while (client.dispatcher.runningCallsCount() == 0 && System.currentTimeMillis() < deadline) Thread.sleep(10)

            val fresh = calls.begin("ch-2", "live", 1, 0)
            val freshCall = calls.newCall(Request.Builder().url(url).build())
            assertEquals(fresh.session, freshCall.request().tag(PlaybackCalls.Tag::class.java)!!.session)

            assertEquals(1, calls.cancel(old.session))
            assertTrue("old call should fail once cancelled", oldFailed.await(5, TimeUnit.SECONDS))
            assertTrue(!freshCall.isCanceled())

            client.dispatcher.executorService.shutdownNow()
            client.connectionPool.evictAll()
            acceptor.interrupt()
        }
    }

    @Test
    fun cancellingANeverStartedSessionIsHarmless() {
        val calls = PlaybackCalls(OkHttpClient())
        assertEquals(0, calls.cancel(0))
        assertEquals(0, calls.cancel(12345))
    }

    @Test
    fun callsCarryTheChannelAndAttempt() {
        val calls = PlaybackCalls(OkHttpClient())
        calls.begin("ch-9", "vod", 3, 1_000)
        val tag = calls.newCall(Request.Builder().url("http://example.invalid/").build())
            .request().tag(PlaybackCalls.Tag::class.java)!!
        assertEquals("ch-9", tag.channelId)
        assertEquals("vod", tag.streamType)
        assertEquals(3, tag.attempt)
    }

    @Test
    fun twoEnginesOnOneClientNeverShareASession() {
        // Multi-view: four engines, one streaming client.
        val client = OkHttpClient()
        val a = PlaybackCalls(client)
        val b = PlaybackCalls(client)
        val ta = a.begin("ch-1", "live", 1, 0)
        val tb = b.begin("ch-2", "live", 1, 0)
        assertTrue(ta.session != tb.session)
        assertTrue(ta.owner != tb.owner)
    }
}
