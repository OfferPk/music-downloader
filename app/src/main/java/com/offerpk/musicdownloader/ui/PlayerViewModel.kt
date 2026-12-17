package com.offerpk.musicdownloader.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.playback.PlayerController
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.buildLazyQueue
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Playback actions for the UI. The queue is the lazy queue: favourites
 * first (shuffled), then the rest (shuffled), repeating forever — the
 * user never has to pick the next song. With shuffle turned off the
 * same favourites-first queue is built in the library's own order.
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

    /**
     * Repeat mode: [Player.REPEAT_MODE_OFF], [Player.REPEAT_MODE_ALL]
     * or [Player.REPEAT_MODE_ONE]. Starts at repeat-all, as before.
     */
    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_ALL)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    /** True whenever repeat is on (all or one) — kept for older UI. */
    private val _repeatAll = MutableStateFlow(true)
    val repeatAll: StateFlow<Boolean> = _repeatAll.asStateFlow()

    /** Shuffle on (the lazy queue) or off (library order). */
    private val _shuffleEnabled = MutableStateFlow(true)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    /**
     * Sleep timer length in minutes (15 / 30 / 60), or null when no
     * timer is running. When it runs out, playback pauses.
     */
    private val _sleepTimerMinutes = MutableStateFlow<Int?>(null)
    val sleepTimerMinutes: StateFlow<Int?> = _sleepTimerMinutes.asStateFlow()

    /** Live countdown for the player badge, null when no timer. */
    private val _sleepRemainingMs = MutableStateFlow<Long?>(null)
    val sleepRemainingMs: StateFlow<Long?> = _sleepRemainingMs.asStateFlow()

    /** Sleep at the end of the current track instead of a duration. */
    private val _sleepEndOfTrack = MutableStateFlow(false)
    val sleepEndOfTrack: StateFlow<Boolean> = _sleepEndOfTrack.asStateFlow()
    private var sleepTimerJob: Job? = null

    /**
     * Service-side repeat counter state, observed from the
     * controller. The service counts from player transitions, so
     * this stays correct screen-locked / backgrounded / in the car;
     * the UI never counts plays from position updates any more.
     */
    val repeatState: StateFlow<com.offerpk.musicdownloader.playback.RepeatCounterState> =
        controller.repeatState

    private val _repeatBadge = MutableStateFlow("Repeat: Off")
    val repeatBadge: StateFlow<String> = _repeatBadge.asStateFlow()

    init {
        controller.connect()
        viewModelScope.launch {
            controller.repeatState.collect { _repeatBadge.value = it.badge }
        }
    }

    override fun onCleared() {
        sleepTimerJob?.cancel()
        controller.disconnect()
        super.onCleared()
    }

    /** One tap: the whole library, favourites first, playing forever. */
    fun playAll(songs: List<Song>) {
        if (songs.isEmpty()) return
        // Strict category isolation: queue only the first track's
        // section (Songs/Naat/Qawwali never mix, even on shuffle
        // or car Next).
        val section = songs.filter { it.category == songs.first().category }
        controller.playQueue(lazyQueue(section))
        applyModes()
    }

    /** Play a given list (e.g. one custom library), repeating. */
    fun playSongs(songs: List<Song>) {
        if (songs.isEmpty()) return
        controller.playQueue(if (_shuffleEnabled.value) songs.shuffled() else songs)
        applyModes()
    }

    /** Tap a song: it plays first, then the rest of the lazy queue. */
    fun playSong(song: Song, allSongs: List<Song>) {
        val section = allSongs.filter { it.category == song.category }
            .ifEmpty { listOf(song) }
        controller.playQueue(lazyQueue(section, startSong = song))
        applyModes()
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

    /** Music playback speed from the Equalizer screen. */
    fun setSpeed(speed: Float) = controller.setPlaybackSpeed(speed)

    /** Re-apply saved equalizer/bass settings in the service. */
    fun applyEqualizer() = controller.applyEqualizer()

    /** Resume the saved song + position (auto-resume / already-connected car). */
    fun resumeLast(songs: List<Song>, lastSongId: Long, lastPositionMs: Long) {
        if (songs.isEmpty() || lastSongId == -1L) return
        val queue = lazyQueue(songs)
        val foundIndex = queue.indexOfFirst { it.id == lastSongId }
        // The saved song may have been deleted since: then start the
        // first song from the beginning — the old position belongs to
        // the deleted song, not to whatever now sits at index 0.
        val index = if (foundIndex >= 0) foundIndex else 0
        val positionMs = if (foundIndex >= 0) lastPositionMs else 0L
        controller.playQueue(queue, startIndex = index, startPositionMs = positionMs)
        applyModes()
    }

    /**
     * Set N-times repeat for the current track, counted in
     * PlaybackService: target 0 off, -1 infinite, N exactly N plays
     * in total. The current repeat mode is the fallback the service
     * restores during the final counted play. With nothing playing
     * the target stays pending in the service and the next local
     * track adopts it.
     */
    fun setRepeatTarget(target: Int) {
        controller.setRepeatTarget(target, _repeatMode.value)
    }

    fun playNext(song: Song) = controller.playNext(song)
    fun addToQueue(song: Song) = controller.addToQueue(song)
    fun moveQueueItem(from: Int, to: Int) = controller.moveQueueItem(from, to)
    fun removeQueueItem(index: Int) = controller.removeQueueItem(index)
    fun clearUpcoming() = controller.clearUpcoming()
    fun jumpToQueueIndex(index: Int) = controller.jumpToQueueIndex(index)

    fun togglePlayPause() = controller.togglePlayPause()
    fun next() = controller.next()
    fun previous() = controller.previous()
    fun seekTo(positionMs: Long) = controller.seekTo(positionMs)

    /** Cycle repeat: off -> all -> one -> off. */
    fun cycleRepeatMode() {
        _repeatMode.value = when (_repeatMode.value) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        _repeatAll.value = _repeatMode.value != Player.REPEAT_MODE_OFF
        if (controller.repeatState.value.isActive) {
            // A count is running in the service: this changes only
            // the fallback it restores for the final counted play,
            // never repeat-one underneath the counter.
            controller.setRepeatFallback(_repeatMode.value)
        } else {
            controller.setRepeatMode(_repeatMode.value)
        }
    }

    /** The repeat button: now cycles off / all / one. */
    fun toggleRepeatAll() = cycleRepeatMode()

    /**
     * Turn shuffle on or off. If a queue is playing, it is rebuilt
     * around the current song (same song, same position): the songs
     * still to come are shuffled, or put in title order when shuffle
     * goes off — the library's original order is not kept in the
     * queue, so title order is the predictable one.
     */
    fun toggleShuffle() {
        _shuffleEnabled.value = !_shuffleEnabled.value
        val current = controller.currentSong.value ?: return
        val upcoming = controller.queue.value.filter { it.id != current.id }
        if (upcoming.isEmpty()) return
        val reordered = if (_shuffleEnabled.value) {
            upcoming.shuffled()
        } else {
            upcoming.sortedBy { it.title.lowercase() }
        }
        val wasPlaying = controller.isPlaying.value
        controller.playQueue(
            listOf(current) + reordered,
            startIndex = 0,
            startPositionMs = controller.positionMs.value,
        )
        applyModes()
        // Rebuilding the queue starts playback — stay paused if we were.
        if (!wasPlaying) controller.pause()
    }

    /**
     * Start (or, with null, cancel) the sleep timer. When it runs
     * out, playback pauses. The timer lives in this ViewModel, so
     * it ends if the app process is killed.
     */
    fun setSleepTimer(minutes: Int?) {
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepEndOfTrack.value = false
        controller.setVolume(1f)
        _sleepTimerMinutes.value = minutes?.takeIf { it > 0 }
        _sleepRemainingMs.value = _sleepTimerMinutes.value?.let { it * 60_000L }
        val length = _sleepTimerMinutes.value ?: return
        sleepTimerJob = viewModelScope.launch {
            var remaining = length * 60_000L
            while (remaining > 0) {
                delay(500L)
                remaining -= 500L
                _sleepRemainingMs.value = remaining.coerceAtLeast(0L)
                // Smooth fade over the last 3 seconds.
                if (remaining in 1..3_000L) {
                    controller.setVolume(remaining / 3_000f)
                }
            }
            controller.pause()
            controller.setVolume(1f)
            _sleepTimerMinutes.value = null
            _sleepRemainingMs.value = null
        }
    }

    /** Pause (with the same fade) when the current track ends. */
    fun setSleepEndOfTrack() {
        sleepTimerJob?.cancel()
        _sleepTimerMinutes.value = null
        _sleepEndOfTrack.value = true
        val startSongId = controller.currentSong.value?.id
        sleepTimerJob = viewModelScope.launch {
            while (true) {
                delay(500L)
                val duration = controller.durationMs.value
                val position = controller.positionMs.value
                if (duration > 0) {
                    _sleepRemainingMs.value = (duration - position).coerceAtLeast(0L)
                    val left = duration - position
                    if (left in 1..3_000L) controller.setVolume(left / 3_000f)
                }
                if (controller.currentSong.value?.id != startSongId) break
            }
            controller.pause()
            controller.setVolume(1f)
            _sleepEndOfTrack.value = false
            _sleepRemainingMs.value = null
        }
    }

    fun cancelSleepTimer() = setSleepTimer(null)

    /** Push the current repeat/shuffle choices to the player. */
    private fun applyModes() {
        // While the service is counting repeats it owns the repeat
        // mode (repeat-one until the final play, then the fallback);
        // pushing the UI mode here would break the exact count. A
        // new queue cancels or adopts the count in the service,
        // which restores the fallback itself when it cancels.
        if (!controller.repeatState.value.isActive) {
            controller.setRepeatMode(_repeatMode.value)
        }
        // The queue itself carries the shuffle (see lazyQueue), so
        // the player's own shuffle order stays off — otherwise the
        // up-next list would not match what actually plays.
        controller.setShuffleEnabled(false)
    }

    /**
     * The lazy queue, honouring the shuffle switch: shuffled when
     * on; favourites first in library order when off.
     */
    private fun lazyQueue(songs: List<Song>, startSong: Song? = null): List<Song> {
        if (_shuffleEnabled.value) return buildLazyQueue(songs, startSong)
        val favourites = songs.filter { it.isFavourite && it.id != startSong?.id }
        val rest = songs.filter { !it.isFavourite && it.id != startSong?.id }
        return (startSong?.let { listOf(it) } ?: emptyList()) + favourites + rest
    }
}
