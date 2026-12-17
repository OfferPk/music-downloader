package com.offerpk.musicdownloader.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.CustomArtwork
import com.offerpk.musicdownloader.data.CustomArtworkStore
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.LibraryAutoSortPlanner
import com.offerpk.musicdownloader.data.LibraryRepository
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.PlaylistM3u
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LibraryViewModel(
    private val repository: SongRepository,
    private val libraryRepository: LibraryRepository,
    private val context: Context,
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

    /** True while a confirmed auto-sort is applying its moves. */
    private val _autoSortRunning = MutableStateFlow(false)
    val autoSortRunning: StateFlow<Boolean> = _autoSortRunning.asStateFlow()

    /** Outcome of the last confirmed auto-sort, for the Library UI. */
    private val _autoSortResult = MutableStateFlow<String?>(null)
    val autoSortResult: StateFlow<String?> = _autoSortResult.asStateFlow()

    private enum class MoveOutcome { MOVED, CATEGORY_ONLY, FAILED }

    /** Move a track to another section + its folder, safely. */
    fun moveCategory(song: Song, category: ContentCategory) {
        viewModelScope.launch { moveCategorySafely(song, category) }
    }

    /**
     * Applies an auto-sort of the existing library. Call this only
     * after the user has seen the preview counts and confirmed:
     * the plan is rebuilt from the database here, then applied one
     * track at a time (never in parallel, so two moves can never
     * race for the same target name).
     */
    fun autoSortExisting() {
        if (_autoSortRunning.value) return
        viewModelScope.launch {
            _autoSortRunning.value = true
            _autoSortResult.value = null
            try {
                val preview = LibraryAutoSortPlanner.preview(
                    repository.getAllSongsOnce(),
                )
                var moved = 0
                var categoryOnly = 0
                var failed = 0
                for (move in preview.moves) {
                    when (moveCategorySafely(move.song, move.to)) {
                        MoveOutcome.MOVED -> moved++
                        MoveOutcome.CATEGORY_ONLY -> categoryOnly++
                        MoveOutcome.FAILED -> failed++
                    }
                }
                _autoSortResult.value = if (preview.moveCount == 0) {
                    context.getString(
                        R.string.autosort_all_correct,
                        preview.total,
                    )
                } else {
                    buildString {
                        append(
                            context.getString(
                                R.string.autosort_done,
                                moved,
                            ),
                        )
                        if (categoryOnly > 0) {
                            append(
                                context.getString(
                                    R.string.autosort_category_only,
                                    categoryOnly,
                                ),
                            )
                        }
                        if (failed > 0) {
                            append(
                                context.getString(
                                    R.string.autosort_failed_part,
                                    failed,
                                ),
                            )
                        }
                        append(
                            context.getString(
                                R.string.autosort_already_correct,
                                preview.unchanged,
                            ),
                        )
                    }
                }
            } catch (_: Exception) {
                _autoSortResult.value =
                    context.getString(R.string.autosort_stopped)
            } finally {
                _autoSortRunning.value = false
            }
        }
    }

    /**
     * Moves one track's file into [category]'s folder and updates
     * its stored category, without ever deleting or overwriting
     * user audio:
     * - a missing file updates the category only (nothing to move);
     * - an existing target name is never overwritten — the moved
     *   file gets a " (1)", " (2)", ... suffix instead;
     * - the copy lands in a temp file first and is size-checked
     *   before it is renamed into place, so a failed copy leaves
     *   the original exactly where it was;
     * - the database row is updated before the original is removed,
     *   and rolled back (file moved back) if that update fails.
     *   If removing the original then fails, a harmless duplicate
     *   remains rather than any audio being lost.
     */
    private suspend fun moveCategorySafely(
        song: Song,
        category: ContentCategory,
    ): MoveOutcome = withContext(Dispatchers.IO) {
        val file = java.io.File(song.filePath)
        if (!file.isFile) {
            repository.setCategory(song.id, category.name)
            return@withContext MoveOutcome.CATEGORY_ONLY
        }
        val parent = file.parentFile
            ?: return@withContext MoveOutcome.FAILED
        val categoryFolders =
            ContentCategory.entries.map { it.folder }
        val musicRoot = if (parent.name in categoryFolders) {
            parent.parentFile ?: return@withContext MoveOutcome.FAILED
        } else {
            parent
        }
        val dir = java.io.File(musicRoot, category.folder)
        if (!dir.isDirectory && !dir.mkdirs()) {
            return@withContext MoveOutcome.FAILED
        }
        if (parent.canonicalPath == dir.canonicalPath) {
            // Already in the right folder; only the label changes.
            repository.setCategory(song.id, category.name)
            return@withContext MoveOutcome.CATEGORY_ONLY
        }
        // First free target name — never overwrite another track.
        val base = file.nameWithoutExtension
        val ext = file.extension
        var target = java.io.File(dir, file.name)
        var suffix = 1
        while (target.exists() && suffix <= 1000) {
            val name = if (ext.isEmpty()) {
                "$base ($suffix)"
            } else {
                "$base ($suffix).$ext"
            }
            target = java.io.File(dir, name)
            suffix++
        }
        if (target.exists()) return@withContext MoveOutcome.FAILED

        val temp = try {
            java.io.File.createTempFile(".autosort-", ".tmp", dir)
        } catch (_: Exception) {
            return@withContext MoveOutcome.FAILED
        }
        val copied = runCatching {
            file.inputStream().use { input ->
                temp.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            temp.length() == file.length()
        }.getOrDefault(false)
        if (!copied || !temp.renameTo(target)) {
            temp.delete()
            return@withContext MoveOutcome.FAILED
        }
        try {
            repository.setCategoryAndPath(
                song.id,
                category.name,
                target.absolutePath,
            )
        } catch (_: Exception) {
            // Row still points at the original: put the file back.
            if (!file.exists()) target.renameTo(file)
            return@withContext MoveOutcome.FAILED
        }
        // Row now points at the moved copy; removing the original
        // is best-effort (a leftover duplicate loses nothing).
        file.delete()
        MoveOutcome.MOVED
    }

    /**
     * Remove only dead references whose files are gone (confirmed
     * UI). Row-only: this never deletes an audio file, even if one
     * reappeared after the missing-check.
     */
    fun cleanupBrokenEntries() {
        viewModelScope.launch {
            val all = repository.getAllSongsOnce()
            val missing = repository.findMissingFileSongIds(all)
            all.filter { it.id in missing }
                .forEach { repository.deleteMissingEntry(it) }
        }
    }

    fun deleteSong(song: Song) {
        viewModelScope.launch { repository.deleteSong(song) }
    }

    /** Re-run the missing-file check now (Library Health refresh). */
    fun refreshMissingFiles() {
        viewModelScope.launch {
            _missingFileSongIds.value = repository
                .findMissingFileSongIds(repository.getAllSongsOnce())
        }
    }

    /**
     * Delete duplicate extra copies (row + audio file), one at a
     * time. Call ONLY after the user's explicit confirmation in
     * Library Health, which keeps one copy of every title; this
     * is the one health action that deletes audio.
     */
    fun removeDuplicateExtras(extras: List<Song>) {
        viewModelScope.launch {
            extras.forEach { repository.deleteSong(it) }
        }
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

    /**
     * Apply a picked custom cover to a song, or remove it when
     * [uri] is null. The new managed copy lands first, the DB
     * pointer moves second, and only then is the old managed
     * copy deleted — a failure anywhere leaves the previous
     * cover (or original thumbnail) showing. Audio and the
     * original thumbnail are never touched.
     */
    suspend fun applySongArtwork(song: Song, uri: android.net.Uri?): Boolean {
        val oldPath = repository.getSongById(song.id)?.customArtworkPath
            ?: song.customArtworkPath
        if (uri == null) {
            repository.setCustomArtworkPath(song.id, null)
            withContext(Dispatchers.IO) { CustomArtwork.deleteManaged(oldPath) }
            return true
        }
        val newPath = CustomArtworkStore.importImage(
            context, uri, CustomArtwork.Owner.SONG, song.id,
        ) ?: return false
        return try {
            repository.setCustomArtworkPath(song.id, newPath)
            if (oldPath != newPath) {
                withContext(Dispatchers.IO) {
                    CustomArtwork.deleteManaged(oldPath)
                }
            }
            true
        } catch (_: Exception) {
            withContext(Dispatchers.IO) { CustomArtwork.deleteManaged(newPath) }
            false
        }
    }

    /** Playlist twin of [applySongArtwork]. */
    suspend fun applyLibraryArtwork(
        library: Library,
        uri: android.net.Uri?,
    ): Boolean {
        val oldPath = libraryRepository.getLibraryById(library.id)
            ?.customArtworkPath ?: library.customArtworkPath
        if (uri == null) {
            libraryRepository.setCustomArtworkPath(library.id, null)
            withContext(Dispatchers.IO) { CustomArtwork.deleteManaged(oldPath) }
            return true
        }
        val newPath = CustomArtworkStore.importImage(
            context, uri, CustomArtwork.Owner.PLAYLIST, library.id,
        ) ?: return false
        return try {
            libraryRepository.setCustomArtworkPath(library.id, newPath)
            if (oldPath != newPath) {
                withContext(Dispatchers.IO) {
                    CustomArtwork.deleteManaged(oldPath)
                }
            }
            true
        } catch (_: Exception) {
            withContext(Dispatchers.IO) { CustomArtwork.deleteManaged(newPath) }
            false
        }
    }

    /** Last playlist add outcome (added / already there), for the UI. */
    private val _playlistMessage = MutableStateFlow<String?>(null)
    val playlistMessage: StateFlow<String?> = _playlistMessage.asStateFlow()

    fun addSongToLibrary(libraryId: Long, song: Song) {
        viewModelScope.launch {
            val added = libraryRepository.addSongToLibrary(libraryId, song.id)
            _playlistMessage.value = context.getString(
                if (added) {
                    R.string.playlist_added_to
                } else {
                    R.string.playlist_already_in
                },
                song.title,
            )
        }
    }

    fun addSongsToLibrary(libraryId: Long, songs: List<Song>) {
        viewModelScope.launch {
            val (added, skipped) = libraryRepository.addSongsToLibrary(
                libraryId,
                songs.map { it.id },
            )
            _playlistMessage.value = context.getString(
                R.string.playlist_added_count,
                added,
                skipped,
            )
        }
    }

    /**
     * Imports .m3u [text] into one playlist. Entries only link to
     * tracks already in the library (matched by path, file name,
     * then title/artist); duplicates are skipped, unmatched entries
     * are counted in the report, and no audio file or category is
     * ever touched, so Songs / Naat / Qawwali isolation is kept.
     * New tracks append after the current last position, in M3U
     * order.
     */
    fun importM3uIntoLibrary(libraryId: Long, text: String) {
        viewModelScope.launch {
            val parsed = PlaylistM3u.parse(text)
            if (parsed.entries.isEmpty() && parsed.overflowCount == 0) {
                _playlistMessage.value =
                    context.getString(R.string.playlist_m3u_import_empty)
                return@launch
            }
            val existingIds = libraryRepository
                .getLibrarySongsOnce(libraryId)
                .map { it.id }
                .toSet()
            val result = PlaylistM3u.match(
                parsed.entries,
                repository.getAllSongsOnce(),
                existingIds,
            )
            var nextOrder =
                (libraryRepository.maxSortOrder(libraryId) ?: 0L) + 1L
            result.matched.forEach { song ->
                libraryRepository.addSongToLibrary(
                    libraryId,
                    song.id,
                    nextOrder++,
                )
            }
            val summary = context.getString(
                R.string.playlist_m3u_import_result,
                result.matched.size,
                result.duplicateCount,
                result.unmatchedCount + parsed.overflowCount,
            )
            _playlistMessage.value =
                if (result.unmatchedTitles.isEmpty()) {
                    summary
                } else {
                    summary + "\n" + context.getString(
                        R.string.playlist_m3u_import_unmatched,
                        result.unmatchedTitles.joinToString(", "),
                    )
                }
        }
    }

    // ---- Multi-select bulk actions (v2.53) --------------------
    // Safe set only: favourite / unfavourite, add to playlist,
    // move section. There is deliberately no bulk delete.

    /** Outcome of the last bulk action, for the Library UI. */
    private val _bulkMessage = MutableStateFlow<String?>(null)
    val bulkMessage: StateFlow<String?> = _bulkMessage.asStateFlow()

    /** True while a confirmed bulk section move is applying. */
    private val _bulkRunning = MutableStateFlow(false)
    val bulkRunning: StateFlow<Boolean> = _bulkRunning.asStateFlow()

    /**
     * Bulk favourite / unfavourite. Only tracks whose flag
     * actually changes are written, so an existing favourite
     * keeps its original favouritedAt time.
     */
    fun bulkSetFavourite(selected: List<Song>, favourite: Boolean) {
        if (selected.isEmpty()) return
        viewModelScope.launch {
            val plan = LibraryBulkPlanner.planFavourite(selected, favourite)
            plan.toChange.forEach { song ->
                repository.setFavourite(song.id, favourite)
            }
            _bulkMessage.value = context.getString(
                if (favourite) {
                    R.string.bulk_favourited_result
                } else {
                    R.string.bulk_unfavourited_result
                },
                plan.toChange.size,
                plan.alreadyInState,
            )
        }
    }

    /** Creates a library and adds the whole selection to it. */
    fun createLibraryWithSongs(name: String, selected: List<Song>) {
        if (name.isBlank() || selected.isEmpty()) return
        viewModelScope.launch {
            val id = libraryRepository.createLibrary(name)
            val (added, skipped) = libraryRepository.addSongsToLibrary(
                id,
                LibraryBulkPlanner.planPlaylistSongIds(selected),
            )
            _playlistMessage.value = context.getString(
                R.string.playlist_added_count,
                added,
                skipped,
            )
        }
    }

    /**
     * Bulk section move, one track at a time through the same
     * safe mover as auto-sort (never overwrites, never deletes
     * audio; a failed copy leaves the original in place). Call
     * only after the confirmation dialog, which warns when the
     * selection mixes sections. The playback queue is not
     * touched: the playing queue stays as built, and the next
     * rebuilt queue follows the new sections (QueueHelper).
     */
    fun bulkMoveCategory(selected: List<Song>, target: ContentCategory) {
        if (selected.isEmpty() || _bulkRunning.value) return
        viewModelScope.launch {
            _bulkRunning.value = true
            try {
                val plan = LibraryBulkPlanner.planCategoryChange(
                    selected,
                    target,
                )
                var moved = 0
                var categoryOnly = 0
                var failed = 0
                for (song in plan.toMove) {
                    when (moveCategorySafely(song, target)) {
                        MoveOutcome.MOVED -> moved++
                        MoveOutcome.CATEGORY_ONLY -> categoryOnly++
                        MoveOutcome.FAILED -> failed++
                    }
                }
                _bulkMessage.value = buildString {
                    append(
                        context.getString(
                            R.string.bulk_moved_result,
                            moved + categoryOnly,
                            target.label,
                        ),
                    )
                    if (plan.alreadyThere > 0) {
                        append(
                            context.getString(
                                R.string.bulk_already_there_part,
                                plan.alreadyThere,
                            ),
                        )
                    }
                    if (failed > 0) {
                        append(
                            context.getString(
                                R.string.bulk_move_failed_part,
                                failed,
                            ),
                        )
                    }
                }
            } catch (_: Exception) {
                _bulkMessage.value =
                    context.getString(R.string.bulk_move_stopped)
            } finally {
                _bulkRunning.value = false
            }
        }
    }

    fun removeSongFromLibrary(libraryId: Long, song: Song) {
        viewModelScope.launch {
            libraryRepository.removeSongFromLibrary(libraryId, song.id)
        }
    }
}
