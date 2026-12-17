package com.offerpk.musicdownloader.data

import kotlinx.coroutines.flow.Flow

class LibraryRepository(private val dao: LibraryDao) {
    fun getLibrariesWithCounts(): Flow<List<LibraryWithCount>> =
        dao.getLibrariesWithCounts()

    suspend fun getLibraryById(id: Long): Library? = dao.getLibraryById(id)

    /** One-shot reads for the Android Auto browse tree. */
    suspend fun getLibrariesOnce(): List<Library> = dao.getLibrariesOnce()

    suspend fun getLibrarySongsOnce(libraryId: Long): List<Song> =
        dao.getLibrarySongsOnce(libraryId)

    fun getLibrarySongs(libraryId: Long): Flow<List<Song>> =
        dao.getLibrarySongs(libraryId)

    suspend fun getLibraryIdsForSong(songId: Long): List<Long> =
        dao.getLibraryIdsForSong(songId)

    /** Creates a library with the user's own name; returns its id. */
    suspend fun createLibrary(name: String): Long =
        dao.insertLibrary(Library(name = name.trim()))

    suspend fun renameLibrary(library: Library, newName: String) {
        dao.renameLibrary(library.id, newName.trim(), System.currentTimeMillis())
    }

    /** Sets/clears the custom playlist cover pointer only. */
    suspend fun setCustomArtworkPath(libraryId: Long, path: String?) {
        dao.setCustomArtworkPath(libraryId, path, System.currentTimeMillis())
    }

    /** Deletes the library only — its songs and files stay in the gallery. */
    suspend fun deleteLibrary(library: Library) {
        dao.deleteLibrary(library)
        // Only this playlist's managed custom-cover copy goes.
        CustomArtwork.deleteManaged(library.customArtworkPath)
    }

    /**
     * Adds one song; returns false when it was already in this
     * library (duplicate guard — the existing entry, including its
     * playlist position, is left exactly as it was).
     */
    suspend fun addSongToLibrary(libraryId: Long, songId: Long): Boolean =
        dao.addSongToLibrary(
            LibrarySong(libraryId = libraryId, songId = songId),
        ) != -1L

    /** Adds at an explicit playlist position (backup import keeps backup order). */
    suspend fun addSongToLibrary(libraryId: Long, songId: Long, sortOrder: Long) {
        dao.addSongToLibrary(
            LibrarySong(libraryId = libraryId, songId = songId, sortOrder = sortOrder),
        )
    }

    /** Highest playlist position in use, or null when the library is empty. */
    suspend fun maxSortOrder(libraryId: Long): Long? = dao.maxSortOrder(libraryId)

    /**
     * Adds a batch, skipping songs already in the library and
     * repeats inside the batch itself. Returns (added, skipped).
     * Membership is the only filter — a custom playlist may mix
     * Songs / Naat / Qawwali on purpose, so category never blocks
     * an add here.
     */
    suspend fun addSongsToLibrary(
        libraryId: Long,
        songIds: List<Long>,
    ): Pair<Int, Int> {
        var added = 0
        for (songId in songIds.distinct()) {
            if (addSongToLibrary(libraryId, songId)) added++
        }
        return added to (songIds.size - added)
    }

    /** Removes the song from this library only — the file stays downloaded. */
    suspend fun removeSongFromLibrary(libraryId: Long, songId: Long) {
        dao.removeSongFromLibrary(libraryId, songId)
    }
}
