package com.offerpk.musicdownloader.playback

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.offerpk.musicdownloader.data.Song
import java.io.File

/**
 * A downloaded song as a Media3 item. The uri is a LOCAL file — playback
 * is fully offline, nothing is ever streamed.
 */
fun Song.toMediaItem(): MediaItem {
    val artwork = thumbnailPath?.let { path ->
        File(path).takeIf { it.exists() }?.let { Uri.fromFile(it) }
    }
    return MediaItem.Builder()
        .setMediaId(id.toString())
        .setUri(Uri.fromFile(File(filePath)))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(uploader)
                .setArtworkUri(artwork)
                .setIsPlayable(true)
                .build(),
        )
        .build()
}
