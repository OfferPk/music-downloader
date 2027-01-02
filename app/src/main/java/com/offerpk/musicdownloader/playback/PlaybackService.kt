package com.offerpk.musicdownloader.playback

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.app.SearchManager
import android.content.Intent
import android.provider.MediaStore
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Metadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.session.CacheBitmapLoader
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SimpleBitmapLoader
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.offerpk.musicdownloader.MainActivity
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.ai.AiRecordStore
import com.offerpk.musicdownloader.ai.AiSongsStore
import com.offerpk.musicdownloader.ai.AiTagPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.ListeningGoals
import com.offerpk.musicdownloader.data.ListeningLedgerStore
import com.offerpk.musicdownloader.data.ListeningSource
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.data.effectiveArtworkPath
import com.offerpk.musicdownloader.download.PodcastDownloadManager
import com.offerpk.musicdownloader.download.PodcastInterestAccrualSession
import com.offerpk.musicdownloader.download.PodcastInterestLedgerStore
import com.offerpk.musicdownloader.download.PodcastPeriodicSavePolicy
import com.offerpk.musicdownloader.download.SavedPodcast
import com.offerpk.musicdownloader.download.SavedPodcastStore
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.podcast.PodcastShowPref
import com.offerpk.musicdownloader.podcast.PodcastShowPrefPolicy
import com.offerpk.musicdownloader.podcast.PodcastShowPrefsStore
import com.offerpk.musicdownloader.widget.NowPlayingWidgetBridge
import com.offerpk.musicdownloader.widget.NowPlayingWidgetPolicy
import com.offerpk.musicdownloader.widget.WidgetAction
import com.offerpk.musicdownloader.widget.WidgetCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar

/**
 * Owns the player. Media3 handles the foreground service + media
 * notification itself (DefaultMediaNotificationProvider), so the music
 * keeps playing with the screen off, in the background, and over car
 * Bluetooth — with Play/Pause/Next/Previous on the lock screen and the
 * car. Audio focus is handled here (v3.33, Gemini P6): a call
 * always pauses; a short prompt either ducks the music to 20%
 * (default, the old ExoPlayer behaviour) or pauses and resumes,
 * as the user chose in the equalizer screen. Decisions live in
 * [AudioFocusPolicy] so they are unit tested.
 *
 * Android Auto: this is a MediaLibraryService, so the car shows the
 * library itself — one node per section (Songs / Naat / Qawwali,
 * each with All + Recent + Favourites, labels in the app
 * language the user chose, v4.48 Core 7) and one node per
 * custom library —
 * and plays from it. Section queues are strictly one category;
 * only a custom library the user assembled may mix. The browse
 * tree serves the same local songs the phone UI plays — playback
 * stays fully offline, nothing is streamed.
 * No car or emulator is available here, so this is verified by a
 * successful build + code review; the real-car check is the user's.
 */
// The service is built on Media3 session/library APIs that
// are still marked unstable; the marker propagates to the
// few internal callers, which opt in explicitly.
@UnstableApi
class PlaybackService : MediaLibraryService() {

    // App language (v4.48 Core 7): a service gets its own
    // base context, so the Application wrap never reached
    // here — Android Auto browse labels, the media
    // notification and its Stop/Resume actions spoke the
    // phone language while the app spoke the language
    // the user chose. Wrap exactly like MainActivity;
    // Phone returns the base untouched. Language wrap
    // only — no playback logic changes.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(
            com.offerpk.musicdownloader.data
                .AppLanguageContext.wrap(newBase),
        )
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var player: ExoPlayer
    private var mediaLibrarySession: MediaLibrarySession? = null

    // Notification / lock-screen tap destination
    // (v4.49 Core 10): the session activity follows the
    // live item — song to Now Playing, podcast to the
    // Podcast tab, radio to the radio section — and is
    // only re-sent when that destination changes.
    private var lastSessionTapDestination:
        PlaybackTapDestination? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null

    // Equalizer and bass bind independently: a phone whose bass
    // effect fails must still get its equalizer (and the reverse),
    // and a failed bind must be retryable instead of stuck. The
    // old single eqSessionId was never reset on failure, so one
    // exception left both effects dead for the whole session.
    private var eqBoundSessionId: Int = 0
    private var eqFailedSessionId: Int = 0
    private var eqFailedAttempts: Int = 0
    private var bassBoundSessionId: Int = 0
    private var bassFailedSessionId: Int = 0
    private var bassFailedAttempts: Int = 0

    // Automatic EQ per output/category (v2.60): the route the sound
    // is going to and the category of the track playing now (null
    // for podcast/preview/nothing, which never gets a category
    // override). Only the EQ curve follows these — queues and
    // category isolation are untouched.
    private var currentRoute: EqOutputRoute = EqOutputRoute.SPEAKER
    private var currentCategory: ContentCategory? = null

    // Effective (custom-first) cover of the playing track for the
    // home-screen widget (v2.65). The queue item's metadata artwork
    // is stamped when the queue is built, so a cover picked or
    // removed while the track plays would otherwise leave the
    // widget showing the old cover until the next track. The songs
    // collector below keeps this cache current; publishWidgetState
    // prefers it for the playing track and falls back to the
    // metadata artwork (podcast/preview streams, first publish).
    private var widgetArtworkSongId: Long? = null
    private var widgetArtworkUri: String? = null
    private var widgetArtworkJob: Job? = null

    // Android Auto browse freshness (v4.44): last
    // browse-visible fingerprints, the current custom
    // library ids, and the pending debounced notify.
    // Null fingerprint = first emission not seen yet;
    // that one never notifies, the head unit's first
    // browse read is already fresh.
    private var browseSongFingerprint:
        List<CarBrowseNotifyPolicy.SongFingerprint>? = null
    private var browseLibraryFingerprint:
        List<CarBrowseNotifyPolicy.LibraryFingerprint>? = null
    private var browseLibraryIds: List<Long> = emptyList()
    private var browseNotifyJob: Job? = null
    private var browseLibrariesJob: Job? = null

    // Favourite flag per library song, kept current by the
    // songs collector below, so the notification / car heart
    // (v3.19) always shows the stored state — including a
    // toggle made in the app while the song plays.
    private var favouriteBySongId: Map<Long, Boolean> = emptyMap()

    /** Song whose favourite write is in flight, if any. */
    private var favouriteToggleInFlightFor: Long? = null

    // Last curve/bass actually applied, so a route or category
    // change can ramp from there instead of jumping. Null = unknown
    // (nothing applied yet), which applies directly.
    private var lastAppliedLevels: List<Int>? = null
    private var lastAppliedBass: Int? = null
    // Audio focus (v3.33): our own request so the duck/pause
    // choice is honoured. focusHeld tracks a granted (or
    // delayed) request; focusPauseInFlight marks a pause we
    // caused, so the playWhenReady callback does not mistake
    // it for the user cancelling the resume.
    private var audioFocusRequest: AudioFocusRequest? = null
    private var focusModeApplied: FocusDuckMode? = null
    private var focusHeld: Boolean = false
    private var focusState: AudioFocusPolicy.State =
        AudioFocusPolicy.State()
    private var focusPauseInFlight: Boolean = false

    // Headset-disconnect resume offer (v4.35): when the
    // noisy-output pause interrupts a track that was
    // actually playing, a Resume button rides the media
    // notification for 10 seconds. It only ever resumes
    // on the user's tap — never by itself, never on the
    // speaker unasked, and the car BluetoothReceiver
    // (connect/autoplay) neither creates nor fires it.
    // Decisions live in HeadsetResumePolicy (pure).
    private var headsetResumeOffer: HeadsetResumeOffer? = null
    private var headsetResumeExpiryJob: Job? = null
    // Marks the pause the noisy receiver itself caused,
    // so the playWhenReady callback does not mistake it
    // for a user pause and cancel the offer it just made.
    private var noisyPauseInFlight: Boolean = false

    private var eqRampJob: Job? = null
    private var bassRampJob: Job? = null

    /** Route-change debounce (v4.54 hotfix): device flaps
     *  must not glide EQ/bass/gain back and forth. */
    private var routeRefreshJob: Job? = null

    /** Output plugged/unplugged (car, earbuds, wired): re-resolve EQ. */
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            refreshRouteAndApply()
            flushListeningOnRouteChange()
        }

        override fun onAudioDevicesRemoved(
            removedDevices: Array<AudioDeviceInfo>,
        ) {
            refreshRouteAndApply()
            flushListeningOnRouteChange()
        }
    }

    /**
     * Route changed mid-track (v4.55): close the current
     * listening segment under the source it was heard on
     * and restart the clock, so car time and app time
     * split at the change instead of blending. Runs on
     * the service (main) scope like every other flush;
     * when nothing is playing the flush/restart are both
     * no-ops, and a disconnect that pauses playback still
     * ends with the clock stopped (the pause edge flushes
     * last, or the restart sees not-playing and stays off).
     */
    private fun flushListeningOnRouteChange() {
        if (listeningStartedAtMs == 0L) return
        serviceScope.launch {
            flushListeningTime(restart = true)
        }
    }

    /**
     * Guards against an endless skip loop if every file in the
     * queue is bad (see PlaybackErrorSkip, v3.01). Reset when a
     * track becomes ready and when a new queue replaces the old
     * one, so a bad queue cannot spend the next queue's skips.
     */
    private var consecutiveErrors = 0

    /**
     * Last live-edge recovery for radio (v3.78, see
     * [StreamRecoveryPolicy.shouldRecoverLiveEdge]): bounds how
     * often a behind-live-window station may seek/prepare again
     * before it stops paused with the plain radio message.
     */
    private var lastLiveEdgeRecoveryAtMs = 0L
    // v4.32 connectivity hold; v4.33 bounded backoff ticks.
    private val connectivityHold =
        StreamConnectivityHoldTracker()
    private var connectivityHoldJob: Job? = null

    private fun cancelConnectivityHold() {
        connectivityHoldJob?.cancel()
        connectivityHoldJob = null
        connectivityHold.reset()
    }

    // Radio favourite heal (v4.38): owned here, not by
    // the radio screen, so a dead favourite heals in
    // the background too. One attempt per dead URL
    // (attempted keys, bounded), one fetch in flight;
    // the attempt burns only when the directory
    // actually answered, so an offline error keeps the
    // heal for later. Decisions: RadioHealPolicy.
    private var radioHealAttemptedKeys: Set<String> =
        emptySet()
    private var radioHealKeysLoaded = false
    private var radioHealInFlightKey: String? = null

    /**
     * Spent heal attempts, loaded once from the
     * phone-only store (v4.51 Core 6): an
     * answered-empty (or answered) dead URL is not
     * re-healed on every cold start. The store lives
     * in noBackupFilesDir — never backup/transfer.
     */
    private fun healAttemptedKeys(): Set<String> {
        if (!radioHealKeysLoaded) {
            radioHealKeysLoaded = true
            radioHealAttemptedKeys = runCatching {
                RadioHealAttemptStore(
                    java.io.File(noBackupFilesDir, "radio"),
                ).read()
            }.getOrDefault(emptySet())
        }
        return radioHealAttemptedKeys
    }

    /** Burn + persist one spent heal attempt. */
    private fun burnHealAttempt(key: String) {
        radioHealAttemptedKeys =
            RadioBrowser.rememberHealAttempt(
                healAttemptedKeys(), key,
            )
        runCatching {
            RadioHealAttemptStore(
                java.io.File(noBackupFilesDir, "radio"),
            ).write(radioHealAttemptedKeys)
        }
    }
    private var radioHealJob: Job? = null

    /**
     * Healed station waiting for the next extras
     * publish (v4.38): controllers learn the live URL
     * from the merged bundle, bound to its media id.
     * Cleared right after publishing — the session
     * keeps the bundle until the next publish replaces
     * it, and a stale heal never rides a later bundle.
     */
    private var healedRadioStation: RadioStation? = null

    // Radio buffering watchdog (v4.41): one bounded wait
    // per station+URL while buffering with play intent.
    // Repeat BUFFERING events for the same key keep the
    // original deadline; pause/ready/switch disarms.
    // Decisions: RadioBufferingWatchdogPolicy.
    private var radioWatchdogJob: Job? = null
    private var radioWatchdogKey: String? = null

    /**
     * Dead/hung station that could not be revived
     * (v4.41), waiting for the next extras publish:
     * media id + the error code whose existing EN/UR
     * message the UI shows. One-shot like the healed
     * station above — cleared right after publishing,
     * so a stale failure never rides a later bundle.
     * This is how a watchdog stop (no PlaybackException
     * exists) still reaches the user as a clean error
     * instead of a silent paused face.
     */
    private var failedRadioStation: Pair<String, Int>? = null

    /**
     * N-times / infinite repeat counter, owned here in the service so
     * it keeps counting with the screen locked, the app backgrounded,
     * or playback driven from the car / Bluetooth. It is driven by
     * player transitions (see PlayerListener), never by UI polling,
     * and its state is published to controllers in the session extras
     * for the UI badge.
     */
    private val repeatCounter = RepeatCounter()

    /**
     * Set when the error handler skips a bad file: that seek must
     * cancel the counter instead of transferring the target to the
     * next track the way a manual Next does.
     */
    private var cancelRepeatOnNextTransition = false

    /**
     * Crossfade / gapless hand-over (v2.70). Gapless needs no
     * engine: Media3's playlist transition already buffers the
     * next item and plays straight through with no dip. Crossfade
     * overlaps the next track on a second, quiet player while
     * this one fades out, then seeks the main player to where
     * the second player reached — the session, queue, repeat
     * counter, play counting and category settings all stay with
     * the main player, and [CrossfadePolicy] decides whether an
     * overlap may start at all (never across sections, never in
     * Naat/Qawwali unless allowed, never under repeat-one or an
     * armed sleep timer). Pause, seek, queue change, a settings
     * change or arming the sleep timer cancels a running fade
     * and restores the listening volume exactly.
     */
    private var sleepTimerArmed = false

    /**
     * Sleep-fade volume ownership (v4.41): the UI sends
     * only the fade factor; this service — where the duck
     * state lives — captures the unducked base once and
     * writes base x sleep x duck on every tick and on
     * every duck/gain, exactly like the crossfade gains.
     * Null base = the fade does not own the volume.
     */
    private var sleepFadeBaseVolume: Float? = null
    private var sleepFadeFactor: Float = 1f

    /**
     * ICY now-playing title for the live radio station
     * (v4.34), bound to its mediaId. Parsed
     * only from IcyInfo.title in onMetadata and published
     * in the merged session extras for the radio card.
     * Display only: the media item is never replaced for
     * it (notification keeps the station name), and it
     * never reaches history, taste, library, or category.
     */
    private var radioNowPlaying: RadioNowPlaying? = null
    private var crossfadeMonitorJob: Job? = null
    private var crossfadeJob: Job? = null
    private var crossfadePlayer: ExoPlayer? = null
    private var crossfadeState: CrossfadeState? = null

    /**
     * Short volume glide (v3.72): audio-focus duck/restore
     * and crossfade-cancel restore ramp over
     * [VolumeRampPolicy.RAMP_DURATION_MS] instead of
     * jumping in one step. [volumeRampTarget] is the level
     * the glide will end at; while it runs, that target —
     * not the mid-glide player volume — is the level the
     * focus/crossfade logic must reason about, so a duck
     * restore or a fade base captured mid-glide is exact.
     */
    private var volumeRampJob: Job? = null
    private var volumeRampTarget: Float? = null

    /** Track whose fade failed/was cancelled: do not retry it. */
    private var crossfadeBlockedForId: String? = null

    /** Last Auto-DJ track instance recorded (v3.73). */
    private var lastAutoDjRecordedKey: String? = null
    private var skipMonitorJob: Job? = null
    private var skipOverrideForId: String? = null
    private var suppressSkipSeekMark = false

    private data class CrossfadeState(
        val fromIndex: Int,
        val toIndex: Int,
        val fromId: String,
        val baseVolume: Float,
        val durationMs: Long,
        /** Exact to-track + tag + category (v3.69 stillSafe). */
        val toId: String = "",
        val tag: String? = null,
        val category: ContentCategory? = null,
        /** Next track's measured loudness gain (1 = unknown/off). */
        val nextLoudnessGain: Float = 1f,
        /**
         * Last smoothed fade progress applied (v3.72): the
         * raw remaining-time progress can jump (200 ms
         * monitor poll, overlap buffering), so gains follow
         * [CrossfadePolicy.smoothedProgress] from here.
         */
        var lastProgress: Float = 0f,
        /** Next track intro-skip start the overlap began at (v3.75). */
        val nextStartMs: Long = 0L,
    )

    /**
     * Loudness normalisation (v2.72): the main player's PCM gain
     * stage. It only scales samples by the current track's
     * measured gain; player volume stays owned by the sleep fade
     * and crossfade, so nothing is applied twice. The cache is
     * the library's loudness columns, kept current by the songs
     * collector, so a transition or crossfade can resolve a gain
     * synchronously; a cache miss falls back to a database read
     * and an unknown track always plays at gain 1.
     */
    private val loudnessProcessor = LoudnessGainAudioProcessor()

    /**
     * 8D Bass toggle (v3.67): the main player's surround stage,
     * after the loudness gain stage so its trim + soft-clip
     * limiter is the final guard on total gain. The crossfade
     * overlap player gets its own instance fed the same setting
     * (and the main player's pan phase, so the orbit continues
     * across the hand-over). Off = bit-exact pass-through; the
     * file and library are never touched.
     */
    private val surroundProcessor = Surround8dAudioProcessor()
    private var crossfadeSurroundProcessor: Surround8dAudioProcessor? =
        null
    @Volatile
    private var loudnessBySongId: Map<Long, Song> = emptyMap()

    /**
     * Listening-stats play counting (v2.58), owned here so plays
     * count the same from the app, lock screen, car and Bluetooth.
     * See [PlayCountTracker] for the one-count-per-instance rule.
     */
    private val playCountTracker = PlayCountTracker()

    /**
     * AI record (v3.64, outcome truth v3.71): the current
     * track instance's played media segments. Internal
     * advances (crossfade/outro) record FULL, errors record
     * nothing, manual moves record SKIP with the segment
     * percent — never wall clock. See [AiOutcomePolicy].
     */
    private val aiPlayedSegments = PlayedSegmentTracker()

    /**
     * A service-internal advance in flight (crossfade
     * completion / outro-skip advance): the exact from/to
     * pair its seek will transition between, with a deadline
     * so a stale flag can never reclassify a later manual
     * Next from the same song as a full play.
     */
    private var internalAdvanceFromId: Long? = null
    private var internalAdvanceToId: Long? = null
    private var internalAdvanceDeadlineMs: Long = 0L

    /** Same exact-pair guard for the error skip (neutral). */
    private var errorAdvanceFromId: Long? = null
    private var errorAdvanceToId: Long? = null
    private var errorAdvanceDeadlineMs: Long = 0L

    private fun markInternalAdvance(fromId: Long?, toId: Long?) {
        internalAdvanceFromId = fromId
        internalAdvanceToId = toId
        internalAdvanceDeadlineMs =
            SystemClock.elapsedRealtime() + ADVANCE_FLAG_WINDOW_MS
    }

    private fun markErrorAdvance(fromId: Long?, toId: Long?) {
        errorAdvanceFromId = fromId
        errorAdvanceToId = toId
        errorAdvanceDeadlineMs =
            SystemClock.elapsedRealtime() + ADVANCE_FLAG_WINDOW_MS
    }

    /**
     * Consume an advance flag only for its exact from/to
     * transition inside its window; any transition clears
     * both flags so nothing stale survives into the next
     * track instance.
     */
    private fun consumeAdvanceFlags(
        previousSongId: Long?,
        newSongId: Long?,
    ): Pair<Boolean, Boolean> {
        val now = SystemClock.elapsedRealtime()
        val internal = previousSongId != null &&
            internalAdvanceFromId == previousSongId &&
            internalAdvanceToId == newSongId &&
            now <= internalAdvanceDeadlineMs
        val error = previousSongId != null &&
            errorAdvanceFromId == previousSongId &&
            errorAdvanceToId == newSongId &&
            now <= errorAdvanceDeadlineMs
        internalAdvanceFromId = null
        internalAdvanceToId = null
        errorAdvanceFromId = null
        errorAdvanceToId = null
        return internal to error
    }

    /**
     * Record one classified outcome. NEUTRAL records nothing
     * at all (error / never sounded / same-track rebuild);
     * FULL and SKIP land in the section the song really
     * played in, with the percent [AiOutcomePolicy] chose.
     */
    private fun recordAiOutcome(outcome: AiOutcome?) {
        if (outcome == null ||
            outcome.kind == AiOutcomeKind.NEUTRAL
        ) {
            return
        }
        val song = loudnessBySongId[outcome.songId] ?: return
        val videoId = song.videoId
        val category = ContentCategory.parseStrict(song.category)
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                val store = AiRecordStore(app)
                when (outcome.kind) {
                    AiOutcomeKind.FULL ->
                        if (AiOutcomePolicy.fullPlayCounts(
                                outcome.percent,
                            )
                        ) {
                            store.recordFullPlay(videoId, category)
                        }
                    AiOutcomeKind.SKIP ->
                        store.recordSkip(videoId, category)
                    AiOutcomeKind.NEUTRAL -> Unit
                }
                if (outcome.percent >= 0) {
                    store.recordPlayPercent(
                        videoId, outcome.percent, category,
                    )
                }
            }
        }
    }

    /** Effective range + duration for one item's segments. */
    private fun aiSegmentRange(
        item: MediaItem?,
    ): Triple<Long, Long, Long> {
        val songId = item?.mediaId?.toLongOrNull()
        val song = songId?.let { loudnessBySongId[it] }
        val metadataDurationMs =
            item?.mediaMetadata?.durationMs?.takeIf { it > 0L }
        val durationMs = when {
            item != null &&
                player.currentMediaItem?.mediaId == item.mediaId &&
                player.duration > 0L -> player.duration
            metadataDurationMs != null -> metadataDurationMs
            song != null -> song.durationSec * 1000L
            else -> 0L
        }
        val range = SkipRangePolicy.sanitize(
            song?.skipStartMs, song?.skipEndMs, durationMs,
        )
        return Triple(
            durationMs,
            range.startMs ?: 0L,
            range.endMs ?: durationMs,
        )
    }

    /**
     * Sample the sounding track into the segment tracker.
     * Called from the 200 ms skip monitor and on play/pause
     * edges; paused/buffering time adds nothing, and a track
     * sitting at/past its outro end starts no new instance
     * (its full outcome was already recorded there).
     */
    private fun sampleAiSegments() {
        if (!::player.isInitialized) return
        val item = player.currentMediaItem ?: return
        val songId = item.mediaId.toLongOrNull() ?: return
        val (durationMs, rangeStartMs, rangeEndMs) =
            aiSegmentRange(item)
        if (aiPlayedSegments.songId == null &&
            rangeEndMs > 0L &&
            player.currentPosition >= rangeEndMs
        ) {
            return
        }
        aiPlayedSegments.sample(
            songId = songId,
            durationMs = durationMs,
            rangeStartMs = rangeStartMs,
            rangeEndMs = rangeEndMs,
            positionMs = player.currentPosition,
            isPlaying = player.isPlaying,
            speed = player.playbackParameters.speed,
            nowMs = SystemClock.elapsedRealtime(),
        )
    }

    /**
     * Begin (or carry over) segment tracking for the track
     * that just became current. A same-track rebuild landing
     * where the old instance left off carries its segments;
     * anything else is a fresh instance.
     */
    private fun beginAiSegmentInstance(
        item: MediaItem?,
        carry: Boolean,
        seedHeardFromRangeStart: Boolean = false,
    ) {
        val songId = item?.mediaId?.toLongOrNull()
        if (songId == null) {
            aiPlayedSegments.clear()
            return
        }
        val (durationMs, rangeStartMs, rangeEndMs) =
            aiSegmentRange(item)
        if (carry && aiPlayedSegments.songId == songId) {
            aiPlayedSegments.carryOver(
                durationMs = durationMs,
                rangeStartMs = rangeStartMs,
                rangeEndMs = rangeEndMs,
                positionMs = player.currentPosition,
                isPlaying = player.isPlaying,
                nowMs = SystemClock.elapsedRealtime(),
            )
        } else {
            aiPlayedSegments.start(
                songId = songId,
                durationMs = durationMs,
                rangeStartMs = rangeStartMs,
                rangeEndMs = rangeEndMs,
                positionMs = player.currentPosition,
                isPlaying = player.isPlaying,
                nowMs = SystemClock.elapsedRealtime(),
                // Crossfade overlap already sounded this
                // track from its effective start.
                heardFromMs = if (seedHeardFromRangeStart) {
                    rangeStartMs
                } else {
                    null
                },
            )
        }
    }

    /** Records the play if the current local track just started sounding. */
    private fun maybeRecordPlay() {
        if (!player.isPlaying) return
        val songId = playCountTracker.onPlaying(currentSongId()) ?: return
        serviceScope.launch { app.repository.recordPlay(songId) }
        // Listening ledger (v4.55): the same one-count-per-
        // instance play also lands in the phone-only
        // per-song ledger, in the section stamped on the
        // item. Preview/podcast/radio carry no section
        // (and no numeric song id), so they record
        // nothing here, exactly like the goal clock.
        val category = categoryOfItem(player.currentMediaItem)
            ?: return
        val stampedVideoId = loudnessBySongId[songId]?.videoId
        launchLedgerWrite {
            // The row cache may not be loaded on the very
            // first play; fall back to the repository so
            // the ledger key carries the real videoId,
            // never an invented one. A song deleted in
            // between still records its play by songId.
            val videoId = stampedVideoId ?: runCatching {
                app.repository.getSongById(songId)?.videoId
            }.getOrNull().orEmpty()
            listeningLedgerStore.recordPlay(
                songId, videoId, category,
            )
        }
    }

    /**
     * Phone-only per-song listening ledger (v4.55). Lazy
     * so the service context exists; the store itself is
     * synchronized process-wide and writes only its own
     * noBackup file.
     */
    private val listeningLedgerStore: ListeningLedgerStore by lazy {
        ListeningLedgerStore(applicationContext)
    }

    /**
     * Ledger writes run on a detached IO scope (the
     * MusicApp fire-and-forget pattern), never the main
     * thread and never [serviceScope]: the onDestroy
     * flush must still land after the service scope is
     * cancelled, and a slow disk must not stall playback
     * callbacks. The store lock serialises every write,
     * so play/listened order between writes cannot
     * corrupt or double-count a row.
     */
    private fun launchLedgerWrite(block: suspend () -> Unit) {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            runCatching { block() }
        }
    }

    /**
     * Listening-goal time recording (v2.87): real seconds actually
     * playing, credited to the section stamped on the media item,
     * so Songs / Naat / Qawwali minutes can never mix and a
     * preview/podcast (no section) records nothing. Owned here,
     * like play counting, so app, lock screen, car and Bluetooth
     * listening all count the same. Only measured playing time is
     * stored — pausing, buffering and seeking add nothing, and
     * older play counts are never turned into invented minutes.
     */
    private var listeningStartedAtMs = 0L
    private var listeningCategory: ContentCategory? = null
    private var listeningFlushJob: Job? = null

    // Ledger stamp for the running segment (v4.55): which
    // song, in which section, heard where, and the wall
    // clock it started at (for the midnight split). All
    // stamped at segment start, so a track transition,
    // route change or category move mid-segment can
    // never re-credit the segment to the wrong row.
    private var listeningSongId: Long? = null
    private var listeningVideoId: String = ""
    private var listeningSource: ListeningSource =
        ListeningSource.APP
    private var listeningStartedWallMs = 0L

    /** Start the clock if a section track is really playing. */
    private fun startListeningClock() {
        if (!::player.isInitialized || !player.isPlaying) return
        if (listeningStartedAtMs != 0L) return
        val category = categoryOfItem(player.currentMediaItem)
            ?: return
        listeningCategory = category
        listeningSongId = currentSongId()
        listeningVideoId = listeningSongId
            ?.let { loudnessBySongId[it]?.videoId }
            .orEmpty()
        // Car only on a recognised car output; earbuds,
        // headphones and speakers are APP, never CAR.
        listeningSource = if (
            runCatching {
                BluetoothReceiver.isCarAudioConnected(this)
            }.getOrDefault(false)
        ) {
            ListeningSource.CAR
        } else {
            ListeningSource.APP
        }
        listeningStartedWallMs = System.currentTimeMillis()
        listeningStartedAtMs = SystemClock.elapsedRealtime()
    }

    /**
     * Credit the elapsed playing time to the section (and
     * song) that was playing, then optionally restart the
     * clock for whatever is playing now (periodic flush /
     * track transition / route change).
     *
     * The section-seconds goal history is credited
     * exactly as before (whole seconds, flush day). The
     * per-song ledger additionally gets the same segment
     * at millisecond precision, split at local midnight
     * so each part lands on the day it was heard.
     */
    private fun flushListeningTime(restart: Boolean) {
        val startedAt = listeningStartedAtMs
        val category = listeningCategory
        val songId = listeningSongId
        val stampedVideoId = listeningVideoId
        val source = listeningSource
        val startedWallMs = listeningStartedWallMs
        listeningStartedAtMs = 0L
        listeningCategory = null
        listeningSongId = null
        listeningVideoId = ""
        listeningSource = ListeningSource.APP
        listeningStartedWallMs = 0L
        if (startedAt != 0L && category != null) {
            val elapsedMs =
                SystemClock.elapsedRealtime() - startedAt
            val seconds = elapsedMs / 1000L
            if (seconds > 0L) {
                val now = Calendar.getInstance()
                val today = ListeningGoals.epochDay(
                    now.get(Calendar.YEAR),
                    now.get(Calendar.MONTH) + 1,
                    now.get(Calendar.DAY_OF_MONTH),
                )
                val settings = app.settings
                val history = ListeningGoals.decodeHistory(
                    settings.listeningHistory,
                    today,
                )
                settings.listeningHistory =
                    ListeningGoals.encodeHistory(
                        ListeningGoals.record(
                            history,
                            category,
                            today,
                            seconds,
                        ),
                        today,
                    )
            }
            if (elapsedMs > 0L && songId != null) {
                // Resolve a videoId the row cache had not
                // loaded at segment start; blank stays
                // blank rather than invented.
                val videoId = stampedVideoId.ifBlank {
                    loudnessBySongId[songId]?.videoId.orEmpty()
                }
                val chunks = splitSegmentByDay(
                    startedWallMs, elapsedMs,
                )
                launchLedgerWrite {
                    for ((epochDay, chunkMs) in chunks) {
                        listeningLedgerStore.addListened(
                            songId, videoId, category,
                            chunkMs, source, epochDay,
                        )
                    }
                }
            }
        }
        if (restart) startListeningClock()
    }

    /**
     * Split one segment into (epochDay, ms) parts at
     * local midnight. Duration comes from the monotonic
     * clock; the wall start only decides which day each
     * part was heard on. Bounded loop: the 20-second
     * flush monitor means a segment normally crosses at
     * most one midnight.
     */
    private fun splitSegmentByDay(
        startedWallMs: Long,
        elapsedMs: Long,
    ): List<Pair<Long, Long>> {
        if (elapsedMs <= 0L) return emptyList()
        if (startedWallMs <= 0L) {
            val now = Calendar.getInstance()
            return listOf(
                ListeningGoals.epochDay(
                    now.get(Calendar.YEAR),
                    now.get(Calendar.MONTH) + 1,
                    now.get(Calendar.DAY_OF_MONTH),
                ) to elapsedMs,
            )
        }
        val chunks = mutableListOf<Pair<Long, Long>>()
        var cursorMs = startedWallMs
        var remainingMs = elapsedMs
        var guard = 0
        while (remainingMs > 0L && guard < 500) {
            guard++
            val cal = Calendar.getInstance().apply {
                timeInMillis = cursorMs
            }
            val epochDay = ListeningGoals.epochDay(
                cal.get(Calendar.YEAR),
                cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.DAY_OF_MONTH),
            )
            cal.set(Calendar.HOUR_OF_DAY, 0)
            cal.set(Calendar.MINUTE, 0)
            cal.set(Calendar.SECOND, 0)
            cal.set(Calendar.MILLISECOND, 0)
            cal.add(Calendar.DAY_OF_YEAR, 1)
            val untilMidnightMs = cal.timeInMillis - cursorMs
            val chunkMs = if (untilMidnightMs > 0L) {
                minOf(remainingMs, untilMidnightMs)
            } else {
                remainingMs
            }
            chunks += epochDay to chunkMs
            cursorMs += chunkMs
            remainingMs -= chunkMs
        }
        if (remainingMs > 0L && chunks.isNotEmpty()) {
            val last = chunks.last()
            chunks[chunks.lastIndex] =
                last.first to last.second + remainingMs
        }
        return chunks
    }

    /**
     * Flush every 20 seconds while playing, so a long track, a
     * process kill or a midnight crossing loses at most a few
     * seconds and minutes land on the day they were heard.
     */
    private fun startListeningFlushMonitor() {
        listeningFlushJob = serviceScope.launch {
            while (true) {
                delay(20_000L)
                if (::player.isInitialized && player.isPlaying) {
                    flushListeningTime(restart = true)
                }
            }
        }
    }

    /**
     * Playback session snapshot (v2.57): the last one-section queue
     * is saved so it can come back paused after process death,
     * force-stop or reboot. Saves are serialised through
     * [sessionSaveMutex] and capture the player state when they
     * run, so a slow save can never overwrite a newer one with
     * stale queue/position. [lastSavedSession] is the in-memory
     * copy that lets onDestroy save synchronously without a
     * database lookup while the process is going away.
     */
    private val sessionSaveMutex = Mutex()
    private var sessionSaveQueued = false
    private var sessionSaveCommitPending = false
    private var sessionSaveJob: Job? = null
    private var lastSavedSession: SavedPlaybackSession? = null

    private val app get() = applicationContext as MusicApp

    /**
     * Headphones/Bluetooth unplugged: pause instead of
     * blasting the speaker (as before), and — only when
     * a track was actually playing — leave a 10-second
     * tap-to-resume offer on the notification (v4.35).
     * Nothing resumes by itself: reconnecting a headset
     * or a car, focus returning and the expiry itself
     * never press play; only the user's tap on the
     * Resume button does.
     */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action !=
                AudioManager.ACTION_AUDIO_BECOMING_NOISY
            ) {
                return
            }
            if (!::player.isInitialized) return
            val offer = HeadsetResumePolicy.reduce(
                current = headsetResumeOffer,
                event = HeadsetResumeEvent.NOISY_DISCONNECT,
                wasPlaying = player.isPlaying,
                mediaId = player.currentMediaItem?.mediaId,
                nowMs = SystemClock.elapsedRealtime(),
            )
            if (!player.isPlaying) {
                // Already paused: no offer, and a stale one
                // (a second disconnect inside its window
                // while paused) does not survive either.
                if (offer == null) cancelHeadsetResumeOffer()
                return
            }
            headsetResumeOffer = offer
            noisyPauseInFlight = true
            player.pause()
            if (offer != null) {
                refreshCustomLayout()
                publishSessionExtras()
                scheduleHeadsetResumeExpiry(offer)
            }
        }
    }

    /** Drop the resume offer and its notification button. */
    private fun cancelHeadsetResumeOffer() {
        if (headsetResumeOffer == null) return
        headsetResumeOffer = null
        headsetResumeExpiryJob?.cancel()
        headsetResumeExpiryJob = null
        refreshCustomLayout()
        publishSessionExtras()
    }

    /**
     * The offer dies on its own after its window: the
     * button leaves the notification and nothing plays.
     * A newer offer (a second disconnect) replaces the
     * timer instead of being killed by the old one.
     */
    private fun scheduleHeadsetResumeExpiry(
        offer: HeadsetResumeOffer,
    ) {
        headsetResumeExpiryJob?.cancel()
        headsetResumeExpiryJob = serviceScope.launch {
            delay(HeadsetResumePolicy.OFFER_WINDOW_MS)
            if (headsetResumeOffer == offer) {
                cancelHeadsetResumeOffer()
            }
        }
    }

    /**
     * The Resume button was tapped. Only a live offer
     * for the track still loaded may resume, and only
     * from paused — a stale button after a track change,
     * an expired window or a track already playing does
     * nothing. This tap is the one and only resume path.
     */
    private fun resumeFromHeadsetOffer(buttonMediaId: String) {
        val offer = headsetResumeOffer
        val allowed = HeadsetResumePolicy.canResume(
            offer = offer,
            buttonMediaId = buttonMediaId,
            currentMediaId = player.currentMediaItem?.mediaId,
            isPlaying = player.isPlaying,
            nowMs = SystemClock.elapsedRealtime(),
        )
        cancelHeadsetResumeOffer()
        if (allowed) player.play()
    }

    override fun onCreate() {
        super.onCreate()
        player = ExoPlayer.Builder(
            this,
            LoudnessRenderersFactory(
                this, loudnessProcessor, surroundProcessor,
            ),
        )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                // Audio focus is handled by this service
                // (v3.33) so the duck/pause choice applies;
                // ExoPlayer must not also fight for it.
                false,
            )
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
            .apply {
                repeatMode = Player.REPEAT_MODE_ALL
                addListener(PlayerListener())
            }
        mediaLibrarySession =
            MediaLibrarySession.Builder(this, player, LibrarySessionCallback())
                // Notification / lock-screen / car artwork
                // (v3.78): explicit CacheBitmapLoader over the
                // simple loader (Media3 1.5.1 API, verified
                // against the session AAR). The cache is bounded
                // by design — it holds only the last bitmap
                // request — so republishing the session does not
                // re-decode the same cover or re-fetch a remote
                // radio/podcast favicon, and memory cannot grow
                // with the queue. SimpleBitmapLoader covers our
                // artwork shapes: file:// covers and https
                // favicons/thumbnails.
                .setBitmapLoader(
                    CacheBitmapLoader(SimpleBitmapLoader()),
                )
                // Notification / lock-screen tap (v4.44,
                // routed v4.49 Core 10) lands on this
                // session's own face, not the Download
                // tab and never the "no song" dead-end.
                // Starts at Now Playing; publishWidgetState
                // re-points it as the live item changes.
                // Navigation only: the extras never start
                // or switch playback, and with no session
                // there is no notification to tap at all.
                .setSessionActivity(
                    sessionActivityPendingIntent(
                        PlaybackTapDestination.NOW_PLAYING,
                    ),
                )
                .build()
        // Home-screen widget (v2.65): it controls this session
        // directly while it lives, and shows its empty face
        // otherwise. Registering here (not via a MediaController)
        // is what guarantees a widget tap can never build a
        // default queue or resume a saved session.
        NowPlayingWidgetBridge.register { action -> handleWidgetAction(action) }
        publishWidgetState()
        widgetArtworkJob = serviceScope.launch {
            app.repository.getAllSongs().collect { songs ->
                // Car browse freshness (v4.44): a real
                // browse-visible change (new download,
                // favourite, category move, delete)
                // tells Android Auto, debounced;
                // playback bookkeeping never does.
                val fingerprint = CarBrowseNotifyPolicy
                    .songFingerprints(songs)
                if (browseSongFingerprint != null &&
                    browseSongFingerprint != fingerprint
                ) {
                    scheduleBrowseNotify()
                }
                browseSongFingerprint = fingerprint
                // Keep the loudness cache current; if the playing
                // track was just measured (or its file/category
                // changed), its gain follows as a slow glide —
                // never a mid-song volume step (v4.54 hotfix).
                loudnessBySongId = songs.associateBy { it.id }
                val favourites = songs.associate { it.id to it.isFavourite }
                if (favourites != favouriteBySongId) {
                    favouriteBySongId = favourites
                    refreshCustomLayout()
                    // Widget favourite face follows the
                    // live row (v4.51 Extra): a toggle
                    // in the app while playing updates
                    // the set-only button at once.
                    publishWidgetState()
                }
                applyLoudnessGainForCurrent(slowGlide = true)
                val songId = currentSongId() ?: return@collect
                val song = songs.firstOrNull { it.id == songId }
                    ?: return@collect
                val uri = song.effectiveArtworkPath()?.let { path ->
                    java.io.File(path).takeIf { it.isFile }
                        ?.let { android.net.Uri.fromFile(it).toString() }
                }
                if (widgetArtworkSongId != songId ||
                    widgetArtworkUri != uri
                ) {
                    widgetArtworkSongId = songId
                    widgetArtworkUri = uri
                    publishWidgetState()
                }
            }
        }
        // Custom libraries feed the car root too
        // (v4.44): create / rename / membership changes
        // notify the same debounced round.
        browseLibrariesJob = serviceScope.launch {
            app.libraryRepository.getLibrariesWithCounts()
                .collect { libraries ->
                    browseLibraryIds =
                        libraries.map { it.library.id }
                    val fingerprint = libraries.map {
                        CarBrowseNotifyPolicy
                            .LibraryFingerprint(
                                id = it.library.id,
                                name = it.library.name,
                                songCount = it.songCount,
                                customArtworkPath = it.library
                                    .customArtworkPath,
                                coverPaths = it.coverPaths,
                            )
                    }
                    if (browseLibraryFingerprint != null &&
                        browseLibraryFingerprint != fingerprint
                    ) {
                        scheduleBrowseNotify()
                    }
                    browseLibraryFingerprint = fingerprint
                }
        }
        publishRepeatState()
        startSessionSaver()
        startCrossfadeMonitor()
        startSkipMonitor()
        startListeningFlushMonitor()
        app.loudnessAnalysis.requestScan()
        currentRoute = detectRoute()
        // Saved 8D choice applies from the first sample (no ramp
        // from dry at service start), with this route's bass cap.
        applySurround8d(immediate = true)
        applyEqualizer()
        runCatching {
            (getSystemService(AUDIO_SERVICE) as AudioManager)
                .registerAudioDeviceCallback(audioDeviceCallback, null)
        }
        registerReceiver(
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
        )
    }

    // ---- audio focus (v3.33, Gemini P6) ----

    private val audioFocusListener =
        AudioManager.OnAudioFocusChangeListener { change ->
            if (!::player.isInitialized) return@OnAudioFocusChangeListener
            val mapped = when (change) {
                AudioManager.AUDIOFOCUS_GAIN ->
                    AudioFocusPolicy.Change.GAIN
                AudioManager.AUDIOFOCUS_LOSS ->
                    AudioFocusPolicy.Change.LOSS
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT ->
                    AudioFocusPolicy.Change.LOSS_TRANSIENT
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK ->
                    AudioFocusPolicy.Change.LOSS_TRANSIENT_CAN_DUCK
                else -> return@OnAudioFocusChangeListener
            }
            // A real focus loss (call, another app taking
            // the sound) cancels a pending headset resume
            // offer (v4.35): when focus returns, the focus
            // resume must never combine with the offer to
            // start the speaker unasked. Ducking alone
            // (a short prompt) is not a loss and leaves
            // the offer to its own expiry.
            if (mapped == AudioFocusPolicy.Change.LOSS ||
                mapped == AudioFocusPolicy.Change.LOSS_TRANSIENT
            ) {
                cancelHeadsetResumeOffer()
            }
            applyFocusDecision(
                AudioFocusPolicy.onChange(
                    state = focusState,
                    change = mapped,
                    mode = app.settings.focusDuckMode,
                    // Buffering with play wanted counts as
                    // playing for pause decisions (a call must
                    // not let the track start under it), but
                    // ducking only lowers sound that is
                    // actually sounding.
                    isPlaying = player.isPlaying ||
                        (player.playWhenReady &&
                            mapped != AudioFocusPolicy.Change
                                .LOSS_TRANSIENT_CAN_DUCK),
                    currentVolume = effectivePlayerVolume(),
                ),
            )
        }

    /**
     * The level volume logic must reason about: during a
     * crossfade the fade base / ducked level (v3.74 — the
     * outgoing player's momentary fade gain is neither the
     * listening volume nor the ducked level, so a duck
     * taken from it, or a restore matched against it, was
     * always wrong), else a running glide's target, else
     * the player's volume (v3.72).
     */
    private fun effectivePlayerVolume(): Float {
        crossfadeState?.let { state ->
            return AudioFocusPolicy.crossfadeEffectiveVolume(
                focusState, state.baseVolume,
            )
        }
        // Sleep fade (v4.41): the ducked level / unducked
        // base, never the momentary faded level.
        sleepFadeBaseVolume?.let { base ->
            return AudioFocusPolicy.sleepEffectiveVolume(
                focusState, base,
            )
        }
        return volumeRampTarget ?: player.volume
    }

    /**
     * One sleep-fade tick from the UI (v4.41): factor 1
     * outside the window restores base x duck but keeps
     * the base for re-entry (seek back / extend); below
     * 1 the unducked base is captured on first entry —
     * a duck already in force contributes its remembered
     * pre-duck level, never the ducked player volume.
     */
    private fun applySleepFadeFactor(factor: Float) {
        if (!::player.isInitialized) return
        val sleep = if (factor.isNaN()) {
            1f
        } else {
            factor.coerceIn(0f, 1f)
        }
        sleepFadeFactor = sleep
        if (sleep >= 1f) {
            sleepFadeBaseVolume?.let { base ->
                player.volume =
                    AudioFocusPolicy.volumeAfterSleepFade(
                        focusState, base,
                    )
            }
            return
        }
        val base = sleepFadeBaseVolume ?: run {
            // A duck/restore glide ends at its exact
            // target first, so the capture is the true
            // listening (or ducked) level, not mid-glide.
            finishVolumeRamp()
            AudioFocusPolicy.sleepBaseVolume(
                focusState, player.volume,
            ).also { sleepFadeBaseVolume = it }
        }
        player.volume = AudioFocusPolicy.sleepFadeVolume(
            base, sleep, focusState,
        )
    }

    /**
     * End sleep-fade volume ownership (v4.41): cancel,
     * extend, expiry and disarm all hand back the
     * unducked base, still ducked while a duck is in
     * force. No captured base = the fade never owned
     * the volume, so nothing is written (never a
     * guessed full volume over a duck).
     */
    private fun resetSleepFadeVolume() {
        sleepFadeFactor = 1f
        val base = sleepFadeBaseVolume ?: return
        sleepFadeBaseVolume = null
        if (::player.isInitialized) {
            player.volume =
                AudioFocusPolicy.volumeAfterSleepFade(
                    focusState, base,
                )
        }
    }

    /**
     * Write the current fade gains to BOTH players at the
     * state's last progress, scaled by the duck factor in
     * force right now (v3.74). The 50 ms tick calls this
     * every step, and a focus duck/gain mid-fade calls it
     * at once, so neither player ever sits at full volume
     * under a prompt waiting for the next tick — and the
     * tick can never overwrite a duck, because the duck
     * lives in the factor, not in a one-off volume write.
     */
    private fun applyCrossfadeVolumes(
        state: CrossfadeState,
        secondary: ExoPlayer?,
    ) {
        val gains = CrossfadePolicy.gains(
            progress = state.lastProgress,
            baseVolume = state.baseVolume,
            duckFactor = AudioFocusPolicy.duckFactor(focusState),
        )
        player.volume = gains.outgoing
        secondary?.volume = gains.incoming
    }

    /**
     * Glide the player volume to [target] (v3.72) instead
     * of jumping. While a crossfade or the sleep fade owns
     * the volume the old instant write stands — those
     * engines rewrite the volume on their own steps and a
     * glide would fight them; everywhere else (duck,
     * duck-restore, crossfade-cancel restore) the level
     * eases over [VolumeRampPolicy.RAMP_DURATION_MS] and
     * lands on the target exactly.
     */
    private fun rampPlayerVolume(target: Float) {
        val end = target.coerceIn(0f, 1f)
        val fade = crossfadeState
        if (fade != null) {
            // Mid-fade (v3.74): [target] is the conceptual
            // ducked/restored listening level, already
            // recorded in focusState — writing it to the
            // outgoing player alone would blast it past its
            // fade gain and leave the incoming player
            // unducked. Re-apply both fade gains with the
            // duck factor now in force instead; the tick
            // keeps applying that factor every step.
            volumeRampJob?.cancel()
            volumeRampJob = null
            volumeRampTarget = null
            applyCrossfadeVolumes(fade, crossfadePlayer)
            return
        }
        val sleepBase = sleepFadeBaseVolume
        if (sleepBase != null) {
            // Mid-sleep-fade duck/gain (v4.41): [target]
            // is the conceptual ducked/restored level,
            // already in focusState — writing it raw
            // would blast past the fade or strand the
            // duck. Re-compose base x sleep x duck with
            // the duck factor now in force instead.
            volumeRampJob?.cancel()
            volumeRampJob = null
            volumeRampTarget = null
            player.volume =
                AudioFocusPolicy.sleepFadeVolume(
                    sleepBase, sleepFadeFactor, focusState,
                )
            return
        }
        val steps = VolumeRampPolicy.steps(player.volume, end)
        volumeRampJob?.cancel()
        if (steps.isEmpty()) {
            volumeRampJob = null
            volumeRampTarget = null
            player.volume = end
            return
        }
        volumeRampTarget = end
        volumeRampJob = serviceScope.launch {
            for (step in steps) {
                delay(VolumeRampPolicy.RAMP_STEP_MS)
                // A crossfade/sleep fade took the volume
                // over mid-glide: stop writing; that engine
                // captured the glide target as its base.
                if (crossfadeState != null ||
                    sleepFadeBaseVolume != null
                ) {
                    break
                }
                player.volume = step
            }
            if (volumeRampTarget == end) {
                volumeRampTarget = null
                volumeRampJob = null
            }
        }
    }

    /**
     * End a running glide at its target at once (v3.72):
     * the sleep fade and a starting crossfade capture the
     * listening level, and it must be the exact remembered
     * level, not wherever a glide had reached.
     */
    private fun finishVolumeRamp() {
        val target = volumeRampTarget ?: return
        volumeRampJob?.cancel()
        volumeRampJob = null
        volumeRampTarget = null
        if (::player.isInitialized) player.volume = target
    }

    private fun applyFocusDecision(
        decision: AudioFocusPolicy.Decision,
    ) {
        focusState = decision.state
        // Mid-crossfade duck/gain: rampPlayerVolume
        // re-applies both fade gains with the new duck
        // factor (v3.74). But a decision that abandons
        // focus (user pause / permanent loss) is about to
        // cancel the fade, and that cancel restores the
        // exact base — re-applying full gains first would
        // flash both players unducked while pausing.
        if (!(decision.abandonFocus && crossfadeState != null)) {
            decision.setVolume?.let { rampPlayerVolume(it) }
        }
        if (decision.pause &&
            (player.isPlaying || player.playWhenReady)
        ) {
            focusPauseInFlight = true
            player.pause()
        }
        if (decision.abandonFocus) abandonAudioFocus()
        if (decision.resume && !player.playWhenReady) {
            // Focus came back (call/prompt ended): resume the
            // very queue that was interrupted — never a new
            // one, so section isolation is untouched.
            player.play()
        }
    }

    /**
     * Ask Android for the sound before/with playback. Granted
     * or already held: nothing to do. Delayed (call running):
     * pause and resume on gain. Failed: pause, no resume.
     */
    private fun requestAudioFocus() {
        if (!::player.isInitialized) return
        val mode = app.settings.focusDuckMode
        if (focusHeld && focusModeApplied == mode) return
        val audioManager =
            getSystemService(AUDIO_SERVICE) as AudioManager
        val request = AudioFocusRequest.Builder(
            AudioManager.AUDIOFOCUS_GAIN,
        )
            .setAudioAttributes(
                android.media.AudioAttributes.Builder()
                    .setUsage(
                        android.media.AudioAttributes.USAGE_MEDIA,
                    )
                    .setContentType(
                        android.media.AudioAttributes
                            .CONTENT_TYPE_MUSIC,
                    )
                    .build(),
            )
            // Pause mode: tell Android we pause instead of
            // ducking, so prompts arrive as transient loss.
            .setWillPauseWhenDucked(mode == FocusDuckMode.PAUSE)
            .setAcceptsDelayedFocusGain(true)
            .setOnAudioFocusChangeListener(
                audioFocusListener,
                Handler(Looper.getMainLooper()),
            )
            .build()
        audioFocusRequest = request
        focusModeApplied = mode
        val result = runCatching {
            audioManager.requestAudioFocus(request)
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)
        focusHeld =
            result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
                result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
        applyFocusDecision(
            AudioFocusPolicy.onRequestResult(
                state = focusState,
                granted =
                    result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED,
                delayed =
                    result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED,
                isPlaying = player.isPlaying || player.playWhenReady,
            ),
        )
    }

    private fun abandonAudioFocus() {
        val request = audioFocusRequest ?: run {
            focusHeld = false
            return
        }
        runCatching {
            (getSystemService(AUDIO_SERVICE) as AudioManager)
                .abandonAudioFocusRequest(request)
        }
        audioFocusRequest = null
        focusModeApplied = null
        focusHeld = false
    }

    /**
     * The duck/pause choice changed in Settings: restore any
     * duck, hand the old request back, and re-ask with the
     * new choice if playback is running or wanted.
     */
    private fun refreshAudioFocusMode() {
        if (!::player.isInitialized) return
        if (focusModeApplied == app.settings.focusDuckMode) return
        val restore = AudioFocusPolicy.restoreVolumeFor(
            focusState, effectivePlayerVolume(),
        )
        // Clear the duck BEFORE applying the restore
        // (v3.74): mid-crossfade the restore is applied by
        // re-writing both fade gains with the duck factor,
        // which must already read "no duck" or both players
        // stay ducked until the next tick.
        focusState = focusState.copy(
            duckedVolume = null,
            volumeBeforeDuck = null,
        )
        restore?.let { rampPlayerVolume(it) }
        abandonAudioFocus()
        if (player.playWhenReady || focusState.resumeOnGain) {
            requestAudioFocus()
        }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_AUTOPLAY_BT) {
            serviceScope.launch { autoplayOnBluetooth() }
        }
        // v3.88 voice "play X" (MEDIA_PLAY_FROM_SEARCH): the
        // manifest filter lives on this service, so the query
        // is answered here — top hit, its section only, never
        // a mixed results queue (see MediaSearchPolicy).
        if (intent?.action ==
            MediaStore.INTENT_ACTION_MEDIA_PLAY_FROM_SEARCH
        ) {
            val query = MediaSearchPolicy.queryFromExtras(
                intent.getStringExtra(SearchManager.QUERY),
                intent.getStringExtra(MediaStore.EXTRA_MEDIA_TITLE),
                intent.getStringExtra(MediaStore.EXTRA_MEDIA_ARTIST),
            )
            if (query != null) {
                serviceScope.launch { playFromSearch(query) }
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    // Last voice-search query + when it ran: Assistant can
    // fire both the intent and a session search item for one
    // command; the same queue must not restart twice.
    private var lastSearchQuery: String? = null
    private var lastSearchAtMs: Long = 0L

    private suspend fun playFromSearch(query: String) {
        val now = SystemClock.elapsedRealtime()
        if (!MediaSearchPolicy.shouldRunSearch(
                lastSearchQuery, lastSearchAtMs, query, now,
            )
        ) {
            return
        }
        val queue = MediaSearchPolicy.queueForSearch(
            carPlayableSongs(),
            query,
            smartShuffleEnabled = app.settings.smartShuffleEnabled,
            seed = app.settings.smartShuffleSeedOrNull,
        )
        // Stamp only a queue that will actually play
        // (v3.89): an empty/unready attempt must not block
        // the twin delivery of the same command.
        if (queue.isEmpty() || !::player.isInitialized) return
        lastSearchQuery = MediaSearchPolicy.dedupeKey(query)
        lastSearchAtMs = now
        player.setMediaItems(
            aiTaggedKeys().let { aiKeys ->
                queue.map {
                    it.toMediaItem(
                        SEARCH_SOURCE,
                        aiTaggedKeys = aiKeys,
                    )
                }
            },
            0,
            queue.first().skipStartMs ?: 0L,
        )
        player.prepare()
        player.play()
    }

    /**
     * Bind Android's Equalizer/BassBoost to the player's audio
     * session and apply the saved settings. Each effect binds,
     * fails and retries on its own (see [AudioFxPolicy.bindAction]):
     * hardware without one effect leaves the other working, a
     * transient failure is retried on the next track / ready /
     * explicit settings change, and a session that goes away
     * releases both so no effect stays bound to a dead session.
     * Playback itself never crashes over effects.
     *
     * [explicitRetry] is true when the user just changed a setting
     * (the apply command), which always retries a failed bind.
     */
    private fun applyEqualizer(
        explicitRetry: Boolean = false,
        smooth: Boolean = false,
    ) {
        if (!::player.isInitialized) return
        val sessionId = player.audioSessionId
        val resolved = resolvedEq()
        applyEqualizerEffect(sessionId, explicitRetry, resolved, smooth)
        applyBassEffect(sessionId, explicitRetry, resolved, smooth)
    }

    /** The curve for the current route + category (see EqOutputPolicy). */
    private fun resolvedEq(): ResolvedEqPreset {
        val settings = app.settings
        return EqOutputPolicy.resolve(
            autoOutput = settings.eqAutoOutput,
            route = currentRoute,
            category = currentCategory,
            manualPreset = settings.eqPreset,
            customCsv = settings.eqCustomBands,
            manualBassStrength = settings.bassBoost,
            routePresets = EqOutputRoute.entries.associateWith {
                settings.eqRoutePreset(it)
            },
            categoryPresets = ContentCategory.entries.associateWith {
                settings.eqCategoryPreset(it)
            },
        )
    }

    /**
     * Which output the sound is going to, from connected output
     * devices: Bluetooth (car/earbuds/speaker) wins over wired,
     * wired over the phone speaker. A detection failure is the
     * speaker — the safest curve — never a crash.
     */
    private fun detectRoute(): EqOutputRoute = runCatching {
        val audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        val types = audioManager
            .getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .map { it.type }
            .toSet()
        EqOutputPolicy.classifyRoute(
            hasBluetoothOutput = types.any { it in BLUETOOTH_OUTPUT_TYPES },
            hasWiredOutput = types.any { it in WIRED_OUTPUT_TYPES },
        )
    }.getOrDefault(EqOutputRoute.SPEAKER)

    /**
     * Route changed: glide to the new output's curve.
     * Debounced 750 ms (v4.54 hotfix): a Bluetooth device
     * flapping connect/disconnect used to re-glide the EQ
     * curve, 8D bass and loudness boost on every flap —
     * volume and tone stepping by themselves mid-song.
     * Only a route that stays put is applied, once.
     */
    private fun refreshRouteAndApply() {
        routeRefreshJob?.cancel()
        routeRefreshJob = serviceScope.launch {
            delay(ROUTE_DEBOUNCE_MS)
            val route = detectRoute()
            if (route == currentRoute) return@launch
            currentRoute = route
            applyEqualizer(smooth = true)
            // 8D bass cap + pan depth follow the output too
            // (speaker gentler than headphones), ramped so
            // the change never thumps.
            applySurround8d()
            applyLoudnessGainForCurrent()
        }
    }

    /**
     * Push the saved 8D Bass choice to both players (main and
     * any running crossfade overlap) with the current route's
     * bass amount. The processors ramp the change click-free;
     * playback never restarts and no file is touched.
     */
    private fun applySurround8d(immediate: Boolean = false) {
        val enabled = app.settings.surround8dEnabled
        val bass = Surround8dPolicy.bassAmount(currentRoute)
        val depth = Surround8dPolicy.panDepth(currentRoute)
        surroundProcessor.setSurround(
            enabled, bass, immediate, panDepth = depth,
        )
        crossfadeSurroundProcessor?.setSurround(
            enabled, bass, immediate, panDepth = depth,
        )
    }

    private fun applyEqualizerEffect(
        sessionId: Int,
        explicitRetry: Boolean,
        resolved: ResolvedEqPreset,
        smooth: Boolean,
    ) {
        val action = AudioFxPolicy.bindAction(
            boundSessionId = eqBoundSessionId,
            failedSessionId = eqFailedSessionId,
            failedAttempts = eqFailedAttempts,
            sessionId = sessionId,
            explicitRetry = explicitRetry,
        )
        if (action == AudioFxPolicy.BindAction.RELEASE ||
            action == AudioFxPolicy.BindAction.SKIP_FAILED
        ) {
            if (action == AudioFxPolicy.BindAction.RELEASE) {
                releaseEqualizer()
                eqFailedSessionId = 0
                eqFailedAttempts = 0
            }
            return
        }
        try {
            if (action == AudioFxPolicy.BindAction.BIND) {
                releaseEqualizer()
                equalizer = Equalizer(0, sessionId)
                eqBoundSessionId = sessionId
                eqFailedSessionId = 0
                eqFailedAttempts = 0
            }
            val eq = equalizer ?: return
            val settings = app.settings
            eq.enabled = settings.eqEnabled
            if (!settings.eqEnabled) {
                eqRampJob?.cancel()
                lastAppliedLevels = List(AudioFxPolicy.BAND_COUNT) { 0 }
                return
            }
            val range = eq.bandLevelRange
            fun writeLevels(levels: List<Int>) {
                AudioFxPolicy.mapLevelsToDeviceBands(
                    levels,
                    deviceBandCount = eq.numberOfBands.toInt(),
                    rangeMin = range[0].toInt(),
                    rangeMax = range[1].toInt(),
                ).forEachIndexed { band, level ->
                    eq.setBandLevel(band.toShort(), level.toShort())
                }
                lastAppliedLevels = levels
            }
            val from = lastAppliedLevels
            if (smooth && from != null && from != resolved.levels &&
                player.isPlaying
            ) {
                // Glide through interpolated steps (~240 ms total)
                // instead of jumping bands mid-song. A newer apply
                // cancels this ramp and starts from wherever the
                // curve currently is.
                eqRampJob?.cancel()
                eqRampJob = serviceScope.launch {
                    try {
                        EqOutputPolicy.transitionSteps(from, resolved.levels)
                            .forEach { step ->
                                writeLevels(step)
                                delay(EQ_RAMP_STEP_MS)
                            }
                    } catch (_: Exception) {
                        // Effect released mid-ramp; next apply rebinds.
                    }
                }
            } else {
                eqRampJob?.cancel()
                writeLevels(resolved.levels)
            }
        } catch (_: Exception) {
            // No (working) hardware equalizer on this phone for this
            // session: drop it, remember the failure so automatic
            // retries stay bounded, and let bass keep working.
            releaseEqualizer()
            lastAppliedLevels = null
            eqFailedAttempts =
                if (eqFailedSessionId == sessionId) eqFailedAttempts + 1 else 1
            eqFailedSessionId = sessionId
        }
    }

    private fun applyBassEffect(
        sessionId: Int,
        explicitRetry: Boolean,
        resolved: ResolvedEqPreset,
        smooth: Boolean,
    ) {
        val action = AudioFxPolicy.bindAction(
            boundSessionId = bassBoundSessionId,
            failedSessionId = bassFailedSessionId,
            failedAttempts = bassFailedAttempts,
            sessionId = sessionId,
            explicitRetry = explicitRetry,
        )
        if (action == AudioFxPolicy.BindAction.RELEASE ||
            action == AudioFxPolicy.BindAction.SKIP_FAILED
        ) {
            if (action == AudioFxPolicy.BindAction.RELEASE) {
                releaseBassBoost()
                bassFailedSessionId = 0
                bassFailedAttempts = 0
            }
            return
        }
        try {
            if (action == AudioFxPolicy.BindAction.BIND) {
                releaseBassBoost()
                bassBoost = BassBoost(0, sessionId)
                bassBoundSessionId = sessionId
                bassFailedSessionId = 0
                bassFailedAttempts = 0
            }
            val bass = bassBoost ?: return
            val settings = app.settings
            val target = if (settings.eqEnabled) {
                resolved.bassStrength
            } else {
                0
            }
            val from = lastAppliedBass
            if (smooth && from != null && from != target &&
                player.isPlaying && bass.strengthSupported
            ) {
                // Ramp with the bands; strength 0 at the end disables.
                bass.enabled = true
                bassRampJob?.cancel()
                bassRampJob = serviceScope.launch {
                    try {
                        EqOutputPolicy.bassTransitionSteps(from, target)
                            .forEach { step ->
                                if (step > 0) {
                                    bass.setStrength(step.toShort())
                                }
                                lastAppliedBass = step
                                delay(EQ_RAMP_STEP_MS)
                            }
                        bass.enabled = target > 0
                    } catch (_: Exception) {
                        // Effect released mid-ramp; next apply rebinds.
                    }
                }
            } else {
                bassRampJob?.cancel()
                bass.enabled = target > 0
                if (bass.enabled && bass.strengthSupported) {
                    bass.setStrength(target.toShort())
                }
                lastAppliedBass = target
            }
        } catch (_: Exception) {
            releaseBassBoost()
            lastAppliedBass = null
            bassFailedAttempts =
                if (bassFailedSessionId == sessionId) {
                    bassFailedAttempts + 1
                } else {
                    1
                }
            bassFailedSessionId = sessionId
        }
    }

    private fun releaseEqualizer() {
        runCatching { equalizer?.release() }
        equalizer = null
        eqBoundSessionId = 0
    }

    private fun releaseBassBoost() {
        runCatching { bassBoost?.release() }
        bassBoost = null
        bassBoundSessionId = 0
    }

    // ---- crossfade / gapless hand-over (v2.70) ----

    private fun categoryOfItem(item: MediaItem?): ContentCategory? =
        ContentCategory.entries.firstOrNull {
            it.name == item?.mediaMetadata?.extras
                ?.getString(EXTRA_CATEGORY)
        }

    /**
     * Watch for the fade window while crossfade is chosen and
     * playing. Adaptive delay: 200 ms only then, 1 s otherwise,
     * so an idle/paused/off service costs almost nothing.
     */
    private fun startCrossfadeMonitor() {
        if (crossfadeMonitorJob?.isActive == true) return
        crossfadeMonitorJob = serviceScope.launch {
            while (true) {
                // Auto-DJ queues carry a session tag (v3.60):
                // the crossfade engine runs for that queue even
                // when the saved transition mode is off. The
                // saved setting itself is never rewritten, so a
                // normal queue afterwards behaves exactly as
                // before — stopping the DJ restores it by itself.
                val queueTag = if (::player.isInitialized) {
                    player.currentMediaItem?.mediaMetadata
                        ?.extras?.getString(EXTRA_QUEUE_SOURCE)
                } else {
                    null
                }
                // Shared effective decision (v3.69): a tagged
                // Auto-DJ / Mini Arc queue fades even when the
                // global transition mode is OFF.
                val effective = TaggedCrossfadePolicy.effective(
                    queueTag,
                    app.settings.transitionMode,
                    app.settings.crossfadeSeconds,
                    app.settings.crossfadeAllowNaatQawwali,
                )
                val eligible = ::player.isInitialized &&
                    player.isPlaying &&
                    crossfadeState == null &&
                    effective.mode == TransitionMode.CROSSFADE
                if (eligible) maybeStartCrossfade()
                delay(if (eligible) 200L else 1_000L)
            }
        }
    }

    /** Start the overlap if the planner allows it and it is time. */
    private fun maybeStartCrossfade() {
        if (sleepTimerArmed) return
        val rawDuration = player.duration
        if (rawDuration <= 0L) return
        val duration = SkipRangePolicy.effectiveEnd(
            skipRangeForItem(player.currentMediaItem), rawDuration,
        )
        val remaining = duration - player.currentPosition
        if (remaining < CrossfadePolicy.MIN_FADE_MS) return
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex == C.INDEX_UNSET) return
        val currentItem = player.currentMediaItem ?: return
        if (crossfadeBlockedForId == currentItem.mediaId) return
        val nextItem = player.getMediaItemAt(nextIndex)
        val queueTag = currentItem.mediaMetadata.extras
            ?.getString(EXTRA_QUEUE_SOURCE)
        // Next-tag match (v3.70): a tagged fade only runs
        // into an item with the exact same strict tag.
        val nextTag = nextItem.mediaMetadata.extras
            ?.getString(EXTRA_QUEUE_SOURCE)
        val effective = TaggedCrossfadePolicy.effective(
            queueTag,
            app.settings.transitionMode,
            app.settings.crossfadeSeconds,
            app.settings.crossfadeAllowNaatQawwali,
            nextTag = nextTag,
        )
        val plan = CrossfadePolicy.plan(
            TransitionInput(
                mode = effective.mode,
                crossfadeSeconds = effective.crossfadeSeconds,
                currentCategory = categoryOfItem(currentItem),
                nextCategory = categoryOfItem(nextItem),
                // Auto-DJ (explicit mix) may fade inside
                // Naat/Qawwali; Mini Arc only when the user's
                // setting allows. The planner still never
                // crosses a category boundary.
                allowNaatQawwaliCrossfade =
                effective.allowNaatQawwaliCrossfade,
                hasNextTrack = true,
                sameTrack = nextIndex == player.currentMediaItemIndex,
                // Any counted repeat blocks too: the completion
                // seek would look like a manual Next to the
                // counter and transfer its target to the new track.
                repeatOne = player.repeatMode ==
                    Player.REPEAT_MODE_ONE || repeatCounter.isActive,
                sleepTimerArmed = sleepTimerArmed,
                isPlaying = player.isPlaying,
                currentDurationMs = duration,
                nextDurationMs = SkipRangePolicy.usableDurationMs(
                    skipRangeForItem(nextItem),
                    nextItem.mediaMetadata.durationMs ?: 0L,
                ),
                playbackSpeed = player.playbackParameters.speed,
            ),
        )
        if (!plan.isCrossfade || remaining > plan.durationMs) return
        startCrossfade(
            fromIndex = player.currentMediaItemIndex,
            toIndex = nextIndex,
            fromId = currentItem.mediaId,
            nextItem = nextItem,
            tag = effective.tag,
            category = categoryOfItem(currentItem),
            // Fade over what is actually left (a seek into the
            // window starts a shorter fade, never a longer one).
            durationMs = remaining,
        )
    }

    private fun startCrossfade(
        fromIndex: Int,
        toIndex: Int,
        fromId: String,
        nextItem: MediaItem,
        durationMs: Long,
        tag: String? = null,
        category: ContentCategory? = null,
    ) {
        // A duck/restore glide may still be running: its
        // target is the listening level this fade must
        // restore to, and the glide ends there at once so
        // the fade owns the volume from its first step.
        finishVolumeRamp()
        // Base is the unducked listening volume (v3.74):
        // if a duck began before this fade the player sits
        // at the ducked level, and the tick's duck factor
        // reproduces that level on both players. Capturing
        // the ducked level as base would double-duck and
        // strand the volume there after a mid-fade gain.
        val baseVolume = AudioFocusPolicy.crossfadeBaseVolume(
            focusState, player.volume,
        )
        // The overlap player carries the next track's own
        // measured gain from its first sample; the volume fade
        // below only shapes the hand-over, it never re-applies
        // normalisation.
        val nextLoudnessGain = loudnessGainForItem(nextItem)
        val secondaryProcessor = LoudnessGainAudioProcessor().apply {
            setTargetGain(nextLoudnessGain, immediate = true)
        }
        // Same 8D setting as the main player from its first
        // sample, continuing the same orbit phase, so the effect
        // neither drops nor doubles across the hand-over.
        val secondarySurround = Surround8dAudioProcessor().apply {
            setSurround(
                enabled = app.settings.surround8dEnabled,
                bassAmount = Surround8dPolicy.bassAmount(currentRoute),
                immediate = true,
                initialPanPhase = surroundProcessor.currentPanPhase(),
                panDepth = Surround8dPolicy.panDepth(currentRoute),
            )
        }
        crossfadeSurroundProcessor = secondarySurround
        val secondary = ExoPlayer.Builder(
            this,
            LoudnessRenderersFactory(
                this, secondaryProcessor, secondarySurround,
            ),
        )
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                // The main player owns audio focus; the overlap
                // must never duck or pause it.
                false,
            )
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        val state = CrossfadeState(
            fromIndex = fromIndex,
            toIndex = toIndex,
            fromId = fromId,
            baseVolume = baseVolume,
            durationMs = durationMs,
            nextLoudnessGain = nextLoudnessGain,
            toId = nextItem.mediaId,
            tag = tag,
            category = category,
            nextStartMs = skipRangeForItem(nextItem).startMs ?: 0L,
        )
        crossfadeState = state
        crossfadePlayer = secondary
        secondary.volume = 0f
        secondary.repeatMode = Player.REPEAT_MODE_OFF
        // Same section (the planner guarantees it), so the
        // current speed is the next track's speed too.
        // Mid-fade changes mirror through
        // onPlaybackParametersChanged (v3.74).
        CrossfadePolicy.secondarySpeed(
            player.playbackParameters.speed,
        )?.let { secondary.setPlaybackSpeed(it) }
        secondary.addListener(object : Player.Listener {
            override fun onPlayerError(
                error: androidx.media3.common.PlaybackException,
            ) {
                // Next file unreadable on the overlap player:
                // abandon the fade, restore volume, and let the
                // main player's own error-skip handle it at the
                // natural hand-over. Never retry this track.
                if (crossfadeState === state) {
                    cancelCrossfade(blockRetry = true)
                }
            }
        })
        val nextStart = skipRangeForItem(nextItem).startMs ?: 0L
        // Share the main player's audio session before the
        // item is set (v3.76), so the Equalizer/BassBoost
        // bound to that session shape the incoming track
        // during the overlap too — before this the overlap
        // played flat and the tone jumped at hand-over.
        // Phone/OEM risk: some audio stacks ignore or
        // reject a shared session, or route effects on it
        // differently, so a failure here must never break
        // the crossfade — the overlap then simply keeps
        // its own session (plain sound) and the main
        // player's EQ applies again from hand-over, as
        // before. Needs a phone check on the real device.
        AudioFxPolicy.secondaryEqSessionId(player.audioSessionId)
            ?.let { sessionId ->
                runCatching { secondary.setAudioSessionId(sessionId) }
            }
        secondary.setMediaItem(nextItem, nextStart)
        secondary.prepare()
        secondary.play()
        crossfadeJob = serviceScope.launch {
            while (true) {
                delay(50L)
                if (crossfadeState !== state) return@launch
                // Revalidate the exact to-track, category
                // and tag every step (v3.69): a shuffle
                // rebuild or queue edit cancels the fade.
                // Global OFF never cancels a tagged fade.
                val nextIdx = player.nextMediaItemIndex
                val nextItemNow = if (nextIdx == C.INDEX_UNSET) {
                    null
                } else {
                    player.getMediaItemAt(nextIdx)
                }
                val stillSafe = player.isPlaying &&
                    !sleepTimerArmed &&
                    TaggedCrossfadePolicy.stillSafe(
                        fadeTag = state.tag,
                        fadeToId = state.toId,
                        fadeCategory = state.category,
                        currentTag = player.currentMediaItem
                            ?.mediaMetadata?.extras
                            ?.getString(EXTRA_QUEUE_SOURCE),
                        nextId = nextItemNow?.mediaId,
                        nextCategory = categoryOfItem(nextItemNow),
                        globalMode = app.settings.transitionMode,
                        globalAllowNaatQawwali =
                        app.settings.crossfadeAllowNaatQawwali,
                        // Current category + next tag too
                        // (v3.70): a mid-fade section or tag
                        // change cancels the overlap.
                        currentCategory = categoryOfItem(
                            player.currentMediaItem,
                        ),
                        nextTag = nextItemNow?.mediaMetadata
                            ?.extras
                            ?.getString(EXTRA_QUEUE_SOURCE),
                    ) &&
                    player.repeatMode != Player.REPEAT_MODE_ONE &&
                    !repeatCounter.isActive &&
                    player.currentMediaItemIndex == state.fromIndex &&
                    player.currentMediaItem?.mediaId == state.fromId &&
                    secondary.playbackState != Player.STATE_ENDED &&
                    SkipRangePolicy.overlapElapsedSafe(
                        secondary.currentPosition,
                        state.nextStartMs,
                        state.durationMs,
                    )
                if (!stillSafe) {
                    cancelCrossfade(blockRetry = true)
                    return@launch
                }
                val remaining = SkipRangePolicy.effectiveEnd(
                    skipRangeForItem(player.currentMediaItem),
                    player.duration,
                ) - player.currentPosition
                val rawProgress = (
                    1f - remaining.toFloat() /
                        state.durationMs.toFloat()
                    ).coerceIn(0f, 1f)
                // Smoothed (v3.72): gains glide onto the raw
                // curve instead of jumping when the fade
                // started late or the overlap buffered; the
                // hand-over below still keys on raw remaining.
                val progress = CrossfadePolicy.smoothedProgress(
                    previous = state.lastProgress,
                    target = rawProgress,
                    durationMs = state.durationMs,
                )
                state.lastProgress = progress
                // Normalisation lives in each player's PCM gain
                // stage (current track on the main player, next
                // track on the overlap), so the fade maths here
                // deliberately carries no normalisation factor:
                // applying it again in volume would double it.
                // The duck factor DOES belong here (v3.74):
                // both players scale by it on every tick, so
                // a mid-fade audio-focus duck is never
                // overwritten back to full volume.
                applyCrossfadeVolumes(state, secondary)
                if (remaining <= 150L || progress >= 1f) {
                    if (secondary.playbackState ==
                        Player.STATE_READY
                    ) {
                        completeCrossfade(state, secondary)
                    } else {
                        // Overlap never became ready: do not skip
                        // the tail early; restore and hand over
                        // naturally.
                        cancelCrossfade(blockRetry = true)
                    }
                    return@launch
                }
            }
        }
    }

    /**
     * Hand over: seek the main player to the next item at the
     * position the overlap reached and restore the listening
     * volume. The transition listener then does its usual work
     * (category speed/EQ, play counting, session save) exactly
     * as for any other advance; the repeat counter cannot be
     * active here because the planner blocked that case.
     */
    private fun completeCrossfade(
        state: CrossfadeState,
        secondary: ExoPlayer,
    ) {
        val targetPosition = secondary.currentPosition.coerceAtLeast(0L)
        crossfadeState = null
        crossfadePlayer = null
        crossfadeSurroundProcessor = null
        crossfadeJob = null
        crossfadeBlockedForId = null
        runCatching {
            secondary.pause()
            secondary.release()
        }
        // The main player now plays the next track: its gain
        // stage takes that track's measured gain (the transition
        // listener re-resolves it from the cache as well).
        loudnessProcessor.setTargetGain(state.nextLoudnessGain)
        // Internal advance (v3.71): this seek is the fade
        // hand-over, not a manual Next — the outgoing track
        // reached its effective end and records FULL.
        sampleAiSegments()
        markInternalAdvance(
            state.fromId.toLongOrNull(),
            state.toId.toLongOrNull(),
        )
        player.seekTo(state.toIndex, targetPosition)
        // Still ducked if a duck is in force (v3.74): the
        // hand-over must not blast full volume under the
        // prompt, and the ducked level left here is what
        // the later focus gain matches to restore the base.
        player.volume = AudioFocusPolicy.volumeAfterCrossfade(
            focusState, state.baseVolume,
        )
    }

    /**
     * Abandon a running fade: stop the overlap and put the
     * listening volume back exactly. Safe to call when no fade
     * is running (every cancel hook does).
     */
    private fun cancelCrossfade(
        restoreVolume: Boolean = true,
        blockRetry: Boolean = false,
        snapVolume: Boolean = false,
    ) {
        val state = crossfadeState
        if (state == null) {
            // v3.73 interrupt: no fade, but a duck/restore
            // glide may still be writing. A manual pause or
            // rapid skip ends it at its target at once, so
            // no stale ramp reaches the next track.
            if (snapVolume && restoreVolume) finishVolumeRamp()
            return
        }
        crossfadeState = null
        crossfadeSurroundProcessor = null
        crossfadeJob?.cancel()
        crossfadeJob = null
        crossfadePlayer?.let { secondary ->
            runCatching {
                secondary.pause()
                secondary.release()
            }
        }
        crossfadePlayer = null
        if (blockRetry) crossfadeBlockedForId = state.fromId
        if (restoreVolume && ::player.isInitialized) {
            // Restore target is still ducked while a duck
            // is in force (v3.74), exactly as on completion:
            // cancelling a fade must not un-duck under a
            // prompt, and the focus gain later restores the
            // base from this ducked level. (A user pause
            // that already cleared the duck restores full.)
            val restoreTarget =
                AudioFocusPolicy.volumeAfterCrossfade(
                    focusState, state.baseVolume,
                )
            val snapTarget = VolumeRampPolicy.interruptTarget(
                crossfadeBaseVolume = restoreTarget,
                rampTarget = volumeRampTarget,
                snap = snapVolume,
            )
            if (snapTarget != null) {
                // Manual pause / rapid skip (v3.73): end at
                // the exact listening level now; the ramp
                // job is cancelled so nothing writes later.
                volumeRampJob?.cancel()
                volumeRampJob = null
                volumeRampTarget = null
                player.volume = snapTarget
            } else {
                // Glide back to the listening level (v3.72):
                // a mid-fade cancel used to jump from the
                // faded gain to full in one step. Under an
                // armed sleep timer rampPlayerVolume writes
                // instantly, so the sleep fade captures the
                // exact base.
                rampPlayerVolume(restoreTarget)
            }
        }
    }

    /**
     * Apply the saved speed and EQ category for [songId]'s category.
     * Owned here in the service so every entry point gets it — phone
     * UI, car, Bluetooth autoplay, resumption — and so a
     * podcast/preview speed can never leak into a library queue (or
     * a Songs speed into Naat/Qawwali). Only speed and the EQ curve
     * follow the track; queues themselves stay strictly one section
     * as before, and a category EQ override never crosses sections.
     */
    private fun applyCategorySettings(songId: Long) {
        serviceScope.launch {
            val song = app.repository.getSongById(songId)
            if (song == null) {
                // Lookup failed for a library track: neutral
                // 1x, never a stale slow speed left stuck on
                // from an earlier queue (v4.54 hotfix).
                if (currentSongId() == songId &&
                    player.playbackParameters.speed != 1f
                ) {
                    player.setPlaybackSpeed(1f)
                }
                return@launch
            }
            // Playback may have moved on while the lookup ran.
            if (currentSongId() != songId) return@launch
            // Strict (v3.78): an unknown stored category is not
            // Songs — neutral 1x and no category EQ override,
            // exactly like a stream, never the Songs settings.
            val category =
                CategoryPlaybackPolicy.categoryOrNull(song.category)
            val speed = CategoryPlaybackPolicy.speedFor(
                song.category,
            ) { app.settings.speedForCategory(it) }
            if (player.playbackParameters.speed != speed) {
                player.setPlaybackSpeed(speed)
            }
            if (category != currentCategory) {
                currentCategory = category
                // Glide to this section's curve (override or output).
                applyEqualizer(smooth = true)
                // The widget's section label follows the real
                // category once the lookup lands.
                publishWidgetState()
            }
        }
    }


    /** Episode id of a podcast item, else null. */
    private fun podcastEpisodeId(item: MediaItem?): String? =
        item?.mediaId
            ?.takeIf { it.startsWith(PODCAST_PREFIX) }
            ?.removePrefix(PODCAST_PREFIX)
            ?.takeIf { it.isNotBlank() }

    /**
     * Per-show podcast pref for [item] (v4.59 slice A):
     * keyed by the episode row's subscription URL, else
     * its show name, else the item's artist for an ad-hoc
     * link with no row yet. Null for library/preview/radio
     * and for a podcast with no known show (global speed,
     * no skip, gain 1 — exactly the old behaviour).
     * Phone-only store; never backup, never Gemini.
     */
    private fun podcastShowPrefForItem(
        item: MediaItem?,
    ): PodcastShowPref? {
        val episodeId = podcastEpisodeId(item) ?: return null
        val episode = PodcastDownloadManager.episodes.value
            .firstOrNull { it.id == episodeId }
        return PodcastShowPrefsStore.fromContext(this).read(
            subscriptionUrl = episode?.sourceSubscriptionUrl,
            show = episode?.show?.takeIf { it.isNotBlank() }
                ?: item?.mediaMetadata?.artist?.toString(),
        )
    }

    private fun skipRangeForItem(
        item: MediaItem?,
        durationMs: Long? = null,
    ): SkipRange {
        // Podcast branch (v4.59 slice A): per-show
        // intro/outro, outro duration-relative. A library
        // song's range never reaches a podcast and a show
        // range never reaches Songs/Naat/Qawwali.
        if (podcastEpisodeId(item) != null) {
            val episode = PodcastDownloadManager.episodes.value
                .firstOrNull { it.id == podcastEpisodeId(item) }
            val duration = durationMs?.takeIf { it > 0L }
                ?: item?.mediaMetadata?.durationMs
                    ?.takeIf { it > 0L }
                ?: episode?.durationMs?.takeIf { it > 0L }
                ?: 0L
            return PodcastShowPrefPolicy.skipRange(
                podcastShowPrefForItem(item), duration,
            )
        }
        val songId = item?.mediaId?.toLongOrNull() ?: return SkipRange()
        val song = loudnessBySongId[songId] ?: return SkipRange()
        return SkipRangePolicy.sanitize(
            song.skipStartMs, song.skipEndMs,
            (item.mediaMetadata.durationMs ?: song.durationSec * 1000L),
        )
    }

    /**
     * A podcast reached its per-show outro end (v4.59
     * slice A): that is a finish, not a pause point. The
     * episode is marked played (resume point dropped by
     * the planner), the single saved-podcast slot clears,
     * and interest accrual closes — so no later periodic,
     * pause or screen save can resurrect a resume point
     * inside the outro. Caller pauses the player.
     */
    private fun finishPodcastAtOutro(item: MediaItem?) {
        val episodeId = podcastEpisodeId(item) ?: return
        finishPodcastInterest(System.currentTimeMillis())
        if (PodcastDownloadManager.isKnownEpisode(episodeId)) {
            PodcastDownloadManager.setEpisodePlayed(
                episodeId, true,
            )
        }
        SavedPodcastStore.clear(SavedPodcastStore.prefs(this))
    }

    /** True when [positionMs] is at/past the show outro end. */
    private fun podcastOutroReached(
        item: MediaItem?,
        positionMs: Long,
        durationMs: Long,
    ): Boolean = podcastEpisodeId(item) != null &&
        PodcastShowPrefPolicy.outroReached(
            podcastShowPrefForItem(item), positionMs, durationMs,
        )

    private fun startSkipMonitor() {
        if (skipMonitorJob?.isActive == true) return
        skipMonitorJob = serviceScope.launch {
            while (true) {
                delay(200L)
                if (!::player.isInitialized) continue
                // Played-segment sampling (v3.71) runs even
                // during a crossfade (the outgoing track is
                // still sounding on the main player) and on
                // pause, so percent is media really heard.
                sampleAiSegments()
                if (!player.isPlaying) continue
                if (crossfadeState != null) continue
                val item = player.currentMediaItem ?: continue
                if (skipOverrideForId == item.mediaId) continue
                val duration = player.duration.takeIf { it > 0L }
                    ?: item.mediaMetadata.durationMs
                    ?: PodcastDownloadManager.episodes.value
                        .firstOrNull {
                            it.id == podcastEpisodeId(item)
                        }?.durationMs?.takeIf { it > 0L }
                    ?: continue
                val range = skipRangeForItem(item, duration)
                if (!range.isSet) continue
                val start = range.startMs
                if (start != null && player.currentPosition < start - 250L) {
                    suppressSkipSeekMark = true
                    player.seekTo(player.currentMediaItemIndex, start)
                    continue
                }
                if (SkipRangePolicy.shouldAdvance(range, player.currentPosition, duration)) {
                    advancePastSkipEnd(range)
                }
            }
        }
    }

    /**
     * The track reached its outro-skip end: an internal
     * advance (v3.71), so its AI outcome is FULL exactly
     * like a natural end — the seek that follows must never
     * read as a manual Next/skip.
     */
    private fun recordOutroFullAndRestart(startMs: Long) {
        sampleAiSegments()
        recordAiOutcome(
            AiOutcomePolicy.outcome(
                AiTransitionKind.AUTO,
                aiPlayedSegments.songId,
                aiPlayedSegments.songId,
                internalAdvance = true,
                playedMs = aiPlayedSegments.playedMs(),
                segmentPercent = aiPlayedSegments.percent(),
            ),
        )
        val item = player.currentMediaItem
        val (durationMs, rangeStartMs, rangeEndMs) =
            aiSegmentRange(item)
        aiPlayedSegments.start(
            songId = item?.mediaId?.toLongOrNull(),
            durationMs = durationMs,
            rangeStartMs = rangeStartMs,
            rangeEndMs = rangeEndMs,
            positionMs = startMs,
            isPlaying = player.isPlaying,
            nowMs = SystemClock.elapsedRealtime(),
        )
    }

    private fun advancePastSkipEnd(range: SkipRange) {
        val start = range.startMs ?: 0L
        val counterActive = repeatCounter.isActive &&
            repeatCounter.trackId == currentSongId()
        if (player.repeatMode == Player.REPEAT_MODE_ONE || counterActive) {
            // A counted repeat wraps by hand: count it exactly like a
            // natural REPEAT transition, never as a manual Next.
            if (counterActive && !repeatCounter.isFinalPlay) {
                applyRepeatAction(repeatCounter.onRepeatTransition(currentSongId()))
                playCountTracker.onTransition(currentSongId())
                recordOutroFullAndRestart(start)
                suppressSkipSeekMark = true
                player.seekTo(player.currentMediaItemIndex, start)
                maybeRecordPlay()
                return
            }
            if (!counterActive) {
                recordOutroFullAndRestart(start)
                suppressSkipSeekMark = true
                player.seekTo(player.currentMediaItemIndex, start)
                return
            }
            // Final counted play: fall through to advance, cancelling
            // the counter instead of transferring it to the next song.
            cancelRepeatOnNextTransition = true
        }
        val next = player.nextMediaItemIndex
        suppressSkipSeekMark = true
        sampleAiSegments()
        when {
            next != C.INDEX_UNSET -> {
                markInternalAdvance(
                    currentSongId(),
                    player.getMediaItemAt(next).mediaId
                        .toLongOrNull(),
                )
                player.seekToNextMediaItem()
            }
            player.repeatMode == Player.REPEAT_MODE_ALL && player.mediaItemCount > 0 -> {
                markInternalAdvance(
                    currentSongId(),
                    player.getMediaItemAt(0).mediaId
                        .toLongOrNull(),
                )
                player.seekTo(0, skipRangeForItem(player.getMediaItemAt(0)).startMs ?: 0L)
            }
            else -> {
                // Outro end with nowhere to advance: the
                // track completed its effective range. FULL
                // now, tracker cleared, so a later manual
                // move cannot turn it into a skip.
                recordAiOutcome(
                    AiOutcomePolicy.outcome(
                        AiTransitionKind.ENDED,
                        aiPlayedSegments.songId,
                        null,
                        internalAdvance = true,
                        playedMs = aiPlayedSegments.playedMs(),
                        segmentPercent = aiPlayedSegments.percent(),
                    ),
                )
                aiPlayedSegments.clear()
                // Podcast outro (v4.59 slice A): played,
                // resume cleared, then pause — verified
                // here, never left sounding into the outro.
                if (podcastEpisodeId(player.currentMediaItem) != null) {
                    finishPodcastAtOutro(player.currentMediaItem)
                }
                player.pause()
            }
        }
    }

    // ---- loudness normalisation (v2.72) ----

    /**
     * Measured gain for [song] under the current settings, or
     * exactly 1 when normalisation is off for its section, the
     * track is unmeasured, or the file no longer matches the
     * measurement. EQ/bass boost downstream reserves extra
     * headroom so a boosted quiet track still cannot clip.
     */
    private fun loudnessGainForSong(song: Song): Float {
        // Strict (v3.78): unknown category reads as null, and
        // LoudnessPolicy never normalises a null category — the
        // gain stays neutral instead of borrowing Songs'.
        val category =
            CategoryPlaybackPolicy.categoryOrNull(song.category)
        val enabled = LoudnessPolicy.isEnabled(
            globalEnabled = app.settings.loudnessNormalizationEnabled,
            category = category,
            categoryEnabled = {
                app.settings.loudnessEnabledForCategory(it)
            },
        )
        val boostDb = VolumeBoostPolicy.effectiveDb(
            perSongDb = when (currentRoute) {
                EqOutputRoute.SPEAKER -> song.boostSpeakerDb
                EqOutputRoute.WIRED -> song.boostHeadphoneDb
                EqOutputRoute.BLUETOOTH_CAR -> song.boostCarDb
            },
            routeDefaultDb = when (currentRoute) {
                EqOutputRoute.SPEAKER -> app.settings.boostSpeakerDb
                EqOutputRoute.WIRED -> app.settings.boostHeadphoneDb
                EqOutputRoute.BLUETOOTH_CAR -> app.settings.boostCarDb
            },
            route = currentRoute,
        )
        if (!enabled) {
            return VolumeBoostPolicy.linear(
                VolumeBoostPolicy.combinedGainDb(0.0, boostDb, null),
            )
        }
        val lufs = song.loudnessLufs
        val peak = song.loudnessPeakDbfs
        val file = java.io.File(song.filePath)
        val measured = lufs != null && peak != null && file.isFile &&
            LoudnessPolicy.isMeasurementCurrent(
                song.loudnessFileSize,
                song.loudnessFileModifiedAt,
                file.length(),
                file.lastModified(),
            )
        if (!measured) {
            return VolumeBoostPolicy.linear(
                VolumeBoostPolicy.combinedGainDb(0.0, boostDb, null),
            )
        }
        // Headroom for everything downstream of the gain stage:
        // EQ/bass boost, plus the 8D bass/pan/reverb when its
        // toggle is on, so loudness + volume boost + 8D together
        // stay inside the total-gain cap (the 8D limiter is the
        // final guard either way).
        val eqHeadroomDb =
            (if (app.settings.eqEnabled ||
                app.settings.eqAutoOutput || app.settings.bassBoost > 0
            ) {
                EQ_HEADROOM_DB
            } else {
                0.0
            }) + if (app.settings.surround8dEnabled) {
                SURROUND_HEADROOM_DB
            } else {
                0.0
            }
        val loudnessDb = LoudnessPolicy.gainDb(
            enabled = true,
            measurement = LoudnessMeasurement(lufs!!, peak!!),
            extraHeadroomDb = eqHeadroomDb,
        )
        return VolumeBoostPolicy.linear(
            VolumeBoostPolicy.combinedGainDb(loudnessDb, boostDb, peak),
        )
    }

    /**
     * Gain for a queue item. Podcast branch (v4.59 slice
     * A): the per-show gain, route-capped. Preview/radio/
     * unknown items stay at exactly 1, so neither a library
     * gain nor a show gain can leak into them.
     */
    private fun loudnessGainForItem(item: MediaItem?): Float {
        if (podcastEpisodeId(item) != null) {
            return PodcastShowPrefPolicy.gainLinear(
                podcastShowPrefForItem(item), currentRoute,
            )
        }
        val songId = item?.mediaId?.toLongOrNull() ?: return 1f
        val song = loudnessBySongId[songId] ?: return 1f
        return loudnessGainForSong(song)
    }

    /**
     * Point the main player's gain stage at the current track.
     * Synchronous from the cache when possible; a cache miss
     * (service just started) resolves from the database and
     * applies only if that track is still current. A
     * podcast/preview or empty player resets to exactly 1, so a
     * library track's gain can never leak into a stream.
     */
    private fun applyLoudnessGainForCurrent(
        slowGlide: Boolean = false,
    ) {
        if (!::player.isInitialized) return
        val songId = currentSongId()
        if (songId == null) {
            // Podcast: its show gain (v4.59 slice A).
            // Preview/radio/empty: exactly 1 — the leak
            // guard, a library or show gain never carries.
            loudnessProcessor.setTargetGain(
                loudnessGainForItem(player.currentMediaItem),
                slowGlide = slowGlide,
            )
            return
        }
        val cached = loudnessBySongId[songId]
        if (cached != null) {
            loudnessProcessor.setTargetGain(
                loudnessGainForSong(cached),
                slowGlide = slowGlide,
            )
            return
        }
        serviceScope.launch {
            val song = app.repository.getSongById(songId)
                ?: return@launch
            if (currentSongId() == songId) {
                loudnessProcessor.setTargetGain(
                    loudnessGainForSong(song),
                    slowGlide = slowGlide,
                )
            }
        }
    }

    /** Wake background measurement, playing/next track first. */
    private fun requestLoudnessScan() {
        if (!::player.isInitialized) {
            app.loudnessAnalysis.requestScan()
            return
        }
        val ids = mutableListOf<Long>()
        currentSongId()?.let { ids.add(it) }
        val nextIndex = player.nextMediaItemIndex
        if (nextIndex != C.INDEX_UNSET) {
            player.getMediaItemAt(nextIndex).mediaId
                .toLongOrNull()?.let { ids.add(it) }
        }
        app.loudnessAnalysis.requestScan(ids)
    }

    // ---- service-side repeat counter ----

    /** The counted track's id, or null for preview/podcast/nothing. */
    private fun currentSongId(): Long? =
        if (::player.isInitialized) {
            player.currentMediaItem?.mediaId?.toLongOrNull()
        } else {
            null
        }

    /**
     * The one merged session-extras bundle (v4.34): repeat
     * counter state plus the radio ICY title. Every publish
     * and every command result carries both, so a repeat
     * update can never erase the title and a title update
     * can never erase the repeat state.
     */
    private fun sessionExtrasBundle(): Bundle {
        val state = repeatCounter.snapshot()
        return Bundle().apply {
            putInt(EXTRA_REPEAT_TARGET, state.target)
            putInt(EXTRA_REPEAT_COMPLETED, state.completed)
            putLong(EXTRA_REPEAT_TRACK_ID, state.trackId ?: -1L)
            putBoolean(EXTRA_REPEAT_FINISHED, state.finished)
            putString(EXTRA_REPEAT_BADGE, state.badge)
            radioNowPlaying?.let { nowPlaying ->
                putString(
                    EXTRA_RADIO_NOW_PLAYING_MEDIA_ID,
                    nowPlaying.mediaId,
                )
                putString(
                    EXTRA_RADIO_NOW_PLAYING_TITLE,
                    nowPlaying.title,
                )
            }
            // Healed favourite (v4.38): the live station
            // after a service-side heal, media-id bound
            // like the ICY title. A controller showing
            // this station can adopt the fresh URL; any
            // other station ignores it.
            healedRadioStation?.let { healed ->
                putString(
                    EXTRA_RADIO_HEALED_MEDIA_ID,
                    healed.radioMediaId(),
                )
                putString(
                    EXTRA_RADIO_HEALED_STREAM_URL,
                    healed.streamUrl,
                )
                putString(
                    EXTRA_RADIO_HEALED_NAME, healed.name,
                )
            }
            // Failed station (v4.41): media-id bound,
            // one-shot; the controller turns the code
            // into the existing plain radio message.
            failedRadioStation?.let { (mediaId, errorCode) ->
                putString(EXTRA_RADIO_FAILED_MEDIA_ID, mediaId)
                putInt(EXTRA_RADIO_FAILED_ERROR_CODE, errorCode)
            }
            // Headset resume offer (v4.35): the interrupted
            // track and how long the tap window has left,
            // so an in-app chip can show the same offer the
            // notification button carries. Absent = no offer.
            headsetResumeOffer?.let { offer ->
                putString(
                    EXTRA_HEADSET_RESUME_MEDIA_ID,
                    offer.mediaId,
                )
                putLong(
                    EXTRA_HEADSET_RESUME_REMAINING_MS,
                    HeadsetResumePolicy.remainingMs(
                        offer,
                        SystemClock.elapsedRealtime(),
                    ),
                )
            }
        }
    }

    /** Push the merged extras to every controller. */
    private fun publishSessionExtras() {
        mediaLibrarySession?.setSessionExtras(sessionExtrasBundle())
    }

    /** Push the counter state to every controller (UI badge). */
    private fun publishRepeatState() {
        publishSessionExtras()
    }

    /**
     * Drop the ICY title (station change, stop, error) and
     * tell controllers through the merged bundle. A title
     * that is already gone publishes nothing.
     */
    private fun clearRadioNowPlaying() {
        if (radioNowPlaying == null) return
        radioNowPlaying = null
        publishSessionExtras()
    }

    /**
     * Radio station heal (v4.38 favourite, v4.41 any
     * station): a station whose saved stream URL died
     * (definitive dead-stream codes only, see
     * [RadioBrowser.shouldHealStation]) — or that hung
     * in BUFFERING until the watchdog expired — is
     * refreshed by uuid exactly once per dead URL and
     * replayed, in the background, screen off, or in
     * the car, not only while the radio screen happens
     * to be open. Favourite or not makes no difference
     * to the one try; a favourite additionally merges
     * the fresh URL back into stored favourites.
     *
     * Returns true when this failure is owned by the
     * heal (fetch started, or the same heal already in
     * flight) so the caller skips the skip/stop path;
     * false leaves the existing error handling exact.
     * [failureErrorCode] is the code whose existing
     * plain message shows if the heal cannot revive
     * the station.
     */
    private fun maybeHealRadioStation(
        errorCode: Int?,
        errorMediaId: String?,
        watchdogExpired: Boolean = false,
        failureErrorCode: Int = errorCode
            ?: androidx.media3.common.PlaybackException
                .ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    ): Boolean {
        if (!StreamRecoveryPolicy.isRadioMediaId(errorMediaId)) {
            return false
        }
        val item = player.currentMediaItem
        val errorUri = item?.localConfiguration?.uri?.toString()
        val favourites = RadioBrowser.decodeStations(
            app.settings.radioFavouritesRaw,
        )
        val target = RadioHealPolicy.stationForError(
            favourites = favourites,
            mediaId = errorMediaId,
            currentUri = errorUri,
            shownName = item?.mediaMetadata?.title?.toString(),
            shownCountry = item?.mediaMetadata?.artist
                ?.toString(),
            shownArtworkUri = item?.mediaMetadata?.artworkUri
                ?.toString(),
        ) ?: return false
        val favourite = target.station
        if (!RadioBrowser.shouldHealStation(
                favourite,
                attemptedKeys = healAttemptedKeys(),
                errorCode = errorCode,
                watchdogExpired = watchdogExpired,
            )
        ) {
            return false
        }
        val key = RadioBrowser.healAttemptKey(favourite)
            ?: return false
        if (radioHealInFlightKey == key) {
            // The same dead URL already has its one
            // fetch running; a repeat error while it
            // flies must not start a second one or fall
            // through to stop/skip under it.
            return true
        }
        radioHealInFlightKey = key
        radioHealJob?.cancel()
        radioHealJob = serviceScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    RadioBrowser.fetchByUuidOutcome(
                        favourite.uuid,
                    )
                }.getOrDefault(
                    RadioBrowser.HealFetchOutcome
                        .TransportFailure,
                )
            }
            radioHealInFlightKey = null
            radioHealJob = null
            val healed = (outcome as?
                RadioBrowser.HealFetchOutcome.Found)
                ?.station
            if (healed == null) {
                // v4.51 Core 6: answered-empty burns +
                // persists the attempt (the directory
                // spoke; this dead URL is not re-healed
                // every cold start). Transport failure
                // burns nothing — the heal stays
                // available for a later play press.
                // Either way stop paused with the plain
                // radio face, exactly like the error
                // path's STOP.
                if (outcome is RadioBrowser
                        .HealFetchOutcome.AnsweredEmpty
                ) {
                    burnHealAttempt(key)
                }
                stopAfterFailedRadioHeal(
                    errorMediaId, failureErrorCode,
                )
                return@launch
            }
            // Directory answered: this dead URL has had
            // its one heal, even if the answer carries
            // the same (still dead) URL — no loop.
            burnHealAttempt(key)
            // Fresh favourites merge: re-read storage at
            // apply time so a favourite added/removed
            // during the fetch is never resurrected or
            // lost; refresh only rewrites the matching
            // row's stream facts, membership untouched.
            val freshFavourites = RadioBrowser
                .decodeStations(
                    app.settings.radioFavouritesRaw,
                )
            val merged = RadioBrowser.refreshFavourites(
                freshFavourites, listOf(healed),
            )
            if (merged != freshFavourites) {
                app.settings.radioFavouritesRaw =
                    RadioBrowser.encodeStations(merged)
            }
            // Recent refresh (v4.42): the same heal must
            // reach the stored Recent list too — it kept
            // the dead URL while this dead URL's one heal
            // attempt was already spent, so tapping the
            // Recent row replayed the corpse. Decode ->
            // refresh -> encode, order/count unchanged,
            // written only when a row really changed.
            val freshRecent = RadioBrowser.decodeRecent(
                app.settings.radioRecentRaw,
            )
            val mergedRecent = RadioBrowser.refreshRecent(
                freshRecent, healed, favourite.streamUrl,
            )
            if (mergedRecent != freshRecent) {
                app.settings.radioRecentRaw =
                    RadioBrowser.encodeRecent(mergedRecent)
            }
            // Browse-cache refresh (v4.45): the same
            // heal reaches every cached browse list
            // too — uuid or exact dead-URL match,
            // order/count/savedAt unchanged, written
            // only when a row really changed. The
            // offline list must not replay the corpse
            // after the one heal was spent.
            val freshCache = RadioBrowser.decodeCache(
                app.settings.radioCacheRaw,
            )
            val mergedCache = RadioBrowser.refreshCache(
                freshCache, healed, favourite.streamUrl,
            )
            if (mergedCache != freshCache) {
                app.settings.radioCacheRaw =
                    RadioBrowser.encodeCache(mergedCache)
            }
            val healedStation = RadioHealPolicy
                .healedStation(favourite, healed)
            // Revalidate before touching the player:
            // same item, same dead URI, and the user's
            // play intent as it stands NOW.
            val currentItem = player.currentMediaItem
            when (
                RadioHealPolicy.applyAction(
                    errorMediaId = errorMediaId,
                    errorUri = errorUri,
                    currentMediaId = currentItem?.mediaId,
                    currentUri = currentItem
                        ?.localConfiguration?.uri?.toString(),
                    healed = healed,
                    playWhenReady = player.playWhenReady,
                )
            ) {
                RadioHealPolicy.ApplyAction.PLAY_HEALED,
                RadioHealPolicy.ApplyAction
                    .STAY_PAUSED_HEALED,
                -> {
                    val index = player.currentMediaItemIndex
                    player.replaceMediaItem(
                        index,
                        healedStation.toRadioMediaItem(),
                    )
                    player.seekToDefaultPosition()
                    player.prepare()
                    if (player.playWhenReady) {
                        player.play()
                    } else {
                        // Paused during the fetch: healed
                        // in place, never force-played.
                        player.pause()
                    }
                    healedRadioStation = healedStation
                    publishSessionExtras()
                    healedRadioStation = null
                    refreshCustomLayout()
                    publishWidgetState()
                }
                RadioHealPolicy.ApplyAction.MERGE_ONLY -> {
                    // Player moved on, or the directory
                    // still lists the dead URL: the
                    // favourites merge above is the whole
                    // heal. If the dead station is still
                    // current, land paused like STOP.
                    if (player.currentMediaItem?.mediaId ==
                        errorMediaId
                    ) {
                        stopAfterFailedRadioHeal(
                            errorMediaId, failureErrorCode,
                        )
                    }
                }
            }
        }
        publishWidgetState()
        return true
    }

    /**
     * A heal that could not revive the station lands
     * exactly where the plain error path's STOP lands:
     * paused, neutral AI outcome, truthful radio face,
     * and the clean existing error message for
     * [failureErrorCode] published one-shot to
     * controllers (v4.41 — a watchdog stop has no
     * PlaybackException of its own to show). Only while
     * the dead station is still current — a station the
     * user already replaced is theirs. Never auto-plays:
     * paused is where it lands, play stays the user's.
     */
    private fun stopAfterFailedRadioHeal(
        errorMediaId: String?,
        failureErrorCode: Int,
    ) {
        if (errorMediaId == null ||
            player.currentMediaItem?.mediaId != errorMediaId
        ) {
            return
        }
        aiPlayedSegments.clear()
        clearRadioNowPlaying()
        cancelRadioWatchdog()
        player.pause()
        failedRadioStation = errorMediaId to failureErrorCode
        publishSessionExtras()
        failedRadioStation = null
        refreshCustomLayout()
        publishWidgetState()
    }

    /**
     * Reconcile the buffering watchdog with the player
     * as it stands now (v4.41). Called on playback-state,
     * play-intent and item changes: buffering radio with
     * play intent arms one bounded wait per station+URL
     * (repeat events for the same key keep the original
     * deadline), anything else — ready, paused, switched,
     * stopped — disarms. A paused station is never
     * watchdogged, so it can never be auto-played by one.
     */
    private fun refreshRadioWatchdog() {
        if (!::player.isInitialized) return
        val item = player.currentMediaItem
        val key = RadioBufferingWatchdogPolicy.armedKey(
            mediaId = item?.mediaId,
            uri = item?.localConfiguration?.uri?.toString(),
            playbackState = player.playbackState,
            playWhenReady = player.playWhenReady,
        )
        if (key == null) {
            cancelRadioWatchdog()
            return
        }
        if (key == radioWatchdogKey &&
            radioWatchdogJob?.isActive == true
        ) {
            // Same wait: the deadline does not move.
            return
        }
        cancelRadioWatchdog()
        radioWatchdogKey = key
        radioWatchdogJob = serviceScope.launch {
            delay(RadioBufferingWatchdogPolicy.TIMEOUT_MS)
            onRadioWatchdogExpired(key)
        }
    }

    private fun cancelRadioWatchdog() {
        radioWatchdogJob?.cancel()
        radioWatchdogJob = null
        radioWatchdogKey = null
    }

    /**
     * The bounded buffering wait ran out (v4.41): the
     * stream is hung, not merely slow. Revalidate the
     * exact item/URI/state/intent, then give the
     * station its exactly-one uuid heal try (favourite
     * or not). If no heal may run — uuid-less station,
     * or this dead URL already had its try — stop
     * paused with the plain timed-out message instead
     * of buffering forever. Loop guard: the heal key
     * is remembered once the directory answers, and
     * this stop pauses, so nothing here can spin.
     */
    private fun onRadioWatchdogExpired(armedKey: String) {
        if (radioWatchdogKey != armedKey) return
        radioWatchdogJob = null
        radioWatchdogKey = null
        if (!::player.isInitialized) return
        val item = player.currentMediaItem
        if (!RadioBufferingWatchdogPolicy.shouldFire(
                armedKey = armedKey,
                mediaId = item?.mediaId,
                uri = item?.localConfiguration?.uri?.toString(),
                playbackState = player.playbackState,
                playWhenReady = player.playWhenReady,
            )
        ) {
            return
        }
        val mediaId = item?.mediaId ?: return
        val timeoutCode = androidx.media3.common
            .PlaybackException
            .ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        if (!maybeHealRadioStation(
                errorCode = null,
                errorMediaId = mediaId,
                watchdogExpired = true,
                failureErrorCode = timeoutCode,
            )
        ) {
            stopAfterFailedRadioHeal(mediaId, timeoutCode)
        }
    }

    private fun applyRepeatAction(action: RepeatModeAction) {
        when (action) {
            RepeatModeAction.REPEAT_ONE ->
                player.repeatMode = Player.REPEAT_MODE_ONE
            RepeatModeAction.RESTORE_FALLBACK ->
                player.repeatMode = repeatCounter.fallbackRepeatMode
            RepeatModeAction.NONE -> Unit
        }
        publishRepeatState()
    }

    /**
     * A controller asked for a repeat target. A target chosen while a
     * preview/podcast is playing is ignored (it must not attach to a
     * stream); with nothing playing it stays pending and the next
     * local track adopts it.
     */
    private fun setRepeatTarget(target: Int, fallbackRepeatMode: Int) {
        if (target != 0) cancelCrossfade(blockRetry = true)
        val item = player.currentMediaItem
        if (target != 0 && item != null && currentSongId() == null) {
            publishRepeatState()
            return
        }
        applyRepeatAction(
            repeatCounter.setTarget(target, currentSongId(), fallbackRepeatMode),
        )
    }

    // ---- home-screen Now Playing widget (v2.65) ----

    /**
     * Publish the widget face for the live player, or the empty
     * face when there is no session (empty queue / stopped-idle
     * player). Event-driven only — track change, play/pause,
     * queue change, metadata change, destroy — and unchanged
     * faces are dropped in the bridge, so this costs no periodic
     * wakeups and no launcher churn.
     */
    /**
     * Record the trailing Auto-DJ artist run (v3.73) from
     * a track that is actually sounding, once per queue
     * instance. Category from the item extra (strict),
     * artist from metadata; phone-only store, no titles.
     */
    private fun recordAutoDjHistory() {
        if (!::player.isInitialized) return
        val item = player.currentMediaItem ?: return
        val tag = item.mediaMetadata.extras
            ?.getString(EXTRA_QUEUE_SOURCE)
        if (AutoDjPolicy.crossfadeSecondsFromTag(tag) == null) {
            return
        }
        val category = ContentCategory.parseStrict(
            item.mediaMetadata.extras
                ?.getString(EXTRA_CATEGORY),
        ) ?: return
        val key = item.mediaId + "@" +
            player.currentMediaItemIndex
        if (key == lastAutoDjRecordedKey) return
        lastAutoDjRecordedKey = key
        val artist = item.mediaMetadata.artist?.toString()
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                app.autoDjHistory.record(category, artist)
            }
        }
    }

    /**
     * Session-activity PendingIntent for one tap
     * destination (v4.49 Core 10). Distinct request
     * codes per destination, because PendingIntent
     * identity ignores extras.
     */
    private fun sessionActivityPendingIntent(
        destination: PlaybackTapDestination,
    ): PendingIntent {
        lastSessionTapDestination = destination
        return PendingIntent.getActivity(
            this,
            SESSION_ACTIVITY_REQUEST_CODE +
                destination.ordinal,
            Intent(this, MainActivity::class.java)
                .apply {
                    flags =
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_OPEN_NOW_PLAYING, true)
                    putExtra(
                        EXTRA_PLAYBACK_TAP_DESTINATION,
                        destination.extraValue,
                    )
                },
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun publishWidgetState() {
        if (!::player.isInitialized) {
            NowPlayingWidgetBridge.publish(this, null)
            return
        }
        val item = player.currentMediaItem
        val metadata = item?.mediaMetadata
        // Notification tap follows the live item
        // (v4.49 Core 10), re-sent only on a real
        // destination change — position and other
        // invisible events never churn the session.
        val tapDestination = PlaybackTapRoutingPolicy
            .destinationForMediaId(item?.mediaId)
        val session = mediaLibrarySession
        if (session != null &&
            tapDestination != lastSessionTapDestination
        ) {
            session.setSessionActivity(
                sessionActivityPendingIntent(tapDestination),
            )
        }
        // Play intent, not sounding state (v4.45):
        // buffering shows Pause and taps to pause.
        val showsPause = PlayIntentPolicy.showsPause(
            player.playWhenReady, player.playbackState,
        )
        NowPlayingWidgetBridge.publish(
            this,
            NowPlayingWidgetPolicy.stateFor(
                mediaId = item?.mediaId,
                title = metadata?.title?.toString(),
                artist = metadata?.artist?.toString(),
                categoryExtra = metadata?.extras
                    ?.getString(EXTRA_CATEGORY)
                    ?: currentCategory?.name,
                podcastCategoryExtra = metadata?.extras
                    ?.getString(EXTRA_PODCAST_CATEGORY),
                // AI stamp (v4.50 Core 9) for the
                // widget pill/summary.
                aiDownloadExtra = metadata?.extras
                    ?.getBoolean(EXTRA_AI_DOWNLOAD) == true,
                // Live row wins over the queue stamp
                // (v4.51 Extra).
                favouriteExtra = currentSongId()
                    ?.let { favouriteBySongId[it] }
                    ?: metadata?.extras
                        ?.getBoolean(EXTRA_FAVOURITE) == true,
                isPlaying = showsPause,
                // Resume boolean only (v4.49 Enh5): the
                // position itself never reaches the
                // widget, so ticks cannot churn it.
                isResume = !showsPause &&
                    player.currentPosition >=
                    PLAYBACK_RESUME_MIN_POSITION_MS,
                isBuffering = PlayIntentPolicy.isBuffering(
                    player.playbackState,
                ),
                hasNext = player.hasNextMediaItem(),
                hasPrevious = player.hasPreviousMediaItem(),
                artworkUri = if (currentSongId() != null &&
                    currentSongId() == widgetArtworkSongId
                ) {
                    widgetArtworkUri
                } else {
                    metadata?.artworkUri?.toString()
                },
                queueSize = player.mediaItemCount,
                playerIdle =
                    player.playbackState == Player.STATE_IDLE,
            ),
        )
    }

    /**
     * A widget tap, resolved against the existing session only.
     * No session (or nowhere to go) is a no-op: the widget never
     * builds a queue, never picks a category and never auto-plays
     * — unlike a media-button Play on an empty queue, which is a
     * different, deliberate path (see onPlayerCommandRequest).
     * Next/previous stay inside the current queue, so section
     * isolation is exactly as the queue was built.
     */
    private fun handleWidgetAction(action: WidgetAction) {
        if (!::player.isInitialized) return
        val item = player.currentMediaItem
        val showsPause = PlayIntentPolicy.showsPause(
            player.playWhenReady, player.playbackState,
        )
        val state = NowPlayingWidgetPolicy.stateFor(
            mediaId = item?.mediaId,
            title = item?.mediaMetadata?.title?.toString(),
            artist = item?.mediaMetadata?.artist?.toString(),
            categoryExtra = item?.mediaMetadata?.extras
                ?.getString(EXTRA_CATEGORY),
            podcastCategoryExtra = item?.mediaMetadata
                ?.extras?.getString(EXTRA_PODCAST_CATEGORY),
            aiDownloadExtra = item?.mediaMetadata?.extras
                ?.getBoolean(EXTRA_AI_DOWNLOAD) == true,
            favouriteExtra = currentSongId()
                ?.let { favouriteBySongId[it] }
                ?: item?.mediaMetadata?.extras
                    ?.getBoolean(EXTRA_FAVOURITE) == true,
            // Same intent truth for the tap (v4.45): a
            // buffering track pauses, it does not "play".
            isPlaying = showsPause,
            // Same Resume boolean as the published
            // face (v4.49 Enh5).
            isResume = !showsPause && player.currentPosition >=
                PLAYBACK_RESUME_MIN_POSITION_MS,
            isBuffering = PlayIntentPolicy.isBuffering(
                player.playbackState,
            ),
            hasNext = player.hasNextMediaItem(),
            hasPrevious = player.hasPreviousMediaItem(),
            artworkUri = item?.mediaMetadata?.artworkUri?.toString(),
            queueSize = player.mediaItemCount,
            playerIdle = player.playbackState == Player.STATE_IDLE,
        )
        when (NowPlayingWidgetPolicy.resolve(action, state)) {
            WidgetCommand.NONE -> publishWidgetState()
            WidgetCommand.PLAY -> {
                // Resume the existing session only. An ended queue
                // restarts its current track; anything else just
                // plays from where it paused.
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekTo(player.currentMediaItemIndex, 0L)
                }
                player.prepare()
                player.play()
            }
            WidgetCommand.PAUSE -> player.pause()
            WidgetCommand.NEXT -> player.seekToNextMediaItem()
            WidgetCommand.PREVIOUS_OR_RESTART ->
                player.seekToPreviousMediaItem()
            WidgetCommand.SET_FAVOURITE -> {
                // Set-only favourite (v4.51 Extra):
                // the live row is re-checked (known
                // section, not trashed, not already
                // favourite) and only ever set true.
                // A stale tap after a track change
                // resolves against the current item
                // above, so it cannot favourite a
                // stream or an unknown row.
                val songId = state?.mediaId
                    ?.toLongOrNull()
                if (songId != null) {
                    serviceScope.launch {
                        val row = app.repository
                            .getSongById(songId)
                        if (row != null &&
                            row.trashedAt == null &&
                            !row.isFavourite &&
                            com.offerpk.musicdownloader
                                .data.ContentCategory
                                .parseStrict(row.category) !=
                                null
                        ) {
                            app.repository.setFavourite(
                                songId, true,
                            )
                        }
                        publishWidgetState()
                    }
                }
            }
        }
        publishWidgetState()
    }

    /**
     * One debounced Android Auto children-changed round
     * (v4.44) for the root, section and library nodes.
     * A burst of library writes collapses into a single
     * round after a short quiet period; the head unit
     * then refetches counts and lists that are actually
     * current instead of showing a stale tree until the
     * next reconnect.
     */
    private fun scheduleBrowseNotify() {
        browseNotifyJob?.cancel()
        browseNotifyJob = serviceScope.launch {
            delay(CarBrowseNotifyPolicy.DEBOUNCE_MS)
            val session = mediaLibrarySession
                ?: return@launch
            val nodes = CarBrowseNotifyPolicy.nodesToNotify(
                rootId = ROOT_ID,
                sectionNodeIds = ContentCategory.entries
                    .map { sectionNodeId(it) },
                sectionChildNodeIds =
                    ContentCategory.entries.flatMap { category ->
                        listOf(
                            sectionAllNodeId(category),
                            sectionRecentNodeId(category),
                            sectionFavouritesNodeId(category),
                        )
                    },
                libraryNodeIds = browseLibraryIds
                    .map { libraryNodeId(it) },
            )
            for (node in nodes) {
                runCatching {
                    session.notifyChildrenChanged(
                        node, Int.MAX_VALUE, null,
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        abandonAudioFocus()
        // The session is going away: the widget must not keep
        // showing (or offering to play) a stale track.
        NowPlayingWidgetBridge.unregister(this)
        widgetArtworkJob?.cancel()
        widgetArtworkJob = null
        browseNotifyJob?.cancel()
        browseNotifyJob = null
        browseLibrariesJob?.cancel()
        browseLibrariesJob = null
        sessionSaveJob?.cancel()
        sessionSaveJob = null
        crossfadeMonitorJob?.cancel()
        skipMonitorJob?.cancel()
        crossfadeMonitorJob = null
        flushListeningTime(restart = false)
        listeningFlushJob?.cancel()
        listeningFlushJob = null
        cancelCrossfade(restoreVolume = false)
        volumeRampJob?.cancel()
        volumeRampJob = null
        volumeRampTarget = null
        eqRampJob?.cancel()
        bassRampJob?.cancel()
        releaseEqualizer()
        releaseBassBoost()
        runCatching {
            (getSystemService(AUDIO_SERVICE) as AudioManager)
                .unregisterAudioDeviceCallback(audioDeviceCallback)
        }
        runCatching { unregisterReceiver(noisyReceiver) }
        saveResumePoint()
        // Exact podcast position before the player is released
        // (v3.78): committed synchronously, like the session.
        forceSavePodcastPosition()
        savePlaybackSessionSync()
        // v3.73: the whole service scope ends with the
        // service (after the synchronous saves above), so
        // no coroutine can keep a destroyed service alive.
        serviceScope.cancel()
        mediaLibrarySession?.run {
            player.release()
            release()
        }
        mediaLibrarySession = null
        super.onDestroy()
    }

    // ---- queue ----

    /** The Stop button the notification shows while a podcast plays. */
    private fun stopPodcastButton(): CommandButton =
        CommandButton.Builder()
            .setDisplayName(getString(R.string.pc_stop))
            .setSessionCommand(SessionCommand(COMMAND_STOP_PODCAST, Bundle.EMPTY))
            .setIconResId(R.drawable.ic_stop)
            .build()

    /**
     * The heart the notification and the car show while a
     * library song plays (v3.19): filled when the song is a
     * favourite, outline when it is not. The command carries
     * the song id, so a stale tap after a track change can
     * never toggle the wrong song.
     */
    private fun favouriteButton(songId: Long, isFavourite: Boolean): CommandButton =
        CommandButton.Builder()
            .setDisplayName(
                getString(
                    if (isFavourite) {
                        R.string.notif_favourite_remove
                    } else {
                        R.string.notif_favourite_add
                    },
                ),
            )
            .setSessionCommand(
                SessionCommand(
                    // The song id rides in the action itself:
                    // this Media3 version does not expose the
                    // command extras to the callback.
                    "$COMMAND_TOGGLE_FAVOURITE:$songId",
                    Bundle.EMPTY,
                ),
            )
            .setIconResId(
                if (isFavourite) {
                    R.drawable.ic_favourite_filled
                } else {
                    R.drawable.ic_favourite_outline
                },
            )
            .build()

    /**
     * The tap-to-resume button the notification shows for
     * 10 seconds after a headset disconnect paused a
     * playing track (v4.35). The media id rides in the
     * action itself, like the favourite heart, so a
     * stale tap after a track change resumes nothing.
     */
    private fun headsetResumeButton(
        offer: HeadsetResumeOffer,
    ): CommandButton =
        CommandButton.Builder()
            .setDisplayName(
                getString(R.string.headset_resume_action),
            )
            .setSessionCommand(
                SessionCommand(
                    "$COMMAND_HEADSET_RESUME:${offer.mediaId}",
                    Bundle.EMPTY,
                ),
            )
            .setIconResId(R.drawable.ic_widget_play)
            .build()

    /**
     * Republish the custom layout for whatever is current:
     * podcast Stop, library-song heart, or nothing for a
     * preview / empty player (see FavouriteButtonPolicy).
     * A live headset resume offer (v4.35) rides first,
     * ahead of that face, for its 10-second window only.
     * Called on every track change and whenever a favourite
     * flag changes anywhere, so the face never goes stale.
     */
    private fun refreshCustomLayout() {
        val session = mediaLibrarySession ?: return
        if (!::player.isInitialized) return
        val mediaId = player.currentMediaItem?.mediaId
        val songId = mediaId?.toLongOrNull()
        val face = FavouriteButtonPolicy.face(
            mediaId = mediaId,
            isFavourite = songId?.let { favouriteBySongId[it] },
            podcastPrefix = PODCAST_PREFIX,
        )
        val faceButtons = when (face) {
            FavouriteButtonFace.STOP_PODCAST ->
                listOf(stopPodcastButton())
            FavouriteButtonFace.ADD_FAVOURITE ->
                listOf(favouriteButton(songId!!, isFavourite = false))
            FavouriteButtonFace.REMOVE_FAVOURITE ->
                listOf(favouriteButton(songId!!, isFavourite = true))
            FavouriteButtonFace.NONE -> emptyList()
        }
        val offer = headsetResumeOffer?.takeIf {
            HeadsetResumePolicy.isLive(
                it,
                SystemClock.elapsedRealtime(),
                mediaId,
            )
        }
        session.setCustomLayout(
            if (offer != null) {
                listOf(headsetResumeButton(offer)) + faceButtons
            } else {
                faceButtons
            },
        )
    }

    /**
     * A heart tap from the notification or the car. Only the
     * song still playing may toggle, the stored row is
     * re-read before writing (never a stale cached flag), and
     * the songs collector republishes the heart face as soon
     * as the write lands. Playback, queue and category are
     * untouched; a deleted row simply does nothing.
     */
    private fun toggleFavouriteFromButton(buttonSongId: Long) {
        val target = FavouriteButtonPolicy.toggleTarget(
            buttonSongId = buttonSongId,
            currentSongId = currentSongId(),
            toggleInFlightFor = favouriteToggleInFlightFor,
        ) ?: return
        favouriteToggleInFlightFor = target
        serviceScope.launch {
            try {
                val song = withContext(Dispatchers.IO) {
                    app.repository.getSongById(target)
                }
                if (song != null) {
                    withContext(Dispatchers.IO) {
                        app.repository.toggleFavourite(song)
                    }
                }
            } finally {
                if (favouriteToggleInFlightFor == target) {
                    favouriteToggleInFlightFor = null
                }
                refreshCustomLayout()
            }
        }
    }

    /**
     * Default queue (Bluetooth autoplay, car Play on an empty
     * queue, playback resumption): strictly one section — the
     * saved track's section, else Songs — favourites first, saved
     * track first when it still exists. The old code queued the
     * whole mixed library here, so car Next could cross from
     * Songs into Naat/Qawwali (or the reverse).
     */
    /**
     * The queue to load when playback is asked to resume with an
     * empty player (media button / car resumption, car Play,
     * Bluetooth auto-play): the saved session exactly as it was
     * left (v2.57) when it is still usable, otherwise the legacy
     * default section queue. An expired or emptied session is
     * cleared here too, so it cannot resurrect later; the default
     * queue is only ever reached on an explicit play request or
     * the Bluetooth auto-play setting, never by restoring alone.
     */
    private suspend fun restoredPlanOrDefault(): PlaybackRestorePlan =
        withContext(Dispatchers.IO) {
            val all = app.repository.getAllSongsOnce()
            val plan = PlaybackSessionPolicy.planRestore(
                raw = app.settings.playbackSessionChoice().raw,
                library = all,
                isPlayable = { app.repository.audioFileExists(it) },
                nowMs = System.currentTimeMillis(),
            )
            if (plan.status == PlaybackRestoreStatus.RESTORED) {
                return@withContext plan
            }
            if (plan.status != PlaybackRestoreStatus.NO_SESSION) {
                app.settings.clearPlaybackSession()
                lastSavedSession = null
            }
            val queue = buildDefaultSectionQueue(
                // Car resumption / Bluetooth autoplay must not
                // start on a track whose file is gone (the saved
                // session plan above already checks playability;
                // the default fallback now does too).
                playableCarSongs(all) {
                    app.repository.audioFileExists(it)
                },
                app.settings.lastSongId,
                smartShuffleEnabled = app.settings.smartShuffleEnabled,
                seed = app.settings.smartShuffleSeedOrNull,
            )
            // Saved track first when it exists; its position applies
            // only then (a deleted track's position must not seek
            // whatever now sits at index 0).
            val startPosition =
                if (queue.firstOrNull()?.id == app.settings.lastSongId) {
                    app.settings.lastPositionMs
                } else {
                    0L
                }
            PlaybackRestorePlan(
                status = plan.status,
                queue = queue,
                startIndex = 0,
                startPositionMs = startPosition,
                repeatMode = app.settings.playbackRepeatMode,
                shuffleEnabled = app.settings.shuffleEnabled,
                category = queue.firstOrNull()?.category
                    ?: ContentCategory.SONGS.name,
            )
        }

    /**
     * Restored items with the saved queue tag stamped on
     * every item (v3.71): Bluetooth auto-play, media-button
     * play and playback resumption restore an Auto-DJ/Arc
     * queue as that queue — crossfade, exact order, session
     * re-save and the UI's derived active state all keep
     * describing it. A plain queue stamps nothing.
     */
    private fun restoredMediaItems(
        plan: PlaybackRestorePlan,
    ): List<MediaItem> {
        val source =
            LiveQueueTagPolicy.restoreQueueSource(plan.queueTag)
        val aiKeys = aiTaggedKeys()
        return plan.queue.map {
            it.toMediaItem(source, aiTaggedKeys = aiKeys)
        }
    }

    /** Apply a restore plan's repeat/shuffle to player + settings. */
    private fun applyRestoredModes(plan: PlaybackRestorePlan) {
        // A restored value is untrusted input: only the three
        // real Player repeat modes may reach the player.
        player.repeatMode = when (plan.repeatMode) {
            Player.REPEAT_MODE_ONE -> Player.REPEAT_MODE_ONE
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ALL
            else -> Player.REPEAT_MODE_OFF
        }
        // The queue order itself carries the shuffle (see
        // QueueHelper); the player's own shuffle order stays off.
        player.shuffleModeEnabled = false
        app.settings.playbackRepeatMode = plan.repeatMode
        app.settings.shuffleEnabled = plan.shuffleEnabled
    }

    /** Car connected: start chosen source by itself (v3.59 smart). */
    private suspend fun autoplayOnBluetooth() {
        val settings = app.settings
        if (!settings.bluetoothAutoplay) return
        if (player.isPlaying) return
        val now = Calendar.getInstance()
        val inWindow = CarAutoStartPolicy.inWindow(
            settings.carAutoWindowEnabled,
            settings.carAutoWindowStartMinute,
            settings.carAutoWindowEndMinute,
            now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE),
        )
        if (!inWindow) {
            settings.carAutoLastResult = "outside_window"
            return
        }
        val playerIdle = player.mediaItemCount == 0
        if (settings.carAutoIdleOnly && !playerIdle) {
            settings.carAutoLastResult = "not_idle"
            return
        }
        val source = CarAutoStartPolicy.parseSource(settings.carAutoSource)
        if (source == CarAutoSource.LAST) {
            val plan = restoredPlanOrDefault()
            if (plan.queue.isEmpty()) {
                settings.carAutoLastResult = "empty"
                return
            }
            applyRestoredModes(plan)
            val first = plan.queue.getOrNull(plan.startIndex)
            val startPos = if (plan.startPositionMs > 0L) plan.startPositionMs
                else first?.skipStartMs ?: 0L
            player.setMediaItems(
                restoredMediaItems(plan), plan.startIndex, startPos,
            )
            player.prepare(); player.play()
            settings.carAutoLastResult = "started"
            return
        }
        val queue = withContext(Dispatchers.IO) {
            val all = app.repository.getAllSongsOnce()
                .filter { app.repository.audioFileExists(it) }
            when (source) {
                CarAutoSource.FAVOURITES -> {
                    val lastCategory = all.firstOrNull { it.id == settings.lastSongId }
                        ?.category ?: ContentCategory.SONGS.name
                    all.filter { it.isFavourite && it.category == lastCategory }
                        .sortedByDescending { it.favoritedAt ?: it.dateAdded }
                }
                CarAutoSource.SONGS, CarAutoSource.NAAT, CarAutoSource.QAWWALI -> {
                    val category = CarAutoStartPolicy.categoryFor(source)!!.name
                    all.filter { it.category == category }
                        .sortedWith(compareByDescending<Song> { it.isFavourite }
                            .thenByDescending { it.dateAdded })
                }
                CarAutoSource.PLAYLIST -> {
                    val songs = if (settings.carAutoPlaylistId > 0) {
                        app.libraryRepository.getLibrarySongsOnce(settings.carAutoPlaylistId)
                    } else emptyList()
                    songs.filter { app.repository.audioFileExists(it) }
                }
                CarAutoSource.LAST -> emptyList()
            }
        }
        if (queue.isEmpty()) {
            settings.carAutoLastResult = "empty"
            return
        }
        // A car playlist is the user's intentional list:
        // stamp its exact library source so its mixed
        // membership stays provably intentional live;
        // section/favourite sources stay plain one-section.
        val queueSource = if (
            source == CarAutoSource.PLAYLIST &&
            settings.carAutoPlaylistId > 0
        ) {
            ExternalIntentionalPolicy.librarySource(
                settings.carAutoPlaylistId,
            )
        } else {
            null
        }
        player.setMediaItems(
            aiTaggedKeys().let { aiKeys ->
                queue.map {
                    it.toMediaItem(
                        queueSource,
                        aiTaggedKeys = aiKeys,
                    )
                }
            },
            0, queue.first().skipStartMs ?: 0L,
        )
        player.prepare(); player.play()
        settings.carAutoLastResult = "started"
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

    /**
     * Exact per-episode podcast position, saved by the service
     * itself (v3.78). The podcast screen's throttled save only
     * runs while that screen is open, so pausing from the
     * notification with the screen off, a player error, or the
     * service going away used to leave the resume point up to
     * the throttle stale — or unsaved. Force bypasses the
     * throttle and commits to disk (see
     * [PodcastDownloadManager.updateEpisodePosition]). Only a
     * "podcast:" item saves, and only when its id is a known
     * episode; library songs, previews and radio are untouched.
     */
    // v4.47 Core 1/2: interest accrues only from
    // really-played small steps observed here (the
    // service tick runs screen-off too). Seek jumps,
    // paused scrubs and mark-played count nothing;
    // leaving an episode early records the small
    // quick-skip. Ledger is phone-only no-backup.
    private val podcastInterestSession =
        PodcastInterestAccrualSession()
    private var podcastInterestEpisodeId: String? = null
    private var podcastInterestLastPositionMs: Long = 0L
    private var podcastInterestLastDurationMs: Long = 0L

    private fun observePodcastInterest(
        episodeId: String,
        positionMs: Long,
        durationMs: Long,
        isPlaying: Boolean,
    ) {
        val episodes = PodcastDownloadManager.episodes.value
        val episode = episodes.firstOrNull {
            it.id == episodeId
        } ?: return
        val now = System.currentTimeMillis()
        val previousId = podcastInterestEpisodeId
        if (previousId != null && previousId != episodeId) {
            finishPodcastInterest(now)
        }
        podcastInterestEpisodeId = episodeId
        podcastInterestLastPositionMs = positionMs
        podcastInterestLastDurationMs = durationMs
        val accrual = podcastInterestSession.observe(
            episode, positionMs, durationMs, isPlaying, now,
        ) ?: return
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                PodcastInterestLedgerStore(this@PlaybackService)
                    .recordAccrual(
                        accrual,
                        episodes.map { it.id }.toSet(),
                    )
            }
        }
    }

    private fun finishPodcastInterest(nowMs: Long) {
        val episodeId = podcastInterestEpisodeId ?: return
        podcastInterestEpisodeId = null
        val episodes = PodcastDownloadManager.episodes.value
        val episode = episodes.firstOrNull {
            it.id == episodeId
        } ?: run {
            podcastInterestSession.resetAnchor()
            return
        }
        val skip = podcastInterestSession.finish(
            episode,
            podcastInterestLastPositionMs,
            podcastInterestLastDurationMs,
            nowMs,
        ) ?: return
        serviceScope.launch(Dispatchers.IO) {
            runCatching {
                PodcastInterestLedgerStore(this@PlaybackService)
                    .recordQuickSkip(
                        skip,
                        episodes.map { it.id }.toSet(),
                    )
            }
        }
    }

    private fun forceSavePodcastPosition() {
        if (!::player.isInitialized) return
        val mediaId = player.currentMediaItem?.mediaId
        if (mediaId == null ||
            !mediaId.startsWith(PODCAST_PREFIX)
        ) {
            finishPodcastInterest(System.currentTimeMillis())
            return
        }
        val episodeId = mediaId.removePrefix(PODCAST_PREFIX)
        if (episodeId.isBlank()) return
        // Outro end is a finish (v4.59 slice A): a pause/
        // destroy save must not resurrect a resume point
        // the outro already closed.
        if (podcastOutroReached(
                player.currentMediaItem,
                player.currentPosition.coerceAtLeast(0L),
                player.duration.takeIf { it > 0L } ?: 0L,
            )
        ) {
            finishPodcastAtOutro(player.currentMediaItem)
            return
        }
        observePodcastInterest(
            episodeId,
            player.currentPosition.coerceAtLeast(0L),
            player.duration.takeIf { it > 0L } ?: 0L,
            player.isPlaying,
        )
        PodcastDownloadManager.updateEpisodePosition(
            id = episodeId,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            durationMs = player.duration.takeIf { it > 0L } ?: 0L,
            force = true,
        )
    }

    /**
     * Periodic podcast position save while playing
     * (v4.41), on the session saver's existing tick.
     * Known episode: its resume point through the
     * owner (throttled there). Ad-hoc podcast: the
     * single saved-podcast slot, same storage the
     * podcast screen writes. Both save when both
     * apply, exactly like the open screen does.
     * Paused saves nothing (the pause save is exact),
     * position zero never overwrites a stored point,
     * and inside the end margin counts as finished:
     * the episode is marked through its owner and the
     * saved slot clears. Decisions:
     * [PodcastPeriodicSavePolicy].
     */
    private fun savePodcastPositionPeriodic() {
        if (!::player.isInitialized || !player.isPlaying) {
            return
        }
        val item = player.currentMediaItem ?: return
        val mediaId = item.mediaId
        if (!mediaId.startsWith(PODCAST_PREFIX)) return
        val episodeId = mediaId.removePrefix(PODCAST_PREFIX)
        if (episodeId.isBlank()) return
        val positionMs = player.currentPosition
            .coerceAtLeast(0L)
        val durationMs = player.duration
            .takeIf { it > 0L } ?: 0L
        observePodcastInterest(
            episodeId, positionMs, durationMs,
            isPlaying = true,
        )
        // Outro end before the natural end margin (v4.59
        // slice A): finish now; the skip monitor pauses.
        if (podcastOutroReached(item, positionMs, durationMs)) {
            finishPodcastAtOutro(item)
            return
        }
        val known = PodcastDownloadManager
            .isKnownEpisode(episodeId)
        when (
            PodcastPeriodicSavePolicy.decide(
                isPlaying = player.isPlaying,
                positionMs = positionMs,
                durationMs = durationMs,
                knownEpisode = known,
            )
        ) {
            PodcastPeriodicSavePolicy.Action.NONE -> Unit
            PodcastPeriodicSavePolicy.Action.SAVE_EPISODE ->
                PodcastDownloadManager.updateEpisodePosition(
                    episodeId, positionMs, durationMs,
                )
            PodcastPeriodicSavePolicy.Action
                .SAVE_SAVED_PODCAST ->
                writeSavedPodcastSlot(
                    episodeId, item, positionMs, durationMs,
                )
            PodcastPeriodicSavePolicy.Action.SAVE_BOTH -> {
                PodcastDownloadManager.updateEpisodePosition(
                    episodeId, positionMs, durationMs,
                )
                writeSavedPodcastSlot(
                    episodeId, item, positionMs, durationMs,
                )
            }
            PodcastPeriodicSavePolicy.Action.FINISHED -> {
                if (known) {
                    PodcastDownloadManager
                        .updateEpisodePosition(
                            episodeId, positionMs, durationMs,
                        )
                }
                SavedPodcastStore.clear(
                    SavedPodcastStore.prefs(this),
                )
            }
        }
    }

    /** The ad-hoc saved-podcast slot, from the live item. */
    private fun writeSavedPodcastSlot(
        episodeId: String,
        item: MediaItem,
        positionMs: Long,
        durationMs: Long,
    ) {
        SavedPodcastStore.write(
            SavedPodcastStore.prefs(this),
            SavedPodcast(
                url = "https://www.youtube.com/watch?v=" +
                    episodeId,
                // Metadata title is bidi-wrapped for
                // display; the slot keeps the plain title
                // the screen would have written.
                title = item.mediaMetadata.title?.toString()
                    ?.removePrefix("\u2068")
                    ?.removeSuffix("\u2069")
                    .orEmpty(),
                positionMs = positionMs,
                durationMs = durationMs,
                speed = StreamRecoveryPolicy.sanitizeSpeed(
                    player.playbackParameters.speed,
                    SavedPodcast.SPEEDS,
                ),
            ),
        )
    }

    // ---- playback session snapshot (v2.57) ----

    /** The user's repeat mode, ignoring the counter's repeat-one. */
    private fun effectiveRepeatMode(): Int =
        if (repeatCounter.isActive) {
            repeatCounter.fallbackRepeatMode
        } else {
            player.repeatMode
        }

    /**
     * Save the playing one-section queue as the restore session.
     * Called on track changes, queue edits, seeks, repeat/shuffle
     * changes, pause and periodically while playing, so even a
     * force-stop or reboot mid-song loses at most a few seconds
     * of position. A preview/podcast (non-numeric id) never
     * overwrites the last library session; a mixed or
     * unknown-section queue clears it, so a mixed queue can never
     * be restored. [commit] writes through to disk at once.
     */
    private fun savePlaybackSession(commit: Boolean = false) {
        if (!::player.isInitialized) return
        // Coalesce bursts (a queue set fires timeline + transition
        // + repeat together): the queued save captures the player
        // state when it runs, which is the latest, so dropping the
        // duplicates loses nothing. A commit request is remembered
        // and honoured by that queued save.
        if (sessionSaveQueued) {
            if (commit) sessionSaveCommitPending = true
            return
        }
        sessionSaveQueued = true
        serviceScope.launch {
            sessionSaveMutex.withLock {
                sessionSaveQueued = false
                val commitNow = commit || sessionSaveCommitPending
                sessionSaveCommitPending = false
                savePlaybackSessionLocked(commitNow)
            }
        }
    }

    private suspend fun savePlaybackSessionLocked(commit: Boolean) {
        if (player.mediaItemCount == 0) return
        val ids = (0 until player.mediaItemCount).map { index ->
            player.getMediaItemAt(index).mediaId.toLongOrNull()
        }
        // A stream (preview/podcast) is not a library session:
        // keep the last library queue restorable instead.
        if (ids.any { it == null }) return
        val byId = app.repository.getAllSongsOnce().associateBy { it.id }
        val entries = ids.map { id ->
            SessionQueueEntry(id!!, byId[id]?.category)
        }
        // Session v2 tag (v3.70): saved only when EVERY
        // item carries the same strict tag, so restore
        // never stamps the tag onto an inserted plain
        // track it did not belong to.
        val queueTag = LiveQueueTagPolicy.derive(
            (0 until player.mediaItemCount).map {
                player.getMediaItemAt(it).mediaMetadata.extras
                    ?.getString(EXTRA_QUEUE_SOURCE)
            },
        )
        val session = PlaybackSessionPolicy.build(
            entries = entries,
            currentIndex = player.currentMediaItemIndex,
            positionMs = player.currentPosition.coerceAtLeast(0L),
            repeatMode = effectiveRepeatMode(),
            shuffleEnabled = app.settings.shuffleEnabled,
            savedAtMs = System.currentTimeMillis(),
            queueTag = queueTag,
        )
        if (session == null) {
            // Mixed / unknown-section queue: never restorable.
            app.settings.clearPlaybackSession()
            lastSavedSession = null
            return
        }
        lastSavedSession = session
        app.settings.savePlaybackSession(session, synchronous = commit)
        // Queue history (v2.88): the same one-section snapshot
        // joins the recently played queues. A mixed queue never
        // reaches here (session is null above and only the live
        // session is cleared), so history can never hold — or
        // restore — a mixed Songs/Naat/Qawwali queue.
        app.settings.recordQueueHistory(
            session,
            synchronous = commit,
        )
    }

    /**
     * Synchronous save for onDestroy, from the in-memory snapshot:
     * no database lookup while the process is going away. Only
     * when the queue still matches the last saved one.
     */
    private fun savePlaybackSessionSync() {
        if (!::player.isInitialized) return
        val cached = lastSavedSession ?: return
        if (player.mediaItemCount != cached.queueIds.size) return
        val ids = (0 until player.mediaItemCount).map { index ->
            player.getMediaItemAt(index).mediaId.toLongOrNull()
        }
        if (ids != cached.queueIds) return
        // Tag truth (v3.71): same ids, but the live items may
        // have exited the Auto-DJ/Arc tag since the cached
        // save (queue edit / shuffle) — the sync save carries
        // the live tag, never resurrects the cached one.
        val liveTag = LiveQueueTagPolicy.derive(
            (0 until player.mediaItemCount).map { index ->
                player.getMediaItemAt(index).mediaMetadata.extras
                    ?.getString(EXTRA_QUEUE_SOURCE)
            },
        )
        val updated = cached.copy(
            queueTag = liveTag,
            currentIndex = player.currentMediaItemIndex
                .coerceIn(0, cached.queueIds.lastIndex),
            positionMs = player.currentPosition.coerceAtLeast(0L),
            repeatMode = effectiveRepeatMode(),
            shuffleEnabled = app.settings.shuffleEnabled,
            savedAtMs = System.currentTimeMillis(),
        )
        lastSavedSession = updated
        app.settings.savePlaybackSession(updated, synchronous = true)
        app.settings.recordQueueHistory(updated, synchronous = true)
    }

    /** Periodic position save while playing (force-stop safety). */
    private fun startSessionSaver() {
        if (sessionSaveJob?.isActive == true) return
        sessionSaveJob = serviceScope.launch {
            while (true) {
                delay(SESSION_SAVE_INTERVAL_MS)
                if (::player.isInitialized && player.isPlaying) {
                    savePlaybackSession()
                    // Podcast point too (v4.41): playing
                    // only, so a paused podcast is never
                    // re-written on a timer.
                    savePodcastPositionPeriodic()
                }
            }
        }
    }

    private inner class PlayerListener : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            applyEqualizer()
        }

        override fun onPlaybackParametersChanged(
            playbackParameters: androidx.media3.common
                .PlaybackParameters,
        ) {
            // Speed change mid-crossfade (v3.74): mirror it
            // to the overlap player at once, whoever set it
            // (Now Playing speed chip, category speed, car /
            // external controller). The overlap used to keep
            // the fade-start speed, so the incoming track
            // played at the old rate and the hand-over seek
            // landed at a wrong-rate position. Same section
            // on both players (planner guarantee), so the
            // main speed is always the overlap's speed too;
            // no crossfade running = nothing to mirror.
            val secondary = crossfadePlayer ?: return
            val speed = CrossfadePolicy.secondarySpeed(
                playbackParameters.speed,
            ) ?: return
            if (secondary.playbackParameters.speed != speed) {
                secondary.setPlaybackSpeed(speed)
            }
        }

        override fun onPlayWhenReadyChanged(
            playWhenReady: Boolean,
            reason: Int,
        ) {
            if (!playWhenReady) {
                // Pause cancels a connectivity hold at
                // once (v4.32): it must never auto-play
                // after the user paused.
                cancelConnectivityHold()
            }
            // Headset resume offer (v4.35): the user's own
            // play or pause ends it — the offer exists
            // only for the pause the disconnect caused.
            // Our noisy pause and a focus pause are not
            // the user deciding (the focus listener
            // cancels the offer itself on a real loss).
            if (playWhenReady) {
                cancelHeadsetResumeOffer()
            } else if (noisyPauseInFlight) {
                noisyPauseInFlight = false
            } else if (!focusPauseInFlight) {
                cancelHeadsetResumeOffer()
            }
            if (playWhenReady) {
                // Ask for the sound before it starts, so a
                // running call pauses us instead of mixing.
                requestAudioFocus()
            } else if (focusPauseInFlight) {
                // Our own focus pause: the resume stays armed.
                focusPauseInFlight = false
            } else {
                // User / sleep timer / noisy output paused:
                // cancel any focus resume and hand focus back.
                applyFocusDecision(
                    AudioFocusPolicy.onUserPause(
                        focusState,
                        effectivePlayerVolume(),
                    ),
                )
            }
            // Pause disarms the buffering watchdog, play
            // while buffering arms it (v4.41).
            refreshRadioWatchdog()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // Segment edge (v3.71): pause closes the sounding
            // segment exactly here, play opens a new one —
            // paused wall-clock time never counts as played.
            sampleAiSegments()
            // Pause/stop cancels a running crossfade at once:
            // the overlap must never keep playing on its own.
            if (!isPlaying) cancelCrossfade(snapVolume = true)
            // Save the resume point and the session snapshot
            // whenever playback pauses or stops, committed to disk:
            // the process may be killed next.
            if (!isPlaying) {
                saveResumePoint()
                // Exact podcast resume point on every pause —
                // screen off, background and notification pause
                // included (v3.78); no podcast screen need be
                // open for this to land.
                forceSavePodcastPosition()
                savePlaybackSession(commit = true)
            }
            // A track that is actually sounding counts as played.
            if (isPlaying) {
                maybeRecordPlay()
                recordAutoDjHistory()
            }
            // Listening-goal clock follows real playing only.
            if (isPlaying) {
                startListeningClock()
            } else {
                flushListeningTime(restart = false)
            }
            publishWidgetState()
        }

        override fun onMetadata(metadata: Metadata) {
            // Radio ICY now-playing (v4.34): parse only
            // IcyInfo.title, only for the live radio item.
            // The media item itself is never replaced, so
            // the notification keeps the station name; the
            // title travels in merged session extras for
            // the radio card alone and is stored nowhere.
            val item = player.currentMediaItem ?: return
            if (!StreamRecoveryPolicy.isRadioMediaId(item.mediaId)) {
                return
            }
            var rawTitle: String? = null
            for (i in 0 until metadata.length()) {
                val entry = metadata.get(i)
                if (entry is IcyInfo) {
                    rawTitle = entry.title
                    break
                }
            }
            if (rawTitle == null) return
            val next = RadioNowPlayingPolicy.onTitle(
                current = radioNowPlaying,
                mediaId = item.mediaId,
                rawTitle = rawTitle,
                stationName = item.mediaMetadata.title?.toString(),
            )
            // Dedupe: an unchanged title (same instance
            // back from the policy) publishes nothing; an
            // unusable title clears any stale one.
            if (next === radioNowPlaying) return
            radioNowPlaying = next
            publishSessionExtras()
        }

        override fun onMediaMetadataChanged(mediaMetadata: MediaMetadata) {
            // Title/artist/artwork landed after the transition:
            // refresh the widget face (dedupe drops no-ops).
            publishWidgetState()
        }

        override fun onTimelineChanged(
            timeline: androidx.media3.common.Timeline,
            reason: Int,
        ) {
            // Queue set / added / removed / reordered: the saved
            // session must match the queue as it now stands.
            if (reason ==
                Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED
            ) {
                // Queue set/cleared/reordered: any fade was aimed
                // at the old queue.
                cancelCrossfade()
                crossfadeBlockedForId = null
                savePlaybackSession()
                // Queue set/cleared/reordered: next/previous
                // availability (or the empty face) may change.
                publishWidgetState()
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK ||
                reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT
            ) {
                // A seek (in-track or Next/Previous) cancels the
                // fade; our own completion seek already cleared
                // the state, so this is a no-op for it.
                cancelCrossfade(snapVolume = true)
                if (suppressSkipSeekMark) {
                    // Our own internal seek (intro entry, outro
                    // advance): segment sampling's
                    // jump detection handles it; an exact
                    // onSeek here would double-count a repeat
                    // wrap's fresh instance.
                    suppressSkipSeekMark = false
                } else if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) {
                    // Manual in-track seek: close the segment
                    // where it left, open where it landed.
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        aiPlayedSegments.onSeek(
                            oldPosition.positionMs,
                            newPosition.positionMs,
                            player.isPlaying,
                            SystemClock.elapsedRealtime(),
                        )
                    }
                    // Deliberate in-track seek wins over skip range
                    // until the next track.
                    skipOverrideForId = player.currentMediaItem?.mediaId
                } else if (
                    reason == Player.DISCONTINUITY_REASON_SEEK &&
                    oldPosition.mediaItemIndex in
                    0 until player.mediaItemCount &&
                    aiPlayedSegments.songId ==
                    player.getMediaItemAt(
                        oldPosition.mediaItemIndex,
                    ).mediaId.toLongOrNull()
                ) {
                    // Seek away to another item (manual Next /
                    // jump, internal crossfade/outro, error
                    // skip): close the outgoing segment exactly
                    // where it left. Guarded to the tracker's
                    // own song, so a discontinuity arriving
                    // after the transition cannot pollute the
                    // new instance.
                    aiPlayedSegments.closeAt(
                        oldPosition.positionMs,
                        SystemClock.elapsedRealtime(),
                    )
                }
                savePlaybackSession()
                // A paused seek can cross the Resume
                // threshold either way (v4.49 Enh5);
                // shouldUpdate drops the publish when
                // the boolean did not flip, so seeks
                // never churn the launcher.
                publishWidgetState()
            }
        }

        override fun onShuffleModeEnabledChanged(
            shuffleModeEnabled: Boolean,
        ) {
            savePlaybackSession()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            if (repeatMode == Player.REPEAT_MODE_ONE) {
                cancelCrossfade(blockRetry = true)
            }
            // While counting, the service owns the repeat mode: an
            // outside change (e.g. the UI re-applying its modes as a
            // new queue starts, or a car controller) must not break
            // the exact count. Repeat-one holds until the final
            // counted play, then the fallback holds.
            if (repeatCounter.isActive &&
                repeatCounter.trackId != null &&
                currentSongId() == repeatCounter.trackId
            ) {
                val expected = if (
                    repeatCounter.target == -1 ||
                    (repeatCounter.target > 1 &&
                        !repeatCounter.isFinalPlay)
                ) {
                    Player.REPEAT_MODE_ONE
                } else {
                    repeatCounter.fallbackRepeatMode
                }
                if (repeatMode != expected) player.repeatMode = expected
            }
            // The user's repeat choice is part of the saved
            // session (the counter's transient repeat-one is not:
            // the snapshot stores the fallback while counting).
            savePlaybackSession()
            // Repeat mode changes whether Next exists at the end
            // of the queue, so the widget button follows it.
            publishWidgetState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // A track change ends a headset resume offer
            // (v4.35): it was made for the interrupted
            // track only, never for whatever comes next.
            if (headsetResumeOffer != null &&
                headsetResumeOffer?.mediaId != mediaItem?.mediaId
            ) {
                cancelHeadsetResumeOffer()
            }
            // ICY title belongs to its station only (v4.34):
            // a different station, a song, or an emptied
            // playlist clears it before anything else runs.
            if (RadioNowPlayingPolicy.shouldClear(
                    radioNowPlaying,
                    mediaItem?.mediaId,
                    hasError = false,
                )
            ) {
                clearRadioNowPlaying()
            }
            // A new item gets its own watchdog wait; the
            // old station's deadline never carries over.
            refreshRadioWatchdog()
            // Track change cancels a connectivity hold
            // (v4.32); the same media re-preparing keeps it.
            if (!connectivityHold.alreadyAttempted(
                    mediaItem?.mediaId,
                )
            ) {
                cancelConnectivityHold()
            }
            // v3.97: network streams keep Wi-Fi awake with
            // the screen off; library files stay LOCAL so
            // the lock is never held for offline playback.
            player.setWakeMode(
                if (WakeModePolicy.isNetworkStream(
                        mediaItem?.localConfiguration?.uri
                            ?.toString(),
                    )
                ) {
                    C.WAKE_MODE_NETWORK
                } else {
                    C.WAKE_MODE_LOCAL
                },
            )
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED) {
                // A new queue/preview/podcast starts with a clean
                // error streak (v3.01): the old queue's corrupt
                // files must not eat this queue's skips.
                consecutiveErrors = 0
            }
            // Any advance that was not our completion (natural
            // end, manual Next, new queue) abandons the overlap
            // and restores volume for the track now playing.
            cancelCrossfade(snapVolume = true)
            crossfadeBlockedForId = null
            if (skipOverrideForId != mediaItem?.mediaId) skipOverrideForId = null
            // Intro skip on entry (resume inside wins —
            // library song and per-show podcast alike).
            mediaItem?.let { item ->
                // Metadata/episode duration only: at a
                // transition player.duration can still be
                // the outgoing item's, never trust it here.
                val duration = item.mediaMetadata.durationMs
                    ?: PodcastDownloadManager.episodes.value
                        .firstOrNull {
                            it.id == podcastEpisodeId(item)
                        }?.durationMs?.takeIf { it > 0L }
                    ?: 0L
                val range = skipRangeForItem(item, duration)
                val entry = SkipRangePolicy.entryPosition(
                    range, player.currentPosition, duration,
                )
                if (entry > player.currentPosition + 250L) {
                    suppressSkipSeekMark = true
                    player.seekTo(player.currentMediaItemIndex, entry)
                }
                // Per-show podcast speed (v4.59 slice A):
                // applied here so every entry point (episode
                // card, resume, AI listen, recovery) lands
                // at the show speed. No per-show speed =
                // the global speed the UI already set stands.
                // Library speed is applyCategorySettings'
                // job below, so a show speed cannot leak
                // into Songs/Naat/Qawwali.
                podcastShowPrefForItem(item)?.speed?.let { speed ->
                    if (player.playbackParameters.speed != speed) {
                        player.setPlaybackSpeed(speed)
                    }
                }
            }
            // Count plays from real transitions, here in the service:
            // REPEAT = a counted play wrapped, AUTO = the final play
            // ended into the queue, SEEK = manual Next/Previous
            // (app, lock screen or car), PLAYLIST_CHANGED = a new
            // queue / preview / podcast replaced the counted track.
            val newSongId = mediaItem?.mediaId?.toLongOrNull()
            // AI outcome truth (v3.71): internal crossfade /
            // outro advances and natural end/repeat are FULL,
            // the error skip is NEUTRAL, a manual move away
            // from a sounded track is SKIP with its played-
            // segment percent, and a same-track rebuild
            // (queue-edit exit, shuffle, Stop Auto-DJ) is
            // neutral with segments carried over.
            val previousSongId = aiPlayedSegments.songId
            val previousPositionMs = aiPlayedSegments.lastPositionMs
            val (internalAdvance, errorAdvance) =
                consumeAdvanceFlags(previousSongId, newSongId)
            val transitionKind = when (reason) {
                Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ->
                    AiTransitionKind.AUTO
                Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT ->
                    AiTransitionKind.REPEAT
                Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ->
                    AiTransitionKind.SEEK
                else -> AiTransitionKind.PLAYLIST_CHANGED
            }
            recordAiOutcome(
                AiOutcomePolicy.outcome(
                    transitionKind,
                    previousSongId,
                    newSongId,
                    internalAdvance = internalAdvance,
                    errorAdvance = errorAdvance,
                    playedMs = aiPlayedSegments.playedMs(),
                    segmentPercent = aiPlayedSegments.percent(),
                ),
            )
            beginAiSegmentInstance(
                mediaItem,
                carry = AiOutcomePolicy.carrySegments(
                    transitionKind,
                    previousSongId,
                    newSongId,
                    previousPositionMs,
                    player.currentPosition,
                ),
                seedHeardFromRangeStart = internalAdvance &&
                    transitionKind == AiTransitionKind.SEEK,
            )
            // New playback instance for the stats counter; it is
            // recorded only once it is really playing (below and
            // in onIsPlayingChanged / STATE_READY), so a paused
            // queue or an error-skipped file counts nothing.
            playCountTracker.onTransition(newSongId)
            if (cancelRepeatOnNextTransition) {
                cancelRepeatOnNextTransition = false
                applyRepeatAction(repeatCounter.cancel())
                if (repeatCounter.fallbackRepeatMode != player.repeatMode &&
                    newSongId != null
                ) {
                    player.repeatMode = repeatCounter.fallbackRepeatMode
                }
            } else {
                applyRepeatAction(
                    when (reason) {
                        Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT ->
                            repeatCounter.onRepeatTransition(newSongId)
                        Player.MEDIA_ITEM_TRANSITION_REASON_AUTO ->
                            repeatCounter.onAutoTransition(newSongId)
                        Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ->
                            repeatCounter.onSeekTransition(newSongId)
                        else -> repeatCounter.onPlaylistChanged(newSongId)
                    },
                )
            }
            // Custom layout for the new item: a podcast gets its
            // Stop button, a library song gets its favourite
            // heart (v3.19), a preview or empty player gets
            // nothing — no button ever lingers on the wrong item.
            refreshCustomLayout()
            mediaItem?.mediaId?.toLongOrNull()?.let { songId ->
                app.settings.lastSongId = songId
                app.settings.lastPositionMs = 0L
                applyCategorySettings(songId)
            } ?: run {
                // Podcast/preview: no category, so no category EQ
                // override may linger from the previous song.
                if (currentCategory != null) {
                    currentCategory = null
                    applyEqualizer(smooth = true)
                }
            }
            // New current track: refresh the saved session so a
            // process death restores this track, not the last one.
            savePlaybackSession()
            // A new track is a natural, bounded moment to retry an
            // effect that failed to bind earlier in this session.
            if (equalizer == null || bassBoost == null) applyEqualizer()
            // New track, new measured gain (1 for a stream or an
            // unmeasured track); measure current/next first.
            applyLoudnessGainForCurrent()
            // Re-sync the 8D toggle too: a change made from a
            // song-row Audio FX dialog has no controller command,
            // so the next track is where it lands (the Now
            // Playing chip/dialog apply instantly by command).
            applySurround8d()
            requestLoudnessScan()
            // Seamless advance: already playing, no isPlaying edge.
            maybeRecordPlay()
            // Credit the section that was playing, then clock the
            // new track's own section (never the old one).
            flushListeningTime(restart = true)
            publishWidgetState()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            // Buffering watchdog (v4.41): arm/disarm on
            // every state edge; READY/IDLE/ENDED disarm.
            refreshRadioWatchdog()
            if (playbackState == Player.STATE_READY) {
                consecutiveErrors = 0
                // Stream truly back: next incident may
                // hold once again (v4.32).
                connectivityHold.reset()
                // The audio session only becomes real once playback
                // is ready on some phones; bind/retry effects then.
                if (equalizer == null || bassBoost == null) {
                    applyEqualizer()
                }
                maybeRecordPlay()
            }
            if (playbackState == Player.STATE_ENDED) {
                // Queue end is a full play (v3.71), unless the
                // outro advance already recorded it and
                // cleared the instance — then nothing doubles.
                sampleAiSegments()
                recordAiOutcome(
                    AiOutcomePolicy.outcome(
                        AiTransitionKind.ENDED,
                        aiPlayedSegments.songId,
                        null,
                        playedMs = aiPlayedSegments.playedMs(),
                        segmentPercent = aiPlayedSegments.percent(),
                    ),
                )
                aiPlayedSegments.clear()
                // Queue finished: hand the sound back and
                // restore any duck for the next play.
                applyFocusDecision(
                    AudioFocusPolicy.onUserPause(
                        focusState,
                        effectivePlayerVolume(),
                    ),
                )
                // Final counted play at the end of the queue with the
                // fallback off: it completes without an AUTO advance.
                applyRepeatAction(repeatCounter.onPlaybackEnded())
                // Save the finished position too: the restore
                // planner advances/wraps/rewinds from it exactly
                // like normal playback would have.
                savePlaybackSession(commit = true)
            }
            // Ready/ended/idle all change the widget face (idle
            // after Stop clears it; ended shows Play to restart).
            publishWidgetState()
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // A real error supersedes the buffering
            // watchdog (v4.41); recovery paths below
            // re-arm through the state edges they cause.
            cancelRadioWatchdog()
            // A failed station keeps no ICY title (v4.34),
            // even when a recovery below resumes the stream;
            // the resumed stream earns a fresh title.
            clearRadioNowPlaying()
            cancelCrossfade()
            // Exact podcast position before anything moves the
            // player (v3.78): an error must not lose the second
            // listening stopped at.
            forceSavePodcastPosition()
            // Live radio behind the live window (v3.78): seek to
            // the live edge and prepare again instead of dying
            // silently. Bounded by the policy interval; a repeat
            // inside it falls through to the stop below and the
            // plain radio message. playWhenReady is left as the
            // user left it — a paused radio stays paused, now at
            // the live edge. This never touches the library skip
            // logic and does not spend its error budget.
            val errorMediaId = player.currentMediaItem?.mediaId
            if (StreamRecoveryPolicy.shouldRecoverLiveEdge(
                    errorCode = error.errorCode,
                    mediaId = errorMediaId,
                    nowMs = SystemClock.elapsedRealtime(),
                    lastRecoveryAtMs = lastLiveEdgeRecoveryAtMs,
                )
            ) {
                lastLiveEdgeRecoveryAtMs =
                    SystemClock.elapsedRealtime()
                player.seekToDefaultPosition()
                player.prepare()
                publishWidgetState()
                return
            }
            // Connectivity hold (v4.32, backoff v4.33):
            // network codes 2001/2002 only, stream kinds
            // only, play intent only — wait one bounded
            // backoff tick (2s/4s/8s/16s, ~30s total),
            // then resume the SAME media; a repeat
            // network error spends the next tick instead
            // of dying after one fixed wait. Dead-stream
            // codes (2003/2004) and library songs never
            // hold, pause/track-change cancels the tick,
            // and the library error budget is not spent.
            val holdAttempt = connectivityHold
                .attemptCount(errorMediaId)
            if (StreamRecoveryPolicy
                    .shouldHoldForConnectivity(
                        errorCode = error.errorCode,
                        mediaId = errorMediaId,
                        playWhenReady = player.playWhenReady,
                        attemptIndex = holdAttempt,
                    )
            ) {
                connectivityHold.markAttempted(errorMediaId)
                val holdMediaId = errorMediaId
                val holdPositionMs = player.currentPosition
                    .coerceAtLeast(0L)
                val holdDelayMs = StreamRecoveryPolicy
                    .connectivityHoldDelayMs(holdAttempt)
                    ?: 0L
                connectivityHoldJob?.cancel()
                connectivityHoldJob = serviceScope.launch {
                    delay(holdDelayMs)
                    // Resume only if nothing changed:
                    // same media, still meant to play.
                    if (player.currentMediaItem?.mediaId ==
                        holdMediaId &&
                        player.playWhenReady
                    ) {
                        if (!StreamRecoveryPolicy
                                .isRadioMediaId(holdMediaId) &&
                            holdPositionMs > 0L
                        ) {
                            player.seekTo(
                                player.currentMediaItemIndex,
                                holdPositionMs,
                            )
                        }
                        player.prepare()
                        player.play()
                    }
                    connectivityHoldJob = null
                }
                publishWidgetState()
                return
            }
            // Radio station heal (v4.38, any station
            // v4.41): a dead stream (2003/2004/2005 only —
            // network loss already held above, live-edge
            // already recovered above) refreshes by uuid
            // here in the service, background included.
            // One attempt per dead URL; the library error
            // budget below is not spent on it.
            if (maybeHealRadioStation(
                    error.errorCode, errorMediaId,
                )
            ) {
                return
            }
            // A queued file is corrupt or unreadable: skip it
            // instead of stopping the music mid-drive — but a
            // queue that was paused (a restored session loads
            // paused on purpose) must never start playing by
            // itself, the final corrupt track must not retry
            // itself, and every item is tried at most once per
            // error streak (PlaybackErrorSkip, v3.01).
            consecutiveErrors++
            when (
                PlaybackErrorSkip.decide(
                    consecutiveErrors = consecutiveErrors,
                    mediaItemCount = player.mediaItemCount,
                    currentIndex = player.currentMediaItemIndex,
                    repeatAll = player.repeatMode ==
                        Player.REPEAT_MODE_ALL,
                    playWhenReady = player.playWhenReady,
                )
            ) {
                PlaybackErrorSkip.Action.SKIP_KEEP_PLAYING -> {
                    // The counted track is unreadable: cancel its
                    // target instead of transferring it to the
                    // next track. The error advance is NEUTRAL
                    // for the AI record (v3.71): a corrupt file
                    // is not a dislike.
                    cancelRepeatOnNextTransition =
                        repeatCounter.isActive
                    markErrorAdvance(
                        currentSongId(),
                        player.nextMediaItemIndex
                            .takeIf { it != C.INDEX_UNSET }
                            ?.let {
                                player.getMediaItemAt(it).mediaId
                                    .toLongOrNull()
                            },
                    )
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
                PlaybackErrorSkip.Action.SKIP_STAY_PAUSED -> {
                    cancelRepeatOnNextTransition =
                        repeatCounter.isActive
                    markErrorAdvance(
                        currentSongId(),
                        player.nextMediaItemIndex
                            .takeIf { it != C.INDEX_UNSET }
                            ?.let {
                                player.getMediaItemAt(it).mediaId
                                    .toLongOrNull()
                            },
                    )
                    player.seekToNextMediaItem()
                    player.prepare()
                    // Land paused on the next track: preparing a
                    // restored queue is not pressing play.
                    player.pause()
                }
                PlaybackErrorSkip.Action.STOP -> {
                    // Nothing safe to skip to. Stop paused rather
                    // than retrying the corrupt file or leaving
                    // playWhenReady on in an error state; pressing
                    // play again stays the user's own choice.
                    // Neutral outcome: clear the instance so a
                    // later manual move cannot skip-penalise
                    // the unreadable track; a successful retry
                    // starts fresh segments when it sounds.
                    aiPlayedSegments.clear()
                    player.pause()
                }
            }
            // Radio network loss (v3.78): the single radio item
            // lands in STOP above, paused — republish the
            // session/widget face at once so the notification
            // shows the stopped state instead of a stale
            // "playing" face. The plain EN/UR reason reaches the
            // user through MainActivity's error routing; nothing
            // here retries on a dead network by itself.
            if (StreamRecoveryPolicy.isRadioMediaId(errorMediaId)) {
                refreshCustomLayout()
                publishWidgetState()
            }
        }
    }

    // ---- Android Auto browse tree ----
    //
    // Root -> Songs / Naat / Qawwali (each: All + Recent +
    // Favourites, strictly that section) / one node per custom
    // library. Labels come from strings.xml through the
    // language-wrapped service context (v4.48 Core 7), so
    // the car follows the app language the user chose.
    // Song items are the same local MediaItems as the phone UI (their
    // media id is the numeric song id, so the resume logic keeps working).

    private fun browsableNode(
        id: String,
        title: String,
        subtitle: String? = null,
        artworkPath: String? = null,
    ): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setArtworkUri(
                        artworkPath?.let { path ->
                            java.io.File(path).takeIf { it.isFile }
                                ?.let { android.net.Uri.fromFile(it) }
                        },
                    )
                    .setIsBrowsable(true)
                    .build(),
            )
            .build()

    /**
     * Playlist artwork for Android Auto: the custom cover when
     * set, else the first member's effective cover. Song items
     * themselves already carry effective artwork via
     * [Song.toMediaItem]; the home-screen widget shows the
     * playing track's effective cover the same way.
     */
    private suspend fun libraryArtworkPath(
        library: com.offerpk.musicdownloader.data.Library,
    ): String? {
        val custom = library.customArtworkPath
            ?.takeIf { java.io.File(it).isFile }
        if (custom != null) return custom
        return app.libraryRepository.getLibrarySongsOnce(library.id)
            .firstNotNullOfOrNull {
                com.offerpk.musicdownloader.data.CustomArtwork.select(
                    it.customArtworkPath, it.thumbnailPath,
                ) { path -> java.io.File(path).isFile }
            }
    }

    /** Localised section label (English / Urdu) for the car. */
    private fun sectionLabel(category: ContentCategory): String =
        getString(
            when (category) {
                ContentCategory.SONGS -> R.string.auto_section_songs
                ContentCategory.NAAT -> R.string.auto_section_naat
                ContentCategory.QAWWALI -> R.string.auto_section_qawwali
            },
        )

    private fun trackCount(count: Int): String =
        getString(R.string.auto_track_count, count)

    /**
     * AI entry keys (v4.50 Core 9): the shared
     * AiTagPolicy answer, loaded once per browse /
     * queue batch so every MediaItem this service
     * builds carries the same AI mark the in-app
     * lists show. A failed read tags nothing extra —
     * the durable column still speaks in the mapper.
     */
    private fun aiTaggedKeys(): Set<Pair<String, String>> =
        runCatching {
            AiTagPolicy.taggedKeys(
                AiSongsStore(this).load().entries,
            )
        }.getOrDefault(emptySet())

    /**
     * Section subtitle for one Auto item (v4.50
     * Core 10): the strict section name, or the
     * honest unknown wording — never Songs by
     * default, so a mixed playlist row names itself.
     */
    private fun itemSectionLabel(song: Song): String =
        ContentCategory.parseStrict(song.category)
            ?.let { sectionLabel(it) }
            ?: getString(R.string.category_unknown)

    private fun rootItem(): MediaItem =
        browsableNode(ROOT_ID, getString(R.string.app_name))

    /**
     * Every library track whose audio is really on the phone, for
     * car browse/search/queue building (v3.02): missing-file rows
     * stay in the library for the phone UI to mark and repair, but
     * never reach a car list, count, search result or queue.
     * File checks run off the main thread.
     */
    private suspend fun carPlayableSongs(): List<Song> =
        withContext(Dispatchers.IO) {
            playableCarSongs(app.repository.getAllSongsOnce()) {
                app.repository.audioFileExists(it)
            }
        }

    private suspend fun rootChildren(): List<MediaItem> {
        // Sections first, strictly separated; then the user's own
        // custom libraries (intentional lists — the only car
        // queues that may mix categories, because the user
        // assembled them). There is deliberately no mixed
        // "All songs" / mixed "Favourites" node any more.
        val all = carPlayableSongs()
        val nodes = ContentCategory.entries.map { category ->
            browsableNode(
                sectionNodeId(category),
                sectionLabel(category),
                trackCount(
                    all.count { it.category == category.name },
                ),
            )
        }.toMutableList()
        app.libraryRepository.getLibrariesOnce().forEach { library ->
            // Playable count subtitle (v4.50 Core 10):
            // the same playable-only truth the
            // children list shows, so the driver sees
            // how much of this intentional (possibly
            // mixed) playlist can really play.
            val playableCount = withContext(Dispatchers.IO) {
                playableCarSongs(
                    app.libraryRepository
                        .getLibrarySongsOnce(library.id),
                ) { app.repository.audioFileExists(it) }
                    .size
            }
            nodes += browsableNode(
                libraryNodeId(library.id), library.name,
                trackCount(playableCount),
                artworkPath = libraryArtworkPath(library),
            )
        }
        return nodes
    }

    private suspend fun sectionChildren(
        category: ContentCategory,
    ): List<MediaItem> {
        val all = carPlayableSongs()
        val label = sectionLabel(category)
        return listOf(
            browsableNode(
                sectionAllNodeId(category),
                getString(R.string.auto_section_all, label),
                trackCount(sectionSongs(all, category.name).size),
            ),
            browsableNode(
                sectionRecentNodeId(category),
                getString(R.string.auto_section_recent, label),
                trackCount(
                    recentSectionSongs(all, category.name).size,
                ),
            ),
            browsableNode(
                sectionFavouritesNodeId(category),
                getString(R.string.auto_section_favourites, label),
                trackCount(
                    favouriteSectionSongs(all, category.name).size,
                ),
            ),
        )
    }

    /** Songs for a playable browse node, tagged with that node. */
    private suspend fun songsOf(parentId: String): List<Song> = when {
        parentId == NODE_ALL ->
            // Legacy cached node: Songs only, never the mixed list.
            sectionSongs(
                carPlayableSongs(),
                ContentCategory.SONGS.name,
            )
        parentId == NODE_FAVOURITES ->
            favouriteSectionSongs(
                carPlayableSongs(),
                ContentCategory.SONGS.name,
            )
        parentId.startsWith(SECTION_ALL_PREFIX) -> {
            val category = categoryOf(parentId, SECTION_ALL_PREFIX)
            if (category == null) emptyList()
            else sectionSongs(carPlayableSongs(), category.name)
        }
        parentId.startsWith(SECTION_RECENT_PREFIX) -> {
            val category = categoryOf(parentId, SECTION_RECENT_PREFIX)
            if (category == null) emptyList()
            else recentSectionSongs(
                carPlayableSongs(), category.name,
            )
        }
        parentId.startsWith(SECTION_FAVOURITES_PREFIX) -> {
            val category = categoryOf(parentId, SECTION_FAVOURITES_PREFIX)
            if (category == null) emptyList()
            else favouriteSectionSongs(
                carPlayableSongs(), category.name,
            )
        }
        parentId.startsWith(LIBRARY_PREFIX) -> {
            // Strict node id only (v3.71): "library:05" is
            // not library 5, here or anywhere else.
            val id = ExternalIntentionalPolicy.libraryIdOf(parentId)
            if (id == null) emptyList()
            else withContext(Dispatchers.IO) {
                playableCarSongs(
                    app.libraryRepository.getLibrarySongsOnce(id),
                ) { app.repository.audioFileExists(it) }
            }
        }
        else -> emptyList()
    }

    private suspend fun childrenOf(parentId: String): List<MediaItem> =
        when {
            parentId == ROOT_ID -> rootChildren()
            parentId.startsWith(SECTION_PREFIX) -> {
                val category = categoryOf(parentId, SECTION_PREFIX)
                if (category == null) emptyList()
                else sectionChildren(category)
            }
            else -> {
                // Section + AI subtitle on every item
                // (v4.50 Core 9/10): a mixed playlist
                // row reads "Naat • AI • Artist" on the
                // head unit; the mix itself is the
                // user's intentional list, preserved.
                val aiKeys = aiTaggedKeys()
                songsOf(parentId).map { song ->
                    song.toMediaItem(
                        parentId,
                        sectionLabel = itemSectionLabel(song),
                        aiTaggedKeys = aiKeys,
                    )
                }
            }
        }

    private suspend fun itemById(mediaId: String): MediaItem? = when {
        mediaId == ROOT_ID -> rootItem()
        mediaId == NODE_ALL -> browsableNode(
            sectionAllNodeId(ContentCategory.SONGS),
            getString(
                R.string.auto_section_all,
                sectionLabel(ContentCategory.SONGS),
            ),
        )
        mediaId == NODE_FAVOURITES -> browsableNode(
            sectionFavouritesNodeId(ContentCategory.SONGS),
            getString(
                R.string.auto_section_favourites,
                sectionLabel(ContentCategory.SONGS),
            ),
        )
        mediaId.startsWith(SECTION_ALL_PREFIX) ->
            categoryOf(mediaId, SECTION_ALL_PREFIX)?.let { category ->
                browsableNode(
                    mediaId,
                    getString(
                        R.string.auto_section_all,
                        sectionLabel(category),
                    ),
                )
            }
        mediaId.startsWith(SECTION_RECENT_PREFIX) ->
            categoryOf(mediaId, SECTION_RECENT_PREFIX)?.let { category ->
                browsableNode(
                    mediaId,
                    getString(
                        R.string.auto_section_recent,
                        sectionLabel(category),
                    ),
                )
            }
        mediaId.startsWith(SECTION_FAVOURITES_PREFIX) ->
            categoryOf(mediaId, SECTION_FAVOURITES_PREFIX)?.let { category ->
                browsableNode(
                    mediaId,
                    getString(
                        R.string.auto_section_favourites,
                        sectionLabel(category),
                    ),
                )
            }
        mediaId.startsWith(SECTION_PREFIX) ->
            categoryOf(mediaId, SECTION_PREFIX)?.let { category ->
                browsableNode(mediaId, sectionLabel(category))
            }
        mediaId.startsWith(LIBRARY_PREFIX) -> {
            val id = ExternalIntentionalPolicy.libraryIdOf(mediaId)
                ?: return null
            app.libraryRepository.getLibraryById(id)
                ?.let { library ->
                    // Same playable-count subtitle as
                    // the root node (v4.50 Core 10).
                    val playableCount =
                        withContext(Dispatchers.IO) {
                            playableCarSongs(
                                app.libraryRepository
                                    .getLibrarySongsOnce(
                                        library.id,
                                    ),
                            ) {
                                app.repository
                                    .audioFileExists(it)
                            }.size
                        }
                    browsableNode(
                        mediaId, library.name,
                        trackCount(playableCount),
                        artworkPath =
                            libraryArtworkPath(library),
                    )
                }
        }
        else -> mediaId.toLongOrNull()
            ?.let { id ->
                // A missing-file track is not a playable car item;
                // the head unit gets a clean not-found instead of
                // an item that only errors when tapped.
                withContext(Dispatchers.IO) {
                    app.repository.getSongById(id)
                        ?.takeIf { app.repository.audioFileExists(it) }
                        ?.toMediaItem(
                            aiTaggedKeys = aiTaggedKeys(),
                        )
                }
            }
    }

    /**
     * Local voice/text search for the car, tagged "search".
     * [searchCarSongs] strips voice filler ("play", "chalao",
     * Urdu-script equivalents), honours a spoken section hint
     * ("play naat …" searches Naat only) and matches title/artist
     * tokens in any order, so a slightly misheard command still
     * finds the track. With no section spoken the results
     * are grouped per section (never interleaved, unknown
     * excluded, v4.43); picking one still queues only its
     * own section (see resolveExternalQueue).
     */
    private suspend fun searchSongs(query: String): List<Song> =
        searchCarSongs(carPlayableSongs(), query)

    /**
     * Resolve a queue an external controller (Android Auto, a
     * headset app, voice search) asked for. Our own controller is
     * trusted as-is — the app already scopes its queues, and its
     * intentional playlists must survive. For anyone else:
     * - a single browsable node expands to that node's songs;
     * - a single song expands to its source list when tagged
     *   (section / section favourites / custom library), else to
     *   its own section's lazy queue — car Next then stays inside
     *   that section instead of repeating one track. A library
     *   expansion happens only when the song really is a member
     *   of that exact library;
     * - a multi-track list may mix sections only when it is
     *   provably the user's custom library exactly (v3.71):
     *   every item carries the same strict "library:<id>" tag
     *   AND the requested ids are exactly that library's
     *   playable membership. One tagged item never vouches for
     *   the rest; a subset/extra/duplicate/different-library
     *   list is scoped to the start track's section, so a mixed
     *   list (old cached All node, search results, forged tag)
     *   can never cross sections on Next/Previous. If the car
     *   strips the source tags, the strict section scope is the
     *   fallback. An exact intentional playlist keeps its exact
     *   requested order and membership, mixed categories and
     *   all, and its items are stamped with the library source.
     * Returns the queue, its start index and the source to
     * stamp on its items (the exact library, or null).
     */
    private suspend fun resolveExternalQueue(
        mediaItems: List<MediaItem>,
        startIndex: Int,
    ): Triple<List<Song>, Int, String?> {
        val all = carPlayableSongs()
        val byId = all.associateBy { it.id }
        val resolved = mediaItems.mapNotNull { item ->
            item.mediaId.toLongOrNull()?.let { byId[it] }
        }
        val sources = mediaItems.map { item ->
            item.mediaMetadata.extras?.getString(EXTRA_QUEUE_SOURCE)
        }
        // v3.88: a voice-search item carries no resolvable
        // mediaId, only requestMetadata.searchQuery. Answer
        // it with the top hit's own section queue; the raw
        // results list is never queued (it may span sections).
        val searchQuery = mediaItems.singleOrNull()
            ?.requestMetadata?.searchQuery
            ?.takeIf { it.isNotBlank() }
        if (searchQuery != null && resolved.isEmpty()) {
            // Same dedupe as the intent path (v3.89): the
            // twin delivery returns an empty queue instead
            // of restarting what the intent just started.
            val now = SystemClock.elapsedRealtime()
            if (!MediaSearchPolicy.shouldRunSearch(
                    lastSearchQuery, lastSearchAtMs,
                    searchQuery, now,
                )
            ) {
                return Triple(emptyList(), 0, SEARCH_SOURCE)
            }
            val queue = MediaSearchPolicy.queueForSearch(
                all,
                searchQuery,
                smartShuffleEnabled =
                    app.settings.smartShuffleEnabled,
                seed = app.settings.smartShuffleSeedOrNull,
            )
            if (queue.isNotEmpty()) {
                lastSearchQuery =
                    MediaSearchPolicy.dedupeKey(searchQuery)
                lastSearchAtMs = now
            }
            return Triple(queue, 0, SEARCH_SOURCE)
        }
        if (resolved.size == 1 && mediaItems.size == 1) {
            val song = resolved.first()
            val source = sources.singleOrNull()
            val libraryId =
                ExternalIntentionalPolicy.libraryIdOf(source)
            if (libraryId != null) {
                val librarySongs = songsOf(
                    ExternalIntentionalPolicy
                        .librarySource(libraryId),
                )
                val memberId = ExternalIntentionalPolicy
                    .singleMemberLibraryId(
                        source, song.id,
                        librarySongs.map { it.id },
                    )
                if (memberId != null) {
                    return Triple(
                        buildIntentionalListQueue(
                            librarySongs,
                            startSong = song,
                            shuffle = false,
                        ),
                        0,
                        ExternalIntentionalPolicy
                            .librarySource(memberId),
                    )
                }
                // Tagged with a library it does not belong
                // to: never expand that library, never mix.
                return Triple(
                    buildLazyQueue(
                        all, startSong = song,
                        smartShuffleEnabled =
                            app.settings.smartShuffleEnabled,
                        seed = app.settings.smartShuffleSeedOrNull,
                    ),
                    0,
                    null,
                )
            }
            // A forged library tag ("library:05") is no source
            // at all; other node sources expand as before.
            val nodeSource = source?.takeUnless {
                it.startsWith(LIBRARY_PREFIX)
            }
            val sourceSongs = nodeSource?.let { songsOf(it) }
                .orEmpty()
            val queue = when {
                sourceSongs.any { it.id == song.id } ->
                    buildIntentionalListQueue(
                        sourceSongs, startSong = song, shuffle = false,
                    )
                else -> buildLazyQueue(
                    all, startSong = song,
                    smartShuffleEnabled = app.settings.smartShuffleEnabled,
                    seed = app.settings.smartShuffleSeedOrNull,
                )
            }
            return Triple(queue, 0, null)
        }
        if (resolved.isEmpty()) {
            // A browsable node sent as a single item, or nothing
            // resolvable: expand the node, else stay empty. An
            // exact library node stamps its source; every
            // other node stays plain.
            val nodeId = mediaItems.firstOrNull()?.mediaId
            val nodeSongs = nodeId?.let { songsOf(it) }.orEmpty()
            val nodeLibraryId =
                ExternalIntentionalPolicy.libraryIdOf(nodeId)
            return Triple(
                nodeSongs,
                0,
                nodeLibraryId?.takeIf { nodeSongs.isNotEmpty() }
                    ?.let {
                        ExternalIntentionalPolicy.librarySource(it)
                    },
            )
        }
        val requestedIds = mediaItems.map {
            it.mediaId.toLongOrNull()
        }
        val claimedLibraryId =
            ExternalIntentionalPolicy.claimedLibraryId(sources)
        val exactLibraryId = claimedLibraryId?.let { libraryId ->
            val librarySongs = songsOf(
                ExternalIntentionalPolicy.librarySource(libraryId),
            )
            ExternalIntentionalPolicy.exactIntentionalLibraryId(
                sources,
                requestedIds,
                librarySongs.map { it.id },
            )
        }
        val intentional = exactLibraryId != null
        // startIndex indexes the requested list, not the
        // resolved one: items that dropped out before it must
        // not shift the section the queue is scoped to.
        val scoped = scopeExternalQueueForRequest(
            resolved,
            requestedIds,
            startIndex,
            intentional,
        )
        // The requested start may itself be a missing file (or a
        // dropped other-section track): start at the next
        // survivor after it instead of a shifted index.
        val newStart = carQueueStartIndex(
            requestedIds,
            startIndex,
            scoped.map { it.id },
        )
        return Triple(
            scoped,
            newStart,
            exactLibraryId?.let {
                ExternalIntentionalPolicy.librarySource(it)
            },
        )
    }

    @androidx.annotation.OptIn(markerClass = [UnstableApi::class])
    private inner class LibrarySessionCallback : MediaLibrarySession.Callback {
        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction ==
                COMMAND_APPLY_SURROUND_8D
            ) {
                // 8D toggle: ramp both players (main + any
                // crossfade overlap) to the saved choice and
                // re-resolve the loudness headroom. Unlike an EQ
                // change this must not cancel a running crossfade
                // — the overlap carries the same effect, so the
                // hand-over stays seamless either way.
                applySurround8d()
                applyLoudnessGainForCurrent()
                return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_SUCCESS),
                )
            }
            if (customCommand.customAction == COMMAND_APPLY_EQ) {
                // The user just changed a setting (EQ or track
                // transition): cancel any running fade without
                // retrying this track, so the new choice applies
                // cleanly from the next hand-over, and always
                // retry a previously failed EQ bind.
                cancelCrossfade(blockRetry = true)
                applyEqualizer(explicitRetry = true, smooth = true)
                // A duck/pause choice applies at once too.
                refreshAudioFocusMode()
                // A loudness toggle applies to the playing track
                // at once, and switching it on wakes measurement.
                applyLoudnessGainForCurrent()
                applySurround8d()
                requestLoudnessScan()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == COMMAND_SET_REPEAT_TARGET) {
                savePlaybackSession()
                setRepeatTarget(
                    args.getInt(ARG_REPEAT_TARGET, 0),
                    args.getInt(
                        ARG_REPEAT_FALLBACK, Player.REPEAT_MODE_ALL,
                    ),
                )
                return Futures.immediateFuture(
                    SessionResult(
                        SessionResult.RESULT_SUCCESS, sessionExtrasBundle(),
                    ),
                )
            }
            if (customCommand.customAction == COMMAND_SET_REPEAT_FALLBACK) {
                savePlaybackSession()
                applyRepeatAction(
                    repeatCounter.updateFallback(
                        args.getInt(
                            ARG_REPEAT_FALLBACK, Player.REPEAT_MODE_ALL,
                        ),
                    ),
                )
                return Futures.immediateFuture(
                    SessionResult(
                        SessionResult.RESULT_SUCCESS, sessionExtrasBundle(),
                    ),
                )
            }
            if (customCommand.customAction == COMMAND_CANCEL_REPEAT_COUNTER) {
                // Preview/podcast starting: drop the count without
                // touching the repeat mode (the caller sets repeat-off
                // for the stream right after this command).
                applyRepeatAction(repeatCounter.cancel())
                return Futures.immediateFuture(
                    SessionResult(
                        SessionResult.RESULT_SUCCESS, sessionExtrasBundle(),
                    ),
                )
            }
            if (customCommand.customAction ==
                COMMAND_SLEEP_TIMER_ARMED
            ) {
                sleepTimerArmed =
                    args.getBoolean(ARG_SLEEP_TIMER_ARMED, false)
                // Arming sleep ends a headset resume offer
                // (v4.35): sleep means stop, not resume.
                if (sleepTimerArmed) cancelHeadsetResumeOffer()
                // Sleep wins: stop any overlap and restore the
                // listening volume before its fade captures it.
                if (!sleepTimerArmed) {
                    // Disarm (v3.79): a block left by arming
                    // must not silently kill this track's
                    // crossfade after the timer is removed.
                    crossfadeBlockedForId = null
                    // Disarm also ends fade volume
                    // ownership (v4.41), whichever order
                    // the UI sends cancel/reset in.
                    resetSleepFadeVolume()
                }
                if (sleepTimerArmed) {
                    cancelCrossfade(blockRetry = true)
                    // Any duck/restore glide ends at its exact
                    // target now, so the sleep fade captures
                    // the true listening level (v3.72).
                    finishVolumeRamp()
                }
                return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_SUCCESS),
                )
            }
            if (customCommand.customAction ==
                COMMAND_SLEEP_FADE
            ) {
                // Sleep-fade tick / reset (v4.41): the
                // service composes base x sleep x duck.
                if (args.getBoolean(ARG_SLEEP_FADE_RESET, false)) {
                    resetSleepFadeVolume()
                } else {
                    applySleepFadeFactor(
                        args.getFloat(ARG_SLEEP_FADE_FACTOR, 1f),
                    )
                }
                return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_SUCCESS),
                )
            }
            if (customCommand.customAction.startsWith(
                    "$COMMAND_TOGGLE_FAVOURITE:",
                )
            ) {
                // Heart tap in the notification / car. The song
                // id travels with the button; a stale face whose
                // track already changed toggles nothing.
                toggleFavouriteFromButton(
                    customCommand.customAction
                        .substringAfterLast(':')
                        .toLongOrNull() ?: -1L,
                )
                return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_SUCCESS),
                )
            }
            if (customCommand.customAction.startsWith(
                    "$COMMAND_HEADSET_RESUME:",
                )
            ) {
                // Resume tap on the notification (v4.35).
                // The media id travels with the button; a
                // stale face whose track already changed
                // (or whose window closed) resumes nothing.
                resumeFromHeadsetOffer(
                    customCommand.customAction
                        .removePrefix("$COMMAND_HEADSET_RESUME:"),
                )
                return Futures.immediateFuture(
                    SessionResult(SessionResult.RESULT_SUCCESS),
                )
            }
            if (customCommand.customAction == COMMAND_STOP_PODCAST) {
                cancelCrossfade()
                // Exact resume point first (v3.78): once the item
                // is dropped there is no position left to save.
                forceSavePodcastPosition()
                // Stop from the notification (or the car): halt the
                // podcast and drop the item, so the UI's podcast state
                // clears too and the Stop button disappears.
                player.stop()
                player.clearMediaItems()
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            return super.onCustomCommand(session, controller, customCommand, args)
        }

        override fun onPlayerCommandRequest(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            playerCommand: Int,
        ): Int {
            // A car head unit or headset pressing "play" with an empty
            // queue: build the default section queue (saved track's
            // section, favourites first) instead of doing nothing.
            if (playerCommand == Player.COMMAND_PLAY_PAUSE && player.mediaItemCount == 0) {
                serviceScope.launch {
                    val plan = restoredPlanOrDefault()
                    if (plan.queue.isNotEmpty()) {
                        applyRestoredModes(plan)
                        player.setMediaItems(
                            restoredMediaItems(plan),
                            plan.startIndex,
                            plan.startPositionMs,
                        )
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
            // Resume the saved session exactly (media buttons / the
            // car asking to resume after the app was swiped away,
            // force-stopped or the phone rebooted). This is an
            // explicit play request, so Media3 playing the result
            // is the user asking — restoring alone never auto-plays.
            val future = SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                val plan = restoredPlanOrDefault()
                applyRestoredModes(plan)
                future.set(
                    MediaSession.MediaItemsWithStartPosition(
                        restoredMediaItems(plan),
                        plan.startIndex,
                        plan.startPositionMs,
                    ),
                )
            }
            return future
        }

        /**
         * External add-to-queue: never insert another section into
         * a one-section playing queue, and never insert into a
         * tagged Auto-DJ/Arc queue or an exact intentional
         * library queue at all (v3.71) — an external insert
         * cannot be an explicit exit, so it is refused rather
         * than silently breaking the planned order/membership.
         * Our own controller already guards this (explicit
         * exit in PlayerController) and passes through.
         */
        override fun onAddMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
        ): ListenableFuture<List<MediaItem>> {
            if (controller.packageName == packageName) {
                return Futures.immediateFuture(mediaItems)
            }
            val future = SettableFuture.create<List<MediaItem>>()
            serviceScope.launch {
                val all = app.repository.getAllSongsOnce()
                val byId = all.associateBy { it.id }
                val playableIds = withContext(Dispatchers.IO) {
                    playableCarSongs(all) {
                        app.repository.audioFileExists(it)
                    }.map { it.id }.toSet()
                }
                val currentSources =
                    (0 until player.mediaItemCount).map { index ->
                        player.getMediaItemAt(index)
                            .mediaMetadata.extras
                            ?.getString(EXTRA_QUEUE_SOURCE)
                    }
                val protectedQueue =
                    LiveQueueTagPolicy.derive(currentSources) !=
                        null ||
                        ExternalIntentionalPolicy
                            .claimedLibraryId(currentSources) !=
                        null
                if (protectedQueue) {
                    future.set(emptyList())
                    return@launch
                }
                // Stream/unknown boundary (v3.79): podcast,
                // radio or preview playing means no library
                // song may be queued behind it — categories
                // would mix. Empty queue may still receive.
                val liveIds = (0 until player.mediaItemCount)
                    .map { player.getMediaItemAt(it).mediaId }
                if (!ExternalAddPolicy.mayAddBehind(
                        liveIds, byId.keys,
                    )
                ) {
                    future.set(emptyList())
                    return@launch
                }
                val currentCategories = (0 until player.mediaItemCount)
                    .map { index ->
                        player.getMediaItemAt(index).mediaId
                            .toLongOrNull()?.let { byId[it]?.category }
                    }
                val candidates = mediaItems.map { item ->
                    item.mediaId.toLongOrNull()?.let { byId[it] }
                        ?.takeIf { it.id in playableIds }
                }
                val keptIndices = externalAddKeptIndices(
                    currentCategories,
                    candidates.map { it?.category },
                ).toSet()
                val aiKeys = aiTaggedKeys()
                val kept = mediaItems.filterIndexed { index, _ ->
                    index in keptIndices
                }.mapNotNull { item ->
                    item.mediaId.toLongOrNull()?.let { byId[it] }
                        ?.toMediaItem(aiTaggedKeys = aiKeys)
                }
                future.set(kept)
            }
            return future
        }

        /**
         * External set-queue (Android Auto tap, voice search):
         * expand/scope through [resolveExternalQueue] so Next and
         * Previous stay inside one section, custom libraries
         * excepted. Our own controller passes through untouched.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (controller.packageName == packageName) {
                return Futures.immediateFuture(
                    MediaSession.MediaItemsWithStartPosition(
                        mediaItems, startIndex, startPositionMs,
                    ),
                )
            }
            val future =
                SettableFuture.create<MediaSession.MediaItemsWithStartPosition>()
            serviceScope.launch {
                val (queue, newStart, queueSource) =
                    resolveExternalQueue(mediaItems, startIndex)
                future.set(
                    MediaSession.MediaItemsWithStartPosition(
                        aiTaggedKeys().let { aiKeys ->
                            queue.map {
                                it.toMediaItem(
                                    queueSource,
                                    aiTaggedKeys = aiKeys,
                                )
                            }
                        },
                        newStart,
                        startPositionMs,
                    ),
                )
            }
            return future
        }

        override fun onSearch(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<Void>> {
            val future = SettableFuture.create<LibraryResult<Void>>()
            serviceScope.launch {
                val count = searchSongs(query).size
                session.notifySearchResultChanged(browser, query, count, params)
                future.set(LibraryResult.ofVoid(params))
            }
            return future
        }

        override fun onGetSearchResult(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            query: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future =
                SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                // Results are section-grouped (v4.43) and
                // each item is labelled with its section in
                // the subtitle; picking one queues only its
                // section via onSetMediaItems, so playback
                // never mixes.
                val aiKeys = aiTaggedKeys()
                val all = searchSongs(query)
                    .map { song ->
                        song.toMediaItem(
                            SEARCH_SOURCE,
                            sectionLabel = ContentCategory
                                .parseStrict(song.category)
                                ?.let { sectionLabel(it) },
                            aiTaggedKeys = aiKeys,
                        )
                    }
                // A head unit asking for a zero/negative page
                // must get an empty page, never a crash.
                val safePage = page.coerceAtLeast(0)
                val safeSize = pageSize.coerceAtLeast(0)
                val from = (safePage.toLong() * safeSize.toLong())
                    .coerceAtMost(all.size.toLong()).toInt()
                val to = (from + safeSize).coerceAtMost(all.size)
                future.set(
                    LibraryResult.ofItemList(all.subList(from, to), params),
                )
            }
            return future
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> =
            Futures.immediateFuture(LibraryResult.ofItem(rootItem(), params))

        override fun onGetChildren(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            parentId: String,
            page: Int,
            pageSize: Int,
            params: MediaLibraryService.LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            val future =
                SettableFuture.create<LibraryResult<ImmutableList<MediaItem>>>()
            serviceScope.launch {
                val all = childrenOf(parentId)
                // A head unit asking for a zero/negative page
                // must get an empty page, never a crash.
                val safePage = page.coerceAtLeast(0)
                val safeSize = pageSize.coerceAtLeast(0)
                val from = (safePage.toLong() * safeSize.toLong())
                    .coerceAtMost(all.size.toLong()).toInt()
                val to = (from + safeSize).coerceAtMost(all.size)
                future.set(
                    // 1.4.1 names the list factory ofItemList, not ofItems.
                    LibraryResult.ofItemList(all.subList(from, to), params),
                )
            }
            return future
        }

        override fun onGetItem(
            session: MediaLibrarySession,
            browser: MediaSession.ControllerInfo,
            mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> {
            val future = SettableFuture.create<LibraryResult<MediaItem>>()
            serviceScope.launch {
                val item = itemById(mediaId)
                future.set(
                    if (item != null) LibraryResult.ofItem(item, null)
                    else LibraryResult.ofError(SessionError.ERROR_BAD_VALUE),
                )
            }
            return future
        }
    }

    companion object {
        const val ACTION_AUTOPLAY_BT = "com.offerpk.musicdownloader.ACTION_AUTOPLAY_BT"

        /** How often the session position is saved while playing. */
        private const val SESSION_SAVE_INTERVAL_MS = 5_000L

        /**
         * How long an internal/error advance flag may match
         * its transition (v3.71): the seek lands at once, so
         * anything later is a different, manual move.
         */
        private const val ADVANCE_FLAG_WINDOW_MS = 5_000L

        /** Custom command the notification's Stop button sends. */
        const val COMMAND_STOP_PODCAST = "com.offerpk.musicdownloader.STOP_PODCAST"

        /** Custom command the favourite heart sends (v3.19). */
        const val COMMAND_TOGGLE_FAVOURITE =
            "com.offerpk.musicdownloader.TOGGLE_FAVOURITE"
        const val COMMAND_APPLY_EQ = "com.offerpk.musicdownloader.APPLY_EQ"

        /** 8D Bass toggle changed; apply to both players at once. */
        const val COMMAND_APPLY_SURROUND_8D =
            "com.offerpk.musicdownloader.APPLY_SURROUND_8D"

        /** Sleep-timer armed state from the UI (v2.70). */
        const val COMMAND_SLEEP_TIMER_ARMED =
            "com.offerpk.musicdownloader.SLEEP_TIMER_ARMED"
        const val ARG_SLEEP_TIMER_ARMED = "sleep_timer_armed"

        /** Sleep-fade factor / reset from the UI (v4.41). */
        const val COMMAND_SLEEP_FADE =
            "com.offerpk.musicdownloader.SLEEP_FADE"
        const val ARG_SLEEP_FADE_FACTOR = "sleep_fade_factor"
        const val ARG_SLEEP_FADE_RESET = "sleep_fade_reset"

        /**
         * Headroom reserved for EQ/bass boost after the loudness
         * gain stage, so boosting a quiet track plus boosting a
         * band still cannot push the peak into clipping.
         */
        private const val EQ_HEADROOM_DB: Double = 3.0

        /** Extra headroom reserved while 8D Bass is on. */
        private const val SURROUND_HEADROOM_DB: Double = 2.0

        /** Delay between EQ ramp steps on a route/category change. */
        private const val EQ_RAMP_STEP_MS = 40L

        /** Route must stay put this long before it applies. */
        private const val ROUTE_DEBOUNCE_MS = 750L

        // Output device types counted as Bluetooth/car and wired
        // for automatic EQ. BLE/hearing-aid constants are inlined
        // ints, so naming them is safe on older Android too.
        // SCO is the call/voice profile, never the music
        // route (v4.54 hotfix): a headset's SCO endpoint
        // appearing must not flip the music EQ/gain curve.
        private val BLUETOOTH_OUTPUT_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_HEARING_AID,
        )
        private val WIRED_OUTPUT_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_HDMI,
        )

        /** Repeat-counter commands from the UI controller. */
        const val COMMAND_SET_REPEAT_TARGET =
            "com.offerpk.musicdownloader.SET_REPEAT_TARGET"
        const val COMMAND_SET_REPEAT_FALLBACK =
            "com.offerpk.musicdownloader.SET_REPEAT_FALLBACK"
        const val COMMAND_CANCEL_REPEAT_COUNTER =
            "com.offerpk.musicdownloader.CANCEL_REPEAT_COUNTER"
        const val ARG_REPEAT_TARGET = "repeat_target"
        const val ARG_REPEAT_FALLBACK = "repeat_fallback"

        /** Session-extras keys carrying the counter state to the UI. */
        const val EXTRA_REPEAT_TARGET = "repeat_target"
        const val EXTRA_REPEAT_COMPLETED = "repeat_completed"
        const val EXTRA_REPEAT_TRACK_ID = "repeat_track_id"
        const val EXTRA_REPEAT_FINISHED = "repeat_finished"
        const val EXTRA_REPEAT_BADGE = "repeat_badge"

        /** Session-extras keys for the radio ICY title (v4.34). */
        const val EXTRA_RADIO_NOW_PLAYING_MEDIA_ID =
            "radio_now_playing_media_id"
        const val EXTRA_RADIO_NOW_PLAYING_TITLE =
            "radio_now_playing_title"

        /** Session-extras keys for a healed favourite (v4.38). */
        const val EXTRA_RADIO_HEALED_MEDIA_ID =
            "radio_healed_media_id"
        const val EXTRA_RADIO_HEALED_STREAM_URL =
            "radio_healed_stream_url"
        const val EXTRA_RADIO_HEALED_NAME =
            "radio_healed_name"

        /** Session-extras keys for a dead/hung station (v4.41). */
        const val EXTRA_RADIO_FAILED_MEDIA_ID =
            "radio_failed_media_id"
        const val EXTRA_RADIO_FAILED_ERROR_CODE =
            "radio_failed_error_code"

        /**
         * Headset resume offer (v4.35): the notification
         * Resume button's command (media id appended) and
         * the session-extras keys carrying the same offer
         * to the UI.
         */
        const val COMMAND_HEADSET_RESUME =
            "com.offerpk.musicdownloader.HEADSET_RESUME"
        const val EXTRA_HEADSET_RESUME_MEDIA_ID =
            "headset_resume_media_id"
        const val EXTRA_HEADSET_RESUME_REMAINING_MS =
            "headset_resume_remaining_ms"

        /** Media id prefix for podcast items (see MediaItemMapper). */
        private const val PODCAST_PREFIX = "podcast:"

        /** Session-activity (notification tap) request code. */
        private const val SESSION_ACTIVITY_REQUEST_CODE = 4401

        /** Browse-tree ids. Song items keep their numeric song id. */
        private const val ROOT_ID = "root"

        /** Legacy mixed nodes, now mapped to the Songs section. */
        private const val NODE_ALL = "all"
        private const val NODE_FAVOURITES = "favourites"
        private const val SECTION_PREFIX = "section:"
        private const val SECTION_ALL_PREFIX = "section-all:"
        private const val SECTION_RECENT_PREFIX = "section-recent:"
        private const val SECTION_FAVOURITES_PREFIX = "section-fav:"
        private const val LIBRARY_PREFIX = "library:"
        private const val SEARCH_SOURCE = "search"
        private fun libraryNodeId(libraryId: Long) = "$LIBRARY_PREFIX$libraryId"
        private fun sectionNodeId(category: ContentCategory) =
            "$SECTION_PREFIX${category.name}"
        private fun sectionAllNodeId(category: ContentCategory) =
            "$SECTION_ALL_PREFIX${category.name}"
        private fun sectionRecentNodeId(category: ContentCategory) =
            "$SECTION_RECENT_PREFIX${category.name}"
        private fun sectionFavouritesNodeId(category: ContentCategory) =
            "$SECTION_FAVOURITES_PREFIX${category.name}"
        private fun categoryOf(
            nodeId: String,
            prefix: String,
        ): ContentCategory? = ContentCategory.entries.firstOrNull {
            it.name == nodeId.removePrefix(prefix)
        }
    }
}

/**
 * Category for playback settings (v3.78): strict parse only.
 * A stored category that is not exactly SONGS / NAAT / QAWWALI
 * is unknown — never Songs by default — so an unknown track
 * gets neutral playback (1x speed, no category EQ override, no
 * loudness normalisation) instead of silently inheriting the
 * Songs section's speed/EQ/gain and mixing into that section's
 * behaviour. Known categories behave exactly as before.
 */
internal object CategoryPlaybackPolicy {

    /** The track's real category, or null when unknown. */
    fun categoryOrNull(categoryName: String?): ContentCategory? =
        ContentCategory.parseStrict(categoryName)

    /**
     * Saved speed for a known category; exactly 1x (neutral)
     * for an unknown one.
     */
    fun speedFor(
        categoryName: String?,
        speedForCategory: (ContentCategory) -> Float,
    ): Float = categoryOrNull(categoryName)
        ?.let(speedForCategory) ?: 1f
}

/** A tap-to-resume offer for one interrupted track (v4.35). */
internal data class HeadsetResumeOffer(
    val mediaId: String,
    val expiresAtMs: Long,
)

/** Everything that can create, keep or end the offer. */
internal enum class HeadsetResumeEvent {
    /** Headset/Bluetooth output vanished (noisy pause). */
    NOISY_DISCONNECT,

    /**
     * The car BluetoothReceiver saw a connect. It must
     * never create an offer and never fire one: car
     * autoplay stays its own separate opt-in.
     */
    CAR_BLUETOOTH_CONNECT,
    USER_PAUSE,
    USER_PLAY,
    TRACK_CHANGE,
    SLEEP_TIMER,
    FOCUS_LOSS,

    /** The window ran out (checked by the expiry timer). */
    TICK,
}

/**
 * Pure decisions behind the headset-disconnect resume
 * offer (v4.35), kept Android-free so unit tests can
 * pin them down.
 *
 * The rules that matter:
 *  - an offer exists only when the disconnect paused a
 *    track that was actually playing, and only for
 *    that track, for [OFFER_WINDOW_MS];
 *  - nothing here ever resumes by itself — reconnect,
 *    focus return, the car receiver and expiry are all
 *    silent; [canResume] is consulted only on the
 *    user's tap, so the speaker never starts unasked;
 *  - the user's own play/pause, a track change, arming
 *    sleep and a real focus loss all end the offer.
 */
internal object HeadsetResumePolicy {

    /** How long the Resume button stays after disconnect. */
    const val OFFER_WINDOW_MS: Long = 10_000L

    fun reduce(
        current: HeadsetResumeOffer?,
        event: HeadsetResumeEvent,
        wasPlaying: Boolean,
        mediaId: String?,
        nowMs: Long,
    ): HeadsetResumeOffer? = when (event) {
        HeadsetResumeEvent.NOISY_DISCONNECT ->
            if (wasPlaying && !mediaId.isNullOrBlank()) {
                HeadsetResumeOffer(
                    mediaId = mediaId,
                    expiresAtMs = nowMs + OFFER_WINDOW_MS,
                )
            } else {
                null
            }
        // The car receiver neither creates nor fires an
        // offer; an existing one simply keeps its window.
        HeadsetResumeEvent.CAR_BLUETOOTH_CONNECT -> current
        HeadsetResumeEvent.TICK ->
            current?.takeIf { nowMs < it.expiresAtMs }
        HeadsetResumeEvent.USER_PAUSE,
        HeadsetResumeEvent.USER_PLAY,
        HeadsetResumeEvent.TRACK_CHANGE,
        HeadsetResumeEvent.SLEEP_TIMER,
        HeadsetResumeEvent.FOCUS_LOSS,
        -> null
    }

    /** True while [offer] may still be shown for [mediaId]. */
    fun isLive(
        offer: HeadsetResumeOffer,
        nowMs: Long,
        mediaId: String?,
    ): Boolean =
        nowMs < offer.expiresAtMs && offer.mediaId == mediaId

    /** Window left for the UI chip; never negative. */
    fun remainingMs(
        offer: HeadsetResumeOffer,
        nowMs: Long,
    ): Long = (offer.expiresAtMs - nowMs).coerceAtLeast(0L)

    /**
     * The tap may resume only a live offer, for the
     * track the button was made for, still loaded and
     * still paused. Anything else is a stale button.
     */
    fun canResume(
        offer: HeadsetResumeOffer?,
        buttonMediaId: String,
        currentMediaId: String?,
        isPlaying: Boolean,
        nowMs: Long,
    ): Boolean =
        offer != null &&
            !isPlaying &&
            offer.mediaId == buttonMediaId &&
            isLive(offer, nowMs, currentMediaId)
}
