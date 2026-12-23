package tv.enktel.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The bundled FFmpeg decoder has to stay LGPL, because this app is closed
 * source and cannot ship GPL code.
 *
 * The decoder is a binary built by CI, so what can be checked from a unit test
 * is the recipe: the workflow that builds it. These fail if someone adds a
 * GPL-only decoder to the default list or a configure flag that pulls GPL or
 * nonfree code in. The workflow itself also checks the config.h FFmpeg
 * generated, which is the authoritative answer for the binary.
 */
class FfmpegLicenceTest {

    private val workflow: String by lazy {
        // Unit tests run with the module directory (androidtv/app) as the
        // working directory.
        val f = listOf(
            File("../../.github/workflows/build-ffmpeg-extension.yml"),
            File("../.github/workflows/build-ffmpeg-extension.yml"),
            File(".github/workflows/build-ffmpeg-extension.yml"),
        ).first { it.exists() }
        f.readText()
    }

    /**
     * Decoders FFmpeg builds under the LGPL. Every one of the patent-encumbered
     * ones (ac3, eac3, dca, mlp, truehd) is still LGPL code — patents are a
     * separate question, written up at the top of the workflow.
     */
    private val lgplDecoders = setOf(
        "vorbis", "opus", "flac", "alac", "pcm_mulaw", "pcm_alaw",
        "mp3", "aac", "aac_latm", "ac3", "eac3", "dca", "mlp", "truehd",
    )

    @Test
    fun defaultDecodersAreAllLgpl() {
        val line = Regex("""default: '([a-z0-9_ ]+)'""").findAll(workflow)
            .map { it.groupValues[1] }
            .first { "ac3" in it.split(' ') }
        val decoders = line.split(' ').filter { it.isNotBlank() }
        assertTrue(decoders.isNotEmpty())
        for (d in decoders) assertTrue("$d is not on the LGPL list", d in lgplDecoders)
    }

    @Test
    fun noGplOrNonfreeConfigureFlags() {
        assertFalse(Regex("""^\s*[^#\n]*--enable-gpl""", RegexOption.MULTILINE).containsMatchIn(workflow))
        assertFalse(Regex("""^\s*[^#\n]*--enable-nonfree""", RegexOption.MULTILINE).containsMatchIn(workflow))
    }

    @Test
    fun theWorkflowChecksTheGeneratedConfig() {
        assertTrue("#define \$flag 0" in workflow || "CONFIG_GPL" in workflow)
        assertTrue("CONFIG_NONFREE" in workflow)
    }
}
