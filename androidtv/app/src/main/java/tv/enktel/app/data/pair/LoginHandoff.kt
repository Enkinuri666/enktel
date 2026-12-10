package tv.enktel.app.data.pair

import tv.enktel.app.data.share.LanShare

/**
 * Signing in by scanning a code on the TV, instead of typing on a remote.
 *
 * ### The shape of it
 *
 * Entering an Xtream username and password with a D-pad is miserable — a
 * grid keyboard, one character per four button presses, on strings nobody
 * remembers. So the TV draws a QR code, the phone's camera opens it, and the
 * details are typed on the phone's own keyboard instead.
 *
 * The code points at the TV itself, on the home network: `http://<tv>:<port>
 * /p/<token>`. Nothing is sent anywhere else. The credentials travel one hop
 * across the viewer's own Wi-Fi, which is the same hop the player will use to
 * reach the panel a second later. There is no account, no relay and nothing
 * to breach, which is the whole reason for preferring it to a hosted page.
 *
 * ### What the token is for
 *
 * The QR is on a television, so anyone in the room can read it. That is
 * accepted: they can also read the password over your shoulder. What the
 * token protects against is the rest of the network — a device that never saw
 * the screen cannot guess 128 bits, so it cannot reach the form or post to
 * it. The token therefore has to be unguessable, single-use and short-lived,
 * and it is all three: [SESSION_MINUTES] minutes, and consumed by the
 * submission it carries.
 *
 * This object holds only the parts that can be decided without a socket, so
 * they can be tested without one.
 */
object LoginHandoff {

    /** Port for the sign-in server. One above the file-sharing one. */
    const val DEFAULT_PORT = LanShare.DEFAULT_PORT + 1

    /** How long a code is worth scanning before the TV draws a new one. */
    const val SESSION_MINUTES = 10L

    private const val SESSION_MS = SESSION_MINUTES * 60_000L

    /** A fresh pairing token. 128 bits from [LanShare.newToken]. */
    fun newToken(): String = LanShare.newToken()

    /**
     * Read a scanned string, or null when it is not one of ours.
     *
     * A camera will happily decode the QR code on a parcel, a poster or a
     * Wi-Fi sticker, so the scanned text is checked before anything is sent
     * to it: plain `http`, a host and port, and a `/p/<token>` path. Only the
     * shape is checked here — whether the token is the right one is for the
     * television to say, and it is the only thing that can.
     */
    fun parseScanned(text: String): Scanned? {
        val trimmed = text.trim()
        if (!trimmed.startsWith("http://")) return null
        val rest = trimmed.removePrefix("http://")
        val authority = rest.substringBefore('/')
        val path = "/" + rest.substringAfter('/', "")
        val host = authority.substringBefore(':')
        val port = authority.substringAfter(':', "").toIntOrNull() ?: return null
        if (host.isBlank() || port !in 1..65535) return null
        val token = tokenInPath(path) ?: return null
        return Scanned(host, port, token)
    }

    /** A television waiting to be told, as read off its screen. */
    data class Scanned(val host: String, val port: Int, val token: String) {
        val submitUrl: String get() = "http://$host:$port/p/$token"
    }

    /**
     * Constant-time comparison of a handoff token.
     *
     * The token is the whole of the authorisation, so a comparison that
     * returns early on the first wrong character leaks how much of a guess
     * was right. [LanShare.pinMatches] exists for the same reason.
     */
    fun tokenMatches(expected: String, supplied: String): Boolean {
        if (expected.isEmpty()) return false
        return LanShare.pinMatches(supplied, expected)
    }

    /**
     * A six-digit PIN, for the viewer who types the address instead of
     * scanning it.
     *
     * The address bar can hold a token, but no one is going to type 32 hex
     * characters off a television with a remote in their hand. Six digits
     * they will, and the server only answers ten wrong ones before it gives
     * up, so the short code is not the weak link the arithmetic suggests.
     */
    fun newPin(): String = LanShare.newPin()

    /** Constant-time PIN comparison; false when no sign-in is open. */
    fun pinMatches(expected: String, supplied: String): Boolean {
        if (expected.isEmpty()) return false
        return LanShare.pinMatches(supplied, expected)
    }

    /**
     * What the QR code says: the address of the form, token included.
     *
     * A plain `http://` URL and nothing else, because the thing reading it is
     * whatever camera app the phone shipped with. Those open a URL and
     * nothing else — a custom scheme, a JSON blob or a deep link would simply
     * not be offered to the viewer, which is the one requirement that decides
     * this format.
     */
    fun qrPayload(ip: String, port: Int, token: String): String =
        "http://$ip:$port/p/$token"

    /** The same address a viewer would type by hand, without the token. */
    fun humanUrl(ip: String, port: Int): String = "http://$ip:$port"

    /** True while a session started at [startedAt] is still worth scanning. */
    fun sessionValid(startedAt: Long, nowMs: Long): Boolean =
        startedAt > 0 && nowMs - startedAt in 0 until SESSION_MS

    /** Seconds left on a session, floored at zero. */
    fun secondsLeft(startedAt: Long, nowMs: Long): Long =
        ((SESSION_MS - (nowMs - startedAt)).coerceAtLeast(0L)) / 1000L

    /**
     * Where the token sits in a request path, or null when the path is not a
     * pairing route at all.
     *
     * Both the page and its form post live under the same path, so the token
     * is checked once, here, for either.
     */
    fun tokenInPath(path: String): String? {
        if (!path.startsWith("/p/")) return null
        val rest = path.removePrefix("/p/").substringBefore('/')
        return rest.ifBlank { null }
    }

    /**
     * What the phone sent, cleaned up.
     *
     * Everything is trimmed, because a phone keyboard's auto-space after a
     * pasted string is the single likeliest way for a correct password to
     * arrive wrong.
     */
    data class Submission(
        val pasted: String,
        val username: String,
        val password: String,
        val name: String,
    ) {
        /** Nothing to act on: every field the parser could use is empty. */
        val isEmpty: Boolean
            get() = pasted.isBlank() && (username.isBlank() || password.isBlank())
    }

    fun submission(
        pasted: String?,
        username: String?,
        password: String?,
        name: String? = null,
    ) = Submission(
        pasted = pasted.orEmpty().trim(),
        username = username.orEmpty().trim(),
        // Only the edges: a password may legitimately contain spaces, and
        // trimming the middle would break it.
        password = password.orEmpty().trim(),
        name = name.orEmpty().trim(),
    )

    /**
     * How the TV reports the outcome back to the phone.
     *
     * The phone is the device with the keyboard, so it is where a correction
     * has to happen — which means the failure has to be readable there, not
     * only on the television behind the viewer.
     */
    sealed interface Outcome {
        data class Added(val profileName: String) : Outcome
        data class Rejected(val reason: String) : Outcome
    }
}
