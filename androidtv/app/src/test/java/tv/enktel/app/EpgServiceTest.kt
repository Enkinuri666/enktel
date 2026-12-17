package tv.enktel.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import tv.enktel.app.data.epg.EpgService
import tv.enktel.app.data.epg.XmltvParser.GuideChannel
import tv.enktel.app.data.repo.EpgIdMatcher
import tv.enktel.app.data.repo.EpgServiceMap
import java.util.Calendar
import java.util.TimeZone

/**
 * The EPG Service supplement: the addresses it builds, the weeks it asks for,
 * and which channel it decides a line's channel is.
 *
 * The week arithmetic gets the most attention because it is the part with no
 * feedback loop — a stamp that lands on the wrong Monday returns a real,
 * parseable, plausible guide for the wrong seven days, and nothing on screen
 * would say so.
 */
class EpgServiceTest {

    private fun utcMs(y: Int, m: Int, d: Int, h: Int = 12): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(y, m - 1, d, h, 0, 0)
        }.timeInMillis

    // ── addresses ──────────────────────────────────────────────────────

    @Test
    fun `a blank base url falls back to the service`() {
        assertEquals(EpgService.DEFAULT_BASE_URL, EpgService.normaliseBaseUrl(""))
        assertEquals(EpgService.DEFAULT_BASE_URL, EpgService.normaliseBaseUrl("   "))
    }

    @Test
    fun `a trailing slash does not become a double slash`() {
        assertEquals(
            "https://api.epgservice.ru/v1/index",
            EpgService.indexUrl("https://api.epgservice.ru/"),
        )
    }

    @Test
    fun `a host typed without a scheme is fetched over https`() {
        // A bearer token must never ride an unencrypted request because
        // someone left the scheme off.
        assertEquals("https://api.epgservice.ru", EpgService.normaliseBaseUrl("api.epgservice.ru"))
        assertTrue(EpgService.indexUrl("api.epgservice.ru").startsWith("https://"))
    }

    @Test
    fun `an explicit http base is left alone`() {
        // Someone pointing the app at a local mirror means it.
        assertEquals("http://10.0.0.5:8080", EpgService.normaliseBaseUrl("http://10.0.0.5:8080/"))
    }

    @Test
    fun `the schedule url carries the week only when there is one`() {
        assertEquals(
            "https://api.epgservice.ru/v1/schedule/000000050",
            EpgService.scheduleUrl(EpgService.DEFAULT_BASE_URL, "000000050"),
        )
        assertEquals(
            "https://api.epgservice.ru/v1/schedule/000000050?week=20261214",
            EpgService.scheduleUrl(EpgService.DEFAULT_BASE_URL, "000000050", "20261214"),
        )
    }

    // ── weeks ──────────────────────────────────────────────────────────

    @Test
    fun `a week stamp is the Monday of that week`() {
        // 17 Dec 2026 is a Thursday; its week began on Monday the 14th.
        assertEquals("20261214", EpgService.weekStamp(utcMs(2026, 12, 17)))
        // Monday itself is its own week start.
        assertEquals("20261214", EpgService.weekStamp(utcMs(2026, 12, 14)))
        // Sunday belongs to the week that started six days earlier, not the
        // one starting tomorrow — the off-by-one that would shift the whole
        // guide by seven days.
        assertEquals("20261207", EpgService.weekStamp(utcMs(2026, 12, 13)))
    }

    @Test
    fun `a week stamp crosses a year end`() {
        // 1 Jan 2027 is a Friday, so its week began in the previous year.
        assertEquals("20261228", EpgService.weekStamp(utcMs(2027, 1, 1)))
    }

    @Test
    fun `a week stamp survives a leap day`() {
        // 29 Feb 2024 is a Thursday.
        assertEquals("20240226", EpgService.weekStamp(utcMs(2024, 2, 29)))
        assertEquals("20240304", EpgService.weekStamp(utcMs(2024, 3, 4)))
    }

    @Test
    fun `every week stamp lands on a Monday`() {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        var ms = utcMs(2025, 1, 1)
        val end = utcMs(2028, 1, 1)
        while (ms < end) {
            val stamp = EpgService.weekStamp(ms)
            val y = stamp.substring(0, 4).toInt()
            val m = stamp.substring(4, 6).toInt()
            val d = stamp.substring(6, 8).toInt()
            cal.clear()
            cal.set(y, m - 1, d, 12, 0, 0)
            assertEquals("stamp $stamp from $ms is not a Monday", Calendar.MONDAY, cal.get(Calendar.DAY_OF_WEEK))
            ms += 86_400_000L
        }
    }

    @Test
    fun `the window covers every day it spans`() {
        // The guide keeps a week either side of now, which no single week file
        // can hold: at a weekend, "three days ahead" is in next week's file.
        val now = utcMs(2026, 12, 17)
        val weeks = EpgService.weeksCovering(now, daysBack = 8, daysAhead = 8)
        assertEquals(listOf("20261207", "20261214", "20261221"), weeks)
        var day = now - 8 * 86_400_000L
        while (day <= now + 8 * 86_400_000L) {
            assertTrue(
                "day $day is in no requested week",
                EpgService.weekStamp(day) in weeks,
            )
            day += 86_400_000L
        }
    }

    @Test
    fun `a window inside one week asks for one week`() {
        assertEquals(listOf("20261214"), EpgService.weeksCovering(utcMs(2026, 12, 16), 1, 1))
    }

    // ── responses ──────────────────────────────────────────────────────

    @Test
    fun `a successful code is not a problem`() {
        assertNull(EpgService.problemFor(200))
        assertNull(EpgService.problemFor(204))
    }

    @Test
    fun `codes map to the right problem`() {
        // Verified against the live service: a bad token answers 401, a
        // channel outside the entitlement 404, and a week not yet published
        // also 404 — so 404 must never be fatal.
        assertEquals(EpgService.Problem.AUTH, EpgService.problemFor(401))
        assertEquals(EpgService.Problem.AUTH, EpgService.problemFor(403))
        assertEquals(EpgService.Problem.NOT_COVERED, EpgService.problemFor(404))
        assertEquals(EpgService.Problem.BAD_REQUEST, EpgService.problemFor(422))
        assertEquals(EpgService.Problem.BAD_REQUEST, EpgService.problemFor(400))
        assertEquals(EpgService.Problem.TRANSIENT, EpgService.problemFor(500))
        assertEquals(EpgService.Problem.TRANSIENT, EpgService.problemFor(502))
    }

    @Test
    fun `only a viewer-fixable problem stops the pass`() {
        assertTrue(EpgService.isFatal(EpgService.Problem.AUTH))
        assertTrue(EpgService.isFatal(EpgService.Problem.BAD_REQUEST))
        // A channel the account cannot see, or a week not yet published, is
        // one channel's miss. Stopping there would abandon every channel after
        // it in the list.
        assertFalse(EpgService.isFatal(EpgService.Problem.NOT_COVERED))
        assertFalse(EpgService.isFatal(EpgService.Problem.TRANSIENT))
    }

    @Test
    fun `a message never leaks a code or a url`() {
        for (p in EpgService.Problem.values()) {
            val msg = EpgService.messageFor(p)
            assertTrue(msg.isNotBlank())
            assertFalse(msg.contains("http"))
            assertFalse(msg.any { it.isDigit() })
        }
    }

    @Test
    fun `no token means not configured`() {
        assertFalse(EpgService.isConfigured(""))
        assertFalse(EpgService.isConfigured("   "))
        assertTrue(EpgService.isConfigured("test-token-not-a-real-credential"))
    }

    // ── transliteration ────────────────────────────────────────────────

    @Test
    fun `russian names are transliterated for matching`() {
        assertEquals("dom kino", EpgServiceMap.transliterate("Дом кино"))
        assertEquals("mir", EpgServiceMap.transliterate("МИР"))
        assertEquals("dorama", EpgServiceMap.transliterate("Дорама"))
        assertEquals("360 novosti", EpgServiceMap.transliterate("360 Новости"))
    }

    @Test
    fun `a latin name is returned unchanged`() {
        // Unchanged, not lower-cased: a name with no Cyrillic needs no alias,
        // and withAliases relies on the identity to avoid a duplicate.
        assertEquals("Cartoon Classic", EpgServiceMap.transliterate("Cartoon Classic"))
    }

    @Test
    fun `soft and hard signs disappear rather than becoming letters`() {
        assertEquals("obekt", EpgServiceMap.transliterate("объект"))
    }

    @Test
    fun `an alias is added only where it says something new`() {
        val channels = listOf(
            GuideChannel("000000050", listOf("Дом кино")),
            GuideChannel("000008795", listOf("Cartoon Classic")),
        )
        val out = EpgServiceMap.withAliases(channels)
        assertEquals(listOf("Дом кино", "dom kino"), out[0].names)
        assertEquals(listOf("Cartoon Classic"), out[1].names)
    }

    // ── mapping ────────────────────────────────────────────────────────

    private val index = listOf(
        GuideChannel("000000050", listOf("Дом кино")),
        GuideChannel("000000071", listOf("МИР")),
        GuideChannel("000003392", listOf("Дорама")),
        GuideChannel("000008795", listOf("Cartoon Classic")),
    )

    @Test
    fun `a line naming a russian channel in latin letters still matches`() {
        // The case the transliteration exists for: a reseller writes
        // "DOM KINO HD", the service writes "Дом кино".
        val out = EpgServiceMap.map(listOf("dom.kino" to "DOM KINO HD"), index)
        assertEquals(1, out.size)
        assertEquals("000000050", out[0].serviceId)
        assertEquals("dom.kino", out[0].epgId)
    }

    @Test
    fun `a line naming it in cyrillic matches too`() {
        val out = EpgServiceMap.map(listOf("dk" to "Дом Кино HD"), index)
        assertEquals("000000050", out.single().serviceId)
    }

    @Test
    fun `an unrelated channel matches nothing`() {
        assertTrue(EpgServiceMap.map(listOf("sky" to "Sky Sports Main Event"), index).isEmpty())
    }

    @Test
    fun `two spellings of one station fetch it once`() {
        // Both name the same service channel; fetching the same week twice
        // would double the requests to fill one guide.
        val out = EpgServiceMap.map(
            listOf("a" to "DOM KINO HD", "b" to "Дом кино"),
            index,
        )
        assertEquals(1, out.size)
        assertEquals("a", out[0].epgId)
    }

    @Test
    fun `the limit bounds how many channels a pass asks about`() {
        val many = listOf(
            "a" to "DOM KINO HD",
            "b" to "MIR TV",
            "c" to "Dorama",
        )
        assertEquals(2, EpgServiceMap.map(many, index, limit = 2).size)
    }

    @Test
    fun `nothing is mapped without an index or candidates`() {
        assertTrue(EpgServiceMap.map(emptyList(), index).isEmpty())
        assertTrue(EpgServiceMap.map(listOf("a" to "Дом кино"), emptyList()).isEmpty())
    }

    @Test
    fun `a blank id or name is skipped rather than mapped`() {
        assertTrue(EpgServiceMap.map(listOf("" to "Дом кино"), index).isEmpty())
        assertTrue(EpgServiceMap.map(listOf("a" to ""), index).isEmpty())
    }

    @Test
    fun `only confident matches are returned`() {
        for (m in EpgServiceMap.map(listOf("a" to "DOM KINO HD", "b" to "Dorama"), index)) {
            assertTrue("tier ${m.tier} should not be applied unasked", m.tier != EpgIdMatcher.Tier.WEAK)
        }
    }
}
