package tv.enktel.app.data.download

/**
 * Decides when a download connection is bad enough to hang up on.
 *
 * ### The two ways a transfer goes wrong without failing
 *
 * **A bad node.** Xtream panels load-balance across delivery nodes, and a
 * download handed a congested one stays on it for the whole file. A 500 MB
 * episode crawls at tens of KB/s for hours while another file on the very
 * same line runs at megabytes a second. Nothing fails, so nothing retries.
 *
 * **Shaping.** A transfer opens at several MB/s, then settles to a fraction
 * of that and stays there. Many panels burst a new connection and then shape
 * it down toward the file's own bitrate, which is a per-connection decision —
 * a fresh connection starts the burst again.
 *
 * Both are invisible to ordinary retry logic, because bytes keep arriving and
 * the socket never drops. Both are fixed the same way: hang up and dial
 * again. Ranges make that free — the bytes already written stay written, and
 * the next request resumes at the cursor.
 *
 * ### Why it stops
 *
 * A line that is simply slow, or a panel that shapes every connection the
 * same way, would otherwise be re-dialled forever, spending its throughput on
 * connection setup. So the breaker judges its own work: if a fresh connection
 * does not beat the one it replaced, re-dialling is not the answer here and
 * it stands down for the rest of the chunk. [MAX_REDIALS] caps it regardless.
 */
class StallBreaker(
    private val remainingBytes: Long,
    /**
     * The best sustained rate any download has reached on this line, or 0
     * when the line has not been measured yet.
     *
     * This is what lets the breaker catch a connection that is slow without
     * being slow *for itself*. A node serving 380 KB/s is over the floor and
     * has no better past of its own to be compared against, so neither of the
     * other rules sees anything wrong — but on a line that routinely carries
     * 3.5 MB/s it is plainly a bad node.
     */
    private val lineBestBps: Long = 0,
    /** Called with each completed window's rate, so the line's memory of
     *  itself can be kept up to date. */
    private val onWindow: (Long) -> Unit = {},
    private val floorBps: Long = FLOOR_BPS,
    private val graceMs: Long = GRACE_MS,
    private val sampleMs: Long = SAMPLE_MS,
    private val maxRedials: Int = MAX_REDIALS,
    private val minRemaining: Long = MIN_REMAINING_BYTES,
    private val decayPercent: Int = DECAY_PERCENT,
) {
    companion object {
        /**
         * Throughput under which a node is written off outright.
         *
         * Far below anything a working node serves, and far above the rates
         * that prompted this, so an honestly slow link is never mistaken for
         * a bad node.
         */
        const val FLOOR_BPS = 192L * 1024

        /** Ignored at the start of a connection: TLS, the first congestion
         *  window and the server seeking into the file all happen before the
         *  steady rate does. */
        const val GRACE_MS = 12_000L

        /** The rate is judged over a window this long. One stalled moment is
         *  not a bad node. */
        const val SAMPLE_MS = 18_000L

        /** Connections replaced before the breaker gives up regardless. */
        const val MAX_REDIALS = 6

        /** Below this there is nothing to save: re-dialling would cost more
         *  than the rest of the transfer is worth. */
        const val MIN_REMAINING_BYTES = 24L * 1024 * 1024

        /**
         * A connection holding less than this share of its own best rate is
         * treated as shaped.
         *
         * Half. Throughput varies and a transfer that merely dips must not be
         * torn down, but a connection holding less than half of what it was
         * doing a minute ago is not varying, it is being shaped. The case this
         * was measured against opened at 3.2-3.5 MB/s and settled at 1.2-1.4,
         * which a stricter threshold would have sat through.
         *
         * Firing too readily is cheap here: a renewal that buys nothing is
         * refunded and, twice over, stands the breaker down.
         */
        const val DECAY_PERCENT = 50

        /**
         * Decay is only meaningful above this rate. Beneath it the absolute
         * floor is the relevant test, and "40% of not very much" is noise.
         */
        const val DECAY_MIN_BEST_BPS = 512L * 1024

        /**
         * Share of the line's known best rate below which a connection is
         * treated as a bad node, however steady it is.
         *
         * A quarter. Deliberately far down: files differ, and a download
         * reaching a third of the line's best may simply be a smaller file on
         * a busier evening. Under a quarter of what this very line has been
         * seen to carry is not that.
         */
        const val LINE_SHARE_PERCENT = 25

        /** A line's memory is only worth comparing against once it has seen a
         *  rate worth having. */
        const val LINE_MIN_BEST_BPS = 1024L * 1024

        /** A replacement connection must beat the rate that caused the break
         *  by this much to count as an improvement. */
        private const val IMPROVEMENT_PERCENT = 110

        /**
         * Replacements in a row that bought nothing before the breaker stands
         * down.
         *
         * Not one: a panel can hand out two congested nodes in a row, and
         * giving up on the first disappointment would leave the download on a
         * bad node for the sake of a single sample. Two in a row is a pattern,
         * and the pattern means the line, not the node.
         */
        private const val NO_GAIN_BEFORE_STAND_DOWN = 2
    }

    private var redials = 0
    private var windowStart = 0L
    private var windowBytes = 0L
    private var bestBps = 0L
    private var lastBreakBps = 0L
    private var awaitingVerdict = false
    private var noGainRuns = 0
    private var standDown = false

    /** Connections replaced so far. */
    val redialCount: Int get() = redials

    /** The best windowed rate this chunk has seen, bytes per second. */
    val bestRateBps: Long get() = bestBps

    /** True while replacing the connection could still plausibly pay off. */
    val armed: Boolean
        get() = !standDown && redials < maxRedials && remainingBytes >= minRemaining

    /** Called when a connection opens, and whenever its rate is re-judged. */
    fun startConnection(nowMs: Long) {
        windowStart = nowMs
        windowBytes = 0
    }

    /**
     * Fold in one read.
     *
     * @return true when this connection has earned replacing. Saying true
     *   spends one re-dial.
     */
    fun sample(bytes: Int, nowMs: Long): Boolean {
        windowBytes += bytes
        if (nowMs - windowStart < graceMs + sampleMs) return false
        val rate = rateBps(nowMs)

        // The window that follows a break is the verdict on that break: a
        // replacement that is no better says re-dialling is not what is wrong
        // here, and the breaker has no business tearing down a third.
        if (awaitingVerdict) {
            awaitingVerdict = false
            if (rate * 100 < lastBreakBps * IMPROVEMENT_PERCENT) {
                if (++noGainRuns >= NO_GAIN_BEFORE_STAND_DOWN) standDown = true
                startConnection(nowMs)
                return false
            }
            noGainRuns = 0
            // Refund a re-dial that paid for itself. The budget exists to stop
            // pointless churn, and a replacement that is genuinely faster is
            // not churn — a long download being shaped every few minutes
            // should be allowed to keep renewing for as long as renewing
            // keeps working.
            redials = (redials - 1).coerceAtLeast(0)
            // A better connection deserves a fresh idea of what good looks
            // like; the old best belonged to one that is gone.
            bestBps = 0
        }

        if (rate > bestBps) bestBps = rate
        runCatching { onWindow(rate) }

        val starved = rate < floorBps
        val shaped = bestBps >= DECAY_MIN_BEST_BPS && rate * 100 < bestBps * decayPercent
        // What the line itself has proved it can carry, which is the only
        // evidence available when a connection has never been fast.
        val belowLine = lineBestBps >= LINE_MIN_BEST_BPS &&
            rate * 100 < lineBestBps * LINE_SHARE_PERCENT
        if (!armed || !(starved || shaped || belowLine)) {
            startConnection(nowMs)
            return false
        }

        redials++
        lastBreakBps = rate
        awaitingVerdict = true
        startConnection(nowMs)
        return true
    }

    /** The rate measured over the current window, bytes per second. */
    fun rateBps(nowMs: Long): Long =
        windowBytes * 1000L / (nowMs - windowStart).coerceAtLeast(1L)
}
