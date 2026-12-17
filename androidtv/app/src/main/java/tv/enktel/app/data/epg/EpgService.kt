package tv.enktel.app.data.epg

/**
 * The pure half of the EPG Service integration: addresses, week stamps and
 * what an HTTP code means.
 *
 * EPG Service (api.epgservice.ru) publishes a programme guide as XMLTV —
 * `/v1/index` lists the channels the account is entitled to, and
 * `/v1/schedule/{id}` returns a week of programmes for one of them. That it
 * speaks XMLTV is the whole reason this integration is small: the app already
 * parses XMLTV for the line's own guide and for the community supplements, so
 * the service is another source for [XmltvParser] rather than a second
 * programme model to keep in step with the first.
 *
 * What is different is the shape of the fetch. A community guide is one file
 * covering a country; this is one request per channel, authenticated, against
 * an account whose entitlement may be a handful of channels. So the work here
 * is deciding *which* channels to ask about and *how often*, which is what
 * [MIN_REFRESH_INTERVAL_MS] and the caller's gap list are for.
 *
 * Everything in here is pure so the awkward parts — the Monday a week stamp
 * rounds to, a base URL someone typed with a trailing slash — are unit-tested
 * rather than discovered on a television.
 */
object EpgService {

    /** Where the service lives unless the viewer points the app elsewhere. */
    const val DEFAULT_BASE_URL = "https://api.epgservice.ru"

    /**
     * How long a successful pass stands before another is worth making.
     *
     * The guide is fetched per channel, so a line with fifty matched channels
     * is fifty requests. The app refreshes its guide on launch, and launching
     * twice in an evening must not mean a hundred. Six hours is short enough
     * that a schedule change lands the same day and long enough that normal
     * use costs one pass.
     */
    const val MIN_REFRESH_INTERVAL_MS = 6L * 60 * 60 * 1000

    /**
     * The most channels one pass will ask about.
     *
     * A bound, not a target: without one, pointing this at a line with two
     * thousand channels would issue two thousand requests the first time the
     * app opened. The gap list is ordered, so the cap takes the channels the
     * viewer is most likely to be looking at.
     */
    const val MAX_CHANNELS_PER_PASS = 120

    /** Milliseconds in a day, for the week arithmetic below. */
    private const val DAY_MS = 86_400_000L

    /**
     * Tidy a base URL the way a person types it.
     *
     * Blank falls back to the default, a trailing slash is dropped (the path
     * builders below add their own), and anything without a scheme gets
     * https — typing `api.epgservice.ru` should not mean an unencrypted
     * request carrying a bearer token.
     */
    fun normaliseBaseUrl(raw: String): String {
        val t = raw.trim().trimEnd('/')
        if (t.isEmpty()) return DEFAULT_BASE_URL
        return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "https://$t"
    }

    /** `/v1/index` — the channels this token can see. */
    fun indexUrl(baseUrl: String): String = "${normaliseBaseUrl(baseUrl)}/v1/index"

    /**
     * `/v1/schedule/{id}` — a week of programmes for one channel.
     *
     * [week] is the Monday the week starts on, as the service wants it; blank
     * omits the parameter, which the service reads as the current week.
     */
    fun scheduleUrl(baseUrl: String, channelId: String, week: String = ""): String {
        val base = "${normaliseBaseUrl(baseUrl)}/v1/schedule/${channelId.trim()}"
        return if (week.isBlank()) base else "$base?week=$week"
    }

    /**
     * The Monday of the week containing [atMs], as `YYYYMMDD` in UTC.
     *
     * UTC rather than the device's zone deliberately: the stamp only selects
     * which file the service returns, and a device an hour either side of
     * midnight must not ask for a different week than the one its programmes
     * are in. Programme times themselves carry their own offsets and are
     * parsed by [XmltvParser.parseTime], which is where the viewer's zone is
     * dealt with.
     */
    fun weekStamp(atMs: Long): String {
        val epochDay = Math.floorDiv(atMs, DAY_MS)
        // 1970-01-01 was a Thursday, so ISO day-of-week (Monday = 1) is
        // ((day + 3) mod 7) + 1; stepping back that many days lands on Monday.
        val isoDow = Math.floorMod(epochDay + 3, 7) + 1
        return stampOf(epochDay - (isoDow - 1))
    }

    /**
     * The week stamps a window spans, oldest first.
     *
     * The app keeps roughly a week either side of now, and a single week file
     * cannot cover that: at a weekend, "now + 3 days" is in next week's file
     * and "now - 3 days" in last week's. Asking for each week the window
     * touches is what makes the guide continuous across a Sunday night.
     */
    fun weeksCovering(nowMs: Long, daysBack: Long, daysAhead: Long): List<String> {
        val first = Math.floorDiv(nowMs - daysBack * DAY_MS, DAY_MS)
        val last = Math.floorDiv(nowMs + daysAhead * DAY_MS, DAY_MS)
        val out = LinkedHashSet<String>()
        var day = first
        while (day <= last) {
            out += weekStamp(day * DAY_MS)
            day += 7
        }
        // The step is seven days, so a window whose last day sits in a later
        // week than the final step can miss that week; add it explicitly.
        out += weekStamp(last * DAY_MS)
        return out.toList()
    }

    /** `YYYYMMDD` for a day number since the epoch. */
    private fun stampOf(epochDay: Long): String {
        // Days-to-civil, shifting the year to start in March so the leap day
        // falls at the end of a cycle and needs no special case.
        val z = epochDay + 719_468
        val era = Math.floorDiv(z, 146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = if (mp < 10) mp + 3 else mp - 9
        val year = if (m <= 2) y + 1 else y
        return buildString {
            append(year.toString().padStart(4, '0'))
            append(m.toString().padStart(2, '0'))
            append(d.toString().padStart(2, '0'))
        }
    }

    /**
     * Why a request did not produce a guide.
     *
     * Named rather than a bare code so the caller can tell apart the three
     * cases that need different handling: something the viewer must fix
     * ([AUTH], [BAD_REQUEST]), something that is simply absent
     * ([NOT_COVERED]), and something worth trying again later ([TRANSIENT]).
     */
    enum class Problem {
        /** 401 or 403: the token is wrong, expired, or not entitled. */
        AUTH,

        /** 404: no such channel, or no schedule for that week. */
        NOT_COVERED,

        /** 422 or 400: the app asked for something malformed. A bug, not a fault. */
        BAD_REQUEST,

        /** 5xx, a timeout, a dropped connection. */
        TRANSIENT,
    }

    /** Classify an HTTP status. Null means the response is usable. */
    fun problemFor(code: Int): Problem? = when {
        code in 200..299 -> null
        code == 401 || code == 403 -> Problem.AUTH
        code == 404 -> Problem.NOT_COVERED
        code == 400 || code == 422 -> Problem.BAD_REQUEST
        else -> Problem.TRANSIENT
    }

    /**
     * Whether a problem should stop the whole pass rather than skip a channel.
     *
     * A bad token fails identically for every channel, so continuing would be
     * a hundred pointless requests and a hundred identical log lines. A
     * channel the account cannot see is just that one channel.
     */
    fun isFatal(problem: Problem): Boolean =
        problem == Problem.AUTH || problem == Problem.BAD_REQUEST

    /** What to tell the viewer. Deliberately free of codes and URLs. */
    fun messageFor(problem: Problem): String = when (problem) {
        Problem.AUTH -> "EPG Service rejected the token. Check it in Settings."
        Problem.NOT_COVERED -> "EPG Service has no guide for this channel."
        Problem.BAD_REQUEST -> "EPG Service could not read the request."
        Problem.TRANSIENT -> "EPG Service is not answering. The guide will try again later."
    }

    /**
     * Whether the integration is switched on and usable.
     *
     * A token is the whole configuration: there is no anonymous tier, so
     * without one every request would 401. The caller treats this as "skip
     * the source", not as an error, because having no EPG Service account is
     * the normal case.
     */
    fun isConfigured(token: String): Boolean = token.isNotBlank()
}
