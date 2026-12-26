package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song

/**
 * Shuffle-off deterministic restoration (v3.72).
 *
 * The old toggle sorted the upcoming tracks by title when
 * shuffle went off, because the queue's original order was
 * kept nowhere: a playlist the user built in a deliberate
 * order, or a section queue in favourites-first library
 * order, came back alphabetical instead of as it was.
 *
 * A [ShuffleBaseline] is that original order, captured when
 * a shuffled queue is built (or when shuffle is switched on
 * over a playing queue): the full queue's ids in order, plus
 * the categories it held. Switching shuffle off then puts
 * the still-upcoming tracks back in baseline order.
 *
 * Rules, pure and testable:
 *  - The result is always an exact permutation of the
 *    upcoming tracks: nothing is dropped, added or
 *    duplicated, duplicate entries included (occurrences
 *    are matched by count, in baseline order).
 *  - Tracks inserted while shuffled (Play Next / Add to
 *    Queue) have no baseline place; they keep their
 *    relative order after the restored tracks instead of
 *    being scattered or lost.
 *  - Tracks removed or already played simply leave the
 *    baseline; the rest still restore around the gap.
 *  - A stale baseline is refused (null): if the upcoming
 *    tracks hold a category the baseline never held, or
 *    fewer than half of them come from the baseline, the
 *    queue in front of us is not the queue the baseline
 *    was captured from (a car/Bluetooth queue started
 *    elsewhere, say) and the caller falls back to the old
 *    deterministic title order rather than reordering a
 *    stranger's queue by a dead queue's order.
 *  - Category scope is never widened here: this only
 *    reorders the upcoming list it is handed, so a section
 *    queue stays its section and an intentional mixed
 *    playlist stays exactly that playlist.
 */
data class ShuffleBaseline(
    /** Full queue ids in original (un-shuffled) order. */
    val queueIds: List<Long>,
    /** Categories the captured queue held. */
    val categories: Set<String>,
)

object ShuffleOffRestorationPolicy {

    /** Capture [queue] as the order shuffle-off returns to. */
    fun capture(queue: List<Song>): ShuffleBaseline? {
        if (queue.isEmpty()) return null
        return ShuffleBaseline(
            queueIds = queue.map { it.id },
            categories = queue.map { it.category }.toSet(),
        )
    }

    /**
     * [upcoming] restored to [baseline] order, or null when
     * the baseline is missing/stale for this upcoming list.
     */
    fun restoreUpcoming(
        upcoming: List<Song>,
        baseline: ShuffleBaseline?,
    ): List<Song>? {
        if (upcoming.isEmpty() || baseline == null) return null
        if (baseline.queueIds.isEmpty()) return null
        // A category the baseline never held means this is
        // not the captured queue (or it was edited across
        // sections, which the queue guards already refuse
        // for section queues; a mixed playlist's categories
        // are all in its baseline by construction).
        if (upcoming.any { it.category !in baseline.categories }) {
            return null
        }
        // Occurrence-aware matching: each baseline id claims
        // the first still-unclaimed upcoming copy of itself.
        val unclaimed = upcoming.toMutableList()
        val restored = ArrayList<Song>(upcoming.size)
        for (id in baseline.queueIds) {
            val index = unclaimed.indexOfFirst { it.id == id }
            if (index >= 0) {
                restored += unclaimed.removeAt(index)
            }
        }
        // Stale-baseline guard: most of what is upcoming
        // must come from the baseline, otherwise this queue
        // was built elsewhere and title order is honester.
        if (restored.size * 2 < upcoming.size) return null
        // Newcomers inserted while shuffled keep their
        // relative order after the restored tracks.
        return restored + unclaimed
    }

    /**
     * The fallback when no baseline applies: title order,
     * ties broken by id so the result is deterministic
     * (the old sort left equal titles in shuffled order).
     */
    fun titleOrder(upcoming: List<Song>): List<Song> =
        upcoming.sortedWith(
            compareBy<Song> { it.title.lowercase() }
                .thenBy { it.id },
        )
}
