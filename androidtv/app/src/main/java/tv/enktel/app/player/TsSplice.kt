package tv.enktel.app.player

/**
 * Joins the pieces of a live MPEG-TS channel into one stream that never goes
 * back.
 *
 * ### Why
 *
 * A raw channel is one long HTTP response, and over an evening it breaks: the
 * panel ends the session, a load balancer moves it, the Wi-Fi blinks. The next
 * connection does not go on where the last one stopped. A panel starts every
 * viewer with the last few seconds it holds, so what arrives first has been
 * seen already. Handed straight to the player that is a channel that jumps
 * back, plays the same seconds, and on a line that breaks often never gets
 * past them.
 *
 * ### How
 *
 * [feed] takes a connection's bytes and [resume] says that a new one follows.
 * After a [resume] nothing is let through until the new bytes reach the point
 * the old ones got to:
 *
 *  1. By the packets themselves. A panel sends every viewer the same bytes, so
 *     the last few packets delivered are looked for, and the stream goes on
 *     with the very next one. The player cannot tell that anything happened.
 *  2. By the clock in the stream, when the panel makes the packets anew for
 *     each viewer. The last whole picture is sent again in full and the rest
 *     follows; each sound track joins where its own clock had got to.
 *
 * It also keeps the stream's clock running forward. When the source of a
 * channel restarts, its time stamps jump, by seconds or by hours. Media3 takes
 * the jump for hours of video already loaded and stops loading, and the
 * picture stands still. Here the stamps after a jump are moved so that they
 * follow on from the ones before it.
 *
 * Anything that is not MPEG-TS goes through untouched.
 *
 * Pure, with the clock passed in, and used by one thread at a time. See
 * TsSpliceTest and [SteadyLiveSource].
 */
class TsSplice {

    /** How the last connection was joined on. */
    enum class Join {
        /** Nothing to join: the first connection. */
        FIRST,
        /** At the very packet the last connection stopped at. */
        SAME_PACKET,
        /** At the first picture not seen yet. */
        BY_CLOCK,
        /** The new connection starts later than the old one ended, or has a clock of its own. */
        AFTER_A_GAP,
        /** The new connection was still behind after [LOOK_MS]: some seconds are shown again. */
        BEHIND,
    }

    /** @param own whether it can be trusted to keep time by itself: pictures, or MPEG sound */
    private class Track(val video: Boolean, val own: Boolean) {
        /** The last stamp seen, as the stream has it. -1 before the first. */
        var raw = -1L
        /** What is added to this track's stamps on the way out. */
        var shift = 0L
        /** The last stamp let out. */
        var out = 0L
        /** The usual distance from one stamp to the next. */
        var step = 3_600L
        /** Closed until a stamp that comes out [closedFor] later than [out]. */
        var closed = false
        var closedFor = 1L
        /** Its clock has jumped and the programme's has not yet: closed until it is back beside the leader. */
        var adrift = false
        val shut: Boolean get() = closed || adrift
    }

    private enum class Kind { UNKNOWN, TS, OTHER }

    private var kind = Kind.UNKNOWN
    private var work = ByteArray(64 * 1024)
    private var workLen = 0
    private var out = ByteArray(64 * 1024)
    private var outAt = 0
    private var outLen = 0

    // By packet id. Plain arrays: a 4K channel is some thirty thousand packets
    // a second, on a TV stick.
    private val byPid = arrayOfNulls<Track>(NULL_PID + 1)
    private val tracks = ArrayList<Track>()
    private val counters = IntArray(NULL_PID + 1) { UNKNOWN }
    private val counterShift = IntArray(NULL_PID + 1) { UNKNOWN }

    /** The track that says where the stream is: the first with pictures, or else the first of all. */
    private var leader = -1
    private val lead: Track get() = byPid[leader]!!

    /** The last packets delivered, oldest first from [tailAt]. */
    private val tail = Array(TAIL) { ByteArray(PACKET) }
    private var tailAt = 0
    private var tailCount = 0

    // While looking for the place to go on from.
    private var looking = false
    private var lookingSinceMs = 0L
    private var matched = 0
    private var held = ByteArray(64 * 1024)
    private var heldLen = 0
    private var leaderSeen = false
    private var lookedFrom = 0L
    private var gap = false
    private var gapSinceMs = 0L

    /** Bytes ready to be [take]n. */
    val available: Int get() = outLen - outAt

    /** Whether these bytes are packets this class can join. False until it is known. */
    val joinable: Boolean get() = kind == Kind.TS && leader >= 0

    /** Whether it is still looking for the place to go on from. */
    val isLooking: Boolean get() = looking

    /** The last [resume] brought something that is not the channel: a web page, a playlist. */
    var strange = false
        private set

    /** The channel has come back on other packet ids, which the player's reader does not follow. */
    var rearranged = false
        private set

    var lastJoin = Join.FIRST
        private set

    /** How many times the stream's clock has jumped and been put right. */
    var clockJumps = 0
        private set

    /** Pictures (or sounds, on a radio channel) seen on other ids since the last one on the leader's. */
    private var elsewhere = 0

    /** The next bytes come from a new connection. */
    fun resume(nowMs: Long) {
        workLen = 0
        strange = false
        elsewhere = 0
        if (!joinable) {
            kind = Kind.UNKNOWN
            return
        }
        looking = true
        lastWas = Before.NOTHING
        lookingSinceMs = nowMs
        matched = 0
        heldLen = 0
        leaderSeen = false
        gap = false
    }

    fun take(into: ByteArray, offset: Int, length: Int): Int {
        val n = minOf(length, available)
        System.arraycopy(out, outAt, into, offset, n)
        outAt += n
        if (outAt == outLen) { outAt = 0; outLen = 0 }
        return n
    }

    fun feed(b: ByteArray, offset: Int, length: Int, nowMs: Long) {
        if (kind == Kind.OTHER) {
            emit(b, offset, length)
            return
        }
        work = append(work, workLen, b, offset, length)
        workLen += length
        if (kind == Kind.UNKNOWN && !decide(atEnd = false)) return
        if (kind == Kind.OTHER) return
        packets(nowMs)
    }

    /** The connection has ended. Lets go of what was still being judged. */
    fun endOfConnection(nowMs: Long) {
        if (kind == Kind.UNKNOWN && workLen > 0) {
            decide(atEnd = true)
            if (kind == Kind.TS) packets(nowMs)
        }
        // Half a packet is no use: the next connection brings all of it.
        if (kind == Kind.TS) workLen = 0
        if (looking && gap) start(Join.AFTER_A_GAP)
    }

    private fun decide(atEnd: Boolean): Boolean {
        val enough = workLen >= PACKET * 4
        if (!enough && !atEnd) return false
        val at = (0 until minOf(PACKET, workLen)).firstOrNull { o ->
            (0..2).all { i -> (o + i * PACKET).let { it < workLen && work[it] == SYNC } }
        }
        if (at != null) {
            kind = Kind.TS
        } else {
            kind = Kind.OTHER
            emit(work, 0, workLen)
            workLen = 0
        }
        return true
    }

    private fun packets(nowMs: Long) {
        var at = 0
        var lost = 0
        while (workLen - at >= PACKET) {
            if (work[at] != SYNC || (workLen - at > PACKET && work[at + PACKET] != SYNC)) {
                at++
                lost++
                // A new connection that is not packets at all.
                if (looking && !leaderSeen && lost > MAX_LOST) { strange = true; workLen = 0; return }
                continue
            }
            if (looking) look(work, at, nowMs) else deliver(work, at)
            at += PACKET
        }
        System.arraycopy(work, at, work, 0, workLen - at)
        workLen -= at
        if (looking && !leaderSeen && lost > PACKET * 2 && at == lost) strange = true
    }

    // ---- finding the place ----------------------------------------------------

    private fun look(b: ByteArray, at: Int, nowMs: Long) {
        val pid = pid(b, at)
        if (pid == NULL_PID) return

        matched = if (same(b, at, matched)) matched + 1 else if (same(b, at, 0)) 1 else 0
        if (tailCount >= MIN_TAIL && matched == tailCount) {
            // Everything up to and including this packet has been delivered.
            looking = false
            lastJoin = Join.SAME_PACKET
            heldLen = 0
            return
        }

        val stamp = if (pid == leader) stamp(b, at) else -1L
        if (stamp >= 0) {
            if (!leaderSeen) lookedFrom = stamp
            leaderSeen = true
            val ahead = apart(stamp, lead.raw)
            when {
                // A clock of its own, or a hole between the two connections.
                gap || ahead > 0 && lastWas == Before.NOTHING || ahead < -SAME_CLOCK || ahead > SAME_CLOCK -> {
                    // The pictures here lean on ones that never arrived. Wait
                    // a moment for one that stands by itself, and take them
                    // as they are if none comes.
                    if (!gap) { gap = true; gapSinceMs = nowMs }
                    val whole = randomAccess(b, at)
                    if (whole) heldLen = 0
                    hold(b, at)
                    if (whole || nowMs - gapSinceMs > KEY_MS || heldLen >= MAX_HELD) start(Join.AFTER_A_GAP)
                    return
                }
                ahead > 0 -> {
                    hold(b, at)
                    start(Join.BY_CLOCK)
                    return
                }
                nowMs - lookingSinceMs > patienceMs(stamp, nowMs) && (randomAccess(b, at) || nowMs - lookingSinceMs > LOOK_MS * 5) -> {
                    heldLen = 0
                    hold(b, at)
                    start(Join.BEHIND)
                    return
                }
                else -> {
                    // Seen already. Held back only in case this is the last
                    // picture that got through, which may have been cut short.
                    heldLen = 0
                    lastWas = if (ahead == 0L) Before.THE_LAST_PICTURE else Before.EARLIER
                }
            }
        }
        if (gap || lastWas == Before.THE_LAST_PICTURE && heldLen < MAX_HELD) hold(b, at)
        if (!leaderSeen) {
            moved(b, at, pid)
            if (nowMs - lookingSinceMs > LOOK_MS * 2) rearranged = true
        }
    }

    /**
     * How long to look. A slow line may still be receiving the seconds that
     * every connection begins with. As long as they come clearly faster than
     * they were broadcast, it will catch up.
     */
    private fun patienceMs(stamp: Long, nowMs: Long): Long =
        if (apart(stamp, lookedFrom) / 90 > (nowMs - lookingSinceMs) * 3 / 2) LOOK_MS * 4 else LOOK_MS

    private enum class Before { NOTHING, EARLIER, THE_LAST_PICTURE }
    private var lastWas = Before.NOTHING

    private fun hold(b: ByteArray, at: Int) {
        held = append(held, heldLen, b, at, PACKET)
        heldLen += PACKET
    }

    private fun start(how: Join) {
        looking = false
        gap = false
        lastJoin = how
        lastWas = Before.NOTHING
        val lead = lead
        // Where the leader goes on. If that is not right after where it
        // stopped, the clock is moved so that it is, for every track alike:
        // a hole of a minute must not look like a minute of video loaded.
        val first = (0 until heldLen step PACKET).firstNotNullOf { i ->
            if (pid(held, i) == leader) stamp(held, i).takeIf { it >= 0 } else null
        }
        val d = apart(first, lead.raw)
        val moved = d < 0 || d > MAX_HOLE
        if (moved) {
            val shift = (lead.out + lead.step - first) and STAMP_MASK
            for (t in tracks) t.shift = shift
            clockJumps++
            lead.raw = (first - lead.step) and STAMP_MASK
        }
        for (t in tracks) {
            // The leader goes on from what was held; the others from where
            // their own clocks had got to.
            t.adrift = false
            t.closed = t !== lead && t.raw >= 0
            // A unit of sound is a good tenth of a second long. On the same
            // clock the next one begins where the last one ended; on a clock
            // that was moved it may begin inside it.
            t.closedFor = if (moved) maxOf(1L, t.step - 900) else 1L
        }
        // The reader must notice the join, or it would glue the end of a cut
        // picture to the start of a whole one. A counter that skips tells it.
        counterShift.fill(UNKNOWN)
        val n = heldLen
        heldLen = 0
        val from = held
        for (i in 0 until n step PACKET) deliver(from, i, joining = true)
    }

    /** Whether the packet at [at] is number [n] of the last ones delivered. */
    private fun same(b: ByteArray, at: Int, n: Int): Boolean {
        if (tailCount < MIN_TAIL || n >= tailCount) return false
        val t = tail[(tailAt - tailCount + n + TAIL * 2) % TAIL]
        for (i in 0 until PACKET) if (b[at + i] != t[i]) return false
        return true
    }

    // ---- delivering -------------------------------------------------------------

    private fun deliver(b: ByteArray, at: Int, joining: Boolean = false) {
        val pid = pid(b, at)
        if (pid == NULL_PID) return
        if (!joining) moved(b, at, pid)

        val stamp = stamp(b, at)
        var track = byPid[pid]
        if (stamp >= 0) {
            if (track == null) {
                val id = streamId(b, at)
                track = Track(video = id in 0xE0..0xEF, own = id in 0xC0..0xEF)
                byPid[pid] = track
                tracks += track
                if (leader < 0 || (track.video && !lead.video)) leader = pid
            }
            if (track.closed && apart((stamp + track.shift) and STAMP_MASK, track.out).let { it >= track.closedFor || it < -SAME_CLOCK }) track.closed = false
            if (track.adrift && apart(stamp, lead.raw) in -BESIDE..BESIDE) { track.adrift = false; track.raw = -1 }
            if (!track.shut) {
                follow(track, stamp)
                if (!track.shut) track.out = (stamp + track.shift) and STAMP_MASK
            }
        }
        if (track != null && track.shut) return

        remember(b, at)
        val from = emit(b, at, PACKET)
        count(from, pid)
        if (stamp >= 0 && track != null && track.shift != 0L) restamp(from, track.shift)
    }

    /** Take [stamp] as [track]'s next, moving the track's clock when the stream's has jumped. */
    private fun follow(track: Track, stamp: Long) {
        val d = if (track.raw >= 0) apart(stamp, track.raw) else 0L
        if (track.raw >= 0 && d in 1..(if (track.video) MAX_PICTURE_STEP else MAX_SOUND_STEP)) track.step = d
        val jumped = track.raw < 0 || d < -MAX_BACK || d > MAX_AHEAD
        if (!jumped) {
            track.raw = stamp
            return
        }
        // Is it the programme's clock, or only a track with little to say? Ask
        // the others where they are.
        val near = tracks.firstOrNull { it !== track && it.raw >= 0 && it.own && apart(stamp, it.raw) in -MAX_AHEAD..MAX_AHEAD }
        when {
            near != null -> {
                // The two may not have broken off at the same moment. Neither
                // may go back, and they stay together, so both wait for the later.
                val back = apart((track.out + track.step) and STAMP_MASK, (stamp + near.shift) and STAMP_MASK)
                if (track.own && track.raw >= 0 && back in 1..MAX_BACK) {
                    for (t in tracks) if (t !== track && t.raw >= 0 && apart(stamp, t.raw) in -MAX_AHEAD..MAX_AHEAD) t.shift = (t.shift + back) and STAMP_MASK
                }
                track.shift = near.shift
            }
            track.raw < 0 -> track.shift = lead.shift
            track.own || track === lead -> {
                track.shift = (track.out + track.step - stamp) and STAMP_MASK
                clockJumps++
            }
            // Dolby sound, subtitles: these can fall silent for minutes, so a
            // jump of theirs proves nothing. The programme's own tracks will
            // have made it as well within a moment, or not.
            else -> {
                if (apart(stamp, lead.raw) !in -BESIDE..BESIDE) { track.adrift = true; return }
                track.shift = lead.shift
            }
        }
        track.raw = stamp
    }

    private fun remember(b: ByteArray, at: Int) {
        System.arraycopy(b, at, tail[tailAt], 0, PACKET)
        tailAt = (tailAt + 1) % TAIL
        if (tailCount < TAIL) tailCount++
    }

    /** Keep each packet counter in step after a join by the clock. */
    private fun count(at: Int, pid: Int) {
        val c = out[at + 3].toInt() and 0x0F
        var shift = counterShift[pid]
        if (shift == UNKNOWN) {
            val last = counters[pid]
            shift = if (last == UNKNOWN || lastJoin == Join.FIRST) 0 else (last + JOIN_SKIP - c) and 0x0F
            counterShift[pid] = shift
        }
        val now = (c + shift) and 0x0F
        counters[pid] = now
        if (shift != 0) out[at + 3] = ((out[at + 3].toInt() and 0xF0) or now).toByte()
    }

    /** Notice a channel that has moved to packet ids the reader was never told of. */
    private fun moved(b: ByteArray, at: Int, pid: Int) {
        if (pid == leader) { elsewhere = 0; return }
        if (leader < 0 || stamp(b, at) < 0) return
        val video = streamId(b, at) in 0xE0..0xEF
        if (video == lead.video && ++elsewhere > MAX_ELSEWHERE) rearranged = true
    }

    // ---- bytes ------------------------------------------------------------------

    /** @return where in [out] the bytes went */
    private fun emit(b: ByteArray, offset: Int, length: Int): Int {
        val at = outLen
        out = append(out, outLen, b, offset, length)
        outLen += length
        return at
    }

    private fun append(to: ByteArray, len: Int, b: ByteArray, offset: Int, length: Int): ByteArray {
        val big = if (len + length <= to.size) to else to.copyOf(maxOf(to.size * 2, len + length))
        System.arraycopy(b, offset, big, len, length)
        return big
    }

    private fun restamp(at: Int, shift: Long) {
        val p = payload(out, at)
        val flags = out[p + 7].toInt() and 0xC0
        if (flags and 0x80 != 0) writeStamp(out, p + 9, (readStamp(out, p + 9) + shift) and STAMP_MASK)
        if (flags == 0xC0) writeStamp(out, p + 14, (readStamp(out, p + 14) + shift) and STAMP_MASK)
    }

    companion object {
        const val PACKET = 188
        private const val SYNC: Byte = 0x47
        private const val NULL_PID = 0x1FFF
        private const val UNKNOWN = -1
        private const val STAMP_MASK = (1L shl 33) - 1

        /** Packets remembered to find the place again. */
        private const val TAIL = 12
        private const val MIN_TAIL = 4

        /** How long a new connection may stay behind before its seconds are shown again. */
        const val LOOK_MS = 5_000L

        /** Two stamps further apart than this are from two clocks: two minutes. */
        private const val SAME_CLOCK = 2 * 60 * 90_000L

        /** A hole between two connections up to this long is left as it is: a fifth of a second. */
        private const val MAX_HOLE = 18_000L

        /** Forward, more than this between two stamps is a jump: three seconds. */
        private const val MAX_AHEAD = 3 * 90_000L

        /** Subtitles are sent well before they are due. This far from the pictures is still beside them: ten seconds. */
        private const val BESIDE = 10 * 90_000L

        /** Backward, more than this is: one second. */
        private const val MAX_BACK = 90_000L

        /** The longest gap taken for a track's usual step: a tenth of a second between pictures, half for sound. */
        private const val MAX_PICTURE_STEP = 9_000L
        private const val MAX_SOUND_STEP = 45_000L

        /** How long to wait after a hole for a picture that stands by itself. */
        private const val KEY_MS = 700L

        private const val MAX_HELD = 4 * 1024 * 1024
        private const val MAX_LOST = 64 * 1024

        /** Two seconds of pictures on another id, and none on the one the player reads. */
        private const val MAX_ELSEWHERE = 50

        /** How far a packet counter skips at a join. One is no skip and none is a repeat. */
        private const val JOIN_SKIP = 5

        private fun pid(b: ByteArray, at: Int) = ((b[at + 1].toInt() and 0x1F) shl 8) or (b[at + 2].toInt() and 0xFF)

        /** Where the packet's payload starts, or the end of the packet when it has none. */
        private fun payload(b: ByteArray, at: Int): Int = when (b[at + 3].toInt() and 0x30) {
            0x10 -> at + 4
            0x30 -> minOf(at + 5 + (b[at + 4].toInt() and 0xFF), at + PACKET)
            else -> at + PACKET
        }

        private fun randomAccess(b: ByteArray, at: Int) =
            b[at + 3].toInt() and 0x20 != 0 && b[at + 4].toInt() and 0xFF > 0 && b[at + 5].toInt() and 0x40 != 0

        /** The stream id of the unit that starts in this packet, or -1. */
        private fun streamId(b: ByteArray, at: Int): Int {
            if (b[at + 1].toInt() and 0x40 == 0) return -1
            val p = payload(b, at)
            if (p + 9 > at + PACKET) return -1
            if (b[p].toInt() != 0 || b[p + 1].toInt() != 0 || b[p + 2].toInt() != 1) return -1
            return b[p + 3].toInt() and 0xFF
        }

        /** The decoding time of the unit that starts in this packet, or -1. */
        private fun stamp(b: ByteArray, at: Int): Long {
            val id = streamId(b, at)
            // Audio, video and private streams have the header that holds stamps.
            if (id != 0xBD && id !in 0xC0..0xEF) return -1
            val p = payload(b, at)
            val flags = b[p + 7].toInt() and 0xC0
            return when {
                flags == 0xC0 && p + 19 <= at + PACKET -> readStamp(b, p + 14)
                flags and 0x80 != 0 && p + 14 <= at + PACKET -> readStamp(b, p + 9)
                else -> -1
            }
        }

        private fun readStamp(b: ByteArray, i: Int): Long =
            ((b[i].toLong() and 0x0E) shl 29) or ((b[i + 1].toLong() and 0xFF) shl 22) or
                ((b[i + 2].toLong() and 0xFE) shl 14) or ((b[i + 3].toLong() and 0xFF) shl 7) or
                ((b[i + 4].toLong() and 0xFE) shr 1)

        private fun writeStamp(b: ByteArray, i: Int, v: Long) {
            b[i] = ((b[i].toInt() and 0xF1) or ((v shr 29).toInt() and 0x0E)).toByte()
            b[i + 1] = (v shr 22).toByte()
            b[i + 2] = (((v shr 14).toInt() and 0xFE) or 1).toByte()
            b[i + 3] = (v shr 7).toByte()
            b[i + 4] = (((v shl 1).toInt() and 0xFE) or 1).toByte()
        }

        /** How far [a] is after [b] on a clock that goes round at 2^33. */
        private fun apart(a: Long, b: Long): Long {
            val d = (a - b) and STAMP_MASK
            return if (d > STAMP_MASK / 2) d - STAMP_MASK - 1 else d
        }
    }
}
