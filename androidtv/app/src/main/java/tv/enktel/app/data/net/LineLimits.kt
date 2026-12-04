package tv.enktel.app.data.net

/**
 * What the active line says it allows, where the player can see it.
 *
 * The player builds its data sources deep inside media3 and has no profile to
 * hand, but how many sockets it may open for one film is a property of the
 * subscription, not of the file. This is the one value it needs, published
 * whenever the active profile is read and read back by
 * [tv.enktel.app.player.ConnectionSlot.playbackConnections].
 *
 * Deliberately a plain volatile rather than a flow: it is read once per
 * prepare, on whatever thread media3 is on, and a stale value costs at most
 * one film's worth of a slightly wrong connection count.
 */
object LineLimits {

    /** The line's published cap, or 0 when it publishes none. */
    @Volatile
    var maxConnections: Int = 0
        private set

    fun publish(max: Int) {
        maxConnections = max
        // The stream profile's socket budget is a property of the line too.
        HttpProfiles.applyLineCap(max)
    }

    private val _playbackHoldsLine = kotlinx.coroutines.flow.MutableStateFlow(false)

    /**
     * Whether a player currently holds one of the line's sessions.
     *
     * Published by [tv.enktel.app.player.PlaybackSession] where the engine is
     * created and torn down, because that is the moment the socket is actually
     * taken and given back — not where a screen says what it is showing.
     *
     * Read through [tv.enktel.app.data.download.DownloadBudget.linePermitsDownload]
     * so a one-connection line does not download and play at once. The panel
     * counts both, refuses the second, and what the viewer sees is the stream
     * they are watching dropped by their own download.
     *
     * A flow, unlike [maxConnections]: downloads have to react the moment
     * playback starts, not at their next prepare, and a stale value here would
     * be the refusal this exists to prevent.
     */
    val playbackHoldsLine: kotlinx.coroutines.flow.StateFlow<Boolean> = _playbackHoldsLine

    fun publishPlayback(holding: Boolean) {
        _playbackHoldsLine.value = holding
    }
}
