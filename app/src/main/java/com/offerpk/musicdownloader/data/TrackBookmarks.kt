package com.offerpk.musicdownloader.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * Track bookmarks, chapters and timestamped notes (v2.79).
 *
 * A bookmark is a point inside ONE downloaded track: a chapter start,
 * a plain bookmark, or a note pinned to a moment. Bookmarks never
 * move audio, never queue another track and never cross the
 * Songs / Naat / Qawwali boundary — jumping to one only seeks inside
 * the track that is already playing, and the A–B loop built from
 * them is cleared the moment a different track (or section) starts.
 * Deleting a bookmark deletes only that bookmark row; the audio file
 * and the library entry are untouched.
 *
 * [category] snapshots the track's section when the bookmark is made.
 * If the track is later moved to another section, old bookmarks stop
 * being usable for jumps/loops instead of silently dragging playback
 * across sections; they stay in the database (and in backups) so
 * moving the track back restores them exactly.
 */
enum class BookmarkKind {
    BOOKMARK,
    CHAPTER,
    NOTE,
    ;

    companion object {
        fun fromName(name: String?): BookmarkKind =
            entries.firstOrNull { it.name == name } ?: BOOKMARK
    }
}

@Entity(
    tableName = "track_bookmarks",
    foreignKeys = [
        ForeignKey(
            entity = Song::class,
            parentColumns = ["id"],
            childColumns = ["songId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [
        Index("songId"),
        Index(value = ["songId", "positionMs"]),
    ],
)
data class TrackBookmark(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val songId: Long,
    /** Start point inside the track, milliseconds from the beginning. */
    val positionMs: Long,
    /**
     * Optional end point (chapter/segment end) for A–B looping.
     * Null means "until the next chapter, or the end of the track".
     */
    val endPositionMs: Long? = null,
    val title: String = "",
    val note: String = "",
    /** BOOKMARK / CHAPTER / NOTE (see [BookmarkKind]). */
    val kind: String = BookmarkKind.BOOKMARK.name,
    /** SONGS / NAAT / QAWWALI snapshot — see the file header. */
    val category: String = ContentCategory.SONGS.name,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val bookmarkKind: BookmarkKind get() = BookmarkKind.fromName(kind)
}

/**
 * An armed A–B repeat loop inside one track. The loop only ever
 * seeks back to [startMs] of the same track; it is meaningless (and
 * must be dropped) for any other track or section.
 */
data class AbLoop(
    val songId: Long,
    val category: String,
    val startMs: Long,
    val endMs: Long,
) {
    fun isFor(songId: Long, category: String): Boolean {
        // v4.43 strict: unknown on either side is never a
        // match — an unknown loop must not read as Songs.
        val mine = ContentCategory.parseStrict(this.category)
        return this.songId == songId && mine != null &&
            mine == ContentCategory.parseStrict(category)
    }
}

enum class AbLoopAction { NONE, RESTART, CLEAR }

/**
 * Pure bookmark / chapter / A–B-loop rules. No Android, no database:
 * every decision the UI, the backup merge and the player make about
 * bookmarks goes through here so it is unit-tested directly.
 */
object BookmarkPolicy {

    const val MAX_TITLE_LENGTH = 80
    const val MAX_NOTE_LENGTH = 500
    const val MAX_PER_TRACK = 200

    /** Shortest A–B segment that still loops sensibly. */
    const val MIN_LOOP_MS = 1_000L

    /** Same kind + title this close together counts as one bookmark. */
    const val DUPLICATE_WINDOW_MS = 1_000L

    /** Previous-chapter grace: this far into a chapter, "previous"
     * first goes back to this chapter's start. */
    const val CHAPTER_RESTART_GRACE_MS = 3_000L

    fun sanitizeTitle(raw: String?): String = raw.orEmpty()
        .filter { !it.isISOControl() }
        .trim()
        .replace(Regex("\\s+"), " ")
        .take(MAX_TITLE_LENGTH)
        .trim()

    fun sanitizeNote(raw: String?): String = raw.orEmpty()
        .filter { it == '\n' || !it.isISOControl() }
        .trim()
        .take(MAX_NOTE_LENGTH)
        .trim()

    /**
     * Clamp a bookmark/loop point into the track. An unknown duration
     * (0 or negative, e.g. metadata not loaded yet) only floors at 0 —
     * the point is never invented or pushed past a known end.
     */
    fun clampPosition(positionMs: Long, durationMs: Long): Long {
        val floored = positionMs.coerceAtLeast(0L)
        return if (durationMs > 0L) floored.coerceAtMost(durationMs)
        else floored
    }

    /** A valid segment end, or null when it is not after the start. */
    fun sanitizeEnd(
        positionMs: Long,
        endPositionMs: Long?,
        durationMs: Long,
    ): Long? {
        val end = endPositionMs ?: return null
        val clamped = clampPosition(end, durationMs)
        return clamped.takeIf { it >= positionMs + MIN_LOOP_MS }
    }

    /**
     * Build a loop from two points, or null when they do not form a
     * usable segment (B not after A by [MIN_LOOP_MS], after clamping
     * to the track). Points are never swapped silently: pressing B
     * before A is a mistake the UI reports, not a loop to guess at.
     */
    fun makeLoop(
        songId: Long,
        category: String,
        startMs: Long,
        endMs: Long,
        durationMs: Long,
    ): AbLoop? {
        // v4.43 strict: no loop is created for an unknown
        // section; refusing beats filing it under Songs.
        val section = ContentCategory.parseStrict(category)
            ?: return null
        val start = clampPosition(startMs, durationMs)
        val end = clampPosition(endMs, durationMs)
        if (end < start + MIN_LOOP_MS) return null
        return AbLoop(
            songId = songId,
            category = section.name,
            startMs = start,
            endMs = end,
        )
    }

    /**
     * What the player should do at [positionMs], given where it was
     * at the previous tick ([previousPositionMs]).
     *
     * RESTART only when playback actually crossed B from inside the
     * segment — a manual seek to after B is the user leaving the
     * loop, not a crossing to undo. A different track/section CLEARs
     * the loop so it can never seek inside the wrong track.
     */
    fun loopAction(
        loop: AbLoop?,
        songId: Long?,
        category: String?,
        previousPositionMs: Long,
        positionMs: Long,
    ): AbLoopAction {
        if (loop == null) return AbLoopAction.NONE
        if (songId == null || category == null ||
            !loop.isFor(songId, category)
        ) {
            return AbLoopAction.CLEAR
        }
        val wasInside = previousPositionMs in loop.startMs until loop.endMs
        return if (wasInside && positionMs >= loop.endMs) {
            AbLoopAction.RESTART
        } else {
            AbLoopAction.NONE
        }
    }

    /**
     * True when [bookmark] may be used for a jump/loop right now:
     * same track, and the section still matches the snapshot.
     */
    fun canUse(
        bookmark: TrackBookmark,
        songId: Long?,
        category: String?,
    ): Boolean {
        // v4.43 strict: an unknown snapshot or an unknown
        // current section is unusable, never Songs. The
        // old row itself is kept exactly as stored.
        val snapshot = ContentCategory.parseStrict(bookmark.category)
        return songId != null && snapshot != null &&
            bookmark.songId == songId &&
            snapshot == ContentCategory.parseStrict(category)
    }

    /** Timeline order: by position, then creation, then id. */
    fun sorted(bookmarks: List<TrackBookmark>): List<TrackBookmark> =
        bookmarks.sortedWith(
            compareBy<TrackBookmark> { it.positionMs }
                .thenBy { it.createdAt }
                .thenBy { it.id },
        )

    fun isDuplicate(
        existing: TrackBookmark,
        candidate: TrackBookmark,
    ): Boolean =
        existing.songId == candidate.songId &&
            existing.bookmarkKind == candidate.bookmarkKind &&
            sanitizeTitle(existing.title).equals(
                sanitizeTitle(candidate.title),
                ignoreCase = true,
            ) &&
            kotlin.math.abs(existing.positionMs - candidate.positionMs) <=
            DUPLICATE_WINDOW_MS

    /**
     * Which of [incoming] (e.g. from a backup) should be added to a
     * track that already has [existing]. Add-only: nothing already on
     * the phone is replaced or deleted, duplicates (including repeats
     * inside [incoming] itself) are skipped, a bookmark whose section
     * snapshot does not match the track's current section is skipped
     * rather than imported across sections, and the per-track cap is
     * honoured. Returned rows are sanitised and re-homed to [songId]
     * with fresh ids.
     */
    fun mergeIncoming(
        existing: List<TrackBookmark>,
        incoming: List<TrackBookmark>,
        songId: Long,
        category: String,
        durationMs: Long,
    ): List<TrackBookmark> {
        // v4.43 strict: import into an unknown section, or
        // of an unknown-section bookmark, is refused —
        // never re-homed under Songs. Existing rows and
        // the incoming file are left untouched.
        val section = ContentCategory.parseStrict(category)?.name
            ?: return emptyList()
        val kept = existing.toMutableList()
        val toAdd = mutableListOf<TrackBookmark>()
        for (raw in sorted(incoming)) {
            if (kept.size >= MAX_PER_TRACK) break
            if (ContentCategory.parseStrict(raw.category)?.name != section) {
                continue
            }
            val position = clampPosition(raw.positionMs, durationMs)
            val candidate = raw.copy(
                id = 0,
                songId = songId,
                positionMs = position,
                endPositionMs = sanitizeEnd(
                    position, raw.endPositionMs, durationMs,
                ),
                title = sanitizeTitle(raw.title),
                note = sanitizeNote(raw.note),
                kind = raw.bookmarkKind.name,
                category = section,
            )
            if (kept.any { isDuplicate(it, candidate) }) continue
            kept += candidate
            toAdd += candidate
        }
        return toAdd
    }

    /** Chapters only, in timeline order. */
    fun chapters(bookmarks: List<TrackBookmark>): List<TrackBookmark> =
        sorted(bookmarks.filter { it.bookmarkKind == BookmarkKind.CHAPTER })

    /** The chapter playing at [positionMs], or null before the first. */
    fun currentChapter(
        bookmarks: List<TrackBookmark>,
        positionMs: Long,
    ): TrackBookmark? =
        chapters(bookmarks).lastOrNull { it.positionMs <= positionMs }

    /** First chapter starting after [positionMs], or null. */
    fun nextChapter(
        bookmarks: List<TrackBookmark>,
        positionMs: Long,
    ): TrackBookmark? =
        chapters(bookmarks).firstOrNull { it.positionMs > positionMs }

    /**
     * Where "previous chapter" should seek: the current chapter's
     * start when playback is well into it, otherwise the chapter
     * before it, otherwise the start of the track.
     */
    fun previousChapterTarget(
        bookmarks: List<TrackBookmark>,
        positionMs: Long,
    ): Long = previousChapterTargetOrNull(
        bookmarks, positionMs,
    ) ?: 0L

    /**
     * Previous-chapter target only when it is a real
     * chapter (v4.50 Enh5): before the first chapter,
     * or just into the first chapter, there is no
     * previous chapter — null, so the chip disables
     * and no seek to a guessed track start happens.
     * A chapter that really starts at 0 still counts.
     */
    fun previousChapterTargetOrNull(
        bookmarks: List<TrackBookmark>,
        positionMs: Long,
    ): Long? {
        val list = chapters(bookmarks)
        val current = list.lastOrNull {
            it.positionMs <= positionMs
        } ?: return null
        if (positionMs >
            current.positionMs + CHAPTER_RESTART_GRACE_MS
        ) {
            return current.positionMs
        }
        return list.lastOrNull {
            it.positionMs < current.positionMs
        }?.positionMs
    }

    /**
     * Chapter-chip truth (v4.50 Enh5): which chapter
     * buttons can really do something at this
     * position. No chapters at all disables both
     * with a reason; a real previous/next target
     * enables its own chip only.
     */
    data class ChapterNavState(
        val hasChapters: Boolean,
        val previousTargetMs: Long?,
        val nextChapter: TrackBookmark?,
    ) {
        val previousEnabled: Boolean
            get() = previousTargetMs != null
        val nextEnabled: Boolean
            get() = nextChapter != null
    }

    fun chapterNavState(
        bookmarks: List<TrackBookmark>,
        positionMs: Long,
    ): ChapterNavState = ChapterNavState(
        hasChapters = chapters(bookmarks).isNotEmpty(),
        previousTargetMs = previousChapterTargetOrNull(
            bookmarks, positionMs,
        ),
        nextChapter = nextChapter(bookmarks, positionMs),
    )

    /**
     * End of the segment a bookmark spans: its own end point when set,
     * else the next chapter's start (for a chapter), else the track
     * duration. Null when no usable end is known (unknown duration
     * and no next chapter) — looping then needs a manual B point.
     */
    fun segmentEnd(
        bookmark: TrackBookmark,
        bookmarks: List<TrackBookmark>,
        durationMs: Long,
    ): Long? {
        sanitizeEnd(bookmark.positionMs, bookmark.endPositionMs, durationMs)
            ?.let { return it }
        if (bookmark.bookmarkKind == BookmarkKind.CHAPTER) {
            nextChapter(bookmarks, bookmark.positionMs)?.let { next ->
                return next.positionMs.takeIf {
                    it >= bookmark.positionMs + MIN_LOOP_MS
                }
            }
        }
        return durationMs.takeIf {
            it >= bookmark.positionMs + MIN_LOOP_MS
        }
    }

    /**
     * Parse a typed timestamp: "90" (seconds), "1:30" or "1:02:03".
     * Returns null for anything else — a half-typed time must never
     * become a guessed bookmark position.
     */
    fun parseTimestamp(raw: String?): Long? {
        // v4.01: Urdu/Arabic keyboard digits (١٢٣ and ۱۲۳)
        // fold to ASCII first; isDigit() passed them but
        // toLongOrNull() rejected a correct typed time.
        val text = raw?.trim().orEmpty().map { ch ->
            when (ch) {
                in '\u0660'..'\u0669' -> '0' + (ch - '\u0660')
                in '\u06F0'..'\u06F9' -> '0' + (ch - '\u06F0')
                else -> ch
            }
        }.joinToString("")
        if (text.isEmpty()) return null
        val parts = text.split(":")
        if (parts.size > 3) return null
        val numbers = parts.map { part ->
            if (part.isEmpty() || !part.all { it.isDigit() }) return null
            part.toLongOrNull() ?: return null
        }
        // Minutes/seconds fields after the first must be real clock
        // fields, so "1:90" is rejected instead of meaning 2:30.
        if (numbers.drop(1).any { it > 59L }) return null
        val seconds = when (numbers.size) {
            1 -> numbers[0]
            2 -> numbers[0] * 60L + numbers[1]
            else -> numbers[0] * 3600L + numbers[1] * 60L + numbers[2]
        }
        // A week of audio is beyond any track; refuse absurd input
        // instead of overflowing into a negative position.
        if (seconds > 7L * 24L * 3600L) return null
        return seconds * 1000L
    }

    /** "1:30" / "1:02:03" — the exact shape [parseTimestamp] accepts. */
    fun formatTimestamp(positionMs: Long): String {
        val totalSeconds = (positionMs.coerceAtLeast(0L)) / 1000L
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return if (hours > 0L) {
            "%d:%02d:%02d".format(hours, minutes, seconds)
        } else {
            "%d:%02d".format(minutes, seconds)
        }
    }
}

@Dao
interface TrackBookmarkDao {
    @Query(
        "SELECT * FROM track_bookmarks WHERE songId = :songId " +
            "ORDER BY positionMs ASC, createdAt ASC, id ASC",
    )
    fun observeForSong(songId: Long): Flow<List<TrackBookmark>>

    @Query(
        "SELECT * FROM track_bookmarks WHERE songId = :songId " +
            "ORDER BY positionMs ASC, createdAt ASC, id ASC",
    )
    suspend fun getForSong(songId: Long): List<TrackBookmark>

    /** Every bookmark row, for backup export. */
    @Query(
        "SELECT * FROM track_bookmarks " +
            "ORDER BY songId ASC, positionMs ASC, createdAt ASC, id ASC",
    )
    suspend fun getAll(): List<TrackBookmark>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(bookmark: TrackBookmark): Long

    @Update
    suspend fun update(bookmark: TrackBookmark): Int

    /** Deletes this bookmark row only — never the song or its audio. */
    @Query("DELETE FROM track_bookmarks WHERE id = :id")
    suspend fun deleteById(id: Long)
}

class TrackBookmarkRepository(private val dao: TrackBookmarkDao) {

    fun observeForSong(songId: Long): Flow<List<TrackBookmark>> =
        dao.observeForSong(songId)

    suspend fun forSong(songId: Long): List<TrackBookmark> =
        dao.getForSong(songId)

    /** Every bookmark row, for backup export. */
    suspend fun all(): List<TrackBookmark> = dao.getAll()

    /**
     * Add a bookmark/chapter/note to [song] at [positionMs]. Returns
     * the stored row, or null when it was a duplicate of one already
     * there or the track is at the per-track cap. The section
     * snapshot is taken from the song itself, never from the caller.
     */
    suspend fun add(
        song: Song,
        positionMs: Long,
        title: String,
        note: String,
        kind: BookmarkKind,
        durationMs: Long,
        endPositionMs: Long? = null,
    ): TrackBookmark? {
        // v4.43 strict: an unknown-section track gets no
        // new bookmark (null = refused, editor stays
        // honest); nothing is written or deleted.
        val section = ContentCategory.parseStrict(song.category)
            ?: return null
        val now = System.currentTimeMillis()
        val position = BookmarkPolicy.clampPosition(positionMs, durationMs)
        val candidate = TrackBookmark(
            songId = song.id,
            positionMs = position,
            endPositionMs = BookmarkPolicy.sanitizeEnd(
                position, endPositionMs, durationMs,
            ),
            title = BookmarkPolicy.sanitizeTitle(title),
            note = BookmarkPolicy.sanitizeNote(note),
            kind = kind.name,
            category = section.name,
            createdAt = now,
            updatedAt = now,
        )
        val existing = dao.getForSong(song.id)
        if (existing.size >= BookmarkPolicy.MAX_PER_TRACK) return null
        if (existing.any { BookmarkPolicy.isDuplicate(it, candidate) }) {
            return null
        }
        val id = dao.insert(candidate)
        return if (id == -1L) null else candidate.copy(id = id)
    }

    /**
     * Edit one bookmark's time/title/note/kind. The row keeps its
     * song and section snapshot — an edit can never move a bookmark
     * to another track or section.
     */
    suspend fun update(
        bookmark: TrackBookmark,
        positionMs: Long,
        title: String,
        note: String,
        kind: BookmarkKind,
        durationMs: Long,
    ): Boolean {
        // v4.43 strict: an old unknown-section row is kept
        // exactly as stored, never edited into Songs.
        if (ContentCategory.parseStrict(bookmark.category) == null) {
            return false
        }
        val position = BookmarkPolicy.clampPosition(positionMs, durationMs)
        val candidate = bookmark.copy(
                positionMs = position,
                title = BookmarkPolicy.sanitizeTitle(title),
                kind = kind.name,
            )
        // v3.96: edit gets the same duplicate guard as add,
        // excluding itself; false keeps the editor open.
        val existing = dao.getForSong(bookmark.songId)
        if (existing.any {
                it.id != bookmark.id &&
                    BookmarkPolicy.isDuplicate(it, candidate)
            }
        ) {
            return false
        }
        // v3.97: deleted-while-editing is a false result,
        // never a false success that closes the editor.
        if (existing.none { it.id == bookmark.id }) return false
        return dao.update(
            bookmark.copy(
                positionMs = position,
                endPositionMs = BookmarkPolicy.sanitizeEnd(
                    position, bookmark.endPositionMs, durationMs,
                ),
                title = BookmarkPolicy.sanitizeTitle(title),
                note = BookmarkPolicy.sanitizeNote(note),
                kind = kind.name,
                updatedAt = System.currentTimeMillis(),
            ),
        ) > 0
    }

    /** Deletes this bookmark row only — never the song or its audio. */
    suspend fun delete(bookmark: TrackBookmark) {
        dao.deleteById(bookmark.id)
    }

    /**
     * Backup import for one track: add-only merge (see
     * [BookmarkPolicy.mergeIncoming]). Returns how many were added;
     * re-importing the same backup adds zero.
     */
    suspend fun importForSong(
        song: Song,
        incoming: List<TrackBookmark>,
        durationMs: Long,
    ): Int = importForSongReturningIds(song, incoming, durationMs).size

    /**
     * Same add-only import, returning the stored rows so a restore
     * can journal exactly which bookmarks it added (undo, v3.08).
     */
    suspend fun importForSongReturningIds(
        song: Song,
        incoming: List<TrackBookmark>,
        durationMs: Long,
    ): List<TrackBookmark> {
        val toAdd = BookmarkPolicy.mergeIncoming(
            existing = dao.getForSong(song.id),
            incoming = incoming,
            songId = song.id,
            category = song.category,
            durationMs = durationMs,
        )
        val added = mutableListOf<TrackBookmark>()
        for (bookmark in toAdd) {
            val id = dao.insert(bookmark)
            if (id != -1L) added += bookmark.copy(id = id)
        }
        return added
    }
}
