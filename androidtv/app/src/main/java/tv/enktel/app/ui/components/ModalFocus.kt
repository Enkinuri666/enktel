package tv.enktel.app.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.focusGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import kotlinx.coroutines.delay

/**
 * What every in-screen dialog needs to behave like a dialog on a remote.
 *
 * The app draws its dialogs as a dimmed Box over the screen rather than in a
 * window of their own, which keeps them in the theme but left them with none
 * of a window's manners: focus stayed on the control underneath, so the D-pad
 * wandered into the poster grid behind the scrim and OK could open something
 * else entirely, and Back closed the whole screen instead of the dialog.
 *
 * Call it once inside the dialog. It closes the dialog on Back, and on a TV
 * returns a [FocusRequester] to put on the control that should take focus
 * first (it is claimed over a few frames, as a low-end stick may not have
 * placed it yet). On a phone nothing is focused on open, so a PIN field does
 * not raise the keyboard by itself.
 */
@Composable
fun rememberModalFocus(onDismiss: () -> Unit): FocusRequester {
    BackHandler(onBack = onDismiss)
    val first = remember { FocusRequester() }
    val isMobile = tv.enktel.app.BuildConfig.FLAVOR == "mobile"
    LaunchedEffect(first) {
        if (isMobile) return@LaunchedEffect
        repeat(30) {
            if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect
            delay(50)
        }
    }
    return first
}

/**
 * Keeps the D-pad inside the dialog card: a move that would leave it is
 * refused rather than landing on the screen behind the scrim.
 */
fun Modifier.modalFocusTrap(): Modifier =
    this.focusProperties { onExit = { cancelFocusChange() } }.focusGroup()
