package com.offerpk.musicdownloader.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface SongDao {
    // Library queries exclude trashed songs (v3.09): a trashed
    // row is invisible to library, favourites, playback, car,
    // backup and duplicate scans until restored.
    @Query(
        "SELECT * FROM songs WHERE trashedAt IS NULL " +
            "ORDER BY dateAdded DESC",
    )
    fun getAllSongs(): Flow<List<Song>>

    @Query(
        "SELECT * FROM songs WHERE isFavourite = 1 " +
            "AND trashedAt IS NULL ORDER BY dateAdded DESC",
    )
    fun getFavouriteSongs(): Flow<List<Song>>

    @Query(
        "SELECT * FROM songs WHERE trashedAt IS NULL " +
            "ORDER BY dateAdded DESC",
    )
    suspend fun getAllSongsOnce(): List<Song>

    /** Trashed songs, newest deletion first (v3.09). */
    @Query(
        "SELECT * FROM songs WHERE trashedAt IS NOT NULL " +
            "ORDER BY trashedAt DESC",
    )
    fun getTrashedSongs(): Flow<List<Song>>

    @Query(
        "SELECT * FROM songs WHERE trashedAt IS NOT NULL " +
            "ORDER BY trashedAt DESC",
    )
    suspend fun getTrashedSongsOnce(): List<Song>

    /**
     * Every row including trashed (v3.26): shared-file checks
     * before a trash move or permanent delete must see the
     * trashed copy too, or deleting it could take the live
     * copy's shared thumbnail/audio with it.
     */
    @Query("SELECT * FROM songs")
    suspend fun getAllSongsIncludingTrashedOnce(): List<Song>

    /** Move to trash: stamp + (possibly moved) file path. */
    @Query(
        "UPDATE songs SET trashedAt = :trashedAt, " +
            "filePath = :filePath, " +
            "trashOriginalPath = :originalPath WHERE id = :id",
    )
    suspend fun setTrashed(
        id: Long,
        trashedAt: Long,
        filePath: String,
        originalPath: String?,
    )

    /** Restore from trash: clear the stamp, path as restored. */
    @Query(
        "UPDATE songs SET trashedAt = NULL, filePath = :filePath, " +
            "trashOriginalPath = NULL WHERE id = :id",
    )
    suspend fun clearTrashed(id: Long, filePath: String)

    @Query("SELECT * FROM songs WHERE id = :id LIMIT 1")
    suspend fun getSongById(id: Long): Song?

    // A trashed copy does not block re-downloading the song, and
    // a backup restore treats it as not on the phone (v3.09).
    @Query(
        "SELECT * FROM songs WHERE videoId = :videoId " +
            "AND trashedAt IS NULL LIMIT 1",
    )
    suspend fun getSongByVideoId(videoId: String): Song?

    /** Every live copy of one videoId, one per category (v3.83). */
    @Query(
        "SELECT * FROM songs WHERE videoId = :videoId " +
            "AND trashedAt IS NULL",
    )
    suspend fun getSongsByVideoId(videoId: String): List<Song>

    /**
     * Every live copy of many videoIds (v4.59 playlist
     * preview marking). Read-only; the caller chunks
     * the id list so the bound-variable count stays
     * far below SQLite's limit on every Android
     * version. Trashed rows never mark a song owned.
     */
    @Query(
        "SELECT * FROM songs WHERE videoId IN (:videoIds) " +
            "AND trashedAt IS NULL",
    )
    suspend fun getSongsByVideoIds(
        videoIds: List<String>,
    ): List<Song>

    /**
     * New rows only (id 0). Never REPLACE: SQLite deletes the
     * conflicting row first, and the ON DELETE CASCADE foreign
     * keys from library_songs / track_bookmarks would silently
     * wipe playlist membership and bookmarks on a re-download
     * (v2.94). Existing rows go through [update] — see
     * [SongRepository.addSong]. ABORT makes any accidental
     * duplicate-id insert fail loudly instead of losing data.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(song: Song): Long

    @Update
    suspend fun update(song: Song)

    @Delete
    suspend fun delete(song: Song)

    @Query(
        "UPDATE songs SET isFavourite = :favourite, " +
            "favoritedAt = CASE WHEN :favourite THEN :now ELSE NULL END " +
            "WHERE id = :id",
    )
    suspend fun setFavourite(id: Long, favourite: Boolean, now: Long)

    /** v4.18 atomic toggle; stale snapshots cannot re-write. */
    @Query(
        "UPDATE songs SET isFavourite = NOT isFavourite, " +
            "favoritedAt = CASE WHEN NOT isFavourite " +
            "THEN :now ELSE NULL END WHERE id = :id",
    )
    suspend fun toggleFavourite(id: Long, now: Long)

    /** Exact favourite + timestamp (restore undo, v3.08). */
    @Query(
        "UPDATE songs SET isFavourite = :favourite, " +
            "favoritedAt = :favoritedAt WHERE id = :id",
    )
    suspend fun setFavouriteExact(
        id: Long,
        favourite: Boolean,
        favoritedAt: Long?,
    )

    /**
     * v4.32: mark the exact (videoId, category) row as
     * an AI download. Set-true only; category-scoped so
     * sections never tag each other.
     */
    @Query(
        "UPDATE songs SET isAiDownload = 1 " +
            "WHERE videoId = :videoId AND category = :category",
    )
    suspend fun markAiDownload(videoId: String, category: String)

    @Query("UPDATE songs SET category = :category WHERE id = :id")
    suspend fun setCategory(id: Long, category: String)

    /**
     * Category move with its new file path, touching only those
     * two columns — a whole-row update from a stale copy could
     * revert a play recorded (or a favourite toggled) meanwhile.
     */
    @Query(
        "UPDATE songs SET category = :category, filePath = :filePath " +
            "WHERE id = :id",
    )
    suspend fun setCategoryAndPath(id: Long, category: String, filePath: String)

    /**
     * Relink (v3.10): point a missing song's row at the file
     * found for it. Only the path column moves — favourite,
     * playlists, bookmarks, lyrics and stats are untouched —
     * and a trashed row can never be relinked through here.
     */
    @Query(
        "UPDATE songs SET filePath = :filePath " +
            "WHERE id = :id AND trashedAt IS NULL",
    )
    suspend fun setFilePath(id: Long, filePath: String)

    @Query("UPDATE songs SET durationSec = :durationSec WHERE id = :id")
    suspend fun setDurationSec(id: Long, durationSec: Long)

    @Query("UPDATE songs SET qualityLabel = :qualityLabel WHERE id = :id")
    suspend fun setQualityLabel(id: Long, qualityLabel: String?)

    @Query("UPDATE songs SET lastPositionMs = :positionMs WHERE id = :id")
    suspend fun savePosition(id: Long, positionMs: Long)

    /**
     * One real play: bump the count and stamp when, in one update
     * so the two can never disagree. Only these two columns move.
     */
    @Query(
        "UPDATE songs SET playCount = playCount + 1, " +
            "lastPlayedAt = :now WHERE id = :id",
    )
    suspend fun recordPlay(id: Long, now: Long)

    /** Custom cover pointer only; audio/original thumbnail untouched. */
    @Query("UPDATE songs SET customArtworkPath = :path WHERE id = :id")
    suspend fun setCustomArtworkPath(id: Long, path: String?)

    /**
     * Metadata editor write (v2.69): only the five editable
     * columns move. File path, category, favourite, stats and
     * resume point are untouched, so an edit can never rename
     * the file, move sections or reset listening history.
     */
    @Query(
        "UPDATE songs SET title = :title, uploader = :artist, " +
            "album = :album, releaseYear = :releaseYear, " +
            "genre = :genre WHERE id = :id",
    )
    suspend fun setMetadata(
        id: Long,
        title: String,
        artist: String,
        album: String?,
        releaseYear: Int?,
        genre: String?,
    )

    /**
     * Loudness measurement write (v2.72): only the five loudness
     * columns move, and only while the row still points at the
     * file that was measured — a category move or re-download
     * mid-analysis can never inherit the old file's gain.
     */
    @Query(
        "UPDATE songs SET loudnessLufs = :integratedLufs, " +
            "loudnessPeakDbfs = :peakDbfs, " +
            "loudnessMeasuredAt = :measuredAt, " +
            "loudnessFileSize = :fileSize, " +
            "loudnessFileModifiedAt = :fileModifiedAt " +
            "WHERE id = :id AND filePath = :filePath",
    )
    suspend fun setLoudness(
        id: Long,
        filePath: String,
        integratedLufs: Double,
        peakDbfs: Double,
        measuredAt: Long,
        fileSize: Long,
        fileModifiedAt: Long,
    )

    @Query(
        "UPDATE songs SET skipStartMs = :startMs, skipEndMs = :endMs, " +
            "skipUpdatedAt = :updatedAt WHERE id = :id",
    )
    suspend fun setSkipRange(id: Long, startMs: Long?, endMs: Long?, updatedAt: Long?)

    @Query(
        "UPDATE songs SET boostSpeakerDb = :speakerDb, " +
            "boostHeadphoneDb = :headphoneDb, boostCarDb = :carDb WHERE id = :id",
    )
    suspend fun setBoost(id: Long, speakerDb: Float?, headphoneDb: Float?, carDb: Float?)

    /** Auto-DJ measurement write (v3.60): only the six dj columns
     * move, and only while the row still points at the file that
     * was measured — same guard as loudness. */
    @Query(
        "UPDATE songs SET djBpm = :bpm, djEnergy = :energy, " +
            "djConfidence = :confidence, djAnalyzedAt = :analyzedAt, " +
            "djFileSize = :fileSize, djFileModifiedAt = :fileModifiedAt " +
            "WHERE id = :id AND filePath = :filePath",
    )
    suspend fun setDjMeasurement(
        id: Long,
        filePath: String,
        bpm: Float,
        energy: Float,
        confidence: Float,
        analyzedAt: Long,
        fileSize: Long,
        fileModifiedAt: Long,
    )

    /** Restores listening stats from a backup (already merged: max wins). */
    @Query(
        "UPDATE songs SET playCount = :playCount, " +
            "lastPlayedAt = :lastPlayedAt WHERE id = :id",
    )
    suspend fun setPlayStats(id: Long, playCount: Int, lastPlayedAt: Long?)

    /** v4.21 backup restore: only ever move add time earlier. */
    @Query(
        "UPDATE songs SET dateAdded = :dateAddedMs WHERE id = :id " +
            "AND (dateAdded <= 0 OR dateAdded > :dateAddedMs)",
    )
    suspend fun setDateAddedEarlier(id: Long, dateAddedMs: Long)
}
