package tv.enktel.app.player

/**
 * The playback-speed steps the player cycles through.
 *
 * The cycle was 1 → 1.25 → 1.5 → 2 → 1 — every step faster than normal. There
 * was no way to slow a scene down, which is what speed control is most often
 * reached for on a mumbled line or a subtitle that flashes past. 0.75× is added
 * below normal, and the list is the single source of truth so the button label,
 * the cycle and any future picker all agree.
 *
 * Pure so the wrap-around (and the "unknown speed snaps back to 1×" guard) can
 * be tested instead of being discovered when a stored speed falls off the list.
 */
object PlaybackSpeeds {

    /** Ascending, with normal speed in the middle. */
    val STEPS: List<Float> = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

    /** Normal speed — where the cycle resets to and what a fresh player opens at. */
    const val NORMAL = 1f

    /**
     * The next speed after [current], wrapping round the end of [STEPS].
     *
     * A [current] that is not one of the steps (an old stored value, a float
     * that drifted) snaps to normal rather than being left off the cycle.
     */
    fun next(current: Float): Float {
        val i = STEPS.indexOfFirst { kotlin.math.abs(it - current) < 0.001f }
        if (i < 0) return NORMAL
        return STEPS[(i + 1) % STEPS.size]
    }

    /** "0.75x", "1x", "1.5x" — trailing zeros trimmed. */
    fun label(speed: Float): String {
        val s = if (speed % 1f == 0f) speed.toInt().toString() else speed.toString()
        return "${s}x"
    }
}
