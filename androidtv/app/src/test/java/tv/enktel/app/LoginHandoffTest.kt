package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.pair.LoginHandoff
import tv.enktel.app.data.pair.LoginHandoffServer

/**
 * The pure half of signing in from a phone.
 *
 * What is worth pinning down here is the part that decides whether a request
 * is allowed to reach the credentials path at all: the token in the URL, the
 * ten-minute window, and what counts as one of our QR codes. The HTTP server
 * and the camera are not testable without a device; these are the rules they
 * both lean on.
 */
class LoginHandoffTest {

    // ── the QR payload ──────────────────────────────────────────────────

    @Test
    fun `the payload carries the token in the path, not a query`() {
        val url = LoginHandoff.qrPayload("192.168.1.40", 8788, "abc123")
        assertEquals("http://192.168.1.40:8788/p/abc123", url)
        // A query string would be the obvious alternative and is the wrong
        // one: browsers and proxies log and share them far more readily.
        assertFalse(url.contains("?"))
    }

    @Test
    fun `the human address leaves the token out`() {
        assertEquals("http://192.168.1.40:8788", LoginHandoff.humanUrl("192.168.1.40", 8788))
    }

    @Test
    fun `the handoff port is its own, not the file share's`() {
        assertTrue(LoginHandoff.DEFAULT_PORT != tv.enktel.app.data.share.LanShare.DEFAULT_PORT)
    }

    @Test
    fun `tokens are not reused between runs`() {
        val seen = (1..64).map { LoginHandoff.newToken() }.toSet()
        assertEquals(64, seen.size)
        assertTrue(seen.all { it.length >= 16 })
    }

    // ── the token in the path ───────────────────────────────────────────

    @Test
    fun `a token is read out of the path`() {
        assertEquals("abc123", LoginHandoff.tokenInPath("/p/abc123"))
        assertEquals("abc123", LoginHandoff.tokenInPath("/p/abc123/"))
        assertEquals("abc123", LoginHandoff.tokenInPath("/p/abc123/anything"))
    }

    @Test
    fun `anything that is not the handoff path has no token`() {
        assertNull(LoginHandoff.tokenInPath("/"))
        assertNull(LoginHandoff.tokenInPath("/p"))
        assertNull(LoginHandoff.tokenInPath("/p/"))
        assertNull(LoginHandoff.tokenInPath("/favicon.ico"))
        assertNull(LoginHandoff.tokenInPath("/api/files"))
        // Not a prefix match on "p": a path has to be exactly this shape.
        assertNull(LoginHandoff.tokenInPath("/pair/abc123"))
    }

    @Test
    fun `an empty expectation matches nothing`() {
        // The server blanks the token when it stops. A request already in
        // flight must not then be let through by an empty-equals-empty
        // comparison.
        assertFalse(LoginHandoff.tokenMatches("", ""))
        assertFalse(LoginHandoff.tokenMatches("", "anything"))
    }

    @Test
    fun `a token matches itself and nothing near it`() {
        val token = LoginHandoff.newToken()
        assertTrue(LoginHandoff.tokenMatches(token, token))
        assertFalse(LoginHandoff.tokenMatches(token, token.dropLast(1)))
        assertFalse(LoginHandoff.tokenMatches(token, token + "x"))
        assertFalse(LoginHandoff.tokenMatches(token, token.uppercase() + "!"))
    }

    // ── the window ──────────────────────────────────────────────────────

    @Test
    fun `a session is good for ten minutes and not a moment longer`() {
        val start = 1_000_000L
        val tenMinutes = LoginHandoff.SESSION_MINUTES * 60_000L
        assertTrue(LoginHandoff.sessionValid(start, start))
        assertTrue(LoginHandoff.sessionValid(start, start + tenMinutes - 1))
        assertFalse(LoginHandoff.sessionValid(start, start + tenMinutes))
        assertFalse(LoginHandoff.sessionValid(start, start + tenMinutes + 1))
    }

    @Test
    fun `a session that never started is not valid`() {
        assertFalse(LoginHandoff.sessionValid(0, 5_000))
    }

    @Test
    fun `a clock that has gone backwards does not extend the window`() {
        // Set-top boxes correct their clock from the network after booting,
        // sometimes by hours. A negative age must read as invalid rather
        // than as "well within ten minutes".
        assertFalse(LoginHandoff.sessionValid(1_000_000L, 999_000L))
    }

    @Test
    fun `the countdown runs down to zero and stops there`() {
        val start = 1_000_000L
        assertEquals(LoginHandoff.SESSION_MINUTES * 60, LoginHandoff.secondsLeft(start, start))
        assertEquals(
            LoginHandoff.SESSION_MINUTES * 60 - 30,
            LoginHandoff.secondsLeft(start, start + 30_000),
        )
        assertEquals(0L, LoginHandoff.secondsLeft(start, start + 600_000))
        assertEquals(0L, LoginHandoff.secondsLeft(start, start + 9_000_000))
    }

    // ── what the camera reads ───────────────────────────────────────────

    @Test
    fun `our own payload scans back to the same three facts`() {
        val target = LoginHandoff.parseScanned(LoginHandoff.qrPayload("10.0.0.5", 8788, "tok"))
        assertEquals("10.0.0.5", target?.host)
        assertEquals(8788, target?.port)
        assertEquals("tok", target?.token)
        assertEquals("http://10.0.0.5:8788/p/tok", target?.submitUrl)
    }

    @Test
    fun `surrounding whitespace is forgiven`() {
        assertEquals("tok", LoginHandoff.parseScanned("  http://10.0.0.5:8788/p/tok\n")?.token)
    }

    @Test
    fun `a code the camera happened to catch is not sent credentials`() {
        // Every one of these decodes perfectly well as a QR code, and none of
        // them is a television waiting to be signed in.
        listOf(
            "https://example.com/p/tok",       // not plain http on the LAN
            "WIFI:T:WPA;S:Home;P:hunter2;;",   // a Wi-Fi sticker
            "http://example.com/p/tok",        // no port
            "http://10.0.0.5/p/tok",           // no port
            "http://10.0.0.5:8788/",           // no token
            "http://10.0.0.5:8788/p/",         // empty token
            "http://:8788/p/tok",              // no host
            "http://10.0.0.5:0/p/tok",         // not a port
            "http://10.0.0.5:99999/p/tok",     // not a port
            "mailto:someone@example.com",
            "",
        ).forEach { assertNull(it, LoginHandoff.parseScanned(it)) }
    }

    // ── the submission ──────────────────────────────────────────────────

    @Test
    fun `a submission with a server and a login is complete`() {
        val s = LoginHandoff.submission("http://panel:8080", "user", "pass")
        assertFalse(s.isEmpty)
    }

    @Test
    fun `a playlist URL on its own is complete`() {
        assertFalse(LoginHandoff.submission("http://host/list.m3u", "", "").isEmpty)
    }

    @Test
    fun `a login with no server is complete, because the default panel fills it in`() {
        assertFalse(LoginHandoff.submission("", "user", "pass").isEmpty)
    }

    @Test
    fun `half a login and nothing else is not worth sending on`() {
        assertTrue(LoginHandoff.submission("", "user", "").isEmpty)
        assertTrue(LoginHandoff.submission("", "", "pass").isEmpty)
        assertTrue(LoginHandoff.submission("", "", "").isEmpty)
        assertTrue(LoginHandoff.submission("   ", "  ", " ").isEmpty)
    }

    @Test
    fun `fields arrive trimmed, because a keyboard adds spaces`() {
        val s = LoginHandoff.submission("  http://panel:8080 ", " user ", " pass ", " Home ")
        assertEquals("http://panel:8080", s.pasted)
        assertEquals("user", s.username)
        assertEquals("pass", s.password)
        assertEquals("Home", s.name)
    }

    @Test
    fun `nulls read as blanks rather than throwing`() {
        val s = LoginHandoff.submission(null, null, null, null)
        assertEquals("", s.pasted)
        assertTrue(s.isEmpty)
    }

    // ── the typed address ──────────────────────────────────────────────

    @Test
    fun `a pin is six digits`() {
        repeat(50) {
            val pin = LoginHandoff.newPin()
            assertEquals(6, pin.length)
            assertTrue(pin.all { it.isDigit() })
        }
    }

    @Test
    fun `pins are not all the same`() {
        assertTrue((1..40).map { LoginHandoff.newPin() }.toSet().size > 1)
    }

    @Test
    fun `the right pin matches`() {
        val pin = LoginHandoff.newPin()
        assertTrue(LoginHandoff.pinMatches(pin, pin))
    }

    @Test
    fun `a wrong pin does not match`() {
        assertFalse(LoginHandoff.pinMatches("123456", "123457"))
        assertFalse(LoginHandoff.pinMatches("123456", "12345"))
        assertFalse(LoginHandoff.pinMatches("123456", ""))
    }

    @Test
    fun `no pin is set before a sign-in opens`() {
        assertFalse(LoginHandoff.pinMatches("", ""))
        assertFalse(LoginHandoff.pinMatches("", "123456"))
    }

    @Test
    fun `a started sign-in carries both a token and a pin`() {
        val server = LoginHandoffServer()
        val run = server.start(ip = "127.0.0.1", port = 0, deviceName = "Telly") {
            LoginHandoff.Outcome.Rejected("no")
        }
        assertTrue(run != null)
        try {
            assertEquals(6, run!!.pin.length)
            assertTrue(run.token.length >= 32)
            assertTrue(run.qr.contains(run.token))
            // The typed address is the bare host and port: no token, which is
            // exactly why the PIN exists.
            assertFalse(run.human.contains(run.token))
            assertFalse(run.human.contains(run.pin))
        } finally {
            server.stop()
        }
    }
}
