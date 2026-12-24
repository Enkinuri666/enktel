package tv.enktel.app.ui.screens

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.enktel.app.AppGraph
import tv.enktel.app.R
import tv.enktel.app.data.repo.DefaultLine
import tv.enktel.app.data.repo.SetupLink
import tv.enktel.app.data.repo.SetupLink.Setup
import tv.enktel.app.i18n.LocalStrings
import tv.enktel.app.i18n.Strings
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import tv.enktel.app.ui.components.AuthBackdrop
import tv.enktel.app.ui.components.ButtonKind
import tv.enktel.app.ui.components.FocusButton
import tv.enktel.app.ui.components.TvTextField
import tv.enktel.app.ui.theme.EnktelLive
import tv.enktel.app.ui.theme.EnktelText
import tv.enktel.app.ui.theme.EnktelTextDim
import tv.enktel.app.ui.theme.EnktelTextFaint
import tv.enktel.app.ui.theme.EnktelType

/**
 * First run: sign in.
 *
 * ## Two rewrites, and why this is the shape it settled on
 *
 * It began as six questions — Xtream Codes or M3U Playlist, a playlist name,
 * a server URL "(http://host:port)", a username, a password, and a
 * film-library M3U — with a protocol question first. People could not get
 * past it.
 *
 * Then it was one paste box and nothing else, which fixed that but overshot:
 * the two things an EnkTel subscriber is actually handed are a username and a
 * password, and the screen made them paste something to discover that fields
 * for those existed. A box labelled "paste your link" is not where someone
 * holding two words looks.
 *
 * So: the two fields, in front, on a branded screen — with the server already
 * known, because it is the same panel for every subscriber. Someone whose
 * provider sent a link instead opens the one extra line and pastes it there;
 * [SetupLink] reads the credentials, the host, or both out of whatever lands.
 *
 * The film-library M3U lives in Settings, where a second playlist belongs.
 */
@Composable
fun OnboardingScreen(graph: AppGraph, onDone: () -> Unit) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var pasted by remember { mutableStateOf("") }
    /** The link/server row, opened by anyone not on the default panel. */
    var showLink by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf("") }
    // Broadcast on a television opens on the phone code, not the form. A
    // remote has no keyboard, and the code is the quicker road for nearly
    // everyone; the form is one press away underneath it. Phones, and every
    // other look, still open on the form.
    val qrFirst = tv.enktel.app.BuildConfig.FLAVOR != "mobile" &&
        tv.enktel.app.ui.theme.EnktelSolid
    /** Handed over to the phone instead of typed here. */
    var usePhone by remember { mutableStateOf(qrFirst) }
    val scope = rememberCoroutineScope()
    val t = LocalStrings.current

    // On the typed form, Back returns to the phone code it came from rather
    // than closing the app on a first run.
    androidx.activity.compose.BackHandler(enabled = qrFirst && !usePhone) { usePhone = true }
    if (usePhone) {
        PhoneSignInScreen(graph, onDone = onDone, onUseRemote = { usePhone = false })
        return
    }

    fun connect() {
        if (busy) return
        error = ""
        val setup = SetupLink.parse(pasted, username, password)
        when (setup) {
            is Setup.Unrecognised -> {
                // With the fields in front, the common failure is an empty
                // one rather than an unreadable paste — so say that, and only
                // fall back to the parser's wording when something was
                // actually typed.
                error = if (username.isBlank() || password.isBlank()) {
                    t.errNeedCredentials
                } else {
                    // The parser's own wording, which is English only: it
                    // names the shape of what was pasted, and there is no
                    // sentence to translate until it does.
                    setup.reason
                }
                return
            }
            is Setup.NeedsCredentials -> {
                error = t.errAlmostThere
                return
            }
            else -> Unit
        }
        busy = true
        progress = t.signingIn
        scope.launch {
            when (val outcome = adoptSetup(graph, setup, t) { progress = it }) {
                is Adopt.Ok -> {
                    // A warning, not a refusal: the account is in, the
                    // playlist did not load, and the viewer gets both facts.
                    outcome.warning?.let { error = it }
                    busy = false
                    progress = ""
                    onDone()
                }
                is Adopt.Failed -> {
                    busy = false
                    progress = ""
                    error = outcome.message
                }
            }
        }
    }

    val shape = tv.enktel.app.ui.components.rememberScreenShape()
    // A television is 540 dp tall. The full-size logo, two fields, two
    // buttons and three lines of small print come to more than that, so the
    // page scrolled on the one device with nothing to scroll it with and the
    // last line sat under the bottom edge.
    val roomy = shape.heightDp >= 700

    AuthBackdrop {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                // widthIn, not width: a fixed 560dp column on a 411dp handset
                // overflows by 149dp, and the first casualty is the fields.
                Modifier
                    .widthIn(max = 440.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 24.dp, vertical = if (roomy) 32.dp else 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    painter = painterResource(R.drawable.logo_full),
                    contentDescription = "EnkTel IPTV",
                    // Smaller under Broadcast: the fields are the point of
                    // this page, and the logo was the biggest thing on it.
                    modifier = Modifier.width(
                        when {
                            tv.enktel.app.ui.theme.EnktelSolid -> if (roomy) 200.dp else 160.dp
                            roomy -> 300.dp
                            else -> 220.dp
                        },
                    ),
                )
                Spacer(Modifier.height(if (roomy) 24.dp else 12.dp))

                Text(
                    t.signInTitle,
                    style = EnktelType.headline,
                    color = EnktelText,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    t.signInLede,
                    style = EnktelType.body,
                    color = EnktelTextDim,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(if (roomy) 24.dp else 14.dp))

                TvTextField(
                    username, { username = it }, t.username,
                    leadingIcon = Icons.Rounded.Person, labelAbove = true,
                )
                Spacer(Modifier.height(12.dp))
                TvTextField(
                    password, { password = it }, t.password,
                    password = true, leadingIcon = Icons.Rounded.Lock, labelAbove = true,
                )

                if (showLink) {
                    Spacer(Modifier.height(12.dp))
                    TvTextField(
                        pasted, { pasted = it }, t.serverOrLink,
                        leadingIcon = Icons.Rounded.Link,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        t.serverOrLinkHelp,
                        style = EnktelType.caption,
                        color = EnktelTextDim,
                        textAlign = TextAlign.Center,
                    )
                }

                if (error.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(error, style = EnktelType.body, color = EnktelLive, textAlign = TextAlign.Center)
                }
                if (progress.isNotBlank()) {
                    Spacer(Modifier.height(12.dp))
                    Text(progress, style = EnktelType.body, color = EnktelTextDim)
                }

                // The thing this screen is for, as wide as the fields it
                // submits. It was a small tinted button under a larger plain
                // one, so the eye went to "Different provider" first.
                Spacer(Modifier.height(18.dp))
                FocusButton(
                    if (busy) t.working else t.signIn,
                    kind = ButtonKind.Primary,
                    onClick = { connect() },
                    modifier = Modifier.fillMaxWidth(),
                )

                // Offered as plainly as signing in, not tucked away: on a
                // remote with no keyboard this is the faster road, and the
                // viewer cannot know that until it is in front of them.
                Spacer(Modifier.height(8.dp))
                FocusButton(
                    t.phoneSignIn,
                    kind = ButtonKind.Tonal,
                    onClick = { usePhone = true },
                    modifier = Modifier.fillMaxWidth(),
                )

                if (!showLink) {
                    Spacer(Modifier.height(8.dp))
                    FocusButton(
                        t.differentProvider,
                        kind = ButtonKind.Ghost,
                        onClick = { showLink = true },
                    )
                    // Stated rather than hidden: someone whose provider is not
                    // ours needs to know the app has assumed one, and this is
                    // the only place that assumption is visible.
                    Text(
                        t.connectingTo.format(
                            DefaultLine.server.removePrefix("https://").removePrefix("http://"),
                        ),
                        style = EnktelType.caption,
                        color = EnktelTextFaint,
                    )
                }

                Spacer(Modifier.height(if (roomy) 24.dp else 12.dp))
                // For the viewer who has the app and no line yet. Text
                // rather than a button: a television frequently has no
                // browser, and the address is short enough to type into
                // the phone already in hand.
                Text(
                    t.noAccountYet.format(tv.enktel.app.data.repo.Subscribe.SHORT_TRIAL),
                    style = EnktelType.caption,
                    color = EnktelTextDim,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    t.detailsStayOnDevice,
                    style = EnktelType.caption,
                    color = EnktelTextFaint,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** What [adoptSetup] has to report back. */
internal sealed interface Adopt {
    /** The account is in. [warning] is set when the playlist would not load. */
    data class Ok(val warning: String?) : Adopt

    /** Nothing was added; [message] is ready to put on screen. */
    data class Failed(val message: String) : Adopt
}

/**
 * Add the profile a [Setup] describes, then pull its content and guide.
 *
 * Shared by the two ways into the app — typed on the remote, or handed over
 * by a phone through [tv.enktel.app.data.pair.LoginHandoffServer] — so that
 * the second one cannot drift into behaving differently from the first. The
 * only difference between them is where the three strings came from.
 *
 * [onProgress] is called on the caller's dispatcher with text to show while
 * this runs; an import of a large playlist takes long enough that silence
 * reads as a hang.
 */
internal suspend fun adoptSetup(
    graph: AppGraph,
    setup: Setup,
    t: Strings,
    onProgress: (String) -> Unit,
): Adopt {
    val name = SetupLink.suggestedName(setup)
    onProgress(t.signingIn)
    val result = when (setup) {
        is Setup.Xtream -> graph.playlists.addXtream(name, setup.server, setup.username, setup.password)
        is Setup.M3u -> graph.playlists.addM3u(name, setup.url, "", "")
        // Neither is a complete setup; callers screen for these first, and
        // this is here so the compiler agrees rather than as a path taken.
        is Setup.NeedsCredentials, is Setup.Unrecognised -> return Adopt.Failed(t.errAlmostThere)
    }
    return result.fold(
        onSuccess = { profile ->
            onProgress(t.loadingChannels)
            var warning: String? = null
            runCatching { graph.content.refreshAll(profile) }
                .onFailure { warning = t.errSignedInNoChannels.format(it.message) }
            onProgress(t.loadingGuide)
            runCatching { graph.epg.refresh(profile) }
            graph.playlists.markSynced(profile)
            Adopt.Ok(warning)
        },
        onFailure = { Adopt.Failed(friendly(it.message, t)) },
    )
}

/**
 * Turn a failure into something worth reading.
 *
 * `it.message` used to go straight to the screen, so a mistyped password read
 * "Panel rejected the credentials" and a bad address could produce a
 * `java.net.UnknownHostException`. Neither says what to do next, and the
 * second one is not English. The Windows app's sign-in errors
 * (windows/src/EnkTel.Core/Xtream/XtreamClient.cs) say the same things.
 */
internal fun friendly(message: String?, t: Strings): String {
    val m = message.orEmpty()
    return when {
        m.contains("rejected the credentials", true) -> t.errRejected
        m.contains("UnknownHost", true) || m.contains("Unable to resolve host", true) -> t.errUnknownHost
        m.contains("timeout", true) || m.contains("timed out", true) -> t.errTimeout
        m.contains("CertPath", true) || m.contains("SSL", true) || m.contains("trust anchor", true) ->
            t.errCertificate
        m.isBlank() -> t.errGeneric
        // Matched nothing: this is an exception's own text, which is English
        // whatever the app is set to. Better an untranslated sentence that
        // names the fault than a translated one that guesses at it.
        else -> m
    }
}
