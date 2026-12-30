package tv.enktel.app.player

/**
 * How long a live channel that has been playing is kept going after it breaks,
 * and how often it is tried.
 *
 * ### The bug this exists to fix
 *
 * Channels stopped for good after a few hours. A restart was charged to a
 * budget of eight, which came back only while the channel was playing at the
 * moment somebody looked. A refusal (401, 403, 458) was final at once, though
 * a panel says the same thing when it still counts the connection it has just
 * dropped, or when the address it redirected to has run out. And five bad
 * minutes used up the freeze watchdog's tries as well.
 *
 * All of those make sense for a channel that has never started: something is
 * wrong with it, and the viewer should hear what. One that has been playing for
 * an hour is a different case. It was fine, and will most likely be fine
 * again, and whoever is on the sofa expects it to come back by itself.
 *
 * So a channel that has played is opened again and again, further and further
 * apart, until there has been no picture at all for [GIVE_UP_MS]. Half a minute
 * of picture clears the count.
 *
 * Pure, with the clock passed in. See LivePatienceTest.
 */
class LivePatience {
    private var tries = 0

    /** Picture since the last break. */
    private var playedMs = 0L

    /** When the picture last moved, or was last meant to stand still. */
    private var lastPictureMs = NEVER
    private var lastTickMs = NEVER
    private var playing = false

    /**
     * Whether this channel has shown half a minute of picture. Until then it is
     * a channel that does not work, and other ways of opening it come first.
     */
    var hasProvedItself = false
        private set

    /** Another channel. */
    fun reset() {
        hasProvedItself = false
        tries = 0
        playedMs = 0L
        lastPictureMs = NEVER
        lastTickMs = NEVER
        playing = false
    }

    /**
     * Called about once a second.
     *
     * @param moving whether the picture is
     * @param wanted whether it should be: false while the viewer has paused it
     */
    fun onTick(nowMs: Long, moving: Boolean, wanted: Boolean = true) {
        lastTickMs = nowMs
        if (moving) {
            if (playing) playedMs += nowMs - lastPictureMs
            lastPictureMs = nowMs
            if (playedMs >= GOOD_RUN_MS) {
                tries = 0
                hasProvedItself = true
            }
        } else if (!wanted) {
            lastPictureMs = nowMs
        }
        playing = moving
    }

    /** The device has a new network, so what failed on the old one counts for nothing. */
    fun onNewNetwork() {
        tries = 0
    }

    /**
     * The channel has broken.
     *
     * @return how long to wait before opening it again, or null when it is time to stop
     */
    fun onBroken(nowMs: Long): Long? {
        playedMs = 0L
        playing = false
        // No ticks means that the device was asleep. Nobody missed a picture.
        val slept = lastTickMs != NEVER && nowMs - lastTickMs > ASLEEP_MS
        if (lastPictureMs == NEVER || slept) lastPictureMs = nowMs
        if (nowMs - lastPictureMs > GIVE_UP_MS) return null
        return WAITS_S[tries.coerceAtMost(WAITS_S.size - 1)].also { tries++ } * 1_000L
    }

    /** Whether there has been no picture for so long that a spinner alone is no answer. */
    fun shouldSayWhy(nowMs: Long): Boolean = lastPictureMs != NEVER && nowMs - lastPictureMs >= SAY_WHY_MS

    companion object {
        private const val NEVER = Long.MIN_VALUE

        const val GOOD_RUN_MS = 30_000L
        const val GIVE_UP_MS = 30 * 60_000L
        const val SAY_WHY_MS = 20_000L
        private const val ASLEEP_MS = 10_000L

        /** None, 1, 2, 4, 8, 15 and then every 30 seconds. */
        private val WAITS_S = longArrayOf(0, 1, 2, 4, 8, 15, 30)
    }
}
