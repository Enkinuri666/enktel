package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.enktel.app.player.LiveRestarts
import tv.enktel.app.player.LiveRestarts.Cause
import java.io.IOException
import java.net.SocketTimeoutException

/** The count of a channel starting over, which nothing used to report. */
class LiveRestartsTest {

    private fun tuned() = LiveRestarts().apply { beginStream(); onOpened(0) }

    @Test
    fun tuningInIsNotARestart() {
        val s = tuned().snapshot(60_000)
        assertEquals(0, s.count)
        assertNull(s.lastCause)
        assertEquals("none", LiveRestarts.describe(s))
    }

    @Test
    fun everyLaterConnectionIsOne() {
        val r = tuned()
        r.onEnded(Cause.CONNECTION_LOST); r.onOpened(10_000)
        r.onEnded(Cause.PANEL_CLOSED); r.onOpened(20_000)
        val s = r.snapshot(25_000)
        assertEquals(2, s.count)
        assertEquals(Cause.PANEL_CLOSED, s.lastCause)
        assertEquals(5_000, s.lastAgoMs)
        assertEquals("2× (2 in last 5 min)  ·  last: the panel ended the stream, 5s ago", LiveRestarts.describe(s))
    }

    @Test
    fun theFirstCauseIsTheOneReported() {
        // The panel drops the line; ten seconds later the watchdog restarts the
        // picture that froze because of it.
        val r = tuned()
        r.onEnded(Cause.CONNECTION_LOST)
        r.onEnded(Cause.WATCHDOG)
        r.onOpened(12_000)
        assertEquals(Cause.CONNECTION_LOST, r.snapshot(12_000).lastCause)
    }

    @Test
    fun anUnexplainedRestartIsStillCounted() {
        val r = tuned()
        r.onOpened(9_000)
        assertEquals(1, r.snapshot(9_000).count)
        assertEquals(Cause.CONNECTION_LOST, r.snapshot(9_000).lastCause)
    }

    @Test
    fun oldRestartsLeaveTheRecentCount() {
        val r = tuned()
        r.onOpened(10_000)
        r.onOpened(400_000)
        val s = r.snapshot(410_000)
        assertEquals(2, s.count)
        assertEquals(1, s.recent)
    }

    @Test
    fun anotherChannelStartsFromZero() {
        val r = tuned()
        r.onOpened(10_000)
        r.beginStream()
        r.onOpened(11_000)
        assertEquals(0, r.snapshot(11_000).count)
    }

    @Test
    fun silenceIsToldApartFromABrokenConnection() {
        assertEquals(Cause.WENT_QUIET, LiveRestarts.causeOf(IOException(SocketTimeoutException("timeout"))))
        assertEquals(Cause.CONNECTION_LOST, LiveRestarts.causeOf(IOException("unexpected end of stream")))
        assertEquals(Cause.CONNECTION_LOST, LiveRestarts.causeOf(null))
    }

    @Test
    fun restartsNobodySawAreToldApart() {
        val r = tuned()
        assertEquals("none", LiveRestarts.describe(r.snapshot(1_000)))
        r.onUnseen()
        assertEquals("the first connection is not a restart", 0, r.snapshot(1_000).unseen)
        for (t in listOf(10_000L, 20_000L)) {
            r.onEnded(Cause.PANEL_CLOSED)
            r.onOpened(t)
            r.onUnseen()
        }
        assertEquals("2× (2 in last 5 min), none of them seen  ·  last: the panel ended the stream, 1s ago", LiveRestarts.describe(r.snapshot(21_000)))
        r.onOpened(30_000)
        assertEquals("3× (3 in last 5 min), 2 not seen  ·  last: the connection was cut, 1s ago", LiveRestarts.describe(r.snapshot(31_000)))
    }
}
