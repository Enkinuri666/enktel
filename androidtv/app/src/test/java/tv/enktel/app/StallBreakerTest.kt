package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.download.StallBreaker

/**
 * The breaker that hangs up on a download connection worth replacing.
 *
 * Two real cases drive these: one episode downloading at 34 KB/s for hours
 * while a film on the same line ran at megabytes, and a film that opened at
 * 3.2-3.5 MB/s and settled at 1.2-1.4. Neither ever failed, so nothing ever
 * retried.
 *
 * Every test drives wall-clock time by hand. Nothing here opens a socket.
 */
class StallBreakerTest {

    private val big = 500L * 1024 * 1024
    private val mb = 1024L * 1024

    /** A clock and a connection, fed at whatever rates a test asks for. */
    private class Line(val breaker: StallBreaker) {
        var now = 0L
        var breaks = 0

        /** Run at [bps] for [seconds]; returns true if it broke in that time. */
        fun run(bps: Long, seconds: Int): Boolean {
            var broke = false
            repeat(seconds) {
                now += 1000
                if (breaker.sample(bps.toInt(), now)) {
                    broke = true
                    breaks++
                    // What the downloader does next: a new connection, whose
                    // window starts now.
                    breaker.startConnection(now)
                }
            }
            return broke
        }
    }

    private fun line(remaining: Long = big) =
        Line(StallBreaker(remaining)).also { it.breaker.startConnection(0) }

    // ---- The bad node ------------------------------------------------------

    @Test
    fun `a node stuck on the floor is dropped`() {
        val l = line()
        assertTrue(l.run(34 * 1024L, seconds = 120))
        assertTrue(l.breaker.redialCount >= 1)
    }

    @Test
    fun `it waits out the grace and sample windows before judging`() {
        val l = line()
        var firstBreak = 0L
        repeat(200) {
            l.now += 1000
            if (firstBreak == 0L && l.breaker.sample(34 * 1024, l.now)) firstBreak = l.now
        }
        assertTrue("never judged at all", firstBreak > 0)
        assertTrue(
            "judged after only ${firstBreak}ms",
            firstBreak >= StallBreaker.GRACE_MS + StallBreaker.SAMPLE_MS,
        )
    }

    @Test
    fun `a healthy connection is never dropped`() {
        val l = line()
        assertFalse(l.run(2 * mb, seconds = 900))
        assertEquals(0, l.breaker.redialCount)
    }

    @Test
    fun `a modest but steady rate is left alone`() {
        // Over the floor, and never fast enough for decay to mean anything.
        val l = line()
        assertFalse(l.run(StallBreaker.FLOOR_BPS + 8 * 1024, seconds = 600))
    }

    // ---- Shaping -----------------------------------------------------------

    @Test
    fun `a connection shaped to a third of its own best is replaced`() {
        val l = line()
        assertFalse("3.5 MB/s is not a problem", l.run(3_500_000, seconds = 120))
        assertTrue("shaped to 1.2 MB/s and stayed there", l.run(1_200_000, seconds = 120))
    }

    @Test
    fun `the real measured decay is caught`() {
        // The numbers off the device: opens at 3.2-3.5, settles at 1.2-1.4.
        val l = line()
        l.run(3_200_000, seconds = 120)
        assertTrue(l.run(1_400_000, seconds = 120))
    }

    @Test
    fun `an ordinary dip is not shaping`() {
        val l = line()
        l.run(3 * mb, seconds = 120)
        // Two thirds of best: variance, not a shaped connection.
        assertFalse(l.run(2 * mb, seconds = 120))
    }

    @Test
    fun `decay is ignored when the best rate was never much`() {
        val l = line()
        // Best stays under DECAY_MIN_BEST_BPS, so only the floor can fire —
        // and this never reaches it.
        l.run(400 * 1024L, seconds = 120)
        assertFalse(l.run(300 * 1024L, seconds = 120))
    }

    // ---- Knowing when to stop ---------------------------------------------

    @Test
    fun `it stands down when replacing the connection buys nothing`() {
        val l = line()
        // Every node serves the same 34 KB/s: the line is the slow part.
        l.run(34 * 1024L, seconds = 600)
        assertFalse("should have stopped re-dialling", l.breaker.armed)
        assertTrue("gave more than one node a chance", l.breaks >= 2)
    }

    @Test
    fun `it keeps renewing while renewing keeps working`() {
        // A panel that bursts every new connection for a minute and then
        // shapes it — which is what a long download actually meets, and the
        // whole reason to renew rather than to give up.
        val b = StallBreaker(4L * 1024 * mb)
        b.startConnection(0)
        var now = 0L
        var ageSeconds = 0
        var renewals = 0
        repeat(3_000) {
            val rate = if (ageSeconds < 60) 3 * mb else 1_200_000L
            now += 1000
            ageSeconds++
            if (b.sample(rate.toInt(), now)) {
                renewals++
                b.startConnection(now)
                ageSeconds = 0
            }
        }
        assertTrue("renewed only $renewals times in 50 minutes", renewals > 10)
        assertTrue("a renewal that pays for itself must not cost budget", b.armed)
        assertEquals("productive renewals should be refunded", 0, b.redialCount)
    }

    @Test
    fun `a hopeless line cannot burn more than the re-dial budget`() {
        val l = line()
        l.run(34 * 1024L, seconds = 3_600)
        assertTrue(
            "re-dialled ${l.breaks} times",
            l.breaks <= StallBreaker.MAX_REDIALS,
        )
    }

    // ---- Not worth it ------------------------------------------------------

    @Test
    fun `a nearly finished download is not worth re-dialling`() {
        assertFalse(StallBreaker(StallBreaker.MIN_REMAINING_BYTES - 1).armed)
    }

    @Test
    fun `a download with real bytes left is worth re-dialling`() {
        assertTrue(StallBreaker(StallBreaker.MIN_REMAINING_BYTES).armed)
    }

    @Test
    fun `an unarmed breaker never breaks`() {
        val l = Line(StallBreaker(StallBreaker.MIN_REMAINING_BYTES - 1))
            .also { it.breaker.startConnection(0) }
        assertFalse(l.run(1024, seconds = 600))
    }

    // ---- Arithmetic --------------------------------------------------------

    @Test
    fun `the reported rate is what was measured`() {
        val b = StallBreaker(big)
        b.startConnection(0)
        b.sample(100_000, 1_000)
        assertEquals(100_000L, b.rateBps(1_000))
    }

    @Test
    fun `a zero-length window does not divide by zero`() {
        val b = StallBreaker(big)
        b.startConnection(5_000)
        assertEquals(0L, b.rateBps(5_000))
    }

    @Test
    fun `a connection that never delivers a byte is still judged`() {
        val l = line()
        assertTrue(l.run(0, seconds = 120))
    }

    @Test
    fun `nothing is judged before a window has closed`() {
        val b = StallBreaker(big)
        b.startConnection(0)
        var now = 0L
        // Strictly inside the window: the instant it closes is the instant a
        // verdict is due, and that is a different test.
        val window = StallBreaker.GRACE_MS + StallBreaker.SAMPLE_MS
        while (now + 1000 < window) {
            now += 1000
            assertFalse("judged at ${now}ms, before the window closed", b.sample(0, now))
        }
        assertTrue("the window should close on the next read", b.sample(0, window))
    }

    // ---- Judged against the line, not only against itself ------------------

    @Test
    fun `a node far below what the line carries is replaced`() {
        // The measured case: 382 KB/s on a line whose films run at 3.5 MB/s.
        // Over the floor, and never fast enough for its own decay rule to see
        // anything — invisible without the line's memory.
        val b = StallBreaker(big, lineBestBps = 3_500_000)
        b.startConnection(0)
        var now = 0L
        var broke = false
        repeat(120) {
            now += 1000
            if (b.sample(382_000, now)) broke = true
        }
        assertTrue("382 KB/s on a 3.5 MB/s line is a bad node", broke)
    }

    @Test
    fun `the same rate is left alone when the line has never done better`() {
        val l = line()
        assertFalse(l.run(382_000, seconds = 300))
    }

    @Test
    fun `a fair share of the line is not a bad node`() {
        val b = StallBreaker(big, lineBestBps = 3_500_000)
        b.startConnection(0)
        var now = 0L
        var broke = false
        // Half the line's best: a smaller file on a busier evening, not a
        // node worth tearing down.
        repeat(120) {
            now += 1000
            if (b.sample(1_750_000, now)) broke = true
        }
        assertFalse(broke)
    }

    @Test
    fun `a line that has never been fast is not used as a yardstick`() {
        val b = StallBreaker(big, lineBestBps = StallBreaker.LINE_MIN_BEST_BPS - 1)
        b.startConnection(0)
        var now = 0L
        var broke = false
        repeat(300) {
            now += 1000
            if (b.sample(300 * 1024, now)) broke = true
        }
        assertFalse("too little evidence to call this a bad node", broke)
    }

    @Test
    fun `every completed window is reported to the line's memory`() {
        val seen = mutableListOf<Long>()
        val b = StallBreaker(big, onWindow = { seen += it })
        b.startConnection(0)
        var now = 0L
        repeat(120) {
            now += 1000
            b.sample(2 * mb.toInt(), now)
        }
        assertTrue("nothing was reported", seen.isNotEmpty())
        assertTrue("reported ${seen.max()}", seen.max() >= 2 * mb - 64 * 1024)
    }

    @Test
    fun `nothing is reported before a window closes`() {
        val seen = mutableListOf<Long>()
        val b = StallBreaker(big, onWindow = { seen += it })
        b.startConnection(0)
        b.sample(1_000_000, 1_000)
        assertTrue(seen.isEmpty())
    }
}
