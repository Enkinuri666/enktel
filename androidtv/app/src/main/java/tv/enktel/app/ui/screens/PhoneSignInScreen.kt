package tv.enktel.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.enktel.app.AppGraph
import tv.enktel.app.data.pair.LoginHandoff
import tv.enktel.app.data.pair.LoginHandoffServer
import tv.enktel.app.data.repo.SetupLink
import tv.enktel.app.data.repo.SetupLink.Setup
import tv.enktel.app.data.share.LanShareFiles
import tv.enktel.app.i18n.LocalStrings
import tv.enktel.app.ui.components.AuthBackdrop
import tv.enktel.app.ui.components.ButtonKind
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.QrCode
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.ui.theme.EnktelType

/**
 * Sign in by scanning a code with a phone.
 *
 * ## Why this screen exists
 *
 * A Fire TV remote has a directional pad and no keyboard. An Xtream username
 * and password are typically a dozen random characters each, and entering
 * them means driving a cursor around an on-screen grid twice — which is the
 * single worst minute of using this app, and the one place a new viewer gives
 * up. A phone has a keyboard, a clipboard, a password manager and a camera.
 *
 * So the television listens on the local network for ten minutes, puts the
 * address in a QR code, and the phone's own browser does the typing. Nothing
 * is installed on the phone, no account is involved, and the credentials go
 * from the phone to this box directly — they never leave the house.
 *
 * ## Why not a code the viewer reads out to a website
 *
 * The usual television pairing flow — a six-character code and a URL on
 * someone's server — needs that server to hold the credentials in the middle,
 * even briefly. For a line someone paid for, with a connection limit that
 * makes it worth stealing, that is a worse trade than asking both devices to
 * be on the same Wi-Fi.
 */
@Composable
fun PhoneSignInScreen(
    graph: AppGraph,
    onDone: () -> Unit,
    onUseRemote: () -> Unit,
) {
    val t = LocalStrings.current
    val scope = rememberCoroutineScope()
    val server = remember { LoginHandoffServer() }

    var started by remember { mutableStateOf<LoginHandoffServer.Started?>(null) }
    var fault by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    var remaining by remember { mutableStateOf(LoginHandoff.SESSION_MINUTES * 60) }
    /**
     * Which code this is. Under Broadcast this screen is the first thing a
     * new television shows, and it can sit there far longer than the ten
     * minutes a code lives, so an expired code is replaced with a fresh one
     * rather than left as an error on the welcome screen.
     */
    var round by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose { server.stop() }
    }

    LaunchedEffect(round) {
        val ip = withContext(Dispatchers.IO) { LanShareFiles.localAddress() }
        if (ip == null) { fault = t.phoneSignInNoNetwork; return@LaunchedEffect }
        val run = withContext(Dispatchers.IO) {
            server.start(ip = ip, deviceName = "EnkTel") { submission ->
                // On a server thread. Everything slow is handed to the
                // screen's own scope, so the phone gets its answer at once
                // rather than holding a socket open through a playlist
                // import.
                val setup = SetupLink.parse(
                    submission.pasted, submission.username, submission.password,
                )
                when (setup) {
                    is Setup.Unrecognised ->
                        LoginHandoff.Outcome.Rejected(setup.reason)
                    is Setup.NeedsCredentials ->
                        LoginHandoff.Outcome.Rejected(ENGLISH_NEED_CREDENTIALS)
                    else -> {
                        scope.launch {
                            when (val outcome = adoptSetup(graph, setup, t) { progress = it }) {
                                is Adopt.Ok -> {
                                    outcome.warning?.let { error = it }
                                    server.stop()
                                    progress = ""
                                    onDone()
                                }
                                is Adopt.Failed -> {
                                    progress = ""
                                    error = outcome.message
                                }
                            }
                        }
                        LoginHandoff.Outcome.Added(SetupLink.suggestedName(setup))
                    }
                }
            }
        }
        if (run == null) { fault = t.phoneSignInNoPort; return@LaunchedEffect }
        started = run
        // The countdown is the honest thing to show: the token really does
        // stop working, and a code that has quietly died looks like a broken
        // camera rather than an expired session.
        while (true) {
            val left = LoginHandoff.secondsLeft(run.startedAt, System.currentTimeMillis())
            remaining = left
            if (left <= 0L) {
                server.stop()
                started = null
                // A sign-in already under way keeps its old ending: nothing
                // new is listening, and the screen says so.
                if (progress.isBlank()) round++ else fault = t.phoneSignInNoPort
                break
            }
            delay(1000)
        }
    }

    AuthBackdrop {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                Modifier
                    .widthIn(max = 480.dp)
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    t.phoneSignIn,
                    style = EnktelType.headline,
                    color = EnktelText,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    t.phoneSignInLede,
                    style = EnktelType.body,
                    color = EnktelTextDim,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(20.dp))

                val run = started
                if (run != null) {
                    QrCode(run.qr, size = 240.dp)
                    Spacer(Modifier.height(16.dp))
                    Text(
                        t.phoneSignInTypeUrl.format(run.human.removePrefix("http://")),
                        style = EnktelType.caption,
                        color = EnktelTextDim,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(2.dp))
                    // Only the typed route needs this, and the viewer who
                    // scanned has already left the screen by the time they
                    // could read it.
                    Text(
                        t.phoneSignInPin.format(run.pin),
                        style = EnktelType.caption,
                        color = EnktelText,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        t.phoneSignInExpires.format(clock(remaining)),
                        style = EnktelType.caption,
                        color = EnktelTextFaint,
                    )
                }

                if (fault.isNotBlank()) {
                    Text(
                        fault,
                        style = EnktelType.body,
                        color = EnktelLive,
                        textAlign = TextAlign.Center,
                    )
                }
                if (progress.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        if (progress == t.signingIn) t.phoneSignInReceived else progress,
                        style = EnktelType.body,
                        color = EnktelTextDim,
                    )
                }
                if (error.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(error, style = EnktelType.body, color = EnktelLive, textAlign = TextAlign.Center)
                }

                Spacer(Modifier.height(24.dp))
                FocusButton(
                    t.phoneSignInBack,
                    // Under Broadcast this screen comes first on a television,
                    // so typing with the remote is the second way in rather
                    // than a way back, and it gets a button that reads as one.
                    kind = if (tv.enktel.app.ui.theme.EnktelSolid) ButtonKind.Tonal else ButtonKind.Ghost,
                    onClick = { server.stop(); onUseRemote() },
                )
                // On a television this is now the first screen a new viewer
                // sees, so the free-trial pointer the form carries is here too.
                Spacer(Modifier.height(16.dp))
                Text(
                    t.noAccountYet.format(tv.enktel.app.data.repo.Subscribe.SHORT_TRIAL),
                    style = EnktelType.caption,
                    color = EnktelTextDim,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** `m:ss`, because "563 seconds" is not a thing anyone reads off a television. */
internal fun clock(seconds: Long): String {
    val s = seconds.coerceAtLeast(0)
    return "${s / 60}:${(s % 60).toString().padStart(2, '0')}"
}

/**
 * Said to the phone when a paste names a server but carries no login.
 *
 * English only, like [SetupLink]'s own refusals: the page the phone sees is
 * built by the server rather than by Compose, and it has no access to the
 * television's chosen language.
 */
private const val ENGLISH_NEED_CREDENTIALS =
    "That address needs a username and password as well."
