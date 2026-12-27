package tv.enktel.app.playback

import android.os.SystemClock
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * An Xtream-shaped panel serving one live channel as raw MPEG-TS, on this
 * device, so a live loop can be reproduced without a line.
 *
 * What it copies from the real thing:
 *
 *  - `/live/…/1.ts` answers slowly with a redirect to the server that has the
 *    stream, and that server answers with an endless body.
 *  - A new viewer is handed the last few seconds in one burst ([burstSec]) and
 *    then the broadcast at the rate it happens, one second or one whole
 *    segment ([segmentSec]) at a time.
 *  - The line allows [maxConnections]. What the panel does with one more is
 *    [overLimit], and it differs from panel to panel.
 */
class FakePanel(
    private val seconds: List<ByteArray>,
    private val burstSec: Int = 6,
    private val segmentSec: Int = 1,
    private val redirectDelayMs: Long = 1_100,
    private val maxConnections: Int = Int.MAX_VALUE,
    private val overLimit: OverLimit = OverLimit.CLOSE_OLDEST,
    /** How long the panel takes to act on [overLimit]. */
    private val overLimitLagMs: Long = 0,
    /** Close every stream after this many seconds of content; 0 = never. */
    private val closeAfterSec: Int = 0,
    /** How many seconds of video the link carries per second; 0 = as fast as it goes. */
    private val linkSpeed: Double = 0.0,
    /**
     * Another device on the same line. It opens the channel this long after
     * the first viewer, and again this long after each time it is cut off.
     */
    private val otherDeviceEveryMs: Long = 0,
    /** Cut every open stream once, this long after the first one starts: a real dropout. */
    private val cutOnceAfterMs: Long = 0,
) {
    enum class OverLimit {
        /** Ends the oldest stream properly: the player sees the end of the file. */
        CLOSE_OLDEST,
        /** Drops the oldest stream's socket: the player sees a broken read. */
        RESET_OLDEST,
        /** Stops sending on the oldest stream and leaves its socket open. */
        STARVE_OLDEST,
        /** Answers the new request with 403 and leaves the old stream alone. */
        REFUSE_NEW,
        /** Answers 403 *and* ends the stream already playing. */
        REFUSE_AND_CLOSE,
    }

    /** One request for the channel's bytes, as the panel saw it. */
    class Stream(
        val id: Int,
        val atMs: Long,
        val ranged: Boolean,
        val userAgent: String,
        /** Opened by the panel's own second viewer, not by the app. */
        val otherDevice: Boolean = false,
    ) {
        @Volatile var firstSecond = -1
        @Volatile var sentSeconds = 0
        @Volatile var endedAtMs = -1L
        @Volatile var why = ""
        @Volatile internal var kill: OverLimit? = null
        override fun toString() =
            "#$id at=${atMs}ms ${if (otherDevice) "OTHER DEVICE" else "ranged=$ranged"} first=${firstSecond}s sent=${sentSeconds}s " +
                "ended=${if (endedAtMs < 0) "open" else "${endedAtMs}ms"} $why"
    }

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"
    val streams: MutableList<Stream> = Collections.synchronizedList(mutableListOf())
    private val ids = AtomicInteger()
    private val epoch = SystemClock.elapsedRealtime()
    @Volatile private var closed = false

    fun nowMs() = SystemClock.elapsedRealtime() - epoch

    /** The newest whole second the broadcast has reached. */
    private fun edge(): Int = LEAD_IN_SEC + (nowMs() / 1000).toInt()

    init {
        thread(isDaemon = true, name = "panel") {
            while (!closed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true, name = "panel-conn") { runCatching { s.use { serve(it) } } }
            }
        }
    }

    /** Take the line the way another phone would: same rules, no reading. */
    private fun otherDevice() {
        val st = Stream(ids.incrementAndGet(), nowMs(), ranged = false, userAgent = "other", otherDevice = true)
        val refused = admit(st)
        if (refused) { st.endedAtMs = nowMs(); st.why = "refused 403"; return }
        while (!closed && st.kill == null) Thread.sleep(50)
        st.why = "cut off by the panel"
        st.endedAtMs = nowMs()
    }

    init {
        if (otherDeviceEveryMs > 0) {
            thread(isDaemon = true, name = "other-device") {
                while (!closed && streams.isEmpty()) Thread.sleep(50)
                while (!closed) {
                    Thread.sleep(otherDeviceEveryMs)
                    if (!closed) otherDevice()
                }
            }
        }
    }

    init {
        if (cutOnceAfterMs > 0) {
            thread(isDaemon = true, name = "dropout") {
                while (!closed && streams.isEmpty()) Thread.sleep(50)
                Thread.sleep(cutOnceAfterMs)
                streams.toList().filter { it.endedAtMs < 0 }.forEach { it.kill = OverLimit.RESET_OLDEST }
            }
        }
    }

    fun close() {
        closed = true
        runCatching { server.close() }
    }

    private fun serve(socket: Socket) {
        socket.tcpNoDelay = true
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val out = socket.getOutputStream()
        while (true) {
            val line = input.readLine() ?: return
            if (line.isBlank()) continue
            val headers = HashMap<String, String>()
            while (true) {
                val h = input.readLine() ?: return
                if (h.isEmpty()) break
                headers[h.substringBefore(':').lowercase()] = h.substringAfter(':').trim()
            }
            val path = line.split(' ')[1]
            when {
                path.startsWith("/live/") && path.endsWith(".ts") -> {
                    Thread.sleep(redirectDelayMs)
                    out.write(
                        ("HTTP/1.1 302 Found\r\nLocation: $base/edge/1?token=${ids.get()}\r\n" +
                            "Content-Length: 0\r\nConnection: keep-alive\r\n\r\n").toByteArray(),
                    )
                    out.flush()
                }
                path.startsWith("/edge/") -> {
                    if (!stream(socket, out, headers)) return
                }
                else -> {
                    out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: keep-alive\r\n\r\n".toByteArray())
                    out.flush()
                }
            }
        }
    }

    /**
     * Count [st] against the line and apply [overLimit].
     *
     * @return true when [st] itself is refused.
     */
    private fun admit(st: Stream): Boolean {
        var refuse = false
        synchronized(streams) {
            val open = streams.filter { it.endedAtMs < 0 && it.kill == null }
            if (open.size >= maxConnections) {
                refuse = overLimit == OverLimit.REFUSE_NEW || overLimit == OverLimit.REFUSE_AND_CLOSE
                if (overLimit != OverLimit.REFUSE_NEW) {
                    open.take(open.size - maxConnections + 1).forEach { old ->
                        thread(isDaemon = true) {
                            Thread.sleep(overLimitLagMs)
                            old.kill = overLimit
                        }
                    }
                }
            }
            streams += st
        }
        return refuse
    }

    /** @return true when the connection can carry another request. */
    private fun stream(socket: Socket, out: OutputStream, headers: Map<String, String>): Boolean {
        val st = Stream(ids.incrementAndGet(), nowMs(), "range" in headers, headers["user-agent"].orEmpty())
        val refuse = admit(st)
        if (refuse) {
            st.endedAtMs = nowMs(); st.why = "refused 403"
            out.write("HTTP/1.1 403 Forbidden\r\nContent-Length: 0\r\nConnection: keep-alive\r\n\r\n".toByteArray())
            out.flush()
            return true
        }
        try {
            out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nTransfer-Encoding: chunked\r\n" +
                    "Connection: keep-alive\r\n\r\n").toByteArray(),
            )
            var next = ((edge() - burstSec) / segmentSec) * segmentSec
            st.firstSecond = next
            while (!closed) {
                when (st.kill) {
                    OverLimit.CLOSE_OLDEST, OverLimit.REFUSE_AND_CLOSE -> {
                        out.write("0\r\n\r\n".toByteArray()); out.flush()
                        st.why = "ended by the panel"
                        return true
                    }
                    OverLimit.RESET_OLDEST -> {
                        st.why = "dropped by the panel"
                        socket.setSoLinger(true, 0)
                        socket.close()
                        return false
                    }
                    OverLimit.STARVE_OLDEST -> {
                        st.why = "starved by the panel"
                        Thread.sleep(100)
                        // Notice the client hanging up.
                        if (socket.getInputStream().available() < 0) return false
                        socket.soTimeout = 1
                        val r = runCatching { socket.getInputStream().read() }.getOrDefault(0)
                        if (r == -1) return false
                        continue
                    }
                    else -> Unit
                }
                if (closeAfterSec > 0 && st.sentSeconds >= closeAfterSec) {
                    out.write("0\r\n\r\n".toByteArray()); out.flush()
                    st.why = "server closed"
                    return true
                }
                val ready = (edge() / segmentSec) * segmentSec
                if (next < ready) {
                    val b = seconds[next % seconds.size]
                    out.write("${Integer.toHexString(b.size)}\r\n".toByteArray())
                    out.write(b)
                    out.write("\r\n".toByteArray())
                    out.flush()
                    next++
                    st.sentSeconds++
                    if (linkSpeed > 0) Thread.sleep((1000 / linkSpeed).toLong())
                } else {
                    Thread.sleep(40)
                }
            }
            return false
        } catch (e: java.io.IOException) {
            if (st.why.isEmpty()) st.why = "client hung up"
            return false
        } finally {
            st.endedAtMs = nowMs()
        }
    }

    companion object {
        /** Broadcast that already happened when the panel starts, so a burst has something to send. */
        const val LEAD_IN_SEC = 40
    }
}
