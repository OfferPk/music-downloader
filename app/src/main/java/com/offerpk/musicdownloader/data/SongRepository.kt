package com.offerpk.musicdownloader.data

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext

class SongRepository(private val dao: SongDao) {
    /**
     * Ids of songs deleted from the library. The player listens to this
     * so a deleted song also leaves the queue / mini-player instead of
     * staying stuck there. Buffered so a delete is never lost just
     * because the player was busy for a moment.
     */
    private val _deletedSongIds = MutableSharedFlow<Long>(extraBufferCapacity = 64)
    val deletedSongIds: SharedFlow<Long> = _deletedSongIds.asSharedFlow()

    fun getAllSongs(): Flow<List<Song>> = dao.getAllSongs()
    fun getFavouriteSongs(): Flow<List<Song>> = dao.getFavouriteSongs()
    suspend fun getAllSongsOnce(): List<Song> = dao.getAllSongsOnce()

    /**
     * Every row including trashed (v3.27): cleanup/reference
     * checks must see trashed rows too, or their files look
     * orphaned while still restorable.
     */
    suspend fun getAllSongsIncludingTrashedOnce(): List<Song> =
        dao.getAllSongsIncludingTrashedOnce()
    suspend fun getSongById(id: Long): Song? = dao.getSongById(id)
    suspend fun getSongByVideoId(videoId: String): Song? = dao.getSongByVideoId(videoId)
    suspend fun getSongsByVideoId(videoId: String): List<Song> =
        dao.getSongsByVideoId(videoId)

    /**
     * Live copies of many videoIds, chunked (v4.59
     * playlist preview): a 2,000-song playlist marks
     * owned songs with a handful of IN queries
     * instead of 2,000 single lookups, and each chunk
     * stays far below SQLite's bound-variable limit.
     * Read-only — no row is written, moved or deleted.
     */
    suspend fun getSongsByVideoIds(
        videoIds: List<String>,
    ): List<Song> = videoIds
        .filter { it.isNotBlank() }
        .distinct()
        .chunked(OWNED_QUERY_CHUNK)
        .flatMap { chunk -> dao.getSongsByVideoIds(chunk) }

    private companion object {
        /** Ids per IN query; SQLite allows at least 999. */
        const val OWNED_QUERY_CHUNK = 400
    }

    /**
     * Saves a downloaded/imported song. A song that already has
     * a row (re-download, id != 0) is UPDATED in place — never
     * re-inserted — so playlist membership, bookmarks/chapters/
     * notes and lyrics that reference the row survive exactly
     * (v2.94; a REPLACE insert cascade-deleted them). Callers
     * merging a re-download into the existing row use
     * [RedownloadProtection.merge] so user state is preserved.
     */
    suspend fun addSong(song: Song): Long =
        if (song.id != 0L) {
            dao.update(song)
            song.id
        } else {
            dao.insert(song)
        }

    suspend fun updateSong(song: Song) = dao.update(song)

    /** v4.32: durable AI tag for exact section rows. */
    suspend fun markAiDownloads(
        keys: Set<Pair<String, String>>,
    ) {
        keys.forEach { (videoId, category) ->
            dao.markAiDownload(videoId, category)
        }
    }

    suspend fun toggleFavourite(song: Song) {
        dao.toggleFavourite(song.id, System.currentTimeMillis())
    }

    /** Sets the favourite flag outright (backup import restores it). */
    suspend fun setFavourite(
        songId: Long,
        favourite: Boolean,
        at: Long = System.currentTimeMillis(),
    ) {
        dao.setFavourite(songId, favourite, at)
    }

    /** Exact favourite state (restore undo puts back the old one). */
    suspend fun setFavouriteExact(
        songId: Long,
        favourite: Boolean,
        favoritedAt: Long?,
    ) {
        dao.setFavouriteExact(songId, favourite, favoritedAt)
    }

    /** Sets the content category outright (backup import restores it). */
    suspend fun setCategory(songId: Long, category: String) {
        dao.setCategory(songId, category)
    }

    /** Category + moved file path, without rewriting the whole row. */
    suspend fun setCategoryAndPath(
        songId: Long,
        category: String,
        filePath: String,
    ) {
        dao.setCategoryAndPath(songId, category, filePath)
    }

    /** Fills in a missing duration (backup import; never overwrites). */
    suspend fun setDurationSec(songId: Long, durationSec: Long) {
        dao.setDurationSec(songId, durationSec)
    }

    /** Fills in a missing quality label (backup import; never overwrites). */
    suspend fun setQualityLabel(songId: Long, qualityLabel: String?) {
        dao.setQualityLabel(songId, qualityLabel)
    }

    suspend fun savePosition(songId: Long, positionMs: Long) {
        dao.savePosition(songId, positionMs)
    }

    /** Records one actual play of a local track (v2.58 stats). */
    suspend fun recordPlay(songId: Long, at: Long = System.currentTimeMillis()) {
        dao.recordPlay(songId, at)
    }

    /** Sets/clears the custom cover pointer only. */
    suspend fun setCustomArtworkPath(songId: Long, path: String?) {
        dao.setCustomArtworkPath(songId, path)
    }

    /**
     * Applies edited metadata (v2.69). Callers must have written
     * the file tag first (or confirmed a library-only edit) —
     * see MetadataConsistency; this only moves the five columns.
     */
    suspend fun setMetadata(songId: Long, metadata: TrackMetadata) {
        dao.setMetadata(
            songId,
            metadata.title,
            metadata.artist,
            metadata.album,
            metadata.year,
            metadata.genre,
        )
    }

    /** Stores a measured loudness for the exact file measured. */
    suspend fun setLoudness(
        songId: Long,
        filePath: String,
        integratedLufs: Double,
        peakDbfs: Double,
        measuredAt: Long,
        fileSize: Long,
        fileModifiedAt: Long,
    ) {
        dao.setLoudness(
            songId, filePath, integratedLufs, peakDbfs,
            measuredAt, fileSize, fileModifiedAt,
        )
    }

    suspend fun setSkipRange(id: Long, startMs: Long?, endMs: Long?, updatedAt: Long? = System.currentTimeMillis()) =
        dao.setSkipRange(id, startMs, endMs, updatedAt)

    suspend fun setBoost(id: Long, speakerDb: Float?, headphoneDb: Float?, carDb: Float?) =
        dao.setBoost(id, speakerDb, headphoneDb, carDb)

    /** Stores a measured Auto-DJ tempo for the exact file measured. */
    suspend fun setDjMeasurement(
        songId: Long,
        filePath: String,
        bpm: Float,
        energy: Float,
        confidence: Float,
        analyzedAt: Long,
        fileSize: Long,
        fileModifiedAt: Long,
    ) = dao.setDjMeasurement(
        songId, filePath, bpm, energy, confidence,
        analyzedAt, fileSize, fileModifiedAt,
    )

    /** Applies merged backup listening stats; never lowers a count. */
    suspend fun setPlayStats(songId: Long, playCount: Int, lastPlayedAt: Long?) {
        dao.setPlayStats(songId, playCount.coerceAtLeast(0), lastPlayedAt)
    }

    suspend fun setDateAddedEarlier(songId: Long, dateAddedMs: Long) {
        if (dateAddedMs > 0L) {
            dao.setDateAddedEarlier(songId, dateAddedMs)
        }
    }

    /**
     * True when the song's audio file is really on the phone.
     * Imported-by-reference tracks (v2.76) store a SAF content://
     * uri: this layer has no Context to probe it, and marking it
     * missing would invite deleting a healthy entry, so a
     * reference counts as present and playback surfaces any real
     * loss of access.
     */
    fun audioFileExists(song: Song): Boolean =
        LibraryImportPlanner.isReferencePath(song.filePath) ||
            File(song.filePath).let { it.isFile && it.length() > 0L }

    /**
     * Ids of songs whose audio file is gone (deleted outside the app,
     * storage cleared, ...). This only reports them — the rows are
     * left alone, because the file might only be temporarily
     * unavailable and silently deleting the user's library entries
     * (favourites, libraries, resume points) would lose data. The UI
     * marks these songs; removing one stays the user's own choice
     * through the normal delete.
     */
    suspend fun findMissingFileSongIds(songs: List<Song>): Set<Long> =
        withContext(Dispatchers.IO) {
            songs.filterNot { audioFileExists(it) }.map { it.id }.toSet()
        }

    /**
     * Remove only the library row of a song whose audio file is
     * already gone (broken-entry cleanup, stale duplicate row).
     * Never deletes any file: the cleanup confirmation covers
     * dead entries, not user audio, and a file that reappeared
     * since the missing-check (card remounted, sync finished)
     * must survive — so existence is re-checked here and the row
     * is kept if the audio is back. Returns true if removed.
     */
    suspend fun deleteMissingEntry(song: Song): Boolean {
        if (audioFileExists(song)) return false
        _deletedSongIds.tryEmit(song.id)
        dao.delete(song)
        return true
    }

    /**
     * Remove only the library row, never any file. For a
     * duplicate row that points at the same audio file as the
     * kept copy (v2.73): deleting the file would break the copy
     * the user chose to keep.
     */
    suspend fun deleteRowOnly(song: Song) {
        _deletedSongIds.tryEmit(song.id)
        dao.delete(song)
    }

    /**
     * Relink one missing song to a file found for it (v3.10).
     * Re-checked at apply time against the fresh row: the song
     * must still be in the library (not trashed), its stored
     * file must still be missing (a file that came back on its
     * own is never swapped for another copy), and the new file
     * must really exist and be non-empty. Only the stored path
     * changes; no file is moved, renamed or deleted, and every
     * other field and link of the row survives exactly.
     * Returns true when the row now points at [newPath].
     */
    suspend fun relinkSong(songId: Long, newPath: String): Boolean {
        val current = dao.getSongById(songId) ?: return false
        if (current.trashedAt != null) return false
        if (current.filePath == newPath) return false
        if (audioFileExists(current)) return false
        val target = File(newPath)
        if (!target.isFile || target.length() <= 0L) return false
        dao.setFilePath(current.id, newPath)
        return true
    }

    /**
     * Point a song's row at its renamed public file (v3.11).
     * The rename already happened and was verified by the
     * caller; this only moves the stored path, and only while
     * the row still points at the exact old path and is not
     * trashed — a row that changed meanwhile is never stomped.
     * Returns true when the row now points at [newPath].
     */
    suspend fun updateFilePathAfterRename(
        songId: Long,
        oldPath: String,
        newPath: String,
    ): Boolean {
        val current = dao.getSongById(songId) ?: return false
        if (current.trashedAt != null) return false
        if (current.filePath != oldPath) return false
        val target = File(newPath)
        if (!target.isFile || target.length() <= 0L) return false
        dao.setFilePath(current.id, newPath)
        return true
    }

    fun getTrashedSongs(): Flow<List<Song>> = dao.getTrashedSongs()

    suspend fun getTrashedSongsOnce(): List<Song> =
        dao.getTrashedSongsOnce()

    /**
     * Move a song to the 30-day trash (v3.09) instead of deleting
     * it. The row keeps every field and link; a local audio file
     * moves into [trashDir] (app-private) so it leaves the public
     * category folder, and the original path is remembered for
     * restore. A reference-imported track's original file is the
     * user's own and is never moved — only the row is stamped.
     * If the move fails, the file stays where it is and the row
     * is still stamped: trash must never lose the audio.
     * Returns true when the song is now trashed.
     */
    suspend fun trashSong(song: Song, trashDir: File?): Boolean {
        val current = dao.getSongById(song.id) ?: return false
        if (current.trashedAt != null) return false
        _deletedSongIds.tryEmit(current.id)
        var newPath = current.filePath
        var originalPath: String? = null
        // v3.26: another row (live or trashed) pointing at the
        // same audio must not lose its file to this trash
        // move — stamp the row only, file stays exactly put.
        val audioShared = SharedFileGuard.isShared(
            canonicalOrSelf(current.filePath),
            current.id,
            dao.getAllSongsIncludingTrashedOnce()
                .map { other ->
                    other.copy(
                        filePath = canonicalOrSelf(other.filePath),
                        thumbnailPath = other.thumbnailPath
                            ?.let { canonicalOrSelf(it) },
                        customArtworkPath = other.customArtworkPath
                            ?.let { canonicalOrSelf(it) },
                    )
                },
        )
        if (trashDir != null && !audioShared &&
            !LibraryImportPlanner.isReferencePath(current.filePath)
        ) {
            val source = File(current.filePath)
            if (source.isFile) {
                val moved = withContext(Dispatchers.IO) {
                    runCatching {
                        trashDir.mkdirs()
                        // v3.25: a song restored while its
                        // original spot was taken kept its
                        // trash-folder file; trashing it again
                        // made source and target the same file
                        // and the old code deleted its own
                        // audio. Already in the trash folder =
                        // nothing to move, ever.
                        val alreadyInTrash = runCatching {
                            source.canonicalFile.parentFile ==
                                trashDir.canonicalFile
                        }.getOrDefault(false)
                        if (alreadyInTrash) {
                            source
                        } else {
                            // Never delete or overwrite an
                            // existing trash file to make room:
                            // take a free name instead.
                            val target = File(
                                trashDir,
                                TrashPolicy.freeFileName(
                                    "${current.id}_${source.name}",
                                    trashDir.list()?.toSet()
                                        ?: emptySet(),
                                ),
                            )
                            moveWithoutOverwrite(source, target)
                        }
                    }.getOrNull()
                }
                if (moved != null &&
                    moved.absolutePath != current.filePath
                ) {
                    newPath = moved.absolutePath
                    originalPath = current.filePath
                }
            }
        }
        dao.setTrashed(
            current.id,
            System.currentTimeMillis(),
            newPath,
            originalPath,
        )
        return true
    }

    /**
     * Restore a trashed song exactly (v3.09): clear the stamp and
     * move the audio back to its original path when that spot is
     * free. If a re-downloaded copy now lives there, the restored
     * song moves beside it as "<name> (restored)" (v3.25) — both
     * copies stay in the public category folder, nothing is
     * overwritten, and the restored song no longer lives in the
     * app-private trash folder. Only when the move itself fails
     * does it keep its trash-folder file (still fully playable).
     * Returns true when restored.
     */
    suspend fun restoreTrashedSong(song: Song): Boolean {
        val current = dao.getSongById(song.id) ?: return false
        if (current.trashedAt == null) return false
        var restoredPath = current.filePath
        val original = current.trashOriginalPath
        if (original != null && original != current.filePath) {
            val source = File(current.filePath)
            val originalFile = File(original)
            val targetDir = originalFile.parentFile
            if (source.isFile && targetDir != null) {
                val movedTo = withContext(Dispatchers.IO) {
                    runCatching {
                        targetDir.mkdirs()
                        val target = File(
                            targetDir,
                            TrashPolicy.restoredFileName(
                                originalFile.name,
                                targetDir.list()?.toSet()
                                    ?: emptySet(),
                            ),
                        )
                        // The free sibling can be the source
                        // itself only if it already sits in
                        // the original folder under that name.
                        val sameFile = runCatching {
                            target.canonicalFile ==
                                source.canonicalFile
                        }.getOrDefault(false)
                        if (sameFile) {
                            source
                        } else {
                            moveWithoutOverwrite(source, target)
                        }
                    }.getOrNull()
                }
                if (movedTo != null) {
                    restoredPath = movedTo.absolutePath
                }
            }
        }
        dao.clearTrashed(current.id, restoredPath)
        return true
    }

    /**
     * Permanently delete a trashed song (v3.09). Callers must have
     * the user's explicit confirmation for this exact song (or an
     * explicitly confirmed empty-trash list): there is no age
     * based or silent path to here. Refuses a song that is not
     * in trash, so a stale UI can never permanently delete a
     * library song through this door.
     */
    suspend fun deleteTrashedSongPermanently(song: Song): Boolean {
        val current = dao.getSongById(song.id) ?: return false
        if (current.trashedAt == null) return false
        deleteSong(current)
        return true
    }

    /**
     * Move [source] to [target] without ever overwriting
     * (v3.25): a no-replace rename first; on a cross-filesystem
     * refusal, copy to the still-free target, verify the copy
     * is byte-complete, and only then remove the source. A
     * short copy is removed and the source kept, so the audio
     * is never lost to a half-finished move. Returns the
     * target on success, null when the source stayed put.
     */
    private fun moveWithoutOverwrite(
        source: File,
        target: File,
    ): File? {
        val renamed = runCatching {
            Files.move(source.toPath(), target.toPath())
            true
        }.getOrDefault(false)
        if (renamed) {
            return target.takeIf { it.isFile }
        }
        if (target.exists()) return null
        val copied = runCatching {
            source.copyTo(target, overwrite = false)
            target.length() == source.length()
        }.getOrDefault(false)
        return if (copied) {
            source.delete()
            target
        } else {
            // Only the partial copy this call created (the
            // target did not exist before it) is removed.
            target.delete()
            null
        }
    }

    /** Canonical spelling of [path], or itself when unknown. */
    private fun canonicalOrSelf(path: String): String =
        runCatching { File(path).canonicalPath }.getOrDefault(path)

    /**
     * Deletes the record and the audio + thumbnail files from
     * the phone. A file another row still points at (v3.26 —
     * the re-downloaded live copy sharing this trashed copy's
     * thumbnail, duplicate rows sharing one audio) is never
     * deleted: only this row goes.
     */
    suspend fun deleteSong(song: Song) {
        // Tell the player first, so it drops the song from the queue
        // (and moves on if it was playing) before the file disappears.
        // tryEmit never blocks the delete on the player.
        _deletedSongIds.tryEmit(song.id)
        val others = dao.getAllSongsIncludingTrashedOnce()
            .filter { it.id != song.id }
            .map { other ->
                other.copy(
                    filePath = canonicalOrSelf(other.filePath),
                    thumbnailPath = other.thumbnailPath
                        ?.let { canonicalOrSelf(it) },
                    customArtworkPath = other.customArtworkPath
                        ?.let { canonicalOrSelf(it) },
                )
            }
        fun shared(path: String?): Boolean =
            path != null && SharedFileGuard.isShared(
                canonicalOrSelf(path), song.id, others,
            )
        dao.delete(song)
        withContext(Dispatchers.IO) {
            // A reference-imported track's path is the user's own
            // original file (v2.76): deleting the library entry
            // must never delete that original.
            if (!LibraryImportPlanner.isReferencePath(song.filePath) &&
                !shared(song.filePath)
            ) {
                File(song.filePath).takeIf { it.exists() }?.delete()
            }
            song.thumbnailPath?.let { path ->
                if (!shared(path)) {
                    File(path).takeIf { it.exists() }?.delete()
                }
            }
            // Only the managed custom-cover copy, never anything
            // else — and never one another row still uses.
            if (!shared(song.customArtworkPath)) {
                CustomArtwork.deleteManaged(song.customArtworkPath)
            }
        }
    }
}
