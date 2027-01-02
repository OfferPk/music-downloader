package com.offerpk.musicdownloader.data

/**
 * Re-download protection (v2.94): merging a freshly downloaded
 * copy of a song the library already knows into its existing row.
 *
 * Before this, the download engine built a brand-new [Song] with
 * the existing row's id and saved it through an
 * INSERT-OR-REPLACE. SQLite implements REPLACE by deleting the
 * conflicting row first, and `library_songs` (playlist
 * membership) and `track_bookmarks` (bookmarks / chapters /
 * notes) both reference `songs.id` with ON DELETE CASCADE — so
 * re-downloading a song silently removed it from every playlist
 * and erased its bookmarks. The new row also reset everything
 * the user had built up on the old one: play count, last-played
 * time, favourite time, custom cover, edited album/year/genre,
 * and the thumbnail when the fresh download saved none.
 *
 * The rules here, kept pure so they are unit-testable:
 * - The existing row's identity and user state always survive:
 *   id, favourite + favourited-at, date added, resume point,
 *   play count, last played, custom cover, edited metadata.
 * - Only what the fresh download actually knows better moves:
 *   file path, quality label, source hash, category (already
 *   decided by the caller), duration, and the thumbnail when a
 *   fresh one was saved.
 * - Title/artist: fresh values win normally (a corrected upload
 *   title should show), but when the user has edited metadata
 *   (album / year / genre set — only the metadata editor writes
 *   those), their title/artist are part of that edit and are
 *   kept exactly.
 * - Loudness is cleared: the measurement was pinned to the old
 *   file's size/mtime, the file was just replaced, and the
 *   background scan re-measures. Keeping it would either be
 *   ignored by the pin check or, worse, applied to a different
 *   file that happens to share size and mtime.
 *
 * Saving the merged row must go through an UPDATE, never a
 * REPLACE insert — see [SongRepository.addSong].
 */
object RedownloadProtection {

    /** What a fresh download knows about the song. */
    data class Downloaded(
        val videoId: String,
        val title: String,
        val uploader: String,
        val durationSec: Long,
        val filePath: String,
        val thumbnailPath: String?,
        val qualityLabel: String?,
        val sourceHash: String?,
        val category: String,
    )

    /**
     * The row to save for a finished download: [existing] merged
     * with [fresh] when the song was already in the library, or
     * a plain new row (id 0) when it was not.
     */
    fun merge(existing: Song?, fresh: Downloaded, now: Long): Song {
        if (existing == null) {
            return Song(
                videoId = fresh.videoId,
                title = fresh.title,
                uploader = fresh.uploader,
                durationSec = fresh.durationSec,
                filePath = fresh.filePath,
                thumbnailPath = fresh.thumbnailPath,
                dateAdded = now,
                qualityLabel = fresh.qualityLabel,
                sourceHash = fresh.sourceHash,
                category = fresh.category,
            )
        }
        val userEditedMetadata = existing.album != null ||
            existing.releaseYear != null || existing.genre != null
        return existing.copy(
            videoId = fresh.videoId,
            title = if (userEditedMetadata) existing.title else fresh.title,
            uploader = if (userEditedMetadata) {
                existing.uploader
            } else {
                fresh.uploader
            },
            durationSec = fresh.durationSec.takeIf { it > 0L }
                ?: existing.durationSec,
            filePath = fresh.filePath,
            // A fresh cover wins; no fresh cover never erases the
            // one already on the phone.
            thumbnailPath = fresh.thumbnailPath ?: existing.thumbnailPath,
            qualityLabel = fresh.qualityLabel ?: existing.qualityLabel,
            sourceHash = fresh.sourceHash ?: existing.sourceHash,
            category = fresh.category,
            // The file was replaced; its loudness measurement is
            // unknown again until the background scan re-measures.
            loudnessLufs = null,
            loudnessPeakDbfs = null,
            loudnessMeasuredAt = null,
            loudnessFileSize = null,
            loudnessFileModifiedAt = null,
        )
    }
}

/**
 * Exact-category copy identity (v4.13). One videoId may
 * intentionally live in Songs and Naat at once; a
 * LIMIT-1 row must never be merged/moved into the
 * other section.
 */
object ExactCategoryCopyPolicy {
    fun exactCopy(
        copies: List<Song>,
        categoryName: String,
    ): Song? = copies.firstOrNull {
        it.category == categoryName
    }

    /** Duplicate dialog row: explicit section exact only. */
    fun duplicateCopy(
        copies: List<Song>,
        explicitCategoryName: String?,
    ): Song? = if (explicitCategoryName != null) {
        exactCopy(copies, explicitCategoryName)
    } else {
        // Deterministic auto choice: a sole Naat/Qawwali
        // copy is preserved, otherwise Songs, otherwise
        // the first known section in enum order.
        val nonSongs = copies.filter {
            it.category == "NAAT" || it.category == "QAWWALI"
        }
        if (nonSongs.size == 1 && copies.size == 1) {
            nonSongs.first()
        } else {
            listOf("SONGS", "NAAT", "QAWWALI")
                .firstNotNullOfOrNull { exactCopy(copies, it) }
                ?: copies.firstOrNull()
        }
    }

    fun hasOtherLiveCategory(
        copies: List<Song>,
        categoryName: String,
    ): Boolean = copies.any { it.category != categoryName }

    /**
     * Cross-section duplicate warning (v4.61 slice B).
     *
     * Duplicate audit: the v4.60 Link Doctor already
     * names a copy held in another section before
     * Download is tapped, and [duplicateCopy] already
     * raises the exact-section duplicate dialog at
     * submit time. The gap between them: an explicit
     * section submit whose only live copy sits in a
     * different section enqueued silently — Chief was
     * never told which section already holds it, and
     * never given the keep/cancel choice at the
     * moment it matters.
     *
     * This decision only names the other section(s).
     * It never moves, deletes or merges a copy, and
     * it never blocks: keeping both downloads a
     * separate copy into the chosen section exactly
     * as before (finish merges by exact category, so
     * the other section's row/file stay untouched),
     * and cancelling touches nothing at all.
     */
    data class CrossSectionWarning(
        /** Section Chief picked for this download. */
        val chosenSection: ContentCategory,
        /**
         * Live sections already holding the song,
         * distinct, in Songs/Naat/Qawwali order.
         * Never contains [chosenSection].
         */
        val existingSections: List<ContentCategory>,
        /** One live other-section copy, for its title. */
        val representative: Song,
    )

    /**
     * The warning to show at submit time, or null
     * when no cross-section choice exists:
     * - Auto (no chosen section): there is no
     *   "other" section to cross from; the existing
     *   auto duplicate dialog already governs.
     * - A live exact-section copy exists: the
     *   exact duplicate dialog governs, never two
     *   warnings for one tap.
     * - The other-section row's file is gone: it is
     *   not really held there, so no warning; the
     *   download repairs/creates the chosen copy
     *   and the stale row is left alone.
     * - An unknown stored category names no section
     *   and is never guessed as Songs.
     *
     * A stale exact-section row plus a live
     * other-section copy still warns: keeping both
     * repairs the chosen row, the other copy stays.
     */
    fun crossSectionWarning(
        copies: List<Song>,
        chosenSection: ContentCategory?,
        fileExists: (Song) -> Boolean,
    ): CrossSectionWarning? {
        val chosen = chosenSection ?: return null
        if (copies.any {
                it.category == chosen.name && fileExists(it)
            }
        ) {
            return null
        }
        val others = copies.filter {
            val section =
                ContentCategory.parseStrict(it.category)
            section != null && section != chosen &&
                fileExists(it)
        }
        if (others.isEmpty()) return null
        val sections = ContentCategory.entries.filter {
            section ->
            others.any { it.category == section.name }
        }
        val representative = sections.firstNotNullOf {
            section ->
            others.firstOrNull {
                it.category == section.name
            }
        }
        return CrossSectionWarning(
            chosenSection = chosen,
            existingSections = sections,
            representative = representative,
        )
    }

    /**
     * Playlist skip truth: exact section when explicit,
     * and the file must really exist. A stale row is
     * repaired by download, never skipped forever.
     */
    fun playlistOwned(
        copies: List<Song>,
        explicitCategoryName: String?,
        fileExists: (Song) -> Boolean,
    ): Boolean {
        val relevant = if (explicitCategoryName != null) {
            copies.filter {
                it.category == explicitCategoryName
            }
        } else {
            copies
        }
        return relevant.any(fileExists)
    }
}
