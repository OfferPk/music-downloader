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

    /** Expired subset of [trashed], for the explicit purge button. */
    fun expired(songs: List<Song>, now: Long): List<Song> =
        songs.filter { song ->
            song.trashedAt?.let { isExpired(it, now) } == true
        }
}
