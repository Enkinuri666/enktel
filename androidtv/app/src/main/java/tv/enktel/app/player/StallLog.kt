package tv.enktel.app.player

/**
 * Every wait on the current stream, counted, timed and split by cause.
 *
 * "It keeps buffering" covers three different things, and each has a different
 * answer. A slow start is the panel taking its time to answer the first
 * request. A wait after a seek is the cost of jumping into a file, and some
 * wait is normal there. A stall in the middle of steady playback is the one
 * that matters: the buffer ran dry because the network, or the panel, could
 * not keep up. The stats overlay shows the three apart so a tester can say
 * which one they are seeing, and how often.
 *
 * Fed from the player's own listener and read on the same looper, so it holds
 * plain fields. Pure, so it is tested with a scripted clock (StallLogTest).
 */
class StallLog(
    /** A wait that begins this soon after a seek is the seek's wait. */
    private val seekGraceMs: Long = SEEK_GRACE_MS,
    /** How far back [Snapshot.recentRebuffers] looks. */
    private val recentWindowMs: Long = RECENT_WINDOW_MS,
) {
    enum class Cause { STARTUP, SEEK, REBUFFER }

    data class Snapshot(
        /** From asking for the stream to its first ready frame; -1 until then. */
        val startupMs: Long = -1,
        /** Stalls during steady playback: the buffer ran out. */
        val rebuffers: Int = 0,
        val rebufferTotalMs: Long = 0,
        val longestRebufferMs: Long = 0,
        /** How long the last finished stall lasted; 0 when there was none. */
        val lastRebufferMs: Long = 0,
        /** Stalls that began within [recentWindowMs] of now. */
        val recentRebuffers: Int = 0,
        /** Waits that followed a seek. */
        val seekWaits: Int = 0,
        val seekWaitTotalMs: Long = 0,
        /** What the player is waiting on right now, or null while it plays. */
        val waiting: Cause? = null,
        /** How long the current wait has gone on, 0 when there is none. */
        val waitingForMs: Long = 0,
    )

    private var startMs = 0L
    private var startupMs = -1L
    private var readyOnce = false
    private var lastSeekMs = Long.MIN_VALUE

    private var waitCause: Cause? = null
    private var waitStartMs = 0L

    private var rebuffers = 0
    private var rebufferTotalMs = 0L
    private var longestRebufferMs = 0L
    private var lastRebufferMs = 0L
    private val rebufferStarts = ArrayDeque<Long>()
    private var seekWaits = 0
    private var seekWaitTotalMs = 0L

    /** A new stream was asked for. Not called for a recovery of the same one. */
    fun beginStream(nowMs: Long) {
        startMs = nowMs
        startupMs = -1L
        readyOnce = false
        lastSeekMs = Long.MIN_VALUE
        rebuffers = 0
        rebufferTotalMs = 0L
        longestRebufferMs = 0L
        lastRebufferMs = 0L
        rebufferStarts.clear()
        seekWaits = 0
        seekWaitTotalMs = 0L
        waitCause = Cause.STARTUP
        waitStartMs = nowMs
    }

    /**
     * The viewer, or the app, moved the position.
     *
     * A seek made while the player is already waiting does not change its
     * state, so no buffering callback follows it. The wait so far is closed
     * under its own cause, and what is left of it belongs to the seek.
     */
    fun onSeek(nowMs: Long) {
        lastSeekMs = nowMs
        val cause = waitCause ?: return
        if (cause == Cause.STARTUP) return
        close(nowMs)
        open(Cause.SEEK, nowMs)
    }

    fun onBuffering(nowMs: Long) {
        if (waitCause != null) return
        val cause = when {
            !readyOnce -> Cause.STARTUP
            lastSeekMs != Long.MIN_VALUE && nowMs - lastSeekMs <= seekGraceMs -> Cause.SEEK
            else -> Cause.REBUFFER
        }
        open(cause, nowMs)
    }

    fun onReady(nowMs: Long) {
        if (!readyOnce) {
            readyOnce = true
            startupMs = (nowMs - startMs).coerceAtLeast(0)
            waitCause = null
            return
        }
        close(nowMs)
    }

    /** Stopped, ended or failed: whatever was being waited on is over. */
    fun onStopped(nowMs: Long) {
        if (waitCause == Cause.STARTUP) {
            waitCause = null
            return
        }
        close(nowMs)
    }

    fun snapshot(nowMs: Long): Snapshot {
        while (rebufferStarts.isNotEmpty() && nowMs - rebufferStarts.first() > recentWindowMs) {
            rebufferStarts.removeFirst()
        }
        val cause = waitCause
        val waitingFor = if (cause != null) (nowMs - waitStartMs).coerceAtLeast(0) else 0L
        // A stall still going on counts, and counts at its length so far, so
        // the overlay does not wait for it to end before admitting to it.
        val ongoingStall = if (cause == Cause.REBUFFER) waitingFor else 0L
        return Snapshot(
            startupMs = startupMs,
            rebuffers = rebuffers,
            rebufferTotalMs = rebufferTotalMs + ongoingStall,
            longestRebufferMs = maxOf(longestRebufferMs, ongoingStall),
            lastRebufferMs = lastRebufferMs,
            recentRebuffers = rebufferStarts.size,
            seekWaits = seekWaits,
            seekWaitTotalMs = seekWaitTotalMs + if (cause == Cause.SEEK) waitingFor else 0L,
            waiting = cause,
            waitingForMs = waitingFor,
        )
    }

    private fun open(cause: Cause, nowMs: Long) {
        waitCause = cause
        waitStartMs = nowMs
        when (cause) {
            Cause.REBUFFER -> {
                rebuffers++
                rebufferStarts.addLast(nowMs)
                while (rebufferStarts.size > MAX_RECENT) rebufferStarts.removeFirst()
            }
            Cause.SEEK -> seekWaits++
            Cause.STARTUP -> Unit
        }
    }

    private fun close(nowMs: Long) {
        val cause = waitCause ?: return
        val took = (nowMs - waitStartMs).coerceAtLeast(0)
        when (cause) {
            Cause.REBUFFER -> {
                rebufferTotalMs += took
                longestRebufferMs = maxOf(longestRebufferMs, took)
                lastRebufferMs = took
            }
            Cause.SEEK -> seekWaitTotalMs += took
            Cause.STARTUP -> Unit
        }
        waitCause = null
    }

    companion object {
        const val SEEK_GRACE_MS = 2_000L
        const val RECENT_WINDOW_MS = 5 * 60_000L
        private const val MAX_RECENT = 256
    }
}
