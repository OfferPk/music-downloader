package com.offerpk.musicdownloader.ui

import androidx.lifecycle.ViewModel
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.PlayerController
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.buildLazyQueue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Playback actions for the UI. The queue is the lazy queue: favourites
 * first (shuffled), then the rest (shuffled), repeating forever — the
 * user never has to pick the next song.
 */
class PlayerViewModel(app: MusicApp) : ViewModel() {
    private val controller = PlayerController(app.applicationContext, app.repository)

    val isConnected: StateFlow<Boolean> = controller.isConnected
    val isPlaying: StateFlow<Boolean> = controller.isPlaying
    val positionMs: StateFlow<Long> = controller.positionMs
    val durationMs: StateFlow<Long> = controller.durationMs
    val queue: StateFlow<List<Song>> = controller.queue
    val currentIndex: StateFlow<Int> = controller.currentIndex
    val currentSong: StateFlow<Song?> = controller.currentSong

    /** The preview playing right now, or null when nothing is previewing. */
    val preview: StateFlow<PreviewTrack?> = controller.preview

    /** The podcast streaming right now, or null when none is. */
    val podcast: StateFlow<PreviewTrack?> = controller.podcast

    /** The last player error, or null (see PlayerController). */
    val playerError: StateFlow<androidx.media3.common.PlaybackException?> =
        controller.playerError

    private val _repeatAll = MutableStateFlow(true)
    val repeatAll: StateFlow<Boolean> = _repeatAll.asStateFlow()

    init {
        controller.connect()
    }

    override fun onCleared() {
        controller.disconnect()
        super.onCleared()
    }

    /** One tap: the whole library, favourites first, shuffled, playing forever. */
    fun playAll(songs: List<Song>) {
        if (songs.isEmpty()) return
        controller.playQueue(buildLazyQueue(songs))
        controller.setRepeatAll(_repeatAll.value)
    }

    /** Play a given list (e.g. one custom library), shuffled, repeating. */
    fun playSongs(songs: List<Song>) {
        if (songs.isEmpty()) return
        controller.playQueue(songs.shuffled())
        controller.setRepeatAll(_repeatAll.value)
    }

    /** Tap a song: it plays first, then the rest of the lazy queue. */
    fun playSong(song: Song, allSongs: List<Song>) {
        controller.playQueue(buildLazyQueue(allSongs, startSong = song))
        controller.setRepeatAll(_repeatAll.value)
    }

    /** Stream one song as a preview (listen before download). */
    fun playPreview(track: PreviewTrack) = controller.playPreview(track)

    /** Stop a preview — nothing is left behind. */
    fun stopPreview() = controller.stopPreview()

    /** Stream a podcast (long YouTube audio) in the background. */
    fun playPodcast(track: PreviewTrack, startPositionMs: Long = 0L) =
        controller.playPodcast(track, startPositionMs)

    /** Stop a podcast — nothing is left behind. */
    fun stopPodcast() = controller.stopPodcast()

    /** Resume the saved song + position (auto-resume / already-connected car). */
    fun resumeLast(songs: List<Song>, lastSongId: Long, lastPositionMs: Long) {
        if (songs.isEmpty() || lastSongId == -1L) return
        val queue = buildLazyQueue(songs)
        val foundIndex = queue.indexOfFirst { it.id == lastSongId }
        // The saved song may have been deleted since: then start the
        // first song from the beginning — the old position belongs to
        // the deleted song, not to whatever now sits at index 0.
        val index = if (foundIndex >= 0) foundIndex else 0
        val positionMs = if (foundIndex >= 0) lastPositionMs else 0L
        controller.playQueue(queue, startIndex = index, startPositionMs = positionMs)
        controller.setRepeatAll(_repeatAll.value)
    }

    fun togglePlayPause() = controller.togglePlayPause()
    fun next() = controller.next()
    fun previous() = controller.previous()
    fun seekTo(positionMs: Long) = controller.seekTo(positionMs)

    fun toggleRepeatAll() {
        _repeatAll.value = !_repeatAll.value
        controller.setRepeatAll(_repeatAll.value)
    }
}
