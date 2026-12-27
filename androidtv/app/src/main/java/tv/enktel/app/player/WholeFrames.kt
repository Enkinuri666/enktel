package tv.enktel.app.player

import android.net.Uri
import android.util.SparseArray
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader

/**
 * Reads H.264 out of a raw MPEG-TS stream one whole frame at a time.
 *
 * ### What was wrong
 *
 * A frame in a transport stream starts with an access unit delimiter, a
 * marker that says "new frame here". Media3 splits on it. It can also work the
 * boundaries out from the slice headers, for the odd stream that carries no
 * markers, and that is what `FLAG_DETECT_ACCESS_UNITS` is for. Media3's own
 * note on the flag says to leave it off when the markers are there. This app
 * had it on for everything.
 *
 * With both at work every frame came out in pieces: the marker as one sample,
 * the parameter sets and the caption data as more, the picture as the last.
 * Software decoders put up with that. A hardware decoder is owed one frame per
 * buffer, and one that holds the app to it stops after a handful of frames and
 * says nothing. The picture freezes, [PlaybackWatchdog] sees it three seconds
 * later and restarts the channel, the panel hands out the same last segment,
 * and it freezes at the same place: the first few seconds, over and over, with
 * no error anywhere.
 *
 * ### What this does
 *
 * Looks before it chooses. The first frame says whether there are markers, so
 * each stream gets the reader made for it. Only that first look is held back.
 *
 * Raw streams only. HLS segments always go by the markers, as Media3 has it.
 */
@OptIn(UnstableApi::class, ExperimentalApi::class)
class WholeFrameExtractors(
    private val base: DefaultExtractorsFactory,
    /** `DefaultTsPayloadReaderFactory` flags. [FLAG_DETECT_ACCESS_UNITS] is decided here, per stream. */
    private val tsFlags: Int,
    private val tsCaptionFormats: List<Format>,
    private val tsTimestampSearchBytes: Int,
) : ExtractorsFactory {

    private var subtitles: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var transcodeText = true

    @Deprecated("Deprecated in Media3; forwarded while Media3 still calls it")
    @Suppress("DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
        transcodeText = textTrackTranscodingEnabled
        base.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled)
        return this
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
        subtitles = subtitleParserFactory
        base.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(
        codecsToParseWithinGopSampleDependencies: Int,
    ): ExtractorsFactory {
        base.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies)
        return this
    }

    override fun setParseHagcMetadata(parseHagcMetadata: Boolean): ExtractorsFactory {
        base.setParseHagcMetadata(parseHagcMetadata)
        return this
    }

    override fun createExtractors(): Array<Extractor> = swap(base.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        swap(base.createExtractors(uri, responseHeaders))

    /** The factory's own list and order, with its MPEG-TS extractor replaced by ours. */
    private fun swap(extractors: Array<Extractor>): Array<Extractor> {
        for (i in extractors.indices) if (extractors[i] is TsExtractor) extractors[i] = tsExtractor()
        return extractors
    }

    private fun tsExtractor(): Extractor {
        val readers = WholeFrameReaders(tsFlags, tsCaptionFormats)
        val ts = TsExtractor(
            TsExtractor.MODE_SINGLE_PMT,
            if (transcodeText) 0 else TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
            subtitles,
            TimestampAdjuster(0),
            readers,
            tsTimestampSearchBytes,
        )
        return WholeFrameTsExtractor(ts, readers)
    }
}

/**
 * [TsExtractor], which tells its own readers when a file ends so the last
 * frame is let go, and does not know [H264PayloadReader] is one of them.
 */
@OptIn(UnstableApi::class)
private class WholeFrameTsExtractor(
    private val ts: TsExtractor,
    private val readers: WholeFrameReaders,
) : Extractor {
    override fun sniff(input: ExtractorInput): Boolean = ts.sniff(input)
    override fun init(output: ExtractorOutput) = ts.init(output)
    override fun seek(position: Long, timeUs: Long) = ts.seek(position, timeUs)
    override fun release() = ts.release()
    override fun getSniffFailureDetails(): List<SniffFailure> = ts.sniffFailureDetails
    override fun getUnderlyingImplementation(): Extractor = ts

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val result = ts.read(input, seekPosition)
        if (result == Extractor.RESULT_END_OF_INPUT) readers.endOfInput()
        return result
    }
}

/** Media3's payload readers, with the one for H.264 chosen by looking at the stream. */
@OptIn(UnstableApi::class)
internal class WholeFrameReaders(flags: Int, captionFormats: List<Format>) : TsPayloadReader.Factory {

    private val byMarker = DefaultTsPayloadReaderFactory(flags and FLAG_DETECT_ACCESS_UNITS.inv(), captionFormats)
    private val bySlice = DefaultTsPayloadReaderFactory(flags or FLAG_DETECT_ACCESS_UNITS, captionFormats)
    private val h264 = mutableListOf<H264PayloadReader>()

    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> = byMarker.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, esInfo: TsPayloadReader.EsInfo): TsPayloadReader? {
        val marked = byMarker.createPayloadReader(streamType, esInfo) ?: return null
        if (streamType != TsExtractor.TS_STREAM_TYPE_H264) return marked
        val unmarked = bySlice.createPayloadReader(streamType, esInfo) ?: return marked
        return H264PayloadReader(marked, unmarked).also { h264 += it }
    }

    fun endOfInput() = h264.forEach { it.endOfInput() }
}

/**
 * Holds the start of an H.264 stream until [FrameMarkers] can say which reader
 * it needs, then hands over everything held and stands aside.
 */
@OptIn(UnstableApi::class)
private class H264PayloadReader(
    private val marked: TsPayloadReader,
    private val unmarked: TsPayloadReader,
) : TsPayloadReader {

    private class Held(val bytes: ByteArray, val flags: Int)

    private lateinit var timestamps: TimestampAdjuster
    private lateinit var output: ExtractorOutput
    private val tracks = mutableListOf<Pair<Int, TrackOutput>>()
    private var unmarkedReady = false

    private val markers = FrameMarkers()
    private val held = mutableListOf<Held>()
    private var chosen: TsPayloadReader? = null

    override fun init(
        timestampAdjuster: TimestampAdjuster,
        extractorOutput: ExtractorOutput,
        idGenerator: TsPayloadReader.TrackIdGenerator,
    ) {
        timestamps = timestampAdjuster
        output = extractorOutput
        // The extractor wants its tracks named now. Whichever reader is chosen
        // later writes to the ones made here.
        marked.init(
            timestampAdjuster,
            object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput =
                    extractorOutput.track(id, type).also { tracks += id to it }

                override fun endTracks() = extractorOutput.endTracks()
                override fun seekMap(seekMap: SeekMap) = extractorOutput.seekMap(seekMap)
            },
            idGenerator,
        )
    }

    override fun seek() {
        marked.seek()
        if (unmarkedReady) unmarked.seek()
        markers.reset()
        held.clear()
        chosen = null
    }

    override fun consume(data: ParsableByteArray, flags: Int) {
        chosen?.let { it.consume(data, flags); return }
        val starts = flags and TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR != 0
        // The tail of a frame that began before we joined. Neither reader could use it.
        if (held.isEmpty() && !starts) return
        val bytes = data.data.copyOfRange(data.position, data.limit())
        held += Held(bytes, flags)
        when (markers.look(bytes, starts)) {
            null -> Unit
            FrameMarkers.Verdict.MARKED -> handOver(marked)
            FrameMarkers.Verdict.UNMARKED -> {
                prepareUnmarked()
                handOver(unmarked)
            }
        }
    }

    /** The stream is over: let go of the frame still being put together. What TsExtractor does for its own. */
    fun endOfInput() {
        if (chosen == null) handOver(marked)
        val pes = chosen as? PesReader ?: return
        if (pes.canConsumeSynthesizedEmptyPusi(/* isModeHls = */ false)) {
            pes.consume(ParsableByteArray(), TsPayloadReader.FLAG_PAYLOAD_UNIT_START_INDICATOR)
        }
    }

    private fun prepareUnmarked() {
        if (unmarkedReady) return
        unmarkedReady = true
        val ids = tracks.map { it.first }
        var next = 0
        unmarked.init(
            timestamps,
            object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = tracks[next++].second
                override fun endTracks() = Unit
                override fun seekMap(seekMap: SeekMap) = Unit
            },
            TsPayloadReader.TrackIdGenerator(ids.first(), if (ids.size > 1) ids[1] - ids[0] else 1),
        )
    }

    private fun handOver(reader: TsPayloadReader) {
        chosen = reader
        for (h in held) reader.consume(ParsableByteArray(h.bytes), h.flags)
        held.clear()
    }
}

/**
 * Whether an H.264 stream marks where each frame begins.
 *
 * Fed the stream's packets in order. One access unit delimiter (NAL type 9)
 * settles it. Going without needs more than one frame of evidence, because the
 * first packet read may start halfway through a frame, past its marker.
 *
 * Pure; see FrameMarkersTest.
 */
class FrameMarkers {
    enum class Verdict { MARKED, UNMARKED }

    private var window = -1
    private var bareFrames = 0
    private var countedThisUnit = false
    private var seen = 0

    fun reset() {
        window = -1
        bareFrames = 0
        countedThisUnit = false
        seen = 0
    }

    /**
     * @param starts these bytes begin a new packetised unit, which in a
     *   transport stream is a new frame
     * @return the answer, or null while it takes more to say
     */
    fun look(bytes: ByteArray, starts: Boolean): Verdict? {
        if (starts) {
            window = -1
            countedThisUnit = false
        }
        for (b in bytes) {
            window = (window shl 8) or (b.toInt() and 0xFF)
            // A start code and the byte after it. The top bit is clear in every
            // NAL header and set in the packet header's own stream id.
            if (window ushr 8 != 0x000001 || window and 0x80 != 0) continue
            when (window and 0x1F) {
                NAL_DELIMITER -> return Verdict.MARKED
                NAL_SLICE, NAL_PARTITION, NAL_IDR -> if (!countedThisUnit) {
                    countedThisUnit = true
                    if (++bareFrames >= BARE_FRAMES) return Verdict.UNMARKED
                }
            }
        }
        seen += bytes.size
        return if (seen >= GIVE_UP_BYTES) Verdict.MARKED else null
    }

    companion object {
        const val BARE_FRAMES = 3

        /** Bytes with neither a marker nor a frame in them before settling for Media3's default. */
        const val GIVE_UP_BYTES = 4 * 1024 * 1024
        private const val NAL_SLICE = 1
        private const val NAL_PARTITION = 2
        private const val NAL_IDR = 5
        private const val NAL_DELIMITER = 9
    }
}
