package tv.enktel.app.ui.pair

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.viewinterop.AndroidView
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Show the camera and call [onCode] once, with the first QR code it reads.
 *
 * ## Why zxing by hand rather than ML Kit
 *
 * ML Kit's barcode scanner is the usual answer and is better at odd angles,
 * but it arrives through Play Services, which is exactly what is missing on
 * the devices this app cares most about. Reading one QR code held in front of
 * a phone is the easy end of the problem, and [QRCodeReader] against the
 * camera's own luminance plane does it with no dependency at all beyond the
 * encoder already linked in for drawing codes on the television.
 *
 * Decoding runs on a single background thread, one frame at a time: frames
 * that arrive while one is being read are dropped by
 * [ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST] rather than queued, which is what
 * keeps the preview smooth.
 */
@Composable
fun QrScanner(
    onCode: (String) -> Unit,
    onFailure: (String) -> Unit,
) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var granted by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var asked by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { ok ->
        granted = ok
        if (!ok) onFailure("EnkTel needs the camera to read the code on your television.")
    }

    LaunchedEffect(granted) {
        if (!granted && !asked) {
            asked = true
            ask.launch(Manifest.permission.CAMERA)
        }
    }

    if (!granted) return

    // One decode at a time, and one result ever: a QR code sits in frame for
    // many frames, and firing onCode for each of them would push the same
    // screen a dozen times.
    val executor = remember { Executors.newSingleThreadExecutor() }
    val done = remember { AtomicBoolean(false) }
    val reader = remember { QRCodeReader() }

    DisposableEffect(Unit) {
        onDispose { executor.shutdownNow() }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                val view = PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                }
                val future = ProcessCameraProvider.getInstance(ctx)
                future.addListener({
                    runCatching {
                        val provider = future.get()
                        val preview = Preview.Builder().build().also {
                            it.surfaceProvider = view.surfaceProvider
                        }
                        val analysis = ImageAnalysis.Builder()
                            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                            .build()
                        analysis.setAnalyzer(executor) { frame ->
                            val text = decode(reader, frame)
                            frame.close()
                            if (text != null && done.compareAndSet(false, true)) {
                                view.post { onCode(text) }
                            }
                        }
                        provider.unbindAll()
                        provider.bindToLifecycle(
                            owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis,
                        )
                    }.onFailure {
                        onFailure("The camera would not start: ${it.message}")
                    }
                }, ContextCompat.getMainExecutor(ctx))
                view
            },
        )
    }
}

/**
 * Read one frame, or null when it holds no code.
 *
 * Only the Y plane is touched. A QR code is black and white, so colour is
 * dead weight, and the luminance plane is the one plane every camera on
 * Android gives in the same layout.
 */
private fun decode(reader: QRCodeReader, frame: ImageProxy): String? = runCatching {
    val plane = frame.planes.firstOrNull() ?: return null
    val buffer = plane.buffer
    val bytes = ByteArray(buffer.remaining())
    buffer.get(bytes)
    val rowStride = plane.rowStride
    val width = frame.width
    val height = frame.height
    // rowStride can exceed width — the plane is padded — and
    // PlanarYUVLuminanceSource is told so rather than the rows being copied.
    val source = PlanarYUVLuminanceSource(
        bytes, rowStride, height, 0, 0, width.coerceAtMost(rowStride), height, false,
    )
    val hints = mapOf(DecodeHintType.TRY_HARDER to true)
    reader.reset()
    reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
}.getOrNull()
