package tv.enktel.app.ui.pair

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.data.pair.LoginHandoff
import tv.enktel.app.data.pair.LoginHandoffClient
import tv.enktel.app.ui.components.ButtonKind
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelOk
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelType

/**
 * Point the phone at a television and send it the sign-in already on here.
 *
 * The other direction of [tv.enktel.app.ui.screens.PhoneSignInScreen]: that
 * screen expects a browser and a keyboard, this one expects nothing of the
 * viewer but holding the phone up. It posts to the television's own handoff
 * page, so the box applies exactly the rules it applies to typing.
 *
 * Mobile only — the television flavour has a stub [QrScanner] that says so,
 * because a set-top box has no camera.
 */
@Composable
fun PushToTvScreen(graph: AppGraph, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }
    var fault by remember { mutableStateOf("") }
    var sent by remember { mutableStateOf(false) }
    /** Set the moment a code is read, so the camera is torn down at once. */
    var scanning by remember { mutableStateOf(true) }

    fun handle(text: String) {
        if (!scanning) return
        val target = LoginHandoff.parseScanned(text)
        if (target == null) {
            // Not ours. Keep the camera running: the viewer has very likely
            // just caught something else in frame.
            fault = "That is not an EnkTel sign-in code."
            return
        }
        scanning = false
        fault = ""
        status = "Sending to your television…"
        scope.launch {
            val profile = graph.playlists.activeProfile()
            if (profile == null) {
                status = ""
                fault = "Sign in on this phone first, then send it to the television."
                return@launch
            }
            when (val result = LoginHandoffClient.send(graph.http, target, profile)) {
                is LoginHandoffClient.Result.Sent -> {
                    status = ""
                    sent = true
                }
                is LoginHandoffClient.Result.Refused -> {
                    status = ""
                    fault = result.reason
                }
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (scanning) {
            QrScanner(onCode = { handle(it) }, onFailure = { fault = it })
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Bottom,
        ) {
            Text(
                if (sent) "Sent" else "Scan the code on your television",
                style = EnktelType.headline,
                color = EnktelText,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                if (sent) {
                    "Your television is signing in now. You can put the phone down."
                } else {
                    "Open EnkTel on the television and choose “Sign in with your phone”."
                },
                style = EnktelType.body,
                color = if (sent) EnktelOk else EnktelTextDim,
                textAlign = TextAlign.Center,
            )
            if (status.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(status, style = EnktelType.body, color = EnktelTextDim)
            }
            if (fault.isNotBlank()) {
                Spacer(Modifier.height(12.dp))
                Text(fault, style = EnktelType.body, color = EnktelLive, textAlign = TextAlign.Center)
            }
            Spacer(Modifier.height(20.dp))
            FocusButton(
                if (sent) "Done" else "Cancel",
                kind = if (sent) ButtonKind.Primary else ButtonKind.Ghost,
                onClick = onClose,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
