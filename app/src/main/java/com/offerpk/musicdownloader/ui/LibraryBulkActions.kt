package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song

/**
 * Pure planning behind Library multi-select bulk actions (v2.53).
 *
 * Safety contract: there is deliberately NO bulk delete here — no
 * plan in this file can remove a song row or an audio file. Bulk
 * actions are favourite / unfavourite, add to a playlist, and move
 * to another section, all reversible or confirmation-gated.
 *
 * Category isolation: a selection may span sections (select in
 * Songs, switch tab, select in Naat), so every plan reports the
 * source-category mix and the UI warns before a category change.
 * Nothing here touches the playback queue: queue rebuild rules
 * stay in QueueHelper, which filters section queues to one
 * category and treats a user-built playlist as an intentional
 * list. A bulk category move therefore only changes stored
 * categories (and folders); the currently playing queue is left
 * exactly as it is, and the next rebuilt queue follows the new
 * sections.
 */
internal object LibraryBulkSelection {

    /** Toggle one id; returns a new set, input untouched. */
    fun toggle(selected: Set<Long>, id: Long): Set<Long> =
        if (id in selected) selected - id else selected + id

    /**
     * Add every id in the currently shown (section + filter +
     * search) list. Existing selections from other sections are
     * kept, which is how a mixed-category selection can arise —
     * the UI warns about that mix before a category change.
     */
    fun selectAllShown(
        selected: Set<Long>,
        shown: List<Song>,
    ): Set<Long> = selected + shown.map { it.id }

    /** Drop ids that no longer exist (deleted elsewhere). */
    fun prune(selected: Set<Long>, songs: List<Song>): Set<Long> {
        if (selected.isEmpty()) return selected
        val existing = songs.mapTo(HashSet()) { it.id }
        return selected.filterTo(LinkedHashSet()) { it in existing }
    }

    /**
     * The selected songs in library order (the order [songs]
     * arrives in), each once, unknown ids ignored.
     */
    fun selectedSongs(songs: List<Song>, selected: Set<Long>): List<Song> =
        songs.filter { it.id in selected }

    /** Category name -> selected count, only categories present. */
    fun countsByCategory(selected: List<Song>): Map<String, Int> {
        val counts = LinkedHashMap<String, Int>()
        for (song in selected) {
            counts[song.category] = (counts[song.category] ?: 0) + 1
        }
        return counts
    }

    /** True when the selection spans more than one section. */
    fun isMixedCategory(selected: List<Song>): Boolean =
        selected.map { it.category }.distinct().size > 1
}

/** Which selected tracks a bulk favourite change actually touches. */
internal data class BulkFavouritePlan(
    val favourite: Boolean,
    /** Tracks whose flag will change, library order. */
    val toChange: List<Song>,
    /** Tracks already in the wanted state; left untouched so a
     *  favourite's original favouritedAt time is never reset. */
    val alreadyInState: Int,
)

internal data class BulkCategoryPlan(
    val target: ContentCategory,
    /** Tracks that will move to [target], library order. */
    val toMove: List<Song>,
    /** Tracks already in [target]; skipped, file untouched. */
    val alreadyThere: Int,
    /** Source mix of the whole selection, for the warning text. */
    val sourceCounts: Map<String, Int>,
) {
    val mixedSource: Boolean get() = sourceCounts.size > 1
    val totalSelected: Int get() = toMove.size + alreadyThere
}

internal object LibraryBulkPlanner {

    fun planFavourite(
        selected: List<Song>,
        favourite: Boolean,
    ): BulkFavouritePlan {
        val toChange = selected.filter { it.isFavourite != favourite }
        return BulkFavouritePlan(
            favourite = favourite,
            toChange = toChange,
            alreadyInState = selected.size - toChange.size,
        )
    }

    fun planCategoryChange(
        selected: List<Song>,
        target: ContentCategory,
    ): BulkCategoryPlan {
        val toMove = selected.distinctBy { it.id }
            .filter { it.category != target.name }
        return BulkCategoryPlan(
            target = target,
            toMove = toMove,
            alreadyThere = selected.size - toMove.size,
            sourceCounts = LibraryBulkSelection.countsByCategory(selected),
        )
    }

    /**
     * Playlist add order: library order, each song once. Whether
     * a song is already in the playlist is the repository's
     * duplicate guard (added/skipped counts), not decided here.
     * A playlist is an intentional list, so a mixed-category
     * selection may be added as-is; playback of that playlist
     * follows the intentional-list queue rule.
     */
    fun planPlaylistSongIds(selected: List<Song>): List<Long> =
        selected.map { it.id }.distinct()
}
