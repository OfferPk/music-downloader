package com.offerpk.musicdownloader.playback

import android.content.Context
import android.content.Intent
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.offerpk.musicdownloader.MusicApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Owns the player. Media3 handles the foreground service + media
 * notification itself (DefaultMediaNotificationProvider), so the music
 * keeps playing with the screen off, in the background, and over car
 * Bluetooth — with Play/Pause/Next/Previous on the lock screen and the
 * car. Audio focus is handled by ExoPlayer (pause on a call, duck on
 * navigation prompts).
 */
class PlaybackService : MediaSessionService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var player: ExoPlayer
    private var mediaSession: MediaSession? = null

    /** Guards against an endless skip loop if every file in the queue is bad. */
    private var consecutiveErrors = 0

    private val app get() = applicationContext as MusicApp

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                true, // handle audio focus
            )
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ALL
                addListener(PlayerListener())
            }
        mediaSession = MediaSession.Builder(this, player)
            .setCallback(SessionCallback())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? =
        mediaSession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_AUTOPLAY_BT) {
            serviceScope.launch { autoplayOnBluetooth() }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onDestroy() {
        saveResumePoint()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        super.onDestroy()
    }

    // ---- queue ----

    private suspend fun buildDefaultQueue() =
        buildLazyQueue(app.repository.getAllSongsOnce())

    /** Car connected: start the lazy queue by itself (favourites first). */
    private suspend fun autoplayOnBluetooth() {
        if (!app.settings.bluetoothAutoplay) return
        if (player.isPlaying) return
        val queue = buildDefaultQueue()
        if (queue.isEmpty()) return
        val lastId = app.settings.lastSongId
        val startIndex = queue.indexOfFirst { it.id == lastId }.takeIf { it >= 0 } ?: 0
        val startPosition =
            if (lastId != -1L && startIndex >= 0) app.settings.lastPositionMs else 0L
        player.setMediaItems(queue.map { it.toMediaItem() }, startIndex, startPosition)
        player.prepare()
        player.play()
    }

    private fun saveResumePoint() {
        val item = player.currentMediaItem ?: return
        val songId = item.mediaId.toLongOrNull() ?: return
        app.settings.lastSongId = songId
        app.settings.lastPositionMs = player.currentPosition.coerceAtLeast(0L)
        serviceScope.launch {
            app.repository.savePosition(songId, player.currentPosition.coerceAtLeast(0L))
        }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // Save the resume point whenever playback pauses or stops.
            if (!isPlaying) saveResumePoint()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            mediaItem?.mediaId?.toLongOrNull()?.let { songId ->
                app.settings.lastSongId = songId
                app.settings.lastPositionMs = 0L
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) consecutiveErrors = 0
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // A file went missing or is unreadable: skip to the next song
            // instead of stopping the music mid-drive. Cap the skips so a
            // queue of bad files cannot loop forever.
            consecutiveErrors++
            if (consecutiveErrors <= MAX_CONSECUTIVE_SKIPS && player.mediaItemCount > 1) {
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
        }
    }

    @OptIn(UnstableApi::class)
    private inner class SessionCallback : MediaSession.Callback {
        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int {
            // A car head unit or headset pressing "play" with an empty queue:
            // build the lazy queue (favourites first, shuffled) instead of
            // doing nothing.
            if (playerCommand == Player.COMMAND_PLAY_PAUSE && player.mediaItemCount == 0) {
                serviceScope.launch {
                    val queue = buildDefaultQueue()
                    if (queue.isNotEmpty()) {
                        player.setMediaItems(queue.map { it.toMediaItem() })
                        player.prepare()
                        player.play()
                    }
                }
            }
            return SessionResult.RESULT_SUCCESS
        }

        override fun onPlaybackResumption(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            // Resume from the saved song + position (media buttons / the car
            // asking to resume after the app was swiped away).
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                val queue = buildDefaultQueue()
                val lastId = app.settings.lastSongId
                val index = queue.indexOfFirst { it.id == lastId }.takeIf { it >= 0 } ?: 0
                val position =
                    if (lastId != -1L) app.settings.lastPositionMs else C.TIME_UNSET
                future.set(
                    MediaSession.MediaItemsWithStartPosition(
                        queue.map { it.toMediaItem() },
                        index,
                        position,
                    ),
                )
            }
            return future
        }
    }

    companion object {
        const val ACTION_AUTOPLAY_BT = "com.offerpk.musicdownloader.ACTION_AUTOPLAY_BT"
        private const val MAX_CONSECUTIVE_SKIPS = 3
    }
}
