package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.download.StallBreaker

/**
 * The bad-delivery-node breaker.
 *
 * The case it was written for: one episode downloading at 34 KB/s for hours
 * while a film on the same line ran at megabytes a second. Nothing failed, so
 * nothing retried.
 */
class StallBreakerTest {

    private val big = 500L * 1024 * 1024

    /** Feed a steady rate for a stretch of wall clock; returns when it broke. */
    private fun run(
        breaker: StallBreaker,
        bytesPerSecond: Long,
        seconds: Int,
        startAt: Long = 0L,
    ): Long? {
        breaker.startConnection(startAt)
        for (sec in 1..seconds) {
            val now = startAt + sec * 1000L
            if (breaker.sample(bytesPerSecond.toInt(), now)) return now
        }
        return null
    }

    @Test
    fun `a node stuck on the floor is dropped once the window is up`() {
        val b = StallBreaker(big)
        val brokeAt = run(b, 34L * 1024, seconds = 120)
        assertTrue("should have re-dialled a 34 KB/s node", brokeAt != null)
        assertEquals(1, b.redialCount)
    }

    @Test
    fun `it waits out the grace and sample windows before judging`() {
        val b = StallBreaker(big)
        val brokeAt = run(b, 34L * 1024, seconds = 120)!!
        assertTrue(
            "broke after only ${brokeAt}ms",
            brokeAt >= StallBreaker.GRACE_MS + StallBreaker.SAMPLE_MS,
        )
    }

    @Test
    fun `a healthy node is never dropped`() {
        val b = StallBreaker(big)
        assertEquals(null, run(b, 2L * 1024 * 1024, seconds = 600))
        assertEquals(0, b.redialCount)
    }

    @Test
    fun `a rate just over the floor is left alone`() {
        val b = StallBreaker(big)
        assertEquals(null, run(b, StallBreaker.FLOOR_BPS + 1024, seconds = 300))
    }

    @Test
    fun `a slow start that comes good does not count against the connection`() {
        val b = StallBreaker(big)
        // Under the floor, but only for part of the first window.
        b.startConnection(0)
        var now = 0L
        repeat(10) { now += 1000; b.sample((20L * 1024).toInt(), now) }
        // Then healthy for a long stretch.
        repeat(300) {
            now += 1000
            assertFalse(b.sample((3L * 1024 * 1024).toInt(), now))
        }
        assertEquals(0, b.redialCount)
    }

    @Test
    fun `it gives up on re-dialling once the line itself is the slow part`() {
        val b = StallBreaker(big)
        repeat(StallBreaker.MAX_REDIALS) {
            assertTrue(b.armed)
            assertTrue(run(b, 34L * 1024, seconds = 120) != null)
        }
        assertFalse("every node was slow; that is the line", b.armed)
        assertEquals(StallBreaker.MAX_REDIALS, b.redialCount)
    }

    @Test
    fun `a nearly finished download is not worth re-dialling`() {
        val b = StallBreaker(StallBreaker.MIN_REMAINING_BYTES - 1)
        assertFalse(b.armed)
    }

    @Test
    fun `a download with real bytes left is worth re-dialling`() {
        assertTrue(StallBreaker(StallBreaker.MIN_REMAINING_BYTES).armed)
    }

    @Test
    fun `the reported rate is what was actually measured`() {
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
}
