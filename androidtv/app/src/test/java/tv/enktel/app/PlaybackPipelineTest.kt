package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.player.PlaybackPipeline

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
    fun accessUnitDetectionEverywhere() {
        for (p in listOf(live(), vod())) {
            assertEquals(PlaybackPipeline.FLAG_DETECT_ACCESS_UNITS, p.tsPayloadFlags and PlaybackPipeline.FLAG_DETECT_ACCESS_UNITS)
        }
    }

    @Test
    fun timestampSearchIsWiderOnlyForVod() {
        assertEquals(112_800, live().tsTimestampSearchBytes)
        assertEquals(338_400, vod().tsTimestampSearchBytes)
    }

    @Test
    fun liveGetsTightTimeoutsVodKeepsTheClients() {
        assertEquals(Triple(8L, 12L, 10L), live().timeoutsS)
        assertNull(vod().timeoutsS)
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
