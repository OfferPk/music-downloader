package com.offerpk.musicdownloader.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * A song being previewed: streamed from YouTube, never saved to a file
 * and never added to the gallery. The stream URL expires after a few
 * hours — it is only ever used for this one preview session.
 */
data class PreviewTrack(
    val videoId: String,
    val title: String,
    val artist: String,
    val thumbnailUrl: String?,
    val durationSec: Long,
    val streamUrl: String,
) {
    /** The video page, for downloading the previewed song. */
    val watchUrl: String
        get() = "https://www.youtube.com/watch?v=$videoId"
}

/**
 * The UI side of playback: connects to [PlaybackService]'s MediaSession
 * with a MediaController and exposes plain StateFlows for Compose.
 * Transport (play/pause/next/previous/seek) and the queue are set through
 * the controller — the service owns the player.
 */
class PlayerController(
    private val context: Context,
    private val repository: SongRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    private val _currentIndex = MutableStateFlow(0)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    private val _currentSong = MutableStateFlow<Song?>(null)
    val currentSong: StateFlow<Song?> = _currentSong.asStateFlow()

    /** The preview playing right now, or null when nothing is previewing. */
    private val _preview = MutableStateFlow<PreviewTrack?>(null)
    val preview: StateFlow<PreviewTrack?> = _preview.asStateFlow()

    /** The podcast streaming right now, or null when none is. */
    private val _podcast = MutableStateFlow<PreviewTrack?>(null)
    val podcast: StateFlow<PreviewTrack?> = _podcast.asStateFlow()

    /**
     * The last player error, or null. Set when the player reports an
     * error (e.g. a stream URL that expired mid-play); cleared when
     * playback becomes ready or a new item is set. The Podcast tab
     * watches this to re-resolve an expired stream URL once.
     */
    private val _playerError =
        MutableStateFlow<androidx.media3.common.PlaybackException?>(null)
    val playerError: StateFlow<androidx.media3.common.PlaybackException?> =
        _playerError.asStateFlow()

    fun connect() {
        if (controller != null || _isConnected.value) return
        scope.launch {
            try {
                val token = SessionToken(
                    context,
                    ComponentName(context, PlaybackService::class.java),
                )
                val future = MediaController.Builder(context, token).buildAsync()
                val built = withContext(Dispatchers.IO) { future.get() }
                controller = built
                built.addListener(ControllerListener())
                _isConnected.value = true
                refreshFromController()
                startPositionPolling()
            } catch (_: Exception) {
                // The service could not start (e.g. first launch race) —
                // the next connect attempt retries. Nothing to show the user.
                _isConnected.value = false
            }
        }
    }

    fun disconnect() {
        controller?.release()
        controller = null
        _isConnected.value = false
    }

    fun playQueue(songs: List<Song>, startIndex: Int = 0, startPositionMs: Long = 0L) {
        val c = controller ?: return
        if (songs.isEmpty()) return
        _preview.value = null
        _podcast.value = null
        _playerError.value = null
        _queue.value = songs
        _currentIndex.value = startIndex
        _currentSong.value = songs.getOrNull(startIndex)
        c.setMediaItems(songs.map { it.toMediaItem() }, startIndex, startPositionMs)
        c.prepare()
        c.play()
    }

    /**
     * Streams one song for a listen-before-download preview. It is a
     * single item with repeat off — when it ends, it ends. Starting a
     * local queue (or a new preview) replaces it.
     */
    fun playPreview(track: PreviewTrack) {
        val c = controller ?: return
        _preview.value = track
        _podcast.value = null
        _playerError.value = null
        _currentSong.value = null
        _queue.value = emptyList()
        _currentIndex.value = 0
        c.repeatMode = Player.REPEAT_MODE_OFF
        c.setMediaItem(track.toPreviewMediaItem())
        c.prepare()
        c.play()
    }

    /** Stops a preview and clears it — nothing is left behind. */
    fun stopPreview() {
        _preview.value = null
        controller?.stop()
    }

    /**
     * Streams a podcast (a long YouTube video's audio) in the
     * background. Same single-item, repeat-off shape as a preview,
     * but it is a podcast, not a preview: it keeps playing until the
     * user stops it (or starts something else), and it never becomes
     * a download. [startPositionMs] resumes a re-resolved stream
     * after its URL expired mid-play.
     */
    fun playPodcast(track: PreviewTrack, startPositionMs: Long = 0L) {
        val c = controller ?: return
        _podcast.value = track
        _preview.value = null
        _playerError.value = null
        _currentSong.value = null
        _queue.value = emptyList()
        _currentIndex.value = 0
        c.repeatMode = Player.REPEAT_MODE_OFF
        c.setMediaItem(track.toPodcastMediaItem(), startPositionMs)
        c.prepare()
        c.play()
    }

    /** Stops a podcast and clears it — nothing is left behind. */
    fun stopPodcast() {
        _podcast.value = null
        controller?.stop()
    }

    fun togglePlayPause() {
        val c = controller ?: return
        if (c.isPlaying) c.pause() else c.play()
    }

    fun play() = controller?.play()
    fun pause() = controller?.pause()
    fun next() = controller?.seekToNextMediaItem()
    fun previous() = controller?.seekToPreviousMediaItem()
    fun seekTo(positionMs: Long) = controller?.seekTo(positionMs)

    fun setRepeatAll(enabled: Boolean) {
        controller?.repeatMode =
            if (enabled) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
    }

    private fun startPositionPolling() {
        scope.launch {
            while (true) {
                delay(POSITION_POLL_MS)
                val c = controller ?: continue
                if (c.isPlaying) {
                    _positionMs.value = c.currentPosition.coerceAtLeast(0L)
                    _durationMs.value = c.duration.coerceAtLeast(0L)
                }
            }
        }
    }

    /** Rebuild the queue from the controller (e.g. Bluetooth auto-play started it). */
    private fun refreshFromController() {
        val c = controller ?: return
        _isPlaying.value = c.isPlaying
        _positionMs.value = c.currentPosition.coerceAtLeast(0L)
        _durationMs.value = c.duration.coerceAtLeast(0L)
        _currentIndex.value = c.currentMediaItemIndex.coerceAtLeast(0)
        scope.launch {
            val songs = (0 until c.mediaItemCount).mapNotNull { index ->
                c.getMediaItemAt(index).mediaId.toLongOrNull()
                    ?.let { repository.getSongById(it) }
            }
            if (songs.isNotEmpty()) {
                _queue.value = songs
                _currentSong.value = songs.getOrNull(c.currentMediaItemIndex)
            }
        }
    }

    private inner class ControllerListener : Player.Listener {
        override fun onIsPlayingChanged(isPlaying: Boolean) {
            _isPlaying.value = isPlaying
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val c = controller ?: return
            _currentIndex.value = c.currentMediaItemIndex.coerceAtLeast(0)
            _positionMs.value = 0L
            _durationMs.value = c.duration.coerceAtLeast(0L)
            if (mediaItem == null) {
                // The playlist was emptied (e.g. Stop from the
                // notification) — no stream is playing any more.
                _podcast.value = null
                _preview.value = null
            }
            val id = mediaItem?.mediaId?.toLongOrNull()
            if (id != null) {
                scope.launch {
                    _currentSong.value = repository.getSongById(id)
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                _durationMs.value = controller?.duration?.coerceAtLeast(0L) ?: 0L
                _playerError.value = null
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            _playerError.value = error
        }
    }

    companion object {
        private const val POSITION_POLL_MS = 500L
    }
}
