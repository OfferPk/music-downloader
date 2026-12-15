package com.offerpk.musicdownloader.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.LibraryRepository
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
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

    /**
     * Songs whose audio file is no longer on the phone (deleted
     * outside the app). Checked lightly when the library loads and
     * whenever the set of songs changes — not on every position /
     * favourite update. The rows are kept, never silently deleted:
     * the UI marks these songs so the user can see the file is gone
     * and delete the entry themselves if they want.
     */
    private val _missingFileSongIds = MutableStateFlow<Set<Long>>(emptySet())
    val missingFileSongIds: StateFlow<Set<Long>> = _missingFileSongIds.asStateFlow()

    init {
        viewModelScope.launch {
            repository.getAllSongs()
                .distinctUntilChangedBy { songs -> songs.map { it.id to it.filePath } }
                .collect { songs ->
                    _missingFileSongIds.value =
                        repository.findMissingFileSongIds(songs)
                }
        }
    }

    fun toggleFavourite(song: Song) {
        viewModelScope.launch { repository.toggleFavourite(song) }
    }

    /** Move a track to another section + its folder, safely. */
    fun moveCategory(
        song: Song,
        category: com.offerpk.musicdownloader.data.ContentCategory,
    ) {
        viewModelScope.launch {
            val file = java.io.File(song.filePath)
            var newPath = song.filePath
            if (file.exists()) {
                val musicRoot = file.parentFile?.let { parent ->
                    if (parent.name in listOf("Songs", "Naat", "Qawwali")) {
                        parent.parentFile
                    } else {
                        parent
                    }
                }
                val dir = java.io.File(musicRoot, category.folder)
                    .apply { mkdirs() }
                val target = java.io.File(dir, file.name)
                if (target.absolutePath != file.absolutePath &&
                    runCatching {
                        file.copyTo(target, overwrite = true)
                        file.delete()
                    }.isSuccess
                ) {
                    newPath = target.absolutePath
                }
            }
            repository.updateSong(
                song.copy(category = category.name, filePath = newPath),
            )
        }
    }

    /** Auto-sort preview counts + apply for existing library. */
    fun autoSortExisting() {
        viewModelScope.launch {
            repository.getAllSongsOnce().forEach { song ->
                val detected =
                    com.offerpk.musicdownloader.data.ContentCategoryClassifier
                        .classify(song.title, song.uploader)
                if (detected.name != song.category) {
                    moveCategory(song, detected)
                }
            }
        }
    }

    /** Remove only dead references whose files are gone (confirmed UI). */
    fun cleanupBrokenEntries() {
        viewModelScope.launch {
            val all = repository.getAllSongsOnce()
            val missing = repository.findMissingFileSongIds(all)
            all.filter { it.id in missing }.forEach { repository.deleteSong(it) }
        }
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
