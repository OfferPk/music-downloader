package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song

/**
 * Final category boundary (v3.86).
 *
 * Planners and PlayerViewModel already refuse mixed
 * Auto-DJ / AI Arc queues, but the last door —
 * PlayerController.setQueue — trusted its callers. A
 * future caller or a stale restored snapshot carrying a
 * strict Auto-DJ/Arc tag could have loaded a mixed queue
 * with the tag intact. This validator is that last door:
 * a strict tagged queue must be one strict category,
 * whole, or it does not load at all.
 *
 * Untagged queues are never touched: an intentional
 * mixed playlist the user built stays exactly as built.
 */
object CategoryBoundaryValidator {

    /** True only for a strict Auto-DJ (3/5/8) / Arc (3) tag. */
    fun isStrictTagged(queueSource: String?): Boolean =
        TaggedCrossfadePolicy.taggedSeconds(queueSource) != null

    /**
     * The one category of a strict tagged queue, or null
     * when the queue is untagged, empty, mixed, or holds
     * an unknown/PODCAST/blank category.
     */
    fun taggedCategory(
        songs: List<Song>,
        queueSource: String?,
    ): ContentCategory? {
        if (!isStrictTagged(queueSource)) return null
        if (songs.isEmpty()) return null
        val parsed = songs.map {
            ContentCategory.parseStrict(it.category)
                ?: return null
        }
        val first = parsed.first()
        return if (parsed.all { it == first }) first else null
    }

    /**
     * May this queue load? Untagged: always (intentional
     * lists preserved). Strict tagged: only when every
     * song strict-parses to the same category — and to
     * [expected] when the caller named one.
     */
    fun allows(
        songs: List<Song>,
        queueSource: String?,
        expected: ContentCategory? = null,
    ): Boolean {
        if (!isStrictTagged(queueSource)) return true
        val category = taggedCategory(songs, queueSource)
            ?: return false
        return expected == null || category == expected
    }

    /**
     * Exact one-category queue for planners: mixed/unknown
     * refused whole, duplicates collapse keeping order.
     */
    fun exactQueue(
        songs: List<Song>,
        expected: ContentCategory?,
    ): List<Song>? {
        if (songs.isEmpty()) return null
        val parsed = songs.map {
            ContentCategory.parseStrict(it.category)
                ?: return null
        }
        val wanted = expected ?: parsed.first()
        if (parsed.any { it != wanted }) return null
        return songs.distinctBy { it.id }
    }
}

/**
 * Strict media-kind tag (v3.86): a library row may only
 * ever stamp SONGS/NAAT/QAWWALI; a corrupt category such
 * as PODCAST on a numeric song id reads UNKNOWN, never
 * Podcast and never Songs. Podcast/Preview/Radio tags
 * come only from their own mapper functions.
 */
enum class MediaContentKind {
    SONGS, NAAT, QAWWALI, PODCAST, PREVIEW, RADIO, UNKNOWN,
    ;

    companion object {
        fun forLibraryCategory(raw: String?): MediaContentKind =
            when (ContentCategory.parseStrict(raw)) {
                ContentCategory.SONGS -> SONGS
                ContentCategory.NAAT -> NAAT
                ContentCategory.QAWWALI -> QAWWALI
                null -> UNKNOWN
            }
    }
}
