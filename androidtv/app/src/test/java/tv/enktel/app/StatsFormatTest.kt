package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import tv.enktel.app.player.StatsFormat

/** How the stream stats overlays write their numbers. */
class StatsFormatTest {

    @Test
    fun `bitrate reads as a person would say it`() {
        assertEquals("—", StatsFormat.bitrate(0))
        assertEquals("—", StatsFormat.bitrate(-1))
        assertEquals("850 kbps", StatsFormat.bitrate(850_000))
        assertEquals("4.2 Mbps", StatsFormat.bitrate(4_200_000))
        assertEquals("45 Mbps", StatsFormat.bitrate(45_400_000))
    }

    @Test
    fun `seconds keep one decimal and switch to minutes past one`() {
        assertEquals("0.0s", StatsFormat.seconds(0))
        assertEquals("12.4s", StatsFormat.seconds(12_450))
        assertEquals("2m 05s", StatsFormat.seconds(125_000))
        assertEquals("—", StatsFormat.seconds(-1))
    }

    @Test
    fun `bytes pick a sensible unit`() {
        assertEquals("0 B", StatsFormat.bytes(0))
        assertEquals("512 B", StatsFormat.bytes(512))
        assertEquals("2 KB", StatsFormat.bytes(2048))
        assertEquals("1.5 MB", StatsFormat.bytes(3L * 512 * 1024))
        assertEquals("2.0 GB", StatsFormat.bytes(2L shl 30))
    }

    @Test
    fun `video line leaves unknown parts unknown`() {
        assertEquals("1920×1080 @ 24fps", StatsFormat.video(1920, 1080, 23.976f))
        assertEquals("— @ —", StatsFormat.video(0, 0, 0f))
    }

    @Test
    fun `codec is the second half of the mime type`() {
        assertEquals("hevc", StatsFormat.codec("video/hevc"))
        assertEquals("—", StatsFormat.codec(""))
    }

    @Test
    fun `buffer fill is a fraction of the limit and empty when the limit is unknown`() {
        assertEquals(0.5f, StatsFormat.bufferFill(25_000, 50_000), 0.001f)
        assertEquals(1f, StatsFormat.bufferFill(80_000, 50_000), 0.001f)
        assertEquals(0f, StatsFormat.bufferFill(10_000, 0), 0.001f)
    }

    @Test
    fun `cache hit share needs something read first`() {
        assertNull(StatsFormat.cacheHitPercent(0, 0))
        assertEquals(25, StatsFormat.cacheHitPercent(25, 75))
        assertEquals(100, StatsFormat.cacheHitPercent(10, 0))
    }

    @Test
    fun `a film's average bitrate comes from its size and length`() {
        // 4.5 GB over two hours: 5 Mbps.
        assertEquals(5_000_000L, StatsFormat.fileBitrate(4_500_000_000L, 7_200_000L))
        assertEquals(0L, StatsFormat.fileBitrate(-1, 7_200_000L))
        assertEquals(0L, StatsFormat.fileBitrate(4_500_000_000L, 0))
    }

    @Test
    fun `how a film is fetched reads plainly`() {
        assertEquals("1 stream", StatsFormat.fetch(1, parallel = false, redirectReused = false))
        assertEquals("1 stream  ·  redirect reused", StatsFormat.fetch(1, parallel = false, redirectReused = true))
        assertEquals("3 connections in ranges", StatsFormat.fetch(3, parallel = true, redirectReused = false))
        assertEquals(StatsFormat.UNKNOWN, StatsFormat.fetch(0, parallel = false, redirectReused = false))
    }
}
