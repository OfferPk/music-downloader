package com.offerpk.musicdownloader.download

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.JournalSnapshotPolicy
import com.offerpk.musicdownloader.data.OrphanFile
import com.offerpk.musicdownloader.data.QuarantinedCopyRecord
import java.security.MessageDigest
import java.io.File

/**
 * Publishes a finished download into the phone's public media library —
 * Music/MusicDownloader for audio, Movies/MusicDownloader for video —
 * so other players can see it and it survives uninstalling this app
 * (the app-private folder is deleted on uninstall).
 *
 * Safety contract: this NEVER throws and NEVER touches the source file.
 * It returns the published public [File] only after the copy is complete
 * and verified byte-for-byte by length; on any failure it removes the
 * half-written MediaStore row and returns null, and the caller keeps
 * using the private file — a song is never lost because publishing
 * failed. Deleting the private original (if wanted) is the caller's
 * decision, made only after a non-null return.
 *
 * Android 10+ needs no storage permission to insert media the app owns.
 * Android 8/9 would need WRITE_EXTERNAL_STORAGE, which the app does not
 * request — there publishing quietly returns null and the private file
 * is used, exactly as before this change.
 */
object MediaStorePublisher {

    private const val FOLDER = "MusicDownloader"

    /**
     * Exact publish failure evidence (v3.53): exception
     * class + message + source path of the last failed
     * public copy, for Diagnostics. Publishing stays
     * best-effort and non-fatal — the private file is the
     * library path and plays offline — but the failure is
     * never silent and never fails the whole download.
     */
    @Volatile
    var lastFailureEvidence: String? = null
        private set

    private fun noteFailure(error: Throwable, source: File) {
        lastFailureEvidence =
            SaveFolderPolicy.exceptionEvidence(
                error, source.absolutePath,
            )
    }

    fun publish(
        context: Context,
        source: File,
        isVideo: Boolean,
        title: String? = null,
        artist: String? = null,
        subfolder: String? = null,
        displayName: String? = null,
    ): File? {
        lastFailureEvidence = null
        if (!source.isFile || source.length() == 0L) return null
        // Public name (v3.11): the titled display name when the
        // caller gives one, else the source file's own name
        // (TikTok/Facebook sources already carry their title).
        // A display name is a name only, never a path.
        val name = displayName
            ?.takeIf { it.isNotBlank() && '/' !in it }
            ?: source.name
        return try {
            val published =
                if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.Q
                ) {
                    publishScoped(
                        context, source, isVideo, title,
                        artist, subfolder, name,
                    )
                } else {
                    publishLegacy(
                        context, source, isVideo, subfolder,
                        name,
                    )
                }
            if (published == null &&
                lastFailureEvidence == null
            ) {
                lastFailureEvidence =
                    "exception=PublishNotProven " +
                        "message=public copy not proven " +
                        "path=" + source.absolutePath
            }
            published
        } catch (e: Exception) {
            // Best-effort only: private file stays, song
            // plays offline, exact cause in Diagnostics.
            noteFailure(e, source)
            null
        }
    }

    enum class PublicCopyOutcome { COPIED, ALREADY_THERE, FAILED }

    /**
     * True when [path] already sits directly in this app's
     * public category folder (v3.84, tightened v3.85).
     * Pure so the same-file guard is unit-tested: exporting
     * such a file through [publish] could delete its own
     * byte-identical copy in deleteOwnedDuplicates, so
     * export must no-op.
     *
     * Directly means the last four path segments are
     * exactly <Music|Movies>/MusicDownloader/<category>/
     * <file>. A file nested deeper
     * (.../<category>/sub/file) is NOT already in the
     * category folder — the old contains() check claimed
     * it was, so export wrongly no-opped and the copy
     * never landed where other players look. A trailing
     * slash (a folder path, not a file) is not public
     * either.
     */
    fun isAlreadyPublic(
        path: String,
        category: ContentCategory,
        isVideo: Boolean = false,
    ): Boolean {
        val segments = path.replace('\\', '/')
            .split('/')
            .filter { it.isNotEmpty() }
        if (segments.size < 4) return false
        val root = if (isVideo) "Movies" else "Music"
        val tail = segments.takeLast(4)
        return tail[0] == root &&
            tail[1] == FOLDER &&
            tail[2] == category.folder &&
            tail[3].isNotBlank()
    }

    fun isVideoFile(name: String): Boolean =
        name.substringAfterLast('.', "").lowercase() in
            setOf("mp4", "mkv", "webm", "mov", "3gp")

    /**
     * One existing public-folder row, as the export
     * preflight sees it (v3.85). [contentHash] is null
     * until the row's bytes were actually read and hashed;
     * metadata alone never proves a copy identical.
     */
    data class PublicCopyCandidate(
        val displayName: String,
        val relativePath: String?,
        val sizeBytes: Long,
        val isPending: Boolean,
        val contentHash: String? = null,
    )

    private fun normalizeRelativePath(path: String?): String =
        path.orEmpty().replace('\\', '/').trim().trimEnd('/')

    /**
     * Metadata half of the export preflight (v3.85), pure:
     * same display name, exactly the target category
     * folder (a nested subfolder never counts), same size,
     * and not a pending half-written row. Passing this
     * only earns a content hash comparison — it never by
     * itself claims the copy is already there.
     */
    /**
     * Renamed identical-copy name (v3.86), pure: exact name
     * or MediaStore's `base (n).ext` rename (n >= 1, same
     * extension). When a different-content same-name file
     * already sat in the public folder, the first export
     * landed as `name (1).mp3`; without this the next tap
     * missed it and created `name (2)`, `name (3)`...
     */
    fun isPublicCopyNameVariant(
        expectedDisplayName: String,
        actualDisplayName: String,
    ): Boolean {
        if (actualDisplayName == expectedDisplayName) {
            return true
        }
        val expectedBase = expectedDisplayName
            .substringBeforeLast('.', expectedDisplayName)
        val expectedExt = expectedDisplayName
            .substringAfterLast('.', "")
        val actualBase = actualDisplayName
            .substringBeforeLast('.', actualDisplayName)
        val actualExt = actualDisplayName
            .substringAfterLast('.', "")
        if (actualExt != expectedExt) return false
        val prefix = "$expectedBase ("
        if (!actualBase.startsWith(prefix) ||
            !actualBase.endsWith(")")
        ) {
            return false
        }
        val number = actualBase.substring(
            prefix.length, actualBase.length - 1,
        )
        return number.isNotEmpty() &&
            number.all { it.isDigit() } &&
            (number.toIntOrNull() ?: 0) >= 1
    }

    fun isPublicCopyCandidate(
        candidate: PublicCopyCandidate,
        expectedDisplayName: String,
        expectedRelativePath: String,
        sourceSizeBytes: Long,
    ): Boolean =
        sourceSizeBytes > 0L &&
            !candidate.isPending &&
            isPublicCopyNameVariant(
                expectedDisplayName, candidate.displayName,
            ) &&
            candidate.sizeBytes == sourceSizeBytes &&
            normalizeRelativePath(candidate.relativePath) ==
            normalizeRelativePath(expectedRelativePath)

    /**
     * Full identical-copy proof (v3.85), pure: the metadata
     * candidate rule plus a proven equal content hash.
     * Any doubt — unread bytes, blank hash, different
     * hash — is false, and export falls through to the
     * normal publish path exactly as before.
     */
    fun isIdenticalPublicCopy(
        candidate: PublicCopyCandidate,
        expectedDisplayName: String,
        expectedRelativePath: String,
        sourceSizeBytes: Long,
        sourceHash: String?,
    ): Boolean =
        isPublicCopyCandidate(
            candidate, expectedDisplayName,
            expectedRelativePath, sourceSizeBytes,
        ) &&
            !sourceHash.isNullOrBlank() &&
            candidate.contentHash == sourceHash

    /**
     * Read-only export preflight (v3.85): true only when a
     * byte-identical copy already sits in the target
     * public category folder. This never deletes, moves
     * or recreates anything — it only queries MediaStore
     * and hashes the matching row — so [copyToPublic] can
     * answer ALREADY_THERE instead of letting publish
     * delete the identical copy and write it again. The
     * download publish path does not call this and is
     * unchanged. Any failure is false (publish proceeds
     * as before); Android 8/9 keeps its existing
     * identical-file guard inside the legacy publish.
     */
    private fun hasIdenticalPublicCopy(
        context: Context,
        source: File,
        category: ContentCategory,
        isVideo: Boolean,
    ): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            return false
        }
        return try {
            val resolver =
                context.applicationContext.contentResolver
            val collection = if (isVideo) {
                MediaStore.Video.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
            } else {
                MediaStore.Audio.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
            }
            val expectedRelativePath =
                relativeBase(isVideo) + "/" + category.folder
            // Collect candidate rows first and close the
            // cursor before reading any bytes.
            data class Row(
                val id: Long,
                val candidate: PublicCopyCandidate,
            )
            val rows = mutableListOf<Row>()
            resolver.query(
                collection,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.IS_PENDING,
                ),
                "(${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?) AND " +
                    "${MediaStore.MediaColumns.SIZE} = ?",
                arrayOf(
                    expectedRelativePath,
                    "$expectedRelativePath/",
                    source.length().toString(),
                ),
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns._ID,
                )
                val nameCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                )
                val pathCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                )
                val sizeCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.SIZE,
                )
                val pendingCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.IS_PENDING,
                )
                while (cursor.moveToNext()) {
                    rows += Row(
                        id = cursor.getLong(idCol),
                        candidate = PublicCopyCandidate(
                            displayName = if (nameCol >= 0) {
                                cursor.getString(nameCol).orEmpty()
                            } else {
                                ""
                            },
                            relativePath = if (pathCol >= 0) {
                                cursor.getString(pathCol)
                            } else {
                                null
                            },
                            sizeBytes = if (sizeCol >= 0) {
                                cursor.getLong(sizeCol)
                            } else {
                                -1L
                            },
                            // Unknown pending state counts
                            // as pending: when in doubt,
                            // never claim already-there.
                            isPending = pendingCol < 0 ||
                                cursor.getInt(pendingCol) != 0,
                        ),
                    )
                }
            }
            var sourceHash: String? = null
            rows.any { row ->
                if (!isPublicCopyCandidate(
                        row.candidate, source.name,
                        expectedRelativePath, source.length(),
                    )
                ) {
                    false
                } else {
                    val uri = ContentUris.withAppendedId(
                        collection, row.id,
                    )
                    val existingHash = try {
                        resolver.openInputStream(uri)?.use {
                            DuplicateSafety.sha256Hex(it)
                        }
                    } catch (_: Exception) {
                        null
                    }
                    val hash = sourceHash ?: try {
                        source.inputStream().use {
                            DuplicateSafety.sha256Hex(it)
                        }
                    } catch (_: Exception) {
                        null
                    }.also { sourceHash = it }
                    isIdenticalPublicCopy(
                        row.candidate.copy(
                            contentHash = existingHash,
                        ),
                        source.name, expectedRelativePath,
                        source.length(), hash,
                    )
                }
            }
        } catch (_: Exception) {
            // Preflight is an optimisation with a proof
            // burden, never a gate: on any doubt the normal
            // publish path runs exactly as before.
            false
        }
    }

    /**
     * User-triggered public copy (v3.84): always a copy,
     * never a move or delete, into the existing
     * Music/MusicDownloader/<category> root (the guards,
     * share paths and duplicate checks are scoped there;
     * no new top-level folder). The library row is not
     * touched by this call.
     *
     * v3.85 preflight: a proven byte-identical copy
     * already in that folder answers ALREADY_THERE with
     * zero delete/recreate, instead of publish removing
     * the identical copy and writing it again.
     */
    fun copyToPublic(
        context: Context,
        source: File,
        category: ContentCategory,
        title: String? = null,
        artist: String? = null,
    ): PublicCopyOutcome {
        if (!source.isFile || source.length() == 0L) {
            return PublicCopyOutcome.FAILED
        }
        val video = isVideoFile(source.name)
        if (isAlreadyPublic(
                source.absolutePath, category, video,
            )
        ) {
            return PublicCopyOutcome.ALREADY_THERE
        }
        if (hasIdenticalPublicCopy(
                context, source, category, video,
            )
        ) {
            return PublicCopyOutcome.ALREADY_THERE
        }
        val published = publish(
            context, source, video, title, artist,
            subfolder = category.folder,
            displayName = source.name,
        )
        return if (published != null) {
            PublicCopyOutcome.COPIED
        } else {
            PublicCopyOutcome.FAILED
        }
    }

    /** Android 10+: insert into MediaStore as pending, copy, then unpend. */
    private fun publishScoped(
        context: Context,
        source: File,
        isVideo: Boolean,
        title: String?,
        artist: String?,
        subfolder: String?,
        displayName: String,
    ): File? {
        val resolver = context.applicationContext.contentResolver
        val collection = if (isVideo) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        } else {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val relativePath =
            (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_MUSIC) +
                "/" + FOLDER +
                (subfolder?.takeIf { it.isNotBlank() }?.let { "/$it" } ?: "")

        // Re-download of the same item: remove an earlier published
        // copy ONLY when it is proven byte-identical to this source
        // (see DuplicateSafety). A same-named file with different
        // content — another song with the same title, a user-edited
        // or replaced file, a different quality — is never deleted
        // silently; it is kept and MediaStore renames the new copy
        // ("name (1).mp3"), which the returned path then reflects.
        // Both names are checked: a re-download publishing
        // under its titled name still replaces its own
        // byte-identical legacy "<id>" copy, and vice versa.
        sweepStalePending(context, collection)
        deleteOwnedDuplicates(
            context, collection, source, relativePath,
            names = setOf(displayName, source.name),
        )

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeTypeOf(source, isVideo))
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            if (!title.isNullOrBlank()) put(MediaStore.MediaColumns.TITLE, title)
            if (!isVideo && !artist.isNullOrBlank()) {
                put(MediaStore.Audio.Media.ARTIST, artist)
            }
        }
        val uri = resolver.insert(collection, values) ?: return null
        try {
            val copied = resolver.openOutputStream(uri, "w")?.use { out ->
                source.inputStream().use { it.copyTo(out) }
            } ?: return fail(resolver, uri)
            if (copied != source.length()) return fail(resolver, uri)

            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            if (resolver.update(uri, values, null, null) == 0) {
                return fail(resolver, uri)
            }
        } catch (e: Exception) {
            noteFailure(e, source)
            return fail(resolver, uri)
        }

        // Identity proof (v4.43, Core 1): ONE query reads
        // the row's actual DISPLAY_NAME / RELATIVE_PATH /
        // DATA / SIZE. MediaStore may have renamed the
        // row ("name (1).mp3") while DATA reads empty —
        // the old fallback guessed the requested-name
        // path, which can be an older same-size file,
        // and size alone called it proven, so the caller
        // deleted the private copy behind the old file.
        // Now a DATA-less candidate is built from the
        // ACTUAL name and needs a hash identity proof;
        // anything unproven returns null, the caller
        // keeps the private copy and records a pending
        // publish, and nothing is deleted.
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(
                if (isVideo) Environment.DIRECTORY_MOVIES
                else Environment.DIRECTORY_MUSIC,
            ),
            FOLDER +
                (subfolder?.takeIf { it.isNotBlank() }
                    ?.let { "/$it" } ?: ""),
        )
        val provenPath = PendingPublish.provenPublishedPath(
            row = queryRowReadBack(context, uri),
            requestedName = displayName,
            expectedRelativePath = relativePath,
            sourceLength = source.length(),
            candidateFor = { actualName ->
                File(publicDir, actualName).absolutePath
            },
            probe = { path ->
                val candidate = File(path)
                PendingPublish.CandidateProbe(
                    exists = candidate.isFile,
                    length = if (candidate.isFile) {
                        candidate.length()
                    } else {
                        -1L
                    },
                    // Hash only a same-size candidate:
                    // the guessed-path proof.
                    hashIdentical = candidate.isFile &&
                        candidate.length() == source.length() &&
                        filesIdentical(candidate, source),
                )
            },
        ) ?: return null
        return File(provenPath)
    }

    /**
     * Android 8/9: public folders need WRITE_EXTERNAL_STORAGE. The app
     * does not request it, so normally this returns null at once and the
     * private file is used. If the user granted it in Settings, copy the
     * file across and let the media scanner index it.
     */
    private fun publishLegacy(
        context: Context,
        source: File,
        isVideo: Boolean,
        subfolder: String?,
        displayName: String,
    ): File? {
        val granted = context.checkSelfPermission(
            Manifest.permission.WRITE_EXTERNAL_STORAGE,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return null

        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(
                if (isVideo) Environment.DIRECTORY_MOVIES
                else Environment.DIRECTORY_MUSIC,
            ),
            FOLDER + (subfolder?.takeIf { it.isNotBlank() }?.let { "/$it" } ?: ""),
        )
        if (!publicDir.exists() && !publicDir.mkdirs()) return null
        // Never truncate an existing file to reuse its name (the old
        // code did exactly that, with no owner or content check, and
        // deleted the remains on a short copy). A byte-identical
        // existing copy is already published — keep and return it.
        // A different same-named file is kept untouched and the new
        // copy goes to the first free "name (n).ext".
        val existing = publicDir.listFiles()
            ?.filter { file ->
                file.isFile &&
                    file.length() == source.length() &&
                    isPublicCopyNameVariant(
                        displayName, file.name,
                    )
            }
            ?.firstOrNull { filesIdentical(it, source) }
            ?: File(publicDir, displayName)
        if (existing.isFile && filesIdentical(existing, source)) {
            MediaScannerConnection.scanFile(
                context.applicationContext,
                arrayOf(existing.absolutePath),
                arrayOf(mimeTypeOf(source, isVideo)),
                null,
            )
            return existing
        }
        val destName = DuplicateSafety.uniqueName(
            displayName,
            publicDir.list()?.toList() ?: emptyList(),
        )
        val dest = File(publicDir, destName)
        val copied = dest.outputStream().use { out ->
            source.inputStream().use { it.copyTo(out) }
        }
        if (copied != source.length()) {
            // Only the new file we just created is removed; any
            // pre-existing same-named file was never touched.
            dest.delete()
            return null
        }
        MediaScannerConnection.scanFile(
            context.applicationContext,
            arrayOf(dest.absolutePath),
            arrayOf(mimeTypeOf(source, isVideo)),
            null,
        )
        return dest
    }

    /**
     * Delete this app's own hour-old IS_PENDING rows in the
     * MusicDownloader folders (v3.37): a process death during
     * the publish copy left them invisible, holding bytes,
     * skipped by duplicate cleanup forever. The rule (own
     * package, our folders only, age) lives in
     * [DuplicateSafety.isStaleOwnPending]; anything in doubt
     * is kept. Best-effort, never throws.
     */
    private fun sweepStalePending(context: Context, collection: Uri) {
        try {
            val resolver = context.applicationContext.contentResolver
            val nowSec = System.currentTimeMillis() / 1000L
            val staleIds = mutableListOf<Long>()
            resolver.query(
                collection,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                    MediaStore.MediaColumns.IS_PENDING,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.DATE_ADDED,
                ),
                "${MediaStore.MediaColumns.IS_PENDING} = 1",
                null,
                null,
            )?.use { cursor ->
                val idCol =
                    cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val ownerCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                )
                val pendingCol =
                    cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                val pathCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                )
                val addedCol =
                    cursor.getColumnIndex(MediaStore.MediaColumns.DATE_ADDED)
                while (cursor.moveToNext()) {
                    val stale = DuplicateSafety.isStaleOwnPending(
                        ownerPackage = if (ownerCol >= 0) {
                            cursor.getString(ownerCol)
                        } else {
                            null
                        },
                        appPackage = context.packageName,
                        isPending = pendingCol >= 0 &&
                            cursor.getInt(pendingCol) != 0,
                        relativePath = if (pathCol >= 0) {
                            cursor.getString(pathCol)
                        } else {
                            null
                        },
                        dateAddedSec = if (addedCol >= 0) {
                            cursor.getLong(addedCol)
                        } else {
                            0L
                        },
                        nowSec = nowSec,
                    )
                    if (stale) staleIds += cursor.getLong(idCol)
                }
            }
            for (id in staleIds) {
                try {
                    resolver.delete(
                        ContentUris.withAppendedId(collection, id),
                        null, null,
                    )
                } catch (_: Exception) {
                    // Not deletable — it stays, nothing is lost.
                }
            }
        } catch (_: Exception) {
            // Best-effort only; keeping an orphan is always
            // safer than deleting on a guess.
        }
    }

    /**
     * Remove earlier published copies of [source] that are proven
     * byte-identical to it, so a true re-download replaces its own
     * copy instead of piling up duplicates. Every other same-named
     * row is kept (see [DuplicateSafety] for the full rule): name,
     * folder and owner alone never justify deleting user audio, and
     * this background path has no confirmation UI to ask with.
     */
    private fun deleteOwnedDuplicates(
        context: Context,
        collection: Uri,
        source: File,
        relativePath: String,
        names: Set<String>,
    ) {
        try {
            val resolver = context.applicationContext.contentResolver
            // Collect candidates first and close the cursor before
            // deleting anything — never mutate while iterating it.
            data class Row(val id: Long, val candidate: DuplicateSafety.Candidate)
            val rows = mutableListOf<Row>()
            val namePlaceholders = names.joinToString(",") { "?" }
            resolver.query(
                collection,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.IS_PENDING,
                ),
                "${MediaStore.MediaColumns.DISPLAY_NAME} IN " +
                    "($namePlaceholders) AND " +
                    "(${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?)",
                (names + listOf(relativePath, "$relativePath/"))
                    .toTypedArray(),
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val ownerCol = cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                )
                val sizeCol = cursor.getColumnIndex(MediaStore.MediaColumns.SIZE)
                val pendingCol =
                    cursor.getColumnIndex(MediaStore.MediaColumns.IS_PENDING)
                while (cursor.moveToNext()) {
                    rows += Row(
                        id = cursor.getLong(idCol),
                        candidate = DuplicateSafety.Candidate(
                            ownerPackage = cursor.getString(ownerCol),
                            // Unknown pending state counts as pending:
                            // when in doubt, keep the file.
                            isPending = pendingCol < 0 ||
                                cursor.getInt(pendingCol) != 0,
                            sizeBytes = if (sizeCol >= 0) {
                                cursor.getLong(sizeCol)
                            } else {
                                -1L
                            },
                        ),
                    )
                }
            }
            var sourceHash: String? = null
            for (row in rows) {
                if (!DuplicateSafety.needsContentProof(
                        row.candidate, context.packageName, source.length(),
                    )
                ) {
                    continue // Kept: MediaStore renames the new copy.
                }
                val uri = ContentUris.withAppendedId(collection, row.id)
                // Content proof: full SHA-256 of both sides. Any
                // read failure means "not proven" and the row stays.
                val identical = try {
                    val existingHash = resolver.openInputStream(uri)?.use {
                        DuplicateSafety.sha256Hex(it)
                    }
                    if (existingHash == null) {
                        null
                    } else {
                        val hash = sourceHash ?: source.inputStream().use {
                            DuplicateSafety.sha256Hex(it)
                        }.also { sourceHash = it }
                        existingHash == hash
                    }
                } catch (_: Exception) {
                    null
                }
                if (DuplicateSafety.decide(
                        row.candidate, context.packageName,
                        source.length(), identical,
                    ) == DuplicateSafety.Decision.DELETE_IDENTICAL
                ) {
                    try {
                        resolver.delete(uri, null, null)
                    } catch (_: Exception) {
                        // Not deletable — insert will rename ours.
                    }
                }
            }
        } catch (_: Exception) {
            // Duplicate cleanup is best-effort only; keeping an extra
            // copy is always safe, deleting a wrong one never is.
        }
    }

    /**
     * Move earlier published copies of this download out of the
     * *other* category folders into
     * MusicDownloader/[CategoryCopyGuard.QUARANTINE_FOLDER]
     * (v2.99). A re-download into the correct category used to
     * leave the old copy in e.g. Songs, mixing a Naat into the
     * Songs folder for car USB / folder browsers. The copy is
     * MOVED, never deleted — this background path has no
     * confirmation UI and deleting user audio without
     * permission is a hard line; quarantine is none of the
     * Songs/Naat/Qawwali sections and the file stays
     * recoverable. Only rows this app owns, not pending,
     * matching the download's id token, and not the copy the
     * library now points at ([keepPath]) are touched.
     * Best-effort: any failure leaves the copy where it was.
     * Returns how many copies were moved.
     */
    fun relocateStaleCategoryCopies(
        context: Context,
        isVideo: Boolean,
        idToken: String,
        correctSubfolder: String,
        categoryFolders: List<String>,
        keepPath: String?,
    ): Int = relocateStaleCategoryCopiesRecorded(
        context, isVideo, idToken, correctSubfolder,
        categoryFolders, keepPath,
    ).records.size

    /** Recorded relocation outcome (v3.87). */
    data class RelocateResult(
        val records: List<QuarantinedCopyRecord> = emptyList(),
        /** An eligible copy could not be moved. */
        val failed: Boolean = false,
    )

    /**
     * Recorded variant (v3.87): provenance for undo, a
     * surfaced failure flag, and optional promotion of
     * the first proven stale copy into the correct
     * folder when the library file is private (so the
     * public copy follows the category instead of only
     * being quarantined). Private-only songs are never
     * newly published by this — only an already-public
     * stale copy moves.
     */
    fun relocateStaleCategoryCopiesRecorded(
        context: Context,
        isVideo: Boolean,
        idToken: String,
        correctSubfolder: String,
        categoryFolders: List<String>,
        keepPath: String?,
        promoteFirstToCorrect: Boolean = false,
    ): RelocateResult {
        if (idToken.isBlank()) return RelocateResult()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                relocateScoped(
                    context, isVideo, idToken, correctSubfolder,
                    categoryFolders, keepPath,
                    promoteFirstToCorrect,
                )
            } else {
                val (records, failed) =
                    CategoryCopyGuard
                        .relocatePrivateCopiesRecorded(
                            categoryDirs = categoryFolders.map {
                                File(
                                    File(
                                        Environment
                                            .getExternalStoragePublicDirectory(
                                                if (isVideo) {
                                                    Environment
                                                        .DIRECTORY_MOVIES
                                                } else {
                                                    Environment
                                                        .DIRECTORY_MUSIC
                                                },
                                            ),
                                        FOLDER,
                                    ),
                                    it,
                                )
                            },
                            correctDir = File(
                                File(
                                    Environment
                                        .getExternalStoragePublicDirectory(
                                            if (isVideo) {
                                                Environment
                                                    .DIRECTORY_MOVIES
                                            } else {
                                                Environment
                                                    .DIRECTORY_MUSIC
                                            },
                                        ),
                                    FOLDER,
                                ),
                                correctSubfolder,
                            ),
                            quarantineDir = File(
                                File(
                                    Environment
                                        .getExternalStoragePublicDirectory(
                                            if (isVideo) {
                                                Environment
                                                    .DIRECTORY_MOVIES
                                            } else {
                                                Environment
                                                    .DIRECTORY_MUSIC
                                            },
                                        ),
                                    FOLDER,
                                ),
                                CategoryCopyGuard
                                    .QUARANTINE_FOLDER,
                            ),
                            idToken = idToken,
                            keepPath = keepPath,
                            promoteFirstToCorrect =
                                promoteFirstToCorrect,
                        )
                RelocateResult(records, failed)
            }
        } catch (_: Exception) {
            RelocateResult(failed = true)
        }
    }

    /** Header hash of a MediaStore row's bytes (v3.87). */
    private fun headerHashOfUri(
        context: Context,
        uri: Uri,
    ): String {
        return try {
        val digest = MessageDigest.getInstance("SHA-256")
        context.contentResolver.openInputStream(uri)
            ?.use { input ->
                val buffer = ByteArray(8192)
                var remaining =
                    JournalSnapshotPolicy.HEADER_HASH_BYTES
                while (remaining > 0) {
                    val read = input.read(
                        buffer, 0, minOf(buffer.size, remaining),
                    )
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                    remaining -= read
                }
            } ?: return ""
            digest.digest()
                .joinToString("") { "%02x".format(it) }
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Restore one recorded quarantined MediaStore copy
     * to its origin folder (v3.87 undo). Exact row only:
     * owner, pending, current folder, name, size and
     * header hash must still match the record. An
     * identical copy already at the origin is a skip
     * (success, no duplicate, no delete). Never
     * overwrites; a free name is chosen.
     */
    fun restoreQuarantinedCopy(
        context: Context,
        record: QuarantinedCopyRecord,
    ): Boolean {
        if (record.kind == "PRIVATE") {
            return CategoryCopyGuard.restorePrivateCopy(record)
        }
        if (record.kind != "MEDIASTORE" ||
            record.mediaId <= 0L ||
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        ) {
            return false
        }
        return try {
            val resolver =
                context.applicationContext.contentResolver
            val collection = if (record.isVideo) {
                MediaStore.Video.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
            } else {
                MediaStore.Audio.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
            }
            val uri = ContentUris.withAppendedId(
                collection, record.mediaId,
            )
            var proven = false
            resolver.query(
                uri,
                arrayOf(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                    MediaStore.MediaColumns.IS_PENDING,
                    MediaStore.MediaColumns.SIZE,
                ),
                null, null, null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val name = cursor.getString(0) ?: ""
                    val path = cursor.getString(1)
                        ?.trimEnd('/') ?: ""
                    val owner = cursor.getString(2)
                    val pending = cursor.getInt(3) != 0
                    val size = cursor.getLong(4)
                    proven = owner == context.packageName &&
                        !pending &&
                        name == record.quarantinedName &&
                        path == record.quarantineFolder
                            .trimEnd('/') &&
                        (record.sizeBytes <= 0L ||
                            size == record.sizeBytes) &&
                        (record.headerHash.isBlank() ||
                            headerHashOfUri(context, uri) ==
                            record.headerHash)
                }
            }
            if (!proven) return false
            // Identical copy already at origin: skip.
            val originNames = mutableListOf<String>()
            var identical = false
            resolver.query(
                collection,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                ),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? " +
                    "OR ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(
                    record.originFolder,
                    record.originFolder + "/",
                ),
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val name = cursor.getString(1) ?: ""
                    originNames += name
                    if (id != record.mediaId &&
                        record.sizeBytes > 0L &&
                        cursor.getLong(2) == record.sizeBytes &&
                        record.headerHash.isNotBlank() &&
                        headerHashOfUri(
                            context,
                            ContentUris.withAppendedId(
                                collection, id,
                            ),
                        ) == record.headerHash
                    ) {
                        identical = true
                    }
                }
            }
            if (identical) return true
            val destName = DuplicateSafety.uniqueName(
                record.quarantinedName, originNames,
            )
            val values = ContentValues().apply {
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    record.originFolder,
                )
                put(MediaStore.MediaColumns.DISPLAY_NAME, destName)
            }
            resolver.update(uri, values, null, null) > 0
        } catch (_: Exception) {
            false
        }
    }

    private fun relativeBase(isVideo: Boolean): String =
        (if (isVideo) {
            Environment.DIRECTORY_MOVIES
        } else {
            Environment.DIRECTORY_MUSIC
        }) + "/" + FOLDER

    private fun relocateScoped(
        context: Context,
        isVideo: Boolean,
        idToken: String,
        correctSubfolder: String,
        categoryFolders: List<String>,
        keepPath: String?,
        promoteFirstToCorrect: Boolean = false,
    ): RelocateResult {
        val resolver = context.applicationContext.contentResolver
        val collection = if (isVideo) {
            MediaStore.Video.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY,
            )
        } else {
            MediaStore.Audio.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY,
            )
        }
        val base = relativeBase(isVideo)
        val correctPath = "$base/$correctSubfolder"
        val quarantinePath =
            "$base/${CategoryCopyGuard.QUARANTINE_FOLDER}"
        val otherPaths = categoryFolders
            .filter { it != correctSubfolder }
            .map { "$base/$it" }
        if (otherPaths.isEmpty()) return RelocateResult()

        // Collect candidates first; never mutate while iterating.
        data class Row(
            val id: Long,
            val displayName: String,
            val relativePath: String?,
            val owner: String?,
            val isPending: Boolean,
            val dataPath: String?,
            val sizeBytes: Long,
        )
        val rows = mutableListOf<Row>()
        val placeholders = otherPaths.joinToString(",") { "?" }
        resolver.query(
            collection,
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                MediaStore.MediaColumns.IS_PENDING,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE,
            ),
            "${MediaStore.MediaColumns.RELATIVE_PATH} IN " +
                "($placeholders)",
            otherPaths.toTypedArray(),
            null,
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(
                MediaStore.MediaColumns._ID,
            )
            val nameCol = cursor.getColumnIndexOrThrow(
                MediaStore.MediaColumns.DISPLAY_NAME,
            )
            val pathCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.RELATIVE_PATH,
            )
            val ownerCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            )
            val pendingCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.IS_PENDING,
            )
            val dataCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.DATA,
            )
            val sizeCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.SIZE,
            )
            while (cursor.moveToNext()) {
                rows += Row(
                    id = cursor.getLong(idCol),
                    displayName = cursor.getString(nameCol) ?: "",
                    relativePath = if (pathCol >= 0) {
                        cursor.getString(pathCol)
                    } else {
                        null
                    },
                    owner = if (ownerCol >= 0) {
                        cursor.getString(ownerCol)
                    } else {
                        null
                    },
                    // Unknown pending counts as pending: keep.
                    isPending = pendingCol < 0 ||
                        cursor.getInt(pendingCol) != 0,
                    dataPath = if (dataCol >= 0) {
                        cursor.getString(dataCol)
                    } else {
                        null
                    },
                    sizeBytes = if (sizeCol >= 0) {
                        cursor.getLong(sizeCol)
                    } else {
                        0L
                    },
                )
            }
        }

        // Names already in quarantine, so a move never
        // overwrites an earlier moved copy.
        val quarantineNames = mutableListOf<String>()
        resolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(quarantinePath, "$quarantinePath/"),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let { quarantineNames += it }
            }
        }

        val correctNames = mutableListOf<String>()
        resolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(correctPath, "$correctPath/"),
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                cursor.getString(0)?.let { correctNames += it }
            }
        }

        val records = mutableListOf<QuarantinedCopyRecord>()
        var failed = false
        var promoted = false
        for (row in rows) {
            if (!CategoryCopyGuard.shouldRelocatePublic(
                    displayName = row.displayName,
                    relativePath = row.relativePath,
                    ownerPackage = row.owner,
                    isPending = row.isPending,
                    dataPath = row.dataPath,
                    idToken = idToken,
                    correctRelativePath = correctPath,
                    otherCategoryRelativePaths = otherPaths,
                    quarantineRelativePath = quarantinePath,
                    appPackage = context.packageName,
                    keepPath = keepPath,
                )
            ) {
                continue
            }
            val promote = promoteFirstToCorrect && !promoted
            val destPath = if (promote) {
                correctPath
            } else {
                quarantinePath
            }
            val destNames = if (promote) {
                correctNames
            } else {
                quarantineNames
            }
            val destName = DuplicateSafety.uniqueName(
                row.displayName, destNames,
            )
            val uri = ContentUris.withAppendedId(collection, row.id)
            val hash = headerHashOfUri(context, uri)
            val values = ContentValues().apply {
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    destPath,
                )
                put(MediaStore.MediaColumns.DISPLAY_NAME, destName)
            }
            val updated = try {
                resolver.update(uri, values, null, null)
            } catch (_: Exception) {
                0
            }
            if (updated > 0) {
                destNames += destName
                if (promote) promoted = true
                records += QuarantinedCopyRecord(
                    kind = "MEDIASTORE",
                    mediaId = row.id,
                    quarantinedName = destName,
                    originFolder = row.relativePath
                        ?.trimEnd('/') ?: "",
                    quarantineFolder = destPath,
                    sizeBytes = row.sizeBytes,
                    headerHash = hash,
                    isVideo = isVideo,
                )
            } else {
                failed = true
            }
        }
        return RelocateResult(records, failed)
    }

    /**
     * Public moved copies for the Library Health review
     * (v3.04): rows this app owns, not pending, sitting in
     * MusicDownloader/[CategoryCopyGuard.QUARANTINE_FOLDER]
     * under Music (audio) or Movies (video). Listing changes
     * nothing. A copy the library points at is marked
     * inLibrary so the review shows it as kept.
     */
    fun listMovedDuplicates(
        context: Context,
        libraryPaths: Set<String>,
    ): List<MovedCopy> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                listMovedScoped(context, libraryPaths)
            } else {
                listMovedLegacy(libraryPaths)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun listMovedScoped(
        context: Context,
        libraryPaths: Set<String>,
    ): List<MovedCopy> {
        val resolver = context.applicationContext.contentResolver
        val copies = mutableListOf<MovedCopy>()
        for (isVideo in listOf(false, true)) {
            val collection = if (isVideo) {
                MediaStore.Video.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
            } else {
                MediaStore.Audio.Media.getContentUri(
                    MediaStore.VOLUME_EXTERNAL_PRIMARY,
                )
            }
            val quarantinePath =
                "${relativeBase(isVideo)}/" +
                    CategoryCopyGuard.QUARANTINE_FOLDER
            resolver.query(
                collection,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                    MediaStore.MediaColumns.IS_PENDING,
                    MediaStore.MediaColumns.DATA,
                ),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
                arrayOf(quarantinePath, "$quarantinePath/"),
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns._ID,
                )
                val nameCol = cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.DISPLAY_NAME,
                )
                val sizeCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.SIZE,
                )
                val modifiedCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.DATE_MODIFIED,
                )
                val ownerCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                )
                val pendingCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.IS_PENDING,
                )
                val dataCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.DATA,
                )
                while (cursor.moveToNext()) {
                    val owner = if (ownerCol >= 0) {
                        cursor.getString(ownerCol)
                    } else {
                        null
                    }
                    // Only our own finished rows are reviewable;
                    // anything else in that folder is not ours
                    // to show as deletable.
                    if (owner != context.packageName) continue
                    if (pendingCol < 0 ||
                        cursor.getInt(pendingCol) != 0
                    ) {
                        continue
                    }
                    val dataPath = if (dataCol >= 0) {
                        cursor.getString(dataCol)
                    } else {
                        null
                    }
                    val rowId = cursor.getLong(idCol)
                    copies += MovedCopy(
                        id = "public:" +
                            (if (isVideo) "video" else "audio") +
                            ":$rowId",
                        displayName = cursor.getString(nameCol) ?: "",
                        sizeBytes = if (sizeCol >= 0) {
                            cursor.getLong(sizeCol)
                        } else {
                            0L
                        }.coerceAtLeast(0L),
                        modifiedMs = if (modifiedCol >= 0) {
                            cursor.getLong(modifiedCol) * 1000L
                        } else {
                            0L
                        },
                        location = if (isVideo) {
                            MovedCopyLocation.PUBLIC_VIDEO
                        } else {
                            MovedCopyLocation.PUBLIC_MUSIC
                        },
                        path = dataPath,
                        mediaStoreId = rowId,
                        inLibrary = dataPath != null &&
                            dataPath in libraryPaths,
                    )
                }
            }
        }
        return copies
    }

    /** Android 8/9: plain files in the public folders. */
    private fun listMovedLegacy(
        libraryPaths: Set<String>,
    ): List<MovedCopy> {
        val music = MovedDuplicates.listPrivate(
            File(
                Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_MUSIC,
                ),
                "$FOLDER/${CategoryCopyGuard.QUARANTINE_FOLDER}",
            ),
            MovedCopyLocation.PUBLIC_MUSIC,
            libraryPaths,
        )
        val video = MovedDuplicates.listPrivate(
            File(
                Environment.getExternalStoragePublicDirectory(
                    Environment.DIRECTORY_MOVIES,
                ),
                "$FOLDER/${CategoryCopyGuard.QUARANTINE_FOLDER}",
            ),
            MovedCopyLocation.PUBLIC_VIDEO,
            libraryPaths,
        )
        return music + video
    }

    /**
     * Rename one public file to its titled name (v3.11), in
     * place, in its own section folder. Call ONLY for a pair
     * the user confirmed in Library Health; the planner has
     * already decided this file may be renamed, and every
     * fact is re-checked here against the live MediaStore
     * row: still ours, not pending, still in a
     * Music/MusicDownloader section folder. Returns the new
     * absolute path only after the renamed file is verified
     * present with the same length; null leaves the caller
     * pointing at the old path (relink can recover a rename
     * that landed without verification). Nothing is deleted
     * and an existing same-named file is never overwritten —
     * MediaStore picks a free "name (n)" and the verified
     * actual path is what returns.
     */
    fun renamePublicFile(
        context: Context,
        oldPath: String,
        desiredName: String,
    ): String? {
        if (desiredName.isBlank() || '/' in desiredName) {
            return null
        }
        val oldFile = File(oldPath)
        if (!oldFile.isFile || oldFile.length() <= 0L) return null
        if (oldFile.name == desiredName) return oldPath
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                renamePublicScoped(context, oldFile, desiredName)
            } else {
                renamePublicLegacy(context, oldFile, desiredName)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun renamePublicScoped(
        context: Context,
        oldFile: File,
        desiredName: String,
    ): String? {
        val oldLength = oldFile.length()
        val resolver = context.applicationContext.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(
            MediaStore.VOLUME_EXTERNAL_PRIMARY,
        )
        var rowId: Long? = null
        resolver.query(
            collection,
            arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                MediaStore.MediaColumns.IS_PENDING,
            ),
            "${MediaStore.MediaColumns.DATA} = ?",
            arrayOf(oldFile.absolutePath),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val relative = cursor.getString(1)?.trimEnd('/')
                val owner = cursor.getString(2)
                val pending = cursor.getInt(3) != 0
                val base = relativeBase(isVideo = false)
                val inSection = ContentCategory.entries.any {
                    relative == "$base/${it.folder}"
                }
                if (owner == context.packageName &&
                    !pending && inSection
                ) {
                    rowId = cursor.getLong(0)
                }
            }
        }
        val id = rowId ?: return null
        val uri = ContentUris.withAppendedId(collection, id)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, desiredName)
        }
        if (resolver.update(uri, values, null, null) == 0) {
            return null
        }
        val newPath = queryDataPath(context, uri)
            ?: File(oldFile.parentFile, desiredName).absolutePath
        val renamed = File(newPath)
        return newPath.takeIf {
            renamed.isFile && renamed.length() == oldLength
        }
    }

    /** Android 8/9: plain rename, never overwriting. */
    private fun renamePublicLegacy(
        context: Context,
        oldFile: File,
        desiredName: String,
    ): String? {
        val dir = oldFile.parentFile ?: return null
        val destName = DuplicateSafety.uniqueName(
            desiredName, dir.list()?.toList() ?: emptyList(),
        )
        val dest = File(dir, destName)
        if (!oldFile.renameTo(dest)) return null
        if (!dest.isFile || dest.length() <= 0L) return null
        MediaScannerConnection.scanFile(
            context.applicationContext,
            arrayOf(dest.absolutePath),
            arrayOf(mimeTypeOf(dest, isVideo = false)),
            null,
        )
        return dest.absolutePath
    }

    /**
     * Public orphan candidates for relink (v3.10): audio rows
     * this app owns, not pending, in Music/MusicDownloader or
     * one of its section subfolders. MovedDuplicates is
     * deliberately not scanned — those copies were moved aside
     * on purpose and have their own review. Listing changes
     * nothing; the caller drops every path a library row
     * points at and pairs the rest with missing songs.
     */
    fun listPublicOrphans(context: Context): List<OrphanFile> {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                listPublicOrphansScoped(context)
            } else {
                listPublicOrphansLegacy()
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun listPublicOrphansScoped(
        context: Context,
    ): List<OrphanFile> {
        val resolver = context.applicationContext.contentResolver
        val collection = MediaStore.Audio.Media.getContentUri(
            MediaStore.VOLUME_EXTERNAL_PRIMARY,
        )
        val base = relativeBase(isVideo = false)
        val paths = mutableListOf(base, "$base/")
        for (cat in ContentCategory.entries) {
            paths += "$base/${cat.folder}"
            paths += "$base/${cat.folder}/"
        }
        val placeholders = paths.joinToString(",") { "?" }
        val orphans = mutableListOf<OrphanFile>()
        resolver.query(
            collection,
            arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                MediaStore.MediaColumns.IS_PENDING,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE,
            ),
            "${MediaStore.MediaColumns.RELATIVE_PATH} IN " +
                "($placeholders)",
            paths.toTypedArray(),
            null,
        )?.use { cursor ->
            val nameCol = cursor.getColumnIndexOrThrow(
                MediaStore.MediaColumns.DISPLAY_NAME,
            )
            val pathCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.RELATIVE_PATH,
            )
            val ownerCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
            )
            val pendingCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.IS_PENDING,
            )
            val dataCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.DATA,
            )
            val sizeCol = cursor.getColumnIndex(
                MediaStore.MediaColumns.SIZE,
            )
            while (cursor.moveToNext()) {
                val owner = if (ownerCol >= 0) {
                    cursor.getString(ownerCol)
                } else {
                    null
                }
                // Only our own finished rows: anything else in
                // the folder is not ours to relink or import.
                if (owner != context.packageName) continue
                if (pendingCol < 0 ||
                    cursor.getInt(pendingCol) != 0
                ) {
                    continue
                }
                val dataPath = if (dataCol >= 0) {
                    cursor.getString(dataCol)
                } else {
                    null
                } ?: continue
                val file = File(dataPath)
                if (!file.isFile) continue
                val relative = if (pathCol >= 0) {
                    cursor.getString(pathCol)?.trimEnd('/')
                } else {
                    null
                } ?: continue
                val folder = when {
                    relative == base -> null
                    else -> ContentCategory.entries.firstOrNull {
                        relative == "$base/${it.folder}"
                    } ?: continue
                }
                orphans += OrphanFile(
                    path = dataPath,
                    displayName = cursor.getString(nameCol)
                        ?: file.name,
                    sizeBytes = file.length(),
                    folderCategory = folder,
                )
            }
        }
        return orphans
    }

    /** Android 8/9: plain files in the public folders. */
    private fun listPublicOrphansLegacy(): List<OrphanFile> {
        val root = File(
            Environment.getExternalStoragePublicDirectory(
                Environment.DIRECTORY_MUSIC,
            ),
            FOLDER,
        )
        val orphans = mutableListOf<OrphanFile>()
        fun scan(dir: File, folder: ContentCategory?) {
            dir.listFiles()?.forEach { file ->
                if (file.isFile) {
                    orphans += OrphanFile(
                        path = file.absolutePath,
                        displayName = file.name,
                        sizeBytes = file.length(),
                        folderCategory = folder,
                    )
                }
            }
        }
        scan(root, null)
        for (cat in ContentCategory.entries) {
            scan(File(root, cat.folder), cat)
        }
        return orphans
    }

    /**
     * Delete public moved copies the user ticked AND confirmed
     * in Library Health (v3.04). Every row is re-checked at
     * delete time — still ours, still not pending, still in
     * MovedDuplicates, still not the library copy — so a stale
     * review list can never delete a file that moved back into
     * use. Without confirmation nothing is touched.
     * Returns how many copies were deleted.
     */
    fun deleteMovedDuplicates(
        context: Context,
        copies: List<MovedCopy>,
        libraryPaths: Set<String>,
        confirmed: Boolean,
    ): Int {
        val planned = MovedDuplicates.plan(
            copies,
            copies.map { it.id }.toSet(),
            libraryPaths,
            confirmed,
        )
        if (planned.isEmpty()) return 0
        var deleted = 0
        for (copy in planned) {
            val done = try {
                if (Build.VERSION.SDK_INT >=
                    Build.VERSION_CODES.Q &&
                    copy.mediaStoreId != null
                ) {
                    deleteMovedScoped(context, copy, libraryPaths)
                } else {
                    deleteMovedFile(copy, libraryPaths)
                }
            } catch (_: Exception) {
                false
            }
            if (done) deleted++
        }
        return deleted
    }

    private fun deleteMovedScoped(
        context: Context,
        copy: MovedCopy,
        libraryPaths: Set<String>,
    ): Boolean {
        val resolver = context.applicationContext.contentResolver
        val collection = if (copy.isVideo) {
            MediaStore.Video.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY,
            )
        } else {
            MediaStore.Audio.Media.getContentUri(
                MediaStore.VOLUME_EXTERNAL_PRIMARY,
            )
        }
        val uri = ContentUris.withAppendedId(
            collection, copy.mediaStoreId ?: return false,
        )
        val quarantinePath =
            "${relativeBase(copy.isVideo)}/" +
                CategoryCopyGuard.QUARANTINE_FOLDER
        var allowed = false
        resolver.query(
            uri,
            arrayOf(
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                MediaStore.MediaColumns.IS_PENDING,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                val pathCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                )
                val ownerCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                )
                val pendingCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.IS_PENDING,
                )
                val dataCol = cursor.getColumnIndex(
                    MediaStore.MediaColumns.DATA,
                )
                val relativePath = if (pathCol >= 0) {
                    cursor.getString(pathCol)?.trimEnd('/')
                } else {
                    null
                }
                val owner = if (ownerCol >= 0) {
                    cursor.getString(ownerCol)
                } else {
                    null
                }
                val pending = pendingCol < 0 ||
                    cursor.getInt(pendingCol) != 0
                val dataPath = if (dataCol >= 0) {
                    cursor.getString(dataCol)
                } else {
                    null
                }
                allowed = relativePath == quarantinePath &&
                    owner == context.packageName &&
                    !pending &&
                    (dataPath == null || dataPath !in libraryPaths)
            }
        }
        if (!allowed) return false
        return resolver.delete(uri, null, null) > 0
    }

    /** Legacy public file: only inside MusicDownloader/MovedDuplicates. */
    private fun deleteMovedFile(
        copy: MovedCopy,
        libraryPaths: Set<String>,
    ): Boolean {
        val parent = copy.path?.let { File(it).parentFile }
            ?: return false
        if (parent.name != CategoryCopyGuard.QUARANTINE_FOLDER) {
            return false
        }
        if (parent.parentFile?.name != FOLDER) return false
        return MovedDuplicates.deletePrivate(
            copy, parent, libraryPaths, confirmed = true,
        )
    }

    /** Byte-identity proof for plain files (legacy path). */
    private fun filesIdentical(a: File, b: File): Boolean = try {
        a.length() > 0L && a.length() == b.length() &&
            a.inputStream().use { DuplicateSafety.sha256Hex(it) } ==
            b.inputStream().use { DuplicateSafety.sha256Hex(it) }
    } catch (_: Exception) {
        false
    }

    /**
     * The inserted row's actual identity in ONE query
     * (v4.43): DISPLAY_NAME, RELATIVE_PATH, DATA and
     * SIZE together, so a renamed row with empty DATA
     * can never be mistaken for the older file under
     * the requested name. Any query failure is null —
     * "not proven", never a guess.
     */
    private fun queryRowReadBack(
        context: Context,
        uri: Uri,
    ): PendingPublish.RowReadBack? = try {
        context.applicationContext.contentResolver.query(
            uri,
            arrayOf(
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.DATA,
                MediaStore.MediaColumns.SIZE,
            ),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) {
                null
            } else {
                PendingPublish.RowReadBack(
                    displayName = cursor.getString(0),
                    relativePath = cursor.getString(1),
                    dataPath = cursor.getString(2),
                    sizeBytes = cursor.getLong(3),
                )
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun queryDataPath(context: Context, uri: Uri): String? = try {
        context.applicationContext.contentResolver.query(
            uri,
            arrayOf(MediaStore.MediaColumns.DATA),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    /** Remove the half-written row and report failure. */
    private fun fail(
        resolver: android.content.ContentResolver,
        uri: Uri,
    ): File? {
        try {
            resolver.delete(uri, null, null)
        } catch (_: Exception) {
            // A pending row nobody can see is harmless.
        }
        return null
    }

    private fun mimeTypeOf(file: File, isVideo: Boolean): String =
        MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(file.extension.lowercase())
            ?: if (isVideo) "video/mp4" else "audio/mpeg"
}
