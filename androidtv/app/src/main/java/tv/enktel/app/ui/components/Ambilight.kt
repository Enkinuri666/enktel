package tv.enktel.app.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import tv.enktel.app.ui.theme.EnktelBlue
import androidx.compose.ui.platform.LocalContext
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The dominant colour of an image, animated, for tinting UI around it.
 *
 * Pulled out of [AmbilightGlow] because the glow is no longer the only thing
 * that wants it: the VOD player's glass panels take an accent wash from the
 * film's poster, which is the closest thing to vibrancy available when the
 * backdrop is a video surface that cannot be sampled (see `Glass.kt`).
 *
 * Costs no extra fetch — it reads the poster out of the shared Coil cache,
 * where whichever rail or details screen sent the viewer here has already put
 * it — and decodes at 120 px, which is far more palette signal than needed.
 *
 * Returns [fallback] for a blank URL, and holds the last good colour if
 * extraction fails, so a dead poster URL never snaps the UI to black.
 */
@Composable
fun rememberDominantColor(
    imageUrl: String?,
    fallback: Color = EnktelBlue,
    animationMs: Int = 700,
): Color {
    val ctx = LocalContext.current
    var target by remember { mutableStateOf(fallback) }
    LaunchedEffect(imageUrl) {
        if (imageUrl.isNullOrBlank()) {
            target = fallback
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.IO) {
            try {
                // The shared loader, not a fresh one: it is the only loader
                // configured with the app's OkHttp client (see EnktelApp),
                // and it already holds the poster in cache from whatever
                // rail is on screen, so this costs no second fetch.
                val loader = SingletonImageLoader.get(ctx)
                val req = ImageRequest.Builder(ctx)
                    .data(imageUrl)
                    .allowHardware(false)
                    .size(120) // small — we only need palette signal
                    .build()
                val result = loader.execute(req)
                if (result !is SuccessResult) return@withContext null
                // Coil 3 hands back its own Image rather than a Drawable, so
                // the old BitmapDrawable cast has nothing to match on — it
                // would compile away to null and leave the glow permanently
                // on the fallback blue. toBitmap() is the supported bridge.
                val bitmap = result.image.toBitmap()
                val palette = Palette.from(bitmap).clearFilters().maximumColorCount(16).generate()
                val rgb = palette.vibrantSwatch?.rgb
                    ?: palette.dominantSwatch?.rgb
                    ?: palette.mutedSwatch?.rgb
                rgb?.let { Color(it) }
            } catch (_: Throwable) { null }
        }
        if (extracted != null) target = extracted
    }
    val animated by animateColorAsState(
        target,
        animationSpec = tween(animationMs),
        label = "dominantColor",
    )
    return animated
}

/**
 * "Ambilight" style ambient glow that bleeds the dominant colour of an
 * asset's poster / logo behind whatever UI sits on top of it — the same
 * living-room effect as a Philips Ambilight TV, translated to the app.
 *
 * The dominant colour is extracted from the currently-focused asset's
 * artwork using AndroidX Palette on a background thread.  It then
 * animates via [animateColorAsState] so switching between rails or
 * highlighting a new hero produces a smooth cinematic wash rather than
 * a hard cut.  Renders as a large radial gradient at the top of the
 * screen with a soft falloff into the app's dark background.
 *
 * Behaviour:
 *  - null / blank [imageUrl] falls back to the app's brand-blue accent.
 *  - Palette extraction failures fall back to the current colour, so an
 *    unreachable poster URL never leaves the glow at plain black.
 *  - The composable itself is a positioned Box you can overlay on top
 *    of the actual UI (place it below the content in Z order).
 */
@Composable
fun AmbilightGlow(
    imageUrl: String?,
    modifier: Modifier = Modifier,
    fallback: Color = EnktelBlue,
) {
    val animated = rememberDominantColor(imageUrl, fallback)
    // Broadcast keeps the page near-black: the glow comes from a poster or
    // not at all, never from the accent standing in for a missing one.
    if (tv.enktel.app.ui.theme.EnktelSolid && imageUrl.isNullOrBlank()) return
    Box(
        modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(
                        animated.copy(alpha = 0.32f),
                        animated.copy(alpha = 0.08f),
                        Color.Transparent,
                    ),
                    radius = 1600f,
                )
            )
    )
}
