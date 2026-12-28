package com.offerpk.musicdownloader.data

/**
 * Safe metadata editor planning (v2.69).
 *
 * Audit of what existed before: downloads embedded title/artist
 * (and thumbnail) into mp3/m4a files through yt-dlp, and the
 * library row stored only title + uploader. Album/year/genre
 * lived nowhere the user could see or fix, and there was no
 * editor at all. This file is the pure core of the editor:
 * validation, change preview, bulk artist/album planning, undo
 * planning and the database/file consistency decision. It never
 * touches a file or the database itself, so every rule is
 * unit-tested without Android.
 *
 * Safety contract:
 * - Editing metadata never renames the file, never changes the
 *   category (Songs / Naat / Qawwali isolation is untouched) and
 *   never rewrites audio bytes; the tag writer only replaces the
 *   ID3 tag region of an mp3 and copies the audio segment
 *   byte-for-byte (see MetadataTagWriter).
 * - If writing the file tag fails, the database is NOT updated:
 *   the library keeps showing the old values that still match
 *   the file, instead of the two silently disagreeing.
 * - Formats whose tags this app cannot rewrite safely (m4a and
 *   friends) or a missing file are library-only edits, and only
 *   after the preview said so and the user confirmed anyway.
 */

/** The five editable fields, as stored/shown for one track. */
data class TrackMetadata(
    val title: String,
    val artist: String,
    val album: String? = null,
    val year: Int? = null,
    val genre: String? = null,
) {
    companion object {
        fun fromSong(song: Song): TrackMetadata = TrackMetadata(
            title = song.title,
            artist = song.uploader,
            album = song.album,
            year = song.releaseYear,
            genre = song.genre,
        )
    }
}

/** Raw text from the editor fields, before validation. */
data class MetadataDraft(
    val title: String,
    val artist: String,
    val album: String = "",
    val year: String = "",
    val genre: String = "",
) {
    companion object {
        fun from(metadata: TrackMetadata): MetadataDraft = MetadataDraft(
            title = metadata.title,
            artist = metadata.artist,
            album = metadata.album ?: "",
            year = metadata.year?.toString() ?: "",
            genre = metadata.genre ?: "",
        )
    }
}

enum class MetadataField { TITLE, ARTIST, ALBUM, YEAR, GENRE }

enum class MetadataError {
    TITLE_BLANK,
    ARTIST_BLANK,
    TITLE_TOO_LONG,
    ARTIST_TOO_LONG,
    ALBUM_TOO_LONG,
    GENRE_TOO_LONG,
    YEAR_NOT_A_YEAR,
    YEAR_OUT_OF_RANGE,
    CONTROL_CHARACTERS,
}

/** Validation outcome: exactly one of [metadata] / [errors] is set. */
data class MetadataValidation(
    val metadata: TrackMetadata?,
    val errors: List<MetadataError>,
) {
    val isValid: Boolean get() = metadata != null && errors.isEmpty()
}

/** One field's old -> new values, for the preview step. */
data class MetadataChange(
    val field: MetadataField,
    val oldValue: String?,
    val newValue: String?,
)

object MetadataEditor {

    const val MAX_TEXT_LENGTH = 200
    const val MIN_YEAR = 1900
    const val MAX_YEAR = 2100

    private val WHITESPACE = Regex("\\s+")

    /** Trim + collapse inner whitespace runs to single spaces. */
    fun normalizeText(raw: String): String =
        WHITESPACE.replace(raw, " ").trim()

    private fun hasControlCharacters(raw: String): Boolean =
        raw.any { it.isISOControl() && !it.isWhitespace() }

    /**
     * Validate + normalize a draft. Title and artist are required
     * (the library row cannot be blank); album/genre may be
     * cleared to null; year may be cleared, otherwise it must be
     * a plain 4-digit year in [MIN_YEAR]..[MAX_YEAR]. Nothing is
     * silently truncated: over-long text is an error the user
     * sees, not a surprise edit.
     */
    fun validate(draft: MetadataDraft): MetadataValidation {
        val errors = mutableListOf<MetadataError>()
        val fields = listOf(draft.title, draft.artist, draft.album, draft.genre)
        if (fields.any { hasControlCharacters(it) }) {
            errors += MetadataError.CONTROL_CHARACTERS
        }
        val title = normalizeText(draft.title)
        val artist = normalizeText(draft.artist)
        val album = normalizeText(draft.album)
        val genre = normalizeText(draft.genre)
        if (title.isEmpty()) errors += MetadataError.TITLE_BLANK
        if (artist.isEmpty()) errors += MetadataError.ARTIST_BLANK
        if (title.length > MAX_TEXT_LENGTH) errors += MetadataError.TITLE_TOO_LONG
        if (artist.length > MAX_TEXT_LENGTH) errors += MetadataError.ARTIST_TOO_LONG
        if (album.length > MAX_TEXT_LENGTH) errors += MetadataError.ALBUM_TOO_LONG
        if (genre.length > MAX_TEXT_LENGTH) errors += MetadataError.GENRE_TOO_LONG

        val yearText = draft.year.trim()
        var year: Int? = null
        if (yearText.isNotEmpty()) {
            val foldedYear = yearText.map { ch ->
                when (ch.code) {
                    in 0x0660..0x0669 -> '0' + (ch.code - 0x0660)
                    in 0x06F0..0x06F9 -> '0' + (ch.code - 0x06F0)
                    else -> ch
                }
            }.joinToString("")
            val parsed = foldedYear.takeIf {
                it.length == 4 && it.all(Char::isDigit)
            }?.toIntOrNull()
            when {
                parsed == null -> errors += MetadataError.YEAR_NOT_A_YEAR
                parsed !in MIN_YEAR..MAX_YEAR ->
                    errors += MetadataError.YEAR_OUT_OF_RANGE
                else -> year = parsed
            }
        }
        if (errors.isNotEmpty()) return MetadataValidation(null, errors)
        return MetadataValidation(
            TrackMetadata(
                title = title,
                artist = artist,
                album = album.ifEmpty { null },
                year = year,
                genre = genre.ifEmpty { null },
            ),
            emptyList(),
        )
    }

    /** Only the fields that actually change, in display order. */
    fun preview(
        old: TrackMetadata,
        new: TrackMetadata,
    ): List<MetadataChange> {
        val changes = mutableListOf<MetadataChange>()
        if (old.title != new.title) {
            changes += MetadataChange(MetadataField.TITLE, old.title, new.title)
        }
        if (old.artist != new.artist) {
            changes += MetadataChange(MetadataField.ARTIST, old.artist, new.artist)
        }
        if (old.album != new.album) {
            changes += MetadataChange(MetadataField.ALBUM, old.album, new.album)
        }
        if (old.year != new.year) {
            changes += MetadataChange(
                MetadataField.YEAR,
                old.year?.toString(),
                new.year?.toString(),
            )
        }
        if (old.genre != new.genre) {
            changes += MetadataChange(MetadataField.GENRE, old.genre, new.genre)
        }
        return changes
    }

    fun hasChanges(old: TrackMetadata, new: TrackMetadata): Boolean =
        preview(old, new).isNotEmpty()
}

/** One track's planned bulk change: full old and new metadata. */
data class BulkMetadataChange(
    val songId: Long,
    val old: TrackMetadata,
    val new: TrackMetadata,
)

/**
 * Bulk artist/album correction plan. [requiresConfirmation] is
 * always true when anything would change: the UI must show the
 * counts and get an explicit confirm before applying.
 */
data class BulkMetadataPlan(
    val toChange: List<BulkMetadataChange>,
    val unchangedCount: Int,
    val errors: List<MetadataError>,
) {
    val requiresConfirmation: Boolean get() = toChange.isNotEmpty()
    val isValid: Boolean get() = errors.isEmpty()
}

object BulkMetadataPlanner {

    /**
     * Plan setting artist and/or album on [selected]. A null or
     * blank [artist]/[album] means "leave that field as it is"
     * (bulk edit never clears a field by accident); at least one
     * of them must be given. Tracks already carrying the wanted
     * values are counted unchanged and left untouched, duplicate
     * ids are planned once, and title/year/genre/category/file
     * name are never part of a bulk plan.
     */
    fun plan(
        selected: List<Song>,
        artist: String?,
        album: String?,
    ): BulkMetadataPlan {
        val errors = mutableListOf<MetadataError>()
        val newArtist = artist?.let { MetadataEditor.normalizeText(it) }
            ?.ifEmpty { null }
        val newAlbum = album?.let { MetadataEditor.normalizeText(it) }
            ?.ifEmpty { null }
        if (newArtist != null && newArtist.length > MetadataEditor.MAX_TEXT_LENGTH) {
            errors += MetadataError.ARTIST_TOO_LONG
        }
        if (newAlbum != null && newAlbum.length > MetadataEditor.MAX_TEXT_LENGTH) {
            errors += MetadataError.ALBUM_TOO_LONG
        }
        if (listOfNotNull(artist, album).any { raw ->
                raw.any { it.isISOControl() && !it.isWhitespace() }
            }
        ) {
            errors += MetadataError.CONTROL_CHARACTERS
        }
        if (newArtist == null && newAlbum == null) {
            // Nothing asked for: not an error the user typed, just
            // an empty plan the UI keeps the confirm button off for.
            return BulkMetadataPlan(emptyList(), selected.size, errors)
        }
        if (errors.isNotEmpty()) {
            return BulkMetadataPlan(emptyList(), selected.size, errors)
        }
        val seen = HashSet<Long>()
        val toChange = mutableListOf<BulkMetadataChange>()
        var unchanged = 0
        for (song in selected) {
            if (!seen.add(song.id)) continue
            val old = TrackMetadata.fromSong(song)
            val new = old.copy(
                artist = newArtist ?: old.artist,
                album = newAlbum ?: old.album,
            )
            if (new == old) {
                unchanged++
            } else {
                toChange += BulkMetadataChange(song.id, old, new)
            }
        }
        return BulkMetadataPlan(toChange, unchanged, emptyList())
    }
}

/**
 * Everything needed to undo one applied edit: the values before
 * it and the values it applied. Kept in memory only (the last
 * edit / last bulk edit); it is not persisted, so an app restart
 * simply has nothing to undo rather than a stale undo.
 */
data class MetadataUndo(
    val songId: Long,
    val previous: TrackMetadata,
    val applied: TrackMetadata,
)

sealed interface UndoPlan {
    /** Safe to restore [MetadataUndo.previous]. */
    data class Restore(val metadata: TrackMetadata) : UndoPlan

    /** The track changed again after the edit; undo would clobber it. */
    data object Conflict : UndoPlan

    /** Already back at the previous values; nothing to do. */
    data object AlreadyUndone : UndoPlan
}

object MetadataUndoPlanner {

    fun plan(current: TrackMetadata, undo: MetadataUndo): UndoPlan = when {
        current == undo.previous -> UndoPlan.AlreadyUndone
        current == undo.applied -> UndoPlan.Restore(undo.previous)
        else -> UndoPlan.Conflict
    }
}

/** What happened when the file's own tags were (not) written. */
enum class TagWriteOutcome {
    /** File tags now carry the new values. */
    WRITTEN,

    /** Format whose tags are not rewritten (m4a/aac/opus/ogg...). */
    UNSUPPORTED_FORMAT,

    /** The audio file is not on the phone any more. */
    FILE_MISSING,

    /** Writing was attempted and failed; original file untouched. */
    FAILED,
}

enum class MetadataCommitDecision {
    /** Update the database; file and library agree. */
    COMMIT,

    /** Update the database only, as the preview warned + user confirmed. */
    COMMIT_LIBRARY_ONLY,

    /** Change nothing: old database values still match the file. */
    ABORT_KEEP_OLD,
}

object MetadataConsistency {

    /**
     * The consistency rule in one place:
     * - tag written -> commit;
     * - unsupported format / missing file -> commit library-only
     *   only when the preview disclosed it and the user confirmed
     *   ([libraryOnlyAccepted]); otherwise abort;
     * - a failed tag write -> always abort, even if library-only
     *   was accepted for other tracks: a failure is not consent
     *   to let the database and the file disagree.
     */
    fun decide(
        outcome: TagWriteOutcome,
        libraryOnlyAccepted: Boolean,
    ): MetadataCommitDecision = when (outcome) {
        TagWriteOutcome.WRITTEN -> MetadataCommitDecision.COMMIT
        TagWriteOutcome.UNSUPPORTED_FORMAT,
        TagWriteOutcome.FILE_MISSING,
        -> if (libraryOnlyAccepted) {
            MetadataCommitDecision.COMMIT_LIBRARY_ONLY
        } else {
            MetadataCommitDecision.ABORT_KEEP_OLD
        }
        TagWriteOutcome.FAILED -> MetadataCommitDecision.ABORT_KEEP_OLD
    }

    /** True when this file's tags will be rewritten on save (mp3). */
    fun tagWriteSupported(filePath: String): Boolean =
        filePath.substringAfterLast('.', "")
            .equals("mp3", ignoreCase = true)
}
