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
    }
}
