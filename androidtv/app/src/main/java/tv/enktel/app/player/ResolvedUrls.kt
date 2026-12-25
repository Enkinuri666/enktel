package tv.enktel.app.player

/**
 * Where a film's address redirects to, remembered so each range request does
 * not ask the panel again.
 *
 * ### Why
 *
 * An Xtream film address (`/movie/user/pass/123.mkv`) answers with a redirect
 * to the server that actually holds the file, usually with a token in the
 * address. The panel is slow to answer that redirect: a phone on 1.112.3
 * showed 1.1 s before the first byte of every request. The film is fetched in
 * byte ranges, and before this every range went through the panel again, so
 * each 4 MB paid that second on top of its own download. On a line that
 * allows one connection the ranges went one after another, and the film
 * downloaded at 1.8–4.3 Mbps against a picture that needs more: the buffer
 * ran out 16 times in five minutes.
 *
 * ### How
 *
 * After the first response, [remember] keeps the address the redirect landed
 * on. Later requests for the same film, chunks and seeks alike, go straight
 * there ([lookup]). Tokens expire, and some panels hand out single-use ones,
 * so a resolved address that fails is [forget]-ed and the request goes back
 * through the panel. If reuse fails for a film once, it stays off for that
 * film ([isReusable]), so a single-use token costs one failed request, not
 * one per chunk.
 *
 * Pure Kotlin, with the clock passed in, so it is tested on the JVM.
 */
object ResolvedUrls {

    /** How long a resolved address is trusted before the panel is asked again. */
    const val TTL_MS = 10 * 60 * 1000L

    /** Kept small: one entry per film played recently, not a history. */
    const val MAX_ENTRIES = 32

    private data class Entry(val resolved: String, val atMs: Long)

    // Plain collections behind one lock: ConcurrentHashMap.newKeySet and the
    // two-argument remove need API 24, and the app runs from API 23. A film
    // touches this a few times a minute, so the lock costs nothing.
    private val entries = HashMap<String, Entry>()
    private val noReuse = HashSet<String>()

    /** The address to request for [original] right now, or null to go through the panel. */
    @Synchronized
    fun lookup(original: String, nowMs: Long): String? {
        if (original in noReuse) return null
        val e = entries[original] ?: return null
        if (nowMs - e.atMs > TTL_MS) {
            entries.remove(original)
            return null
        }
        return e.resolved
    }

    /** [original] redirected to [resolved]. A response that did not redirect is not kept. */
    @Synchronized
    fun remember(original: String, resolved: String, nowMs: Long) {
        if (resolved == original || original in noReuse) return
        if (entries.size >= MAX_ENTRIES && !entries.containsKey(original)) {
            entries.minByOrNull { it.value.atMs }?.let { entries.remove(it.key) }
        }
        entries[original] = Entry(resolved, nowMs)
    }

    /** The resolved address for [original] failed: go through the panel, and do not reuse it again. */
    @Synchronized
    fun forget(original: String) {
        entries.remove(original)
        noReuse += original
    }

    @Synchronized
    fun isReusable(original: String): Boolean = original !in noReuse

    /** For tests. A profile switch needs nothing: its films have other addresses. */
    @Synchronized
    fun clear() {
        entries.clear()
        noReuse.clear()
    }
}
