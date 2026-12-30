package tv.enktel.app.player

import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.atomic.AtomicLong

/**
 * Every HTTP call playback makes, labelled with the stream it belongs to, so a
 * channel change can hang up on the old one before it dials the new one.
 *
 * ### The problem
 *
 * Every plan this app ships against is a one-connection Xtream line. A panel
 * counts a session by its open sockets, and it does not care that the app has
 * moved on: if the previous channel's segment request or the tail of its TS
 * response is still on the wire when the next channel's first request lands,
 * the panel sees two connections on a one-connection line. The answers to that
 * are HTTP 458, a temporary ban, or a silently throttled stream, and which one
 * a viewer gets depends on the panel.
 *
 * `player.stop()` does not close those sockets promptly. It releases the
 * media source, whose loader cancels its load on its own thread, and the
 * OkHttp call underneath is cancelled whenever that thread gets round to it —
 * usually soon, sometimes after the new channel has already connected.
 * Evicting the connection pool (which the engine already does on a
 * background release) only reaches *idle* connections; a socket in use is
 * not in the pool to evict.
 *
 * ### The fix
 *
 * This is the `Call.Factory` the data sources use. Each call it makes carries
 * a [Tag] naming the playback session it was made for. [cancel] walks the
 * client's dispatcher and cancels every running or queued call with that
 * session's tag, synchronously, on the caller's thread — so the engine can
 * call it *before* `prepare()` on the next channel and know the old sockets
 * are being torn down first. [ZapSequencer] holds that ordering.
 *
 * The tag also carries what the telemetry listener needs to attribute timings
 * to a channel and an attempt. See [PlaybackNetTelemetry].
 *
 * OkHttp's dispatcher lists synchronous calls as well as enqueued ones, and
 * Media3's `OkHttpDataSource` executes synchronously on its loader thread, so
 * nothing playback opens escapes the walk.
 */
class PlaybackCalls(private val client: OkHttpClient) : Call.Factory {

    /** Who a request is for. Attached with `Request.tag(Tag::class.java, …)`. */
    data class Tag(
        val session: Long,
        val channelId: String,
        val streamType: String,
        val attempt: Int,
        val startTimeMs: Long,
        /** Which [PlaybackCalls] made it. Multi-view runs several on one client. */
        val owner: Long = 0,
    ) {
        /** What names the channel, or null for a film. */
        val liveChannel: String? get() = channelId.takeIf { streamType == "live" }
    }

    /**
     * This instance's id. Several engines share the streaming client's
     * dispatcher — multi-view runs up to four — so [cancelAll] must only reach
     * this engine's calls, and session numbers must be unique across all of
     * them, which is why both counters are process-wide.
     */
    private val owner = owners.incrementAndGet()

    @Volatile
    var current: Tag = Tag(0, "", "", 0, 0, owner)
        private set

    /**
     * Start labelling calls for a new stream (or a new attempt at the same
     * one). Returns the tag, whose [Tag.session] is what [cancel] takes.
     */
    fun begin(channelId: String, streamType: String, attempt: Int, nowMs: Long): Tag =
        Tag(sessions.incrementAndGet(), channelId, streamType, attempt, nowMs, owner).also { current = it }

    override fun newCall(request: Request): Call {
        val tagged = if (request.tag(Tag::class.java) != null) {
            request
        } else {
            request.newBuilder().tag(Tag::class.java, current).build()
        }
        return client.newCall(tagged)
    }

    /**
     * Cancel every call made for [session], running or queued.
     *
     * @return how many were cancelled, for the diagnostics overlay and for the
     *   test that pins the ordering.
     */
    fun cancel(session: Long): Int {
        if (session <= 0) return 0
        cancelledUpTo = maxOf(cancelledUpTo, session)
        val d = client.dispatcher
        var n = 0
        for (call in d.runningCalls() + d.queuedCalls()) {
            if (call.request().tag(Tag::class.java)?.session == session) {
                call.cancel()
                n++
            }
        }
        return n
    }

    /**
     * Drop [session]'s connections without ending the session. The stream
     * opens the next one itself. For a connection that is open and dead.
     */
    fun hangUp(session: Long) {
        val d = client.dispatcher
        for (call in d.runningCalls()) {
            if (call.request().tag(Tag::class.java)?.session == session) call.cancel()
        }
    }

    /**
     * Whether [session] is over. A channel that opens its next connection by
     * itself asks first; see SteadyLiveSource. Sessions are numbered upwards,
     * so everything before one that was cancelled is over as well.
     */
    fun isCancelled(session: Long): Boolean = session <= cancelledUpTo

    @Volatile
    private var cancelledUpTo = 0L

    /** Cancel everything this instance has open, whichever session made it. */
    fun cancelAll(): Int {
        cancelledUpTo = maxOf(cancelledUpTo, current.session)
        val d = client.dispatcher
        var n = 0
        for (call in d.runningCalls() + d.queuedCalls()) {
            if (call.request().tag(Tag::class.java)?.owner == owner) {
                call.cancel()
                n++
            }
        }
        return n
    }

    private companion object {
        val sessions = AtomicLong(0)
        val owners = AtomicLong(0)
    }
}

/**
 * The order a channel change has to happen in, written down once.
 *
 * Cancel the old stream's calls, then stop and clear the player, then point it
 * at the new source, then prepare. Getting the first two the wrong way round
 * is harmless; getting cancel after prepare is the bug — two sockets on a
 * one-connection line — so the sequence lives here, behind interfaces, where
 * [ZapSequencerTest] can assert it without a player or a panel.
 */
class ZapSequencer(
    private val calls: Cancels,
    private val player: Switches,
) {
    /** The part of [PlaybackCalls] a zap needs. */
    fun interface Cancels { fun cancel(session: Long): Int }

    /** The part of the player a zap needs. */
    interface Switches {
        fun stopAndClear()
        fun load()
        fun prepare()
    }

    /**
     * Switch from [previousSession] to whatever [Switches.load] loads.
     *
     * The cancel is unconditional. A lingering TS read can outlive the
     * player's own idea of what it is loading, and cancelling a session with
     * nothing open costs one walk of a short list.
     *
     * @return calls cancelled
     */
    fun switch(previousSession: Long): Int {
        val cancelled = calls.cancel(previousSession)
        player.stopAndClear()
        player.load()
        player.prepare()
        return cancelled
    }
}
