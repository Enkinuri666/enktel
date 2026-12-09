package tv.enktel.app.data.download

/**
 * How many downloads may run at once, and how wide each one may be.
 *
 * ### The report
 *
 * > Download speeds and connections keep getting metered and slow down,
 * > having users manually pause and continue downloads every few seconds to
 * > keep the speed up.
 *
 * Nothing limited how many downloads ran at the same time. [DownloadHub]'s
 * `enqueueMany` — which is what "Download season" and "Download entire series"
 * call — walked the list and started every entry, 60 ms apart. Each of those
 * then opened up to four concurrent ranged GETs of its own.
 *
 * A twenty-episode season is therefore eighty simultaneous requests at a panel
 * that sells one, two or three connections. The surplus sockets are refused or
 * reset the instant they open; [ParallelDownloader]'s adaptive throttle reads
 * that — correctly — as a connection cap and ratchets each download down to a
 * single stream; and the line spends its capacity on handshakes for sockets
 * that are about to be hung up on. Everything crawls, and it crawls worse the
 * more the viewer asked for.
 *
 * Pausing a few downloads frees the line and the rest speed up. That is the
 * workaround in the report, and it is the viewer hand-operating the admission
 * control this object exists to be.
 *
 * ### Why one download at a time is the right answer, not a compromise
 *
 * On a line with four connections the choice is twenty episodes at a twentieth
 * of the speed or one episode at full speed. They finish the whole season at
 * the same moment, but the second one has the first episode on disk in a few
 * minutes rather than all twenty arriving at the end. Only a line with more
 * connections than one download can use gets a second concurrent download.
 *
 * Pure, and [DownloadBudgetTest] pins it: this decides whether a season
 * download is usable, and it is the kind of arithmetic that is easy to get
 * subtly wrong and impossible to notice from the code.
 */
object DownloadBudget {

    /**
     * Sockets assumed when the panel publishes no cap.
     *
     * Every plain M3U line and plenty of Xtream panels report nothing. This
     * was four, on the reasoning that four is below the per-IP cap such panels
     * typically enforce. For a good many lines it is not, and the way that
     * failed was invisible from here and miserable to watch: the surplus
     * sockets are accepted and then hung up, [ParallelDownloader]'s adaptive
     * throttle reads three aborts in a row exactly as designed and retires a
     * stream, and it repeats until one is left. A download that opened at full
     * speed settles to a single stream within seconds and stays there, because
     * restoring a stream needs a clean 2 MB and a minute without a change, and
     * the restored stream is aborted again on arrival. Every download pays it
     * afresh.
     *
     * Two is the honest guess for a line that will not say. A line that could
     * have spared four loses some throughput; a line that could not stops
     * collapsing to one, which is the worse of the two by a distance.
     */
    const val DEFAULT_BUDGET = 2

    /** Ceiling on range workers in one download, from [ParallelDownloader]. */
    const val MAX_STREAMS = 4

    /** What to run right now. */
    data class Plan(
        /** How many downloads may be in flight together. Never below 1. */
        val concurrent: Int,
        /** Range workers each of those may open. Never below 1. */
        val streamsEach: Int,
    ) {
        /** Sockets this plan will actually ask the line for. */
        val sockets: Int get() = concurrent * streamsEach
    }

    /**
     * The plan for a line that publishes [maxConnections].
     *
     * One connection is held back whenever the panel names a cap **and a
     * player is holding the line**, because the viewer pressing play on a live
     * channel while a download runs must not be refused by their own
     * downloads. While nothing is playing there is nobody to reserve for, and
     * the reservation was pure loss: a two-connection line ran every download
     * at one stream instead of two, for the whole download, however long
     * nobody watched anything.
     *
     * A line that publishes nothing keeps the long-standing assumption of two
     * either way, rather than inventing a width against a number nobody
     * stated — see [DEFAULT_BUDGET] for how four failed.
     */
    fun plan(maxConnections: Int, playbackActive: Boolean = true): Plan {
        val budget =
            if (maxConnections <= 0) DEFAULT_BUDGET
            else if (playbackActive) (maxConnections - 1).coerceAtLeast(1)
            // Nothing is playing, so the connection held back for the player
            // is idle, and an idle connection downloads nothing. A line of two
            // spent the whole of every download at half its width waiting for
            // a viewer who was not there. The reservation comes back the
            // moment one is: see DownloadHub.watchPlaybackHold, which re-plans
            // a running download rather than letting it keep the socket.
            else maxConnections
        val streamsEach = budget.coerceIn(1, MAX_STREAMS)
        // Integer division on purpose: a budget of six runs one download at
        // four streams rather than two at three, because a download that is
        // finishing is worth more than two that are halfway.
        val concurrent = (budget / streamsEach).coerceAtLeast(1)
        return Plan(concurrent = concurrent, streamsEach = streamsEach)
    }

    /**
     * How many more downloads may start, given how many are already running.
     *
     * Negative never happens, but clamping says so rather than leaving the
     * caller to find out: [DownloadHub] reconciles orphaned rows at start-up
     * and can briefly believe more are running than a plan allows.
     */
    fun slotsFree(plan: Plan, running: Int): Int =
        (plan.concurrent - running).coerceAtLeast(0)

    /**
     * Whether the line can carry a download at all right now.
     *
     * [plan] reserves a connection for the player, which is the right answer
     * for every line that has one to spare. A line that sells exactly one has
     * not: its single socket is the one the player is using, and the plan's
     * floor of one download still asks for a second. The panel refuses it —
     * and on a good many panels what it refuses is whichever request arrives
     * second, which is as likely to be the player's next segment as the
     * download's. The viewer who started a download in the background sees
     * the film they are watching stop.
     *
     * So on a one-connection line, watching wins. Downloads are parked while
     * a player holds the line and picked up again when it lets go, which is
     * what the viewer would do by hand if they knew to — and the same shape
     * as the Wi-Fi-only policy parking them until an unmetered network is
     * back. Every wider line is unaffected: there the reservation in [plan]
     * already keeps the player's socket free.
     */
    fun linePermitsDownload(maxConnections: Int, playbackActive: Boolean): Boolean =
        !(maxConnections == 1 && playbackActive)

    /**
     * Range workers to run, once the protocol is known.
     *
     * Everything above counts sockets, because that is what a panel sells and
     * what it refuses. HTTP/2 breaks the equivalence: it carries every
     * concurrent request to a host over **one** TCP connection. So a line that
     * sells a single connection — pinned by [plan] to one worker, and to
     * whatever rate that one socket is shaped to — can run several range
     * requests at once while the panel still sees the one connection it sold.
     *
     * This is the only way to widen a one-connection line without opening a
     * socket it did not sell. It applies only when the handshake actually
     * negotiated h2, which in practice means an HTTPS panel whose edge
     * supports it: on HTTP/1.1 concurrent requests mean concurrent sockets,
     * and the line's cap stays in charge.
     *
     * A panel counting *requests* rather than connections could still read
     * this as over its limit. Nothing in the protocol says which one does.
     */
    fun streamsForProtocol(lineStreams: Int, multiplexed: Boolean): Int {
        val floor = lineStreams.coerceAtLeast(1)
        return if (multiplexed) floor.coerceAtLeast(MAX_STREAMS) else floor
    }

    /**
     * Streams for one download once the opt-in over-cap probe has had its say.
     *
     * A line's `max_connections` is what the panel *declares*; some panels
     * only enforce it on live streams, or count a ranged VOD request
     * differently. The only way to find out is to ask, so when the viewer has
     * opted in this adds exactly one connection beyond the plan — never more —
     * and the first refusal from that panel ([refused]) ends the experiment
     * for good. Never while something is playing: the extra socket must not
     * be the one that costs the viewer their stream.
     */
    fun overCapStreams(
        planned: Int,
        maxConnections: Int,
        enabled: Boolean,
        refused: Boolean,
        playbackActive: Boolean,
    ): Int {
        val base = planned.coerceAtLeast(1)
        if (!enabled || refused || playbackActive || maxConnections <= 0) return base
        return (base + 1).coerceAtMost(MAX_STREAMS)
    }
}
