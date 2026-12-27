package tv.enktel.app

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.TsExtractor
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import tv.enktel.app.player.FrameMarkers
import tv.enktel.app.player.FrameMarkers.Verdict
import tv.enktel.app.player.PlaybackPipeline
import tv.enktel.app.player.WholeFrameExtractors
import java.io.ByteArrayOutputStream

/**
 * One buffer to the decoder is one frame.
 *
 * `ts/marked.ts` is two seconds of picture, 50 frames of three slices each,
 * muxed by FFmpeg the way a panel's streams are: every frame starts with an
 * access unit delimiter.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
@androidx.annotation.OptIn(UnstableApi::class)
class WholeFramesTest {

    private val marked: ByteArray by lazy { javaClass.getResourceAsStream("/ts/marked.ts")!!.readBytes() }

    /** The same stream with every delimiter turned into filler, which says nothing. */
    private val unmarked: ByteArray by lazy {
        marked.copyOf().also { b ->
            for (i in 3 until b.size) {
                if (b[i].toInt() == NAL_DELIMITER && b[i - 1].toInt() == 1 && b[i - 2].toInt() == 0 && b[i - 3].toInt() == 0) {
                    b[i] = NAL_FILLER
                }
            }
        }
    }

    private val liveFlags = PlaybackPipeline
        .plan(live = true, lowRam = false, maxConnections = 1, parallelCeiling = 4).tsPayloadFlags

    @Test
    fun everyBufferOfAMarkedStreamIsOneWholeFrame() {
        val frames = read(marked, liveFlags)
        assertEquals(50, frames.size)
        for (f in frames) assertEquals("slices in one buffer", 3, slices(f))
    }

    @Test
    fun aStreamWithoutMarkersIsReadBySlices() {
        val frames = read(unmarked, liveFlags)
        assertEquals(50, frames.count { slices(it) > 0 })
        for (f in frames.filter { slices(it) > 0 }) assertEquals(3, slices(f))
    }

    @Test
    fun aFilmIsReadTheSameWay() {
        val flags = PlaybackPipeline.plan(live = false, lowRam = false, maxConnections = 1, parallelCeiling = 4).tsPayloadFlags
        val frames = read(marked, flags)
        assertEquals(50, frames.size)
        for (f in frames) assertEquals(3, slices(f))
    }

    @Test
    fun oneMarkerSettlesIt() {
        val m = FrameMarkers()
        assertEquals(Verdict.MARKED, m.look(unit(9, 7, 8, 5), starts = true))
    }

    @Test
    fun aStreamJoinedHalfwayThroughAFrameIsNotTakenForOneWithoutMarkers() {
        val m = FrameMarkers()
        assertNull(m.look(unit(1, 1), starts = true))
        assertEquals(Verdict.MARKED, m.look(unit(9, 1, 1), starts = true))
    }

    @Test
    fun threeFramesWithoutAMarkerAreEnough() {
        val m = FrameMarkers()
        assertNull(m.look(unit(7, 8, 5, 5), starts = true))
        assertNull(m.look(unit(1, 1), starts = false))
        assertNull(m.look(unit(1), starts = true))
        assertEquals(Verdict.UNMARKED, m.look(unit(1), starts = true))
    }

    @Test
    fun aStartCodeSplitOverTwoPacketsIsStillSeen() {
        val m = FrameMarkers()
        assertNull(m.look(byteArrayOf(0, 0), starts = true))
        assertEquals(Verdict.MARKED, m.look(byteArrayOf(1, 9, 0x10), starts = false))
    }

    /** NAL units of [types], after a packet header whose own start code must not be read as one. */
    private fun unit(vararg types: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0, 0, 1, 0xE0.toByte(), 0, 0, 0x80.toByte(), 0, 0))
        for (t in types) out.write(byteArrayOf(0, 0, 1, (0x60 or t).toByte(), 0x55, 0x66))
        return out.toByteArray()
    }

    /** How many slices of picture [frame] holds. */
    private fun slices(frame: ByteArray): Int = (3 until frame.size).count { i ->
        frame[i - 1].toInt() == 1 && frame[i - 2].toInt() == 0 && frame[i - 3].toInt() == 0 &&
            (frame[i].toInt() and 0x1F).let { it == 1 || it == 5 }
    }

    /** Every video buffer the app's own extractor makes of [ts]. */
    private fun read(ts: ByteArray, flags: Int): List<ByteArray> {
        val extractor = WholeFrameExtractors(DefaultExtractorsFactory(), flags, emptyList(), TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES)
            .createExtractors(Uri.parse("http://panel/live/u/p/1.ts"), emptyMap())
            .first { it.underlyingImplementation is TsExtractor }
        val video = Buffers()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = if (type == C.TRACK_TYPE_VIDEO) video else Buffers()
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        var at = 0
        val input = DefaultExtractorInput(
            DataReader { buffer, offset, length ->
                if (at == ts.size) return@DataReader C.RESULT_END_OF_INPUT
                val n = minOf(length, ts.size - at)
                ts.copyInto(buffer, offset, at, at + n)
                at += n
                n
            },
            0, C.LENGTH_UNSET.toLong(),
        )
        while (extractor.read(input, PositionHolder()) != Extractor.RESULT_END_OF_INPUT) Unit
        return video.done
    }

    private class Buffers : TrackOutput {
        val done = mutableListOf<ByteArray>()
        private var all = ByteArray(0)

        override fun format(format: Format) = Unit

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val b = ByteArray(length)
            val n = input.read(b, 0, length)
            if (n > 0) all += b.copyOf(n)
            return n
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val b = ByteArray(length)
            data.readBytes(b, 0, length)
            all += b
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val end = all.size - offset
            done += all.copyOfRange(end - size, end)
        }
    }

    private companion object {
        const val NAL_DELIMITER = 9
        const val NAL_FILLER: Byte = 12
    }
}
