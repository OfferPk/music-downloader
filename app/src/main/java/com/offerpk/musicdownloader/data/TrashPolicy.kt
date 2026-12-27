package com.offerpk.musicdownloader.data

/**
 * 30-day trash rules (v3.09), pure so they are unit-tested.
 *
 * Deleting a library song used to remove the row and the audio
 * file at once, after one confirmation. One mistaken tap on the
 * wrong track (or a duplicate-merge decision regretted later)
 * was unrecoverable. Now a delete only moves the song to trash:
 * the row keeps every field (favourite, category, playlists,
 * bookmarks, lyrics, stats), the audio file moves to the
 * app-private trash folder, and restore puts both back exactly.
 *
 * The 30 days are a retention promise, never a silent-delete
 * timer: when they run out the song stays in trash, labelled
 * expired, until the user explicitly confirms permanent
 * deletion (one song, the expired ones, or emptying the trash).
 * Nothing in this app permanently deletes a trashed song by
 * itself — no worker, no launch sweep, no age check deletes.
 */
object TrashPolicy {

    const val RETENTION_DAYS: Int = 30
    const val DAY_MS: Long = 24L * 60L * 60L * 1000L
    const val RETENTION_MS: Long = RETENTION_DAYS * DAY_MS

    /** When the retention promise runs out for [trashedAt]. */
    fun expiresAt(trashedAt: Long): Long = trashedAt + RETENTION_MS

    /**
     * Whole days left, rounded up so "1 day left" is shown until
     * the last moment, and 0 once expired. A trashedAt in the
     * future (clock moved back) reads as the full retention.
     */
    fun daysLeft(trashedAt: Long, now: Long): Int {
        val remaining = expiresAt(trashedAt) - now
        if (remaining <= 0L) return 0
        val days = (remaining + DAY_MS - 1L) / DAY_MS
        return days.coerceAtMost(RETENTION_DAYS.toLong()).toInt()
    }

    /** True once the 30 days are over (still never auto-deleted). */
    fun isExpired(trashedAt: Long, now: Long): Boolean =
        now >= expiresAt(trashedAt)

    /**
     * A name in a folder that nothing already uses (v3.25).
     * Trash/restore moves must never overwrite or delete an
     * existing file to make room: the old trash move deleted
     * its target first, and when a restored song still lived
     * in the trash folder (its original spot was taken by a
     * re-download) source and target were the same file — it
     * deleted its own audio. Free names end that whole class.
     */
    fun freeFileName(
        desired: String,
        existingNames: Set<String>,
    ): String {
        if (desired !in existingNames) return desired
        val dot = desired.lastIndexOf('.')
        val base = if (dot > 0) desired.substring(0, dot) else desired
        val ext = if (dot > 0) desired.substring(dot) else ""
        var n = 1
        while (true) {
            val candidate = "$base ($n)$ext"
            if (candidate !in existingNames) return candidate
            n++
        }
    }

    /**
     * Name a restored song takes in its original folder
     * (v3.25): the original name when free; when a
     * re-downloaded copy now lives there, "<name> (restored)"
     * beside it (then "(restored 2)", ...) so both copies
     * stay in the public category folder and neither is
     * overwritten. Before this the restored song was left in
     * the app-private trash folder forever.
     */
    fun restoredFileName(
        originalName: String,
        existingNames: Set<String>,
    ): String {
        if (originalName !in existingNames) return originalName
        val dot = originalName.lastIndexOf('.')
        val base = if (dot > 0) {
            originalName.substring(0, dot)
        } else {
            originalName
        }
        val ext = if (dot > 0) originalName.substring(dot) else ""
        val first = "$base (restored)$ext"
        if (first !in existingNames) return first
        var n = 2
        while (true) {
            val candidate = "$base (restored $n)$ext"
            if (candidate !in existingNames) return candidate
            n++
        }
    }

    /** Unique-path size (v4.03): shared file counted once. */
    fun uniqueSizeBytes(
        paths: List<String>,
        sizeOf: (String) -> Long,
    ): Long = paths.distinct().sumOf {
        sizeOf(it).coerceAtLeast(0L)
    }

    /** Expired subset of [trashed], for the explicit purge button. */
    fun expired(songs: List<Song>, now: Long): List<Song> =
        songs.filter { song ->
            song.trashedAt?.let { isExpired(it, now) } == true
        }
}
