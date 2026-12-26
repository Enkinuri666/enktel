package tv.enktel.app.data.diag

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex

/**
 * One diagnostic at a time on the line.
 *
 * Panel Doctor and the connection test sit on the same screen and both open
 * streams. Each was careful on its own and neither knew about the other, so
 * pressing both buttons put two streams on a line that may have been sold one
 * — the panel refuses the second, or drops whatever was already watching.
 * [ChannelStatus][tv.enktel.app.data.net.ChannelStatus] also probes channels in
 * the background, and checks [busy] before each probe for the same reason.
 *
 * A try-lock, never a queue: a diagnostic that silently waits its turn reads as
 * a frozen button, and one that runs later than asked measures a different
 * moment from the one the viewer meant.
 */
object DiagnosticLine {

    private val mutex = Mutex()
    private val _busy = MutableStateFlow<String?>(null)

    /** Name of the diagnostic holding the line, or null when it is free. */
    val busy: StateFlow<String?> = _busy.asStateFlow()

    val isBusy: Boolean get() = _busy.value != null

    /**
     * Runs [block] holding the line, or returns null without running it when
     * another diagnostic already holds it.
     */
    suspend fun <T> tryHold(owner: String, block: suspend () -> T): T? {
        if (!mutex.tryLock()) return null
        _busy.value = owner
        return try {
            block()
        } finally {
            _busy.value = null
            mutex.unlock()
        }
    }

    /**
     * Why stream checks must not run right now, or null when they may.
     *
     * Every reason here is a stream someone else already holds on the line.
     * Opening another one alongside it is exactly the extra connection this
     * exists to prevent: on a one-connection line the panel either refuses the
     * probe — which then reads as a broken stream — or drops the viewer.
     *
     * Pure, so [PanelDoctorLineTest][tv.enktel.app.PanelDoctorLineTest] can pin it.
     */
    fun streamBlockReason(
        playbackHoldsLine: Boolean,
        downloadsActive: Boolean,
        account: AccountFacts,
    ): String? = when {
        playbackHoldsLine ->
            "Something is playing on this device. Stop it first, so the checks do not need a second connection."
        downloadsActive ->
            "A download is using the line. Pause it first, so the checks do not need a second connection."
        account.queried && account.lineFull ->
            "All ${account.maxConnections} of this line's connections are in use on another device " +
                "(${account.activeConnections} open). Checking now would knock that viewer off, " +
                "so the stream checks were skipped."
        account.queried && account.status.isNotBlank() && !account.isActive ->
            "The panel reports this line as ${account.status}, so it will refuse every stream."
        else -> null
    }

    /**
     * Whether an HTTP answer to a stream request is the panel enforcing the
     * line's connection limit rather than a property of the stream.
     *
     * Xtream-family panels have no single code for it: XUI and some forks send
     * 509 or 458, others 429, and the original Xtream Codes sends a bare 403 —
     * the same code it uses for a blocked user agent or an expired line. So a
     * 403 only counts when the account, read again straight after it, shows
     * the line at its limit ([recheck]); otherwise it stays a 403 and the
     * advisor reasons about it on its own. Asking again is an API call, not a
     * stream, so it costs the line nothing.
     */
    fun isLimitAnswer(code: Int, recheck: AccountFacts?): Boolean = when (code) {
        429, 458, 509 -> true
        403 -> recheck?.queried == true && recheck.lineFull
        else -> false
    }
}
