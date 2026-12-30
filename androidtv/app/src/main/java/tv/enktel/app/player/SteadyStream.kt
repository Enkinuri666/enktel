package tv.enktel.app.player

import java.io.IOException
import java.io.InterruptedIOException
import java.net.SocketTimeoutException

/**
 * One raw live channel, for as long as it is watched, over as many
 * connections as that takes.
 *
 * ### The bug this exists to fix
 *
 * A raw channel is a single HTTP response that lasts the whole evening, and no
 * panel keeps one open that long. When it broke, the player found out, played
 * what it held, and opened the channel again from nothing. That is a second or
 * more of spinner at best. The new connection begins with the last seconds the
 * panel holds, so the viewer also saw those again. Each break counted against
 * a budget of eight, and a channel that lost its connection now and then
 * stopped for good after a few hours.
 *
 * Here a break is dealt with underneath the player. The next connection is
 * opened while the player still has seconds in hand, [TsSplice] finds the
 * packet the last one had got to, and [read] goes on from there. The player
 * sees one stream that never ended.
 *
 * ### How hard it tries
 *
 * The first attempt after a good stretch goes out at once, then one a second
 * for a little while, then further and further apart. That holds for a refusal
 * as well: a panel that allows one connection often still counts the one it
 * has just dropped, and says no for a few seconds. When nothing new has come
 * for [GIVE_UP_MS] it throws [GaveUp], and [LivePatience] takes it from there.
 *
 * A line that is cut again and again within seconds of being opened is usually
 * being used by a second device, each knocking the other off. Joining in would
 * go on all evening, so after [MAX_BRIEF] of those it gives up for good.
 *
 * Plain logic with the network, the clock and the waiting passed in, so an
 * evening of it can be tested in a second. See SteadyStreamTest, and
 * [SteadyLiveSource] for the part that talks to Media3.
 */
class SteadyStream(
    /** Opens the channel from its own address, or throws. */
    private val connect: () -> Connection,
    private val now: () -> Long,
    /** Waits. Throws [InterruptedIOException] when the wait is called off. */
    private val sleep: (Long) -> Unit,
    /** True once nobody wants this channel any more. */
    private val cancelled: () -> Boolean = { false },
    private val events: Events = object : Events {},
) {
    interface Connection {
        /** @return bytes read, or -1 when the other end has finished */
        fun read(into: ByteArray, offset: Int, length: Int): Int
        fun close()
    }

    interface Events {
        /** A connection ended. [cause] is null when the panel closed it properly. */
        fun onLost(cause: IOException?) {}

        /** An attempt to open the next one failed. */
        fun onRefused(cause: IOException) {}

        /** The channel goes on. */
        fun onJoined(how: TsSplice.Join) {}
    }

    enum class Why {
        /** Nothing new for [GIVE_UP_MS]. */
        NOTHING_NEW,

        /** The panel answers, but only with seconds it has sent before. */
        ONLY_REPEATS,

        /** Cut within seconds, over and over. */
        CUT_SHORT,

        /** The channel is back in a shape the player has to be started again for. */
        REARRANGED,
    }

    class GaveUp(val why: Why, cause: IOException?) : IOException("The channel's connection could not be kept: $why", cause)

    private val splice = TsSplice()
    private val chunk = ByteArray(CHUNK)
    private var connection: Connection? = null
    private var openedAtMs = 0L

    /** What finished a stream that cannot be joined: null for a proper end. */
    private var over = false
    private var overBecause: IOException? = null

    private var lastCause: IOException? = null

    /** When the channel was lost, 0 while it is not. */
    private var lostAtMs = 0L

    /** Connections tried since something new last came. */
    private var tries = 0

    /** Connections in a row that brought something new and were cut within [BRIEF_MS]. */
    private var brief = 0
    private var sawNews = false
    private var sawOld = false
    private var joining = false

    /** True while there is no connection that brings anything new. */
    @Volatile
    var isReconnecting = false
        private set

    /** The first connection. What goes wrong here is the caller's to deal with. */
    fun open() {
        connection = connect()
        openedAtMs = now()
        sawNews = false
    }

    /** @return bytes read, or -1 at the end of something that is not a channel */
    fun read(into: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        while (true) {
            if (splice.available > 0) return splice.take(into, offset, length)
            if (over) overBecause?.let { throw it } ?: return -1
            val c = connection ?: reconnect()
            val n = try {
                c.read(chunk, 0, chunk.size)
            } catch (e: IOException) {
                if (calledOff(e)) throw e
                lost(e)
                continue
            }
            if (n < 0) {
                lost(null)
                continue
            }
            splice.feed(chunk, 0, n, now())
            when {
                splice.available > 0 -> news()
                splice.strange -> lost(IOException("The panel sent something that is not the channel"))
                splice.isLooking -> sawOld = true
            }
            if (splice.rearranged) throw GaveUp(Why.REARRANGED, null)
        }
    }

    fun close() {
        val c = connection
        connection = null
        isReconnecting = false
        c?.close()
    }

    private fun news() {
        if (joining) {
            joining = false
            isReconnecting = false
            events.onJoined(splice.lastJoin)
        }
        sawNews = true
        tries = 0
        lostAtMs = 0L
        sawOld = false
        if (brief > 0 && now() - openedAtMs >= STEADY_MS) brief = 0
    }

    private fun lost(cause: IOException?) {
        val at = now()
        val c = connection
        connection = null
        splice.endOfConnection(at)
        if (splice.available > 0 && !sawNews) news()
        try { c?.close() } catch (_: IOException) { }
        lastCause = cause
        if (!splice.joinable) {
            over = true
            overBecause = cause
            return
        }
        events.onLost(cause)
        if (sawNews) brief = if (at - openedAtMs < BRIEF_MS) brief + 1 else 0
        if (lostAtMs == 0L) lostAtMs = at
        isReconnecting = true
    }

    private fun reconnect(): Connection {
        while (true) {
            if (cancelled()) throw InterruptedIOException("Nobody is watching this channel any more")
            if (brief >= MAX_BRIEF) throw GaveUp(Why.CUT_SHORT, lastCause)
            val wait = maxOf(waitMs(tries), briefWaitMs(brief))
            if (now() + wait - lostAtMs > GIVE_UP_MS) {
                throw GaveUp(if (sawOld) Why.ONLY_REPEATS else Why.NOTHING_NEW, lastCause)
            }
            if (wait > 0) sleep(wait)
            if (cancelled()) throw InterruptedIOException("Nobody is watching this channel any more")
            tries++
            val c = try {
                connect()
            } catch (e: IOException) {
                if (calledOff(e)) throw e
                lastCause = e
                events.onRefused(e)
                continue
            }
            connection = c
            openedAtMs = now()
            sawNews = false
            joining = true
            splice.resume(openedAtMs)
            return c
        }
    }

    /** Whether [e] means the player hung up, rather than the panel. A read that timed out is "interrupted" too. */
    private fun calledOff(e: IOException): Boolean {
        if (cancelled() || Thread.currentThread().isInterrupted) return true
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth < 8) {
            if (t is InterruptedIOException && t !is SocketTimeoutException && t.message != "timeout") return true
            t = t.cause
            depth++
        }
        return false
    }

    companion object {
        private const val CHUNK = 32 * 1024

        /** How long to go on with nothing new to show. Longer than any buffer lasts. */
        const val GIVE_UP_MS = 45_000L

        /** A connection cut sooner than this was cut short. */
        const val BRIEF_MS = 5_000L

        /** One that has carried the channel this long clears the count. */
        const val STEADY_MS = 15_000L

        const val MAX_BRIEF = 10

        private val WAITS_S = intArrayOf(0, 1, 1, 1, 2, 3, 3, 4, 4, 5)

        /**
         * The wait before attempt [n], counted from nought. Close together at
         * first, because the player is living off its buffer, then further apart.
         */
        fun waitMs(n: Int): Long = WAITS_S[n.coerceIn(0, WAITS_S.size - 1)] * 1_000L

        /** The wait after [n] connections in a row were cut short: none, 1, 2, 4, 8, 8 seconds. */
        fun briefWaitMs(n: Int): Long = if (n <= 1) 0L else (1_000L shl (n - 2).coerceAtMost(3))
    }
}
