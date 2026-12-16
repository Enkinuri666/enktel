package tv.enktel.app.data.epg

/**
 * What a panel writes in a channel's EPG id when it has none.
 *
 * Xtream panels very often send `dummy.epg` (or "null", "none", "0") rather than
 * an empty `epg_channel_id`. Kept as an id, every such channel shares one id
 * the guide never carries, so they all read "epg-id not in guide" and the
 * matcher treated them as channels whose id was merely stale. Read here as the
 * blank it means.
 */
object EpgIds {

    private val PLACEHOLDERS = setOf(
        "dummy.epg", "dummy", "null", "none", "no", "noepg", "no.epg", "no-epg", "0", "-", "n/a", "na", "epg",
    )

    /** [raw] trimmed, or "" when it is a placeholder for "no guide". */
    fun clean(raw: String?): String {
        val id = raw?.trim().orEmpty()
        return if (id.lowercase() in PLACEHOLDERS) "" else id
    }
}
