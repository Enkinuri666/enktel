package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.player.TrackChoice
import tv.enktel.app.player.VideoQuality

class VideoQualityTest {

    // While it adapts, the player reports every quality it may use as chosen.
    private val adapting = listOf("1080p", "720p", "480p").mapIndexed { i, n -> TrackChoice(n, 0, i, selected = true) }

    @Test
    fun onAutoOnlyAutoIsTicked() {
        assertTrue(VideoQuality.rows(adapting, auto = true).none { it.selected })
        assertEquals("Auto (now 720p)", VideoQuality.autoLabel(auto = true, height = 720, count = 3))
    }

    @Test
    fun aQualityPickedByHandIsTicked() {
        val picked = adapting.map { it.copy(selected = it.name == "480p") }
        assertEquals(picked, VideoQuality.rows(picked, auto = false))
        assertEquals("Auto (adaptive)", VideoQuality.autoLabel(auto = false, height = 480, count = 3))
    }

    @Test
    fun oneQualityIsSaidToBeOne() {
        assertNull(VideoQuality.note(3, "HLS"))
        assertTrue(VideoQuality.note(1, "HLS")!!.contains("one quality"))
        assertTrue(VideoQuality.note(1, "MPEG-TS")!!.contains("HLS"))
        assertEquals("one, nothing to switch to", VideoQuality.describe(1, auto = true))
        assertEquals("auto, 3 to switch between", VideoQuality.describe(3, auto = true))
        assertEquals("picked by hand, 1 of 3", VideoQuality.describe(3, auto = false))
        assertEquals("—", VideoQuality.describe(0, auto = true))
    }
}
