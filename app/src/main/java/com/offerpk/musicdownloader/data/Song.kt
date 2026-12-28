package com.offerpk.musicdownloader.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * One downloaded song. The audio is a local file on the phone — playback is
 * fully offline, so the row only points at files, never at a stream.
 */
@Entity(
    tableName = "songs",
    indices = [
        Index("sourceHash"),
        // Library performance (DB v8, additive indexes only):
        // newest-first list, favourites list, duplicate lookup.
        Index("dateAdded"),
        Index(value = ["isFavourite", "dateAdded"]),
        Index("videoId"),
        // Listening stats (DB v10, additive indexes only):
        // recently-played and most-played ranking.
        Index("lastPlayedAt"),
        Index("playCount"),
    ],
)
data class Song(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** YouTube video id (11 chars) — also the audio file's basename. */
    val videoId: String,
    val title: String,
    val uploader: String,
    /** Seconds, from yt-dlp. */
    val durationSec: Long,
    /** Absolute path of the downloaded audio file (mp3 / m4a). */
    val filePath: String,
    /** Absolute path of the downloaded thumbnail, or null if none was saved. */
    val thumbnailPath: String?,
    val isFavourite: Boolean = false,
    val dateAdded: Long = System.currentTimeMillis(),
    /** Resume point inside the file, in milliseconds. */
    val lastPositionMs: Long = 0L,
    /** Quality badge label, e.g. "320k MP3" / "M4A". Null on old rows. */
    val qualityLabel: String? = null,
    /** When favourited (epoch ms), null when not a favourite. */
    val favoritedAt: Long? = null,
    /** SHA-256 of the normalised source id/URL, for duplicate checks. */
    val sourceHash: String? = null,
    /** SONGS / NAAT / QAWWALI — strict playback isolation. */
    val category: String = "SONGS",
    /**
     * How many times this track has actually started playing
     * (v2.58). Counting starts when this version first runs —
     * older listening was never recorded, so existing rows start
     * at 0 rather than carrying an invented history.
     */
    val playCount: Int = 0,
    /** When it last started playing (epoch ms), null if never. */
    val lastPlayedAt: Long? = null,
    /**
     * App-private custom cover copy (v2.63), or null to use
     * [thumbnailPath]. Setting/removing it never touches the
     * audio file or the original thumbnail.
     */
    val customArtworkPath: String? = null,
    /**
     * Editable metadata (v2.69, DB v13): album / release year /
     * genre. Null means "not set" — older rows and downloads
     * whose tags carried none stay null until the user edits
     * them in the metadata editor. Title stays [title] and the
     * artist stays [uploader], so no existing query changes.
     */
    val album: String? = null,
    val releaseYear: Int? = null,
    val genre: String? = null,
    /**
     * Measured loudness (v2.72, DB v14): K-weighted integrated
     * LUFS + decoded sample peak dBFS, measured in the background
     * from the downloaded file itself. Null means "not measured
     * yet" — such a track plays at gain 1, never a guessed gain.
     * [loudnessFileSize]/[loudnessFileModifiedAt] pin the
     * measurement to the exact file it came from; a replaced
     * file is unknown again until re-measured. The audio file
     * itself is never modified by measuring it.
     */
    val loudnessLufs: Double? = null,
    val loudnessPeakDbfs: Double? = null,
    val loudnessMeasuredAt: Long? = null,
    val loudnessFileSize: Long? = null,
    val loudnessFileModifiedAt: Long? = null,
    /**
     * Trash (v3.09, DB v17): when the user deleted this song into
     * the 30-day trash, or null while it is in the library. A
     * trashed row keeps every field and its playlist/bookmark/
     * lyrics links, so restore is exact; every library query
     * excludes trashed rows. [trashOriginalPath] is where the
     * audio lived before the move to the app-private trash
     * folder, so restore can put it back (null for reference-
     * imported tracks, whose original file is never moved).
     */
    val trashedAt: Long? = null,
    val trashOriginalPath: String? = null,
    /** Per-song intro/outro skip (v3.59, DB v18); null = untouched side. */
    val skipStartMs: Long? = null,
    val skipEndMs: Long? = null,
    val skipUpdatedAt: Long? = null,
    /** Per-song safe volume boost by output (v3.59); null = route default. */
    val boostSpeakerDb: Float? = null,
    val boostHeadphoneDb: Float? = null,
    val boostCarDb: Float? = null,
    /**
     * Auto-DJ measurement (v3.60, DB v19): tempo 60-180, energy
     * 0..1 and confidence, measured on-device from the middle
     * of the file. Null = not measured yet; the planner never
     * invents a tempo for such a track. Size/modified pin the
     * measurement to the exact file, like loudness.
     */
    val djBpm: Float? = null,
    val djEnergy: Float? = null,
    val djConfidence: Float? = null,
    val djAnalyzedAt: Long? = null,
    val djFileSize: Long? = null,
    val djFileModifiedAt: Long? = null,
    /**
     * AI-download tag (v4.32, DB v20): durable on the
     * row itself, so the AI badge and the delete
     * tombstone survive the AI entry being evicted.
     * Only ever set true (backfill / AI land / backup
     * merge); an ordinary download never clears it.
     */
    val isAiDownload: Boolean = false,
)
