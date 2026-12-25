package tv.enktel.app.data.hub

import tv.enktel.app.data.db.Channel

/**
 * Which channels the Media Hub reads, in the order it shows them.
 *
 * The hub used to take the viewer's favourites plus the first 40 channels in
 * playlist order, keep the ones with a guide id, and then drop every channel
 * that had nothing airing. On the EnkTel line the first 40 channels are
 * Australian, so for a viewer whose guide covers other countries every one of
 * them was dropped and the screen showed its heading over nothing at all.
 *
 * Now the lineup is built from channels known to have a programme on air
 * ([onAir], read from the guide itself), with the viewer's own channels first:
 *
 *  1. favourites, newest first;
 *  2. recently watched channels, most recent first;
 *  3. the rest of what is on air, in playlist order.
 *
 * Hidden channels, channels in a PIN-locked category, radio and channels with
 * no guide id are left out, and a station carried several times (HD, SD, a
 * city feed sharing one guide id) appears once, as its first copy.
 *
 * Pure on purpose: no Room, no Flow, no Android, so it can be tested.
 */
object HubLineup {

    fun build(
        favourites: List<Channel>,
        recent: List<Channel>,
        onAir: List<Channel>,
        hidden: Set<String> = emptySet(),
        isLocked: (Channel) -> Boolean = { false },
        limit: Int = 30,
    ): List<Channel> {
        if (limit <= 0) return emptyList()
        val out = ArrayList<Channel>(limit)
        val seenKeys = HashSet<String>()
        val seenGuides = HashSet<String>()
        for (ch in sequenceOf(favourites, recent, onAir).flatMap { it.asSequence() }) {
            if (out.size >= limit) break
            val guide = ch.epgId.trim()
            if (guide.isEmpty() || ch.isRadio) continue
            if (ch.key in hidden || isLocked(ch)) continue
            if (!seenKeys.add(ch.key)) continue
            if (!seenGuides.add(guide.lowercase())) continue
            out += ch
        }
        return out
    }
}
