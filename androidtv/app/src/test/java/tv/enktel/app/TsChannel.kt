package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse

/** A made-up MPEG-TS channel: pictures and sound with real headers and stamps, and content that says what it is. */
class TsChannel(
    private val videoPid: Int = 0x100,
    private val soundPid: Int = 0x101,
    /** 0xC0 is MPEG sound. Dolby travels as 0xBD, private data. */
    private val soundId: Int = 0xC0,
    /** Whether the sound of each moment is sent before its picture. */
    private val soundFirst: Boolean = false,
) {

    /** Everything the channel sends in [range]. The same bytes every time it is asked. */
    fun seconds(range: IntRange, shift: Long = 0, countFrom: Int = 0): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (n in range) second(out, n, shift, countFrom)
        return out.toByteArray()
    }

    fun stamp(second: Int, frame: Int): Long = 126_000L + second * 90_000L + frame * 3_600L
    fun lastSound(second: Int): Long = stamp(second, 0) + 8 * SOUND_STEP + SOUND_LEAD

    /** What every picture in [range] holds, in order. */
    fun pictures(range: IntRange): List<String> = range.flatMap { n -> (0 until 25).map { f -> "$n.$f:${packets(f)}" } }

    private fun packets(frame: Int) = if (frame == 0) 9 else 3

    private fun second(out: java.io.ByteArrayOutputStream, n: Int, shift: Long, countFrom: Int) {
        // As many packets on each id every second, so the counters follow from the time.
        var video = n * (9 + 24 * 3) + countFrom
        var sound = n * 9 * 2 + countFrom
        for (f in 0 until 25) {
            if (f % 12 == 0) {
                packet(out, 0, n * 3 + f / 12 + countFrom, null, "pat")
                packet(out, 0x1000, n * 3 + f / 12 + countFrom, null, "pmt")
            }
            val soundNow = {
                if (f % 3 == 0 && f / 3 < 9) {
                    val at = (stamp(n, 0) + f / 3 * SOUND_STEP + SOUND_LEAD + shift) and MASK
                    packet(out, soundPid, sound++, unit(soundId, at), "sound")
                    packet(out, soundPid, sound++, null, "sound")
                }
            }
            if (soundFirst) soundNow()
            val count = packets(f)
            for (k in 0 until count) {
                val header = if (k == 0) unit(0xE0, (stamp(n, f) + shift) and MASK) else null
                packet(out, videoPid, video++, header, "$n.$f.$k/$count", key = f == 0)
            }
            if (!soundFirst) soundNow()
        }
    }

    private fun packet(out: java.io.ByteArrayOutputStream, pid: Int, count: Int, header: ByteArray?, text: String, key: Boolean = false) {
        val p = ByteArray(188) { 0xFF.toByte() }
        p[0] = 0x47
        p[1] = ((if (header != null || pid < 0x20) 0x40 else 0) or (pid shr 8)).toByte()
        p[2] = pid.toByte()
        var at = 4
        if (header != null && key) {
            p[3] = (0x30 or (count and 0x0F)).toByte()
            p[4] = 1
            p[5] = 0x40
            at = 6
        } else {
            p[3] = (0x10 or (count and 0x0F)).toByte()
        }
        if (header != null) { header.copyInto(p, at); at += header.size }
        "<what $text>".toByteArray().copyInto(p, at)
        out.write(p)
    }

    private fun unit(id: Int, stamp: Long): ByteArray {
        val v = byteArrayOf(0, 0, 1, id.toByte(), 0, 0, 0x80.toByte(), 0x80.toByte(), 5, 0x21, 0, 1, 0, 1)
        v[9] = (0x21 or ((stamp shr 29).toInt() and 0x0E)).toByte()
        v[10] = (stamp shr 22).toByte()
        v[11] = (((stamp shr 14).toInt() and 0xFE) or 1).toByte()
        v[12] = (stamp shr 7).toByte()
        v[13] = (((stamp shl 1).toInt() and 0xFE) or 1).toByte()
        return v
    }

    /** What a reader that drops a picture when a counter skips would have made of it. */
    class Read(val pictures: List<String>, val stamps: List<Long>, val sounds: List<Long>)

    companion object {
        const val SOUND_STEP = 10_000L
        private const val SOUND_LEAD = 700L
        private const val MASK = (1L shl 33) - 1

        fun read(b: ByteArray, videoPid: Int = 0x100, soundPid: Int = 0x101): Read {
            val pictures = mutableListOf<String>()
            val stamps = mutableListOf<Long>()
            val sounds = mutableListOf<Long>()
            val counters = HashMap<Int, Int>()
            var name = ""
            var parts = 0
            fun done() { if (name.isNotEmpty()) pictures += "$name:$parts"; name = ""; parts = 0 }
            for (at in b.indices step 188) {
                assertEquals("in step at packet ${at / 188}", 0x47, b[at].toInt())
                val pid = ((b[at + 1].toInt() and 0x1F) shl 8) or (b[at + 2].toInt() and 0xFF)
                val count = b[at + 3].toInt() and 0x0F
                val before = counters.put(pid, count)
                assertFalse("a packet the reader would skip as a repeat", before == count)
                val skipped = before != null && count != (before + 1) and 0x0F
                val starts = b[at + 1].toInt() and 0x40 != 0
                var p = at + 4
                if (b[at + 3].toInt() and 0x20 != 0) p += 1 + b[at + 4]
                if (pid == videoPid) {
                    if (skipped) { name = ""; parts = 0; if (stamps.isNotEmpty()) stamps.removeAt(stamps.size - 1) }
                    if (starts) { done(); stamps += time(b, p + 9) }
                    val text = String(b, at, 188, Charsets.ISO_8859_1).substringAfter("<what ").substringBefore('>')
                    val (n, f, _) = text.substringBefore('/').split('.')
                    if (starts) name = "$n.$f"
                    if (name == "$n.$f") parts++
                } else if (pid == soundPid && starts) {
                    sounds += time(b, p + 9)
                }
            }
            done()
            return Read(pictures, stamps, sounds)
        }

        private fun time(b: ByteArray, i: Int): Long =
            ((b[i].toLong() and 0x0E) shl 29) or ((b[i + 1].toLong() and 0xFF) shl 22) or
                ((b[i + 2].toLong() and 0xFE) shl 14) or ((b[i + 3].toLong() and 0xFF) shl 7) or
                ((b[i + 4].toLong() and 0xFE) shr 1)
    }
}
