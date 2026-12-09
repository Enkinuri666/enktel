package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.download.DownloadBudget

/**
 * How many downloads a line can actually carry at once.
 *
 * > Download speeds and connections keep getting metered and slow down,
 * > having users manually pause and continue downloads every few seconds.
 *
 * Nothing limited concurrency. "Download entire series" started every
 * episode, 60 ms apart, and each opened up to four ranged GETs — eighty
 * sockets at a panel that sells two. The surplus is refused the instant it
 * opens, the downloader reads that as a connection cap and ratchets each
 * download down to a single stream, and the line spends itself on handshakes
 * for sockets about to be hung up on.
 *
 * Pausing some by hand freed the line and the rest sped up. That is the
 * workaround in the report, and it is the viewer operating this by hand.
 */
class DownloadBudgetTest {

    @Test
    fun `a two-connection line downloads one file on one stream`() {
        // The common reseller plan. One connection is held back so pressing
        // play on live TV is never refused by the viewer's own downloads,
        // which leaves exactly one for downloading.
        val plan = DownloadBudget.plan(maxConnections = 2)
        assertEquals(1, plan.concurrent)
        assertEquals(1, plan.streamsEach)
    }

    @Test
    fun `a one-connection line still gets a download`() {
        // Reserving from a cap of one would leave zero, and a download that
        // can never start is worse than one that competes with the player.
        val plan = DownloadBudget.plan(maxConnections = 1)
        assertEquals(1, plan.concurrent)
        assertEquals(1, plan.streamsEach)
    }

    @Test
    fun `a line that publishes no cap gets the conservative guess`() {
        // Every plain M3U line and plenty of Xtream panels report nothing.
        // This used to assume four. When four is over the line's real cap the
        // surplus sockets are hung up, the adaptive throttle retires a stream
        // per three aborts, and the download settles at one for good — so the
        // optimistic guess cost far more than it ever won. See DEFAULT_BUDGET.
        val plan = DownloadBudget.plan(maxConnections = 0)
        assertEquals(1, plan.concurrent)
        assertEquals(DownloadBudget.DEFAULT_BUDGET, plan.streamsEach)
        assertEquals(DownloadBudget.plan(0), DownloadBudget.plan(-3))
    }

    @Test
    fun `one file at full width beats five files at a fifth`() {
        // The heart of it. On a four-connection line both finish the season
        // at the same moment, but one of them has the first episode on disk
        // in minutes rather than all of them arriving at the end.
        val plan = DownloadBudget.plan(maxConnections = 5)
        assertEquals(1, plan.concurrent)
        assertEquals(4, plan.streamsEach)
    }

    @Test
    fun `a line with room to spare runs a second download`() {
        // Only once one download cannot use the budget on its own.
        val plan = DownloadBudget.plan(maxConnections = 9)
        assertEquals(2, plan.concurrent)
        assertEquals(DownloadBudget.MAX_STREAMS, plan.streamsEach)
    }

    @Test
    fun `no plan ever asks for more sockets than the line sells`() {
        // The invariant the whole thing exists for. Everything above is a
        // judgement call; this is the one that must hold for every input.
        for (cap in 1..24) {
            val plan = DownloadBudget.plan(cap)
            assertTrue("cap=$cap plan=$plan", plan.concurrent >= 1 && plan.streamsEach >= 1)
            assertTrue(
                "cap=$cap asks for ${plan.sockets} sockets",
                plan.sockets <= maxOf(cap, 1),
            )
        }
    }

    @Test
    fun `a bigger line is never served worse than a smaller one`() {
        var previous = 0
        for (cap in 1..24) {
            val sockets = DownloadBudget.plan(cap).sockets
            assertTrue("cap=$cap went backwards: $previous -> $sockets", sockets >= previous)
            previous = sockets
        }
    }

    @Test
    fun `slots are what is left, never a negative`() {
        val plan = DownloadBudget.plan(9) // two concurrent
        assertEquals(2, DownloadBudget.slotsFree(plan, running = 0))
        assertEquals(1, DownloadBudget.slotsFree(plan, running = 1))
        assertEquals(0, DownloadBudget.slotsFree(plan, running = 2))
        // Start-up reconciliation can briefly believe more are running than a
        // plan allows; the pump must read that as "none free", not as a
        // negative it then loops on.
        assertEquals(0, DownloadBudget.slotsFree(plan, running = 7))
    }

    /**
     * The reservation is for a player. With no player there is nobody to
     * reserve for, and the held-back connection downloads nothing.
     *
     * This is the whole speed difference on a narrow line: a line of two spent
     * every download at one stream — half its width — waiting for a viewer who
     * was not there.
     */
    @Test
    fun `an idle line downloads at its full width`() {
        assertEquals(2, DownloadBudget.plan(2, playbackActive = false).sockets)
        assertEquals(3, DownloadBudget.plan(3, playbackActive = false).sockets)
        assertEquals(4, DownloadBudget.plan(4, playbackActive = false).sockets)
    }

    @Test
    fun `idle is never narrower than being watched`() {
        for (cap in 1..24) {
            val watched = DownloadBudget.plan(cap, playbackActive = true).sockets
            val idle = DownloadBudget.plan(cap, playbackActive = false).sockets
            assertTrue("cap=$cap: idle $idle < watched $watched", idle >= watched)
        }
    }

    /** Whatever the line is doing, never more sockets than it sells. */
    @Test
    fun `an idle line still asks for no more than it has`() {
        for (cap in 1..24) {
            assertTrue(
                "cap=$cap overcommitted while idle",
                DownloadBudget.plan(cap, playbackActive = false).sockets <= cap,
            )
        }
    }

    /**
     * A line that publishes nothing has no width to widen to, so it keeps the
     * standing assumption either way. Reading "no cap" as "unlimited" is how
     * the surplus-socket collapse in DEFAULT_BUDGET happened.
     */
    @Test
    fun `an unpublished cap is not widened by nobody watching`() {
        assertEquals(
            DownloadBudget.plan(0, playbackActive = true),
            DownloadBudget.plan(0, playbackActive = false),
        )
    }

    /**
     * Watching is still the default reading, so every caller that does not
     * know gets the cautious plan rather than the wide one.
     */
    @Test
    fun `the default is the reserved plan`() {
        for (cap in 0..12) {
            assertEquals(DownloadBudget.plan(cap, playbackActive = true), DownloadBudget.plan(cap))
        }
    }

    /**
     * The widening that does not cost a socket.
     *
     * Everything else here counts sockets, because that is what a panel sells
     * and refuses. HTTP/2 carries every concurrent request to a host over one
     * TCP connection, so the count stops being the same thing — and a
     * one-connection line, otherwise pinned to a single worker at whatever
     * rate that socket is shaped to, can run four range requests inside the
     * one connection it was sold.
     */
    @Test
    fun `http2 widens a one-connection line without taking a second socket`() {
        assertEquals(1, DownloadBudget.streamsForProtocol(1, multiplexed = false))
        assertEquals(
            DownloadBudget.MAX_STREAMS,
            DownloadBudget.streamsForProtocol(1, multiplexed = true),
        )
    }

    /**
     * On HTTP/1.1 concurrent requests are concurrent sockets, so the line's
     * cap has to stay in charge. If this ever widened an h1 download it would
     * be opening sockets the panel did not sell — the exact failure the whole
     * budget exists to prevent.
     */
    @Test
    fun `http1 is never widened at all`() {
        for (streams in 1..DownloadBudget.MAX_STREAMS) {
            assertEquals(streams, DownloadBudget.streamsForProtocol(streams, multiplexed = false))
        }
    }

    @Test
    fun `a line already wider than the multiplexed floor keeps its width`() {
        // Not a ceiling: a line allowed more workers than h2 asks for should
        // not be narrowed by speaking a better protocol.
        assertEquals(4, DownloadBudget.streamsForProtocol(4, multiplexed = true))
        assertEquals(8, DownloadBudget.streamsForProtocol(8, multiplexed = true))
    }

    @Test
    fun `multiplexing never narrows a line`() {
        for (streams in 1..12) {
            assertTrue(
                "streams=$streams narrowed by http2",
                DownloadBudget.streamsForProtocol(streams, multiplexed = true) >= streams,
            )
        }
    }

    @Test
    fun `a nonsense stream count still runs one worker`() {
        assertEquals(1, DownloadBudget.streamsForProtocol(0, multiplexed = false))
        assertEquals(1, DownloadBudget.streamsForProtocol(-4, multiplexed = false))
        assertEquals(
            DownloadBudget.MAX_STREAMS,
            DownloadBudget.streamsForProtocol(0, multiplexed = true),
        )
    }

    /**
     * The one-connection line, which is the only one where the reservation in
     * `plan` cannot help: its single socket *is* the player's.
     */
    @Test
    fun `a one-connection line being watched carries no download`() {
        assertFalse(DownloadBudget.linePermitsDownload(1, playbackActive = true))
        assertTrue(DownloadBudget.linePermitsDownload(1, playbackActive = false))
    }

    @Test
    fun `every wider line downloads while it plays`() {
        for (cap in 2..24) {
            assertTrue(
                "cap=$cap should keep downloading during playback",
                DownloadBudget.linePermitsDownload(cap, playbackActive = true),
            )
        }
    }

    /**
     * A line that publishes nothing must not be treated as a line of one.
     * Most plain M3U lines publish nothing, and parking their downloads the
     * moment anything plays would stop downloads working for most viewers.
     */
    @Test
    fun `an unpublished cap is not read as a cap of one`() {
        assertTrue(DownloadBudget.linePermitsDownload(0, playbackActive = true))
        assertTrue(DownloadBudget.linePermitsDownload(-1, playbackActive = true))
    }

    /**
     * The two rules have to agree about the line of one: the plan still floors
     * at a single download, so this is the check that actually keeps the
     * socket free.
     */
    @Test
    fun `the plan alone would still ask a one-connection line for a download`() {
        assertEquals(1, DownloadBudget.plan(1).concurrent)
        assertFalse(DownloadBudget.linePermitsDownload(1, playbackActive = true))
    }

    // ---- Over-cap probe ----------------------------------------------------

    @Test
    fun `the probe is off unless the viewer turned it on`() {
        assertEquals(1, DownloadBudget.overCapStreams(1, 1, enabled = false, refused = false, playbackActive = false))
    }

    @Test
    fun `an opted-in one-connection line tries exactly one more`() {
        assertEquals(2, DownloadBudget.overCapStreams(1, 1, enabled = true, refused = false, playbackActive = false))
    }

    @Test
    fun `a panel that refused once is never probed again`() {
        assertEquals(1, DownloadBudget.overCapStreams(1, 1, enabled = true, refused = true, playbackActive = false))
    }

    @Test
    fun `the probe never runs while something is playing`() {
        assertEquals(1, DownloadBudget.overCapStreams(1, 1, enabled = true, refused = false, playbackActive = true))
    }

    @Test
    fun `an unpublished cap is not probed`() {
        assertEquals(2, DownloadBudget.overCapStreams(2, 0, enabled = true, refused = false, playbackActive = false))
    }

    @Test
    fun `the probe never exceeds the downloader's ceiling`() {
        assertEquals(
            DownloadBudget.MAX_STREAMS,
            DownloadBudget.overCapStreams(DownloadBudget.MAX_STREAMS, 8, enabled = true, refused = false, playbackActive = false),
        )
    }
}
