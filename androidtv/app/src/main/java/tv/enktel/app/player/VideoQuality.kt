package tv.enktel.app.player

/**
 * What the quality menu and the stats overlay say about picture quality.
 *
 * ### The bug this exists to fix
 *
 * The menu ticked "Auto" only when no quality was playing. While the player
 * adapts it reports every quality it may switch between as chosen, so on Auto
 * the menu showed each of them ticked and Auto itself not, and picking Auto
 * changed nothing anybody could see. And a channel that comes in one quality,
 * which is what most panels serve, looked the same as one that would not adapt.
 *
 * Pure. See VideoQualityTest.
 */
object VideoQuality {

    /** The menu's rows: nothing is ticked but what the viewer picked. */
    fun rows(tracks: List<TrackChoice>, auto: Boolean): List<TrackChoice> =
        if (auto) tracks.map { it.copy(selected = false) } else tracks

    /** The label of the row that lets the player choose. */
    fun autoLabel(auto: Boolean, height: Int, count: Int): String =
        if (auto && count > 1 && height > 0) "Auto (now ${height}p)" else "Auto (adaptive)"

    /** A line under the title, or null when the rows speak for themselves. */
    fun note(count: Int, container: String): String? = when {
        count != 1 -> null
        container == "HLS" -> "The provider sends this in one quality, so there is nothing to switch to on a slow connection."
        else -> "There is one quality. Switching by connection speed needs HLS and a provider that sends several."
    }

    /** The stats overlay's line. */
    fun describe(count: Int, auto: Boolean): String = when {
        count <= 0 -> "—"
        count == 1 -> "one, nothing to switch to"
        auto -> "auto, $count to switch between"
        else -> "picked by hand, 1 of $count"
    }
}
