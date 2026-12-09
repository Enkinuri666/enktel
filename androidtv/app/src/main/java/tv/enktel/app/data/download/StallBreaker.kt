package tv.enktel.app.data.download

/**
 * Decides when a download connection is bad enough to hang up on.
 *
 * ### The problem this exists for
 *
 * Xtream panels load-balance across delivery nodes, and a download handed a
 * congested one stays on it for the whole file. Nothing fails, so nothing
 * retries: a 500 MB episode crawls at tens of KB/s for hours while another
 * file on the very same line runs at megabytes a second. The transfer is
 * healthy by every measure the retry logic has — bytes keep arriving, the
 * socket never drops — and that is exactly why it never recovers.
 *
 * Hanging up and dialling again usually lands on a different node. Ranges
 * make that free: the bytes already written stay written and the next request
 * resumes at the cursor.
 *
 * ### Why it gives up
 *
 * A line that is simply slow would otherwise be re-dialled forever, spending
 * its throughput on connection setup. After [MAX_REDIALS] bad nodes in a row
 * the rate on offer is the truth about the line, not about the node, so the
 * breaker disarms and the download runs at whatever it gets.
 */
class StallBreaker(
    private val remainingBytes: Long,
    private val floorBps: Long = FLOOR_BPS,
    private val graceMs: Long = GRACE_MS,
    private val sampleMs: Long = SAMPLE_MS,
    private val maxRedials: Int = MAX_REDIALS,
    private val minRemaining: Long = MIN_REMAINING_BYTES,
) {
    companion object {
        /**
         * Throughput under which a node is written off.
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

        /** The rate must stay under the floor across this window. One stalled
         *  moment is not a bad node. */
        const val SAMPLE_MS = 18_000L

        /** Bad nodes accepted before the line itself is blamed. */
        const val MAX_REDIALS = 4

        /** Below this there is nothing to save: re-dialling would cost more
         *  than the rest of the transfer is worth. */
        const val MIN_REMAINING_BYTES = 24L * 1024 * 1024
    }

    private var redials = 0
    private var windowStart = 0L
    private var windowBytes = 0L

    /** Re-dials spent so far. */
    val redialCount: Int get() = redials

    /** True while replacing the connection could still plausibly pay off. */
    val armed: Boolean
        get() = redials < maxRedials && remainingBytes >= minRemaining

    /** Called when a connection opens, and whenever its rate comes good. */
    fun startConnection(nowMs: Long) {
        windowStart = nowMs
        windowBytes = 0
    }

    /**
     * Fold in one read.
     *
     * @return true when this connection has stayed under the floor for long
     *   enough to be worth replacing. Saying true spends one re-dial.
     */
    fun sample(bytes: Int, nowMs: Long): Boolean {
        windowBytes += bytes
        val elapsed = nowMs - windowStart
        if (elapsed < graceMs + sampleMs) return false
        if (rateBps(nowMs) >= floorBps) {
            // Came good. Measure again from here rather than holding a slow
            // ramp-up against a connection that is now fine.
            startConnection(nowMs)
            return false
        }
        redials++
        return true
    }

    /** The rate measured over the current window, bytes per second. */
    fun rateBps(nowMs: Long): Long =
        windowBytes * 1000L / (nowMs - windowStart).coerceAtLeast(1L)
}
