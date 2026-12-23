package tv.enktel.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import tv.enktel.app.player.DecoderBlacklist

class DecoderBlacklistTest {

    @After fun clear() = DecoderBlacklist.clear()

    private val video = listOf("c2.mtk.hevc.decoder", "c2.android.hevc.decoder")

    @Test
    fun emptyBlacklistChangesNothing() {
        assertEquals(video, DecoderBlacklist.filter(video, { it }, allowEmpty = false))
    }

    @Test
    fun skipsTheDecoderThatFroze() {
        DecoderBlacklist.add("c2.mtk.hevc.decoder")
        assertEquals(listOf("c2.android.hevc.decoder"), DecoderBlacklist.filter(video, { it }, allowEmpty = false))
    }

    @Test
    fun neverLeavesVideoWithNoDecoder() {
        DecoderBlacklist.add("c2.mtk.hevc.decoder")
        DecoderBlacklist.add("c2.android.hevc.decoder")
        assertEquals(video, DecoderBlacklist.filter(video, { it }, allowEmpty = false))
    }

    @Test
    fun audioMayBeEmptiedSoFfmpegTakesOver() {
        DecoderBlacklist.add("c2.amlogic.ac3.decoder")
        assertEquals(emptyList<String>(), DecoderBlacklist.filter(listOf("c2.amlogic.ac3.decoder"), { it }, allowEmpty = true))
    }

    @Test
    fun blanksAreIgnored() {
        DecoderBlacklist.add("")
        assertEquals(emptySet<String>(), DecoderBlacklist.snapshot())
    }
}
