package tv.enktel.app.data.repo

/**
 * How far a viewer has got through the episodes of a series.
 *
 * The series page knew nothing about this: every episode row looked identical
 * whether you had watched it, were halfway through it, or had never opened it,
 * so the one question somebody scanning a season actually has — "where was I?"
 * — the page could not answer. The player has stored a resume point per episode
 * all along; this folds those points into a per-episode mark and works out
 * which episode a single "Continue" button should play.
 *
 * Pure over a map of resume points, so "finished", "half-watched" and "the
 * next one to play" are decided by testable arithmetic and not by whatever
 * order the rows happened to come back in.
 */
object EpisodeProgress {

    /**
     * One episode's state, as the row should draw it.
     *
     * [percent] is null when there is nothing to draw a bar from (never opened,
     * or a stream whose duration was never known); [finished] folds in
     * ResumePolicy so a title watched to the credits reads as done rather than
     * as "94% — resume".
     */
    data class Mark(
        val percent: Int?,
        val finished: Boolean,
    ) {
        /** In progress and worth offering a resume from. */
        val inProgress: Boolean get() = !finished && percent != null && percent > 0
    }

    /** The mark for one resume point. */
    fun mark(positionMs: Long, durationMs: Long): Mark = Mark(
        percent = ResumePolicy.percent(positionMs, durationMs),
        finished = ResumePolicy.isFinished(positionMs, durationMs),
    )

    /**
     * The episode a single "Continue" button should play.
     *
     * Preference order, over the episodes in natural (season, then episode)
     * order:
     *  1. the first episode currently in progress — pick up where you stopped;
     *  2. otherwise the first episode after the last finished one — the next
     *     one to start, which is what "Continue" means once a run is clean;
     *  3. otherwise null — nothing watched (the page's Play covers a cold
     *     start) or the whole series is finished (offer nothing rather than
     *     loop the viewer back to the pilot).
     *
     * [progressByRefId] is keyed on the episode id, as the resume rows are.
     */
    fun nextToWatch(
        seasons: Map<Int, List<EpisodeInfo>>,
        progressByRefId: Map<Long, Mark>,
    ): EpisodeInfo? {
        val flat = seasons.keys.sorted().flatMap { seasons[it].orEmpty() }
        if (flat.isEmpty()) return null

        // 1 — resume the first episode left part-watched.
        flat.firstOrNull { progressByRefId[it.id]?.inProgress == true }?.let { return it }

        // 2 — the one after the last finished episode.
        val lastFinished = flat.indexOfLast { progressByRefId[it.id]?.finished == true }
        if (lastFinished >= 0) return flat.getOrNull(lastFinished + 1)

        // 3 — nothing started, or everything finished.
        return null
    }

    /**
     * A short label for the resume control, e.g. "Resume S2 E4" or
     * "Continue S1 E3". "Resume" when that episode is part-watched, "Continue"
     * when it is the next one to start.
     */
    fun label(e: EpisodeInfo, mark: Mark?): String {
        val verb = if (mark?.inProgress == true) "Resume" else "Continue"
        return "$verb S${e.season} E${e.episode}"
    }
}
