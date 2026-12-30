package tv.enktel.app.player

/**
 * Every time a channel's connection was opened again, and why.
 *
 * A raw MPEG-TS channel is one long HTTP response. When it breaks, Media3
 * plays out what it holds and then opens the channel again from the start,
 * inside the media source: no player error, no state change this app could
 * see, and nothing on the stats overlay. A channel that did this every few
 * seconds looked, in every number the app showed, like a channel playing
 * normally.
 *
 * So the connections themselves are counted. [onOpened] is every connection
 * that starts to carry the channel; the first belongs to tuning in and each
 * one after it is a restart. [onEnded] says what finished the one before.
 *
 * Pure, with the clock passed in; see LiveRestartsTest.
 */
class LiveRestarts(
    /** How far back [Snapshot.recent] looks. */
    private val recentWindowMs: Long = RECENT_WINDOW_MS,
) {
    enum class Cause {
        /** The panel ended the stream properly. */
        PANEL_CLOSED,

        /** The connection broke, or the panel dropped it. */
        CONNECTION_LOST,

        /** Nothing arrived for so long that the app hung up. */
        WENT_QUIET,

        /** [PlaybackWatchdog] restarted it. */
        WATCHDOG,

        /** Restarted for another reason: a network change, a routine refresh. */
        REFRESH,
    }

    data class Snapshot(
        val count: Int = 0,
        /** Restarts within the last [recentWindowMs]. */
        val recent: Int = 0,
        val lastCause: Cause? = null,
        /** How long ago the last one was; -1 when there was none. */
        val lastAgoMs: Long = -1,
        /** Those the viewer saw nothing of: the picture went on while the next connection was opened. */
        val unseen: Int = 0,
    )

    private var opened = false
    private var pending: Cause? = null
    private var count = 0
    private var unseen = 0
    private var lastCause: Cause? = null
    private var lastAtMs = 0L
    private val times = ArrayDeque<Long>()

    /** A channel was asked for. Not called for a restart of the same one. */
    fun beginStream() {
        opened = false
        pending = null
        count = 0
        unseen = 0
        lastCause = null
        lastAtMs = 0L
        times.clear()
    }

    /**
     * The current connection is finished, or about to be, because of [cause].
     *
     * The first cause stands until the next connection opens: when the panel
     * drops the line and the watchdog then restarts the frozen picture, the
     * panel is what the viewer needs to hear about.
     */
    fun onEnded(cause: Cause) {
        if (opened && pending == null) pending = cause
    }

    /** A connection has started to carry the channel. */
    fun onOpened(nowMs: Long) {
        if (!opened) {
            opened = true
            pending = null
            return
        }
        count++
        lastCause = pending ?: Cause.CONNECTION_LOST
        pending = null
        lastAtMs = nowMs
        times.addLast(nowMs)
        while (times.size > MAX_KEPT) times.removeFirst()
    }

    /**
     * The channel has gone on where it stopped, before the picture ran out.
     * Called after the [onOpened] of the connection it went on with.
     */
    fun onUnseen() {
        if (unseen < count) unseen++
    }

    fun snapshot(nowMs: Long): Snapshot = Snapshot(
        count = count,
        recent = times.count { nowMs - it <= recentWindowMs },
        lastCause = lastCause,
        lastAgoMs = if (count == 0) -1 else (nowMs - lastAtMs).coerceAtLeast(0),
        unseen = unseen,
    )

    companion object {
        const val RECENT_WINDOW_MS = 5 * 60_000L
        private const val MAX_KEPT = 200

        /** Read a failed load: silence that ran into the read timeout, or a broken connection. */
        fun causeOf(e: Throwable?): Cause {
            var t = e
            var depth = 0
            while (t != null && depth < 8) {
                if (t is java.net.SocketTimeoutException) return Cause.WENT_QUIET
                t = t.cause
                depth++
            }
            return Cause.CONNECTION_LOST
        }

        /** The stats overlay's words for [cause]. */
        fun label(cause: Cause): String = when (cause) {
            Cause.PANEL_CLOSED -> "the panel ended the stream"
            Cause.CONNECTION_LOST -> "the connection was cut"
            Cause.WENT_QUIET -> "nothing arrived"
            Cause.WATCHDOG -> "the freeze watchdog"
            Cause.REFRESH -> "a refresh"
        }

        /** The stats overlay's line. */
        fun describe(s: Snapshot): String {
            if (s.count == 0) return "none"
            val cause = s.lastCause?.let { "  ·  last: ${label(it)}" }.orEmpty()
            val unseen = when (s.unseen) {
                0 -> ""
                s.count -> ", none of them seen"
                else -> ", ${s.unseen} not seen"
            }
            return "${s.count}× (${s.recent} in last 5 min)$unseen$cause, ${s.lastAgoMs / 1000}s ago"
        }
    }
}
