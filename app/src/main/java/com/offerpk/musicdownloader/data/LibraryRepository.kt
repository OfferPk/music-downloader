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
        dao.updateLibrary(library.copy(name = newName.trim()))
    }

    /** Deletes the library only — its songs and files stay in the gallery. */
    suspend fun deleteLibrary(library: Library) {
        dao.deleteLibrary(library)
    }

    suspend fun addSongToLibrary(libraryId: Long, songId: Long) {
        dao.addSongToLibrary(LibrarySong(libraryId = libraryId, songId = songId))
    }

    /** Adds at an explicit playlist position (backup import keeps backup order). */
    suspend fun addSongToLibrary(libraryId: Long, songId: Long, sortOrder: Long) {
        dao.addSongToLibrary(
            LibrarySong(libraryId = libraryId, songId = songId, sortOrder = sortOrder),
        )
    }

    /** Highest playlist position in use, or null when the library is empty. */
    suspend fun maxSortOrder(libraryId: Long): Long? = dao.maxSortOrder(libraryId)

    suspend fun addSongsToLibrary(libraryId: Long, songIds: List<Long>) {
        songIds.forEach { songId ->
            dao.addSongToLibrary(LibrarySong(libraryId = libraryId, songId = songId))
        }
    }

    /** Removes the song from this library only — the file stays downloaded. */
    suspend fun removeSongFromLibrary(libraryId: Long, songId: Long) {
        dao.removeSongFromLibrary(libraryId, songId)
    }
}
