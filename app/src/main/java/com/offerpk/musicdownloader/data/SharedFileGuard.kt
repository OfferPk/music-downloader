package com.offerpk.musicdownloader.data

/**
 * Shared-file protection (v3.26), pure so it is unit-tested.
 *
 * Two library rows can point at the same file: a trashed row
 * and its re-downloaded live row share the deterministic
 * thumbnail path, and duplicate rows can share one audio
 * path. Before this, trashing one row moved the shared audio
 * away (the other row's file vanished) and permanently
 * deleting the trashed copy deleted the live copy's cover —
 * or its audio when the path was shared.
 *
 * Rule: a file another row still points at (as audio,
 * thumbnail or custom cover, trashed or not) is never moved
 * or deleted by this row's trash/permanent-delete. Only the
 * row changes. Unshared files behave exactly as before.
 * Paths arrive canonicalised by the caller; comparison also
 * normalises separators/trailing slashes so equivalent
 * spellings still match.
 */
object SharedFileGuard {

    fun normalize(path: String?): String? {
        val trimmed = path?.trim()?.replace('\\', '/')
            ?.trimEnd('/')
        return trimmed?.takeIf { it.isNotEmpty() }
    }

    /** Every file path [song] points at, normalised. */
    fun pathsOf(song: Song): Set<String> = setOfNotNull(
        normalize(song.filePath),
        normalize(song.thumbnailPath),
        normalize(song.customArtworkPath),
    )

    /**
     * True when some row other than [selfId] points at
     * [path] in any role.
     */
    /**
     * Every cover path any row points at (v3.27), for the
     * orphan-thumbnail cleanup. The caller must pass EVERY
     * row including trashed: before this, the referenced set
     * came from the live-only list, so a song sitting in the
     * 30-day trash looked cover-orphaned and the automatic
     * sweep (7-day grace) or the manual Storage cleanup
     * (1-hour floor) deleted its cover — restore then brought
     * the song back coverless. Blank paths never count.
     */
    fun referencedCoverPaths(songs: List<Song>): Set<String> =
        songs.flatMap {
            listOfNotNull(it.thumbnailPath, it.customArtworkPath)
        }.filter { it.isNotBlank() }.toSet()

    /**
     * Category move (v3.28): the moved row gets its own copy
     * in the section folder, but the original file may only
     * be removed when no other row (live duplicate or
     * trashed) still points at it. Before this, the move
     * always deleted the original, so the other row's file
     * vanished. Keeping it leaves a harmless duplicate.
     */
    fun mayDeleteOriginalAfterCategoryMove(
        path: String?,
        selfId: Long,
        songs: List<Song>,
    ): Boolean = !isShared(path, selfId, songs)

    fun isShared(
        path: String?,
        selfId: Long,
        songs: List<Song>,
    ): Boolean {
        val target = normalize(path) ?: return false
        return songs.any { song ->
            song.id != selfId && target in pathsOf(song)
        }
    }
}
