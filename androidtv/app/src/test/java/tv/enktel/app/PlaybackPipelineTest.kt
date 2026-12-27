package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.player.ParallelRangeDataSource
import tv.enktel.app.player.PlaybackPipeline
import tv.enktel.app.player.PlayerEngine

/**
 * Live and VOD get opposite answers to almost every pipeline question. This is
 * the table, pinned.
 */
class PlaybackPipelineTest {

    private fun live(lowRam: Boolean = false, max: Int = 1) =
        PlaybackPipeline.plan(live = true, lowRam = lowRam, maxConnections = max, parallelCeiling = 4)

    private fun vod(lowRam: Boolean = false, max: Int = 0) =
        PlaybackPipeline.plan(live = false, lowRam = lowRam, maxConnections = max, parallelCeiling = 4)

    @Test
    fun liveNeverTouchesTheDiskCache() {
        assertFalse(live().diskCache)
        assertFalse(live(lowRam = true).diskCache)
        assertTrue(vod().diskCache)
    }

    @Test
    fun liveIsAlwaysOneConnection() {
        for (max in listOf(0, 1, 2, 5)) assertEquals(1, live(max = max).parallelConnections)
    }

    @Test
    fun vodNeverTakesTheLastSlot() {
        assertEquals(1, vod(max = 1).parallelConnections)
        assertEquals(1, vod(max = 2).parallelConnections)
        assertEquals(3, vod(max = 4).parallelConnections)
        assertEquals(2, vod(max = 0).parallelConnections)
        assertEquals(2, vod(lowRam = true, max = 8).parallelConnections)
    }

    @Test
    fun nonIdrKeyframesOnLiveOnlyAndForHlsToo() {
        val l = live()
        assertEquals(PlaybackPipeline.FLAG_ALLOW_NON_IDR_KEYFRAMES, l.tsPayloadFlags and PlaybackPipeline.FLAG_ALLOW_NON_IDR_KEYFRAMES)
        assertEquals(l.tsPayloadFlags, l.hlsPayloadFlags)
        assertEquals(0, vod().tsPayloadFlags and PlaybackPipeline.FLAG_ALLOW_NON_IDR_KEYFRAMES)
    }

    @Test
    fun nonIdrCanBeSwitchedOff() {
        val p = PlaybackPipeline.plan(live = true, lowRam = false, maxConnections = 1, parallelCeiling = 4, nonIdrOnLive = false)
        assertEquals(0, p.tsPayloadFlags and PlaybackPipeline.FLAG_ALLOW_NON_IDR_KEYFRAMES)
    }

    @Test
    fun framesAreNeverCutAtTheSlicesOfAMarkedStream() {
        // On, this flag hands a decoder each frame in pieces, and hardware
        // decoders freeze on it. Streams without markers are found by looking;
        // see WholeFrameExtractors.
        for (p in listOf(live(), vod(), live(lowRam = true))) {
            assertEquals(0, p.tsPayloadFlags and PlaybackPipeline.FLAG_DETECT_ACCESS_UNITS)
            assertEquals(0, p.hlsPayloadFlags and PlaybackPipeline.FLAG_DETECT_ACCESS_UNITS)
        }
    }

    @Test
    fun timestampSearchIsWiderOnlyForVod() {
        assertEquals(112_800, live().tsTimestampSearchBytes)
        assertEquals(338_400, vod().tsTimestampSearchBytes)
    }

    @Test
    fun liveGetsItsOwnTimeoutsVodKeepsTheClients() {
        assertEquals(Triple(8L, 30L, 10L), live().timeoutsS)
        assertNull(vod().timeoutsS)
    }

    @Test
    fun aQuietLineBetweenSegmentsIsNotHungUpOn() {
        // A panel hands a channel over a segment at a time. Ten seconds is the
        // usual segment and twenty is not unheard of; the line is silent in
        // between, and hanging up then starts the channel over.
        assertTrue(live().timeoutsS!!.second >= 25)
    }

    @Test
    fun aChannelIsNeverAskedAboutSeeking() {
        // The question is a second request for the same stream. On a line that
        // allows one connection the panel answers it by dropping the first.
        for (max in listOf(0, 1, 2, 5)) assertFalse(PlaybackPipeline.mayAskAboutSeeking(live = true, maxConnections = max))
    }

    @Test
    fun aFilmIsAskedAboutOnlyWhereTheLineHasRoom() {
        assertFalse(PlaybackPipeline.mayAskAboutSeeking(live = false, maxConnections = 1))
        for (max in listOf(0, 2, 5)) assertTrue(PlaybackPipeline.mayAskAboutSeeking(live = false, maxConnections = max))
    }

    @Test
    fun aFilmsOwnRequestSaysWhyItCannotBeSeeked() {
        fun verdict(ranged: Boolean, total: Long) = PlayerEngine.SeekSupport.from(
            ParallelRangeDataSource.FetchInfo(uri = "http://p/1.mkv", totalBytes = total, ranged = ranged), "http://p/1.mkv",
        )
        assertEquals(PlayerEngine.SeekSupport.CONTAINER, verdict(ranged = true, total = 700_000_000))
        assertEquals(PlayerEngine.SeekSupport.NO_LENGTH, verdict(ranged = true, total = -1))
        assertEquals(PlayerEngine.SeekSupport.NO_RANGES, verdict(ranged = false, total = -1))
        // Another title's request says nothing about this one.
        assertNull(
            PlayerEngine.SeekSupport.from(
                ParallelRangeDataSource.FetchInfo(uri = "http://p/2.mkv", totalBytes = 1, ranged = true), "http://p/1.mkv",
            ),
        )
    }

    @Test
    fun backBufferOnlyForVod() {
        assertEquals(0, live().backBufferMs)
        assertEquals(60_000, vod().backBufferMs)
        // Where the byte ceiling binds, a long back buffer would use it up.
        assertEquals(PlaybackPipeline.LOW_RAM_VOD_BACK_BUFFER_MS, vod(lowRam = true).backBufferMs)
        assertEquals(0, live(lowRam = true).backBufferMs)
    }

    @Test
    fun chunklessHlsEverywhere() {
        assertTrue(live().hlsChunklessPreparation)
        assertTrue(vod().hlsChunklessPreparation)
    }

    @Test
    fun mirroredFlagsMatchMedia3() {
        assertEquals(
            androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES,
            PlaybackPipeline.FLAG_ALLOW_NON_IDR_KEYFRAMES,
        )
        assertEquals(
            androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
            PlaybackPipeline.FLAG_DETECT_ACCESS_UNITS,
        )
        assertEquals(
            androidx.media3.extractor.ts.TsExtractor.DEFAULT_TIMESTAMP_SEARCH_BYTES,
            PlaybackPipeline.DEFAULT_TS_TIMESTAMP_SEARCH_BYTES,
        )
    }
}
