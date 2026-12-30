package tv.enktel.app.playback

/**
 * A channel that never ends, cut from two minutes of MPEG-TS.
 *
 * [second] gives the same bytes for the same second of the broadcast every
 * time it is asked, as a panel does when it hands a segment it has kept to one
 * viewer after another. Past the end of the recording it goes round again with
 * its clock and its packet counters carried on, so a player sees one unbroken
 * programme however long it stays.
 *
 * Every picture says when it is from: [readClock] turns the bars in it back
 * into a time. See live-playback.yml, which draws them.
 */
class TestBroadcast(private val ts: ByteArray, private val framesPerSecond: Int = 25) {

    /** Where each second starts, in packets, with one more for the end. */
    private val starts: IntArray
    private val packetsPerLoop = HashMap<Int, Int>()
    /** Packets with a payload on each PID before each packet. Turned into counters. */
    private val countBefore: IntArray

    val seconds: Int get() = starts.size - 1

    init {
        val packets = ts.size / PACKET
        countBefore = IntArray(packets)
        val marks = ArrayList<Int>()
        var frame = 0
        var lastPat = 0
        for (i in 0 until packets) {
            val at = i * PACKET
            check(ts[at].toInt() == 0x47) { "lost sync at packet $i" }
            val pid = pidAt(ts, at)
            val seen = packetsPerLoop[pid] ?: 0
            countBefore[i] = seen
            if (ts[at + 3].toInt() and 0x10 != 0) packetsPerLoop[pid] = seen + 1
            if (pid == 0) lastPat = i
            if (startsUnit(ts, at) && streamId(ts, at) in 0xE0..0xEF) {
                if (frame % framesPerSecond == 0) marks += if (marks.isEmpty()) 0 else lastPat
                frame++
            }
        }
        check(frame % framesPerSecond == 0) { "$frame frames is not a whole number of seconds" }
        starts = (marks + packets).toIntArray()
    }

    /**
     * Second [n] of the broadcast.
     *
     * @param clockShift added to every time stamp in it, in 90 kHz ticks. A
     *   source that restarts its encoder is a shift that changes from one
     *   second to the next.
     */
    fun second(n: Int, clockShift: Long = 0): ByteArray {
        val loop = n / seconds
        val s = n % seconds
        val from = starts[s]
        val out = ts.copyOfRange(from * PACKET, starts[s + 1] * PACKET)
        val shift = loop * seconds * 90_000L + clockShift
        for (at in out.indices step PACKET) {
            val pid = pidAt(out, at)
            val before = countBefore[from + at / PACKET] + loop * (packetsPerLoop[pid] ?: 0)
            out[at + 3] = ((out[at + 3].toInt() and 0xF0) or (before and 0x0F)).toByte()
            if (shift != 0L) shiftClock(out, at, shift)
        }
        return out
    }

    private fun shiftClock(b: ByteArray, at: Int, shift: Long) {
        val adaptation = b[at + 3].toInt() and 0x20 != 0
        if (adaptation && b[at + 4].toInt() and 0xFF >= 7 && b[at + 5].toInt() and 0x10 != 0) {
            val base = ((b[at + 6].toLong() and 0xFF) shl 25) or ((b[at + 7].toLong() and 0xFF) shl 17) or
                ((b[at + 8].toLong() and 0xFF) shl 9) or ((b[at + 9].toLong() and 0xFF) shl 1) or
                ((b[at + 10].toLong() and 0x80) shr 7)
            val v = (base + shift) and MASK
            b[at + 6] = (v shr 25).toByte()
            b[at + 7] = (v shr 17).toByte()
            b[at + 8] = (v shr 9).toByte()
            b[at + 9] = (v shr 1).toByte()
            b[at + 10] = (((v and 1) shl 7).toInt() or (b[at + 10].toInt() and 0x7F)).toByte()
        }
        if (!startsUnit(b, at)) return
        val p = payload(b, at)
        if (p < 0 || p + 14 > at + PACKET || streamId(b, at) < 0) return
        val flags = b[p + 7].toInt() and 0xC0
        if (flags and 0x80 != 0) shiftStamp(b, p + 9, shift)
        if (flags and 0x40 != 0) shiftStamp(b, p + 14, shift)
    }

    private fun shiftStamp(b: ByteArray, i: Int, shift: Long) {
        val t = ((b[i].toLong() and 0x0E) shl 29) or ((b[i + 1].toLong() and 0xFF) shl 22) or
            ((b[i + 2].toLong() and 0xFE) shl 14) or ((b[i + 3].toLong() and 0xFF) shl 7) or
            ((b[i + 4].toLong() and 0xFE) shr 1)
        val v = (t + shift) and MASK
        b[i] = ((b[i].toInt() and 0xF1) or ((v shr 29).toInt() and 0x0E)).toByte()
        b[i + 1] = (v shr 22).toByte()
        b[i + 2] = (((v shr 14).toInt() and 0xFE) or 1).toByte()
        b[i + 3] = (v shr 7).toByte()
        b[i + 4] = (((v shl 1).toInt() and 0xFE) or 1).toByte()
    }

    companion object {
        const val PACKET = 188
        private const val MASK = (1L shl 33) - 1

        /** Bars across the picture: ten for the time in fifths of a second, one to check them. */
        const val BARS = 11
        const val TICKS_PER_SECOND = 5

        private fun pidAt(b: ByteArray, at: Int) = ((b[at + 1].toInt() and 0x1F) shl 8) or (b[at + 2].toInt() and 0xFF)

        private fun payload(b: ByteArray, at: Int): Int {
            val control = b[at + 3].toInt() and 0x30
            return when (control) {
                0x10 -> at + 4
                0x30 -> at + 5 + (b[at + 4].toInt() and 0xFF)
                else -> -1
            }
        }

        private fun startsUnit(b: ByteArray, at: Int) = b[at + 1].toInt() and 0x40 != 0

        /** The stream id of the packetised unit starting here, or -1. */
        private fun streamId(b: ByteArray, at: Int): Int {
            val p = payload(b, at)
            if (p < 0 || p + 4 > at + PACKET) return -1
            if (b[p].toInt() != 0 || b[p + 1].toInt() != 0 || b[p + 2].toInt() != 1) return -1
            return b[p + 3].toInt() and 0xFF
        }

        /**
         * The time drawn in a picture, in fifths of a second since the
         * recording began, or -1 when the bars do not add up.
         *
         * @param bright whether the middle of bar number `it` is lit
         */
        inline fun readClock(bright: (Int) -> Boolean): Int {
            var v = 0
            var lit = 0
            for (i in 0 until BARS - 1) if (bright(i)) { v = v or (1 shl i); lit++ }
            return if (bright(BARS - 1) == (lit % 2 == 1)) v else -1
        }
    }
}
