package tv.enktel.app.data.pair

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import tv.enktel.app.data.db.Profile
import java.util.concurrent.TimeUnit

/**
 * Hands an existing sign-in to a television that is showing a QR code.
 *
 * This is the half of the feature that needs no typing at all: a viewer who
 * already has EnkTel working on their phone scans the television's code, and
 * the phone posts the credentials it already holds. The television's own
 * handoff page is the thing being posted to, so the box treats it exactly as
 * it treats a form filled in by hand — there is no second route into the app
 * and no second set of rules about what is acceptable.
 */
object LoginHandoffClient {

    /** What came back. [Sent] means the television accepted it. */
    sealed interface Result {
        data object Sent : Result
        data class Refused(val reason: String) : Result
    }

    /**
     * Post [profile]'s credentials to the scanned television.
     *
     * Short timeouts on purpose: both devices are on the same Wi-Fi, so this
     * either answers at once or is not going to. A viewer holding a phone in
     * front of a television will not wait thirty seconds to be told the box
     * stopped listening.
     */
    suspend fun send(
        http: OkHttpClient,
        target: LoginHandoff.Scanned,
        profile: Profile,
    ): Result = withContext(Dispatchers.IO) {
        val form = formFor(profile)
            ?: return@withContext Result.Refused(
                "This playlist has nothing to send — sign in on the phone first.",
            )
        val client = http.newBuilder()
            // The (long, TimeUnit) overloads, not the java.time.Duration
            // ones: Duration arrived in API 26 and this app runs from 23.
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(10, TimeUnit.SECONDS)
            // The television answers the POST itself; a redirect here would
            // mean something else is on that port.
            .followRedirects(false)
            .build()
        val request = Request.Builder()
            .url(target.submitUrl)
            .post(form)
            .header("User-Agent", "EnkTel")
            .build()
        runCatching {
            client.newCall(request).execute().use { response ->
                when {
                    response.isSuccessful -> Result.Sent
                    response.code == 403 || response.code == 404 -> Result.Refused(
                        "That code has expired. Start the sign-in again on your television.",
                    )
                    else -> Result.Refused("The television said no (${response.code}).")
                }
            }
        }.getOrElse {
            Result.Refused(
                "Could not reach the television. Check both devices are on the same Wi-Fi.",
            )
        }
    }

    /**
     * The form the television's page expects, or null when there is nothing
     * worth sending.
     *
     * The fields are the page's own, not an API of their own: whatever the
     * television would accept from a browser is what gets posted.
     */
    internal fun formFor(profile: Profile): FormBody? {
        val builder = FormBody.Builder()
        when {
            profile.kind == "xtream" &&
                profile.server.isNotBlank() &&
                profile.username.isNotBlank() &&
                profile.password.isNotBlank() -> {
                builder.add("pasted", profile.server)
                builder.add("username", profile.username)
                builder.add("password", profile.password)
            }
            profile.m3uUrl.isNotBlank() -> builder.add("pasted", profile.m3uUrl)
            else -> return null
        }
        builder.add("name", profile.name)
        return builder.build()
    }
}
