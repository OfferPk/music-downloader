package com.offerpk.musicdownloader.download

/**
 * Podcast Up Next (v4.62 slice A): the user's own
 * listening order for podcast episodes only.
 *
 * Duplicate audit first: the library Up Next drag
 * (QueueReorder / NowPlayingScreen, v2.21+) orders
 * Songs / Naat / Qawwali playback and never touches
 * podcast episodes; the podcast download queue
 * (PodcastDownloadManager) orders downloads, not
 * listening; Catch-up (v4.59 slice C) only suggests
 * a budget pack and stores no order. None of them
 * gives podcast episodes a persistent, user-ordered
 * Up Next, so this planner is that missing piece
 * and nothing shipped is rebuilt.
 *
 * Rules, all pure and local:
 * - only an explicit user tap adds an episode;
 *   nothing auto-adds, and a played (suni hui)
 *   episode can never enter or re-enter by itself;
 * - finishing / marking played clears the Up Next
 *   slot only — the episode row, its download and
 *   its resume history are never deleted here;
 * - pinned episodes form the top segment in their
 *   own order; drag / arrows move a row inside its
 *   own segment only, never across the pin line;
 * - order + pin live on the episode row itself
 *   ([PodcastEpisode.upNextOrder] /
 *   [PodcastEpisode.upNextPinned]) and persist in
 *   the existing local episode store, so a restart
 *   restores the exact queue. No key, taste or
 *   listening history is read or sent anywhere.
 */
object PodcastUpNextPlanner {

    /** One Up Next row plus its remaining time. */
    data class Item(
        val episode: PodcastEpisode,
        /** Null = duration unknown, never invented. */
        val remainingMs: Long?,
    )

    data class Summary(
        val items: List<Item>,
        /** Sum of known remaining times only. */
        val totalRemainingMs: Long,
        /** Rows whose length is not known yet. */
        val unknownDurationCount: Int,
        val pinnedCount: Int,
    )

    /** True when [episode] may sit in Up Next. */
    fun isEligible(episode: PodcastEpisode): Boolean =
        !episode.played

    /** True when [episode] is in Up Next right now. */
    fun isQueued(episode: PodcastEpisode): Boolean =
        isEligible(episode) && episode.upNextOrder >= 0

    /**
     * The queue in listening order: pinned segment
     * first, then the rest, each by stored order.
     * Played rows and duplicate/gap orders from a
     * hand-edited save can never show twice.
     */
    fun queue(
        episodes: List<PodcastEpisode>,
    ): List<PodcastEpisode> = episodes
        .filter { isQueued(it) }
        .distinctBy { it.id }
        .sortedWith(
            compareByDescending<PodcastEpisode> {
                it.upNextPinned
            }.thenBy { it.upNextOrder }
                .thenBy { it.addedAtMs }
                .thenBy { it.id },
        )

    /** Queue + bacha kul waqt (known lengths only). */
    fun summary(
        episodes: List<PodcastEpisode>,
    ): Summary {
        val items = queue(episodes).map { episode ->
            Item(
                episode = episode,
                remainingMs = PodcastEpisodePlanner
                    .remainingMs(episode),
            )
        }
        return Summary(
            items = items,
            totalRemainingMs = items
                .mapNotNull { it.remainingMs }
                .sumOf { it.coerceAtLeast(0L) },
            unknownDurationCount = items.count {
                it.remainingMs == null
            },
            pinnedCount = items.count {
                it.episode.upNextPinned
            },
        )
    }

    /**
     * Rewrite orders as 0..n-1 in queue order and
     * clear the slot of every played / unqueued row.
     * Episode rows themselves are never removed.
     */
    fun normalize(
        episodes: List<PodcastEpisode>,
    ): List<PodcastEpisode> {
        val orderById = queue(episodes)
            .mapIndexed { index, episode ->
                episode.id to index
            }.toMap()
        return episodes.map { episode ->
            val order = orderById[episode.id]
            if (order == null) {
                if (episode.upNextOrder < 0 &&
                    !episode.upNextPinned
                ) {
                    episode
                } else {
                    episode.copy(
                        upNextOrder = -1,
                        upNextPinned = false,
                    )
                }
            } else if (episode.upNextOrder == order) {
                episode
            } else {
                episode.copy(upNextOrder = order)
            }
        }
    }

    /**
     * Add one episode at the end (explicit tap
     * only). Played, unknown or already-queued ids
     * change nothing — no duplicate row, ever.
     */
    fun add(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> {
        val base = normalize(episodes)
        val target = base.firstOrNull { it.id == id }
            ?: return base
        if (!isEligible(target) || isQueued(target)) {
            return base
        }
        // Append after the normalised queue, so a
        // gap left by a finished episode can never
        // tie the new row with an existing one.
        val nextOrder = queue(base).size
        return normalize(
            base.map { episode ->
                if (episode.id == id) {
                    episode.copy(
                        upNextOrder = nextOrder,
                        upNextPinned = false,
                    )
                } else {
                    episode
                }
            },
        )
    }

    /**
     * Take one episode out of Up Next. This is not
     * a delete: the row, download and played state
     * stay exactly as they were.
     */
    fun remove(
        episodes: List<PodcastEpisode>,
        id: String,
    ): List<PodcastEpisode> = normalize(
        episodes.map { episode ->
            if (episode.id == id) {
                episode.copy(
                    upNextOrder = -1,
                    upNextPinned = false,
                )
            } else {
                episode
            }
        },
    )

    /**
     * Pin / unpin one queued episode. Pinning joins
     * the end of the pinned segment; unpinning
     * joins the front of the unpinned segment, so
     * the row stays as close to its place as the
     * segment rule allows. A played or unqueued
     * episode cannot be pinned into the queue.
     */
    fun setPinned(
        episodes: List<PodcastEpisode>,
        id: String,
        pinned: Boolean,
    ): List<PodcastEpisode> {
        val current = queue(episodes)
        val target = current.firstOrNull { it.id == id }
            ?: return normalize(episodes)
        if (target.upNextPinned == pinned) {
            return normalize(episodes)
        }
        val rest = current.filter { it.id != id }
        val pinnedRest = rest.filter { it.upNextPinned }
        val unpinnedRest = rest.filter { !it.upNextPinned }
        val reordered = if (pinned) {
            pinnedRest + target.copy(upNextPinned = true) +
                unpinnedRest
        } else {
            pinnedRest + target.copy(upNextPinned = false) +
                unpinnedRest
        }
        return applyOrder(episodes, reordered)
    }

    /**
     * Move one queued episode to [toIndex] in the
     * queue, clamped inside its own pin segment:
     * a drag can never push a pinned row below the
     * pin line or an unpinned row above it.
     */
    fun move(
        episodes: List<PodcastEpisode>,
        id: String,
        toIndex: Int,
    ): List<PodcastEpisode> {
        val current = queue(episodes)
        val from = current.indexOfFirst { it.id == id }
        if (from < 0) return normalize(episodes)
        val pinnedCount = current.count { it.upNextPinned }
        val segment = if (current[from].upNextPinned) {
            0 until pinnedCount
        } else {
            pinnedCount until current.size
        }
        val target = toIndex.coerceIn(
            segment.first, segment.last,
        )
        if (target == from) return normalize(episodes)
        val reordered = current.toMutableList().apply {
            add(target, removeAt(from))
        }
        return applyOrder(episodes, reordered)
    }

    /** One-step move for arrows / TalkBack / drag. */
    fun moveBy(
        episodes: List<PodcastEpisode>,
        id: String,
        delta: Int,
    ): List<PodcastEpisode> {
        val from = queue(episodes)
            .indexOfFirst { it.id == id }
        if (from < 0 || delta == 0) {
            return normalize(episodes)
        }
        return move(episodes, id, from + delta)
    }

    /** Can [id] move one step in [delta] direction? */
    fun canMoveBy(
        episodes: List<PodcastEpisode>,
        id: String,
        delta: Int,
    ): Boolean {
        val current = queue(episodes)
        val from = current.indexOfFirst { it.id == id }
        if (from < 0 || delta == 0) return false
        val to = from + delta
        return to in current.indices &&
            current[to].upNextPinned ==
            current[from].upNextPinned
    }

    private fun applyOrder(
        episodes: List<PodcastEpisode>,
        ordered: List<PodcastEpisode>,
    ): List<PodcastEpisode> {
        val byId = ordered.associateBy { it.id }
        val orderById = ordered
            .mapIndexed { index, episode ->
                episode.id to index
            }.toMap()
        return episodes.map { episode ->
            val queued = byId[episode.id]
            if (queued == null) {
                if (episode.upNextOrder < 0 &&
                    !episode.upNextPinned
                ) {
                    episode
                } else {
                    episode.copy(
                        upNextOrder = -1,
                        upNextPinned = false,
                    )
                }
            } else {
                episode.copy(
                    upNextOrder = orderById.getValue(
                        episode.id,
                    ),
                    upNextPinned = queued.upNextPinned,
                )
            }
        }
    }
}
