package com.offerpk.musicdownloader.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.Player
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.AbLoop
import com.offerpk.musicdownloader.data.AbLoopAction
import com.offerpk.musicdownloader.data.BookmarkKind
import com.offerpk.musicdownloader.data.BookmarkPolicy
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.TrackBookmark
import com.offerpk.musicdownloader.playback.PlaybackRestorePlan
import com.offerpk.musicdownloader.playback.PlaybackRestoreStatus
import com.offerpk.musicdownloader.playback.PlaybackSessionPolicy
import com.offerpk.musicdownloader.playback.PlayerController
import com.offerpk.musicdownloader.playback.QueueHistoryEntry
import com.offerpk.musicdownloader.playback.QueueHistoryPolicy
import com.offerpk.musicdownloader.playback.QueueHistorySummary
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioNowPlaying
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.playback.SleepEndOfTrackPolicy
import com.offerpk.musicdownloader.playback.SleepFade
import com.offerpk.musicdownloader.playback.buildDefaultSectionQueue
import com.offerpk.musicdownloader.playback.buildIntentionalListQueue
import com.offerpk.musicdownloader.playback.buildLazyQueue
import com.offerpk.musicdownloader.playback.buildOrderedSectionQueue
import com.offerpk.musicdownloader.playback.sectionSongs
import com.offerpk.musicdownloader.playback.seededShuffle
import com.offerpk.musicdownloader.playback.smartShuffle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What a persisted sleep timer means on restart (v4.34). */
internal sealed interface SleepTimerRestoreDecision {
    /** Deadline still ahead: re-arm for [remainingMs]. */
    data class Rearm(
        val remainingMs: Long,
        val totalMs: Long,
        /** Combined finish-track flag (v4.38). */
        val finishTrack: Boolean = false,
    ) : SleepTimerRestoreDecision

    /** Expired or corrupt: clear silently, never pause. */
    data object Clear : SleepTimerRestoreDecision

    /** Nothing was persisted. */
    data object None : SleepTimerRestoreDecision
}

/**
 * Pure sleep-timer extend/persistence decisions (v4.34),
 * extending [SleepTimerPolicy] from the playback layer:
 * extend is remaining + minutes capped at 1440 minutes,
 * persistence is a wall-clock deadline plus its total, a
 * restart re-arms only while the deadline is still ahead,
 * an expired timer clears silently and never pauses new
 * playback, and a clock jump can never stretch the
 * remainder past the total it was armed with.
 */
internal fun SleepTimerPolicy.totalMsForMinutes(
    minutes: Int,
): Long? = minutes.takeIf { it in 1..1440 }?.times(60_000L)

/** Remaining after extending, or null when not extendable. */
internal fun SleepTimerPolicy.extendedRemainingMs(
    remainingMs: Long,
    addMinutes: Int,
): Long? {
    if (remainingMs <= 0L || addMinutes <= 0) return null
    val capMs = 1440L * 60_000L
    if (remainingMs >= capMs) return null
    return (remainingMs + addMinutes * 60_000L)
        .coerceAtMost(capMs)
}

/** Wall-clock deadline for a timer of [totalMs] from [nowMs]. */
internal fun SleepTimerPolicy.deadlineMs(
    nowMs: Long,
    totalMs: Long,
): Long = nowMs + totalMs.coerceIn(0L, 1440L * 60_000L)

/** Whole minutes to show for [remainingMs] (ceil, capped). */
internal fun SleepTimerPolicy.minutesForRemaining(
    remainingMs: Long,
): Int = ((remainingMs.coerceAtLeast(0L) + 59_999L) / 60_000L)
    .toInt().coerceIn(1, 1440)

/** Restart decision for a persisted deadline + total. */
internal fun SleepTimerPolicy.restoreDecision(
    deadlineMs: Long,
    totalMs: Long,
    nowMs: Long,
    finishTrack: Boolean = false,
): SleepTimerRestoreDecision {
    if (deadlineMs <= 0L && totalMs <= 0L) {
        // An orphaned finish-track flag with no timer
        // (v4.38) clears too, never lingers to combine
        // with some later unrelated timer.
        return if (finishTrack) {
            SleepTimerRestoreDecision.Clear
        } else {
            SleepTimerRestoreDecision.None
        }
    }
    val capMs = 1440L * 60_000L
    if (deadlineMs <= 0L || totalMs <= 0L || totalMs > capMs) {
        return SleepTimerRestoreDecision.Clear
    }
    val remainingMs = deadlineMs - nowMs
    if (remainingMs <= 0L) {
        // Expired while the process was gone: clear
        // silently. Playback started since must never be
        // paused by a timer whose moment already passed.
        return SleepTimerRestoreDecision.Clear
    }
    // Clock-jump guard: the remainder never exceeds the
    // total the timer was armed/extended with.
    return SleepTimerRestoreDecision.Rearm(
        remainingMs = remainingMs.coerceAtMost(totalMs),
        totalMs = totalMs,
        finishTrack = finishTrack,
    )
}

/**
 * Countdown as mm:ss for the mini-player pill / radio card
 * (ceil seconds, so 59.5s left still reads 01:00; minutes
 * may exceed 59 for a long timer).
 */
internal fun SleepTimerPolicy.formatMmSs(
    remainingMs: Long,
): String {
    val totalSeconds =
        (remainingMs.coerceAtLeast(0L) + 999L) / 1000L
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return "%02d:%02d".format(minutes, seconds)
}

/**
 * Combined sleep decisions (v4.38): a duration timer
 * and finish-current-track together. Duration alone
 * and end-of-track alone behave exactly as before;
 * combined, expiry hands over to the end-of-track
 * watcher ONLY for a library track — radio, podcast
 * and preview have no track end to finish, so they
 * pause at expiry exactly like a plain duration.
 */
internal object SleepCombinedPolicy {

    enum class ExpiryAction {
        /** Pause now (plain duration, or a stream). */
        PAUSE,

        /** Let this library track finish, then pause. */
        HAND_TO_END_OF_TRACK,
    }

    fun expiryAction(
        finishTrack: Boolean,
        hasLibraryTrack: Boolean,
    ): ExpiryAction =
        if (finishTrack && hasLibraryTrack) {
            ExpiryAction.HAND_TO_END_OF_TRACK
        } else {
            ExpiryAction.PAUSE
        }

    /**
     * Extending needs a running duration. The
     * end-of-track watcher alone has no remainder to
     * extend; combined (duration running, finish flag
     * armed, watcher not yet handed over) extends the
     * duration and keeps the flag.
     */
    fun extendAllowed(
        hasDuration: Boolean,
        endOfTrackWatcherActive: Boolean,
    ): Boolean = hasDuration && !endOfTrackWatcherActive

    enum class ToggleAction {
        /** Duration running: flip the combined flag. */
        SET_COMBINED_FLAG,

        /** Nothing running, turning on: end-of-track alone. */
        ARM_END_OF_TRACK_ALONE,

        /** Watcher alone running, turning off: cancel. */
        CANCEL_END_OF_TRACK_ALONE,

        /** Nothing to change. */
        NONE,
    }

    fun toggleAction(
        hasDuration: Boolean,
        endOfTrackWatcherActive: Boolean,
        enabled: Boolean,
    ): ToggleAction = when {
        hasDuration -> ToggleAction.SET_COMBINED_FLAG
        endOfTrackWatcherActive && !enabled ->
            ToggleAction.CANCEL_END_OF_TRACK_ALONE
        !endOfTrackWatcherActive && enabled ->
            ToggleAction.ARM_END_OF_TRACK_ALONE
        else -> ToggleAction.NONE
    }

    /**
     * Fade during the duration phase only when expiry
     * will really pause. Combined over a library track
     * keeps full volume until the track's own end
     * fade; over a stream the expiry fade still runs.
     */
    fun fadeDuringDuration(
        finishTrack: Boolean,
        hasLibraryTrack: Boolean,
    ): Boolean = expiryAction(finishTrack, hasLibraryTrack) ==
        ExpiryAction.PAUSE
}

/**
 * Playback actions for the UI. The queue is the lazy queue: favourites
 * first (shuffled), then the rest (shuffled), repeating forever — the
 * user never has to pick the next song. With shuffle turned off the
 * same favourites-first queue is built in the library's own order.
 */
class PlayerViewModel(
    app: MusicApp,
    private val ioDispatcher: CoroutineDispatcher =
        Dispatchers.IO,
) : ViewModel() {
    private val appRef = app
    private val settings = app.settings
    private val repository = app.repository
    private val controller = PlayerController(app.applicationContext, app.repository)

    val isConnected: StateFlow<Boolean> = controller.isConnected
    val isPlaying: StateFlow<Boolean> = controller.isPlaying

    /** Raw player state, read-only (diagnostics, v3.76). */
    val playbackState: StateFlow<Int> = controller.playbackState
    val positionMs: StateFlow<Long> = controller.positionMs

    /** Current playback speed (1f = normal), for lyrics timing. */
    val playbackSpeed: StateFlow<Float> = controller.playbackSpeed
    val durationMs: StateFlow<Long> = controller.durationMs
    val queue: StateFlow<List<Song>> = controller.queue

    /**
     * True while the shown queue is syncing from the live
     * player timeline (v3.76) — connect, or an external
     * controller edited the queue. Now Playing shows its
     * Up Next progress line from this.
     */
    val queueUpdating: StateFlow<Boolean> = controller.queueUpdating

    /**
     * Recently played queues (v2.88), newest first, summarised
     * against the library as it is now. Refreshed when the Now
     * Playing screen opens and after a restore/clear.
     */
    private val _queueHistory =
        MutableStateFlow<List<QueueHistorySummary>>(emptyList())
    val queueHistory: StateFlow<List<QueueHistorySummary>> =
        _queueHistory.asStateFlow()
    val currentIndex: StateFlow<Int> = controller.currentIndex
    val currentSong: StateFlow<Song?> = controller.currentSong

    /** The preview playing right now, or null when nothing is previewing. */
    val preview: StateFlow<PreviewTrack?> = controller.preview

    /** The podcast streaming right now, or null when none is. */
    val podcast: StateFlow<PreviewTrack?> = controller.podcast

    /** Live radio station playing right now (v3.58), or null. */
    val radio: StateFlow<RadioStation?> = controller.radio

    /**
     * ICY now-playing title for the live station (v4.34),
     * mediaId-bound and display-only, or null.
     */
    val radioNowPlaying: StateFlow<RadioNowPlaying?> =
        controller.radioNowPlaying

    /**
     * Recently played radio stations (v4.34), newest first,
     * capped and deduped by [RadioBrowser.recordRecent].
     * Phone-only convenience: never in backup/restore, and
     * the section is plainly "Recent" — a station here is
     * never labelled Naat/Qawwali or any library category.
     */
    private val _radioRecent = MutableStateFlow(
        RadioBrowser.decodeRecent(settings.radioRecentRaw),
    )
    val radioRecent: StateFlow<List<RadioStation>> =
        _radioRecent.asStateFlow()

    fun playRadio(station: RadioStation) {
        // Record first (move-to-front, cap trimmed before
        // encode), then play: the Recent section is truthful
        // even if this station turns out to be off.
        val next = RadioBrowser.recordRecent(
            _radioRecent.value, station,
        )
        _radioRecent.value = next
        settings.radioRecentRaw = RadioBrowser.encodeRecent(next)
        controller.playRadio(station)
    }

    fun stopRadio() = controller.stopRadio()

    /** Plays a local preview file (Remix Lab 15s preview, v3.58). */
    fun playPreviewFile(file: java.io.File, title: String) {
        controller.playPreview(
            PreviewTrack(
                videoId = "remix-preview",
                title = title,
                artist = "",
                thumbnailUrl = null,
                durationSec = 15,
                streamUrl = android.net.Uri.fromFile(file).toString(),
            ),
        )
    }

    /** The last player error, or null (see PlayerController). */
    val playerError: StateFlow<androidx.media3.common.PlaybackException?> =
        controller.playerError

    /**
     * Repeat mode: [Player.REPEAT_MODE_OFF], [Player.REPEAT_MODE_ALL]
     * or [Player.REPEAT_MODE_ONE]. Remembered across process death
     * (v2.57); repeat-all until the user first changes it.
     */
    private val _repeatMode =
        MutableStateFlow(settings.playbackRepeatMode)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    /** True whenever repeat is on (all or one) — kept for older UI. */
    private val _repeatAll = MutableStateFlow(
        settings.playbackRepeatMode != Player.REPEAT_MODE_OFF,
    )
    val repeatAll: StateFlow<Boolean> = _repeatAll.asStateFlow()

    /**
     * Shuffle on (the lazy queue) or off (library order).
     * Remembered across process death (v2.57); on until changed.
     */
    private val _shuffleEnabled =
        MutableStateFlow(settings.shuffleEnabled)
    val shuffleEnabled: StateFlow<Boolean> = _shuffleEnabled.asStateFlow()

    /**
     * Original order of the playing queue (v3.72): captured
     * when a shuffled queue is built, when shuffle is
     * switched on over a playing queue, and as the exact
     * order of a planned/restored queue. Switching shuffle
     * off restores the upcoming tracks to this order
     * instead of sorting them by title. In-memory only —
     * it holds queue ids for this process, never leaves
     * the device, and a stale baseline is refused by
     * [com.offerpk.musicdownloader.playback
     * .ShuffleOffRestorationPolicy] rather than applied
     * to a queue it was not captured from.
     */
    private var shuffleBaseline:
        com.offerpk.musicdownloader.playback.ShuffleBaseline? =
        null

    private fun captureShuffleBaseline(queue: List<Song>) {
        shuffleBaseline = com.offerpk.musicdownloader.playback
            .ShuffleOffRestorationPolicy.capture(queue)
    }

    /**
     * 8D Bass player toggle (v3.67). Saved in settings (and
     * backups); the service ramps it click-free on both the
     * main and crossfade players, no restart, file untouched.
     */
    private val _surround8dEnabled =
        MutableStateFlow(settings.surround8dEnabled)
    val surround8dEnabled: StateFlow<Boolean> =
        _surround8dEnabled.asStateFlow()

    /** Turn 8D Bass on/off; applies to the playing song at once. */
    fun setSurround8d(enabled: Boolean) {
        settings.surround8dEnabled = enabled
        _surround8dEnabled.value = enabled
        controller.applySurround8d()
    }

    /**
     * Re-read the saved toggle (it can also change from a
     * song-row Audio FX dialog, which has no view model), so
     * the Now Playing chip never shows a stale state.
     */
    fun refreshSurround8d() {
        _surround8dEnabled.value = settings.surround8dEnabled
    }

    /**
     * True while an Auto-DJ mix is the playing queue (v3.60),
     * derived from the live queue tag only (v3.71): starting
     * any normal queue, a queue-edit exit, a service-started
     * Bluetooth/resumption queue or a restore all flip it by
     * the items really playing — no remembered flag can claim
     * a DJ that ended or hide one that is running. The saved
     * transition/shuffle settings are never touched by the
     * DJ, so they come back by themselves.
     */
    val autoDjActive: StateFlow<Boolean> = controller.queueTag
        .map { tag ->
            com.offerpk.musicdownloader.playback
                .LiveQueueTagPolicy.autoDjActiveForTag(tag)
        }
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            com.offerpk.musicdownloader.playback
                .LiveQueueTagPolicy
                .autoDjActiveForTag(controller.queueTag.value),
        )

    /** Live Auto-DJ/Arc queue tag, derived from live items. */
    val queueTag: StateFlow<String?> = controller.queueTag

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

    /**
     * Combined sleep (v4.38): a duration timer is
     * running AND, when it expires, the current
     * library track finishes before pausing. False
     * for a plain duration and for end-of-track alone
     * (that is [sleepEndOfTrack]); persisted with the
     * deadline so a restart re-arms the combination.
     */
    private val _sleepFinishTrack = MutableStateFlow(false)
    val sleepFinishTrack: StateFlow<Boolean> =
        _sleepFinishTrack.asStateFlow()
    private var sleepTimerJob: Job? = null

    // Sleep-fade base volume lives in PlaybackService
    // (v4.41), where the duck state lives: this
    // ViewModel sends only the fade factor and the
    // service captures the unducked base and writes
    // base x sleep x duck, so cancelling, extending or
    // finishing restores exactly the listening level
    // even when a prompt ducked the music mid-fade.

    /**
     * Last sleep-armed state told to the service (v2.70), so the
     * crossfade engine there never fights the sleep fade or
     * advances past an end-of-track stop. Null = not told yet.
     */
    private var sleepArmedNotified: Boolean? = null

    private fun notifySleepArmed(armed: Boolean) {
        if (sleepArmedNotified == armed) return
        sleepArmedNotified = armed
        controller.setSleepTimerArmed(armed)
    }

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

    /**
     * Bookmarks/chapters/notes of the track playing now (v2.79),
     * live from the database. Empty when nothing local is playing —
     * previews/podcasts have no library row to pin marks to.
     */
    private val _bookmarks =
        MutableStateFlow<List<TrackBookmark>>(emptyList())
    val bookmarks: StateFlow<List<TrackBookmark>> =
        _bookmarks.asStateFlow()
    private var bookmarksJob: Job? = null

    /** Armed A-B loop for the current track, or null. */
    private val _abLoop = MutableStateFlow<AbLoop?>(null)
    val abLoop: StateFlow<AbLoop?> = _abLoop.asStateFlow()

    /** A point chosen, waiting for B, or null. */
    private val _pendingLoopStartMs = MutableStateFlow<Long?>(null)
    val pendingLoopStartMs: StateFlow<Long?> =
        _pendingLoopStartMs.asStateFlow()

    /** Previous position tick, so the loop only restarts on a real
     * crossing of B from inside the segment (see BookmarkPolicy). */
    private var lastLoopPositionMs = 0L
    private var pendingLoopSong: Pair<Long, String>? = null

    init {
        controller.connect()
        // Re-arm a persisted duration sleep timer only while
        // its wall-clock deadline is still ahead (v4.34);
        // an expired one clears silently and never pauses
        // playback started since. End-of-track sleep is
        // never persisted, so it never re-arms here.
        restorePersistedSleepTimer()
        viewModelScope.launch {
            controller.repeatState.collect { _repeatBadge.value = it.badge }
        }
        // Radio heal Recent truth (v4.42): a service-side
        // heal rewrites the stored Recent URL and then
        // publishes the healed extra, which lands here
        // as a radio change. Re-read Recent from storage
        // on every radio emission so the Recent section
        // shows the live URL, never the dead one this
        // heal already spent its one attempt on. Read
        // only — playRadio stays the one writer here.
        viewModelScope.launch {
            controller.radio.collect {
                val stored = RadioBrowser.decodeRecent(
                    settings.radioRecentRaw,
                )
                if (stored != _radioRecent.value) {
                    _radioRecent.value = stored
                }
            }
        }
        // Follow the playing track's bookmarks; a track change also
        // drops any A-B loop, so a loop can never seek inside a
        // different track or section.
        viewModelScope.launch {
            controller.currentSong.collect { song ->
                bookmarksJob?.cancel()
                _bookmarks.value = emptyList()
                val loop = _abLoop.value
                if (loop != null &&
                    (song == null || !loop.isFor(song.id, song.category))
                ) {
                    _abLoop.value = null
                }
                // v4.02: pending A belongs to its track too;
                // Set A clears the armed loop, so the old guard
                // let A survive into the next track.
                val pendingFor = pendingLoopSong
                if (pendingFor != null &&
                    (song == null ||
                        pendingFor.first != song.id ||
                        pendingFor.second != song.category)
                ) {
                    _pendingLoopStartMs.value = null
                    pendingLoopSong = null
                }
                if (song != null) {
                    bookmarksJob = viewModelScope.launch {
                        appRef.bookmarkRepository
                            .observeForSong(song.id)
                            .collect { _bookmarks.value = it }
                    }
                }
            }
        }
        // A-B loop watcher: on crossing B from inside the segment,
        // seek back to A of the SAME track. Nothing here queues,
        // skips or touches another section.
        viewModelScope.launch {
            controller.positionMs.collect { position ->
                val song = controller.currentSong.value
                when (
                    BookmarkPolicy.loopAction(
                        loop = _abLoop.value,
                        songId = song?.id,
                        category = song?.category,
                        previousPositionMs = lastLoopPositionMs,
                        positionMs = position,
                    )
                ) {
                    AbLoopAction.RESTART ->
                        _abLoop.value?.let { controller.seekTo(it.startMs) }
                    AbLoopAction.CLEAR -> {
                        _abLoop.value = null
                        _pendingLoopStartMs.value = null
                    }
                    AbLoopAction.NONE -> Unit
                }
                lastLoopPositionMs = position
            }
        }
    }

    override fun onCleared() {
        sleepTimerJob?.cancel()
        // Persisted deadline deliberately kept (v4.34): the
        // next ViewModel/process re-arms it if still ahead,
        // or clears it silently if it expired meanwhile.
        // Never leave the service faded if this screen goes away
        // mid-fade: put the listening volume back first.
        resetSleepFade()
        notifySleepArmed(false)
        controller.disconnect()
        super.onCleared()
    }

    /**
     * Play All for the list on screen. The caller passes exactly
     * what is shown — one section, optionally its favourites and/or
     * the current library search — so Play All can never start a
     * different section than the one the user is looking at (the
     * old code queued the whole library scoped to whichever track
     * happened to be first). The lazy-queue builder additionally
     * drops any other category, defence in depth.
     */
    fun playAll(songs: List<Song>) {
        if (songs.isEmpty()) return
        // Plain queue: the live tag clears on load, so the
        // derived Auto-DJ active state turns off by itself.
        // Shuffle-off baseline (v3.72): the ordered build of
        // the same list, so toggling shuffle off returns to
        // favourites-first library order, not title order.
        val baseline = if (_shuffleEnabled.value) {
            buildOrderedSectionQueue(songs)
        } else {
            null
        }
        if (controller.playQueue(lazyQueue(songs))) {
            if (baseline != null) {
                captureShuffleBaseline(baseline)
            } else {
                shuffleBaseline = null
            }
        }
        applyModes()
    }

    /**
     * Play an intentional list exactly as assembled — one custom
     * library (playlist). Mixed categories are kept on purpose:
     * the user put those tracks together. Section playback must
     * use [playAll] / [playSong] instead, never this.
     */
    fun playSongs(songs: List<Song>) {
        if (songs.isEmpty()) return
        // Intentional mixed playlist: preserved exactly,
        // categories and all (v3.70 boundary never
        // re-sorts the user's own list). Its own list order
        // is the shuffle-off baseline (v3.72).
        val baseline = if (_shuffleEnabled.value) {
            buildIntentionalListQueue(songs, shuffle = false)
        } else {
            null
        }
        val started = controller.playQueue(
            buildIntentionalListQueue(
                songs, shuffle = _shuffleEnabled.value,
                smartShuffleEnabled = settings.smartShuffleEnabled,
                seed = settings.smartShuffleSeedOrNull,
            ),
        )
        if (started) {
            if (baseline != null) {
                captureShuffleBaseline(baseline)
            } else {
                shuffleBaseline = null
            }
        }
        applyModes()
    }

    /**
     * Tap a song inside an intentional list (custom library, or
     * the section favourites list): that track first, then the
     * rest of that same list — not the whole section, and not a
     * category-filtered subset of the playlist.
     */
    fun playFromIntentionalList(song: Song, songs: List<Song>) {
        if (songs.isEmpty()) return
        val baseline = if (_shuffleEnabled.value) {
            buildIntentionalListQueue(
                songs, startSong = song, shuffle = false,
            )
        } else {
            null
        }
        val started = controller.playQueue(
            buildIntentionalListQueue(
                songs, startSong = song,
                shuffle = _shuffleEnabled.value,
                smartShuffleEnabled = settings.smartShuffleEnabled,
                seed = settings.smartShuffleSeedOrNull,
            ),
        )
        if (started) {
            if (baseline != null) {
                captureShuffleBaseline(baseline)
            } else {
                shuffleBaseline = null
            }
        }
        applyModes()
    }

    /**
     * Car Mode exact order (v3.75): the shown list plays
     * exactly as shown, tapped track first. The shuffle
     * setting itself is untouched — it simply does not
     * reorder a queue the driver is looking at. Tapping
     * the current track toggles play/pause instead of
     * restarting it.
     */
    fun playExactOrder(song: Song, songs: List<Song>) {
        if (songs.isEmpty()) return
        if (currentSong.value?.id == song.id &&
            queue.value.isNotEmpty()
        ) {
            togglePlayPause()
            return
        }
        val ordered = buildIntentionalListQueue(
            songs, startSong = song, shuffle = false,
        )
        if (controller.playQueue(ordered)) {
            shuffleBaseline = null
        }
        applyModes()
    }

    /**
     * Tap a song in a section (library All tab, library search,
     * Search/Discover downloaded track, download finished): it
     * plays first, then the rest of its own section's lazy queue.
     * Other sections never enter, whatever list was handed over.
     */
    fun playSong(song: Song, allSongs: List<Song>) {
        val section = sectionSongs(allSongs, song.category)
            .ifEmpty { listOf(song) }
        val baseline = if (_shuffleEnabled.value) {
            buildOrderedSectionQueue(section, startSong = song)
        } else {
            null
        }
        if (controller.playQueue(
                lazyQueue(section, startSong = song),
            )
        ) {
            if (baseline != null) {
                captureShuffleBaseline(baseline)
            } else {
                shuffleBaseline = null
            }
        }
        applyModes()
    }

    /**
     * Play a planned Auto-DJ mix exactly in planned order
     * (v3.60). The queue items carry the DJ session tag, so the
     * service crossfades this queue at [crossfadeSeconds]
     * (3/5/8) while the saved transition setting stays as the
     * user left it. Shuffle never reorders a planned mix.
     */
    /**
     * Play a Mini Radio Arc / AI queue exactly in the given
     * order (v3.69 Pure Flow): shuffle never reorders it,
     * one category only (defence in depth), and the queue
     * carries the arc tag so hand-overs crossfade 3s in
     * Songs — inside Naat/Qawwali only when the user's own
     * crossfade setting allows overlap. The saved shuffle
     * and transition settings are never rewritten.
     */
    fun playAiQueue(
        songs: List<Song>,
        category: com.offerpk.musicdownloader.data
            .ContentCategory? = null,
    ): Boolean {
        val exact = exactCategoryQueue(songs, category)
            ?: return false
        val started = controller.playQueue(
            exact,
            queueSource = com.offerpk.musicdownloader.playback
                .TaggedCrossfadePolicy.arcTag(),
        )
        if (started) {
            // Exact planned order is the shuffle-off
            // baseline (v3.72).
            captureShuffleBaseline(exact)
            applyModes()
        }
        return started
    }

    /** Cold-start artist run per category (v3.73). */
    fun autoDjHistory() = appRef.autoDjHistory.load()

    fun playAutoDj(
        songs: List<Song>,
        crossfadeSeconds: Int,
        category: com.offerpk.musicdownloader.data
            .ContentCategory? = null,
    ): Boolean {
        val exact = exactCategoryQueue(songs, category)
            ?: return false
        val started = controller.playQueue(
            exact,
            queueSource = com.offerpk.musicdownloader.playback
                .AutoDjPolicy.queueTag(crossfadeSeconds),
        )
        // Active only on success (v3.70, derived v3.71): a
        // refused or unplayable mix loads no tag, so the
        // derived state never claims the DJ is running.
        if (started) {
            captureShuffleBaseline(exact)
            applyModes()
        }
        return started
    }

    /**
     * Exact one-category queue (v3.70 Boundary): every
     * song must strict-parse to the same category (the
     * named one when given), duplicates by id collapse
     * keeping order, and a mixed or unknown-category list
     * is refused whole — never silently filtered into a
     * different queue than the caller planned.
     */
    private fun exactCategoryQueue(
        songs: List<Song>,
        category: com.offerpk.musicdownloader.data
            .ContentCategory?,
    ): List<Song>? {
        return com.offerpk.musicdownloader.playback
            .CategoryBoundaryValidator
            .exactQueue(songs, category)
    }

    /**
     * One-tap Auto-DJ (Queue / Car Mode, v3.60): plan from
     * [pool] with the remembered mode + crossfade. The planner
     * keeps one category even if the pool was mixed, and the
     * current track seeds Match Current Song.
     */
    private var autoDjPlanJob: Job? = null

    fun startAutoDjFromPool(pool: List<Song>) {
        if (autoDjPlanJob?.isActive == true) return
        // Planning on Default (v3.73): diversity/order math
        // over a whole pool stays off the UI thread; only
        // starting the exact planned queue returns to Main.
        autoDjPlanJob = viewModelScope.launch {
            val planned = withContext(Dispatchers.Default) {
                val strictPool = pool.filter {
                    com.offerpk.musicdownloader.data
                        .ContentCategory
                        .parseStrict(it.category) != null
                }
                if (strictPool.isEmpty()) {
                    null
                } else {
                    val categories = strictPool.map {
                        com.offerpk.musicdownloader.data
                            .ContentCategory
                            .parseStrict(it.category)!!
                    }.distinct()
                    val source = if (categories.size == 1) {
                        when (categories.first()) {
                            com.offerpk.musicdownloader.data
                                .ContentCategory.SONGS ->
                                com.offerpk.musicdownloader
                                    .playback.AutoDjSource.SONGS
                            com.offerpk.musicdownloader.data
                                .ContentCategory.NAAT ->
                                com.offerpk.musicdownloader
                                    .playback.AutoDjSource.NAAT
                            com.offerpk.musicdownloader.data
                                .ContentCategory.QAWWALI ->
                                com.offerpk.musicdownloader
                                    .playback.AutoDjSource.QAWWALI
                        }
                    } else {
                        com.offerpk.musicdownloader.playback
                            .AutoDjSource.PLAYLIST
                    }
                    val recordEvents = runCatching {
                        com.offerpk.musicdownloader.ai
                            .AiRecordStore(appRef).load()
                    }.getOrDefault(emptyList())
                    val plan = com.offerpk.musicdownloader
                        .playback.AutoDjPolicy.plan(
                            pool = strictPool.mapNotNull {
                                it.toAutoDjTrack(
                                    recordEvents = recordEvents,
                                )
                            },
                            source = source,
                            mode = settings.autoDjMode,
                            seedId = currentSong.value?.id,
                            history = appRef.autoDjHistory.load(),
                        )
                    val byId = strictPool.associateBy { it.id }
                    plan.tracks.mapNotNull { byId[it.id] } to
                        plan.category
                }
            } ?: return@launch
            playAutoDj(
                planned.first,
                settings.autoDjCrossfadeSeconds,
                category = planned.second,
            )
        }
    }

    /**
     * Stop Auto-DJ: the same queue keeps playing from the same
     * track and position, rebuilt without the DJ tag, so the
     * user's saved transition setting rules again at once.
     * Nothing is deleted and playback does not restart.
     */
    fun stopAutoDj() {
        if (!autoDjActive.value) return
        val songs = queue.value
        if (songs.isEmpty()) return
        val index = currentIndex.value
            .coerceIn(0, songs.lastIndex)
        // Rebuilt without the tag, play intent preserved
        // exactly (v3.75): buffering keeps wanting to play,
        // paused stays paused with no blip, live position.
        val started = controller.rebuildQueuePreservingIntent(
            songs,
            startIndex = index,
        )
        if (!started) return
        captureShuffleBaseline(songs)
        applyModes()
    }

    /** Stream one song as a preview (listen before download). */
    fun playPreview(track: PreviewTrack, startPositionMs: Long = 0L) =
        controller.playPreview(track, startPositionMs)

    /** Stop a preview — nothing is left behind. */
    fun stopPreview() = controller.stopPreview()

    /** Stream a podcast (long YouTube audio) in the background. */
    fun playPodcast(
        track: PreviewTrack,
        startPositionMs: Long = 0L,
        podcastCategory: String? = null,
    ) = controller.playPodcast(
        track, startPositionMs, podcastCategory,
    )

    /** Stop a podcast — nothing is left behind. */
    fun stopPodcast() = controller.stopPodcast()

    /** Music playback speed from the Equalizer screen. */
    fun setSpeed(speed: Float) = controller.setPlaybackSpeed(speed)

    /**
     * Re-apply saved equalizer/bass/transition/loudness settings
     * in the service, and wake background loudness measurement
     * (current track first) in case it was just switched on.
     */
    fun applyEqualizer() {
        controller.applyEqualizer()
        appRef.loudnessAnalysis.requestScan(
            listOfNotNull(currentSong.value?.id),
        )
    }

    /**
     * Restore the saved playback session after process death /
     * force-stop / reboot (v2.57): the exact last queue, current
     * track, position, repeat, shuffle and section, loaded paused
     * unless [autoPlay] — which only the user's explicit
     * auto-resume setting or an already-connected car may pass.
     * Deleted/moved tracks are skipped by the planner, a mixed
     * queue is never restored as mixed, and a stale session
     * (over a week old) or one whose tracks are all gone is
     * cleared instead of resurrecting an old queue. With no saved
     * session (upgrade from before v2.57) the legacy last-song
     * resume below is used.
     */
    private var restoreJob: Job? = null

    fun restoreSession(songs: List<Song>, autoPlay: Boolean) {
        if (songs.isEmpty() || restoreJob?.isActive == true) {
            return
        }
        // v3.73 dispatcher isolation: planning checks every
        // saved track's file (up to 5,000) — that runs on IO,
        // never the Main thread. Applying the plan stays on
        // Main, and only if the user has not already started
        // something while planning ran.
        restoreJob = viewModelScope.launch {
            val plan = withContext(ioDispatcher) {
                PlaybackSessionPolicy.planRestore(
                    raw = settings.playbackSessionChoice().raw,
                    library = songs,
                    isPlayable = {
                        repository.audioFileExists(it)
                    },
                    nowMs = System.currentTimeMillis(),
                )
            }
            if (isPlaying.value ||
                currentSong.value != null ||
                queue.value.isNotEmpty()
            ) {
                return@launch
            }
            when (plan.status) {
                PlaybackRestoreStatus.RESTORED -> {
                    adoptRestoredModes(plan)
                    val loaded = controller.restoreQueue(
                        plan.queue,
                        plan.startIndex,
                        plan.startPositionMs,
                        autoPlay,
                        queueSource = plan.queueTag,
                    )
                    if (loaded) {
                        captureShuffleBaseline(plan.queue)
                        applyModes()
                    }
                }
                PlaybackRestoreStatus.EXPIRED,
                PlaybackRestoreStatus.EMPTY -> {
                    settings.clearPlaybackSession()
                }
                PlaybackRestoreStatus.CORRUPT -> {
                    settings.clearPlaybackSession()
                    resumeLast(
                        songs,
                        settings.lastSongId,
                        settings.lastPositionMs,
                        autoPlay,
                    )
                }
                PlaybackRestoreStatus.NO_SESSION -> resumeLast(
                    songs,
                    settings.lastSongId,
                    settings.lastPositionMs,
                    autoPlay,
                )
            }
        }
    }

    fun refreshDisplayFromLibrary(songs: List<Song>) =
        controller.refreshDisplayFromLibrary(songs)

    /** Reload the queue-history rows against today's library. */
    fun refreshQueueHistory(songs: List<Song>) {
        _queueHistory.value = settings
            .queueHistory(System.currentTimeMillis())
            .map {
                QueueHistoryPolicy.summarize(it, songs) { song ->
                    repository.audioFileExists(song)
                }
            }
    }

    /**
     * Bring a recently played queue back (v2.88): exact order,
     * track and position as left, loaded PAUSED — restoring
     * history never starts the music by itself, whatever the
     * auto-resume setting says; only the user's play press does.
     * Deleted/moved/wrong-section tracks are skipped, so the
     * queue stays its own section. An entry whose tracks are
     * all gone is dropped from history (history only — no
     * library row or audio is touched). Returns true when a
     * queue was loaded.
     */
    fun restoreQueueHistory(
        entry: QueueHistoryEntry,
        songs: List<Song>,
    ): Boolean {
        val plan = QueueHistoryPolicy.planRestore(
            entry = entry,
            library = songs,
            isPlayable = { repository.audioFileExists(it) },
            nowMs = System.currentTimeMillis(),
        )
        if (plan.status != PlaybackRestoreStatus.RESTORED) {
            settings.saveQueueHistory(
                QueueHistoryPolicy.remove(
                    settings.queueHistory(
                        System.currentTimeMillis(),
                    ),
                    entry,
                ),
            )
            refreshQueueHistory(songs)
            return false
        }
        adoptRestoredModes(plan)
        val loaded = controller.restoreQueue(
            plan.queue,
            plan.startIndex,
            plan.startPositionMs,
            autoPlay = false,
            queueSource = plan.queueTag,
        )
        if (loaded) {
            captureShuffleBaseline(plan.queue)
            applyModes()
        }
        refreshQueueHistory(songs)
        return loaded
    }

    /**
     * Clear the queue history (the UI asks for confirmation
     * first). Only the history list goes: songs, audio files,
     * the playing queue and the saved session stay untouched.
     */
    fun clearQueueHistory(songs: List<Song>) {
        settings.clearQueueHistory()
        refreshQueueHistory(songs)
    }

    /** Adopt a restored session's repeat/shuffle as the UI modes. */
    private fun adoptRestoredModes(plan: PlaybackRestorePlan) {
        _repeatMode.value = plan.repeatMode
        _repeatAll.value = plan.repeatMode != Player.REPEAT_MODE_OFF
        _shuffleEnabled.value = plan.shuffleEnabled
        settings.playbackRepeatMode = plan.repeatMode
        settings.shuffleEnabled = plan.shuffleEnabled
    }

    /**
     * Legacy resume (no saved session yet): the saved song +
     * position in a freshly built one-section queue. Paused
     * unless [autoPlay] (explicit auto-resume / car only).
     */
    fun resumeLast(
        songs: List<Song>,
        lastSongId: Long,
        lastPositionMs: Long,
        autoPlay: Boolean,
    ): Boolean {
        if (songs.isEmpty() || lastSongId == -1L) return false
        // One section only: the saved track's section (Songs when
        // it was deleted). The old code queued the whole mixed
        // library here, so resuming a Naat could shuffle into
        // Songs on Next. Shuffle off keeps favourites-first order.
        val queue = if (_shuffleEnabled.value) {
            buildDefaultSectionQueue(
                songs, lastSongId,
                smartShuffleEnabled = settings.smartShuffleEnabled,
                seed = settings.smartShuffleSeedOrNull,
            )
        } else {
            val category = com.offerpk.musicdownloader.playback
                .defaultQueueCategory(songs, lastSongId) ?: return false
            val start = songs.firstOrNull { it.id == lastSongId }
            buildOrderedSectionQueue(
                sectionSongs(songs, category), startSong = start,
            )
        }
        if (queue.isEmpty()) return false
        val found = queue.firstOrNull()?.id == lastSongId
        // The saved song may have been deleted since: then start
        // the section queue from the beginning — the old position
        // belongs to the deleted song, not to index 0.
        val positionMs = if (found) lastPositionMs else 0L
        val loaded = controller.restoreQueue(
            queue,
            startIndex = 0,
            startPositionMs = positionMs,
            autoPlay = autoPlay,
        )
        if (loaded) {
            if (_shuffleEnabled.value) {
                val category = com.offerpk.musicdownloader
                    .playback.defaultQueueCategory(
                        songs, lastSongId,
                    )
                val start = songs.firstOrNull {
                    it.id == lastSongId
                }
                if (category != null) {
                    captureShuffleBaseline(
                        buildOrderedSectionQueue(
                            sectionSongs(songs, category),
                            startSong = start,
                        ),
                    )
                } else {
                    shuffleBaseline = null
                }
            } else {
                shuffleBaseline = null
            }
            applyModes()
        }
        return loaded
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

    /** False when refused: another section than the playing queue. */
    fun playNext(song: Song): Boolean = controller.playNext(song)
    fun addToQueue(song: Song): Boolean = controller.addToQueue(song)
    fun moveQueueItem(from: Int, to: Int): Boolean =
        controller.moveQueueItem(from, to)
    fun removeQueueItem(index: Int): Boolean =
        controller.removeQueueItem(index)

    /** Undo one Up Next removal at its exact index (v4.43). */
    fun restoreQueueItem(
        song: Song,
        snapshot: com.offerpk.musicdownloader.playback
            .QueueRemoveUndoPolicy.Snapshot,
    ): Boolean = controller.restoreQueueItem(song, snapshot)
    /** Later Up Next duplicates removed; true count (v4.35). */
    fun pruneUpcomingDuplicates(): Int =
        controller.pruneUpcomingDuplicates()
    fun clearUpcoming(): Boolean = controller.clearUpcoming()
    fun jumpToQueueIndex(index: Int): Boolean =
        controller.jumpToQueueIndex(index)

    /**
     * Add a bookmark/chapter/note to the playing track. Returns via
     * [onResult] false when there is no local track, it duplicates
     * one already there, or the track is at the cap. Only a bookmark
     * row is written — audio and queue are untouched.
     */
    fun addBookmark(
        positionMs: Long,
        title: String,
        note: String,
        kind: BookmarkKind,
        onResult: (Boolean) -> Unit = {},
    ) {
        val song = controller.currentSong.value
        if (song == null) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            val added = appRef.bookmarkRepository.add(
                song = song,
                positionMs = positionMs,
                title = title,
                note = note,
                kind = kind,
                durationMs = controller.durationMs.value,
            )
            onResult(added != null)
        }
    }

    /** Edit one bookmark of the playing track (row only). */
    fun updateBookmark(
        bookmark: TrackBookmark,
        positionMs: Long,
        title: String,
        note: String,
        kind: BookmarkKind,
        onResult: (Boolean) -> Unit = {},
    ) {
        val song = controller.currentSong.value
        if (song == null ||
            !BookmarkPolicy.canUse(bookmark, song.id, song.category)
        ) {
            onResult(false)
            return
        }
        viewModelScope.launch {
            onResult(
                appRef.bookmarkRepository.update(
                    bookmark, positionMs, title, note, kind,
                    controller.durationMs.value,
                ),
            )
        }
    }

    /** Delete one bookmark row only — never the song or its audio. */
    fun deleteBookmark(bookmark: TrackBookmark) {
        val song = controller.currentSong.value ?: return
        if (bookmark.songId != song.id) return
        viewModelScope.launch {
            appRef.bookmarkRepository.delete(bookmark)
        }
    }

    /**
     * Jump to a bookmark: a seek inside the track already playing.
     * Refused (false) for another track/section, so a stale mark can
     * never drag playback across Songs/Naat/Qawwali.
     */
    fun jumpToBookmark(bookmark: TrackBookmark): Boolean {
        val song = controller.currentSong.value ?: return false
        if (!BookmarkPolicy.canUse(bookmark, song.id, song.category)) {
            return false
        }
        controller.seekTo(bookmark.positionMs)
        return true
    }

    /** Seek to the next chapter of the playing track, if any. */
    fun nextChapter(): Boolean {
        val song = controller.currentSong.value
            ?: return false
        val usable = _bookmarks.value.filter {
            BookmarkPolicy.canUse(it, song.id, song.category)
        }
        val target = BookmarkPolicy.nextChapter(
            usable, controller.positionMs.value,
        ) ?: return false
        return jumpToBookmark(target)
    }

    /**
     * Seek to the previous real chapter (v4.50
     * Enh5): only a chapter usable for this track /
     * section counts, and with no real previous
     * chapter nothing seeks — false, so the panel
     * can say why instead of a dead tap.
     */
    fun previousChapter(): Boolean {
        val song = controller.currentSong.value
            ?: return false
        val usable = _bookmarks.value.filter {
            BookmarkPolicy.canUse(it, song.id, song.category)
        }
        val target = BookmarkPolicy
            .previousChapterTargetOrNull(
                usable, controller.positionMs.value,
            ) ?: return false
        controller.seekTo(target)
        return true
    }

    /** Remember the current position as loop point A. */
    fun setLoopPointA() {
        val song = controller.currentSong.value ?: return
        _pendingLoopStartMs.value = BookmarkPolicy.clampPosition(
            controller.positionMs.value, controller.durationMs.value,
        )
        pendingLoopSong = song.id to song.category
        // A fresh A replaces any armed loop for this track.
        if (_abLoop.value?.isFor(song.id, song.category) == true) {
            _abLoop.value = null
        }
    }

    /**
     * Arm the A-B loop from the remembered A to the current
     * position. False when A was not set or B is not after A — the
     * points are never swapped silently.
     */
    fun setLoopPointB(): Boolean {
        val song = controller.currentSong.value ?: return false
        val start = _pendingLoopStartMs.value ?: return false
        if (pendingLoopSong != (song.id to song.category)) {
            _pendingLoopStartMs.value = null
            pendingLoopSong = null
            return false
        }
        val loop = BookmarkPolicy.makeLoop(
            songId = song.id,
            category = song.category,
            startMs = start,
            endMs = controller.positionMs.value,
            durationMs = controller.durationMs.value,
        ) ?: return false
        _abLoop.value = loop
        _pendingLoopStartMs.value = null
        pendingLoopSong = null
        lastLoopPositionMs = controller.positionMs.value
        return true
    }

    /**
     * Loop one bookmark/chapter segment: from its start to its own
     * end, the next chapter, or the track end. False when no usable
     * end is known yet or the mark is not for this track/section.
     */
    fun loopBookmark(bookmark: TrackBookmark): Boolean {
        val song = controller.currentSong.value ?: return false
        if (!BookmarkPolicy.canUse(bookmark, song.id, song.category)) {
            return false
        }
        val end = BookmarkPolicy.segmentEnd(
            bookmark, _bookmarks.value, controller.durationMs.value,
        ) ?: return false
        val loop = BookmarkPolicy.makeLoop(
            songId = song.id,
            category = song.category,
            startMs = bookmark.positionMs,
            endMs = end,
            durationMs = controller.durationMs.value,
        ) ?: return false
        _abLoop.value = loop
        _pendingLoopStartMs.value = null
        controller.seekTo(loop.startMs)
        lastLoopPositionMs = loop.startMs
        return true
    }

    fun clearLoop() {
        _abLoop.value = null
        _pendingLoopStartMs.value = null
    }

    fun togglePlayPause() = controller.togglePlayPause()

    /** Explicit play (voice control): never toggles to pause. */
    fun play() = controller.play()

    /** Explicit pause (voice control): never toggles to play. */
    fun pause() = controller.pause()
    fun next() = controller.next()
    fun previous() = controller.previous()
    fun seekTo(positionMs: Long) = controller.seekTo(positionMs)

    /** Cycle repeat: off -> all -> one -> off. */
    fun cycleRepeatMode() {
        // Stream guard (v3.79): podcast/radio/preview are
        // repeat-off by design; a Car Mode/Now Playing
        // repeat tap during a stream must not arm
        // repeat-one/all underneath it.
        if (controller.podcast.value != null ||
            controller.radio.value != null ||
            controller.preview.value != null
        ) {
            return
        }
        _repeatMode.value = when (_repeatMode.value) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        _repeatAll.value = _repeatMode.value != Player.REPEAT_MODE_OFF
        settings.playbackRepeatMode = _repeatMode.value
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
     * Set one named repeat mode (v4.50 Core 8, voice):
     * the same stream guard as the cycle — a podcast /
     * radio / preview keeps repeat off and this
     * returns false so the caller can say so. Already
     * in that mode is a truthful true, no churn.
     */
    fun setRepeatModeNamed(mode: Int): Boolean {
        if ((controller.podcast.value != null ||
                controller.radio.value != null ||
                controller.preview.value != null) &&
            mode != Player.REPEAT_MODE_OFF
        ) {
            // Arming repeat under a stream is refused;
            // turning it off is always allowed and
            // really applied, so feedback stays true.
            return false
        }
        if (_repeatMode.value == mode) return true
        _repeatMode.value = mode
        _repeatAll.value = mode != Player.REPEAT_MODE_OFF
        settings.playbackRepeatMode = mode
        if (controller.repeatState.value.isActive) {
            controller.setRepeatFallback(mode)
        } else {
            controller.setRepeatMode(mode)
        }
        return true
    }

    /**
     * Set shuffle to a named state (v4.50 Core 8,
     * voice): toggles only when the state really
     * differs, so "shuffle chalao" while shuffle is
     * already on never turns it off. Returns the
     * resulting state for truthful feedback.
     */
    fun setShuffleNamed(enabled: Boolean): Boolean {
        if (_shuffleEnabled.value != enabled) {
            toggleShuffle()
        }
        return _shuffleEnabled.value
    }

    /**
     * Turn shuffle on or off. If a queue is playing, it is rebuilt
     * around the current song (same song, same position): the songs
     * still to come are shuffled, or restored to the queue's
     * original order when shuffle goes off (v3.72 baseline,
     * captured when the shuffled queue was built or shuffle was
     * switched on). Title order remains only as the fallback
     * when no baseline applies to this queue.
     */
    fun toggleShuffle() {
        val newEnabled = !_shuffleEnabled.value
        val current = controller.currentSong.value
        val queueNow = controller.queue.value
        val currentIndex = controller.currentIndex.value
        // No live queue to rebuild: the setting alone flips.
        if (current == null || currentIndex !in queueNow.indices ||
            queueNow[currentIndex].id != current.id
        ) {
            shuffleBaseline = null
            _shuffleEnabled.value = newEnabled
            settings.shuffleEnabled = newEnabled
            return
        }
        // Upcoming-only (v3.70 Boundary): played history
        // and the current track keep their exact places;
        // only what is still to come is reordered. The
        // queue's scope is preserved exactly: a section
        // queue stays that section, an intentional mixed
        // playlist stays that playlist.
        val upcoming = queueNow.drop(currentIndex + 1)
        if (upcoming.isEmpty()) {
            // Nothing to reorder, but the baseline still
            // tracks the switch: on captures this queue's
            // order, off clears it.
            if (newEnabled) {
                captureShuffleBaseline(queueNow)
            } else {
                shuffleBaseline = null
            }
            _shuffleEnabled.value = newEnabled
            settings.shuffleEnabled = newEnabled
            return
        }
        val reordered = if (newEnabled) {
            if (settings.smartShuffleEnabled) {
                smartShuffle(
                    upcoming,
                    seed = settings.smartShuffleSeedOrNull,
                    previous = current,
                )
            } else {
                seededShuffle(upcoming, settings.smartShuffleSeedOrNull)
            }
        } else {
            // Deterministic restoration (v3.72): baseline
            // order for the tracks that came from it,
            // newcomers after them; title order only when
            // the baseline is missing or stale.
            val restoration = com.offerpk.musicdownloader
                .playback.ShuffleOffRestorationPolicy
            restoration.restoreUpcoming(
                upcoming, shuffleBaseline,
            ) ?: restoration.titleOrder(upcoming)
        }
        val policy = com.offerpk.musicdownloader.playback
            .TaggedQueueShufflePolicy
        val rebuilt = policy.shuffledQueue(
            queueNow, currentIndex, reordered,
        )
        // Auto-DJ tag preserved; Mini Arc explicitly exited
        // (tag cleared) before its exact order changes —
        // never a silent break still wearing the arc tag.
        val tag = controller.queueTag.value
        val tagAfter = policy.tagAfterShuffle(tag)
        // Play intent preserved exactly (v3.75), no
        // pause-after blip and no stale polled position.
        val started = controller.rebuildQueuePreservingIntent(
            rebuilt,
            startIndex = currentIndex,
            queueSource = tagAfter,
        )
        if (!started) {
            // Nothing changed: setting, tag, baseline and
            // active state keep describing the live queue.
            return
        }
        // Baseline follows the switch only on success:
        // switching on captures the order being shuffled
        // away from; switching off has restored it and
        // the next switch-on captures afresh.
        if (newEnabled) {
            captureShuffleBaseline(queueNow)
        } else {
            shuffleBaseline = null
        }
        _shuffleEnabled.value = newEnabled
        settings.shuffleEnabled = newEnabled
        applyModes()
    }

    /**
     * Start (or, with null, cancel) the sleep timer. Over the last
     * 30 seconds (or the whole timer, if shorter) the volume fades
     * smoothly to silence, then playback pauses and the listening
     * volume is restored so the next play is normal. Cancelling or
     * choosing a new length mid-fade restores the volume at once.
     * A duration timer persists its wall-clock deadline + total
     * (v4.34, never in backup), so a process restart re-arms it
     * only while the deadline is still ahead; an expired timer
     * clears silently and never pauses new playback. It only
     * pauses and scales volume: the queue, category isolation,
     * and the service-side repeat counter are untouched.
     *
     * Combined (v4.38): with [finishTrack] the expiry does
     * not pause a library track mid-song — it hands over
     * to the end-of-track watcher, which fades and pauses
     * at that track's end. Radio/podcast/preview have no
     * track end, so they still pause at expiry. The flag
     * persists with the deadline (never in backup).
     */
    fun setSleepTimer(
        minutes: Int?,
        finishTrack: Boolean = false,
    ) {
        val totalMs = minutes
            ?.coerceAtMost(1440)
            ?.let { SleepTimerPolicy.totalMsForMinutes(it) }
        if (totalMs == null) {
            notifySleepArmed(false)
            sleepTimerJob?.cancel()
            sleepTimerJob = null
            _sleepEndOfTrack.value = false
            _sleepFinishTrack.value = false
            resetSleepFade()
            _sleepTimerMinutes.value = null
            _sleepRemainingMs.value = null
            settings.clearSleepTimer()
            return
        }
        startSleepTimer(
            totalMs,
            persistTotalMs = totalMs,
            finishTrack = finishTrack,
        )
    }

    /**
     * Turn finish-current-track on/off (v4.38) without
     * disturbing a running duration: combined flag on
     * a live timer, end-of-track alone when nothing
     * runs, cancel when the watcher alone runs. The
     * countdown, deadline and fade base never restart
     * for a flag flip — only the persisted flag and
     * the expiry behaviour change. Returns true when
     * something changed.
     */
    fun setSleepFinishTrack(enabled: Boolean): Boolean {
        return when (
            SleepCombinedPolicy.toggleAction(
                hasDuration = _sleepTimerMinutes.value != null,
                endOfTrackWatcherActive =
                    _sleepEndOfTrack.value,
                enabled = enabled,
            )
        ) {
            SleepCombinedPolicy.ToggleAction
                .SET_COMBINED_FLAG -> {
                if (_sleepFinishTrack.value == enabled) {
                    false
                } else {
                    _sleepFinishTrack.value = enabled
                    // Persist the flag with the SAME
                    // deadline/total: a restart re-arms
                    // the exact combination.
                    settings.saveSleepTimer(
                        deadlineMs =
                            settings.sleepTimerDeadlineMs,
                        totalMs = settings.sleepTimerTotalMs,
                        finishTrack = enabled,
                    )
                    true
                }
            }
            SleepCombinedPolicy.ToggleAction
                .ARM_END_OF_TRACK_ALONE -> {
                setSleepEndOfTrack()
                true
            }
            SleepCombinedPolicy.ToggleAction
                .CANCEL_END_OF_TRACK_ALONE -> {
                setSleepTimer(null)
                true
            }
            SleepCombinedPolicy.ToggleAction.NONE -> false
        }
    }

    /**
     * Extend an armed duration timer by [addMinutes]
     * (v4.34): remaining + minutes, capped at 1440 minutes
     * total remaining. Extending mid-fade puts the listening
     * volume back through [resetSleepFade] first, so the
     * fade restarts from the real base at the new end.
     * End-of-track sleep alone is not extended (it has no
     * fixed remainder to add to) and is never persisted;
     * a combined timer extends its duration and keeps
     * the finish-track flag (v4.38). Returns false when
     * nothing was extended.
     */
    fun extendSleepTimer(addMinutes: Int = 10): Boolean {
        if (!SleepCombinedPolicy.extendAllowed(
                hasDuration = _sleepTimerMinutes.value != null,
                endOfTrackWatcherActive =
                    _sleepEndOfTrack.value,
            )
        ) {
            return false
        }
        val remainingMs = _sleepRemainingMs.value ?: return false
        val extendedMs = SleepTimerPolicy.extendedRemainingMs(
            remainingMs, addMinutes,
        ) ?: return false
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        // Volume base wapas, resetSleepFade raastay se:
        // exactly the captured listening level, once.
        resetSleepFade()
        startSleepTimer(
            extendedMs,
            persistTotalMs = extendedMs,
            finishTrack = _sleepFinishTrack.value,
            resetFade = false,
        )
        return true
    }

    /**
     * Re-arm a persisted duration timer on start (v4.34).
     * Only a still-future deadline re-arms; expired/corrupt
     * state clears silently with no pause, ever. The
     * combined finish-track flag re-arms with it (v4.38).
     */
    private fun restorePersistedSleepTimer() {
        when (
            val decision = SleepTimerPolicy.restoreDecision(
                deadlineMs = settings.sleepTimerDeadlineMs,
                totalMs = settings.sleepTimerTotalMs,
                nowMs = System.currentTimeMillis(),
                finishTrack = settings.sleepTimerFinishTrack,
            )
        ) {
            is SleepTimerRestoreDecision.Rearm -> startSleepTimer(
                decision.remainingMs,
                persistTotalMs = decision.totalMs,
                finishTrack = decision.finishTrack,
            )
            SleepTimerRestoreDecision.Clear ->
                settings.clearSleepTimer()
            SleepTimerRestoreDecision.None -> Unit
        }
    }

    /**
     * Arm a duration timer for [remainingMs] from now and
     * persist deadline + [persistTotalMs] + [finishTrack].
     * Shared by set, extend, and restart re-arm so fade,
     * countdown, and persistence can never drift apart.
     */
    private fun startSleepTimer(
        remainingMs: Long,
        persistTotalMs: Long,
        finishTrack: Boolean = false,
        resetFade: Boolean = true,
    ) {
        // Tell the service first: arming cancels any crossfade
        // and restores the listening volume before the sleep
        // fade captures its base, so the two never fight.
        notifySleepArmed(true)
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepEndOfTrack.value = false
        _sleepFinishTrack.value = finishTrack
        if (resetFade) resetSleepFade()
        _sleepTimerMinutes.value =
            SleepTimerPolicy.minutesForRemaining(remainingMs)
        _sleepRemainingMs.value = remainingMs
        settings.saveSleepTimer(
            deadlineMs = SleepTimerPolicy.deadlineMs(
                System.currentTimeMillis(), remainingMs,
            ),
            totalMs = persistTotalMs,
            finishTrack = finishTrack,
        )
        val fadeWindowMs = SleepFade.fadeWindowMs(remainingMs)
        sleepTimerJob = viewModelScope.launch {
            // Monotonic deadline, so the fade tracks real time even
            // if a tick is delayed; 250 ms steps keep it smooth.
            val deadlineMs =
                System.nanoTime() / 1_000_000L + remainingMs
            var remaining = remainingMs
            while (remaining > 0) {
                delay(remaining.coerceAtMost(250L))
                remaining = deadlineMs - System.nanoTime() / 1_000_000L
                _sleepRemainingMs.value = remaining.coerceAtLeast(0L)
                // Combined over a library track (v4.38):
                // expiry will not pause, so no duration
                // fade — the track-end watcher fades at
                // the real end. Over a stream expiry
                // pauses, so the fade runs as before.
                if (SleepCombinedPolicy.fadeDuringDuration(
                        finishTrack = finishTrack,
                        hasLibraryTrack =
                            controller.currentSong.value != null,
                    )
                ) {
                    applySleepFade(remaining, fadeWindowMs)
                } else {
                    // No duration fade: factor 1 hands
                    // the base back (still ducked if a
                    // prompt is ducking) and keeps it
                    // captured for the watcher (v4.41).
                    controller.applySleepFadeFactor(1f)
                }
            }
            // Clear persistence before pausing/handing
            // over: a process death right here must not
            // re-arm a spent timer.
            settings.clearSleepTimer()
            _sleepTimerMinutes.value = null
            _sleepFinishTrack.value = false
            when (
                SleepCombinedPolicy.expiryAction(
                    finishTrack = finishTrack,
                    hasLibraryTrack =
                        controller.currentSong.value != null,
                )
            ) {
                SleepCombinedPolicy.ExpiryAction
                    .HAND_TO_END_OF_TRACK -> {
                    // Library track finishes first: the
                    // watcher owns fade + pause from
                    // here, sleep stays armed throughout.
                    resetSleepFade()
                    startEndOfTrackWatcher()
                }
                SleepCombinedPolicy.ExpiryAction.PAUSE -> {
                    controller.applySleepFadeFactor(0f)
                    controller.pause()
                    resetSleepFade()
                    notifySleepArmed(false)
                    _sleepRemainingMs.value = null
                }
            }
        }
    }

    /**
     * Pause (with the same gentle fade) when the current track
     * ends. The end is recognised by [SleepEndOfTrackPolicy]
     * from real player signals, so a repeat-one / N-times wrap
     * of the same track and a queue ending on the same id both
     * stop playback (the old song-id check saw neither), arming
     * with nothing playing adopts the first track instead of
     * pausing it at once, and a preview/podcast the user starts
     * meanwhile is never paused by the timer.
     *
     * End-of-track sleep is never persisted (v4.34): arming
     * it clears any persisted duration timer, and a restart
     * never re-arms it.
     */
    fun setSleepEndOfTrack() {
        notifySleepArmed(true)
        sleepTimerJob?.cancel()
        sleepTimerJob = null
        _sleepTimerMinutes.value = null
        _sleepFinishTrack.value = false
        _sleepRemainingMs.value = null
        settings.clearSleepTimer()
        resetSleepFade()
        startEndOfTrackWatcher()
    }

    /**
     * The end-of-track watcher itself (v4.38 split):
     * armed alone by [setSleepEndOfTrack], or handed
     * over to at combined-timer expiry for the library
     * track playing then. Sleep stays armed for the
     * whole watch; the watcher disarms on finish.
     */
    private fun startEndOfTrackWatcher() {
        _sleepEndOfTrack.value = true
        val policy = SleepEndOfTrackPolicy(
            startSongId = controller.currentSong.value?.id,
            startRepeatWrapCount = controller.repeatWrapCount.value,
        )
        // Podcast qist khatam (v4.62 slice C): a stream
        // has no library song id, so the watcher below
        // never faded it. Capture the armed episode;
        // the loop fades by episode remaining time and
        // pauses at its end, and clears without pausing
        // if Agli/another episode replaced it.
        val armedPodcastId = controller.podcast.value?.videoId
        sleepTimerJob = viewModelScope.launch {
            // Fixed once the track length is first known: the last
            // 30 seconds, or everything left if the track is nearly
            // over when this is chosen (proportional fade).
            var fadeWindowMs: Long? = null
            var pauseAtEnd = false
            var podcastSeenPlaying = false
            while (true) {
                delay(250L)
                if (armedPodcastId != null) {
                    if (controller.isPlaying.value) {
                        podcastSeenPlaying = true
                    }
                    when (
                        PodcastSleepDrivingPolicy
                            .endOfEpisodeDecision(
                                armedEpisodeId = armedPodcastId,
                                currentEpisodeId = controller
                                    .podcast.value?.videoId,
                                playbackEnded = controller
                                    .playbackEnded.value,
                                seenPlaying = podcastSeenPlaying,
                            )
                    ) {
                        PodcastSleepDrivingPolicy.EndDecision
                            .PAUSE_AND_FINISH -> {
                            pauseAtEnd = true
                            break
                        }
                        PodcastSleepDrivingPolicy.EndDecision
                            .FINISH_WITHOUT_PAUSE -> break
                        PodcastSleepDrivingPolicy.EndDecision
                            .CONTINUE -> Unit
                    }
                    val left = PodcastSleepDrivingPolicy
                        .remainingMs(
                            controller.positionMs.value,
                            controller.durationMs.value,
                        )
                    if (left != null) {
                        _sleepRemainingMs.value = left
                        val window = fadeWindowMs
                            ?: SleepFade.fadeWindowMs(left)
                                .also { fadeWindowMs = it }
                        applySleepFade(left, window)
                    }
                    continue
                }
                val currentId = controller.currentSong.value?.id
                when (
                    policy.onSample(
                        currentSongId = currentId,
                        repeatWrapCount =
                            controller.repeatWrapCount.value,
                        playbackEnded =
                            controller.playbackEnded.value,
                        isPlaying = controller.isPlaying.value,
                    )
                ) {
                    SleepEndOfTrackPolicy.Decision.CONTINUE -> Unit
                    SleepEndOfTrackPolicy.Decision.PAUSE_AND_FINISH -> {
                        pauseAtEnd = true
                        break
                    }
                    SleepEndOfTrackPolicy.Decision
                        .FINISH_WITHOUT_PAUSE -> break
                }
                // Fade only the armed track itself: while pending,
                // or while a stream is current, the volume and the
                // countdown belong to something else.
                if (currentId == null ||
                    currentId != policy.armedSongId
                ) {
                    continue
                }
                val duration = controller.durationMs.value
                val position = controller.positionMs.value
                if (duration > 0) {
                    val left = (duration - position).coerceAtLeast(0L)
                    _sleepRemainingMs.value = left
                    val window = fadeWindowMs
                        ?: SleepFade.fadeWindowMs(left).also { fadeWindowMs = it }
                    // Seeking back out of the window restores the
                    // base volume via the factor returning to 1.
                    applySleepFade(left, window)
                }
            }
            if (pauseAtEnd) controller.pause()
            resetSleepFade()
            notifySleepArmed(false)
            _sleepEndOfTrack.value = false
            _sleepRemainingMs.value = null
        }
    }

    /**
     * Send the fade factor for [remainingMs] left
     * (v4.41). The service captures the unducked base
     * the first time the factor drops below 1 and
     * writes base x sleep x duck; factor 1 outside
     * the window puts the base back (seek back /
     * extend), still ducked while a prompt ducks,
     * and keeps it for the next entry.
     */
    private fun applySleepFade(remainingMs: Long, fadeWindowMs: Long) {
        controller.applySleepFadeFactor(
            SleepFade.volumeFactor(remainingMs, fadeWindowMs),
        )
    }

    /**
     * End any fade: the service restores the unducked
     * base (still ducked while a duck is in force).
     * No captured base writes nothing — never a
     * guessed full volume over a duck (v4.41).
     */
    private fun resetSleepFade() {
        controller.resetSleepFadeVolume()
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
    private fun lazyQueue(songs: List<Song>, startSong: Song? = null): List<Song> =
        if (_shuffleEnabled.value) {
            buildLazyQueue(
                songs, startSong,
                smartShuffleEnabled = settings.smartShuffleEnabled,
                seed = settings.smartShuffleSeedOrNull,
            )
        } else {
            buildOrderedSectionQueue(songs, startSong)
        }
}
