package tv.enktel.app

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.diag.AccountFacts
import tv.enktel.app.data.diag.CatchupFacts
import tv.enktel.app.data.diag.ContainerFacts
import tv.enktel.app.data.diag.DiagnosticLine
import tv.enktel.app.data.diag.LineUse
import tv.enktel.app.data.diag.PanelDoctor
import tv.enktel.app.data.diag.PlaybackSettings
import tv.enktel.app.data.diag.RangeSupport
import tv.enktel.app.data.diag.SettingsAdvisor
import java.util.TimeZone

/**
 * Panel Doctor's promise is one connection at a time, and none taken from a
 * viewer. These pin the decisions that keep it: when stream checks may run,
 * what counts as the panel enforcing its limit, and the advice that must not
 * be built on a refusal the doctor caused by checking a full line.
 */
class PanelDoctorLineTest {

    private fun json(text: String): JsonElement = Json.parseToJsonElement(text)

    private val login = json(
        """
        {"user_info":{"username":"u","status":"Active","exp_date":"1798761600",
          "is_trial":"0","active_cons":"1","max_connections":"2",
          "allowed_output_formats":["m3u8","ts"]},
         "server_info":{"timezone":"Europe/Zagreb","timestamp_now":1766736000}}
        """,
    )

    @Test fun `account is read from the login answer`() {
        val a = PanelDoctor.parseAccount(login)
        assertTrue(a.queried)
        assertNull(a.error)
        assertTrue(a.isActive)
        assertEquals(1798761600_000L, a.expiresAtMs)
        assertEquals(1, a.activeConnections)
        assertEquals(2, a.maxConnections)
        assertEquals(listOf("m3u8", "ts"), a.allowedFormats)
        assertEquals("Europe/Zagreb", a.serverTimezone)
        assertEquals(1766736000_000L, a.serverNowMs)
        assertFalse(a.lineFull)
    }

    @Test fun `a login answer with no account block is reported, not guessed`() {
        val a = PanelDoctor.parseAccount(json("""{"server_info":{}}"""))
        assertTrue(a.queried)
        assertNotNull(a.error)
    }

    @Test fun `no stream check while this device plays or downloads`() {
        assertNotNull(DiagnosticLine.streamBlockReason(true, false, AccountFacts()))
        assertNotNull(DiagnosticLine.streamBlockReason(false, true, AccountFacts()))
    }

    @Test fun `no stream check when every connection is taken elsewhere`() {
        val full = AccountFacts(queried = true, status = "Active", activeConnections = 1, maxConnections = 1)
        assertTrue(full.lineFull)
        assertNotNull(DiagnosticLine.streamBlockReason(false, false, full))
    }

    @Test fun `stream checks run on a free line`() {
        val free = AccountFacts(queried = true, status = "Active", activeConnections = 0, maxConnections = 1)
        assertNull(DiagnosticLine.streamBlockReason(false, false, free))
        // A panel that publishes no cap is not treated as full.
        val uncapped = AccountFacts(queried = true, status = "Active", activeConnections = 3, maxConnections = 0)
        assertNull(DiagnosticLine.streamBlockReason(false, false, uncapped))
        // Nothing known about the account (an M3U line): only local holds count.
        assertNull(DiagnosticLine.streamBlockReason(false, false, AccountFacts()))
    }

    @Test fun `an expired line is not probed`() {
        val expired = AccountFacts(queried = true, status = "Expired", activeConnections = 0, maxConnections = 1)
        assertNotNull(DiagnosticLine.streamBlockReason(false, false, expired))
    }

    @Test fun `limit answers are told apart from other refusals`() {
        assertTrue(DiagnosticLine.isLimitAnswer(509, null))
        assertTrue(DiagnosticLine.isLimitAnswer(458, null))
        assertTrue(DiagnosticLine.isLimitAnswer(429, null))
        // A bare 403 is only the limit when the account, read again, is full.
        assertFalse(DiagnosticLine.isLimitAnswer(403, null))
        assertFalse(
            DiagnosticLine.isLimitAnswer(403, AccountFacts(queried = true, activeConnections = 0, maxConnections = 1)),
        )
        assertTrue(
            DiagnosticLine.isLimitAnswer(403, AccountFacts(queried = true, activeConnections = 1, maxConnections = 1)),
        )
        assertFalse(DiagnosticLine.isLimitAnswer(404, null))
    }

    @Test fun `the line is held by one diagnostic at a time`() = kotlinx.coroutines.runBlocking {
        var inner: String? = "not run"
        val outer = DiagnosticLine.tryHold("Panel Doctor") {
            assertEquals("Panel Doctor", DiagnosticLine.busy.value)
            inner = DiagnosticLine.tryHold("Connection test") { "ran" }
            "done"
        }
        assertEquals("done", outer)
        assertNull("the second diagnostic must not run while the first holds the line", inner)
        assertNull(DiagnosticLine.busy.value)
    }

    private fun refused(code: Int) = ContainerFacts(
        url = "http://x/live/u/p/1.ts",
        detected = "UNKNOWN",
        range = RangeSupport(tested = true, httpCode = code),
    )

    @Test fun `a 403 from a full line does not suggest a new user agent`() {
        val c = SettingsAdvisor.advise(
            PlaybackSettings(), refused(403), null, CatchupFacts(),
            lineUse = LineUse(streamOpens = 1, peakConcurrent = 1, limitHit = true),
        )
        assertTrue(c.none { it.key == "customUserAgent" })
        // Without the limit, the same 403 still earns the agent suggestion.
        val plain = SettingsAdvisor.advise(PlaybackSettings(), refused(403), null, CatchupFacts())
        assertTrue(plain.any { it.key == "customUserAgent" })
    }

    @Test fun `time-shift is only turned off on a conclusive no`() {
        val cut = CatchupFacts(tested = true, available = false, httpCode = 403, shapesTried = 1, conclusive = false)
        assertTrue(
            SettingsAdvisor.advise(PlaybackSettings(liveShiftEnabled = true), null, null, cut)
                .none { it.key == "liveShiftEnabled" },
        )
    }

    @Test fun `stream format respects what the line is allowed`() {
        val tsOnly = AccountFacts(queried = true, status = "Active", allowedFormats = listOf("ts"))
        val c = SettingsAdvisor.advise(
            PlaybackSettings(streamFormat = "hls"), null, null, CatchupFacts(), tsOnly,
        ).single { it.key == "streamFormat" }
        assertEquals("ts", c.suggested)
        assertTrue(c.differs)
        // Allowed already: no format opinion from the account alone.
        val both = tsOnly.copy(allowedFormats = listOf("m3u8", "ts"))
        assertTrue(
            SettingsAdvisor.advise(PlaybackSettings(streamFormat = "hls"), null, null, CatchupFacts(), both)
                .none { it.key == "streamFormat" },
        )
    }

    @Test fun `account notes call out an expired line and a panel in another timezone`() {
        val now = 1_766_736_000_000L
        val a = AccountFacts(
            queried = true, status = "Active", expiresAtMs = now - 3 * 86_400_000L,
            serverTimezone = "America/New_York",
        )
        val notes = SettingsAdvisor.accountNotes(a, LineUse(), now, TimeZone.getTimeZone("Europe/Zagreb"))
        assertTrue(notes.any { it.contains("expired 3 day") })
        assertTrue(notes.any { it.contains("America/New_York") && it.contains("behind") })
        // Same zone: nothing to say.
        val same = SettingsAdvisor.accountNotes(
            a.copy(expiresAtMs = 0, serverTimezone = "Europe/Zagreb"), LineUse(), now,
            TimeZone.getTimeZone("Europe/Zagreb"),
        )
        assertTrue(same.isEmpty())
    }
}
