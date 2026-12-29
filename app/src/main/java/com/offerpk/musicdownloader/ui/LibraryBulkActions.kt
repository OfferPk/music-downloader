package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.BackupMissingDownloadPlanner
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.LibraryImportPlanner
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.ShareDownloadOutcome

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

/**
 * One selected row whose audio file is really gone and
 * which can honestly be re-downloaded (v4.36): a clean
 * YouTube id in its own recorded section. The download
 * goes through the ordinary engine gates for exactly
 * this category — no override is ever attached here.
 */
data class BulkRedownloadItem(
    val songId: Long,
    val videoId: String,
    val category: ContentCategory,
    val title: String,
) {
    val watchUrl: String
        get() = "https://www.youtube.com/watch?v=$videoId"
}

/**
 * Selection missing-file re-download plan (v4.36).
 * Every selected row lands in exactly one bucket, so
 * items + present + notDownloadable + unknownCategory
 * always equals [selectedCount] — the confirm dialog
 * can name every skip instead of silently dropping it.
 */
data class BulkRedownloadPlan(
    val items: List<BulkRedownloadItem>,
    /** File really there (reference paths included). */
    val presentCount: Int,
    /** Missing, but no honest YouTube link rebuilds. */
    val notDownloadableCount: Int,
    /** Missing, but the stored section is unknown. */
    val unknownCategoryCount: Int,
    val selectedCount: Int,
) {
    val skipCount: Int
        get() = presentCount + notDownloadableCount +
            unknownCategoryCount

    /** Items per section, only sections present. */
    fun countsByCategory(): Map<ContentCategory, Int> {
        val counts = LinkedHashMap<ContentCategory, Int>()
        for (item in items) {
            counts[item.category] =
                (counts[item.category] ?: 0) + 1
        }
        return counts
    }
}

/** Counted engine answers for one submitted plan. */
data class BulkRedownloadOutcomes(
    val queued: Int,
    val held: Int,
    val already: Int,
    val notStarted: Int,
    /** Song ids the engine took in; only these leave
     *  the selection. Skipped / refused rows stay
     *  selected so the user still sees what is left. */
    val acceptedSongIds: Set<Long>,
) {
    val total: Int
        get() = queued + held + already + notStarted
}

object LibraryMissingRedownloadPlanner {

    /**
     * Present truth, same rule as the repository's
     * audioFileExists: a reference-imported track
     * (content://) counts as present — this layer
     * cannot probe the SAF uri, and re-downloading
     * over a healthy reference would be a lie. A
     * plain path is present only as a non-empty file.
     * [isNonEmptyFile] is injected so planning stays
     * pure; the screen passes the real file check.
     */
    fun isPresent(
        song: Song,
        isNonEmptyFile: (String) -> Boolean,
    ): Boolean =
        LibraryImportPlanner.isReferencePath(song.filePath) ||
            isNonEmptyFile(song.filePath)

    /**
     * Bucket the selection. Order per row: present
     * first (a present row is skipped whatever its id
     * or section says), then strict section (unknown
     * never reads as Songs), then the clean-id rule
     * reused from the backup missing planner.
     *
     * Deliberately NO tombstone check: a tombstone
     * stops the AI auto-downloader re-fetching a
     * deleted AI song by itself; here the user
     * explicitly selected their own library row and
     * tapped re-download, so their tap wins and no
     * tombstone is consulted or written.
     *
     * Duplicate rows of one (videoId, category) pair
     * stay separate items: the engine dedupes the
     * pair and answers ALREADY_QUEUED for the second,
     * which the outcome count reports honestly.
     */
    fun plan(
        selected: List<Song>,
        isNonEmptyFile: (String) -> Boolean,
    ): BulkRedownloadPlan {
        val items = mutableListOf<BulkRedownloadItem>()
        var present = 0
        var notDownloadable = 0
        var unknownCategory = 0
        for (song in selected) {
            if (isPresent(song, isNonEmptyFile)) {
                present++
                continue
            }
            val category =
                ContentCategory.parseStrict(song.category)
            if (category == null) {
                unknownCategory++
                continue
            }
            val videoId = song.videoId.trim()
            if (!BackupMissingDownloadPlanner
                    .isCleanYouTubeVideoId(videoId)
            ) {
                notDownloadable++
                continue
            }
            items += BulkRedownloadItem(
                songId = song.id,
                videoId = videoId,
                category = category,
                title = song.title,
            )
        }
        return BulkRedownloadPlan(
            items = items,
            presentCount = present,
            notDownloadableCount = notDownloadable,
            unknownCategoryCount = unknownCategory,
            selectedCount = selected.size,
        )
    }

    /** True when the engine took the item in. */
    fun accepted(outcome: ShareDownloadOutcome): Boolean =
        outcome != ShareDownloadOutcome.NOT_STARTED &&
            outcome != ShareDownloadOutcome.PAUSED_NOT_SAVED &&
            outcome != ShareDownloadOutcome.HELD_REFUSED_FULL

    /**
     * Count the engine's answers, paired back to the
     * exact items submitted. An answer list shorter
     * than the items (a submit that stopped early)
     * counts the unanswered rest as not started —
     * never as queued.
     */
    fun countOutcomes(
        items: List<BulkRedownloadItem>,
        outcomes: List<ShareDownloadOutcome>,
    ): BulkRedownloadOutcomes {
        var queued = 0
        var held = 0
        var already = 0
        var notStarted = 0
        val acceptedIds = LinkedHashSet<Long>()
        items.forEachIndexed { index, item ->
            val outcome = outcomes.getOrNull(index)
            when (outcome) {
                ShareDownloadOutcome.QUEUED,
                ShareDownloadOutcome.CHECKING_DUPLICATE,
                -> queued++
                ShareDownloadOutcome.WAITING_WIFI,
                ShareDownloadOutcome.WAITING_BUDGET,
                ShareDownloadOutcome.WAITING_SCHEDULE,
                ShareDownloadOutcome.HELD_SAVED,
                -> held++
                ShareDownloadOutcome.ALREADY_QUEUED ->
                    already++
                ShareDownloadOutcome.PAUSED_NOT_SAVED,
                ShareDownloadOutcome.HELD_REFUSED_FULL,
                ShareDownloadOutcome.NOT_STARTED,
                null,
                -> notStarted++
            }
            if (outcome != null && accepted(outcome)) {
                acceptedIds += item.songId
            }
        }
        return BulkRedownloadOutcomes(
            queued = queued,
            held = held,
            already = already,
            notStarted = notStarted,
            acceptedSongIds = acceptedIds,
        )
    }

    /**
     * Selection after a submit: only accepted rows
     * leave. Present / not-downloadable / unknown /
     * not-started rows stay selected, exactly as
     * they were before the tap.
     */
    fun remainingSelection(
        selectedIds: Set<Long>,
        acceptedSongIds: Set<Long>,
    ): Set<Long> = selectedIds - acceptedSongIds
}
