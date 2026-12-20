package com.offerpk.musicdownloader.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.Song
import java.io.File

/**
 * Share-a-song-file decisions (v3.00), pure so they are unit
 * tested. Audit findings this fixes:
 *
 * 1. A published library song's filePath is the public
 *    Music/MusicDownloader/<category>/ path, which file_paths.xml
 *    did not cover, so FileProvider.getUriForFile threw and
 *    Share File (e.g. to WhatsApp) crashed. The xml now carries
 *    that root (scoped to this app's folder).
 * 2. An imported song whose MediaStore path could not be verified
 *    stores a content:// uri string as filePath; File(that).exists()
 *    is false, so sharing silently did nothing. A content uri is
 *    now shared as-is.
 * 3. The intent used a bare audio-star type, which some receivers
 *    (WhatsApp included) treat as a generic document or refuse;
 *    the real type for the file extension is sent instead.
 * 4. FLAG_GRANT_READ_URI_PERMISSION alone does not reach the
 *    chosen app through the chooser on every Android version;
 *    the uri also rides in ClipData, which is what the grant
 *    machinery actually propagates.
 * 5. A missing file returned silently and any provider/chooser
 *    failure crashed; both now show a plain message.
 */
object ShareFile {

    enum class Source { CONTENT_URI, FILE, MISSING }

    fun isContentUri(filePath: String): Boolean =
        filePath.startsWith("content://", ignoreCase = true)

    /** Where the share uri comes from for this stored path. */
    fun sourceFor(filePath: String, fileExists: Boolean): Source = when {
        filePath.isBlank() -> Source.MISSING
        isContentUri(filePath) -> Source.CONTENT_URI
        fileExists -> Source.FILE
        else -> Source.MISSING
    }

    /** Real audio type for the extension; audio-star only if unknown. */
    fun mimeTypeFor(nameOrPath: String): String {
        val ext = nameOrPath.substringAfterLast('.', "")
            .substringBefore('?')
            .lowercase()
        return when (ext) {
            "mp3" -> "audio/mpeg"
            "m4a", "mp4", "m4b" -> "audio/mp4"
            "aac" -> "audio/aac"
            "ogg", "oga", "opus" -> "audio/ogg"
            "wav" -> "audio/x-wav"
            "flac" -> "audio/flac"
            "webm" -> "audio/webm"
            "amr" -> "audio/amr"
            "3gp" -> "audio/3gpp"
            else -> "audio/*"
        }
    }
}

/** Share the downloaded audio file itself via the system chooser. */
fun shareSongFile(context: Context, song: Song) {
    val file = File(song.filePath)
    val source = ShareFile.sourceFor(song.filePath, file.isFile)
    if (source == ShareFile.Source.MISSING) {
        Toast.makeText(
            context,
            R.string.share_file_missing,
            Toast.LENGTH_SHORT,
        ).show()
        return
    }
    val uri: Uri? = runCatching {
        when (source) {
            ShareFile.Source.CONTENT_URI -> Uri.parse(song.filePath)
            else -> FileProvider.getUriForFile(
                context,
                context.packageName + ".fileprovider",
                file,
            )
        }
    }.getOrNull()
    if (uri == null) {
        Toast.makeText(
            context,
            R.string.share_file_failed,
            Toast.LENGTH_SHORT,
        ).show()
        return
    }
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = ShareFile.mimeTypeFor(song.filePath)
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_TITLE, song.title)
        putExtra(Intent.EXTRA_SUBJECT, song.title)
        // The read grant propagates through ClipData; the flag alone
        // is dropped by the chooser on some versions, which left
        // WhatsApp with a uri it could not open.
        clipData = ClipData.newUri(
            context.contentResolver,
            song.title,
            uri,
        )
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    runCatching {
        context.startActivity(Intent.createChooser(intent, song.title))
    }.onFailure {
        Toast.makeText(
            context,
            R.string.share_file_failed,
            Toast.LENGTH_SHORT,
        ).show()
    }
}
