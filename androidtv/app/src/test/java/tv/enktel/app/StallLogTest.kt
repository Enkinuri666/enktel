package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.enktel.app.player.StallLog
import tv.enktel.app.player.StallLog.Cause

/** The wait counters behind the films and series stats overlay. */
class StallLogTest {

    private fun log() = StallLog().also { it.beginStream(0) }

    @Test
    fun `startup is timed from the request to the first ready frame`() {
        val l = log()
        l.onBuffering(10)
        assertEquals(Cause.STARTUP, l.snapshot(500).waiting)
        assertEquals(-1L, l.snapshot(500).startupMs)
        l.onReady(1_800)
        val s = l.snapshot(2_000)
        assertEquals(1_800L, s.startupMs)
        assertNull(s.waiting)
        assertEquals(0, s.rebuffers)
    }

    @Test
    fun `a wait during steady playback is a rebuffer`() {
        val l = log()
        l.onReady(1_000)
        l.onBuffering(60_000)
        assertEquals(Cause.REBUFFER, l.snapshot(61_000).waiting)
        l.onReady(64_000)
        l.onBuffering(120_000)
        l.onReady(122_000)
        val s = l.snapshot(130_000)
        assertEquals(2, s.rebuffers)
        assertEquals(6_000L, s.rebufferTotalMs)
        assertEquals(4_000L, s.longestRebufferMs)
        assertEquals(2_000L, s.lastRebufferMs)
        assertEquals(0, s.seekWaits)
    }

    @Test
    fun `a rebuffer still going on counts at its length so far`() {
        val l = log()
        l.onReady(1_000)
        l.onBuffering(10_000)
        val s = l.snapshot(17_000)
        assertEquals(1, s.rebuffers)
        assertEquals(7_000L, s.rebufferTotalMs)
        assertEquals(7_000L, s.longestRebufferMs)
        assertEquals(7_000L, s.waitingForMs)
    }

    @Test
    fun `a wait right after a seek is the seek's, not a rebuffer`() {
        val l = log()
        l.onReady(1_000)
        l.onSeek(30_000)
        l.onBuffering(30_010)
        l.onReady(31_500)
        val s = l.snapshot(40_000)
        assertEquals(0, s.rebuffers)
        assertEquals(1, s.seekWaits)
        assertEquals(1_490L, s.seekWaitTotalMs)
    }

    @Test
    fun `a wait long after a seek is a rebuffer again`() {
        val l = log()
        l.onReady(1_000)
        l.onSeek(30_000)
        l.onBuffering(30_010)
        l.onReady(31_000)
        l.onBuffering(90_000)
        assertEquals(Cause.REBUFFER, l.snapshot(90_500).waiting)
        assertEquals(1, l.snapshot(90_500).rebuffers)
    }

    @Test
    fun `seeking out of a stall closes the stall and starts a seek wait`() {
        val l = log()
        l.onReady(1_000)
        l.onBuffering(10_000)
        // No new buffering callback: the player was already buffering.
        l.onSeek(15_000)
        assertEquals(Cause.SEEK, l.snapshot(15_500).waiting)
        l.onReady(16_000)
        val s = l.snapshot(20_000)
        assertEquals(1, s.rebuffers)
        assertEquals(5_000L, s.rebufferTotalMs)
        assertEquals(1, s.seekWaits)
        assertEquals(1_000L, s.seekWaitTotalMs)
    }

    @Test
    fun `recent rebuffers forget stalls older than the window`() {
        val l = log()
        l.onReady(1_000)
        l.onBuffering(10_000); l.onReady(11_000)
        l.onBuffering(400_000); l.onReady(401_000)
        val s = l.snapshot(420_000)
        assertEquals(2, s.rebuffers)
        assertEquals(1, s.recentRebuffers)
    }

    @Test
    fun `a new stream starts every counter again`() {
        val l = log()
        l.onReady(1_000)
        l.onBuffering(10_000); l.onReady(12_000)
        l.beginStream(50_000)
        val s = l.snapshot(50_100)
        assertEquals(0, s.rebuffers)
        assertEquals(0L, s.rebufferTotalMs)
        assertEquals(-1L, s.startupMs)
        assertEquals(Cause.STARTUP, s.waiting)
    }

    @Test
    fun `stopping ends the current wait`() {
        val l = log()
        l.onReady(1_000)
        l.onBuffering(10_000)
        l.onStopped(13_000)
        val s = l.snapshot(20_000)
        assertNull(s.waiting)
        assertEquals(3_000L, s.rebufferTotalMs)
    }
}
