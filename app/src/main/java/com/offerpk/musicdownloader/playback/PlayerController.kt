package com.offerpk.musicdownloader.playback

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.SongRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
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
 * Pure decisions behind queue synchronisation (v3.76), kept
 * Android-free so unit tests can pin them down:
 *  - when a timeline change really means the shown queue is
 *    stale (an external controller edited it) versus our own
 *    edit already reflected in the shown queue, or a stream
 *    (preview/podcast/radio) that has no library queue;
 *  - when an in-flight refresh result must be discarded as
 *    stale and a fresh refresh started instead of applying
 *    a queue the player no longer holds;
 *  - the Up Next position a successful reorder announces;
 *  - how much listening time is left in the queue.
 * Categories are never mixed here: ids are only compared,
 * never rebuilt into a different section's queue.
 */
object QueueSyncPolicy {

    /** Library song ids in [mediaIds], in order, duplicates kept. */
    fun numericIds(mediaIds: List<String>): List<Long> =
        mediaIds.mapNotNull { it.toLongOrNull() }

    /**
     * True when the live timeline no longer matches the shown
     * queue and a refresh should rebuild it. A stream-only
     * timeline (preview/podcast/radio: no numeric ids) never
     * refreshes — it has no library queue to sync and its own
     * state must be left alone. An emptied timeline refreshes
     * only while a queue is still shown, so the stale queue
     * clears; already-empty stays quiet. The same ids in the
     * same order (our own move/insert/remove, already applied
     * to the shown queue) skip.
     */
    fun shouldRefreshOnTimeline(
        liveMediaIds: List<String>,
        shownQueueIds: List<Long>,
    ): Boolean {
        if (liveMediaIds.isEmpty()) return shownQueueIds.isNotEmpty()
        val liveIds = numericIds(liveMediaIds)
        if (liveIds.isEmpty()) return false
        return liveIds != shownQueueIds
    }

    /** True when [capturedGeneration] is no longer the latest. */
    fun isStaleGeneration(
        capturedGeneration: Long,
        currentGeneration: Long,
    ): Boolean = capturedGeneration != currentGeneration

    /**
     * After discarding a stale/changed refresh result, true
     * when a fresh refresh is still needed: the live numeric
     * ids moved on from what the discarded refresh captured
     * AND the shown queue does not already match the live
     * timeline. When our own edit/new queue already updated
     * the shown queue to match, no fresh refresh runs — the
     * screen is already truthful.
     */
    fun needsFreshRefresh(
        capturedIds: List<Long>,
        liveMediaIds: List<String>,
        shownQueueIds: List<Long>,
    ): Boolean =
        numericIds(liveMediaIds) != capturedIds &&
            shouldRefreshOnTimeline(liveMediaIds, shownQueueIds)

    /** 1-based Up Next position for the move announcement. */
    data class MoveAnnouncement(val position: Int, val total: Int)

    /**
     * Position to announce after a reorder, or null when
     * nothing should be announced: the move was refused, it
     * landed where it started (no-move), or either end sits
     * outside the Up Next range (the playing track and the
     * played history never count). [fromQueueIndex] and
     * [toQueueIndex] are whole-queue indices; the announced
     * position counts only Up Next rows, 1-based, of
     * [upcomingSize].
     */
    fun moveAnnouncement(
        success: Boolean,
        fromQueueIndex: Int,
        toQueueIndex: Int,
        currentIndex: Int,
        upcomingSize: Int,
    ): MoveAnnouncement? {
        if (!success || fromQueueIndex == toQueueIndex) return null
        if (currentIndex < 0 || upcomingSize <= 0) return null
        val firstUpcoming = currentIndex + 1
        val lastUpcoming = currentIndex + upcomingSize
        if (fromQueueIndex !in firstUpcoming..lastUpcoming ||
            toQueueIndex !in firstUpcoming..lastUpcoming
        ) {
            return null
        }
        return MoveAnnouncement(
            position = toQueueIndex - currentIndex,
            total = upcomingSize,
        )
    }

    /**
     * v4.18: display rows follow fresh library truth by id
     * (favourite/title/artist/album), while queue order,
     * category and file path stay exactly as queued.
     */
    fun freshDisplay(
        queue: List<Song>,
        fresh: List<Song>,
    ): List<Song> {
        if (queue.isEmpty() || fresh.isEmpty()) return queue
        val byId = fresh.associateBy { it.id }
        return queue.map { shown ->
            val now = byId[shown.id] ?: return@map shown
            shown.copy(
                title = now.title,
                uploader = now.uploader,
                isFavourite = now.isFavourite,
                favoritedAt = now.favoritedAt,
                album = now.album,
                releaseYear = now.releaseYear,
                genre = now.genre,
                thumbnailPath = now.thumbnailPath,
                customArtworkPath = now.customArtworkPath,
            )
        }
    }

    /** Listening time left in the queue; see [remaining]. */
    data class Remaining(
        val totalSeconds: Long,
        val approximate: Boolean,
    )

    /**
     * Time left until the queue ends at the current speed:
     * the playing track's remaining time plus every upcoming
     * track's [upcomingDurationSec], all divided by
     * [playbackSpeed] (the upcoming tracks will play at that
     * speed too). A duration the library does not know
     * (current duration unknown, or an upcoming duration of
     * 0/negative) is left out of the sum and marks the result
     * [Remaining.approximate], so the header can show "~"
     * instead of a false exact figure. Null — hide the
     * header — under repeat-one (the queue never advances,
     * so "left in queue" would lie) and when no known time
     * remains at all. A corrupt speed reads as 1x; a real
     * speed is clamped to the player's own range.
     */
    fun remaining(
        currentPositionMs: Long,
        currentDurationMs: Long,
        upcomingDurationSec: List<Long>,
        playbackSpeed: Float,
        repeatOne: Boolean,
    ): Remaining? {
        if (repeatOne) return null
        val speed = if (playbackSpeed.isNaN() ||
            playbackSpeed.isInfinite() || playbackSpeed <= 0f
        ) {
            1f
        } else {
            playbackSpeed.coerceIn(0.25f, 4f)
        }
        val currentKnown = currentDurationMs > 0L
        val currentRemainingMs = if (currentKnown) {
            (currentDurationMs - currentPositionMs.coerceAtLeast(0L))
                .coerceAtLeast(0L)
        } else {
            0L
        }
        val approximate = !currentKnown ||
            upcomingDurationSec.any { it <= 0L }
        val knownUpcomingSec = upcomingDurationSec
            .filter { it > 0L }
            .sumOf { it.toDouble() }
        val knownMs = currentRemainingMs.toDouble() +
            knownUpcomingSec * 1000.0
        if (knownMs <= 0.0) return null
        // Ceil, never round down to a false "0s left" while
        // known time remains.
        val totalSeconds =
            kotlin.math.ceil(knownMs / speed / 1000.0).toLong()
        if (totalSeconds <= 0L) return null
        return Remaining(totalSeconds, approximate)
    }
}

/**
 * Pure Up Next duplicate planner (v4.35). Only rows AFTER
 * the playing track count: the current song and the played
 * history are never badge-counted and never pruned, so an
 * intentional repeat there stays exactly as queued. The
 * first upcoming copy of each song is kept; later upcoming
 * copies are the prune set, returned in descending index
 * order so removing them one by one through the guarded
 * removeQueueItem path never shifts an index still to be
 * removed. Saved playlists and files are never touched —
 * this only ever names live-queue positions.
 */
object QueueDuplicatePlanner {

    /** Upcoming copy count per song id (duplicates kept). */
    fun upcomingCounts(
        queueIds: List<Long>,
        currentIndex: Int,
    ): Map<Long, Int> {
        val counts = linkedMapOf<Long, Int>()
        for (index in queueIds.indices) {
            if (index <= currentIndex) continue
            val id = queueIds[index]
            counts[id] = (counts[id] ?: 0) + 1
        }
        return counts
    }

    /** Upcoming ids appearing more than once, with counts. */
    fun duplicateCounts(
        queueIds: List<Long>,
        currentIndex: Int,
    ): Map<Long, Int> = upcomingCounts(queueIds, currentIndex)
        .filterValues { it > 1 }

    /**
     * Whole-queue indices to remove, descending: every
     * upcoming copy after the first upcoming copy of the
     * same song. Current/history indices never appear.
     */
    fun removalIndices(
        queueIds: List<Long>,
        currentIndex: Int,
    ): List<Int> {
        val seenUpcoming = mutableSetOf<Long>()
        val removals = mutableListOf<Int>()
        for (index in queueIds.indices) {
            if (index <= currentIndex) continue
            if (!seenUpcoming.add(queueIds[index])) {
                removals += index
            }
        }
        return removals.sortedDescending()
    }

    /** How many upcoming rows a prune would remove. */
    fun pruneCount(
        queueIds: List<Long>,
        currentIndex: Int,
    ): Int = removalIndices(queueIds, currentIndex).size
}

/**
 * One ICY now-playing title (v4.34), bound to the radio
 * mediaId it arrived on so a late title can never label a
 * different station. Display only: it never becomes a
 * library row, a history/taste signal, or a category — the
 * station name stays the notification title.
 */
data class RadioNowPlaying(
    val mediaId: String,
    val title: String,
)

/**
 * Pure ICY title decisions (v4.34). The service parses only
 * IcyInfo.title and publishes it in session extras; this
 * policy decides what may be shown: control/bidi-spoofing
 * characters stripped, whitespace collapsed, length capped
 * grapheme-safely, blank or station-name repeats dropped,
 * and an unchanged title deduped so the UI never churns.
 */
object RadioNowPlayingPolicy {

    /** Longest ICY title ever shown. */
    const val MAX_TITLE_CHARS = 120

    /**
     * Display-safe title, or null when nothing honest can be
     * shown (blank, unreadable, or just the station name
     * again). Bidi isolates are added by the UI display path
     * (BidiTitle), never trusted from the stream itself.
     */
    fun cleanTitle(raw: String?, stationName: String?): String? {
        val cleaned = raw.orEmpty()
            .filter { ch ->
                !ch.isISOControl() && ch != '\uFFFD' &&
                    ch.code !in 0x202A..0x202E &&
                    ch.code !in 0x2066..0x2069 &&
                    ch != '\u200E' && ch != '\u200F' &&
                    ch != '\uFEFF'
            }
            .replace(Regex("""\s+"""), " ")
            .trim()
            .trim('-', '–', '—', '|', '·', ' ')
        if (cleaned.isBlank()) return null
        // Station name may arrive bidi-wrapped from the
        // media metadata; compare unwrapped.
        val station = stationName.orEmpty()
            .filter { ch ->
                ch.code !in 0x202A..0x202E &&
                    ch.code !in 0x2066..0x2069 &&
                    ch != '\u200E' && ch != '\u200F' &&
                    ch != '\uFEFF'
            }
            .trim()
        if (station.isNotBlank() &&
            cleaned.equals(station, ignoreCase = true)
        ) {
            return null
        }
        return BidiTitle.cap(cleaned, MAX_TITLE_CHARS)
            .takeIf { it.isNotBlank() }
    }

    /**
     * The now-playing state after a title arrives for
     * [mediaId]: the new title, [current] itself when the
     * same title repeats for the same station (dedupe), or
     * null when the title is unusable or belongs to no
     * radio item. A title for a different mediaId replaces
     * the old one only when it is itself usable.
     */
    fun onTitle(
        current: RadioNowPlaying?,
        mediaId: String?,
        rawTitle: String?,
        stationName: String?,
    ): RadioNowPlaying? {
        if (mediaId.isNullOrBlank() ||
            !StreamRecoveryPolicy.isRadioMediaId(mediaId)
        ) {
            return null
        }
        val title = cleanTitle(rawTitle, stationName) ?: return null
        if (current != null &&
            current.mediaId == mediaId &&
            current.title == title
        ) {
            return current
        }
        return RadioNowPlaying(mediaId, title)
    }

    /**
     * True when [current] must clear: the live item is no
     * longer the station the title belongs to (station
     * change, stop, a song/preview/podcast took over), or
     * playback errored. Pausing the same station keeps it.
     */
    fun shouldClear(
        current: RadioNowPlaying?,
        liveMediaId: String?,
        hasError: Boolean,
    ): Boolean = current != null &&
        (hasError || liveMediaId != current.mediaId)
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
    /**
     * AI entry keys (v4.50 Core 9), loaded once per
     * queue build / insert so every MediaItem built
     * here carries the shared AiTagPolicy mark into
     * the notification, widget and Android Auto. A
     * failed read tags nothing extra; the durable
     * column still speaks in the mapper.
     */
    private fun aiTaggedKeys(): Set<Pair<String, String>> =
        runCatching {
            com.offerpk.musicdownloader.ai.AiTagPolicy
                .taggedKeys(
                    com.offerpk.musicdownloader.ai
                        .AiSongsStore(context).load().entries,
                )
        }.getOrDefault(emptySet())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var controller: MediaController? = null

    /** The in-flight [connect] attempt, if any — the connect guard. */
    private var connectJob: Job? = null

    /** The position polling loop, so [disconnect] can stop it. */
    private var pollingJob: Job? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    /**
     * How many REPEAT media-item transitions the player has
     * reported (v3.34): the same track wrapping under
     * repeat-one, an N-times repeat, or a one-track repeat-all
     * queue. The song id does not change on a wrap, so the
     * end-of-track sleep watcher needs this real signal.
     */
    private val _repeatWrapCount = MutableStateFlow(0L)
    val repeatWrapCount: StateFlow<Long> = _repeatWrapCount.asStateFlow()

    /**
     * True while the player sits in STATE_ENDED (the queue
     * finished on its last track, whose id stays current).
     * End-of-track sleep reads this instead of guessing from
     * position; cleared on any other playback state.
     */
    private val _playbackEnded = MutableStateFlow(false)
    val playbackEnded: StateFlow<Boolean> = _playbackEnded.asStateFlow()

    /**
     * Raw player state (v3.76), read-only for diagnostics:
     * Player.STATE_IDLE / BUFFERING / READY / ENDED as the
     * player last reported it. Nothing here drives playback;
     * consumers only read the number.
     */
    private val _playbackState =
        MutableStateFlow(Player.STATE_IDLE)
    val playbackState: StateFlow<Int> = _playbackState.asStateFlow()

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs.asStateFlow()

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs.asStateFlow()

    /**
     * Current playback speed (1f = normal). The podcast tab sets
     * 1x / 1.25x / 1.5x / 2x; local songs and previews always reset
     * it to 1x so a fast podcast never makes the music fast too.
     */
    private val _playbackSpeed = MutableStateFlow(1f)
    val playbackSpeed: StateFlow<Float> = _playbackSpeed.asStateFlow()

    /**
     * A speed chosen before the controller connected (e.g. resuming
     * a podcast at its saved speed). Applied as soon as the
     * connection lands instead of being overwritten by the player's
     * current speed.
     */
    private var desiredSpeed: Float? = null

    /**
     * True only while [desiredSpeed] has not reached the player
     * yet (chosen before connecting). Once applied, a reconnect
     * must adopt the player's real speed instead of re-imposing a
     * stale choice — e.g. an old podcast speed snapping a library
     * queue (whose per-category speed the service owns) back.
     */
    private var desiredSpeedPending: Boolean = false

    /**
     * An equalizer change made before the controller connected.
     * The command used to be dropped on the floor, so the saved
     * settings only took effect after the next change or restart.
     */
    private var pendingEqApply: Boolean = false

    /** Same remembered-before-connect rule for the 8D toggle. */
    private var pendingSurroundApply: Boolean = false

    /**
     * Sleep-timer armed state (v2.70), remembered before connect
     * and re-sent on every connect: the service must know a sleep
     * timer is armed so crossfade never fights its fade or
     * advances past an end-of-track stop. Null = never told.
     */
    private var sleepTimerArmed: Boolean? = null

    /**
     * Latest sleep-fade factor (or reset) chosen before
     * connect (v4.41), sent on connect after the armed
     * state so the service composes base x sleep x duck
     * from the first tick it can hear.
     */
    private var pendingSleepFadeFactor: Float? = null
    private var pendingSleepFadeReset: Boolean = false


    private val _queue = MutableStateFlow<List<Song>>(emptyList())
    val queue: StateFlow<List<Song>> = _queue.asStateFlow()

    /**
     * True while the shown queue is being rebuilt from the
     * live player timeline (v3.76): on connect, and after an
     * external controller (car, Bluetooth, another app
     * surface) edits the queue. The Up Next header shows an
     * indeterminate progress line while this is on, so a
     * queue that is still syncing never looks final. Owned
     * by the latest refresh generation — a stale refresh
     * finishing late never flips it.
     */
    private val _queueUpdating = MutableStateFlow(false)
    val queueUpdating: StateFlow<Boolean> =
        _queueUpdating.asStateFlow()

    /**
     * Generation of the latest [refreshFromController] run.
     * Each run captures its generation; a run that finishes
     * after a newer one started discards its result instead
     * of overwriting the newer queue. Main-thread only, like
     * every other queue field here.
     */
    private var queueRefreshGeneration: Long = 0L

    /** Pending debounced timeline refresh, if any. */
    private var queueSyncDebounceJob: Job? = null

    /**
     * Tag on the live queue (v3.70 Boundary, v3.71 live
     * truth): "autodj:5" / "aiarc:3" / null, derived from
     * the live items themselves — set when a queue loads,
     * re-derived on reconnect / transition / timeline change
     * (a service-started Bluetooth/resumption queue included),
     * cleared by previews/podcasts/radio and by an explicit
     * queue-edit exit, so the shuffle and Auto-DJ active
     * state always describe the queue really playing.
     */
    private val _queueTag = MutableStateFlow<String?>(null)
    val queueTag: StateFlow<String?> = _queueTag.asStateFlow()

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

    /** Live radio station playing right now (v3.58), or null. */
    private val _radio = MutableStateFlow<RadioStation?>(null)
    val radio: StateFlow<RadioStation?> = _radio.asStateFlow()

    /**
     * ICY now-playing title for the live station (v4.34),
     * bound to its mediaId, or null. Published by the
     * service in merged session extras; cleared on station
     * change, stop, error, or anything else taking over.
     * Display only — never history, taste, library, or a
     * category signal, and the media item is never replaced
     * for it (notification keeps the station name).
     */
    private val _radioNowPlaying =
        MutableStateFlow<RadioNowPlaying?>(null)
    val radioNowPlaying: StateFlow<RadioNowPlaying?> =
        _radioNowPlaying.asStateFlow()

    private fun clearRadioNowPlaying() {
        _radioNowPlaying.value = null
    }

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

    /**
     * Service-side repeat counter state (target / completed / badge),
     * observed from the media session extras. Counting happens in
     * [PlaybackService] from player transitions, so it stays accurate
     * screen-locked, backgrounded, and in the car; this flow is only
     * the UI's window onto it, refreshed on connect and on every
     * change the service publishes.
     */
    private val _repeatState = MutableStateFlow(RepeatCounterState())
    val repeatState: StateFlow<RepeatCounterState> =
        _repeatState.asStateFlow()

    /**
     * A repeat target chosen before the controller connected. Sent on
     * connect only if the service has no count of its own — a count
     * already running in the service (e.g. started before the UI was
     * recreated) always wins over a stale UI choice.
     */
    private var desiredRepeatTarget: Pair<Int, Int>? = null

    /** Fallback repeat mode chosen before the controller connected. */
    private var desiredRepeatFallback: Int? = null

    /** v4.18: favourite heart / titles never show stale. */
    fun refreshDisplayFromLibrary(fresh: List<Song>) {
        val merged = QueueSyncPolicy.freshDisplay(_queue.value, fresh)
        if (merged != _queue.value) _queue.value = merged
        _currentSong.value?.let { current ->
            val one = QueueSyncPolicy.freshDisplay(
                listOf(current), fresh,
            ).firstOrNull()
            if (one != null && one != current) {
                _currentSong.value = one
            }
        }
    }

    /** Watches library deletes so the queue never keeps a deleted song. */
    private var deleteWatcherJob: Job? = null

    init {
        startDeleteWatcher()
    }

    private fun startDeleteWatcher() {
        if (deleteWatcherJob?.isActive == true) return
        deleteWatcherJob = scope.launch {
            repository.deletedSongIds.collect { songId ->
                removeSongFromQueue(songId)
            }
        }
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun connect() {
        startDeleteWatcher()
        // Guard against a second connect while one is already in
        // flight: controller/_isConnected only flip after buildAsync
        // completes, so checking those alone let two connect() calls
        // build two controllers and start two polling loops.
        if (controller != null || connectJob?.isActive == true) return
        connectJob = scope.launch {
            var built: MediaController? = null
            var handedOff = false
            try {
                val token = SessionToken(
                    context,
                    ComponentName(context, PlaybackService::class.java),
                )
                val future = MediaController.Builder(context, token).buildAsync()
                // Assign inside the IO block: if disconnect() cancels
                // us while future.get() blocks, withContext throws
                // instead of returning the controller, and a plain
                // `val built = withContext(...)` would leak it
                // unreleased.
                withContext(Dispatchers.IO) { built = future.get() }
                val newController = built ?: return@launch
                if (!isActive) {
                    // disconnect() ran while connecting — do not
                    // resurrect the connection behind its back.
                    newController.release()
                    return@launch
                }
                controller = newController
                handedOff = true
                newController.addListener(ControllerListener())
                _isConnected.value = true
                refreshFromController()
                if (pendingEqApply) {
                    pendingEqApply = false
                    applyEqualizer()
                }
                if (pendingSurroundApply) {
                    pendingSurroundApply = false
                    applySurround8d()
                }
                sleepTimerArmed?.let { setSleepTimerArmed(it) }
                if (pendingSleepFadeReset) {
                    resetSleepFadeVolume()
                } else {
                    pendingSleepFadeFactor?.let {
                        applySleepFadeFactor(it)
                    }
                }
                flushDesiredRepeat()
                startPositionPolling()
            } catch (e: CancellationException) {
                // disconnect() during connect: release whatever was
                // built but never handed off (a handed-off controller
                // is released by disconnect() itself) and stay down.
                if (!handedOff) built?.release()
                throw e
            } catch (_: Exception) {
                // The service could not start (e.g. first launch race) —
                // the next connect attempt retries. Nothing to show the user.
                built?.let {
                    if (controller === it) controller = null
                    it.release()
                }
                _isConnected.value = false
            } finally {
                // Only clear our own job: after a disconnect/reconnect
                // this slot may already hold the newer attempt.
                if (connectJob === coroutineContext[Job]) connectJob = null
            }
        }
    }

    fun disconnect() {
        // Cancel first: a connect still in flight must not complete
        // after this, and the polling loop must not outlive the
        // connection (it used to spin forever on a null controller,
        // and every reconnect added another loop).
        connectJob?.cancel()
        connectJob = null
        pollingJob?.cancel()
        pollingJob = null
        deleteWatcherJob?.cancel()
        deleteWatcherJob = null
        // No queue sync outlives the connection: cancel the
        // debounced refresh and invalidate any in-flight one
        // so its late result can never land after disconnect.
        queueSyncDebounceJob?.cancel()
        queueSyncDebounceJob = null
        queueRefreshGeneration++
        _queueUpdating.value = false
        // Reconnect re-reads the merged session extras; a
        // title from the old connection never lingers.
        clearRadioNowPlaying()
        controller?.release()
        controller = null
        _isConnected.value = false
    }

    /**
     * Load and play [songs]. Returns false when not
     * connected or nothing is playable — callers must not
     * claim an Auto-DJ/Arc queue is active on a failure
     * (v3.70 Boundary).
     */
    fun playQueue(
        songs: List<Song>,
        startIndex: Int = 0,
        startPositionMs: Long = 0L,
        queueSource: String? = null,
    ): Boolean = setQueue(
        songs, startIndex, startPositionMs,
        autoPlay = true, queueSource = queueSource,
    )

    /**
     * Rebuild the live queue in a new order/tag while
     * preserving play intent exactly (v3.75): live position
     * (never the polled copy, which goes stale while
     * paused), playWhenReady (buffering/focus-paused keeps
     * wanting to play), and an ended queue stays ended.
     * No pause-after blip: autoPlay is decided before the
     * items are set.
     */
    fun rebuildQueuePreservingIntent(
        songs: List<Song>,
        startIndex: Int,
        queueSource: String? = null,
    ): Boolean {
        val c = controller ?: return false
        return setQueue(
            songs,
            startIndex = startIndex,
            startPositionMs = c.currentPosition.coerceAtLeast(0L),
            autoPlay = QueueRebuildPolicy.autoPlay(
                c.playWhenReady,
                c.playbackState == Player.STATE_ENDED,
            ),
            queueSource = queueSource,
        )
    }

    /**
     * Load a restored session queue (v2.57). With [autoPlay] false
     * the queue comes back paused at the saved track and position —
     * restoring must never start the music by itself; playWhenReady
     * is cleared before the items are set so there is not even a
     * blip of sound. [autoPlay] true is only for the user's own
     * explicit auto-resume / car choices. Returns false when not
     * connected or nothing in the queue can play any more.
     */
    fun restoreQueue(
        songs: List<Song>,
        startIndex: Int,
        startPositionMs: Long,
        autoPlay: Boolean,
        queueSource: String? = null,
    ): Boolean = setQueue(
        songs, startIndex, startPositionMs, autoPlay,
        queueSource = queueSource,
    )

    private fun setQueue(
        songs: List<Song>,
        startIndex: Int,
        startPositionMs: Long,
        autoPlay: Boolean,
        queueSource: String? = null,
    ): Boolean {
        val c = controller ?: return false
        // Songs whose file was deleted outside the app can never
        // play — keep them out of the queue so playback does not get
        // stuck on one. Their library rows stay (marked in the UI).
        // Final category boundary (v3.86, order v3.95):
        // validate the ORIGINAL strict tagged queue whole
        // before the missing-file filter, so a foreign or
        // unknown track with a missing file cannot be
        // silently dropped and the rest load with the tag.
        // Untagged intentional mixed playlists untouched.
        if (!CategoryBoundaryValidator.allows(
                songs, queueSource,
            )
        ) {
            return false
        }
        val playable = songs.filter { repository.audioFileExists(it) }
        if (playable.isEmpty()) return false
        val startSong = songs.getOrNull(startIndex)
        // Duplicate entries keep their occurrence: the saved
        // current track may be the second copy of a song in the
        // queue, and landing on the first copy would lose the
        // tracks between them from the up-next order.
        val occurrence = if (startSong == null) {
            0
        } else {
            songs.take(startIndex.coerceAtLeast(0))
                .count { it.id == startSong.id }
        }
        val candidates = playable.indices.filter {
            playable[it].id == startSong?.id
        }
        val newStartIndex = candidates.getOrNull(occurrence)
            ?: candidates.firstOrNull() ?: 0
        // The resume position only belongs to the requested start
        // song; if that song is missing, start the next one cleanly.
        val newStartPositionMs =
            if (playable.getOrNull(newStartIndex)?.id == startSong?.id) {
                startPositionMs
            } else {
                0L
            }
        _preview.value = null
        _podcast.value = null
        _radio.value = null
        clearRadioNowPlaying()
        _playerError.value = null
        // Only a strict Auto-DJ/Arc tag is a live queue tag;
        // any other source (a library node, a forged value)
        // reads as a plain queue here exactly as in the
        // service's crossfade/session decisions.
        _queueTag.value =
            LiveQueueTagPolicy.restoreQueueSource(queueSource)
        _queue.value = playable
        _currentIndex.value = newStartIndex
        _currentSong.value = playable.getOrNull(newStartIndex)
        // No speed reset here: the service applies the saved
        // per-category speed on the track transition, so starting
        // a Naat queue cannot inherit a Songs (or podcast) speed
        // and a saved category speed survives a new queue. The old
        // reset to 1x silently discarded the equalizer screen's
        // saved speed on every queue start.
        desiredSpeed = null
        desiredSpeedPending = false
        c.playWhenReady = autoPlay
        c.setMediaItems(
            aiTaggedKeys().let { aiKeys ->
                playable.map {
                    it.toMediaItem(
                        queueSource,
                        aiTaggedKeys = aiKeys,
                    )
                }
            },
            newStartIndex,
            newStartPositionMs,
        )
        c.prepare()
        if (autoPlay) {
            c.play()
        } else {
            c.pause()
            _isPlaying.value = false
            _positionMs.value = newStartPositionMs.coerceAtLeast(0L)
        }
        return true
    }

    /**
     * Streams one song for a listen-before-download preview. It is a
     * single item with repeat off — when it ends, it ends. Starting a
     * local queue (or a new preview) replaces it.
     */
    fun playPreview(track: PreviewTrack, startPositionMs: Long = 0L) {
        val c = controller ?: return
        _preview.value = track
        _podcast.value = null
        _radio.value = null
        clearRadioNowPlaying()
        _playerError.value = null
        _currentSong.value = null
        _queueTag.value = null
        _queue.value = emptyList()
        _currentIndex.value = 0
        setPlaybackSpeed(1f)
        // A stream must not inherit a counted repeat: cancel in the
        // service first, then set repeat-off for the preview itself.
        cancelRepeatCounter()
        desiredRepeatTarget = null
        c.repeatMode = Player.REPEAT_MODE_OFF
        // startPositionMs resumes a re-resolved (expired) preview
        // where it stopped; clamped so a stale point past the end
        // can never reach the player.
        c.setMediaItem(
            track.toPreviewMediaItem(),
            StreamRecoveryPolicy.clampSeek(
                startPositionMs, track.durationSec * 1000L,
            ),
        )
        c.prepare()
        c.play()
    }

    /** Stops a preview and clears it — nothing is left behind. */
    fun stopPreview() {
        _preview.value = null
        _playerError.value = null
        _positionMs.value = 0L
        _durationMs.value = 0L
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
    fun playPodcast(
        track: PreviewTrack,
        startPositionMs: Long = 0L,
        podcastCategory: String? = null,
    ) {
        val c = controller ?: return
        _podcast.value = track
        _preview.value = null
        _radio.value = null
        clearRadioNowPlaying()
        _playerError.value = null
        _currentSong.value = null
        _queueTag.value = null
        _queue.value = emptyList()
        _currentIndex.value = 0
        // Keep the current speed: a resumed podcast (or one whose
        // expired stream was just re-resolved) stays at the speed
        // the user picked instead of snapping back to 1x. Remember
        // it as the desired speed too, so a controller reconnect
        // (which re-applies desiredSpeed) cannot snap it back to a
        // stale 1x left over from a preview or a local song.
        _playbackSpeed.value = c.playbackParameters.speed
        desiredSpeed = c.playbackParameters.speed
        desiredSpeedPending = false
        cancelRepeatCounter()
        desiredRepeatTarget = null
        c.repeatMode = Player.REPEAT_MODE_OFF
        c.setMediaItem(
            track.toPodcastMediaItem(
                podcastCategory = podcastCategory,
            ),
            StreamRecoveryPolicy.clampSeek(
                startPositionMs, track.durationSec * 1000L,
            ),
        )
        c.prepare()
        c.play()
    }

    /** Stops a podcast and clears it — nothing is left behind. */
    fun stopPodcast() {
        _podcast.value = null
        _playerError.value = null
        _positionMs.value = 0L
        _durationMs.value = 0L
        controller?.stop()
    }

    /**
     * Streams a live radio station (v3.58) through the same
     * MediaSession player, so background, lock screen, Car Mode
     * and Sleep Timer keep working. Single item, repeat off.
     */
    fun playRadio(station: RadioStation) {
        val c = controller ?: return
        _radio.value = station
        clearRadioNowPlaying()
        _preview.value = null
        _podcast.value = null
        _playerError.value = null
        _currentSong.value = null
        _queueTag.value = null
        _queue.value = emptyList()
        _currentIndex.value = 0
        setPlaybackSpeed(1f)
        cancelRepeatCounter()
        desiredRepeatTarget = null
        c.repeatMode = Player.REPEAT_MODE_OFF
        // Purani stream pehle band + release (v3.82): a live
        // stream left buffering under the new station caused
        // overlap/ghosting and switches that never landed.
        c.stop()
        c.clearMediaItems()
        _isPlaying.value = false
        _playbackState.value = Player.STATE_BUFFERING
        c.setMediaItem(station.toRadioMediaItem())
        c.prepare()
        c.play()
    }

    fun stopRadio() {
        _radio.value = null
        clearRadioNowPlaying()
        _playerError.value = null
        _positionMs.value = 0L
        _durationMs.value = 0L
        _isPlaying.value = false
        controller?.stop()
        controller?.clearMediaItems()
    }

    /**
     * Re-derive the live queue tag from the controller's
     * items (v3.71): a queue the service started itself
     * (Bluetooth auto-play, media-button play, resumption)
     * or an external controller edited is described by its
     * items, never by a remembered flag.
     */
    private fun syncLiveQueueTag(c: MediaController) {
        _queueTag.value = LiveQueueTagPolicy.derive(
            (0 until c.mediaItemCount).map { index ->
                c.getMediaItemAt(index).mediaMetadata.extras
                    ?.getString(EXTRA_QUEUE_SOURCE)
            },
        )
    }

    /**
     * Explicit exit from a tagged queue before a queue edit
     * (v3.71): rebuild the exact same queue without the
     * Auto-DJ/Arc tag — same track, position and play state,
     * like Stop Auto-DJ — so the edit that follows can never
     * silently break the planned order/membership while the
     * queue still wears the tag (and the Auto-DJ active
     * state, derived from the tag, turns off truthfully).
     * Returns false, changing nothing, when the live queue
     * cannot be rebuilt exactly (UI/service queue mismatch
     * or a track whose file is gone would shift the edit's
     * indices): the edit is refused rather than applied to
     * a different queue than the user sees.
     */
    private fun exitTaggedQueueForEdit(c: MediaController): Boolean {
        if (_queueTag.value == null) return true
        val queue = _queue.value
        if (queue.isEmpty() || queue.size != c.mediaItemCount) {
            return false
        }
        val liveIds = (0 until c.mediaItemCount).map { index ->
            c.getMediaItemAt(index).mediaId.toLongOrNull()
        }
        if (liveIds != queue.map { it.id }) return false
        if (queue.any { !repository.audioFileExists(it) }) {
            return false
        }
        val index = c.currentMediaItemIndex
            .coerceIn(0, queue.lastIndex)
        // Preserve play intent exactly: a buffering queue
        // keeps wanting to play, a paused/focus-paused queue
        // stays paused, and an ended queue never restarts
        // just because the user edited it.
        val wasPlaying = c.playWhenReady &&
            c.playbackState != Player.STATE_ENDED
        val rebuilt = setQueue(
            queue,
            startIndex = index,
            startPositionMs = c.currentPosition.coerceAtLeast(0L),
            autoPlay = wasPlaying,
            queueSource = null,
        )
        if (!rebuilt) return false
        return _queueTag.value == null &&
            _queue.value.map { it.id } == queue.map { it.id }
    }

    /**
     * Insert [song] right after the current track (Play Next).
     * Refused (false) when the playing queue is one section and
     * [song] is another — Play Next must not smuggle a Naat into
     * a Songs queue or the reverse, and that refusal leaves a
     * tagged queue untouched. An intentionally mixed playlist
     * queue accepts any track exactly as assembled. Inserting
     * into an Auto-DJ/Arc queue is the user's explicit exit
     * from it (tag cleared first, then the insert). With
     * nothing queued the song simply starts as its own
     * one-track queue.
     */
    fun playNext(song: Song): Boolean {
        val c = controller ?: return false
        // Missing-file tracks never enter the queue (v3.75):
        // setQueue already filters them, insert must too, or
        // playback error-skips at that row with no reason.
        if (!repository.audioFileExists(song)) return false
        if (_queue.value.isEmpty() || _preview.value != null ||
            _podcast.value != null || _radio.value != null
        ) {
            return playQueue(listOf(song))
        }
        // Stale-identity guard (v3.79): insert only into
        // the queue still live in the player.
        if (!QueueEditGuardPolicy.canInsert(
                liveMediaItemCount = c.mediaItemCount,
                liveIds = liveQueueIds(c),
                shownQueueIds = _queue.value.map { it.id },
                liveCurrentIndex = c.currentMediaItemIndex,
                shownCurrentIndex = _currentIndex.value,
            )
        ) {
            scheduleQueueSyncFromTimeline(c)
            return false
        }
        val decision = QueueEditPolicy.decide(
            _queueTag.value,
            QueueEditKind.INSERT,
            insertCategoryAllowed =
                canInsertIntoQueue(_queue.value, song),
        )
        if (decision == QueueEditDecision.REFUSE_CATEGORY) {
            return false
        }
        if (decision == QueueEditDecision.EXIT_TAG_THEN_EDIT &&
            !exitTaggedQueueForEdit(c)
        ) {
            return false
        }
        val at = (_currentIndex.value + 1).coerceAtMost(_queue.value.size)
        c.addMediaItem(
            at,
            song.toMediaItem(aiTaggedKeys = aiTaggedKeys()),
        )
        _queue.value = _queue.value.toMutableList().apply { add(at, song) }
        return true
    }

    /** Append [song] to the end of the queue. Same guard as [playNext]. */
    fun addToQueue(song: Song): Boolean {
        val c = controller ?: return false
        if (!repository.audioFileExists(song)) return false
        if (_queue.value.isEmpty() || _preview.value != null ||
            _podcast.value != null || _radio.value != null
        ) {
            return playQueue(listOf(song))
        }
        // Stale-identity guard (v3.79): insert only into
        // the queue still live in the player.
        if (!QueueEditGuardPolicy.canInsert(
                liveMediaItemCount = c.mediaItemCount,
                liveIds = liveQueueIds(c),
                shownQueueIds = _queue.value.map { it.id },
                liveCurrentIndex = c.currentMediaItemIndex,
                shownCurrentIndex = _currentIndex.value,
            )
        ) {
            scheduleQueueSyncFromTimeline(c)
            return false
        }
        val decision = QueueEditPolicy.decide(
            _queueTag.value,
            QueueEditKind.INSERT,
            insertCategoryAllowed =
                canInsertIntoQueue(_queue.value, song),
        )
        if (decision == QueueEditDecision.REFUSE_CATEGORY) {
            return false
        }
        if (decision == QueueEditDecision.EXIT_TAG_THEN_EDIT &&
            !exitTaggedQueueForEdit(c)
        ) {
            return false
        }
        c.addMediaItem(
            song.toMediaItem(aiTaggedKeys = aiTaggedKeys()),
        )
        _queue.value = _queue.value + song
        return true
    }

    /**
     * Live song ids in player order (null for a non-library
     * item), for the stale-identity guard below — the same
     * reading exitTaggedQueueForEdit takes before a rebuild.
     */
    private fun liveQueueIds(c: MediaController): List<Long?> =
        (0 until c.mediaItemCount).map { index ->
            c.getMediaItemAt(index).mediaId.toLongOrNull()
        }

    /**
     * Move a queued track (Up Next reorder: drag handle or arrows).
     * Only tracks after the playing one may move, and only within
     * that range — the current track and the played history never
     * shift, so section isolation and car/Bluetooth Next/Previous
     * behaviour are untouched. Reordering an Auto-DJ/Arc queue
     * explicitly exits it first (its planned order is the
     * promise being changed); a refused exit moves nothing.
     *
     * Stale-identity guard (v3.78): before anything is
     * touched, the live player must still hold exactly the
     * shown queue (same count, same ids in order) with both
     * ends still after the player's own current index. A
     * queue an external controller edited, or playback that
     * advanced past the row, refuses the move and schedules
     * a sync from the timeline instead of moving a
     * different track than the one on screen.
     */
    fun moveQueueItem(from: Int, to: Int): Boolean {
        val c = controller ?: return false
        val queue = _queue.value
        if (!QueueEditGuardPolicy.canMove(
                liveMediaItemCount = c.mediaItemCount,
                liveIds = liveQueueIds(c),
                shownQueueIds = queue.map { it.id },
                liveCurrentIndex = c.currentMediaItemIndex,
                from = from,
                to = to,
            )
        ) {
            scheduleQueueSyncFromTimeline(c)
            return false
        }
        if (QueueEditPolicy.decide(
                _queueTag.value, QueueEditKind.MOVE,
            ) == QueueEditDecision.EXIT_TAG_THEN_EDIT &&
            !exitTaggedQueueForEdit(c)
        ) {
            return false
        }
        c.moveMediaItem(from, to)
        _queue.value = _queue.value.toMutableList()
            .apply { add(to, removeAt(from)) }
        _currentIndex.value =
            QueueEditGuardPolicy.currentIndexAfterEdit(
                liveCurrentIndex = c.currentMediaItemIndex,
                previousCurrentIndex = _currentIndex.value,
            )
        _currentSong.value =
            _queue.value.getOrNull(_currentIndex.value)
        return true
    }

    /**
     * Remove a queued track by position (not the playing one).
     * Removing from an Auto-DJ/Arc queue explicitly exits it
     * first; a refused exit removes nothing.
     *
     * Same stale-identity guard as [moveQueueItem] (v3.78):
     * the live player must still hold exactly the shown
     * queue with the row still upcoming in the player, or
     * the removal is refused and a timeline sync is
     * scheduled — a stale row index never removes a
     * different track than the one on screen.
     */
    fun removeQueueItem(index: Int): Boolean {
        val c = controller ?: return false
        if (!QueueEditGuardPolicy.canRemove(
                liveMediaItemCount = c.mediaItemCount,
                liveIds = liveQueueIds(c),
                shownQueueIds = _queue.value.map { it.id },
                liveCurrentIndex = c.currentMediaItemIndex,
                index = index,
            )
        ) {
            scheduleQueueSyncFromTimeline(c)
            return false
        }
        if (QueueEditPolicy.decide(
                _queueTag.value, QueueEditKind.REMOVE,
            ) == QueueEditDecision.EXIT_TAG_THEN_EDIT &&
            !exitTaggedQueueForEdit(c)
        ) {
            return false
        }
        c.removeMediaItem(index)
        _queue.value = _queue.value.toMutableList().apply { removeAt(index) }
        _currentIndex.value =
            QueueEditGuardPolicy.currentIndexAfterEdit(
                liveCurrentIndex = c.currentMediaItemIndex,
                previousCurrentIndex = _currentIndex.value,
            )
        _currentSong.value =
            _queue.value.getOrNull(_currentIndex.value)
        return true
    }

    /**
     * Undo one Up Next removal (v4.43): re-insert [song]
     * at the exact index/occurrence it left, only while
     * the queue still equals the removal snapshot
     * ([QueueRemoveUndoPolicy]) — any edit or advance
     * since refuses instead of duplicating a copy in the
     * wrong place. Same category/tag guards as Play Next;
     * the audio file and library row were never touched
     * by the removal and are not touched here either.
     */
    fun restoreQueueItem(
        song: Song,
        snapshot: QueueRemoveUndoPolicy.Snapshot,
    ): Boolean {
        val c = controller ?: return false
        if (song.id != snapshot.removedSongId) return false
        if (!repository.audioFileExists(song)) return false
        if (!QueueRemoveUndoPolicy.canUndo(
                snapshot = snapshot,
                liveMediaItemCount = c.mediaItemCount,
                liveIds = liveQueueIds(c),
                shownQueueIds = _queue.value.map { it.id },
                liveCurrentIndex = c.currentMediaItemIndex,
            )
        ) {
            scheduleQueueSyncFromTimeline(c)
            return false
        }
        val decision = QueueEditPolicy.decide(
            _queueTag.value,
            QueueEditKind.INSERT,
            insertCategoryAllowed =
                canInsertIntoQueue(_queue.value, song),
        )
        if (decision == QueueEditDecision.REFUSE_CATEGORY) {
            return false
        }
        if (decision == QueueEditDecision.EXIT_TAG_THEN_EDIT &&
            !exitTaggedQueueForEdit(c)
        ) {
            return false
        }
        // The tag exit rebuilds the queue; re-check the
        // snapshot before inserting into the rebuilt one.
        if (_queue.value.map { it.id } != snapshot.idsAfterRemoval ||
            _currentIndex.value != snapshot.currentIndex
        ) {
            return false
        }
        c.addMediaItem(
            snapshot.removedIndex,
            song.toMediaItem(aiTaggedKeys = aiTaggedKeys()),
        )
        _queue.value = _queue.value.toMutableList()
            .apply { add(snapshot.removedIndex, song) }
        return true
    }

    /**
     * Remove later duplicate copies from Up Next only
     * (v4.35), one guarded [removeQueueItem] at a time in
     * descending index order, so the stale-identity guard
     * and the Auto-DJ/Arc exit run for every removal and
     * the playing track, the history and the first upcoming
     * copy of each song always stay. Stops at the first
     * refused removal and returns how many really left;
     * a partial prune is reported as its true count, never
     * as the planned count.
     */
    fun pruneUpcomingDuplicates(): Int {
        val removals = QueueDuplicatePlanner.removalIndices(
            _queue.value.map { it.id },
            _currentIndex.value,
        )
        var removed = 0
        for (index in removals) {
            if (!removeQueueItem(index)) break
            removed++
        }
        return removed
    }

    /**
     * Drop everything after the current track. Clearing the
     * upcoming Auto-DJ/Arc tracks explicitly exits it first;
     * a refused exit clears nothing.
     */
    fun clearUpcoming(): Boolean {
        val c = controller ?: return false
        // Stale guard (v3.79): never clear by a shown index
        // the live player has moved past — that could drop
        // the track actually playing.
        if (!QueueEditGuardPolicy.canClearUpcoming(
                liveMediaItemCount = c.mediaItemCount,
                liveIds = liveQueueIds(c),
                shownQueueIds = _queue.value.map { it.id },
                liveCurrentIndex = c.currentMediaItemIndex,
                shownCurrentIndex = _currentIndex.value,
            )
        ) {
            scheduleQueueSyncFromTimeline(c)
            return false
        }
        val keep = c.currentMediaItemIndex + 1
        if (QueueEditPolicy.decide(
                _queueTag.value, QueueEditKind.CLEAR_UPCOMING,
            ) == QueueEditDecision.EXIT_TAG_THEN_EDIT &&
            !exitTaggedQueueForEdit(c)
        ) {
            return false
        }
        c.removeMediaItems(keep, c.mediaItemCount)
        _queue.value = _queue.value.take(keep)
        _currentIndex.value = c.currentMediaItemIndex
            .coerceIn(0, (_queue.value.size - 1).coerceAtLeast(0))
        _currentSong.value =
            _queue.value.getOrNull(_currentIndex.value)
        return true
    }

    /**
     * Jump to a queue position without rebuilding the queue.
     * Navigation, not an edit: an Auto-DJ/Arc queue keeps its
     * tag and its remaining planned order from there.
     */
    fun jumpToQueueIndex(index: Int): Boolean {
        val c = controller ?: return false
        // Stale guard (v3.79): seek only when the live
        // queue is still the shown queue.
        if (!QueueEditGuardPolicy.canJump(
                liveMediaItemCount = c.mediaItemCount,
                liveIds = liveQueueIds(c),
                shownQueueIds = _queue.value.map { it.id },
                index = index,
            )
        ) {
            scheduleQueueSyncFromTimeline(c)
            return false
        }
        c.seekTo(index, 0L)
        c.play()
        return true
    }

    fun togglePlayPause() {
        val c = controller ?: return
        // v4.12: intent, not isPlaying — buffering with
        // playWhenReady=true must pause on tap.
        if (PlayIntentPolicy.showsPause(
                c.playWhenReady, c.playbackState,
            )
        ) {
            c.pause()
        } else {
            c.play()
        }
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun applyEqualizer() {
        val c = controller
        if (c == null) {
            pendingEqApply = true
            return
        }
        c.sendCustomCommand(
            androidx.media3.session.SessionCommand(
                PlaybackService.COMMAND_APPLY_EQ, android.os.Bundle.EMPTY,
            ),
            android.os.Bundle.EMPTY,
        )
    }

    /**
     * Tell the service the saved 8D Bass toggle changed (v3.67).
     * A dedicated command, not the EQ one: it ramps both the
     * main and any crossfade overlap player without cancelling
     * a running fade. Safe before connecting — remembered and
     * sent on connect, like the equalizer apply.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun applySurround8d() {
        val c = controller
        if (c == null) {
            pendingSurroundApply = true
            return
        }
        c.sendCustomCommand(
            androidx.media3.session.SessionCommand(
                PlaybackService.COMMAND_APPLY_SURROUND_8D,
                android.os.Bundle.EMPTY,
            ),
            android.os.Bundle.EMPTY,
        )
    }

    /**
     * Tell the service whether a sleep timer is armed (v2.70).
     * Safe before connecting — the state is remembered and sent
     * on connect. Arming also cancels any crossfade already
     * running in the service and restores the listening volume.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun setSleepTimerArmed(armed: Boolean) {
        sleepTimerArmed = armed
        val c = controller ?: return
        c.sendCustomCommand(
            androidx.media3.session.SessionCommand(
                PlaybackService.COMMAND_SLEEP_TIMER_ARMED,
                android.os.Bundle.EMPTY,
            ),
            android.os.Bundle().apply {
                putBoolean(PlaybackService.ARG_SLEEP_TIMER_ARMED, armed)
            },
        )
    }

    /**
     * One sleep-fade tick (v4.41): only the factor
     * travels; the service owns the unducked base and
     * the duck state and writes base x sleep x duck.
     * Remembered before connect, like the armed state.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun applySleepFadeFactor(factor: Float) {
        val sleep = if (factor.isNaN()) {
            1f
        } else {
            factor.coerceIn(0f, 1f)
        }
        pendingSleepFadeFactor = sleep
        pendingSleepFadeReset = false
        val c = controller ?: return
        c.sendCustomCommand(
            androidx.media3.session.SessionCommand(
                PlaybackService.COMMAND_SLEEP_FADE,
                android.os.Bundle.EMPTY,
            ),
            android.os.Bundle().apply {
                putFloat(
                    PlaybackService.ARG_SLEEP_FADE_FACTOR, sleep,
                )
            },
        )
    }

    /**
     * End sleep-fade volume ownership (v4.41): the
     * service restores the unducked base, still ducked
     * while a duck is in force.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun resetSleepFadeVolume() {
        pendingSleepFadeFactor = null
        pendingSleepFadeReset = true
        val c = controller ?: return
        c.sendCustomCommand(
            androidx.media3.session.SessionCommand(
                PlaybackService.COMMAND_SLEEP_FADE,
                android.os.Bundle.EMPTY,
            ),
            android.os.Bundle().apply {
                putBoolean(
                    PlaybackService.ARG_SLEEP_FADE_RESET, true,
                )
            },
        )
    }

    fun setVolume(volume: Float) {
        controller?.volume = volume.coerceIn(0f, 1f)
    }

    /**
     * The volume playback is at right now (1 when not connected).
     * The sleep fade captures this before it starts lowering the
     * volume, so cancel/extend/end can restore exactly it.
     */
    fun currentVolume(): Float = controller?.volume?.coerceIn(0f, 1f) ?: 1f

    fun play() = controller?.play()
    fun pause() = controller?.pause()
    fun next() = controller?.seekToNextMediaItem()
    fun previous() = controller?.seekToPreviousMediaItem()

    /**
     * Transport truth for the mini player (v4.36): whether
     * Next / Previous can really do something on the queue
     * as shown, repeat- and shuffle-aware. Pure decision in
     * [TransportAvailabilityPolicy]; this only feeds it the
     * live queue, index and position.
     */
    fun transportAvailability(
        repeatMode: Int,
        shuffleEnabled: Boolean,
    ): TransportAvailabilityPolicy.Availability =
        TransportAvailabilityPolicy.availability(
            queueSize = _queue.value.size,
            currentIndex = _currentIndex.value,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            positionMs = _positionMs.value,
        )

    /** True while the player reports STATE_BUFFERING (v4.36). */
    fun isBuffering(): Boolean =
        _playbackState.value == Player.STATE_BUFFERING
    fun seekTo(positionMs: Long) {
        // Clamp into the item: a slider/seek past the end (or a
        // negative jump) must not put the player out of range,
        // which on a stream surfaces as a read-position error.
        val duration = controller?.duration ?: 0L
        val target = StreamRecoveryPolicy.clampSeek(positionMs, duration)
        controller?.seekTo(target)
        _positionMs.value = target
    }

    /**
     * Jump forward/back from where playback actually is right now
     * (podcast ±15s / ±30s buttons). Clamped to the start and, when
     * the duration is known, to the end. Uses the player's own
     * position, so it is exact even while paused.
     */
    fun seekBy(deltaMs: Long) {
        val c = controller ?: return
        val target = StreamRecoveryPolicy.clampSeek(
            c.currentPosition + deltaMs, c.duration,
        )
        c.seekTo(target)
        _positionMs.value = target
    }

    /**
     * Set playback speed (podcast 1x / 1.25x / 1.5x / 2x). Safe to
     * call before the controller connects — the speed is remembered
     * and applied when the connection lands.
     */
    fun setPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(MIN_SPEED, MAX_SPEED)
        desiredSpeed = clamped
        _playbackSpeed.value = clamped
        val c = controller
        if (c == null) {
            desiredSpeedPending = true
        } else {
            desiredSpeedPending = false
            c.setPlaybackSpeed(clamped)
        }
    }

    fun setRepeatAll(enabled: Boolean) {
        controller?.repeatMode =
            if (enabled) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
    }

    /** Set the player's repeat mode directly (off / all / one). */
    fun setRepeatMode(mode: Int) {
        controller?.repeatMode = mode
    }

    /**
     * Ask the service to count repeats of the current track:
     * [target] 0 = off, -1 = infinite, N = exactly N plays in total.
     * [fallbackRepeatMode] is the user's normal repeat mode, restored
     * by the service during the final counted play. Safe to call
     * before connecting — the choice is remembered and sent on
     * connect if the service has no count running.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun setRepeatTarget(target: Int, fallbackRepeatMode: Int) {
        // A counted repeat belongs to a library track only: while a
        // preview/podcast streams, refuse it outright instead of
        // storing it to attach to whatever plays next.
        if (_preview.value != null || _podcast.value != null) return
        val c = controller
        if (c == null) {
            desiredRepeatTarget = target to fallbackRepeatMode
            return
        }
        sendRepeatCommand(
            c,
            PlaybackService.COMMAND_SET_REPEAT_TARGET,
            Bundle().apply {
                putInt(PlaybackService.ARG_REPEAT_TARGET, target)
                putInt(PlaybackService.ARG_REPEAT_FALLBACK, fallbackRepeatMode)
            },
        )
    }

    /**
     * Update only the fallback repeat mode while a count is running
     * in the service; repeat-one stays in force until the final
     * counted play.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun setRepeatFallback(fallbackRepeatMode: Int) {
        val c = controller
        if (c == null) {
            desiredRepeatFallback = fallbackRepeatMode
            return
        }
        sendRepeatCommand(
            c,
            PlaybackService.COMMAND_SET_REPEAT_FALLBACK,
            Bundle().apply {
                putInt(PlaybackService.ARG_REPEAT_FALLBACK, fallbackRepeatMode)
            },
        )
    }

    /** Cancel the service counter without changing the repeat mode. */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    fun cancelRepeatCounter() {
        desiredRepeatTarget = null
        val c = controller ?: return
        sendRepeatCommand(
            c,
            PlaybackService.COMMAND_CANCEL_REPEAT_COUNTER,
            Bundle.EMPTY,
        )
    }

    private fun sendRepeatCommand(
        c: MediaController,
        action: String,
        args: Bundle,
    ) {
        val future = c.sendCustomCommand(
            androidx.media3.session.SessionCommand(action, Bundle.EMPTY),
            args,
        )
        // The service also publishes the new state in the session
        // extras; applying the result here keeps the badge instant
        // even if the extras update arrives a beat later.
        future.addListener(
            {
                runCatching { future.get() }.getOrNull()?.let { result ->
                    if (result.resultCode ==
                        androidx.media3.session.SessionResult.RESULT_SUCCESS
                    ) {
                        applySessionExtras(result.extras)
                    }
                }
            },
            ContextCompat.getMainExecutor(context),
        )
    }

    /** Send a pre-connect repeat choice, unless the service counts. */
    private fun flushDesiredRepeat() {
        if (controller == null) return
        if (_preview.value != null || _podcast.value != null) {
            desiredRepeatTarget = null
            desiredRepeatFallback = null
            return
        }
        val desired = desiredRepeatTarget
        desiredRepeatTarget = null
        if (desired != null && !_repeatState.value.isActive &&
            !_repeatState.value.finished
        ) {
            setRepeatTarget(desired.first, desired.second)
        }
        val fallback = desiredRepeatFallback
        desiredRepeatFallback = null
        if (fallback != null && _repeatState.value.isActive) {
            setRepeatFallback(fallback)
        }
    }

    /**
     * Apply one merged session-extras bundle (v4.34): the
     * repeat counter and the radio ICY title travel in the
     * same bundle, so neither publish can erase the other.
     * A bundle without the repeat key is not a session
     * bundle at all (an empty command result) and changes
     * nothing; a real session bundle without radio keys
     * means the service cleared the title.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun applySessionExtras(extras: Bundle) {
        if (!extras.containsKey(
                PlaybackService.EXTRA_REPEAT_TARGET,
            )
        ) {
            return
        }
        applyRepeatExtras(extras)
        applyRadioHealExtras(extras)
        val mediaId = extras.getString(
            PlaybackService.EXTRA_RADIO_NOW_PLAYING_MEDIA_ID,
        )
        val title = extras.getString(
            PlaybackService.EXTRA_RADIO_NOW_PLAYING_TITLE,
        )
        if (mediaId.isNullOrBlank() || title.isNullOrBlank()) {
            clearRadioNowPlaying()
            return
        }
        // MediaId-bound: a title for anything but the live
        // item (or the station the UI just started, whose
        // transition may not have landed yet) never shows.
        val liveMediaId = controller?.currentMediaItem?.mediaId
        val station = _radio.value
        val stationMediaId = station?.radioMediaId()
        if (mediaId != liveMediaId && mediaId != stationMediaId) {
            clearRadioNowPlaying()
            return
        }
        _radioNowPlaying.value = RadioNowPlayingPolicy.onTitle(
            current = _radioNowPlaying.value,
            mediaId = mediaId,
            rawTitle = title,
            stationName = station
                ?.takeIf { stationMediaId == mediaId }?.name,
        )
    }

    /**
     * Service-side radio heal outcome (v4.41): a healed
     * station's fresh URL is adopted by the shown
     * station (same media id only) and any stale error
     * clears; a station that could not be revived —
     * dead URL, or hung buffering past the watchdog —
     * becomes the player error whose existing EN/UR
     * message the UI already shows. Both are one-shot,
     * media-id-bound extras; another station's outcome
     * never touches this one.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun applyRadioHealExtras(extras: Bundle) {
        val liveMediaId = controller?.currentMediaItem?.mediaId
        val station = _radio.value
        val stationMediaId = station?.radioMediaId()
        val healedId = extras.getString(
            PlaybackService.EXTRA_RADIO_HEALED_MEDIA_ID,
        )
        val healedUrl = extras.getString(
            PlaybackService.EXTRA_RADIO_HEALED_STREAM_URL,
        )
        if (station != null && healedId != null &&
            healedId == stationMediaId &&
            !healedUrl.isNullOrBlank() &&
            healedUrl != station.streamUrl
        ) {
            _radio.value = station.copy(streamUrl = healedUrl)
            _playerError.value = null
        }
        val failedId = extras.getString(
            PlaybackService.EXTRA_RADIO_FAILED_MEDIA_ID,
        )
        if (failedId != null &&
            (failedId == liveMediaId ||
                failedId == stationMediaId)
        ) {
            val code = extras.getInt(
                PlaybackService.EXTRA_RADIO_FAILED_ERROR_CODE,
                androidx.media3.common.PlaybackException
                    .ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            )
            _playerError.value =
                androidx.media3.common.PlaybackException(
                    "radio station stopped",
                    null,
                    code,
                )
            clearRadioNowPlaying()
        }
    }

    /** Parse the service's counter state from session extras. */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun applyRepeatExtras(extras: Bundle) {
        if (!extras.containsKey(PlaybackService.EXTRA_REPEAT_TARGET)) return
        val trackId = extras.getLong(PlaybackService.EXTRA_REPEAT_TRACK_ID, -1L)
        _repeatState.value = RepeatCounterState(
            target = extras.getInt(PlaybackService.EXTRA_REPEAT_TARGET, 0),
            completed = extras.getInt(PlaybackService.EXTRA_REPEAT_COMPLETED, 0),
            trackId = trackId.takeIf { it >= 0 },
            finished = extras.getBoolean(
                PlaybackService.EXTRA_REPEAT_FINISHED, false,
            ),
            badge = extras.getString(PlaybackService.EXTRA_REPEAT_BADGE)
                ?: "Repeat: Off",
        )
    }

    /** Turn the player's own shuffle order on or off. */
    fun setShuffleEnabled(enabled: Boolean) {
        controller?.shuffleModeEnabled = enabled
    }

    /**
     * A song was deleted from the library: take it out of the queue
     * so it does not stay stuck in the mini-player. If it is the one
     * playing, move to the next song (wrapping to the first when
     * repeat-all is on); if there is no next song, stop cleanly
     * instead of leaving a dead song on screen. A preview / podcast
     * or an unrelated queue is never disturbed.
     */
    private fun removeSongFromQueue(songId: Long) {
        val c = controller
        val playlistIndices = c?.let { ctrl ->
            (0 until ctrl.mediaItemCount).filter { index ->
                ctrl.getMediaItemAt(index).mediaId == songId.toString()
            }
        }.orEmpty()
        val inQueue = _queue.value.any { it.id == songId }
        if (!inQueue && playlistIndices.isEmpty()) return

        if (c == null || playlistIndices.isEmpty()) {
            // Not connected, or the service queue does not hold this
            // song (e.g. a preview is playing): only fix the UI
            // state. Anything stale in the service queue is pruned
            // on the next connect (see refreshFromController).
            val remaining = _queue.value.filterNot { it.id == songId }
            _queue.value = remaining
            if (_currentSong.value?.id == songId) {
                val next = remaining.getOrNull(_currentIndex.value)
                    ?: remaining.lastOrNull()
                _currentSong.value = next
                _currentIndex.value =
                    next?.let { remaining.indexOf(it) } ?: 0
                _positionMs.value = 0L
                if (next == null) clearQueueState()
            } else {
                _currentSong.value?.let { current ->
                    _currentIndex.value =
                        remaining.indexOfFirst { it.id == current.id }
                            .takeIf { it >= 0 } ?: _currentIndex.value
                }
            }
            return
        }

        val wasCurrent = c.currentMediaItemIndex in playlistIndices
        val wasLast = wasCurrent &&
            c.currentMediaItemIndex == c.mediaItemCount - 1
        val wasPlaying = c.playWhenReady
        // Set when this removal is recovering from a player error
        // (e.g. the file vanished mid-queue): the player then needs
        // a fresh prepare() before the next song can play.
        val hadError = c.playerError != null
        val stopAtEnd = wasLast && c.repeatMode != Player.REPEAT_MODE_ALL
        when {
            // The deleted song is the whole queue: stop and clear,
            // so the mini-player disappears with it.
            playlistIndices.size == c.mediaItemCount -> {
                c.stop()
                c.clearMediaItems()
                clearQueueState()
                return
            }
            // Playing the last song with repeat-all: wrap to the
            // first song, then remove the deleted one behind it.
            wasLast && c.repeatMode == Player.REPEAT_MODE_ALL -> {
                c.seekTo(0, 0L)
                playlistIndices.sortedDescending()
                    .forEach { c.removeMediaItem(it) }
                if (wasPlaying) c.play()
            }
            // Playing the last song, no next song: remove it and
            // land paused at the start of the previous song rather
            // than replaying it or leaving the deleted one showing.
            wasLast -> {
                playlistIndices.sortedDescending()
                    .forEach { c.removeMediaItem(it) }
                c.pause()
                c.seekTo(c.currentMediaItemIndex, 0L)
                _isPlaying.value = false
            }
            // Any other position: removing the current item makes
            // the player advance to the next song by itself, keeping
            // its play/pause state; removing another item just
            // shifts the queue.
            else -> {
                playlistIndices.sortedDescending()
                    .forEach { c.removeMediaItem(it) }
            }
        }
        if (hadError && c.mediaItemCount > 0) {
            c.prepare()
            if (wasPlaying && !stopAtEnd) c.play()
        }

        val remaining = _queue.value.filterNot { it.id == songId }
        if (remaining.isEmpty()) {
            // The UI queue was not built yet (e.g. Bluetooth started
            // playback) — rebuild it from the service queue.
            if (c.mediaItemCount == 0) clearQueueState()
            else refreshFromController()
            return
        }
        _queue.value = remaining
        syncLiveQueueTag(c)
        _currentIndex.value =
            c.currentMediaItemIndex.coerceIn(0, remaining.lastIndex)
        _currentSong.value = remaining.getOrNull(_currentIndex.value)
        if (wasCurrent) {
            _positionMs.value = 0L
            _durationMs.value = c.duration.coerceAtLeast(0L)
        }
    }

    /** No queue, no current song — the mini-player hides itself. */
    private fun clearQueueState() {
        // Radio too (v3.79): an external stop must not
        // leave a stale station face in the UI.
        _radio.value = null
        clearRadioNowPlaying()
        _queue.value = emptyList()
        _queueTag.value = null
        _currentSong.value = null
        _currentIndex.value = 0
        _isPlaying.value = false
        _positionMs.value = 0L
        _durationMs.value = 0L
    }

    private fun startPositionPolling() {
        // One loop only: a reconnect must not stack a second loop on
        // top of a still-running one.
        if (pollingJob?.isActive == true) return
        pollingJob = scope.launch {
            while (isActive) {
                delay(POSITION_POLL_MS)
                // No controller means disconnected — stop instead of
                // spinning forever. disconnect() also cancels this
                // job; this is the safety net for any other path.
                val c = controller ?: break
                if (c.isPlaying) {
                    _positionMs.value = c.currentPosition.coerceAtLeast(0L)
                    _durationMs.value = c.duration.coerceAtLeast(0L)
                }
            }
        }
    }

    /**
     * Rebuild the queue from the controller (e.g. Bluetooth
     * auto-play started it, or an external controller edited
     * it). Generation-guarded (v3.76): every run supersedes
     * the one before, and a run whose captured ids no longer
     * match the live timeline when its library lookup lands
     * discards its result — starting a fresh refresh when
     * the shown queue does not already match the live one —
     * instead of overwriting a newer queue with a stale one.
     * [queueUpdating] stays on for exactly the latest run.
     */
    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private fun refreshFromController() {
        val generation = ++queueRefreshGeneration
        // A direct refresh makes any debounced one redundant.
        queueSyncDebounceJob?.cancel()
        queueSyncDebounceJob = null
        val c = controller
        if (c == null) {
            _queueUpdating.value = false
            return
        }
        _isPlaying.value = PlayIntentPolicy.showsPause(
            c.playWhenReady, c.playbackState,
        )
        _playbackState.value = c.playbackState
        _playbackEnded.value =
            c.playbackState == Player.STATE_ENDED
        // The service may have kept counting while the UI was gone:
        // adopt its counter state as-is.
        applySessionExtras(c.sessionExtras)
        val desired = desiredSpeed
        if (desired != null && desiredSpeedPending) {
            desiredSpeedPending = false
            c.setPlaybackSpeed(desired)
            _playbackSpeed.value = desired
        } else {
            // Already-applied or no choice: the player's speed is
            // the truth (the service may have set the category
            // speed while this controller was away).
            _playbackSpeed.value = c.playbackParameters.speed
        }
        _positionMs.value = c.currentPosition.coerceAtLeast(0L)
        _durationMs.value = c.duration.coerceAtLeast(0L)
        _currentIndex.value = c.currentMediaItemIndex.coerceAtLeast(0)
        if (c.mediaItemCount == 0) {
            _preview.value = null
            _podcast.value = null
            clearQueueState()
            _queueUpdating.value = false
            return
        }
        val mediaIds = (0 until c.mediaItemCount)
            .map { c.getMediaItemAt(it).mediaId }
        // Live tag truth (v3.71): a queue the service started
        // while the UI was gone (Bluetooth auto-play, play,
        // resumption) carries its Auto-DJ/Arc tag on its
        // items; derive it now, before the async rebuild, so
        // Auto-DJ active/shuffle never describe a stale queue.
        syncLiveQueueTag(c)
        // A preview / podcast / radio has a non-numeric id and
        // no library queue — leave its state alone, and no
        // queue sync is pending for it.
        if (mediaIds.all { StreamRecoveryPolicy.isStreamMediaId(it) } ||
            mediaIds.none { it.toLongOrNull() != null }
        ) {
            _queueUpdating.value = false
            return
        }
        val capturedIds = QueueSyncPolicy.numericIds(mediaIds)
        _queueUpdating.value = true
        scope.launch {
            try {
                val songsById = capturedIds.distinct()
                    .mapNotNull { id ->
                        repository.getSongById(id)?.let { id to it }
                    }
                    .toMap()
                // Songs deleted from the library while this
                // controller was not connected are still in
                // the service queue — prune them the same way
                // as a live delete. Pruning is part of this
                // refresh, so the ids expected live afterwards
                // are the captured ids minus the deleted ones;
                // anything else changing means the timeline
                // moved on while the lookup ran.
                capturedIds.filter { it !in songsById }
                    .distinct()
                    .forEach { removeSongFromQueue(it) }
                val expectedIds =
                    capturedIds.filter { it in songsById }
                val ctrl = controller
                if (ctrl == null) {
                    if (!QueueSyncPolicy.isStaleGeneration(
                            generation, queueRefreshGeneration,
                        )
                    ) {
                        _queueUpdating.value = false
                    }
                    return@launch
                }
                val liveMediaIds = (0 until ctrl.mediaItemCount)
                    .map { ctrl.getMediaItemAt(it).mediaId }
                val stale = QueueSyncPolicy.isStaleGeneration(
                    generation, queueRefreshGeneration,
                )
                if (stale ||
                    QueueSyncPolicy.numericIds(liveMediaIds) !=
                    expectedIds
                ) {
                    // Discard: a newer refresh owns the queue,
                    // or the player no longer holds the queue
                    // this result describes (our own edit/new
                    // queue, an external edit, a stream). A
                    // fresh refresh runs only when this run is
                    // still the latest (no newer run exists —
                    // that newer run IS the fresh refresh, and
                    // spawning another here would let two
                    // pending runs invalidate each other
                    // forever) and the shown queue still does
                    // not match the live timeline; when it
                    // already matches, the screen is truthful
                    // and sync is done.
                    if (!stale &&
                        QueueSyncPolicy.needsFreshRefresh(
                            expectedIds,
                            liveMediaIds,
                            _queue.value.map { it.id },
                        )
                    ) {
                        refreshFromController()
                    } else if (!stale) {
                        _queueUpdating.value = false
                    }
                    return@launch
                }
                if (ctrl.mediaItemCount == 0) {
                    clearQueueState()
                    _queueUpdating.value = false
                    return@launch
                }
                val songs = expectedIds.mapNotNull { songsById[it] }
                // Pruning deleted tracks may have changed the
                // live items; the tag follows them exactly.
                syncLiveQueueTag(ctrl)
                if (songs.isNotEmpty()) {
                    _queue.value = songs
                    _currentIndex.value = ctrl.currentMediaItemIndex
                        .coerceIn(0, songs.lastIndex)
                    _currentSong.value =
                        songs.getOrNull(_currentIndex.value)
                }
                _queueUpdating.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A failed library lookup must not strand the
                // updating indicator or crash playback; the
                // next timeline change/connect refreshes again.
                if (!QueueSyncPolicy.isStaleGeneration(
                        generation, queueRefreshGeneration,
                    )
                ) {
                    _queueUpdating.value = false
                }
            }
        }
    }

    /**
     * Timeline changed (v3.76): when the live ids no longer
     * match the shown queue — an external controller added,
     * removed, reordered or replaced tracks — rebuild the
     * shown queue from the player, debounced so a burst of
     * timeline events (a queue being set item by item, a
     * multi-remove) syncs once. Our own edits already match
     * the shown queue and skip, a stream timeline skips, and
     * a change back to the shown queue cancels the pending
     * sync. The policy is re-checked when the debounce
     * fires, against the timeline as it then stands.
     */
    private fun scheduleQueueSyncFromTimeline(c: MediaController) {
        val liveMediaIds = (0 until c.mediaItemCount)
            .map { c.getMediaItemAt(it).mediaId }
        if (!QueueSyncPolicy.shouldRefreshOnTimeline(
                liveMediaIds, _queue.value.map { it.id },
            )
        ) {
            queueSyncDebounceJob?.cancel()
            queueSyncDebounceJob = null
            return
        }
        queueSyncDebounceJob?.cancel()
        queueSyncDebounceJob = scope.launch {
            delay(QUEUE_SYNC_DEBOUNCE_MS)
            queueSyncDebounceJob = null
            val ctrl = controller ?: return@launch
            val liveNow = (0 until ctrl.mediaItemCount)
                .map { ctrl.getMediaItemAt(it).mediaId }
            if (QueueSyncPolicy.shouldRefreshOnTimeline(
                    liveNow, _queue.value.map { it.id },
                )
            ) {
                refreshFromController()
            }
        }
    }

    private inner class ControllerListener :
        Player.Listener, MediaController.Listener {
        override fun onExtrasChanged(
            controller: MediaController,
            extras: Bundle,
        ) {
            applySessionExtras(extras)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val c = controller
            _isPlaying.value = if (c != null) {
                PlayIntentPolicy.showsPause(
                    c.playWhenReady, c.playbackState,
                )
            } else {
                isPlaying
            }
        }

        override fun onPlayWhenReadyChanged(
            playWhenReady: Boolean,
            reason: Int,
        ) {
            val c = controller ?: return
            _isPlaying.value = PlayIntentPolicy.showsPause(
                playWhenReady, c.playbackState,
            )
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            // Paused seek from car/lock-screen (v3.75): the
            // poll only runs while playing, so without this
            // the shown position stayed stale and a queue
            // rebuild jumped backwards.
            val c = controller ?: return
            _positionMs.value =
                newPosition.positionMs.coerceAtLeast(0L)
            _durationMs.value = c.duration.coerceAtLeast(0L)
            _currentIndex.value =
                c.currentMediaItemIndex.coerceAtLeast(0)
        }

        override fun onPlaybackParametersChanged(
            playbackParameters: PlaybackParameters,
        ) {
            _playbackSpeed.value = playbackParameters.speed
        }

        override fun onTimelineChanged(
            timeline: androidx.media3.common.Timeline,
            reason: Int,
        ) {
            // Queue set/added/removed/reordered — including
            // by an external controller: the live tag follows
            // the items as they now stand (an untagged insert
            // into a tagged queue ends the tag truthfully).
            val c = controller ?: return
            if (c.mediaItemCount == 0) {
                _queueTag.value = null
            } else {
                syncLiveQueueTag(c)
            }
            // The shown queue itself follows the timeline too
            // (v3.76): an external edit rebuilds it debounced,
            // our own already-shown edit and streams skip.
            scheduleQueueSyncFromTimeline(c)
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                _repeatWrapCount.value += 1
            }
            // ICY title belongs to its station only (v4.34):
            // any other item taking over clears it at once,
            // before the service's extras update arrives.
            if (RadioNowPlayingPolicy.shouldClear(
                    _radioNowPlaying.value,
                    mediaItem?.mediaId,
                    hasError = false,
                )
            ) {
                clearRadioNowPlaying()
            }
            val c = controller ?: return
            _currentIndex.value = c.currentMediaItemIndex.coerceAtLeast(0)
            _positionMs.value = 0L
            _durationMs.value = c.duration.coerceAtLeast(0L)
            // The tag describes the queue now playing, even
            // when an external controller set it.
            if (c.mediaItemCount == 0) {
                _queueTag.value = null
            } else {
                syncLiveQueueTag(c)
            }
            if (mediaItem == null) {
                // The playlist was emptied (e.g. Stop from the
                // notification) — no stream is playing any more,
                // and no song should stay stuck in the mini-player.
                // Guard on the playlist really being empty, in case
                // a new queue was set before this callback arrived.
                if (c.mediaItemCount == 0) {
                    _podcast.value = null
                    _preview.value = null
                    _radio.value = null
                    clearRadioNowPlaying()
                    clearQueueState()
                }
                return
            }
            // Stream ids (preview:/podcast:) are not library songs:
            // no current-song lookup, queue or history for them.
            if (StreamRecoveryPolicy.isStreamMediaId(mediaItem.mediaId)) {
                _currentSong.value = null
                return
            }
            val id = mediaItem.mediaId.toLongOrNull() ?: return
            scope.launch {
                val song = repository.getSongById(id)
                // Playback may have moved on while the lookup ran.
                if (controller?.currentMediaItem?.mediaId != id.toString()) {
                    return@launch
                }
                if (song == null) {
                    // Deleted from the library but still in the
                    // service queue — drop it and move on.
                    removeSongFromQueue(id)
                } else {
                    _currentSong.value = song
                }
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            _playbackState.value = playbackState
            controller?.let { c ->
                _isPlaying.value = PlayIntentPolicy.showsPause(
                    c.playWhenReady, playbackState,
                )
            }
            _playbackEnded.value =
                playbackState == Player.STATE_ENDED
            if (playbackState == Player.STATE_READY) {
                _durationMs.value = controller?.duration?.coerceAtLeast(0L) ?: 0L
                _playerError.value = null
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // A failed station keeps no now-playing title
            // (v4.34); a recovered stream earns a fresh one.
            if (RadioNowPlayingPolicy.shouldClear(
                    _radioNowPlaying.value,
                    controller?.currentMediaItem?.mediaId,
                    hasError = true,
                )
            ) {
                clearRadioNowPlaying()
            }
            val song = _currentSong.value
            if (song != null && !repository.audioFileExists(song)) {
                // The file was deleted outside the app while this
                // song sat in the queue — drop it and move on
                // instead of leaving the player stuck on it. (A
                // preview / podcast has no current song, so its
                // error handling below is untouched.)
                _playerError.value = null
                removeSongFromQueue(song.id)
            } else {
                _playerError.value = error
            }
        }
    }

    companion object {
        private const val POSITION_POLL_MS = 500L

        /** Burst window for external timeline queue edits. */
        private const val QUEUE_SYNC_DEBOUNCE_MS = 250L
        private const val MIN_SPEED = 0.25f
        private const val MAX_SPEED = 4f
    }
}


/**
 * Play/pause intent (v4.12): buffering or ready with
 * playWhenReady shows Pause and pauses on tap; idle/
 * ended or paused intent shows Play. Media3 states:
 * 1 idle, 2 buffering, 3 ready, 4 ended.
 */
object PlayIntentPolicy {
    fun showsPause(
        playWhenReady: Boolean,
        playbackState: Int,
    ): Boolean = playWhenReady &&
        (playbackState == 2 || playbackState == 3)

    /** STATE_BUFFERING (2) only; idle/ready/ended never spin. */
    fun isBuffering(playbackState: Int): Boolean =
        playbackState == 2
}

/**
 * Next / Previous truth (v4.36), mirroring what
 * seekToNextMediaItem / seekToPreviousMediaItem really do
 * on this app's queue:
 *  - a next item exists before the last track, and repeat
 *    ALL wraps from the last track back to the first (a
 *    one-track repeat-all queue restarts that track);
 *  - repeat ONE never invents a next item: a manual Next
 *    at the last track does nothing, so it reads disabled;
 *  - shuffle only changes the queue's order (the queue is
 *    built shuffled, the player's own shuffle stays off),
 *    so it never creates or removes a next/previous item;
 *  - Previous restart nuance: past
 *    [RESTART_THRESHOLD_MS] (the player's default
 *    max-seek-to-previous window) a Previous tap restarts
 *    the current track instead of going back, and at the
 *    first track with no wrap it still restarts from any
 *    position past zero — so Previous is only truly dead
 *    at the first track, position zero, repeat not ALL.
 * Repeat modes are the Media3 ints: 0 off, 1 one, 2 all.
 * An empty queue or an index outside it has neither.
 */
object TransportAvailabilityPolicy {

    /** Player default maxSeekToPreviousPosition. */
    const val RESTART_THRESHOLD_MS: Long = 3_000L

    data class Availability(
        /** A next item (or repeat-all wrap) really exists. */
        val hasNext: Boolean,
        /** A previous item (or repeat-all wrap) exists. */
        val hasPrevious: Boolean,
        /**
         * A Previous tap restarts the current track rather
         * than landing on a previous one.
         */
        val previousRestarts: Boolean,
    ) {
        /** Previous does something (go back or restart). */
        val previousEnabled: Boolean
            get() = hasPrevious || previousRestarts
    }

    fun availability(
        queueSize: Int,
        currentIndex: Int,
        repeatMode: Int,
        shuffleEnabled: Boolean,
        positionMs: Long,
    ): Availability {
        if (queueSize <= 0 ||
            currentIndex !in 0 until queueSize
        ) {
            return Availability(
                hasNext = false,
                hasPrevious = false,
                previousRestarts = false,
            )
        }
        // Shuffle is order-only here (see class doc):
        // callers pass the real mode, and it deliberately
        // changes neither answer.
        val repeatAll = repeatMode == 2
        val hasNext = currentIndex < queueSize - 1 ||
            repeatAll
        val hasPrevious = currentIndex > 0 || repeatAll
        val previousRestarts =
            positionMs > RESTART_THRESHOLD_MS ||
                (!hasPrevious && positionMs > 0L)
        return Availability(
            hasNext = hasNext,
            hasPrevious = hasPrevious,
            previousRestarts = previousRestarts,
        )
    }
}

/**
 * Queue move-to-next truth (v4.36): an Up Next row can
 * move to play next only while it is not already the
 * next track. The move itself is the existing guarded
 * relocate (moveQueueItem to currentIndex + 1), so the
 * playing track, the history and the section never shift.
 */
object QueueMoveToNextPolicy {

    fun canMoveToNext(
        queueIndex: Int,
        currentIndex: Int,
        queueSize: Int,
    ): Boolean =
        queueSize > 0 &&
            currentIndex in 0 until queueSize &&
            queueIndex in (currentIndex + 2) until queueSize

    /** Destination index of a move-to-next, or null. */
    fun targetIndex(
        queueIndex: Int,
        currentIndex: Int,
        queueSize: Int,
    ): Int? = if (canMoveToNext(
            queueIndex, currentIndex, queueSize,
        )
    ) {
        currentIndex + 1
    } else {
        null
    }
}
