package com.offerpk.musicdownloader.data

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.documentfile.provider.DocumentFile
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.download.DuplicateSafety
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Android side of "Import existing audio folder" (v2.76): SAF scan,
 * metadata/artwork reading, and the copy-or-reference import itself.
 * All decisions (category, duplicates, counts) come from the pure
 * [LibraryImportPlanner]; this object only touches storage.
 *
 * Hard rules:
 * - the user's original files are NEVER moved, renamed or deleted.
 *   COPY reads the original and writes a new file under
 *   Music/MusicDownloader/<section>; REFERENCE stores only the SAF
 *   uri. The only deletes below remove a half-written copy this
 *   import itself just created (cancel/failure cleanup);
 * - no existing file is ever overwritten: MediaStore renames a
 *   colliding copy itself, and the pre-Android-10 private-folder
 *   path picks the first free "name (n).ext";
 * - Songs / Naat / Qawwali stay in their own section folders, so
 *   category playback isolation is untouched.
 */
object LibraryImportEngine {

    /** Scan caps: a huge tree stops cleanly instead of hanging. */
    const val MAX_AUDIO_FILES = 5_000
    const val MAX_SEEN_FILES = 20_000
    private const val MAX_DEPTH = 12
    private const val MAX_ARTWORK_BYTES = 3 * 1024 * 1024

    data class ScanResult(
        val candidates: List<ImportCandidate>,
        /** Non-audio files seen (counted for the preview, not listed). */
        val unsupportedCount: Int,
        /** True when a scan cap stopped the walk early. */
        val truncated: Boolean,
    )

    data class ImportResult(
        val imported: Int,
        val failed: Int,
        val cancelled: Boolean,
    )

    /**
     * Keeps read access to the chosen folder across reboots. Needed
     * for REFERENCE tracks to keep playing; harmless for COPY.
     */
    fun persistFolderAccess(context: Context, treeUri: Uri) {
        runCatching {
            context.applicationContext.contentResolver
                .takePersistableUriPermission(
                    treeUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
        }
    }

    /**
     * Walks the chosen folder (subfolders included), reads tag
     * metadata + artwork presence for every supported audio file,
     * and reports progress as (audioFound, filesSeen). Cancellable:
     * the walk checks for cancellation between files.
     */
    suspend fun scan(
        context: Context,
        treeUri: Uri,
        onProgress: (audioFound: Int, filesSeen: Int) -> Unit,
    ): ScanResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val root = DocumentFile.fromTreeUri(app, treeUri)
            ?: return@withContext ScanResult(emptyList(), 0, false)
        val candidates = mutableListOf<ImportCandidate>()
        var unsupported = 0
        var seen = 0
        var truncated = false
        // Stack of (folder, relative dir) — iterative, depth-capped,
        // so a deeply nested tree cannot overflow the call stack.
        val stack = ArrayDeque<Pair<DocumentFile, String>>()
        stack.addLast(root to "")
        while (stack.isNotEmpty()) {
            currentCoroutineContext().ensureActive()
            val (folder, relativeDir) = stack.removeLast()
            val children = runCatching { folder.listFiles() }
                .getOrDefault(emptyArray())
            for (child in children) {
                currentCoroutineContext().ensureActive()
                val name = child.name?.takeIf { it.isNotBlank() }
                    ?: continue
                if (child.isDirectory) {
                    val depth = if (relativeDir.isEmpty()) {
                        1
                    } else {
                        relativeDir.count { it == '/' } + 2
                    }
                    if (depth <= MAX_DEPTH) {
                        val childDir = if (relativeDir.isEmpty()) {
                            name
                        } else {
                            "$relativeDir/$name"
                        }
                        stack.addLast(child to childDir)
                    }
                    continue
                }
                seen++
                if (seen > MAX_SEEN_FILES ||
                    candidates.size >= MAX_AUDIO_FILES
                ) {
                    truncated = true
                    break
                }
                if (!LibraryImportPlanner.isSupportedAudio(
                        name,
                        child.type,
                    )
                ) {
                    unsupported++
                    onProgress(candidates.size, seen)
                    continue
                }
                val relativePath = if (relativeDir.isEmpty()) {
                    name
                } else {
                    "$relativeDir/$name"
                }
                candidates += readCandidate(app, child, name, relativePath)
                onProgress(candidates.size, seen)
            }
            if (truncated) break
        }
        ScanResult(candidates, unsupported, truncated)
    }

    /** Metadata + artwork presence for one audio document. */
    private fun readCandidate(
        context: Context,
        file: DocumentFile,
        name: String,
        relativePath: String,
    ): ImportCandidate {
        val fallbackTitle = name.substringBeforeLast('.')
            .ifBlank { name }
        var title = fallbackTitle
        var artist = ""
        var album: String? = null
        var genre: String? = null
        var year: Int? = null
        var durationSec = 0L
        var hasArtwork = false
        var readable = true
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, file.uri)
            retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_TITLE,
            )?.takeIf { it.isNotBlank() }?.let { title = it.trim() }
            artist = (
                retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ARTIST,
                ) ?: retriever.extractMetadata(
                    MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST,
                )
                )?.trim().orEmpty()
            album = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_ALBUM,
            )?.takeIf { it.isNotBlank() }?.trim()
            genre = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_GENRE,
            )?.takeIf { it.isNotBlank() }?.trim()
            val yearText = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_YEAR,
            ) ?: retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DATE,
            )
            year = yearText?.take(4)?.toIntOrNull()
                ?.takeIf { it in 1900..2100 }
            durationSec = retriever.extractMetadata(
                MediaMetadataRetriever.METADATA_KEY_DURATION,
            )?.toLongOrNull()?.let { (it + 500L) / 1000L } ?: 0L
            hasArtwork = retriever.embeddedPicture != null
        } catch (_: Exception) {
            // Untagged/unreadable is not fatal: the file name becomes
            // the title and the preview still lists the track.
            readable = false
        } finally {
            runCatching { retriever.release() }
        }
        return ImportCandidate(
            uri = file.uri.toString(),
            displayName = name,
            relativePath = relativePath,
            mimeType = file.type,
            sizeBytes = runCatching { file.length() }
                .getOrDefault(0L),
            title = title,
            artist = artist,
            album = album,
            genre = genre,
            releaseYear = year,
            durationSec = durationSec,
            hasArtwork = hasArtwork,
            metadataReadable = readable,
        )
    }

    /**
     * Imports [items] one at a time, reporting (done, total,
     * currentTitle). Cancellation stops between/within files: the
     * half-written copy of the current file is removed, tracks
     * already imported stay imported, and originals are untouched
     * either way. A single unreadable file fails alone; the rest
     * continue.
     */
    suspend fun importTracks(
        context: Context,
        items: List<PlannedImport>,
        mode: ImportMode,
        addSong: suspend (Song) -> Long,
        onProgress: (done: Int, total: Int, currentTitle: String) -> Unit,
    ): ImportResult = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        var imported = 0
        var failed = 0
        var cancelled = false
        for ((index, item) in items.withIndex()) {
            onProgress(index, items.size, item.candidate.title)
            try {
                currentCoroutineContext().ensureActive()
                importOne(app, item, mode, addSong)
                imported++
            } catch (e: CancellationException) {
                cancelled = true
                break
            } catch (_: Exception) {
                failed++
            }
        }
        onProgress(imported + failed, items.size, "")
        ImportResult(imported, failed, cancelled)
    }

    private suspend fun importOne(
        context: Context,
        item: PlannedImport,
        mode: ImportMode,
        addSong: suspend (Song) -> Long,
    ) {
        val candidate = item.candidate
        val sourceUri = Uri.parse(candidate.uri)
        val artworkPath = extractArtwork(context, sourceUri, candidate)
        val storedPath = when (mode) {
            ImportMode.REFERENCE -> candidate.uri
            ImportMode.COPY -> copyAudio(context, sourceUri, item)
                ?: throw IllegalStateException("copy failed")
        }
        val hash = LibraryImportPlanner.importSourceHash(candidate.uri)
        val song = Song(
            videoId = "import-" + hash.take(24),
            title = candidate.title,
            uploader = candidate.artist.ifBlank {
                context.getString(R.string.import_unknown_artist)
            },
            durationSec = candidate.durationSec,
            filePath = storedPath,
            thumbnailPath = artworkPath,
            qualityLabel = LibraryImportPlanner.qualityLabel(
                candidate.displayName,
            ),
            sourceHash = hash,
            category = item.category.name,
            album = candidate.album,
            releaseYear = candidate.releaseYear,
            genre = candidate.genre,
        )
        try {
            addSong(song)
        } catch (e: Exception) {
            // The row never landed: remove only the copy this import
            // just made so a retry does not pile up orphans. A
            // REFERENCE path is the user's original — never deleted.
            if (mode == ImportMode.COPY) deleteOwnCopy(context, storedPath)
            throw e
        }
    }

    /** Removes a copy created by this import (never an original). */
    private fun deleteOwnCopy(context: Context, storedPath: String) {
        runCatching {
            if (LibraryImportPlanner.isReferencePath(storedPath)) {
                context.contentResolver.delete(
                    Uri.parse(storedPath),
                    null,
                    null,
                )
            } else {
                File(storedPath).delete()
            }
        }
    }

    /**
     * Copies the audio into Music/MusicDownloader/<section> (or the
     * app-private folder before Android 10). Returns the stored
     * path — a filesystem path when verifiable, else the MediaStore
     * uri string, which playback also accepts. Null on failure, in
     * which case any half-written copy has already been removed.
     */
    private suspend fun copyAudio(
        context: Context,
        sourceUri: Uri,
        item: PlannedImport,
    ): String? {
        val candidate = item.candidate
        val displayName = LibraryImportPlanner.safeDisplayName(
            candidate.displayName,
        )
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return copyToPrivateFolder(
                context,
                sourceUri,
                item,
                displayName,
            )
        }
        val resolver = context.contentResolver
        val collection = MediaStore.Audio.Media
            .getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val relativePath = Environment.DIRECTORY_MUSIC +
            "/MusicDownloader/" + item.category.folder
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(
                MediaStore.MediaColumns.MIME_TYPE,
                candidate.mimeType?.takeIf { it.startsWith("audio/") }
                    ?: "audio/*",
            )
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.TITLE, candidate.title)
            if (candidate.artist.isNotBlank()) {
                put(MediaStore.Audio.Media.ARTIST, candidate.artist)
            }
        }
        val uri = resolver.insert(collection, values) ?: return null
        try {
            val written = resolver.openOutputStream(uri, "w")?.use { out ->
                val input = resolver.openInputStream(sourceUri)
                    ?: throw IllegalStateException("source unreadable")
                input.use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            out.write(buffer, 0, read)
                            total += read
                        }
                    }
                    total
                }
            } ?: throw IllegalStateException("destination unwritable")
            if (written <= 0L ||
                (candidate.sizeBytes > 0L && written != candidate.sizeBytes)
            ) {
                throw IllegalStateException("short copy")
            }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) == 0) {
                throw IllegalStateException("publish failed")
            }
            val path = queryDataPath(context, uri)
            val file = path?.let { File(it) }
            return if (file != null && file.isFile &&
                file.length() == written
            ) {
                file.absolutePath
            } else {
                uri.toString()
            }
        } catch (e: Exception) {
            // Only the pending row this import created is removed.
            runCatching { resolver.delete(uri, null, null) }
            if (e is CancellationException) throw e
            return null
        }
    }

    /** Pre-Android-10 copy: app-private folder, first free name. */
    private suspend fun copyToPrivateFolder(
        context: Context,
        sourceUri: Uri,
        item: PlannedImport,
        displayName: String,
    ): String? {
        val base = context.getExternalFilesDir(Environment.DIRECTORY_MUSIC)
            ?: context.filesDir
        val dir = File(File(base, "Imported"), item.category.folder)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        val destName = DuplicateSafety.uniqueName(
            displayName,
            dir.list()?.toList() ?: emptyList(),
        )
        val dest = File(dir, destName)
        val temp = try {
            File.createTempFile(".import-", ".tmp", dir)
        } catch (_: Exception) {
            return null
        }
        try {
            val written = temp.outputStream().use { out ->
                val input = context.contentResolver
                    .openInputStream(sourceUri)
                    ?: throw IllegalStateException("source unreadable")
                input.use { stream ->
                    val buffer = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = stream.read(buffer)
                        if (read < 0) break
                        if (read > 0) {
                            out.write(buffer, 0, read)
                            total += read
                        }
                    }
                    total
                }
            }
            if (written <= 0L ||
                (item.candidate.sizeBytes > 0L &&
                    written != item.candidate.sizeBytes) ||
                !temp.renameTo(dest)
            ) {
                throw IllegalStateException("short copy")
            }
            return dest.absolutePath
        } catch (e: Exception) {
            temp.delete()
            if (e is CancellationException) throw e
            return null
        }
    }

    /** Embedded cover -> app-private file; null when none/too large. */
    private fun extractArtwork(
        context: Context,
        sourceUri: Uri,
        candidate: ImportCandidate,
    ): String? {
        if (!candidate.hasArtwork) return null
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, sourceUri)
            val bytes = retriever.embeddedPicture ?: return null
            if (bytes.isEmpty() || bytes.size > MAX_ARTWORK_BYTES) {
                return null
            }
            val dir = File(context.filesDir, "imported-artwork")
            if (!dir.isDirectory && !dir.mkdirs()) return null
            val hash = LibraryImportPlanner
                .importSourceHash(candidate.uri)
            val file = File(dir, "$hash.jpg")
            if (!file.isFile || file.length() == 0L) {
                file.writeBytes(bytes)
            }
            file.absolutePath
        } catch (_: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun queryDataPath(context: Context, uri: Uri): String? =
        try {
            context.contentResolver.query(
                uri,
                arrayOf(MediaStore.MediaColumns.DATA),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    cursor.getString(0)?.takeIf { it.isNotBlank() }
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
}
