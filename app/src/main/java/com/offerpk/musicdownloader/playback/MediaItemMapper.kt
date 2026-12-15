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
                .setAlbumTitle(uploader)
                .setDurationMs(durationSec * 1000)
                .setArtworkUri(artwork)
                .setIsPlayable(true)
                .build(),
        )
        .build()
}

/**
 * A preview as a Media3 item. The uri is a REMOTE stream URL — this is
 * the one place in the app where audio is streamed instead of played
 * from a local file, and the UI labels it "Preview — uses internet".
 * The media id is prefixed so the resume logic (which expects a numeric
 * song id) ignores it.
 */
fun PreviewTrack.toPreviewMediaItem(): MediaItem {
    val artwork = thumbnailUrl?.let { Uri.parse(it) }
    return MediaItem.Builder()
        .setMediaId("preview:$videoId")
        .setUri(streamUrl)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setArtworkUri(artwork)
                .setIsPlayable(true)
                .build(),
        )
        .build()
}

/**
 * A podcast as a Media3 item. Same shape as a preview (remote stream
 * URL, never a file), but the media id is prefixed "podcast:" so the
 * service can tell it apart — it puts a Stop button in the
 * notification for podcasts, and the resume logic ignores it like any
 * non-numeric id.
 */
fun PreviewTrack.toPodcastMediaItem(): MediaItem {
    val artwork = thumbnailUrl?.let { Uri.parse(it) }
    return MediaItem.Builder()
        .setMediaId("podcast:$videoId")
        .setUri(streamUrl)
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(artist)
                .setArtworkUri(artwork)
                .setIsPlayable(true)
                .build(),
        )
        .build()
}
