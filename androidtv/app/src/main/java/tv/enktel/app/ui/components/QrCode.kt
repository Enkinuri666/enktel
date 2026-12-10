package tv.enktel.app.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

/**
 * Encode [text] as a QR code bitmap, or null when it will not encode.
 *
 * One module per pixel: the bitmap comes out tiny (around 33×33 for a URL
 * this length) and is scaled up at draw time with [androidx.compose.ui.graphics.FilterQuality.None],
 * which keeps the edges hard. Generating it at the final pixel size instead
 * would mean a megabyte-scale bitmap for no gain in readability, and
 * television decoders care about crisp edges rather than resolution.
 *
 * Error correction is left at the library's default M (about 15%). A phone
 * camera a metre from a television screen is not a hard read, and a higher
 * level only makes the code denser, which is the thing that actually hurts.
 */
fun qrBitmap(text: String, quietModules: Int = 2): ImageBitmap? = runCatching {
    if (text.isBlank()) return null
    val hints = mapOf(
        EncodeHintType.CHARACTER_SET to "UTF-8",
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        // ZXing's own margin is in modules and it pads to the requested
        // pixel size; asking for the matrix at its natural size and adding
        // the quiet zone here keeps every module exactly one pixel.
        EncodeHintType.MARGIN to quietModules,
    )
    val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, hints)
    val w = matrix.width
    val h = matrix.height
    if (w <= 0 || h <= 0) return null
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) {
            pixels[row + x] = if (matrix[x, y]) BLACK else WHITE
        }
    }
    android.graphics.Bitmap.createBitmap(pixels, w, h, android.graphics.Bitmap.Config.ARGB_8888)
        .asImageBitmap()
}.getOrNull()

/**
 * Draw a QR code for [text] at [size], on the white card a camera needs.
 *
 * The white plate is not decoration. A dark QR code on EnkTel's dark
 * background is a code with no contrast and no quiet zone, and phone cameras
 * simply do not see it.
 */
@Composable
fun QrCode(
    text: String,
    modifier: Modifier = Modifier,
    size: Dp = 220.dp,
) {
    val bitmap = remember(text) { qrBitmap(text) } ?: return
    Box(
        modifier = modifier
            .size(size)
            .background(Color.White, RoundedCornerShape(12.dp))
            .padding(10.dp),
    ) {
        Image(
            bitmap = bitmap,
            contentDescription = null,
            modifier = Modifier.size(size - 20.dp),
            contentScale = ContentScale.Fit,
            filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
        )
    }
}

private const val BLACK = 0xFF000000.toInt()
private const val WHITE = 0xFFFFFFFF.toInt()
