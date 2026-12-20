package com.offerpk.musicdownloader.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface LibraryDao {
    @Query(
        "SELECT l.*, " +
            "(SELECT COUNT(*) FROM library_songs ls " +
            "INNER JOIN songs s ON s.id = ls.songId " +
            "WHERE ls.libraryId = l.id " +
            "AND s.trashedAt IS NULL) AS songCount, " +
            "(SELECT COALESCE(SUM(MAX(s.durationSec, 0)), 0) FROM songs s " +
            "INNER JOIN library_songs ls ON ls.songId = s.id " +
            "WHERE ls.libraryId = l.id " +
            "AND s.trashedAt IS NULL) AS totalDurationSec, " +
            "(SELECT GROUP_CONCAT(thumbnailPath, char(31)) FROM " +
            "(SELECT CASE WHEN s.customArtworkPath IS NOT NULL " +
            "AND s.customArtworkPath != '' THEN s.customArtworkPath " +
            "ELSE s.thumbnailPath END AS thumbnailPath FROM songs s " +
            "INNER JOIN library_songs ls ON ls.songId = s.id " +
            "WHERE ls.libraryId = l.id AND s.trashedAt IS NULL AND " +
            "((s.customArtworkPath IS NOT NULL AND s.customArtworkPath != '') " +
            "OR (s.thumbnailPath IS NOT NULL AND s.thumbnailPath != '')) " +
            "ORDER BY ls.sortOrder ASC, ls.addedAt ASC LIMIT 4)) " +
            "AS coverPaths " +
            "FROM libraries l ORDER BY l.createdAt DESC",
    )
    fun getLibrariesWithCounts(): Flow<List<LibraryWithCount>>

    @Query("SELECT * FROM libraries WHERE id = :id LIMIT 1")
    suspend fun getLibraryById(id: Long): Library?

    /** Custom cover pointer only; member songs/files untouched. */
    @Query(
        "UPDATE libraries SET customArtworkPath = :path, " +
            "updatedAt = :now WHERE id = :id",
    )
    suspend fun setCustomArtworkPath(id: Long, path: String?, now: Long)

    // One-shot reads for the Android Auto browse tree (the Flow versions
    // above serve the phone UI; the car asks once per node).
    @Query("SELECT * FROM libraries ORDER BY createdAt DESC")
    suspend fun getLibrariesOnce(): List<Library>

    @Query(
        "SELECT s.* FROM songs s INNER JOIN library_songs ls " +
            "ON ls.songId = s.id WHERE ls.libraryId = :libraryId AND s.trashedAt IS NULL " +
            "ORDER BY ls.sortOrder ASC, ls.addedAt ASC",
    )
    suspend fun getLibrarySongsOnce(libraryId: Long): List<Song>

    @Query(
        "SELECT s.* FROM songs s INNER JOIN library_songs ls " +
            "ON ls.songId = s.id WHERE ls.libraryId = :libraryId AND s.trashedAt IS NULL " +
            "ORDER BY ls.sortOrder ASC, ls.addedAt ASC",
    )
    fun getLibrarySongs(libraryId: Long): Flow<List<Song>>

    /** Highest playlist position in use, or null when empty (backup import appends after it). */
    @Query("SELECT MAX(sortOrder) FROM library_songs WHERE libraryId = :libraryId")
    suspend fun maxSortOrder(libraryId: Long): Long?

    @Query("SELECT libraryId FROM library_songs WHERE songId = :songId")
    suspend fun getLibraryIdsForSong(songId: Long): List<Long>

    /** Rename only — a stale whole row must never revert the cover. */
    @Query(
        "UPDATE libraries SET name = :name, updatedAt = :now WHERE id = :id",
    )
    suspend fun renameLibrary(id: Long, name: String, now: Long)

    @Insert
    suspend fun insertLibrary(library: Library): Long

    @Update
    suspend fun updateLibrary(library: Library)

    @Delete
    suspend fun deleteLibrary(library: Library)

    /**
     * IGNORE keeps the duplicate-in-playlist guard in the database:
     * returns the new row id, or -1 when the song was already in
     * this library and nothing was inserted.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun addSongToLibrary(crossRef: LibrarySong): Long

    @Query(
        "UPDATE library_songs SET sortOrder = :sortOrder " +
            "WHERE libraryId = :libraryId AND songId = :songId",
    )
    suspend fun setSortOrder(libraryId: Long, songId: Long, sortOrder: Long)

    @Query(
        "DELETE FROM library_songs " +
            "WHERE libraryId = :libraryId AND songId = :songId",
    )
    suspend fun removeSongFromLibrary(libraryId: Long, songId: Long)
}
