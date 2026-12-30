package tv.enktel.app

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import tv.enktel.app.player.SteadyStream
import tv.enktel.app.player.SteadyStream.Why
import tv.enktel.app.player.TsSplice.Join

/** Evenings of a raw channel on lines that do what panels do, with the clock wound on by hand. */
class SteadyStreamTest {

    private val tv = TsChannel()

    /**
     * A panel. Second n of the programme is broadcast at time n, and each
     * connection starts [burst] seconds back.
     */
    private inner class Panel(
        val burst: Int = 8,
        /** What the next connection gets: null to be let in, or the refusal. */
        val door: Panel.(attempt: Int) -> IOException? = { null },
        /** How long connection number n lasts, and how it ends. */
        val lasts: (n: Int) -> Pair<Long, IOException?> = { Long.MAX_VALUE to null },
        val shift: (n: Int) -> Long = { 0L },
        /** What connection n gets in place of the broadcast: these seconds, and then the end. */
        val file: (n: Int) -> IntRange? = { null },
    ) {
        var nowMs = 100_000L
        var attempts = 0
        var opened = 0
        var open = 0
        var most = 0
        var lostAt = 0L
        val waits = mutableListOf<Long>()
        val lost = mutableListOf<IOException?>()
        val joins = mutableListOf<Join>()

        fun stream(cancelled: () -> Boolean = { false }) = SteadyStream(
            connect = ::connect,
            now = { nowMs },
            sleep = { waits += it; nowMs += it },
            cancelled = cancelled,
            events = object : SteadyStream.Events {
                override fun onLost(cause: IOException?) { lost += cause; lostAt = nowMs }
                override fun onJoined(how: Join) { joins += how }
            },
        )

        fun connect(): SteadyStream.Connection {
            attempts++
            nowMs += 150
            door(attempts)?.let { throw it }
            val n = ++opened
            open++
            most = maxOf(most, open)
            val (life, end) = lasts(n)
            val endsAt = if (life == Long.MAX_VALUE) life else nowMs + life
            val file = file(n)
            var second = file?.first ?: ((nowMs / 1000).toInt() - burst)
            var bytes = ByteArray(0)
            var at = 0
            return object : SteadyStream.Connection {
                var closed = false
                override fun read(into: ByteArray, offset: Int, length: Int): Int {
                    check(!closed)
                    if (at == bytes.size) {
                        if (file != null && second > file.last) return -1
                        val ready = (second + 1) * 1000L
                        if (maxOf(ready, nowMs) >= endsAt) {
                            nowMs = maxOf(nowMs, endsAt)
                            if (end != null) throw end
                            return -1
                        }
                        nowMs = maxOf(nowMs, ready)
                        bytes = tv.seconds(second..second, shift = shift(n))
                        second++
                        at = 0
                    }
                    // Never the whole second at once, so a cut can fall anywhere.
                    val k = minOf(length, bytes.size - at, 7_001)
                    bytes.copyInto(into, offset, at, at + k)
                    at += k
                    return k
                }
                override fun close() { if (!closed) { closed = true; open-- } }
            }
        }
    }

    /** What came out: the bytes, and for each second when it was complete. */
    private class Watched(val bytes: ByteArray, val lateMs: List<Long>, val end: IOException?)

    private fun watch(panel: Panel, seconds: Int, s: SteadyStream = panel.stream(), keep: Boolean = true): Watched {
        val out = java.io.ByteArrayOutputStream()
        val late = mutableListOf<Long>()
        val buf = ByteArray(8_192)
        val perSecond = tv.seconds(0..0).size
        var first = -1
        var total = 0L
        s.open()
        val until = panel.nowMs + seconds * 1000L
        var end: IOException? = null
        try {
            while (panel.nowMs < until) {
                val n = s.read(buf, 0, buf.size)
                if (n < 0) break
                if (first < 0) first = (panel.nowMs / 1000).toInt() - panel.burst
                if (keep) out.write(buf, 0, n)
                val before = total / perSecond
                total += n
                for (k in before + 1..total / perSecond) late += panel.nowMs - (first + k) * 1000L
            }
        } catch (e: IOException) {
            end = e
        }
        s.close()
        // The first few seconds were already old when the channel was opened.
        return Watched(out.toByteArray(), late.drop(panel.burst), end)
    }

    @Test
    fun aHealthyChannelIsOneConnection() {
        val p = Panel()
        val w = watch(p, 3_600)
        assertEquals(1, p.attempts)
        assertEquals(null, w.end)
        assertEquals(0, w.bytes.size % 188)
    }

    @Test
    fun anEveningOnAPanelThatHangsUpEveryFewMinutes() {
        // Every way a connection ends, from half a minute to four minutes.
        val ends = listOf(null, IOException("reset"), null, SocketTimeoutException("timeout"))
        val p = Panel(lasts = { n -> (30_000L + n * 37_123L % 210_000) to ends[n % ends.size] })
        val w = watch(p, 3_600)
        assertEquals(null, w.end)
        assertTrue("many breaks: ${p.lost.size}", p.lost.size > 25)
        assertEquals(p.lost.size, p.joins.size)
        assertTrue("every one at the very packet", p.joins.all { it == Join.SAME_PACKET })
        assertUnbroken(w.bytes)
        assertTrue("never more than a second and a half behind: ${w.lateMs.max()}", w.lateMs.max() < 1_500)
        assertEquals("never two at once", 1, p.most)
    }

    @Test
    fun aRefusalWhileThePanelStillCountsTheOldConnection() {
        // One connection a line, and five seconds to notice it is gone.
        val refused = IOException("458")
        val p = Panel(
            door = { if (lostAt > 0 && nowMs - lostAt < 5_000) refused else null },
            lasts = { 60_000L to null },
        )
        val w = watch(p, 1_800)
        assertEquals(null, w.end)
        assertTrue(p.lost.size > 25)
        assertTrue(p.joins.all { it == Join.SAME_PACKET })
        assertTrue("inside an eight second buffer: ${w.lateMs.max()}", w.lateMs.max() < 8_000)
    }

    @Test
    fun aPanelThatStaysDownIsGivenUpOn() {
        val p = Panel(door = { if (it > 1) IOException("502") else null }, lasts = { 60_000L to IOException("reset") })
        val w = watch(p, 3_600)
        assertEquals(Why.NOTHING_NEW, (w.end as SteadyStream.GaveUp).why)
        assertEquals("502", w.end.cause?.message)
        assertEquals(listOf(1_000L, 1_000L, 1_000L, 2_000L, 3_000L, 3_000L, 4_000L, 4_000L, 5_000L, 5_000L, 5_000L, 5_000L), p.waits)
    }

    @Test
    fun twentyFiveSecondsWithoutAPanel() {
        val p = Panel(
            door = { if (nowMs in 160_000..185_000) IOException("no route") else null },
            lasts = { n -> if (n == 1) 60_000L to IOException("reset") else Long.MAX_VALUE to null },
        )
        val w = watch(p, 300)
        assertEquals(null, w.end)
        assertEquals("the hole is closed, not shown as a jump of the clock", Join.AFTER_A_GAP, p.joins.single())
        val steps = TsChannel.read(w.bytes).stamps.zipWithNext { a, b -> b - a }
        assertTrue(steps.all { it <= 7_200L })
    }

    @Test
    fun aPanelThatOnlyHasOldSecondsIsNotALoop() {
        // The source behind the panel has died, and every connection gets the same file.
        val p = Panel(file = { n -> if (n == 1) null else 145..159 }, lasts = { 60_000L to null })
        val w = watch(p, 3_600)
        assertEquals(Why.ONLY_REPEATS, (w.end as SteadyStream.GaveUp).why)
        assertUnbroken(w.bytes)
    }

    /** The broadcast from second 92 on, not a byte twice or missing. */
    private fun assertUnbroken(bytes: ByteArray) {
        val one = tv.seconds(0..0).size
        for (k in 0 until bytes.size / one) {
            assertArrayEquals("second $k", tv.seconds(92 + k..92 + k), bytes.copyOfRange(k * one, (k + 1) * one))
        }
    }

    @Test
    fun twoDevicesDoNotKnockEachOtherOffAllEvening() {
        val p = Panel(lasts = { 1_200L to null })
        val w = watch(p, 3_600)
        assertEquals(Why.CUT_SHORT, (w.end as SteadyStream.GaveUp).why)
        assertEquals(SteadyStream.MAX_BRIEF, p.attempts)
        assertTrue("slower and slower: ${p.waits}", p.waits.takeLast(3).all { it == 8_000L })
    }

    @Test
    fun aFewShortConnectionsAreForgiven() {
        val p = Panel(lasts = { n -> (if (n % 5 == 0) 40_000L else 1_500L) to null })
        val w = watch(p, 3_600)
        assertEquals(null, w.end)
        assertTrue(p.attempts > 100)
    }

    @Test
    fun theSourceBehindThePanelRestarts() {
        val p = Panel(lasts = { 120_000L to null }, shift = { n -> n * 5_000L * 90_000 })
        val w = watch(p, 1_200)
        assertEquals(null, w.end)
        val out = TsChannel.read(w.bytes)
        assertTrue(out.stamps.zipWithNext().all { (a, b) -> b - a in 1..7_200 })
    }

    @Test
    fun somethingThatIsNotAChannelEndsWhereItEnds() {
        val text = "ID3 some radio".toByteArray()
        for (end in listOf(null, IOException("reset"))) {
            var sent = false
            var opened = 0
            val s = SteadyStream(
                connect = {
                    opened++
                    object : SteadyStream.Connection {
                        override fun read(into: ByteArray, offset: Int, length: Int): Int {
                            if (sent) { if (end != null) throw end; return -1 }
                            sent = true
                            text.copyInto(into, offset)
                            return text.size
                        }
                        override fun close() = Unit
                    }
                },
                now = { 0L },
                sleep = { fail("nothing to wait for") },
            )
            s.open()
            val buf = ByteArray(100)
            assertEquals(text.size, s.read(buf, 0, 100))
            try {
                assertEquals(-1, s.read(buf, 0, 100))
                assertEquals(null, end)
            } catch (e: IOException) {
                assertEquals(end, e)
            }
            assertEquals(1, opened)
        }
    }

    @Test
    fun changingTheChannelOpensNothing() {
        var gone = false
        val p = Panel(lasts = { 10_000L to IOException("Canceled") })
        val s = p.stream { gone }
        s.open()
        val buf = ByteArray(8_192)
        while (p.nowMs < 109_000) s.read(buf, 0, buf.size)
        gone = true
        try {
            while (true) s.read(buf, 0, buf.size)
        } catch (e: IOException) {
            assertFalse(e is SteadyStream.GaveUp)
        }
        s.close()
        assertEquals(1, p.attempts)
        assertEquals(0, p.open)
    }

    @Test
    fun aReadThatIsCalledOffIsNotABreak() {
        val p = Panel(lasts = { 10_000L to IOException("wrapped", InterruptedIOException()) })
        val w = watch(p, 60)
        assertEquals("wrapped", w.end?.message)
        assertEquals(1, p.attempts)
    }
}
