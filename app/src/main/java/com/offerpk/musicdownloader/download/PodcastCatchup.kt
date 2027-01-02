package com.offerpk.musicdownloader.download

/**
 * Podcast catch-up pack (v4.59 slice C).
 *
 * Pure and local only: given the episodes already on
 * the phone and a 15 / 30 / 60 minute budget, pack the
 * oldest unplayed episodes whose remaining time fits
 * inside the budget. No network, no AI service, no store,
 * and nothing is downloaded, deleted or marked — the
 * plan only reads the episode rows it is handed, and
 * playback stays with the existing episode play path.
 * Episodes stay podcast-only; no Songs / Naat /
 * Qawwali row can enter this planner.
 */
enum class PodcastCatchupBudget(val minutes: Int) {
    FIFTEEN(15),
    THIRTY(30),
    SIXTY(60),
    ;

    val budgetMs: Long get() = minutes * 60_000L

    companion object {
        /** The budget for a saved minute choice, else 30. */
        fun fromMinutes(minutes: Int): PodcastCatchupBudget =
            entries.firstOrNull { it.minutes == minutes }
                ?: THIRTY
    }
}

/** One packed episode with its real remaining time. */
data class PodcastCatchupItem(
    val episode: PodcastEpisode,
    val remainingMs: Long,
)

/**
 * One catch-up plan. [totalRemainingMs] never passes
 * the budget. The left-out counts are kept separate so
 * the screen can say plainly why an episode is not in
 * the pack:
 * - [oversizeCount]: remaining time longer than the
 *   whole budget, so it can never fit this choice.
 * - [notFittedCount]: short enough for the budget, but
 *   longer than the time left after older episodes
 *   packed first (a shorter later episode may still
 *   pack — the greedy skip).
 * - [unknownDurationCount]: no known length, counted
 *   but never packed, so no made-up time is promised.
 */
data class PodcastCatchupPlan(
    val budget: PodcastCatchupBudget,
    val items: List<PodcastCatchupItem>,
    val totalRemainingMs: Long,
    val remainingBudgetMs: Long,
    val eligibleCount: Int,
    val oversizeCount: Int,
    val notFittedCount: Int,
    val unknownDurationCount: Int,
) {
    val packedCount: Int get() = items.size
}

object PodcastCatchupPlanner {

    /**
     * Heard share at or above which an episode is no
     * longer catch-up material: 20% listened excludes,
     * just under 20% still packs by remaining time.
     */
    const val LISTENED_EXCLUDE_PERCENT = 20

    /**
     * True when [episode] has been heard at least 20%.
     * Integer maths only: position / duration >= 1 / 5
     * exactly when position >= ceil(duration / 5), so
     * the boundary never wobbles on float rounding and
     * huge values cannot overflow. Unknown duration is
     * never "listened" here — it is counted separately.
     */
    fun listenedAtLeast20Percent(
        episode: PodcastEpisode,
    ): Boolean {
        if (episode.durationMs <= 0L) return false
        val position = episode.positionMs.coerceAtLeast(0L)
        val threshold = (episode.durationMs + 4L) / 5L
        return position >= threshold
    }

    /**
     * Real remaining time, or null while the duration
     * is unknown — never an invented number.
     */
    fun remainingMs(episode: PodcastEpisode): Long? {
        if (episode.durationMs <= 0L) return null
        return episode.durationMs - episode.positionMs
            .coerceIn(0L, episode.durationMs)
    }

    /**
     * Build the pack for [budget] from [episodes].
     *
     * Order of the rules, exactly:
     * 1. Duplicate ids dedupe, first row wins.
     * 2. Played and user-deleted episodes are out.
     * 3. Unknown duration is counted, never packed.
     * 4. Heard 20% or more is out.
     * 5. The rest sort oldest first; an episode with
     *    no added date (addedAtMs <= 0) goes after
     *    every dated one, keeping its list order among
     *    the undated (equal dates keep list order too).
     * 6. Greedy pack by remaining time: an episode
     *    that does not fit the time left is skipped,
     *    and a shorter later episode may still pack.
     *    The packed total never passes the budget.
     *
     * The input list and its episodes are never changed.
     */
    fun plan(
        episodes: List<PodcastEpisode>,
        budget: PodcastCatchupBudget,
    ): PodcastCatchupPlan {
        val seenIds = HashSet<String>()
        var unknownDurationCount = 0
        val candidates = ArrayList<PodcastCatchupItem>()
        for (episode in episodes) {
            if (!seenIds.add(episode.id)) continue
            if (episode.played || episode.userDeleted) {
                continue
            }
            val remaining = remainingMs(episode)
            if (remaining == null) {
                unknownDurationCount++
                continue
            }
            if (listenedAtLeast20Percent(episode)) {
                continue
            }
            candidates.add(
                PodcastCatchupItem(episode, remaining),
            )
        }
        // Stable sort: dated oldest first, undated last,
        // ties keep the order the list already had.
        val oldestFirst = candidates.sortedWith(
            compareBy { item ->
                val added = item.episode.addedAtMs
                if (added > 0L) added else Long.MAX_VALUE
            },
        )
        val budgetMs = budget.budgetMs
        var remainingBudgetMs = budgetMs
        var oversizeCount = 0
        var notFittedCount = 0
        val packed = ArrayList<PodcastCatchupItem>()
        for (item in oldestFirst) {
            when {
                item.remainingMs > budgetMs ->
                    oversizeCount++
                item.remainingMs <= remainingBudgetMs -> {
                    packed.add(item)
                    remainingBudgetMs -= item.remainingMs
                }
                else -> notFittedCount++
            }
        }
        return PodcastCatchupPlan(
            budget = budget,
            items = packed,
            totalRemainingMs = budgetMs - remainingBudgetMs,
            remainingBudgetMs = remainingBudgetMs,
            eligibleCount = candidates.size +
                unknownDurationCount,
            oversizeCount = oversizeCount,
            notFittedCount = notFittedCount,
            unknownDurationCount = unknownDurationCount,
        )
    }
}
