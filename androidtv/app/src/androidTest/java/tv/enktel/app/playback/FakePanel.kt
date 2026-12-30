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
 * An Xtream-shaped panel serving one live channel on this device, so what
 * happens to a channel over an evening can be reproduced without a line.
 *
 * What it copies from the real thing:
 *
 *  - `/live/…/1.ts` answers slowly with a redirect to the server that has the
 *    stream, and that server answers with an endless body. A new viewer is
 *    handed the last few seconds in one burst ([Rules.burstSec]) and then the
 *    broadcast at the rate it happens, one second or one whole segment
 *    ([Rules.segmentSec]) at a time.
 *  - `/live/…/1.m3u8` redirects to a playlist with a token in its address, and
 *    the token stops working after a while ([Rules.tokenLifeMs]).
 *  - The line allows [Rules.maxConnections]. What the panel does with one more
 *    is [Rules.overLimit], and it differs from panel to panel. It can take a
 *    while to notice that a viewer has gone ([Rules.releaseLagMs]).
 *
 * @param qualities the channel, one broadcast for each quality, lowest first.
 *   Raw streams get the first.
 */
class FakePanel(private val qualities: List<TestBroadcast>, private val rules: Rules = Rules()) {

    data class Rules(
        val burstSec: Int = 6,
        val segmentSec: Int = 1,
        val redirectDelayMs: Long = 1_100,
        val maxConnections: Int = Int.MAX_VALUE,
        val overLimit: OverLimit = OverLimit.CLOSE_OLDEST,
        /** How long the panel takes to act on [overLimit]. */
        val overLimitLagMs: Long = 0,
        /** What it answers when it refuses. Xtream also uses 458. */
        val refuseCode: Int = 403,
        /** A viewer who has gone still counts against the line for this long. */
        val releaseLagMs: Long = 0,
        /** End every stream this long after it began, the way [endBy] says; 0 = never. */
        val endEveryMs: Long = 0,
        val endBy: OverLimit = OverLimit.CLOSE_OLDEST,
        /** Cut every open stream once, this long after the first one starts: a real dropout. */
        val cutOnceAfterMs: Long = 0,
        /** Refuse every request during this stretch of the panel's clock: it is down. */
        val downFromMs: Long = -1,
        val downToMs: Long = -1,
        /**
         * Another device on the same line. It opens the channel this long
         * after the first viewer, and again this long after each time it is
         * cut off.
         */
        val otherDeviceEveryMs: Long = 0,
        /** Added to the time stamps of each second of the broadcast. See [TestBroadcast.second]. */
        val clockShift: (Int) -> Long = { 0 },
        val hlsSegmentSec: Int = 10,
        val hlsSegments: Int = 6,
        /** Whether the playlist says what time of day each segment is from. */
        val hlsDates: Boolean = false,
        /** How long a playlist address works after it was handed out; 0 = for ever. */
        val tokenLifeMs: Long = 0,
        /** Bits a second the link carries at this point of the panel's clock; 0 = all it can. */
        val linkBps: (Long) -> Long = { 0 },
    )

    enum class OverLimit {
        /** Ends the oldest stream properly: the player sees the end of the file. */
        CLOSE_OLDEST,
        /** Drops the oldest stream's socket: the player sees a broken read. */
        RESET_OLDEST,
        /** Stops sending on the oldest stream and leaves its socket open. */
        STARVE_OLDEST,
        /** Refuses the new request and leaves the old stream alone. */
        REFUSE_NEW,
        /** Refuses the new request *and* ends the stream already playing. */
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
        @Volatile var refused = false
        @Volatile var why = ""
        @Volatile internal var kill: OverLimit? = null

        /** Ended by the panel to let a newer viewer in, so it does not count any more. */
        @Volatile internal var madeRoom = false
        override fun toString() =
            "#$id at=${atMs}ms ${if (otherDevice) "OTHER DEVICE " else ""}${if (ranged) "ranged " else ""}" +
                "first=${firstSecond}s sent=${sentSeconds}s ended=${if (endedAtMs < 0) "open" else "${endedAtMs}ms"} $why"
    }

    /** One HLS segment asked for. */
    data class Segment(val atMs: Long, val quality: Int, val number: Int)

    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:${server.localPort}"
    val streams: MutableList<Stream> = Collections.synchronizedList(mutableListOf())
    val segments: MutableList<Segment> = Collections.synchronizedList(mutableListOf())
    /** Requests answered with a refusal. */
    val refusals = AtomicInteger()
    private val ids = AtomicInteger()
    private val epoch = SystemClock.elapsedRealtime()
    private val dayStart = System.currentTimeMillis()
    @Volatile private var closed = false

    fun nowMs() = SystemClock.elapsedRealtime() - epoch

    /** The newest whole second the broadcast has reached. */
    fun edge(): Int = LEAD_IN_SEC + (nowMs() / 1000).toInt()

    /** Which second of the broadcast a picture reading [seconds] into the recording is from. */
    fun broadcastSecond(seconds: Double): Double {
        val loop = qualities[0].seconds
        val rounds = Math.floor((edge() + 1 - seconds) / loop)
        return seconds + rounds * loop
    }

    init {
        thread(isDaemon = true, name = "panel") {
            while (!closed) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true, name = "panel-conn") { runCatching { s.use { serve(it) } } }
            }
        }
        if (rules.otherDeviceEveryMs > 0) {
            thread(isDaemon = true, name = "other-device") {
                while (!closed && streams.isEmpty()) Thread.sleep(50)
                while (!closed) {
                    Thread.sleep(rules.otherDeviceEveryMs)
                    if (!closed) otherDevice()
                }
            }
        }
        if (rules.cutOnceAfterMs > 0) {
            thread(isDaemon = true, name = "dropout") {
                while (!closed && streams.isEmpty()) Thread.sleep(50)
                Thread.sleep(rules.cutOnceAfterMs)
                streams.toList().filter { it.endedAtMs < 0 }.forEach { it.kill = OverLimit.RESET_OLDEST }
            }
        }
    }

    /** Take the line the way another phone would: same rules, no reading. */
    private fun otherDevice() {
        val st = Stream(ids.incrementAndGet(), nowMs(), ranged = false, userAgent = "other", otherDevice = true)
        if (admit(st)) { st.endedAtMs = nowMs(); st.why = "refused"; return }
        while (!closed && st.kill == null) Thread.sleep(50)
        st.why = "cut off by the panel"
        st.endedAtMs = nowMs()
    }

    fun close() {
        closed = true
        runCatching { server.close() }
    }

    private fun isDown() = rules.downFromMs in 0..nowMs() && nowMs() < rules.downToMs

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
            if (isDown()) {
                refusals.incrementAndGet()
                socket.setSoLinger(true, 0)
                return
            }
            val target = line.split(' ')[1]
            val path = target.substringBefore('?')
            val given = target.substringAfter("given=", "").substringBefore('&').toLongOrNull() ?: 0
            // The segments of a playlist outlast its own address by a little,
            // or the last one read would name segments nobody could fetch.
            val life = rules.tokenLifeMs + if (path.endsWith(".ts")) SEGMENT_GRACE_MS else 0
            val stale = rules.tokenLifeMs > 0 && nowMs() - given > life
            when {
                path.startsWith("/live/") -> {
                    Thread.sleep(rules.redirectDelayMs)
                    val to = if (path.endsWith(".m3u8")) "/hls/index.m3u8" else "/edge/1"
                    answer(out, 302, "", "Location: $base$to?given=${nowMs()}\r\n")
                }
                path.startsWith("/edge/") -> if (!stream(socket, out, headers)) return
                path.startsWith("/hls/") && stale -> refuse(out)
                path == "/hls/index.m3u8" -> answer(
                    out, 200, if (qualities.size == 1) playlist(0, given) else menu(given), HLS_TYPE,
                )
                path.startsWith("/hls/q") && path.endsWith(".m3u8") ->
                    answer(out, 200, playlist(path[6].digitToInt(), given), HLS_TYPE)
                path.startsWith("/hls/q") -> segment(out, path)
                else -> answer(out, 404, "")
            }
        }
    }

    private fun refuse(out: OutputStream) {
        refusals.incrementAndGet()
        answer(out, rules.refuseCode, "")
    }

    private fun answer(out: OutputStream, code: Int, body: String, headers: String = "") {
        out.write(
            ("HTTP/1.1 $code X\r\n${headers}Content-Length: ${body.toByteArray().size}\r\n" +
                "Connection: keep-alive\r\n\r\n$body").toByteArray(),
        )
        out.flush()
    }

    // ---- HLS ---------------------------------------------------------------

    private fun menu(given: Long) = buildString {
        append("#EXTM3U\n#EXT-X-VERSION:3\n")
        for (q in qualities.indices) {
            val (w, h, bps) = QUALITIES[q]
            append("#EXT-X-STREAM-INF:BANDWIDTH=$bps,RESOLUTION=${w}x$h,FRAME-RATE=25.000,CODECS=\"avc1.4d401e,mp4a.40.2\"\n")
            append("q$q.m3u8?given=$given\n")
        }
    }

    private fun playlist(quality: Int, given: Long) = buildString {
        val len = rules.hlsSegmentSec
        val end = edge() / len
        val first = (end - rules.hlsSegments).coerceAtLeast(0)
        append("#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:$len\n#EXT-X-MEDIA-SEQUENCE:$first\n")
        for (n in first until end) {
            if (rules.hlsDates) {
                val at = java.util.Date(dayStart + (n * len - LEAD_IN_SEC) * 1000L)
                val iso = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", java.util.Locale.US)
                    .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                append("#EXT-X-PROGRAM-DATE-TIME:${iso.format(at)}\n")
            }
            append("#EXTINF:$len.0,\nq${quality}_$n.ts?given=$given\n")
        }
    }

    private fun segment(out: OutputStream, path: String) {
        val quality = path[6].digitToInt()
        val n = path.substringAfter('_').substringBefore('.').toInt()
        segments += Segment(nowMs(), quality, n)
        val body = java.io.ByteArrayOutputStream()
        for (s in n * rules.hlsSegmentSec until (n + 1) * rules.hlsSegmentSec) {
            body.write(qualities[quality].second(s, rules.clockShift(s)))
        }
        out.write(
            "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nContent-Length: ${body.size()}\r\nConnection: keep-alive\r\n\r\n"
                .toByteArray(),
        )
        paced(out, body.toByteArray())
        out.flush()
    }

    /** Write [b] no faster than the link carries it. */
    private fun paced(out: OutputStream, b: ByteArray) {
        var at = 0
        while (at < b.size) {
            val bps = rules.linkBps(nowMs())
            if (bps <= 0) { out.write(b, at, b.size - at); return }
            val n = minOf((bps / 8 / 20).toInt().coerceAtLeast(1), b.size - at) // a twentieth of a second's worth
            out.write(b, at, n)
            out.flush()
            at += n
            Thread.sleep(50)
        }
    }

    // ---- the raw stream ------------------------------------------------------

    /**
     * Count [st] against the line and apply the rules.
     *
     * @return true when [st] itself is refused.
     */
    private fun admit(st: Stream): Boolean {
        var refuse = false
        synchronized(streams) {
            val now = nowMs()
            val open = streams.filter {
                !it.refused && !it.madeRoom && (it.endedAtMs < 0 || now - it.endedAtMs < rules.releaseLagMs)
            }
            if (open.size >= rules.maxConnections) {
                refuse = rules.overLimit == OverLimit.REFUSE_NEW || rules.overLimit == OverLimit.REFUSE_AND_CLOSE
                if (rules.overLimit != OverLimit.REFUSE_NEW) {
                    open.take(open.size - rules.maxConnections + 1).forEach { old ->
                        old.madeRoom = true
                        thread(isDaemon = true) {
                            Thread.sleep(rules.overLimitLagMs)
                            old.kill = rules.overLimit
                        }
                    }
                }
            }
            st.refused = refuse
            streams += st
        }
        return refuse
    }

    /** @return true when the connection can carry another request. */
    private fun stream(socket: Socket, out: OutputStream, headers: Map<String, String>): Boolean {
        val st = Stream(ids.incrementAndGet(), nowMs(), "range" in headers, headers["user-agent"].orEmpty())
        if (admit(st)) {
            st.endedAtMs = nowMs(); st.why = "refused ${rules.refuseCode}"
            refuse(out)
            return true
        }
        try {
            out.write(
                ("HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nTransfer-Encoding: chunked\r\n" +
                    "Connection: keep-alive\r\n\r\n").toByteArray(),
            )
            var next = ((edge() - rules.burstSec) / rules.segmentSec) * rules.segmentSec
            st.firstSecond = next
            while (!closed) {
                if (rules.endEveryMs > 0 && nowMs() - st.atMs > rules.endEveryMs && st.kill == null) st.kill = rules.endBy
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
                        // Notice the client hanging up.
                        socket.soTimeout = 100
                        if (runCatching { socket.getInputStream().read() }.getOrDefault(0) == -1) return false
                        continue
                    }
                    else -> Unit
                }
                if (next < (edge() / rules.segmentSec) * rules.segmentSec) {
                    val b = qualities[0].second(next, rules.clockShift(next))
                    out.write("${Integer.toHexString(b.size)}\r\n".toByteArray())
                    paced(out, b)
                    out.write("\r\n".toByteArray())
                    out.flush()
                    next++
                    st.sentSeconds++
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
        /** Broadcast that already happened when the panel starts, so a burst or a playlist has something to hold. */
        const val LEAD_IN_SEC = 80

        private const val SEGMENT_GRACE_MS = 30_000L

        /** Width, height and advertised bits a second of each quality make-test-channel.sh draws. */
        val QUALITIES = listOf(Triple(352, 240, 520_000), Triple(528, 360, 960_000), Triple(704, 480, 1_800_000))
        private const val HLS_TYPE = "Content-Type: application/vnd.apple.mpegurl\r\n"
    }
}
