package tv.enktel.app.data.pair

import android.util.Log
import java.io.BufferedOutputStream
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.URLDecoder
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * A short-lived HTTP server that lets a phone type the sign-in details.
 *
 * The television shows a QR code; the phone's camera opens
 * `http://<tv-ip>:<port>/p/<token>` in its browser; the browser shows a form
 * with a real keyboard behind it. Nothing is installed and nothing leaves the
 * local network — the details go straight from the phone to the box the
 * viewer is sitting in front of.
 *
 * Written on [ServerSocket] for the same reason [tv.enktel.app.data.share.LanShareServer]
 * is: two routes and one form, against a listener that is open for ten
 * minutes in someone's home. A general-purpose server would be far more
 * surface than this needs.
 *
 * The token in the path is the whole of the authorisation. It is 128 bits of
 * [java.security.SecureRandom], it is minted per run, it dies with the
 * session, and the server stops accepting any after
 * [MAX_WRONG_TOKENS] wrong ones — so the only practical way to reach the form
 * is to have seen the QR code on the screen.
 */
class LoginHandoffServer {

    /** What the television needs to draw on screen. */
    data class Started(
        val ip: String,
        val port: Int,
        val token: String,
        /**
         * The six digits a viewer types after reaching the address by hand.
         *
         * The QR code carries the token and needs no PIN. This is for the
         * viewer who reads the address off the screen instead — which the
         * screen invites them to do, and which returned "Nothing here" until
         * this existed, because a typed address reaches `/` and `/` carries
         * no token.
         */
        val pin: String,
        val startedAt: Long,
    ) {
        /** The URL encoded into the QR code. */
        val qr: String get() = LoginHandoff.qrPayload(ip, port, token)

        /** The address a viewer can read off the screen and type by hand. */
        val human: String get() = LoginHandoff.humanUrl(ip, port)
    }

    private var socket: ServerSocket? = null
    private var pool: ExecutorService? = null

    @Volatile private var token: String = ""

    /** Stands in for the token when the address was typed rather than scanned. */
    @Volatile private var pin: String = ""

    /** Handed out once a PIN has been accepted, so the form can post back. */
    @Volatile private var session: String = ""

    @Volatile private var onSubmit: ((LoginHandoff.Submission) -> LoginHandoff.Outcome)? = null
    @Volatile private var deviceName: String = "EnkTel"

    private val wrongTokens = AtomicInteger(0)
    private val wrongPins = AtomicInteger(0)
    @Volatile private var lockedOut = false

    val running: Boolean get() = socket?.isClosed == false

    /**
     * Bind and begin serving. Returns null when no port could be had.
     *
     * [onSubmit] runs on a server thread, so it must not block for long; it
     * returns what the phone is told. It is called at most once per accepted
     * submission and may be called again if the viewer corrects a mistake.
     */
    fun start(
        ip: String,
        port: Int = LoginHandoff.DEFAULT_PORT,
        deviceName: String = "EnkTel",
        nowMs: Long = System.currentTimeMillis(),
        onSubmit: (LoginHandoff.Submission) -> LoginHandoff.Outcome,
    ): Started? {
        stop()
        this.onSubmit = onSubmit
        this.deviceName = deviceName.ifBlank { "EnkTel" }
        token = LoginHandoff.newToken()
        pin = LoginHandoff.newPin()
        session = LoginHandoff.newToken()
        wrongTokens.set(0)
        wrongPins.set(0)
        lockedOut = false

        // Preferred port, then whatever the OS will give us: another copy of
        // the app on the same box must not turn this into "could not start".
        val s = bind(port) ?: bind(0) ?: return null
        socket = s
        pool = Executors.newFixedThreadPool(2)
        val actualPort = s.localPort
        thread(name = "login-handoff-accept", isDaemon = true) {
            while (!s.isClosed) {
                val client = try { s.accept() } catch (_: Throwable) { break }
                try {
                    pool?.execute { handle(client) } ?: runCatching { client.close() }
                } catch (_: Throwable) {
                    runCatching { client.close() }
                }
            }
        }
        return Started(ip, actualPort, token, pin, nowMs)
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
        runCatching { pool?.shutdownNow() }
        pool = null
        // Cleared so a stopped server cannot be talked to by a request that
        // was already in flight.
        token = ""
        pin = ""
        session = ""
        onSubmit = null
    }

    private fun bind(port: Int): ServerSocket? = try {
        ServerSocket().apply {
            reuseAddress = true
            bind(InetSocketAddress(port), 8)
        }
    } catch (_: Throwable) {
        null
    }

    // ── requests ───────────────────────────────────────────────────────

    private fun handle(client: java.net.Socket) {
        client.use {
            runCatching {
                it.soTimeout = 15_000
                val input = it.getInputStream()
                val out = BufferedOutputStream(it.getOutputStream())
                val request = readLine(input) ?: return@runCatching
                val parts = request.split(' ')
                if (parts.size < 2) return@runCatching
                val method = parts[0]
                val path = parts[1].substringBefore('?')

                var length = 0
                var cookie = ""
                while (true) {
                    val header = readLine(input) ?: break
                    if (header.isEmpty()) break
                    when {
                        header.startsWith("Content-Length:", ignoreCase = true) ->
                            length = header.substringAfter(':').trim().toIntOrNull() ?: 0
                        header.startsWith("Cookie:", ignoreCase = true) ->
                            cookie = header.substringAfter(':').trim()
                    }
                }

                if (lockedOut) {
                    send(out, 403, "Forbidden", page("Closed", CLOSED_BODY))
                    return@runCatching
                }
                if (token.isBlank()) {
                    send(out, 404, "Not Found", page("Closed", EXPIRED_BODY))
                    return@runCatching
                }

                // Two ways to be let in: the token in the path, which only the QR
                // code carries, or a cookie this server handed out after the PIN.
                val offered = LoginHandoff.tokenInPath(path)
                if (offered != null && !LoginHandoff.tokenMatches(token, offered)) {
                    if (wrongTokens.incrementAndGet() >= MAX_WRONG_TOKENS) lockedOut = true
                    send(out, 403, "Forbidden", page("Not found", "<p>That link is not valid.</p>"))
                    return@runCatching
                }
                val byToken = offered != null
                val byCookie = LoginHandoff.tokenMatches(session, cookieValue(cookie))
                val authorised = byToken || byCookie
                // The form posts back to wherever it was served from, so a
                // scanned session stays on its token and a typed one stays on
                // the cookie. Neither has to know about the other.
                val action = if (byToken) path else "/"

                when {
                    // The PIN, from the page a typed address lands on.
                    path == PIN_PATH && method == "POST" -> {
                        val supplied = formValue(readBody(input, length), "pin")
                        if (LoginHandoff.pinMatches(pin, supplied)) {
                            sendRedirect(out, "/", session)
                        } else {
                            if (wrongPins.incrementAndGet() >= MAX_WRONG_PINS) lockedOut = true
                            send(out, 200, "OK", pinPage("That code is not right."))
                        }
                    }

                    // Reached by hand, with nothing to prove it was this
                    // television. Ask for the six digits on the screen.
                    !authorised -> when (method) {
                        "GET", "HEAD" -> send(out, 200, "OK", pinPage(null))
                        else -> send(out, 405, "Method Not Allowed", page("Not allowed", "<p>Nothing here.</p>"))
                    }

                    method == "GET" || method == "HEAD" -> send(
                        out, 200, "OK", formPage(action, null, null),
                        // A scanned arrival gets the cookie too, so that
                        // anything it posts later is authorised without the
                        // token having to survive a redirect.
                        extra = if (byToken) listOf(sessionCookie(session)) else emptyList(),
                    )

                    method == "POST" -> {
                        val body = readBody(input, length)
                        val submission = LoginHandoff.submission(
                            pasted = formValue(body, "pasted"),
                            username = formValue(body, "username"),
                            password = formValue(body, "password"),
                            name = formValue(body, "name"),
                        )
                        if (submission.isEmpty) {
                            send(
                                out, 200, "OK",
                                formPage(action, null, "Fill in the server address, or a username and password."),
                            )
                            return@runCatching
                        }
                        val outcome = runCatching { onSubmit?.invoke(submission) }.getOrNull()
                        when (outcome) {
                            is LoginHandoff.Outcome.Added ->
                                send(out, 200, "OK", donePage(outcome.profileName))
                            is LoginHandoff.Outcome.Rejected ->
                                send(out, 200, "OK", formPage(action, submission, outcome.reason))
                            null ->
                                send(out, 503, "Service Unavailable", page("Closed", STOPPED_BODY))
                        }
                    }

                    else -> send(out, 405, "Method Not Allowed", page("Not allowed", "<p>Nothing here.</p>"))
                }
            }.onFailure { Log.d(TAG, "handoff request failed: ${it.message}") }
        }
    }

    /** The pairing cookie's value out of a `Cookie:` header, or blank. */
    private fun cookieValue(header: String): String =
        header.split(';')
            .map { it.trim() }
            .firstOrNull { it.startsWith("$COOKIE=") }
            ?.substringAfter('=')
            .orEmpty()

    private fun sessionCookie(value: String) =
        // HttpOnly so no script can read it; SameSite=Strict so another page
        // cannot make the browser use it.
        "Set-Cookie: $COOKIE=$value; Path=/; HttpOnly; SameSite=Strict"

    // ── plumbing ───────────────────────────────────────────────────────

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().removeSuffix("\r")
            if (sb.length > 8192) return null
            sb.append(c.toChar())
        }
    }

    private fun readBody(input: InputStream, length: Int): String {
        if (length <= 0 || length > 8192) return ""
        val buf = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(buf, read, length - read)
            if (n <= 0) break
            read += n
        }
        return String(buf, 0, read)
    }

    private fun formValue(body: String, key: String): String =
        body.split('&')
            .firstOrNull { it.substringBefore('=') == key }
            ?.substringAfter('=', "")
            ?.replace('+', ' ')
            ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
            .orEmpty()

    private fun sendHead(
        out: BufferedOutputStream,
        code: Int,
        reason: String,
        contentLength: Long,
        extra: List<String> = emptyList(),
    ) {
        val head = buildString {
            append("HTTP/1.1 $code $reason\r\n")
            append("Content-Type: text/html; charset=utf-8\r\n")
            append("Content-Length: $contentLength\r\n")
            append("Connection: close\r\n")
            // Credentials pass through this page; none of it should ever be
            // framed, sniffed, cached or sent anywhere by a referer header.
            append("X-Content-Type-Options: nosniff\r\n")
            append("X-Frame-Options: DENY\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            append("Cache-Control: no-store\r\n")
            extra.forEach { append(it).append("\r\n") }
            append("\r\n")
        }
        out.write(head.toByteArray())
    }

    private fun send(
        out: BufferedOutputStream,
        code: Int,
        reason: String,
        html: String,
        extra: List<String> = emptyList(),
    ) {
        val body = html.toByteArray()
        sendHead(out, code, reason, body.size.toLong(), extra)
        out.write(body)
        out.flush()
    }

    /**
     * Send the browser back to `/` holding the pairing cookie.
     *
     * A redirect rather than the form in the PIN response, so that a reload
     * of the page does not re-post the PIN — and so the address bar stops
     * showing a URL that was only ever good once.
     */
    private fun sendRedirect(out: BufferedOutputStream, location: String, value: String) {
        sendHead(
            out, 303, "See Other", 0,
            listOf("Location: $location", sessionCookie(value)),
        )
        out.flush()
    }

    // ── pages ──────────────────────────────────────────────────────────

    private fun escape(s: String) = s
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        .replace("\"", "&quot;").replace("'", "&#39;")

    private fun page(title: String, inner: String) = """
        <!doctype html><html lang="en"><head>
        <meta charset="utf-8">
        <meta name="viewport" content="width=device-width, initial-scale=1">
        <meta name="referrer" content="no-referrer">
        <title>${escape(title)} &middot; ${escape(deviceName)}</title>
        <style>
        :root { color-scheme: dark; }
        body { margin:0; padding:24px 18px 48px; background:#0b1016; color:#e8eef6;
               font:16px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif; }
        .wrap { max-width:420px; margin:0 auto; }
        h1 { font-size:22px; margin:0 0 4px; }
        p.sub { color:#8da2b8; margin:0 0 24px; }
        label { display:block; font-size:13px; color:#8da2b8; margin:16px 0 6px; }
        input { width:100%; box-sizing:border-box; padding:13px 12px; font-size:17px;
                border-radius:10px; border:1px solid #27394d; background:#121a24; color:#e8eef6; }
        input:focus { outline:2px solid #4c8dff; outline-offset:1px; border-color:#4c8dff; }
        button { width:100%; margin-top:24px; padding:15px; font-size:17px; font-weight:600;
                 border:0; border-radius:10px; background:#4c8dff; color:#050a12; }
        .err { background:#3a1b22; border:1px solid #7a2b38; color:#ffc7cf;
               padding:12px 14px; border-radius:10px; margin:0 0 8px; }
        .ok { font-size:40px; margin:0 0 8px; }
        .hint { color:#64788e; font-size:13px; margin-top:20px; }
        </style></head><body><div class="wrap">$inner</div></body></html>
    """.trimIndent()

    private fun formPage(
        action: String,
        prior: LoginHandoff.Submission?,
        error: String?,
    ): String {
        val problem = error?.let { "<p class=\"err\">${escape(it)}</p>" }.orEmpty()
        return page(
            "Sign in",
            """
            <h1>Sign in to ${escape(deviceName)}</h1>
            <p class="sub">Type it here and it goes straight to your television.</p>
            $problem
            <form method="post" action="${escape(action)}" autocomplete="off">
              <label for="pasted">Server address, or playlist URL</label>
              <input id="pasted" name="pasted" type="url" inputmode="url"
                     spellcheck="false" autocapitalize="off"
                     placeholder="http://example.com:8080"
                     value="${escape(prior?.pasted.orEmpty())}">
              <label for="username">Username</label>
              <input id="username" name="username" type="text"
                     spellcheck="false" autocapitalize="off" autocomplete="off"
                     value="${escape(prior?.username.orEmpty())}">
              <label for="password">Password</label>
              <input id="password" name="password" type="password"
                     spellcheck="false" autocapitalize="off" autocomplete="off"
                     value="${escape(prior?.password.orEmpty())}">
              <label for="name">Name for this playlist (optional)</label>
              <input id="name" name="name" type="text"
                     value="${escape(prior?.name.orEmpty())}">
              <button type="submit">Send to television</button>
            </form>
            <p class="hint">A full URL with the username and password already in
            it works too &mdash; paste it into the first box and leave the rest
            empty. This page closes by itself after
            ${LoginHandoff.SESSION_MINUTES} minutes.</p>
            """.trimIndent(),
        )
    }

    /**
     * What a typed address lands on: a box for the six digits on the screen.
     *
     * The address alone proves only that the browser is on the same network,
     * which is exactly what the token exists to be stronger than. The PIN is
     * on the television, so typing it proves the same thing the camera would
     * have: that whoever is asking can see the screen.
     */
    private fun pinPage(error: String?): String {
        val problem = error?.let { "<p class=\"err\">${escape(it)}</p>" }.orEmpty()
        return page(
            "Sign in",
            """
            <h1>Sign in to ${escape(deviceName)}</h1>
            <p class="sub">Enter the six digits shown on your television.</p>
            $problem
            <form method="post" action="$PIN_PATH" autocomplete="off">
              <label for="pin">Code</label>
              <input id="pin" name="pin" type="text" inputmode="numeric"
                     pattern="[0-9]*" autocomplete="one-time-code"
                     maxlength="6" placeholder="000000">
              <button type="submit">Continue</button>
            </form>
            <p class="hint">Scanning the code with your camera skips this
            step. This page closes by itself after
            ${LoginHandoff.SESSION_MINUTES} minutes.</p>
            """.trimIndent(),
        )
    }

    private fun donePage(profileName: String) = page(
        "Done",
        """
        <p class="ok">&#10003;</p>
        <h1>Sent</h1>
        <p class="sub">${escape(profileName)} is loading on your television. You
        can close this page.</p>
        """.trimIndent(),
    )

    companion object {
        private const val TAG = "LoginHandoff"

        /** Where the PIN is posted. Never carries a token, so never confused for one. */
        private const val PIN_PATH = "/pin"

        private const val COOKIE = "enktel_pair"

        private const val CLOSED_BODY =
            "<p>This sign-in is closed. Start it again on the television.</p>"
        private const val EXPIRED_BODY = "<p>This sign-in has expired.</p>"
        private const val STOPPED_BODY =
            "<p>The television stopped listening. Start the sign-in again there.</p>"

        /**
         * Wrong PINs, counted.
         *
         * Six digits is a million guesses, which a script on the same network
         * could work through. Ten wrong answers and the server stops
         * answering at all; the viewer starts the sign-in again on the
         * television and gets a new one.
         */
        const val MAX_WRONG_PINS = 10

        /**
         * Wrong tokens, counted.
         *
         * The token is far too wide to guess, so anything that gets it wrong
         * more than a handful of times is scanning. Five and the server stops
         * answering at all; the viewer starts the sign-in again on the
         * television and gets a new one.
         */
        const val MAX_WRONG_TOKENS = 5
    }
}
