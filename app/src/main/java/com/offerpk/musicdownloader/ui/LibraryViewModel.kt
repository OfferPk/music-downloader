package com.offerpk.musicdownloader.ui

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.CategoryMoveGate
import com.offerpk.musicdownloader.download.BulkMoveSpacePolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.FreshMoveDecision
import com.offerpk.musicdownloader.data.FreshMovePolicy
import com.offerpk.musicdownloader.data.JournalSnapshot
import com.offerpk.musicdownloader.data.JournalSnapshotEntry
import com.offerpk.musicdownloader.data.JournalSnapshotKind
import com.offerpk.musicdownloader.data.JournalSnapshotPolicy
import com.offerpk.musicdownloader.data.JournalSnapshotState
import com.offerpk.musicdownloader.data.JournalSnapshotStore
import com.offerpk.musicdownloader.data.SharedFileGuard
import com.offerpk.musicdownloader.data.CustomArtwork
import com.offerpk.musicdownloader.data.CustomArtworkStore
import com.offerpk.musicdownloader.data.Library
import com.offerpk.musicdownloader.data.LibraryAutoSortPlanner
import com.offerpk.musicdownloader.data.MoveJournalEntry
import com.offerpk.musicdownloader.data.MoveJournalPolicy
import com.offerpk.musicdownloader.data.MoveJournalStore
import com.offerpk.musicdownloader.data.LibraryRepository
import com.offerpk.musicdownloader.data.BulkMetadataPlanner
import com.offerpk.musicdownloader.data.LibraryWithCount
import com.offerpk.musicdownloader.data.LibraryImportPlanner
import com.offerpk.musicdownloader.data.OrphanFile
import com.offerpk.musicdownloader.data.RelinkPlan
import com.offerpk.musicdownloader.data.RelinkPlanner
import com.offerpk.musicdownloader.data.MetadataCommitDecision
import com.offerpk.musicdownloader.data.MetadataConsistency
import com.offerpk.musicdownloader.data.MetadataTagWriter
import com.offerpk.musicdownloader.data.MetadataUndo
import com.offerpk.musicdownloader.data.MetadataUndoPlanner
import com.offerpk.musicdownloader.data.TagWriteOutcome
import com.offerpk.musicdownloader.data.TrackMetadata
import com.offerpk.musicdownloader.data.UndoPlan
import com.offerpk.musicdownloader.data.PlaylistM3u
import com.offerpk.musicdownloader.data.DuplicateCandidate
import com.offerpk.musicdownloader.data.DuplicateGroup
import com.offerpk.musicdownloader.data.DuplicateMergeOptions
import com.offerpk.musicdownloader.data.DuplicateMergePlanner
import com.offerpk.musicdownloader.data.DuplicateReview
import com.offerpk.musicdownloader.download.CategoryCopyGuard
import com.offerpk.musicdownloader.download.DuplicateSafety
import com.offerpk.musicdownloader.download.MediaStorePublisher
import com.offerpk.musicdownloader.download.MovedCopy
import com.offerpk.musicdownloader.download.MovedCopyLocation
import com.offerpk.musicdownloader.download.MovedDuplicates
import com.offerpk.musicdownloader.download.PublicRename
import com.offerpk.musicdownloader.download.PublicRenamePlanner
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.map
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

    /** 30-day trash (v3.09), newest deletion first. */
    val trashedSongs: StateFlow<List<Song>> =
        repository.getTrashedSongs()
            .stateIn(
                viewModelScope, SharingStarted.WhileSubscribed(5_000),
                emptyList(),
            )

    private fun trashDir(): File = File(context.filesDir, "trash")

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

    /** Localized section name for announcements (v3.86). */
    private fun sectionName(category: ContentCategory): String =
        context.getString(
            when (category) {
                ContentCategory.SONGS ->
                    R.string.auto_section_songs
                ContentCategory.NAAT -> R.string.auto_section_naat
                ContentCategory.QAWWALI ->
                    R.string.auto_section_qawwali
            },
        )

    private fun snapshotStore(): JournalSnapshotStore =
        JournalSnapshotStore(
            java.io.File(
                context.noBackupFilesDir, "backup",
            ),
        )

    /**
     * Write-ahead category-move snapshot (v3.86), written
     * inside the move lock before the first mutation.
     * False = do not start moving.
     */
    /**
     * Interrupted category-move banner (v3.87): counts
     * text while an unacknowledged IN_PROGRESS move
     * snapshot exists; null when none. Acknowledge is
     * the only way past it — a new move never silently
     * overwrites the evidence.
     */
    private val _moveSnapshotBanner =
        MutableStateFlow<String?>(null)
    val moveSnapshotBanner: StateFlow<String?> =
        _moveSnapshotBanner.asStateFlow()

    fun refreshMoveSnapshotBanner() {
        viewModelScope.launch {
            _moveSnapshotBanner.value =
                withContext(Dispatchers.IO) {
                    val snapshot = snapshotStore().read(
                        JournalSnapshotKind.CATEGORY_MOVE,
                    )
                    if (snapshot == null ||
                        snapshot.state !=
                        JournalSnapshotState.IN_PROGRESS
                    ) {
                        null
                    } else {
                        val songs = repository.getAllSongsOnce()
                        val recovery =
                            JournalSnapshotPolicy.classify(
                                snapshot,
                                songs,
                                // Current row path (v3.89):
                                // probing fromPath reported
                                // every landed move changed.
                                JournalSnapshotPolicy
                                    .probesFor(snapshot, songs),
                            )
                        context.getString(
                            R.string.move_snapshot_interrupted,
                            recovery.total,
                            recovery.alreadyTarget,
                            recovery.stillSource,
                            recovery.changed,
                            recovery.missing,
                        )
                    }
                }
        }
    }

    /** Acknowledge only hides after the write lands. */
    fun acknowledgeMoveSnapshot() {
        viewModelScope.launch {
            val ok = withContext(Dispatchers.IO) {
                snapshotStore().acknowledge(
                    JournalSnapshotKind.CATEGORY_MOVE,
                )
            }
            if (ok) _moveSnapshotBanner.value = null
            refreshMoveSnapshotBanner()
        }
    }

    private suspend fun writeMoveSnapshot(
        entries: List<JournalSnapshotEntry>,
    ): Boolean = withContext(Dispatchers.IO) {
        // Overwrite guard (v3.87): an unacknowledged
        // interrupted move snapshot is evidence; a new
        // move refuses until the user acknowledges it in
        // the Library banner. Completed/acknowledged
        // snapshots may be replaced as before.
        val existing = snapshotStore().read(
            JournalSnapshotKind.CATEGORY_MOVE,
        )
        if (existing != null &&
            existing.state ==
            JournalSnapshotState.IN_PROGRESS
        ) {
            refreshMoveSnapshotBanner()
            return@withContext false
        }
        lastPublicSyncFailed = false
        val now = System.currentTimeMillis()
        snapshotStore().write(
            JournalSnapshot(
                operationId = now,
                kind = JournalSnapshotKind.CATEGORY_MOVE,
                state = JournalSnapshotState.IN_PROGRESS,
                startedAtMs = now,
                completedAtMs = 0L,
                entries = entries.distinctBy { it.songId },
            ),
        )
    }

    private suspend fun completeMoveSnapshot() {
        withContext(Dispatchers.IO) {
            runCatching {
                snapshotStore().complete(
                    JournalSnapshotKind.CATEGORY_MOVE,
                )
            }
        }
        refreshMoveSnapshotBanner()
    }

    /** Move a track to another section + its folder, safely. */
    fun moveCategory(song: Song, category: ContentCategory) {
        lastPublicSyncFailed = false
        viewModelScope.launch {
            val from = ContentCategory.parseStrict(song.category)
            val outcome = CategoryMoveGate.withMoveLock {
                val fresh = repository.getSongById(song.id)
                val freshFrom = fresh?.let {
                    ContentCategory.parseStrict(it.category)
                }
                val planned = if (fresh != null &&
                    freshFrom != null && freshFrom != category
                ) {
                    listOf(
                        JournalSnapshotPolicy.entryFor(
                            fresh, freshFrom, category,
                        ),
                    )
                } else {
                    emptyList()
                }
                if (planned.isNotEmpty() &&
                    !writeMoveSnapshot(planned)
                ) {
                    MoveOutcome.FAILED
                } else {
                    val result = moveCategorySafely(
                        song, category,
                    )
                    if (result != MoveOutcome.FAILED &&
                        !lastMoveJournalFailed &&
                        !lastPublicSyncFailed
                    ) {
                        completeMoveSnapshot()
                    } else if (lastPublicSyncFailed) {
                        refreshMoveSnapshotBanner()
                    }
                    result
                }
            }
            _moveUndoMessage.value = context.getString(
                when (outcome) {
                    MoveOutcome.MOVED ->
                        R.string.move_done_undo_available
                    MoveOutcome.CATEGORY_ONLY ->
                        R.string.move_done_category_only
                    MoveOutcome.FAILED ->
                        R.string.move_failed_stayed
                },
                from?.let { sectionName(it) } ?: song.category,
                sectionName(category),
            )
            _moveAnnouncementNonce.value += 1
            if (outcome != MoveOutcome.FAILED) {
                _moveUndoFocusNonce.value += 1
            }
            refreshMoveUndo()
        }
    }

    /**
     * Restore hook (v3.85): backup restore/undo moves go
     * through the same safe mover (file folder + AI sync),
     * never a bare label change. True only when the row
     * really sits in [toCategory] afterwards.
     */
    suspend fun moveCategoryForRestore(
        songId: Long,
        fromCategory: String,
        toCategory: String,
    ): Boolean {
        val to = ContentCategory.parseStrict(toCategory)
            ?: return false
        val from = ContentCategory.parseStrict(fromCategory)
        return CategoryMoveGate.withMoveLock {
            val song = repository.getSongById(songId)
                ?: return@withMoveLock false
            if (song.category == toCategory) {
                return@withMoveLock true
            }
            // Restore snapshot already covers the batch; a
            // lone hook call still gets its own write-ahead
            // entry so a crash here is accounted for.
            val freshFrom = ContentCategory.parseStrict(
                song.category,
            )
            val restoreCovered = withContext(Dispatchers.IO) {
                snapshotStore().read(
                    JournalSnapshotKind.RESTORE,
                )?.state == JournalSnapshotState.IN_PROGRESS
            }
            if (!restoreCovered && freshFrom != null &&
                freshFrom != to && !writeMoveSnapshot(
                    listOf(
                        JournalSnapshotPolicy.entryFor(
                            song, freshFrom, to,
                        ),
                    ),
                )
            ) {
                return@withMoveLock false
            }
            val discard = mutableListOf<MoveJournalEntry>()
            val outcome = moveCategorySafely(
                song, to, discard, expectedFrom = from,
            )
            if (outcome == MoveOutcome.FAILED) {
                return@withMoveLock false
            }
            if (!restoreCovered) completeMoveSnapshot()
            repository.getSongById(songId)?.category ==
                toCategory
        }
    }

    // ---- Move journal / Undo last move (v3.84) ----
    private val _canUndoMove = MutableStateFlow(false)
    val canUndoMove: StateFlow<Boolean> = _canUndoMove.asStateFlow()
    private val _moveUndoMessage = MutableStateFlow<String?>(null)
    val moveUndoMessage: StateFlow<String?> =
        _moveUndoMessage.asStateFlow()
    private val _moveUndoFocusNonce = MutableStateFlow(0)
    val moveUndoFocusNonce: StateFlow<Int> =
        _moveUndoFocusNonce.asStateFlow()

    /**
     * Announcement nonces (v3.86): every completion bumps
     * its nonce so an identical repeated message is spoken
     * again and the live-region node is recreated.
     */
    private val _moveAnnouncementNonce = MutableStateFlow(0)
    val moveAnnouncementNonce: StateFlow<Int> =
        _moveAnnouncementNonce.asStateFlow()
    private val _bulkAnnouncementNonce = MutableStateFlow(0)
    val bulkAnnouncementNonce: StateFlow<Int> =
        _bulkAnnouncementNonce.asStateFlow()
    private val _autoSortAnnouncementNonce =
        MutableStateFlow(0)
    val autoSortAnnouncementNonce: StateFlow<Int> =
        _autoSortAnnouncementNonce.asStateFlow()
    private val _moveUndoRunning = MutableStateFlow(false)
    val moveUndoRunning: StateFlow<Boolean> =
        _moveUndoRunning.asStateFlow()

    /**
     * Copy one song to the public category folder (v3.84).
     * Copy only: the library row and file stay exactly as
     * they are; the toast states the real outcome.
     */
    /**
     * Per-song public-copy in-flight state (v3.87):
     * exposed so the menu item disables itself with a
     * "Copying…" label instead of silently ignoring the
     * second tap.
     */
    private val _publicCopyRunning =
        MutableStateFlow<Set<Long>>(emptySet())
    val publicCopyRunning: StateFlow<Set<Long>> =
        _publicCopyRunning.asStateFlow()

    fun copyToPublic(song: Song) {
        // Double-tap guard: a second tap while this song's
        // copy runs must not start a duplicate export.
        if (song.id in _publicCopyRunning.value) return
        _publicCopyRunning.value =
            _publicCopyRunning.value + song.id
        viewModelScope.launch {
          try {
            val category = ContentCategory.parseStrict(
                song.category,
            )
            val outcome = if (category == null) {
                MediaStorePublisher.PublicCopyOutcome.FAILED
            } else {
                withContext(Dispatchers.IO) {
                    MediaStorePublisher.copyToPublic(
                        context,
                        java.io.File(song.filePath),
                        category,
                        title = song.title,
                        artist = song.uploader,
                    )
                }
            }
            val message = when (outcome) {
                MediaStorePublisher.PublicCopyOutcome.COPIED ->
                    context.getString(
                        R.string.copy_public_done,
                        category?.let { sectionName(it) } ?: "",
                    )
                MediaStorePublisher.PublicCopyOutcome
                    .ALREADY_THERE -> context.getString(
                    R.string.copy_public_already,
                    category?.let { sectionName(it) } ?: "",
                )
                MediaStorePublisher.PublicCopyOutcome.FAILED ->
                    context.getString(
                        R.string.copy_public_failed,
                    )
            }
            android.widget.Toast.makeText(
                context, message,
                android.widget.Toast.LENGTH_LONG,
            ).show()
          } finally {
            _publicCopyRunning.value =
                _publicCopyRunning.value - song.id
          }
        }
    }

    fun refreshMoveUndo() {
        viewModelScope.launch {
            _canUndoMove.value = withContext(Dispatchers.IO) {
                MoveJournalStore(context).lastBatch() != null
            }
        }
    }

    /**
     * Undo the last recorded move batch (v3.84), guarded:
     * only rows still in the journal's after-state move
     * back, through the same safe mover (AI entry follows,
     * audio never deleted). The batch leaves the journal
     * only when every undoable entry went back; a partial
     * undo keeps it so a retry only touches what remains.
     */
    fun undoLastMove() {
        if (_moveUndoRunning.value) return
        viewModelScope.launch {
            _moveUndoRunning.value = true
            try {
                val store = MoveJournalStore(context)
                val batch = withContext(Dispatchers.IO) {
                    store.lastBatch()
                }
                if (batch == null) {
                    _canUndoMove.value = false
                    _moveUndoMessage.value = context.getString(
                        R.string.move_undo_none,
                    )
                    _moveAnnouncementNonce.value += 1
                    return@launch
                }
                lateinit var current: List<Song>
                val outcomes = mutableMapOf<
                    Long,
                    com.offerpk.musicdownloader.data
                        .MoveUndoEntryOutcome,
                    >()
                CategoryMoveGate.withMoveLock {
                current = repository.getAllSongsOnce()
                val undoable = MoveJournalPolicy.undoable(
                    batch, current,
                )
                val byId = current.associateBy { it.id }
                var failed = 0
                val discard = mutableListOf<MoveJournalEntry>()
                val planned = undoable.mapNotNull { entry ->
                    byId[entry.songId]?.let { song ->
                        JournalSnapshotPolicy.entryFor(
                            song, entry.toCategory,
                            entry.fromCategory,
                        )
                    }
                }
                val snapshotOk = planned.isEmpty() ||
                    writeMoveSnapshot(planned)
                for (entry in undoable) {
                    val song = byId[entry.songId] ?: continue
                    when (
                        if (!snapshotOk) {
                            MoveOutcome.FAILED
                        } else {
                            moveCategorySafely(
                                song, entry.fromCategory,
                                discard,
                                expectedFrom = entry.toCategory,
                            )
                        }
                    ) {
                        MoveOutcome.MOVED -> outcomes[entry.songId] =
                            com.offerpk.musicdownloader.data
                                .MoveUndoEntryOutcome.RESTORED_FILE
                        MoveOutcome.CATEGORY_ONLY ->
                            outcomes[entry.songId] =
                                com.offerpk.musicdownloader.data
                                    .MoveUndoEntryOutcome
                                    .CATEGORY_ONLY
                        MoveOutcome.FAILED -> {
                            failed++
                            outcomes[entry.songId] =
                                com.offerpk.musicdownloader.data
                                    .MoveUndoEntryOutcome.FAILED
                        }
                    }
                }
                // Undo verification (v3.87): batch leaves
                // the journal only when every restored
                // entry is proven back (row category +
                // file size/header hash) and every
                // recorded quarantined copy is restored
                // or proven identical at its origin.
                if (failed == 0 && snapshotOk) {
                    for (entry in undoable) {
                        val now = repository
                            .getSongById(entry.songId)
                        val probe = withContext(
                            Dispatchers.IO,
                        ) {
                            now?.let {
                                JournalSnapshotPolicy
                                    .probe(it.filePath)
                            }
                        }
                        val verified =
                            com.offerpk.musicdownloader.data
                                .MoveJournalPolicy
                                .verifyRestored(
                                    entry, now, probe,
                                )
                        val copiesOk = withContext(
                            Dispatchers.IO,
                        ) {
                            entry.quarantined.all { record ->
                                MediaStorePublisher
                                    .restoreQuarantinedCopy(
                                        context, record,
                                    )
                            }
                        }
                        if (!verified || !copiesOk) {
                            failed++
                            outcomes[entry.songId] =
                                com.offerpk.musicdownloader.data
                                    .MoveUndoEntryOutcome
                                    .FAILED
                        }
                    }
                }
                if (failed == 0) {
                    val removed = withContext(Dispatchers.IO) {
                        store.removeBatch(batch.batchId)
                    }
                    if (removed && !lastPublicSyncFailed) {
                        completeMoveSnapshot()
                    }
                } else {
                    refreshMoveSnapshotBanner()
                }
                }
                val breakdown = MoveJournalPolicy.breakdown(
                    batch, current, outcomes,
                )
                _moveUndoMessage.value = context.getString(
                    R.string.move_undo_breakdown,
                    breakdown.restoredFile,
                    breakdown.categoryOnly,
                    breakdown.skippedMissing,
                    breakdown.skippedChanged,
                    breakdown.failed,
                )
                _moveAnnouncementNonce.value += 1
                refreshMoveUndo()
            } catch (_: Exception) {
                _moveUndoMessage.value = context.getString(
                    R.string.move_undo_stopped,
                )
                _moveAnnouncementNonce.value += 1
            } finally {
                _moveUndoRunning.value = false
            }
        }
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
                lateinit var preview:
                    com.offerpk.musicdownloader.data.AutoSortPreview
                var moved = 0
                var categoryOnly = 0
                var failed = 0
                CategoryMoveGate.withMoveLock {
                preview = LibraryAutoSortPlanner.preview(
                    repository.getAllSongsOnce(),
                )
                val journal = mutableListOf<MoveJournalEntry>()
                val planned = preview.moves.mapNotNull { move ->
                    ContentCategory.parseStrict(
                        move.song.category,
                    )?.takeIf { it != move.to }?.let { from ->
                        JournalSnapshotPolicy.entryFor(
                            move.song, from, move.to,
                        )
                    }
                }
                val snapshotOk = planned.isEmpty() ||
                    writeMoveSnapshot(planned)
                for (move in preview.moves) {
                    when (
                        if (!snapshotOk) {
                            MoveOutcome.FAILED
                        } else {
                            moveCategorySafely(
                                move.song, move.to, journal,
                            )
                        }
                    ) {
                        MoveOutcome.MOVED -> moved++
                        MoveOutcome.CATEGORY_ONLY -> categoryOnly++
                        MoveOutcome.FAILED -> failed++
                    }
                }
                val recorded = withContext(Dispatchers.IO) {
                    MoveJournalStore(context).record(journal)
                }
                if (recorded && snapshotOk &&
                    !lastPublicSyncFailed
                ) {
                    completeMoveSnapshot()
                } else if (lastPublicSyncFailed) {
                    refreshMoveSnapshotBanner()
                }
                }
                refreshMoveUndo()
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
                _autoSortAnnouncementNonce.value += 1
            } catch (_: Exception) {
                _autoSortResult.value =
                    context.getString(R.string.autosort_stopped)
                _autoSortAnnouncementNonce.value += 1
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
    /**
     * Category move + AI migration hook (v3.71): after a
     * successful move, the song's AI entry/record/tag/
     * hisaab follow it to the new section, so the old
     * section never reads it as deleted. The file move
     * itself is unchanged; an AI-store failure never
     * undoes or blocks the user's move.
     */
    /** Set under the move lock when a lone journal write fails. */
    private var lastMoveJournalFailed = false

    /**
     * Set under the move lock when a public/private stale
     * copy could not be relocated (v3.87). The move still
     * counts, but the write-ahead snapshot stays
     * IN_PROGRESS and the banner tells the truth instead
     * of claiming a clean finish.
     */
    private var lastPublicSyncFailed = false

    private suspend fun moveCategorySafely(
        song: Song,
        category: ContentCategory,
        journal: MutableList<MoveJournalEntry>? = null,
        expectedFrom: ContentCategory? = null,
    ): MoveOutcome {
        lastMoveJournalFailed = false
        // Fresh-row validation inside the move lock (v3.86):
        // the planned Song object may be stale; the row on
        // the phone now decides identity, source and path.
        val freshBefore = repository.getSongById(song.id)
        when (
            FreshMovePolicy.decide(
                expectedVideoId = song.videoId,
                expectedFrom = expectedFrom,
                target = category,
                fresh = freshBefore,
            )
        ) {
            FreshMoveDecision.FAILED_MISSING,
            FreshMoveDecision.FAILED_IDENTITY,
            FreshMoveDecision.FAILED_CHANGED ->
                return MoveOutcome.FAILED
            FreshMoveDecision.ALREADY_TARGET -> {
                if (expectedFrom != null) {
                    return MoveOutcome.CATEGORY_ONLY
                }
            }
            FreshMoveDecision.PROCEED -> Unit
        }
        val current = freshBefore ?: return MoveOutcome.FAILED
        val outcome = moveCategoryFileSafely(current, category)
        if (outcome != MoveOutcome.FAILED) {
            val from = ContentCategory.parseStrict(
                current.category,
            )
            if (from != null && from != category) {
                runCatching {
                    com.offerpk.musicdownloader.ai.AiCategoryMove
                        .migrate(context, current, from, category)
                }
                val fresh = runCatching {
                    repository.getSongById(current.id)
                }.getOrNull()
                // Public/private stale copies (v3.86): a copy
                // published earlier into the old section
                // folder must not stay there mixing sections
                // for car USB / folder browsers. Existing
                // guard moves proven copies to
                // MovedDuplicates, never deletes, and never
                // touches the file the library points at.
                val quarantinedRecords =
                    mutableListOf<com.offerpk
                        .musicdownloader.data
                        .QuarantinedCopyRecord>()
                withContext(Dispatchers.IO) {
                    runCatching {
                        val keepPath = fresh?.filePath
                            ?: current.filePath
                        val ext = java.io.File(keepPath)
                            .extension.lowercase()
                        val privateRootsEarly = listOfNotNull(
                            context.filesDir.absolutePath,
                            context.getExternalFilesDir(null)
                                ?.absolutePath,
                        )
                        // Library file private: the first
                        // proven public stale copy follows
                        // the category (v3.87 target
                        // relocation); a private-only song
                        // is never newly published.
                        val promote = privateRootsEarly.any {
                            keepPath.startsWith(it)
                        }
                        val publicResult = MediaStorePublisher
                            .relocateStaleCategoryCopiesRecorded(
                                context = context,
                                isVideo = ext in setOf(
                                    "mp4", "mkv", "webm", "mov",
                                ),
                                idToken = current.videoId,
                                correctSubfolder =
                                    category.folder,
                                categoryFolders =
                                    ContentCategory.entries
                                        .map { it.folder },
                                keepPath = keepPath,
                                promoteFirstToCorrect = promote,
                            )
                        quarantinedRecords +=
                            publicResult.records
                        if (publicResult.failed) {
                            lastPublicSyncFailed = true
                        }
                        val parent = java.io.File(
                            current.filePath,
                        ).parentFile
                        val folders = ContentCategory.entries
                            .map { it.folder }
                        val root = if (
                            parent?.name in folders
                        ) {
                            parent?.parentFile
                        } else {
                            parent
                        }
                        val privateRoots = listOfNotNull(
                            context.filesDir.absolutePath,
                            context.getExternalFilesDir(null)
                                ?.absolutePath,
                        )
                        if (root != null && privateRoots.any {
                                root.absolutePath.startsWith(it)
                            }
                        ) {
                            val (privateRecords, privateFailed) =
                                CategoryCopyGuard
                                    .relocatePrivateCopiesRecorded(
                                    categoryDirs =
                                        ContentCategory.entries
                                            .map {
                                                java.io.File(
                                                    root, it.folder,
                                                )
                                            },
                                    correctDir = java.io.File(
                                        root, category.folder,
                                    ),
                                    quarantineDir =
                                        java.io.File(
                                            root,
                                            CategoryCopyGuard
                                                .QUARANTINE_FOLDER,
                                        ),
                                    idToken = current.videoId,
                                    keepPath = keepPath,
                                )
                            quarantinedRecords += privateRecords
                            if (privateFailed) {
                                lastPublicSyncFailed = true
                            }
                        }
                    }.onFailure {
                        lastPublicSyncFailed = true
                    }
                }
                // Journal (v3.84): batch collectors record
                // once at the end; a single move records its
                // own batch of one. A journal write failure
                // never undoes the user's move, but the
                // write-ahead snapshot then stays in progress
                // instead of claiming a clean finish.
                val movedFile = java.io.File(
                    fresh?.filePath ?: current.filePath,
                )
                val entry = MoveJournalEntry(
                    songId = current.id,
                    videoId = current.videoId,
                    fromCategory = from,
                    toCategory = category,
                    fromPath = current.filePath,
                    toPath = fresh?.filePath
                        ?: current.filePath,
                    quarantined = quarantinedRecords.toList(),
                    headerHash = withContext(Dispatchers.IO) {
                        JournalSnapshotPolicy
                            .headerHashOf(movedFile)
                    },
                    sizeBytes = if (movedFile.isFile) {
                        movedFile.length()
                    } else {
                        0L
                    },
                )
                if (journal != null) {
                    journal += entry
                } else {
                    val recorded = withContext(Dispatchers.IO) {
                        runCatching {
                            MoveJournalStore(context)
                                .record(listOf(entry))
                        }.getOrDefault(false)
                    }
                    lastMoveJournalFailed = !recorded
                }
            }
        }
        return outcome
    }

    private suspend fun moveCategoryFileSafely(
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
        // is best-effort (a leftover duplicate loses nothing) —
        // and only when no other row (live duplicate or trashed,
        // v3.28) still points at that original, or that row's
        // file would vanish under it.
        val mayDeleteOriginal = runCatching {
            SharedFileGuard.mayDeleteOriginalAfterCategoryMove(
                runCatching { file.canonicalPath }
                    .getOrDefault(file.absolutePath),
                song.id,
                repository.getAllSongsIncludingTrashedOnce()
                    .map { other ->
                        other.copy(
                            filePath = runCatching {
                                java.io.File(other.filePath)
                                    .canonicalPath
                            }.getOrDefault(other.filePath),
                        )
                    },
            )
        }.getOrDefault(false)
        if (mayDeleteOriginal) file.delete()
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

    /**
     * Inserts one track imported from an existing audio folder
     * (v2.76). The import engine already copied or referenced the
     * audio; this only adds the library row.
     */
    suspend fun addImportedSong(song: Song): Long =
        repository.addSong(song)

    /**
     * Delete = move to the 30-day trash (v3.09), never permanent
     * from here. Every caller (library, storage analyzer) has
     * already shown its confirmation; permanent deletion exists
     * only in trash, behind its own explicit confirmation.
     */
    fun deleteSong(song: Song) {
        viewModelScope.launch {
            // v4.27: tombstone first; on failure nothing
            // moves and the reason is said plainly.
            if (!aiTombstoneOnDelete(song)) {
                _bulkMessage.value = context.getString(
                    R.string.ai_remove_save_failed,
                )
                return@launch
            }
            repository.trashSong(song, trashDir())
        }
    }

    /**
     * AI tombstone on Library trash/delete (v3.69): deleting
     * an AI-downloaded song from the Library writes the
     * category-scoped hard tombstone, so it never auto-
     * returns (re-upload included). Non-AI songs are left
     * exactly as before — no new behaviour for them.
     */
    private fun aiTombstoneOnDelete(song: Song): Boolean {
        return runCatching {
            val entry = com.offerpk.musicdownloader.ai
                .AiSongsStore(context).load().entries
                .firstOrNull {
                    it.videoId == song.videoId &&
                        it.category.name == song.category &&
                        it.status != com.offerpk.musicdownloader.ai
                            .AiSongStatus.FAILED
                }
            // v4.32: entry evicted but the row itself
            // carries the durable AI tag — tombstone
            // from the song's own fields so it still
            // never auto-returns. Non-AI: untouched.
            if (entry == null && !song.isAiDownload) {
                return@runCatching true
            }
            val category = entry?.category
                ?: ContentCategory.entries.firstOrNull {
                    it.name == song.category
                } ?: return@runCatching true
            val written =
                com.offerpk.musicdownloader.ai
                    .AiGeminiIdeasStore(
                        context,
                    ).addTombstone(
                        com.offerpk.musicdownloader.ai
                            .AiGeminiIdeasPolicy.tombstoneFor(
                                entry?.title ?: song.title,
                                entry?.artist ?: song.uploader,
                                entry?.durationSec
                                    ?: song.durationSec,
                                category,
                            ),
                    ).ok
            if (written) {
                // v4.50 Core 4: every tombstone write
                // cancels the exact (videoId,
                // category) AI job — queued, held,
                // waiting or running — so the deleted
                // song cannot land again behind the
                // trash move. A manual copy (manual
                // ask) stays untouched.
                val origin = com.offerpk.musicdownloader
                    .download.AiJobOrigin.of(
                        song.videoId, category,
                    )
                if (origin != null) {
                    (context.applicationContext as?
                        com.offerpk.musicdownloader.MusicApp)
                        ?.downloadEngine
                        ?.cancelAiQueued(origin)
                }
            }
            written
        }.getOrDefault(false)
    }

    /** Restore one trashed song exactly (Library Health trash). */
    fun restoreTrashedSong(song: Song) {
        viewModelScope.launch {
            if (repository.restoreTrashedSong(song)) {
                // The user brought it back by hand: its AI
                // tombstone goes too (v3.69).
                runCatching {
                    com.offerpk.musicdownloader.ai
                        .AiGeminiIdeasStore(context)
                        .removeTombstoneFor(
                            song.title, song.uploader,
                            ContentCategory.entries.firstOrNull {
                                it.name == song.category
                            },
                            song.durationSec,
                        )
                }
            }
        }
    }

    /**
     * Permanently delete trashed songs. Only the trash
     * confirmation dialogs call this, with the exact list the
     * user saw (one song, the expired ones, or empty trash).
     */
    fun deleteTrashedPermanently(songs: List<Song>) {
        viewModelScope.launch {
            var blocked = 0
            songs.forEach { song ->
                // Permanent delete keeps the AI tombstone
                // (v3.69, gate v4.27): write it before the
                // row goes; failure keeps the row in trash.
                if (aiTombstoneOnDelete(song)) {
                    repository.deleteTrashedSongPermanently(song)
                } else {
                    blocked++
                }
            }
            if (blocked > 0) {
                _bulkMessage.value = context.getString(
                    R.string.ai_remove_save_failed,
                )
            }
        }
    }

    /** Re-run the missing-file check now (Library Health refresh). */
    fun refreshMissingFiles() {
        viewModelScope.launch {
            _missingFileSongIds.value = repository
                .findMissingFileSongIds(repository.getAllSongsOnce())
        }
    }

    /**
     * Duplicate review (v2.73): fingerprint scan state for
     * Library Health. Hashing the whole library is real work,
     * so it runs only when the user taps scan, reports progress,
     * can be cancelled, and keeps hashes in memory only — no
     * schema change and nothing is stored or deleted by a scan.
     */
    private val _duplicateReview =
        MutableStateFlow<DuplicateReviewState>(DuplicateReviewState.Idle)
    val duplicateReview: StateFlow<DuplicateReviewState> =
        _duplicateReview.asStateFlow()

    /** Outcome of the last confirmed duplicate-group cleanup. */
    private val _duplicateMessage = MutableStateFlow<String?>(null)
    val duplicateMessage: StateFlow<String?> =
        _duplicateMessage.asStateFlow()

    private var duplicateScanJob: Job? = null

    fun scanDuplicates() {
        if (duplicateScanJob?.isActive == true) return
        _duplicateMessage.value = null
        duplicateScanJob = viewModelScope.launch {
            val songs = repository.getAllSongsOnce()
            _duplicateReview.value =
                DuplicateReviewState.Scanning(0, songs.size)
            val candidates = withContext(Dispatchers.IO) {
                songs.mapIndexed { index, song ->
                    if (!isActive) return@withContext null
                    val candidate = fingerprint(song)
                    _duplicateReview.value =
                        DuplicateReviewState.Scanning(index + 1, songs.size)
                    candidate
                }
            }
            if (candidates == null) {
                _duplicateReview.value = DuplicateReviewState.Idle
                return@launch
            }
            val groups = DuplicateReview.group(candidates)
            val playlistIds = groups.flatMap { it.songs }
                .associate { song ->
                    song.id to libraryRepository.getLibraryIdsForSong(song.id)
                }
            _duplicateReview.value = DuplicateReviewState.Ready(
                groups = groups,
                playlistIdsBySong = playlistIds,
                scannedSongs = songs.size,
            )
        }
    }

    fun cancelDuplicateScan() {
        duplicateScanJob?.cancel()
        duplicateScanJob = null
        _duplicateReview.value = DuplicateReviewState.Idle
    }

    /** SHA-256 + size of one audio file; null hash when unreadable. */
    private fun fingerprint(song: Song): DuplicateCandidate {
        val file = File(song.filePath)
        if (!file.isFile || file.length() <= 0L) {
            return DuplicateCandidate(song, audioHash = null, fileSizeBytes = null)
        }
        val hash = runCatching {
            FileInputStream(file).use { DuplicateSafety.sha256Hex(it) }
        }.getOrNull()
        return DuplicateCandidate(
            song = song,
            audioHash = hash,
            fileSizeBytes = file.length(),
        )
    }

    /**
     * Apply ONE duplicate group cleanup. Call ONLY after the
     * user's explicit per-group confirmation in Library Health
     * (keep copy + merge options chosen there). The group is
     * re-validated against the database first — fresh rows,
     * fresh fingerprints, same member set must still group
     * together — so a stale scan can never delete a copy that
     * changed since. Merging (favourite / playlists / play
     * count) lands before any delete, and only this group's
     * extra copies are deleted; the kept copy is never touched
     * beyond the chosen merge.
     */
    fun applyDuplicateMerge(
        group: DuplicateGroup,
        keepId: Long,
        options: DuplicateMergeOptions,
    ) {
        viewModelScope.launch {
            try {
                val freshById = repository.getAllSongsOnce()
                    .associateBy { it.id }
                val freshSongs = group.songs.map { freshById[it.id] }
                if (freshSongs.any { it == null }) {
                    _duplicateMessage.value = context.getString(
                        R.string.health_dup_stale,
                    )
                    return@launch
                }
                val fresh = freshSongs.filterNotNull()
                val freshCandidates = withContext(Dispatchers.IO) {
                    fresh.map { fingerprint(it) }
                }
                val regrouped = DuplicateReview.group(freshCandidates)
                    .firstOrNull { candidate ->
                        candidate.songs.map { it.id }.toSet() ==
                            group.songs.map { it.id }.toSet()
                    }
                if (regrouped == null) {
                    _duplicateMessage.value = context.getString(
                        R.string.health_dup_stale,
                    )
                    return@launch
                }
                val playlistIds = fresh.associate { song ->
                    song.id to libraryRepository.getLibraryIdsForSong(song.id)
                }
                val plan = DuplicateMergePlanner.plan(
                    group = regrouped,
                    keepId = keepId,
                    options = options,
                    playlistIdsBySong = playlistIds,
                    confirmed = true,
                )
                if (plan == null) {
                    _duplicateMessage.value = context.getString(
                        R.string.health_dup_stale,
                    )
                    return@launch
                }
                val keep = fresh.first { it.id == plan.keepId }
                if (plan.favouriteAfter && !keep.isFavourite) {
                    repository.setFavourite(
                        plan.keepId,
                        favourite = true,
                        at = plan.favoritedAtAfter
                            ?: System.currentTimeMillis(),
                    )
                }
                if (options.mergePlayCount &&
                    (plan.playCountAfter != keep.playCount ||
                        plan.lastPlayedAtAfter != keep.lastPlayedAt)
                ) {
                    repository.setPlayStats(
                        plan.keepId,
                        plan.playCountAfter,
                        plan.lastPlayedAtAfter,
                    )
                }
                plan.playlistIdsToAdd.forEach { libraryId ->
                    libraryRepository.addSongToLibrary(libraryId, plan.keepId)
                }
                // Deletes last, one at a time, this group only.
                // Extra copies go to the 30-day trash (v3.09), not
                // permanent deletion: a regretted merge decision
                // can be restored from Library Health. Row-only
                // duplicates (same file as the kept copy) stay
                // row-only, so the kept file is never moved.
                fresh.filter { it.id in plan.deleteIds }
                    .forEach { extra ->
                        if (extra.id in plan.rowOnlyDeleteIds) {
                            repository.deleteRowOnly(extra)
                        } else {
                            repository.trashSong(extra, trashDir())
                        }
                    }
                val state = _duplicateReview.value
                if (state is DuplicateReviewState.Ready) {
                    _duplicateReview.value = state.copy(
                        groups = state.groups.filter { it.id != group.id },
                    )
                }
                _duplicateMessage.value = context.getString(
                    R.string.health_dup_done,
                    plan.deleteIds.size,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _duplicateMessage.value = context.getString(
                    R.string.health_dup_failed,
                )
            }
        }
    }


    /**
     * MovedDuplicates review (v3.04): copies v2.99 moved aside
     * instead of deleting, shown in Library Health so the user
     * can keep or delete them knowingly. Scanning changes
     * nothing; deleting needs the ticked selection plus the
     * explicit confirmation dialog, and every copy is
     * re-checked against a fresh scan and the library paths
     * before anything is removed.
     */
    private val _movedDuplicates =
        MutableStateFlow<MovedDuplicatesState>(
            MovedDuplicatesState.Idle,
        )
    val movedDuplicates: StateFlow<MovedDuplicatesState> =
        _movedDuplicates.asStateFlow()

    private val _movedMessage = MutableStateFlow<String?>(null)
    val movedMessage: StateFlow<String?> =
        _movedMessage.asStateFlow()

    private fun privateMovedDir(isVideo: Boolean): File = File(
        context.getExternalFilesDir(
            if (isVideo) {
                Environment.DIRECTORY_MOVIES
            } else {
                Environment.DIRECTORY_MUSIC
            },
        ),
        "MusicDownloader/${CategoryCopyGuard.QUARANTINE_FOLDER}",
    )

    private suspend fun scanMovedCopies(): List<MovedCopy> {
        val libraryPaths = repository.getAllSongsOnce()
            .map { it.filePath }.toSet()
        return withContext(Dispatchers.IO) {
            MovedDuplicates.merge(
                listOf(
                    MovedDuplicates.listPrivate(
                        privateMovedDir(isVideo = false),
                        MovedCopyLocation.PRIVATE_MUSIC,
                        libraryPaths,
                    ),
                    MovedDuplicates.listPrivate(
                        privateMovedDir(isVideo = true),
                        MovedCopyLocation.PRIVATE_VIDEO,
                        libraryPaths,
                    ),
                    MediaStorePublisher.listMovedDuplicates(
                        context, libraryPaths,
                    ),
                ),
            )
        }
    }

    fun scanMovedDuplicates() {
        if (_movedDuplicates.value is
            MovedDuplicatesState.Scanning
        ) {
            return
        }
        _movedMessage.value = null
        _movedDuplicates.value = MovedDuplicatesState.Scanning
        viewModelScope.launch {
            _movedDuplicates.value = MovedDuplicatesState.Ready(
                scanMovedCopies(),
            )
        }
    }

    /**
     * Delete the ticked moved copies. Call ONLY from the
     * confirmation dialog's confirm button. The selection is
     * matched against a fresh scan, so a copy that changed
     * since the review list was drawn is not deleted, and a
     * copy the library points at is never deleted.
     */
    fun deleteMovedDuplicates(selectedIds: Set<String>) {
        if (selectedIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val libraryPaths = repository.getAllSongsOnce()
                    .map { it.filePath }.toSet()
                val fresh = scanMovedCopies()
                val planned = MovedDuplicates.plan(
                    fresh, selectedIds, libraryPaths,
                    confirmed = true,
                )
                var deleted = 0
                withContext(Dispatchers.IO) {
                    for (copy in planned) {
                        val done = when (copy.location) {
                            MovedCopyLocation.PRIVATE_MUSIC ->
                                MovedDuplicates.deletePrivate(
                                    copy,
                                    privateMovedDir(isVideo = false),
                                    libraryPaths,
                                    confirmed = true,
                                )
                            MovedCopyLocation.PRIVATE_VIDEO ->
                                MovedDuplicates.deletePrivate(
                                    copy,
                                    privateMovedDir(isVideo = true),
                                    libraryPaths,
                                    confirmed = true,
                                )
                            MovedCopyLocation.PUBLIC_MUSIC,
                            MovedCopyLocation.PUBLIC_VIDEO ->
                                MediaStorePublisher
                                    .deleteMovedDuplicates(
                                        context,
                                        listOf(copy),
                                        libraryPaths,
                                        confirmed = true,
                                    ) > 0
                        }
                        if (done) deleted++
                    }
                }
                _movedMessage.value = if (deleted > 0) {
                    context.getString(
                        R.string.health_moved_done, deleted,
                    )
                } else {
                    context.getString(
                        R.string.health_moved_none_deleted,
                    )
                }
                _movedDuplicates.value =
                    MovedDuplicatesState.Ready(scanMovedCopies())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _movedMessage.value = context.getString(
                    R.string.health_moved_none_deleted,
                )
                _movedDuplicates.value =
                    MovedDuplicatesState.Ready(scanMovedCopies())
            }
        }
    }

    /**
     * Relink missing songs / orphan files (v3.10). Scanning
     * only reads: the app's own private and public folders are
     * listed, files no row points at are paired with missing
     * songs by [RelinkPlanner], and nothing changes until the
     * user confirms the exact pairs (or the exact orphan files
     * to import) in Library Health. Applying re-scans first,
     * so a stale list can never relink or import a file that
     * changed since the review was drawn. No file is ever
     * moved, renamed or deleted by relink or orphan import.
     */
    private val _relink =
        MutableStateFlow<RelinkState>(RelinkState.Idle)
    val relink: StateFlow<RelinkState> = _relink.asStateFlow()

    private val _relinkMessage = MutableStateFlow<String?>(null)
    val relinkMessage: StateFlow<String?> =
        _relinkMessage.asStateFlow()

    private fun privateMusicRoot(): File = File(
        context.getExternalFilesDir(Environment.DIRECTORY_MUSIC),
        "MusicDownloader",
    )

    private suspend fun buildRelinkPlan(): RelinkPlan {
        val songs = repository.getAllSongsOnce()
        val trashed = repository.getTrashedSongsOnce()
        val referenced = (songs + trashed)
            .flatMap { listOf(it.filePath, it.trashOriginalPath) }
            .filterNotNull()
            .toSet()
        val missingIds = repository.findMissingFileSongIds(songs)
        val missing = songs.filter { it.id in missingIds }
        val orphans = withContext(Dispatchers.IO) {
            val found = mutableListOf<OrphanFile>()
            fun scanPrivate(dir: File, folder: ContentCategory?) {
                dir.listFiles()?.forEach { file ->
                    if (file.isFile) {
                        found += OrphanFile(
                            path = file.absolutePath,
                            displayName = file.name,
                            sizeBytes = file.length(),
                            folderCategory = folder,
                        )
                    }
                }
            }
            // Root first (neutral), then each section folder.
            // MovedDuplicates and the trash folder are never
            // scanned: those files were set aside on purpose.
            scanPrivate(privateMusicRoot(), null)
            for (cat in ContentCategory.entries) {
                scanPrivate(
                    File(privateMusicRoot(), cat.folder), cat,
                )
            }
            // App-private fallback roots (v3.53 downloads +
            // legacy internal): rescue songs relink too,
            // sections from their own subfolders only.
            for (root in listOf(
                File(context.filesDir, "downloads"),
                File(context.filesDir, "MusicDownloader"),
            )) {
                scanPrivate(root, null)
                for (cat in ContentCategory.entries) {
                    scanPrivate(File(root, cat.folder), cat)
                }
            }
            found += MediaStorePublisher.listPublicOrphans(context)
            found.distinctBy { it.path }
        }
        return RelinkPlanner.plan(
            missingSongs = missing,
            orphans = orphans,
            referencedPaths = referenced,
            libraryVideoIds = (songs + trashed)
                .map { it.videoId }.toSet(),
        )
    }

    fun scanRelink() {
        if (_relink.value is RelinkState.Scanning) return
        _relinkMessage.value = null
        _relink.value = RelinkState.Scanning
        viewModelScope.launch {
            _relink.value = RelinkState.Ready(buildRelinkPlan())
        }
    }

    /**
     * Relink the ticked pairs. Call ONLY from the confirmation
     * dialog. The plan is rebuilt fresh and only pairs still
     * present are applied; each row is re-checked again in
     * the repository before its path changes.
     */
    fun applyRelink(selectedSongIds: Set<Long>) {
        if (selectedSongIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val fresh = buildRelinkPlan()
                var done = 0
                for (match in fresh.matches) {
                    if (match.song.id !in selectedSongIds) continue
                    if (repository.relinkSong(
                            match.song.id, match.orphan.path,
                        )
                    ) {
                        done++
                    }
                }
                refreshMissingFiles()
                _relinkMessage.value = if (done > 0) {
                    context.getString(
                        R.string.health_relink_done, done,
                    )
                } else {
                    context.getString(
                        R.string.health_relink_none_done,
                    )
                }
                _relink.value = RelinkState.Ready(buildRelinkPlan())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _relinkMessage.value = context.getString(
                    R.string.health_relink_none_done,
                )
                _relink.value = RelinkState.Ready(buildRelinkPlan())
            }
        }
    }

    /**
     * Import ticked orphan files as new library songs. Call
     * ONLY from the confirmation dialog. Only orphans in a
     * section folder are importable (their section is the
     * folder's, never guessed), a file whose id already has a
     * library row is skipped, and the file itself stays
     * exactly where it is — only a row is added.
     */
    fun importOrphans(selectedPaths: Set<String>) {
        if (selectedPaths.isEmpty()) return
        viewModelScope.launch {
            try {
                val fresh = buildRelinkPlan()
                var done = 0
                for (orphan in fresh.importableOrphans) {
                    if (orphan.path !in selectedPaths) continue
                    val category = orphan.folderCategory ?: continue
                    val file = File(orphan.path)
                    if (!file.isFile || file.length() <= 0L) continue
                    val fileId = orphan.fileVideoId
                    if (fileId != null &&
                        repository.getSongByVideoId(fileId) != null
                    ) {
                        continue
                    }
                    val meta = withContext(Dispatchers.IO) {
                        probeOrphanMetadata(orphan.path)
                    }
                    val hash = LibraryImportPlanner
                        .importSourceHash("orphan:" + orphan.path)
                    repository.addSong(
                        Song(
                            videoId = fileId
                                ?: ("import-" + hash.take(24)),
                            title = meta.title.ifBlank {
                                orphan.fileTitle.ifBlank {
                                    orphan.displayName
                                }
                            },
                            uploader = meta.artist.ifBlank {
                                context.getString(
                                    R.string.import_unknown_artist,
                                )
                            },
                            durationSec = meta.durationSec,
                            filePath = orphan.path,
                            thumbnailPath = null,
                            qualityLabel = LibraryImportPlanner
                                .qualityLabel(orphan.displayName),
                            sourceHash = hash,
                            category = category.name,
                        ),
                    )
                    done++
                }
                _relinkMessage.value = if (done > 0) {
                    context.getString(
                        R.string.health_relink_imported, done,
                    )
                } else {
                    context.getString(
                        R.string.health_relink_none_done,
                    )
                }
                _relink.value = RelinkState.Ready(buildRelinkPlan())
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _relinkMessage.value = context.getString(
                    R.string.health_relink_none_done,
                )
                _relink.value = RelinkState.Ready(buildRelinkPlan())
            }
        }
    }

    private data class OrphanMeta(
        val title: String,
        val artist: String,
        val durationSec: Long,
    )

    /** Tag title/artist/duration of an orphan file, best-effort. */
    private fun probeOrphanMetadata(path: String): OrphanMeta {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(path)
            OrphanMeta(
                title = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_TITLE,
                )?.trim().orEmpty(),
                artist = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ARTIST,
                )?.trim().orEmpty(),
                durationSec = retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_DURATION,
                )?.toLongOrNull()?.div(1000L) ?: 0L,
            )
        } catch (_: Exception) {
            OrphanMeta("", "", 0L)
        } finally {
            runCatching { retriever.release() }
        }
    }

    /**
     * Public title rename (v3.11): existing public files
     * still named "<videoId>.mp3" can be renamed to
     * "<Title> [<videoId>].mp3" in place. Scanning only
     * plans; applying needs the confirmation dialog, rebuilds
     * the plan fresh, renames one file at a time through
     * MediaStore (never overwriting), and updates the row
     * only after the renamed file is verified. Hand-renamed,
     * private and wrong-section files are never in the plan.
     */
    private val _publicRename =
        MutableStateFlow<PublicRenameState>(PublicRenameState.Idle)
    val publicRename: StateFlow<PublicRenameState> =
        _publicRename.asStateFlow()

    private val _publicRenameMessage =
        MutableStateFlow<String?>(null)
    val publicRenameMessage: StateFlow<String?> =
        _publicRenameMessage.asStateFlow()

    fun scanPublicRename() {
        if (_publicRename.value is PublicRenameState.Scanning) {
            return
        }
        _publicRenameMessage.value = null
        _publicRename.value = PublicRenameState.Scanning
        viewModelScope.launch {
            _publicRename.value = PublicRenameState.Ready(
                // v3.28: every row, trashed included, so a
                // path shared with a trashed/duplicate row is
                // never renamed under it.
                PublicRenamePlanner.plan(
                    repository.getAllSongsIncludingTrashedOnce(),
                ),
            )
        }
    }

    /** Call ONLY from the confirmation dialog. */
    fun applyPublicRename(selectedSongIds: Set<Long>) {
        if (selectedSongIds.isEmpty()) return
        viewModelScope.launch {
            try {
                val fresh = PublicRenamePlanner.plan(
                    repository.getAllSongsIncludingTrashedOnce(),
                )
                var done = 0
                for (rename in fresh) {
                    if (rename.song.id !in selectedSongIds) continue
                    val newPath = withContext(Dispatchers.IO) {
                        MediaStorePublisher.renamePublicFile(
                            context,
                            rename.song.filePath,
                            rename.desiredName,
                        )
                    } ?: continue
                    if (repository.updateFilePathAfterRename(
                            rename.song.id,
                            rename.song.filePath,
                            newPath,
                        )
                    ) {
                        done++
                    }
                }
                _publicRenameMessage.value = if (done > 0) {
                    context.getString(
                        R.string.health_rename_done, done,
                    )
                } else {
                    context.getString(
                        R.string.health_rename_none_done,
                    )
                }
                _publicRename.value = PublicRenameState.Ready(
                    PublicRenamePlanner.plan(
                        repository.getAllSongsIncludingTrashedOnce(),
                    ),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _publicRenameMessage.value = context.getString(
                    R.string.health_rename_none_done,
                )
                _publicRename.value = PublicRenameState.Ready(
                    PublicRenamePlanner.plan(
                        repository.getAllSongsIncludingTrashedOnce(),
                    ),
                )
            }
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
                lateinit var plan: BulkCategoryPlan
                var moved = 0
                var categoryOnly = 0
                var failed = 0
                var bulkLowStorage = false
                CategoryMoveGate.withMoveLock {
                // Fresh rows inside the lock (v3.86): the
                // selection may be stale by confirm time.
                val freshById = repository.getAllSongsOnce()
                    .associateBy { it.id }
                val freshSelected = selected.mapNotNull {
                    freshById[it.id]
                }.distinctBy { it.id }
                plan = LibraryBulkPlanner.planCategoryChange(
                    freshSelected,
                    target,
                )
                val journal = mutableListOf<MoveJournalEntry>()
                val planned = plan.toMove.mapNotNull { song ->
                    ContentCategory.parseStrict(song.category)
                        ?.takeIf { it != target }?.let { from ->
                            JournalSnapshotPolicy.entryFor(
                                song, from, target,
                            )
                        }
                }
                // v4.01 measured precheck: sequential temp
                // copy peak is the largest single file. Low
                // measured space stops the whole batch before
                // anything moves, with a clear reason, instead
                // of a partial move and generic failures.
                bulkLowStorage = !BulkMoveSpacePolicy.canBulkMove(
                    plan.toMove.map { song ->
                        java.io.File(song.filePath)
                            .takeIf { it.isFile }?.length() ?: 0L
                    },
                    runCatching {
                        context.filesDir.usableSpace
                    }.getOrDefault(-1L),
                )
                if (bulkLowStorage) {
                    failed = plan.toMove.size
                }
                val snapshotOk = !bulkLowStorage &&
                    (planned.isEmpty() ||
                        writeMoveSnapshot(planned))
                for (song in if (bulkLowStorage) {
                    emptyList()
                } else {
                    plan.toMove
                }) {
                    when (
                        if (!snapshotOk) {
                            MoveOutcome.FAILED
                        } else {
                            moveCategorySafely(
                                song, target, journal,
                            )
                        }
                    ) {
                        MoveOutcome.MOVED -> moved++
                        MoveOutcome.CATEGORY_ONLY -> categoryOnly++
                        MoveOutcome.FAILED -> failed++
                    }
                }
                val recorded = withContext(Dispatchers.IO) {
                    MoveJournalStore(context).record(journal)
                }
                if (recorded && snapshotOk &&
                    !lastPublicSyncFailed
                ) {
                    completeMoveSnapshot()
                } else if (lastPublicSyncFailed) {
                    refreshMoveSnapshotBanner()
                }
                }
                refreshMoveUndo()
                _bulkMessage.value = if (bulkLowStorage) {
                    context.getString(
                        R.string.bulk_move_low_storage,
                    )
                } else buildString {
                    append(
                        context.getString(
                            R.string.bulk_moved_result,
                            moved,
                            sectionName(target),
                        ),
                    )
                    if (categoryOnly > 0) {
                        append(
                            context.getString(
                                R.string.bulk_category_only_part,
                                categoryOnly,
                            ),
                        )
                    }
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
                _bulkAnnouncementNonce.value += 1
            } catch (_: Exception) {
                _bulkMessage.value =
                    context.getString(R.string.bulk_move_stopped)
                _bulkAnnouncementNonce.value += 1
            } finally {
                _bulkRunning.value = false
            }
        }
    }


    // ---- Metadata editor (v2.69) -------------------------------
    // Title/artist/album/year/genre. The file tag is written
    // first and the database second; a failed tag write aborts
    // the edit so library and file never disagree. File name,
    // category and audio bytes are never touched (see
    // MetadataTagWriter / MetadataConsistency).

    /** Outcome of the last metadata edit, for the Library UI. */
    private val _metadataMessage = MutableStateFlow<String?>(null)
    val metadataMessage: StateFlow<String?> = _metadataMessage.asStateFlow()

    /** True while a metadata save / bulk fix / undo is applying. */
    private val _metadataRunning = MutableStateFlow(false)
    val metadataRunning: StateFlow<Boolean> = _metadataRunning.asStateFlow()

    /**
     * Undo for the last applied edit (one track, or every track
     * of the last bulk fix). In memory only: after an app
     * restart there is simply nothing to undo.
     */
    private val _lastMetadataUndos =
        MutableStateFlow<List<MetadataUndo>>(emptyList())
    val canUndoMetadata: StateFlow<Boolean> = _lastMetadataUndos
        .map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    private enum class MetadataApplyResult {
        APPLIED_TAGGED, APPLIED_LIBRARY_ONLY, FAILED_UNCHANGED, NO_CHANGE,
    }

    /**
     * Values to pre-fill the editor with: the library row, plus
     * album/year/genre read from the mp3 tag when the row does
     * not know them yet (the download embedded them). Showing
     * them means a save can never erase a tag value unseen.
     */
    suspend fun loadEditorMetadata(song: Song): TrackMetadata {
        val fresh = repository.getSongById(song.id) ?: song
        val stored = TrackMetadata.fromSong(fresh)
        if (stored.album != null && stored.year != null &&
            stored.genre != null
        ) {
            return stored
        }
        val fromFile = withContext(Dispatchers.IO) {
            MetadataTagWriter.readMp3Metadata(java.io.File(fresh.filePath))
        } ?: return stored
        return stored.copy(
            album = stored.album ?: fromFile.album,
            year = stored.year ?: fromFile.year,
            genre = stored.genre ?: fromFile.genre,
        )
    }

    /**
     * Save one confirmed edit. [previous] is what the preview
     * showed as the old values; confirming the preview is also
     * the consent for a library-only edit when the format's tag
     * cannot be rewritten or the file is missing.
     */
    fun saveMetadata(song: Song, previous: TrackMetadata, new: TrackMetadata) {
        if (_metadataRunning.value) return
        viewModelScope.launch {
            _metadataRunning.value = true
            try {
                val (result, undo) = applyMetadata(
                    song = song,
                    new = new,
                    previous = previous,
                    libraryOnlyAccepted = true,
                    preserveUnsetFromFile = false,
                )
                if (undo != null) _lastMetadataUndos.value = listOf(undo)
                _metadataMessage.value = context.getString(
                    when (result) {
                        MetadataApplyResult.APPLIED_TAGGED ->
                            R.string.metadata_saved_tagged
                        MetadataApplyResult.APPLIED_LIBRARY_ONLY ->
                            R.string.metadata_saved_library_only
                        MetadataApplyResult.FAILED_UNCHANGED ->
                            R.string.metadata_save_failed
                        MetadataApplyResult.NO_CHANGE ->
                            R.string.metadata_no_changes
                    },
                )
            } finally {
                _metadataRunning.value = false
            }
        }
    }

    /**
     * Bulk artist/album correction on the selected tracks, one
     * at a time. Call only after the confirmation dialog (which
     * shows the change count and the library-only note). A track
     * whose tag write fails is left completely unchanged and
     * counted; the rest still apply, and the whole bulk edit is
     * undoable as one.
     */
    fun bulkUpdateMetadata(
        selected: List<Song>,
        artist: String?,
        album: String?,
    ) {
        if (selected.isEmpty() || _metadataRunning.value) return
        viewModelScope.launch {
            _metadataRunning.value = true
            try {
                // Re-plan from fresh rows so a stale selection
                // cannot overwrite a newer edit.
                val freshById = repository.getAllSongsOnce()
                    .associateBy { it.id }
                val freshSelected = selected.mapNotNull { freshById[it.id] }
                val plan = BulkMetadataPlanner.plan(
                    freshSelected, artist, album,
                )
                var tagged = 0
                var libraryOnly = 0
                var failed = 0
                val undos = mutableListOf<MetadataUndo>()
                for (change in plan.toChange) {
                    val song = freshById[change.songId] ?: continue
                    val (result, undo) = applyMetadata(
                        song = song,
                        new = change.new,
                        previous = change.old,
                        libraryOnlyAccepted = true,
                        preserveUnsetFromFile = true,
                    )
                    when (result) {
                        MetadataApplyResult.APPLIED_TAGGED -> tagged++
                        MetadataApplyResult.APPLIED_LIBRARY_ONLY ->
                            libraryOnly++
                        MetadataApplyResult.FAILED_UNCHANGED -> failed++
                        MetadataApplyResult.NO_CHANGE -> Unit
                    }
                    if (undo != null) undos += undo
                }
                if (undos.isNotEmpty()) _lastMetadataUndos.value = undos
                _metadataMessage.value = context.getString(
                    R.string.bulk_metadata_result,
                    tagged + libraryOnly,
                    tagged,
                    libraryOnly,
                    plan.unchangedCount,
                    failed,
                )
            } finally {
                _metadataRunning.value = false
            }
        }
    }

    /**
     * Undo the last metadata edit. A track that changed again
     * since (conflict) or whose tag cannot be written back is
     * left exactly as it is and counted, never forced.
     */
    fun undoLastMetadata() {
        val undos = _lastMetadataUndos.value
        if (undos.isEmpty() || _metadataRunning.value) return
        viewModelScope.launch {
            _metadataRunning.value = true
            try {
                var restored = 0
                var failed = 0
                val remaining = mutableListOf<MetadataUndo>()
                for (undo in undos) {
                    val song = repository.getSongById(undo.songId)
                    if (song == null) {
                        failed++
                        continue
                    }
                    when (val plan = MetadataUndoPlanner.plan(
                        TrackMetadata.fromSong(song), undo,
                    )) {
                        is UndoPlan.Restore -> {
                            val (result, _) = applyMetadata(
                                song = song,
                                new = plan.metadata,
                                previous = undo.applied,
                                libraryOnlyAccepted = true,
                                preserveUnsetFromFile = false,
                            )
                            if (result ==
                                MetadataApplyResult.FAILED_UNCHANGED
                            ) {
                                failed++
                                remaining += undo
                            } else {
                                restored++
                            }
                        }
                        UndoPlan.AlreadyUndone -> restored++
                        UndoPlan.Conflict -> failed++
                    }
                }
                _lastMetadataUndos.value = remaining
                _metadataMessage.value = buildString {
                    append(
                        context.getString(
                            R.string.metadata_undone, restored,
                        ),
                    )
                    if (failed > 0) {
                        append(" ")
                        append(
                            context.getString(
                                R.string.metadata_undo_failed, failed,
                            ),
                        )
                    }
                }
            } finally {
                _metadataRunning.value = false
            }
        }
    }

    /**
     * Apply [new] to one track with the consistency rule:
     * tag first, database second, abort (change nothing) when
     * the tag write fails. When [preserveUnsetFromFile] is set
     * (bulk edits, whose plan only knows the database values),
     * album/year/genre the row does not know are first read
     * from the file tag so writing the tag cannot erase them.
     * Returns the outcome and, on success, the undo record.
     */
    private suspend fun applyMetadata(
        song: Song,
        new: TrackMetadata,
        previous: TrackMetadata,
        libraryOnlyAccepted: Boolean,
        preserveUnsetFromFile: Boolean,
    ): Pair<MetadataApplyResult, MetadataUndo?> {
        val fresh = repository.getSongById(song.id) ?: song
        val stored = TrackMetadata.fromSong(fresh)
        var effectiveNew = new
        var effectivePrevious = previous
        if (preserveUnsetFromFile &&
            (effectiveNew.album == null || effectiveNew.year == null ||
                effectiveNew.genre == null)
        ) {
            val fromFile = withContext(Dispatchers.IO) {
                MetadataTagWriter.readMp3Metadata(
                    java.io.File(fresh.filePath),
                )
            }
            if (fromFile != null) {
                effectiveNew = effectiveNew.copy(
                    album = effectiveNew.album ?: fromFile.album,
                    year = effectiveNew.year ?: fromFile.year,
                    genre = effectiveNew.genre ?: fromFile.genre,
                )
                effectivePrevious = effectivePrevious.copy(
                    album = effectivePrevious.album ?: fromFile.album,
                    year = effectivePrevious.year ?: fromFile.year,
                    genre = effectivePrevious.genre ?: fromFile.genre,
                )
            }
        }
        if (effectiveNew == stored) {
            return MetadataApplyResult.NO_CHANGE to null
        }
        val file = java.io.File(fresh.filePath)
        val outcome = withContext(Dispatchers.IO) {
            when {
                !file.isFile -> TagWriteOutcome.FILE_MISSING
                !MetadataConsistency.tagWriteSupported(fresh.filePath) ->
                    TagWriteOutcome.UNSUPPORTED_FORMAT
                else -> MetadataTagWriter.writeMp3Metadata(
                    file, effectiveNew,
                )
            }
        }
        return when (
            MetadataConsistency.decide(outcome, libraryOnlyAccepted)
        ) {
            MetadataCommitDecision.ABORT_KEEP_OLD ->
                MetadataApplyResult.FAILED_UNCHANGED to null
            MetadataCommitDecision.COMMIT,
            MetadataCommitDecision.COMMIT_LIBRARY_ONLY,
            -> {
                try {
                    repository.setMetadata(fresh.id, effectiveNew)
                } catch (_: Exception) {
                    // Database refused after the tag was written:
                    // put the old tag back so the two agree again.
                    if (outcome == TagWriteOutcome.WRITTEN) {
                        withContext(Dispatchers.IO) {
                            MetadataTagWriter.writeMp3Metadata(
                                file, effectivePrevious,
                            )
                        }
                    }
                    return MetadataApplyResult.FAILED_UNCHANGED to null
                }
                val result = if (outcome == TagWriteOutcome.WRITTEN) {
                    MetadataApplyResult.APPLIED_TAGGED
                } else {
                    MetadataApplyResult.APPLIED_LIBRARY_ONLY
                }
                result to MetadataUndo(
                    songId = fresh.id,
                    previous = effectivePrevious,
                    applied = effectiveNew,
                )
            }
        }
    }

    fun removeSongFromLibrary(libraryId: Long, song: Song) {
        viewModelScope.launch {
            libraryRepository.removeSongFromLibrary(libraryId, song.id)
        }
    }
}

/** Public title-rename state shown by Library Health (v3.11). */
sealed interface PublicRenameState {
    data object Idle : PublicRenameState

    data object Scanning : PublicRenameState

    data class Ready(val renames: List<PublicRename>) :
        PublicRenameState
}

/** Relink review state shown by Library Health (v3.10). */
sealed interface RelinkState {
    data object Idle : RelinkState

    data object Scanning : RelinkState

    data class Ready(val plan: RelinkPlan) : RelinkState
}

/** MovedDuplicates review state shown by Library Health (v3.04). */
sealed interface MovedDuplicatesState {
    data object Idle : MovedDuplicatesState

    data object Scanning : MovedDuplicatesState

    data class Ready(val copies: List<MovedCopy>) :
        MovedDuplicatesState
}

/** Duplicate-review scan state shown by Library Health (v2.73). */
sealed interface DuplicateReviewState {
    data object Idle : DuplicateReviewState

    data class Scanning(val done: Int, val total: Int) : DuplicateReviewState

    data class Ready(
        val groups: List<DuplicateGroup>,
        val playlistIdsBySong: Map<Long, List<Long>>,
        val scannedSongs: Int,
    ) : DuplicateReviewState
}
