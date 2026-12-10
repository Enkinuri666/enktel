package tv.enktel.app.ui.pair

import androidx.compose.runtime.Composable

/**
 * The television's half of the scanner: there isn't one.
 *
 * A set-top box has no camera, and the CameraX libraries are only on the
 * mobile flavour's classpath, so this stub stands in their place. It exists
 * so that shared code can call [QrScanner] without a flavour check at every
 * call site; the one screen that reaches it is itself mobile-only.
 *
 * The mobile implementation is at
 * `app/src/mobile/java/tv/enktel/app/ui/pair/QrScanner.kt`.
 */
@Composable
fun QrScanner(
    onCode: (String) -> Unit,
    onFailure: (String) -> Unit,
) {
    onFailure("This device has no camera.")
}
