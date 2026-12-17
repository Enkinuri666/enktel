package tv.enktel.app.data.epg

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

/**
 * HTTP access to EPG Service, and nothing else.
 *
 * Deliberately thin: it authenticates, it classifies a response, and it hands
 * the body to whoever asked. It does not parse XMLTV (that is [XmltvParser],
 * already in use for every other guide), does not decide which channels to
 * ask about (that is [EpgServiceMap]), and does not write to the database
 * (that is the repository). Keeping those apart is what lets the service be a
 * third XMLTV source rather than a parallel guide pipeline.
 *
 * The token is held for the lifetime of one call chain and never logged. The
 * service also embeds the token in the logo and geo-data URLs it returns
 * inside the XMLTV, which is why nothing here passes those URLs on.
 */
class EpgServiceClient(
    private val http: OkHttpClient,
    private val baseUrl: String,
    private val token: String,
) {

    /** A failed call, with enough to decide whether to carry on. */
    class Failure(val problem: EpgService.Problem, val detail: String = "") : IOException(
        "EPG Service: ${EpgService.messageFor(problem)}",
    )

    private val client: OkHttpClient = http.newBuilder()
        // Explicit rather than inherited: the shared client is tuned for
        // playlists and artwork, and a per-channel guide walk wants to give up
        // on a silent socket long before a playlist would. Seconds, not
        // java.time.Duration — that overload needs API 26 and this app runs
        // from 23.
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private fun request(url: String): Request = Request.Builder()
        .url(url)
        .header("Authorization", "Bearer $token")
        .header("Accept", "application/xml, text/xml, application/json")
        .build()

    /**
     * The channels this token can see, as guide channels.
     *
     * Returns them in the service's own order, which is also the order the
     * matcher prefers when two entries fit a name equally well.
     */
    fun index(): List<XmltvParser.GuideChannel> {
        val url = EpgService.indexUrl(baseUrl)
        client.newCall(request(url)).execute().use { resp ->
            EpgService.problemFor(resp.code)?.let { throw Failure(it, shortDetail(resp.body?.string())) }
            return XmltvParser.parseChannels(resp.body!!.byteStream())
        }
    }

    /**
     * Stream one channel-week of programmes to [body].
     *
     * The body is a suspending one and runs while the socket is open; the
     * response is closed after it returns, so the caller must consume the
     * stream rather than keep it. Suspending rather than blocking because the
     * parser it feeds is itself suspending — wrapping that in `runBlocking`
     * would tie up an IO thread for the length of a week of guide.
     * That is what lets a week of guide — well over a megabyte for one channel
     * — be parsed in batches instead of held in memory whole.
     *
     * A week the service has not published yet answers 404, which is ordinary:
     * asking for next week before it exists is not a fault, so this returns
     * the problem instead of throwing. Only the caller knows whether a
     * particular miss matters.
     */
    suspend fun schedule(
        channelId: String,
        week: String,
        body: suspend (InputStream) -> Unit,
    ): EpgService.Problem? {
        val url = EpgService.scheduleUrl(baseUrl, channelId, week)
        client.newCall(request(url)).execute().use { resp ->
            val problem = EpgService.problemFor(resp.code)
            if (problem != null) return problem
            body(resp.body!!.byteStream())
            return null
        }
    }

    /**
     * Does this token work, and how many channels does it reach?
     *
     * For the Settings screen, so a viewer who has pasted a token can be told
     * whether it is good without waiting for the next guide refresh — and,
     * just as usefully, how small the entitlement is. An account covering nine
     * channels is a very different proposition from one covering nine hundred,
     * and the viewer should learn that from the app rather than from the guide
     * staying empty.
     */
    fun check(): Result<Int> = runCatching { index().size }

    /** The first line of an error body, bounded, for a log that is not a dump. */
    private fun shortDetail(raw: String?): String =
        raw.orEmpty().trim().lineSequence().firstOrNull().orEmpty().take(120)

    companion object {
        private const val TAG = "EpgService"

        /** Log a problem without ever naming the token or the full URL. */
        fun logProblem(channelId: String, week: String, problem: EpgService.Problem) {
            Log.d(TAG, "channel $channelId week $week: $problem")
        }
    }
}
