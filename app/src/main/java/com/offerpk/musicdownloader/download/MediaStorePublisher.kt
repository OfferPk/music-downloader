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

    fun publish(
        context: Context,
        source: File,
        isVideo: Boolean,
        title: String? = null,
        artist: String? = null,
        subfolder: String? = null,
    ): File? {
        if (!source.isFile || source.length() == 0L) return null
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                publishScoped(context, source, isVideo, title, artist, subfolder)
            } else {
                publishLegacy(context, source, isVideo, subfolder)
            }
        } catch (_: Exception) {
            null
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

        // Re-download of the same item: replace our own earlier published
        // copy instead of piling up "name (1).mp3" duplicates. Only rows
        // this app owns are deleted — someone else's same-named file is
        // left alone (MediaStore then renames ours, which is fine).
        deleteOwnedDuplicates(
            context, collection, source.name, relativePath,
        )

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, source.name)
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
        } catch (_: Exception) {
            return fail(resolver, uri)
        }

        // The library stores a filesystem path (playback uses
        // Uri.fromFile), so hand back the real public path. DATA is
        // readable for media this app owns; fall back to the standard
        // public-folder path if the query comes back empty.
        val path = queryDataPath(context, uri)
            ?: File(
                Environment.getExternalStoragePublicDirectory(
                    if (isVideo) Environment.DIRECTORY_MOVIES
                    else Environment.DIRECTORY_MUSIC,
                ),
                FOLDER +
                    (subfolder?.takeIf { it.isNotBlank() }?.let { "/$it" } ?: "") +
                    "/${source.name}",
            ).absolutePath
        val published = File(path)
        // Published but path does not check out: report failure so the
        // caller keeps the private file. The public copy still exists
        // for other players; nothing is lost either way.
        return published.takeIf { it.isFile && it.length() == source.length() }
    }

    /**
     * Android 8/9: public folders need WRITE_EXTERNAL_STORAGE. The app
     * does not request it, so normally this returns null at once and the
     * private file is used. If the user granted it in Settings, copy the
     * file across and let the media scanner index it.
     */
    private fun publishLegacy(context: Context, source: File, isVideo: Boolean, subfolder: String?): File? {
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
        val dest = File(publicDir, source.name)
        val copied = dest.outputStream().use { out ->
            source.inputStream().use { it.copyTo(out) }
        }
        if (copied != source.length()) {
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

    /** Remove this app's earlier published copies of the same file name. */
    private fun deleteOwnedDuplicates(
        context: Context,
        collection: Uri,
        displayName: String,
        relativePath: String,
    ) {
        try {
            val resolver = context.applicationContext.contentResolver
            resolver.query(
                collection,
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                ),
                "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND " +
                    "(${MediaStore.MediaColumns.RELATIVE_PATH} = ? OR " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} = ?)",
                arrayOf(displayName, relativePath, "$relativePath/"),
                null,
            )?.use { cursor ->
                val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val ownerCol = cursor.getColumnIndexOrThrow(
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                )
                while (cursor.moveToNext()) {
                    if (cursor.getString(ownerCol) == context.packageName) {
                        try {
                            resolver.delete(
                                ContentUris.withAppendedId(
                                    collection, cursor.getLong(idCol),
                                ),
                                null,
                                null,
                            )
                        } catch (_: Exception) {
                            // Not deletable — insert will rename ours.
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Duplicate cleanup is best-effort only.
        }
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
