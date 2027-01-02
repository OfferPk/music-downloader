package com.offerpk.musicdownloader.podcast

import android.content.Context
import android.content.SharedPreferences
import com.offerpk.musicdownloader.data.BookmarkPolicy
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Podcast episode notes timeline (v4.58 slice A).
 *
 * Library tracks already have bookmarks/chapters/notes
 * (TrackBookmarks, Room). A podcast episode is not a library
 * track — it lives outside Songs / Naat / Qawwali — so its
 * notes get their own small local store here instead of a
 * Room migration: one SharedPreferences file, one key per
 * episode videoId, notes only (no chapters, no A-B loop).
 *
 * Privacy hard line: a note is the user's own writing about
 * a moment in an episode. Notes stay on this phone only.
 * They are never written into a backup export, never sent
 * to Gemini/AI, and never leave through any share path —
 * BackupExport, AutoBackup and the ai package do not know
 * this file exists, and a unit test pins the export JSON
 * free of note text. Deleting a note deletes only that
 * note; the episode, its download and its resume point are
 * untouched. Nothing here queues, mixes or re-files an
 * episode into a library section.
 */
data class PodcastNote(
    /** Stable identity inside one episode: createdAt + position. */
    val id: String,
    /** YouTube video id of the episode this note belongs to. */
    val videoId: String,
    /** Point inside the episode, milliseconds from the start. */
    val positionMs: Long,
    val title: String = "",
    val note: String = "",
    val createdAt: Long = 0L,
    val updatedAt: Long = 0L,
)

/** What tapping a note's timestamp may do right now. */
enum class PodcastNoteTapAction {
    /** Same episode is sounding: seek inside it, nothing else. */
    SEEK_ONLY,

    /** Same episode is loaded but paused: seek, then play. */
    SEEK_AND_PLAY,

    /** Another (or no) episode is loaded: play this episode
     * from the note's position. */
    PLAY_FROM_NOTE,

    /** No usable episode identity: do nothing, say so plainly. */
    UNAVAILABLE,
}

enum class PodcastNoteWriteResult {
    SAVED,
    DUPLICATE,
    CAP_REACHED,
    NOT_FOUND,
    INVALID_EPISODE,
    EMPTY,
}

/**
 * Pure podcast-note rules. No Android, no storage: sanitize,
 * clamp, duplicate, cap, sort and the tap guard are decided
 * here and unit-tested directly. Text/position rules reuse
 * [BookmarkPolicy] so a podcast note and a library note
 * behave exactly alike (same lengths, same duplicate
 * window, same timestamp shape).
 */
object PodcastNotePolicy {

    /** Notes per episode; mirrors the per-track bookmark cap. */
    const val MAX_PER_EPISODE = BookmarkPolicy.MAX_PER_TRACK

    // Same shape PodcastVideoPolicy accepts for a video id.
    private val VIDEO_ID = Regex("[A-Za-z0-9_-]{6,20}")

    fun validVideoId(raw: String?): String? =
        raw?.trim()?.takeIf { VIDEO_ID.matches(it) }

    fun sanitizeTitle(raw: String?): String =
        BookmarkPolicy.sanitizeTitle(raw)

    fun sanitizeNote(raw: String?): String =
        BookmarkPolicy.sanitizeNote(raw)

    fun clampPosition(positionMs: Long, durationMs: Long): Long =
        BookmarkPolicy.clampPosition(positionMs, durationMs)

    fun formatTimestamp(positionMs: Long): String =
        BookmarkPolicy.formatTimestamp(positionMs)

    fun parseTimestamp(raw: String?): Long? =
        BookmarkPolicy.parseTimestamp(raw)

    /** Timeline order: by position, then creation, then id. */
    fun sorted(notes: List<PodcastNote>): List<PodcastNote> =
        notes.sortedWith(
            compareBy<PodcastNote> { it.positionMs }
                .thenBy { it.createdAt }
                .thenBy { it.id },
        )

    /**
     * The header count is notes only. This store holds notes
     * and nothing else (no bookmarks, no chapters), so the
     * count can never quietly include another kind.
     */
    fun noteCount(notes: List<PodcastNote>): Int = notes.size

    /** Same episode + title this close together is one note. */
    fun isDuplicate(
        existing: PodcastNote,
        candidate: PodcastNote,
    ): Boolean =
        existing.videoId == candidate.videoId &&
            sanitizeTitle(existing.title).equals(
                sanitizeTitle(candidate.title),
                ignoreCase = true,
            ) &&
            sanitizeNote(existing.note).equals(
                sanitizeNote(candidate.note),
                ignoreCase = true,
            ) &&
            kotlin.math.abs(
                existing.positionMs - candidate.positionMs,
            ) <= BookmarkPolicy.DUPLICATE_WINDOW_MS

    /**
     * Clean one note for storage, or null when it cannot be
     * a note at all (bad episode id, or title and note both
     * empty — an empty note says nothing and is refused
     * instead of stored as clutter). Position is clamped
     * into the episode; timestamps never go backwards.
     */
    fun sanitized(
        raw: PodcastNote,
        durationMs: Long,
    ): PodcastNote? {
        val videoId = validVideoId(raw.videoId) ?: return null
        val title = sanitizeTitle(raw.title)
        val note = sanitizeNote(raw.note)
        if (title.isEmpty() && note.isEmpty()) return null
        val created = raw.createdAt.coerceAtLeast(0L)
        return raw.copy(
            videoId = videoId,
            positionMs = clampPosition(raw.positionMs, durationMs),
            title = title,
            note = note,
            createdAt = created,
            updatedAt = raw.updatedAt.coerceAtLeast(created),
        )
    }

    /**
     * Add [candidate] to one episode's [existing] notes.
     * Returns the new sorted list plus why, when refused:
     * duplicate (double-tap safe), cap reached, empty, or a
     * bad episode id. A refusal changes nothing.
     */
    fun add(
        existing: List<PodcastNote>,
        candidate: PodcastNote,
        durationMs: Long,
    ): Pair<List<PodcastNote>, PodcastNoteWriteResult> {
        if (validVideoId(candidate.videoId) == null) {
            return sorted(existing) to
                PodcastNoteWriteResult.INVALID_EPISODE
        }
        val clean = sanitized(candidate, durationMs)
            ?: return sorted(existing) to
                PodcastNoteWriteResult.EMPTY
        if (existing.size >= MAX_PER_EPISODE) {
            return sorted(existing) to
                PodcastNoteWriteResult.CAP_REACHED
        }
        if (existing.any { isDuplicate(it, clean) }) {
            return sorted(existing) to
                PodcastNoteWriteResult.DUPLICATE
        }
        // Ids stay unique even for two notes made in the
        // same millisecond at the same position.
        var unique = clean
        var suffix = 2
        while (existing.any { it.id == unique.id }) {
            unique = clean.copy(id = "${clean.id}-$suffix")
            suffix++
        }
        return sorted(existing + unique) to
            PodcastNoteWriteResult.SAVED
    }

    /**
     * Edit one note in place: same id, same episode, same
     * createdAt — an edit can never move a note to another
     * episode. Duplicate guard excludes the note itself;
     * a note deleted while editing is NOT_FOUND, never a
     * false success.
     */
    fun edit(
        existing: List<PodcastNote>,
        noteId: String,
        positionMs: Long,
        title: String,
        note: String,
        durationMs: Long,
        nowMs: Long,
    ): Pair<List<PodcastNote>, PodcastNoteWriteResult> {
        val current = existing.firstOrNull { it.id == noteId }
            ?: return sorted(existing) to
                PodcastNoteWriteResult.NOT_FOUND
        val clean = sanitized(
            current.copy(
                positionMs = positionMs,
                title = title,
                note = note,
                updatedAt = nowMs.coerceAtLeast(current.createdAt),
            ),
            durationMs,
        ) ?: return sorted(existing) to
            PodcastNoteWriteResult.EMPTY
        if (existing.any {
                it.id != noteId && isDuplicate(it, clean)
            }
        ) {
            return sorted(existing) to
                PodcastNoteWriteResult.DUPLICATE
        }
        return sorted(
            existing.map { if (it.id == noteId) clean else it },
        ) to PodcastNoteWriteResult.SAVED
    }

    /** Delete only this note; every other note stays. */
    fun delete(
        existing: List<PodcastNote>,
        noteId: String,
    ): Pair<List<PodcastNote>, PodcastNoteWriteResult> {
        if (existing.none { it.id == noteId }) {
            return sorted(existing) to
                PodcastNoteWriteResult.NOT_FOUND
        }
        return sorted(existing.filterNot { it.id == noteId }) to
            PodcastNoteWriteResult.SAVED
    }

    /**
     * Tap guard: a timestamp tap may seek only inside the
     * episode that is already sounding. The same episode
     * paused seeks and plays; any other state plays this
     * episode from the note — it never seeks inside a
     * different episode or a library track. An unusable
     * episode id is UNAVAILABLE so the UI says so plainly
     * instead of guessing.
     */
    fun tapAction(
        noteVideoId: String?,
        playingVideoId: String?,
        isPlaying: Boolean,
    ): PodcastNoteTapAction {
        val noteId = validVideoId(noteVideoId)
            ?: return PodcastNoteTapAction.UNAVAILABLE
        val playingId = validVideoId(playingVideoId)
        return when {
            playingId == noteId && isPlaying ->
                PodcastNoteTapAction.SEEK_ONLY
            playingId == noteId ->
                PodcastNoteTapAction.SEEK_AND_PLAY
            else -> PodcastNoteTapAction.PLAY_FROM_NOTE
        }
    }

    /** New-note identity: creation time + position. */
    fun newNoteId(createdAtMs: Long, positionMs: Long): String =
        "n${createdAtMs.coerceAtLeast(0L)}-" +
            positionMs.coerceAtLeast(0L)
}

/**
 * Storage codec, same tab-separated URL-encoded shape as
 * PodcastEpisodeStoreCodec. Decode is hostile-safe: a
 * hand-edited or half-written save yields only clean,
 * de-duplicated, capped notes for the one episode asked
 * for — a row for another episode is never adopted, and
 * nothing here deletes anything outside this store.
 */
object PodcastNotesCodec {

    fun encode(notes: List<PodcastNote>): String =
        PodcastNotePolicy.sorted(notes).joinToString("\n") { note ->
            listOf(
                note.id,
                note.videoId,
                note.positionMs.toString(),
                note.title,
                note.note,
                note.createdAt.toString(),
                note.updatedAt.toString(),
            ).joinToString("\t") { field ->
                URLEncoder.encode(field, "UTF-8")
            }
        }

    fun decode(raw: String?, videoId: String): List<PodcastNote> {
        val episodeId = PodcastNotePolicy.validVideoId(videoId)
            ?: return emptyList()
        if (raw.isNullOrBlank()) return emptyList()
        val decoded = raw.lineSequence().mapNotNull { line ->
            runCatching {
                val fields = line.split("\t").map {
                    URLDecoder.decode(it, "UTF-8")
                }
                if (fields.size < 7 || fields[0].isBlank()) {
                    return@mapNotNull null
                }
                // A row filed under another episode is not
                // this episode's note; never adopt it.
                if (fields[1] != episodeId) {
                    return@mapNotNull null
                }
                PodcastNotePolicy.sanitized(
                    PodcastNote(
                        id = fields[0],
                        videoId = fields[1],
                        positionMs = fields[2].toLongOrNull()
                            ?: return@mapNotNull null,
                        title = fields[3],
                        note = fields[4],
                        createdAt = fields[5].toLongOrNull() ?: 0L,
                        updatedAt = fields[6].toLongOrNull() ?: 0L,
                    ),
                    durationMs = 0L,
                )
            }.getOrNull()
        }.toList()
        // One row per id, duplicates collapsed, cap honoured:
        // a bloated save can never grow past the same rules
        // the add path enforces.
        val kept = mutableListOf<PodcastNote>()
        for (note in PodcastNotePolicy.sorted(decoded)) {
            if (kept.size >= PodcastNotePolicy.MAX_PER_EPISODE) {
                break
            }
            if (kept.any { it.id == note.id }) continue
            if (kept.any {
                    PodcastNotePolicy.isDuplicate(it, note)
                }
            ) {
                continue
            }
            kept += note
        }
        return kept
    }
}

/**
 * Phone-only note storage: its own SharedPreferences file,
 * one key per episode videoId. This file is deliberately
 * unknown to backup export, auto-backup and AI — notes
 * never leave the phone (see the file header). Writes are
 * read-modify-write under one lock so a fast double-tap
 * cannot lose or duplicate a note.
 */
class PodcastNotesStore(private val prefs: SharedPreferences) {

    fun notesFor(videoId: String): List<PodcastNote> {
        val episodeId = PodcastNotePolicy.validVideoId(videoId)
            ?: return emptyList()
        return synchronized(LOCK) {
            PodcastNotesCodec.decode(
                prefs.getString(keyFor(episodeId), null),
                episodeId,
            )
        }
    }

    fun add(
        videoId: String,
        positionMs: Long,
        title: String,
        note: String,
        durationMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<List<PodcastNote>, PodcastNoteWriteResult> {
        val episodeId = PodcastNotePolicy.validVideoId(videoId)
            ?: return emptyList<PodcastNote>() to
                PodcastNoteWriteResult.INVALID_EPISODE
        return synchronized(LOCK) {
            val existing = PodcastNotesCodec.decode(
                prefs.getString(keyFor(episodeId), null),
                episodeId,
            )
            val candidate = PodcastNote(
                id = PodcastNotePolicy.newNoteId(nowMs, positionMs),
                videoId = episodeId,
                positionMs = positionMs,
                title = title,
                note = note,
                createdAt = nowMs,
                updatedAt = nowMs,
            )
            val (updated, result) = PodcastNotePolicy.add(
                existing, candidate, durationMs,
            )
            if (result == PodcastNoteWriteResult.SAVED) {
                writeLocked(episodeId, updated)
            }
            updated to result
        }
    }

    fun edit(
        videoId: String,
        noteId: String,
        positionMs: Long,
        title: String,
        note: String,
        durationMs: Long,
        nowMs: Long = System.currentTimeMillis(),
    ): Pair<List<PodcastNote>, PodcastNoteWriteResult> {
        val episodeId = PodcastNotePolicy.validVideoId(videoId)
            ?: return emptyList<PodcastNote>() to
                PodcastNoteWriteResult.INVALID_EPISODE
        return synchronized(LOCK) {
            val existing = PodcastNotesCodec.decode(
                prefs.getString(keyFor(episodeId), null),
                episodeId,
            )
            val (updated, result) = PodcastNotePolicy.edit(
                existing, noteId, positionMs, title, note,
                durationMs, nowMs,
            )
            if (result == PodcastNoteWriteResult.SAVED) {
                writeLocked(episodeId, updated)
            }
            updated to result
        }
    }

    /** Deletes only this note — episode and audio untouched. */
    fun delete(
        videoId: String,
        noteId: String,
    ): Pair<List<PodcastNote>, PodcastNoteWriteResult> {
        val episodeId = PodcastNotePolicy.validVideoId(videoId)
            ?: return emptyList<PodcastNote>() to
                PodcastNoteWriteResult.INVALID_EPISODE
        return synchronized(LOCK) {
            val existing = PodcastNotesCodec.decode(
                prefs.getString(keyFor(episodeId), null),
                episodeId,
            )
            val (updated, result) = PodcastNotePolicy.delete(
                existing, noteId,
            )
            if (result == PodcastNoteWriteResult.SAVED) {
                writeLocked(episodeId, updated)
            }
            updated to result
        }
    }

    private fun writeLocked(
        episodeId: String,
        notes: List<PodcastNote>,
    ) {
        val editor = prefs.edit()
        if (notes.isEmpty()) {
            // Last note gone: drop the key, leave no husk.
            editor.remove(keyFor(episodeId))
        } else {
            editor.putString(
                keyFor(episodeId),
                PodcastNotesCodec.encode(notes),
            )
        }
        editor.apply()
    }

    companion object {
        /** Own prefs file: never a backup/AI source. */
        const val PREFS = "podcast_notes"
        private const val KEY_PREFIX = "notes_"
        private val LOCK = Any()

        fun keyFor(videoId: String): String = KEY_PREFIX + videoId

        fun fromContext(context: Context): PodcastNotesStore =
            PodcastNotesStore(
                context.getSharedPreferences(
                    PREFS, Context.MODE_PRIVATE,
                ),
            )
    }
}
