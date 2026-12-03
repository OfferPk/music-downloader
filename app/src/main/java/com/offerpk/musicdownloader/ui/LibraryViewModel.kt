package com.offerpk.musicdownloader.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.LibraryRepository
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class LibraryViewModel(
    private val repository: SongRepository,
    private val libraryRepository: LibraryRepository,
) : ViewModel() {
    val songs: StateFlow<List<Song>> = repository.getAllSongs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val favourites: StateFlow<List<Song>> = repository.getFavouriteSongs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Custom libraries, newest first, with their song counts. */
    val libraries: StateFlow<List<LibraryWithCount>> =
        libraryRepository.getLibrariesWithCounts()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun toggleFavourite(song: Song) {
        viewModelScope.launch { repository.toggleFavourite(song) }
    }

    fun deleteSong(song: Song) {
        viewModelScope.launch { repository.deleteSong(song) }
    }

    /** Songs in one custom library, newest added first. */
    fun librarySongs(libraryId: Long): Flow<List<Song>> =
        libraryRepository.getLibrarySongs(libraryId)

    suspend fun libraryById(id: Long): Library? = libraryRepository.getLibraryById(id)

    suspend fun libraryIdsForSong(songId: Long): List<Long> =
        libraryRepository.getLibraryIdsForSong(songId)

    fun createLibrary(name: String) {
        if (name.isBlank()) return
        viewModelScope.launch { libraryRepository.createLibrary(name) }
    }

    /** Creates a library and adds one song to it, in one step. */
    fun createLibraryWithSong(name: String, song: Song) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = libraryRepository.createLibrary(name)
            libraryRepository.addSongToLibrary(id, song.id)
        }
    }

    fun renameLibrary(library: Library, newName: String) {
        if (newName.isBlank()) return
        viewModelScope.launch { libraryRepository.renameLibrary(library, newName) }
    }

    fun deleteLibrary(library: Library) {
        viewModelScope.launch { libraryRepository.deleteLibrary(library) }
    }

    fun addSongToLibrary(libraryId: Long, song: Song) {
        viewModelScope.launch { libraryRepository.addSongToLibrary(libraryId, song.id) }
    }

    fun addSongsToLibrary(libraryId: Long, songs: List<Song>) {
        viewModelScope.launch {
            libraryRepository.addSongsToLibrary(libraryId, songs.map { it.id })
        }
    }

    fun removeSongFromLibrary(libraryId: Long, song: Song) {
        viewModelScope.launch {
            libraryRepository.removeSongFromLibrary(libraryId, song.id)
        }
    }
}
