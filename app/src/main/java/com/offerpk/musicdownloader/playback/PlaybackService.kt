package com.offerpk.musicdownloader.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.content.Intent
import android.os.Bundle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Owns the player. Media3 handles the foreground service + media
 * notification itself (DefaultMediaNotificationProvider), so the music
 * keeps playing with the screen off, in the background, and over car
 * Bluetooth — with Play/Pause/Next/Previous on the lock screen and the
 * car. Audio focus is handled by ExoPlayer (pause on a call, duck on
 * navigation prompts).
 *
 * Android Auto: this is a MediaLibraryService, so the car shows the
 * library itself — one node per section (Songs / Naat / Qawwali,
 * each with All + Recent + Favourites, labels in the phone's
 * English/Urdu) and one node per custom library —
 * and plays from it. Section queues are strictly one category;
 * only a custom library the user assembled may mix. The browse
 * tree serves the same local songs the phone UI plays — playback
 * stays fully offline, nothing is streamed.
 * No car or emulator is available here, so this is verified by a
 * successful build + code review; the real-car check is the user's.
 */
class PlaybackService : MediaLibraryService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var player: ExoPlayer
    private var mediaLibrarySession: MediaLibrarySession? = null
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

    // Last curve/bass actually applied, so a route or category
    // change can ramp from there instead of jumping. Null = unknown
    // (nothing applied yet), which applies directly.
    private var lastAppliedLevels: List<Int>? = null
    private var lastAppliedBass: Int? = null
    private var eqRampJob: Job? = null
    private var bassRampJob: Job? = null

    /** Output plugged/unplugged (car, earbuds, wired): re-resolve EQ. */
    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
            refreshRouteAndApply()
        }

        override fun onAudioDevicesRemoved(
            removedDevices: Array<AudioDeviceInfo>,
        ) {
            refreshRouteAndApply()
        }
    }

    /** Guards against an endless skip loop if every file in the queue is bad. */
    private var consecutiveErrors = 0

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

    private val app get() = applicationContext as MusicApp

    /** Headphones/Bluetooth unplugged: pause instead of blasting the speaker. */
    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                if (::player.isInitialized && player.isPlaying) player.pause()
            }
        }
    }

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
        mediaLibrarySession =
            MediaLibrarySession.Builder(this, player, LibrarySessionCallback()).build()
        publishRepeatState()
        currentRoute = detectRoute()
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

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? =
        mediaLibrarySession

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_AUTOPLAY_BT) {
            serviceScope.launch { autoplayOnBluetooth() }
        }
        return super.onStartCommand(intent, flags, startId)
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

    /** Route changed: glide to the new output's curve. */
    private fun refreshRouteAndApply() {
        val route = detectRoute()
        if (route == currentRoute) return
        currentRoute = route
        applyEqualizer(smooth = true)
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
            val song = app.repository.getSongById(songId) ?: return@launch
            // Playback may have moved on while the lookup ran.
            if (currentSongId() != songId) return@launch
            val category = ContentCategory.fromName(song.category)
            val speed = app.settings.speedForCategory(category)
            if (player.playbackParameters.speed != speed) {
                player.setPlaybackSpeed(speed)
            }
            if (category != currentCategory) {
                currentCategory = category
                // Glide to this section's curve (override or output).
                applyEqualizer(smooth = true)
            }
        }
    }

    // ---- service-side repeat counter ----

    /** The counted track's id, or null for preview/podcast/nothing. */
    private fun currentSongId(): Long? =
        if (::player.isInitialized) {
            player.currentMediaItem?.mediaId?.toLongOrNull()
        } else {
            null
        }

    private fun repeatStateBundle(): Bundle {
        val state = repeatCounter.snapshot()
        return Bundle().apply {
            putInt(EXTRA_REPEAT_TARGET, state.target)
            putInt(EXTRA_REPEAT_COMPLETED, state.completed)
            putLong(EXTRA_REPEAT_TRACK_ID, state.trackId ?: -1L)
            putBoolean(EXTRA_REPEAT_FINISHED, state.finished)
            putString(EXTRA_REPEAT_BADGE, state.badge)
        }
    }

    /** Push the counter state to every controller (UI badge). */
    private fun publishRepeatState() {
        mediaLibrarySession?.setSessionExtras(repeatStateBundle())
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
        val item = player.currentMediaItem
        if (target != 0 && item != null && currentSongId() == null) {
            publishRepeatState()
            return
        }
        applyRepeatAction(
            repeatCounter.setTarget(target, currentSongId(), fallbackRepeatMode),
        )
    }

    override fun onDestroy() {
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
     * Default queue (Bluetooth autoplay, car Play on an empty
     * queue, playback resumption): strictly one section — the
     * saved track's section, else Songs — favourites first, saved
     * track first when it still exists. The old code queued the
     * whole mixed library here, so car Next could cross from
     * Songs into Naat/Qawwali (or the reverse).
     */
    private suspend fun buildDefaultQueue(): List<Song> =
        buildDefaultSectionQueue(
            app.repository.getAllSongsOnce(),
            app.settings.lastSongId,
        )

    /** Car connected: start the section queue by itself. */
    private suspend fun autoplayOnBluetooth() {
        if (!app.settings.bluetoothAutoplay) return
        if (player.isPlaying) return
        val queue = buildDefaultQueue()
        if (queue.isEmpty()) return
        // Saved track first when it exists; its position applies
        // only then (a deleted track's position must not seek
        // whatever now sits at index 0).
        val startPosition = if (queue.first().id == app.settings.lastSongId) {
            app.settings.lastPositionMs
        } else {
            0L
        }
        player.setMediaItems(queue.map { it.toMediaItem() }, 0, startPosition)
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
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            applyEqualizer()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            // Save the resume point whenever playback pauses or stops.
            if (!isPlaying) saveResumePoint()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            // While counting, the service owns the repeat mode: an
            // outside change (e.g. the UI re-applying its modes as a
            // new queue starts, or a car controller) must not break
            // the exact count. Repeat-one holds until the final
            // counted play, then the fallback holds.
            if (!repeatCounter.isActive) return
            if (repeatCounter.trackId == null) return
            if (currentSongId() != repeatCounter.trackId) return
            val expected = if (
                repeatCounter.target == -1 ||
                (repeatCounter.target > 1 && !repeatCounter.isFinalPlay)
            ) {
                Player.REPEAT_MODE_ONE
            } else {
                repeatCounter.fallbackRepeatMode
            }
            if (repeatMode != expected) player.repeatMode = expected
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            // Count plays from real transitions, here in the service:
            // REPEAT = a counted play wrapped, AUTO = the final play
            // ended into the queue, SEEK = manual Next/Previous
            // (app, lock screen or car), PLAYLIST_CHANGED = a new
            // queue / preview / podcast replaced the counted track.
            val newSongId = mediaItem?.mediaId?.toLongOrNull()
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
            // A podcast gets a Stop button in the notification (custom
            // layout — the default notification only has play/pause and
            // skip). Anything else clears it, so the button never
            // lingers on a local song, a preview, or an empty player.
            val id = mediaItem?.mediaId
            if (id != null && id.startsWith(PODCAST_PREFIX)) {
                mediaLibrarySession?.setCustomLayout(listOf(stopPodcastButton()))
            } else {
                mediaLibrarySession?.setCustomLayout(emptyList())
            }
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
            // A new track is a natural, bounded moment to retry an
            // effect that failed to bind earlier in this session.
            if (equalizer == null || bassBoost == null) applyEqualizer()
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                consecutiveErrors = 0
                // The audio session only becomes real once playback
                // is ready on some phones; bind/retry effects then.
                if (equalizer == null || bassBoost == null) {
                    applyEqualizer()
                }
            }
            if (playbackState == Player.STATE_ENDED) {
                // Final counted play at the end of the queue with the
                // fallback off: it completes without an AUTO advance.
                applyRepeatAction(repeatCounter.onPlaybackEnded())
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            // A file went missing or is unreadable: skip to the next song
            // instead of stopping the music mid-drive. Cap the skips so a
            // queue of bad files cannot loop forever.
            consecutiveErrors++
            if (consecutiveErrors <= MAX_CONSECUTIVE_SKIPS && player.mediaItemCount > 1) {
                // The counted track is unreadable: cancel its target
                // instead of transferring it to the next track.
                cancelRepeatOnNextTransition = repeatCounter.isActive
                player.seekToNextMediaItem()
                player.prepare()
                player.play()
            }
        }
    }

    // ---- Android Auto browse tree ----
    //
    // Root -> Songs / Naat / Qawwali (each: All + Recent +
    // Favourites, strictly that section) / one node per custom
    // library. Labels come from strings.xml so the car follows
    // the phone language (English / Urdu).
    // Song items are the same local MediaItems as the phone UI (their
    // media id is the numeric song id, so the resume logic keeps working).

    private fun browsableNode(
        id: String,
        title: String,
        subtitle: String? = null,
    ): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setSubtitle(subtitle)
                    .setIsBrowsable(true)
                    .build(),
            )
            .build()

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

    private fun rootItem(): MediaItem =
        browsableNode(ROOT_ID, getString(R.string.app_name))

    private suspend fun rootChildren(): List<MediaItem> {
        // Sections first, strictly separated; then the user's own
        // custom libraries (intentional lists — the only car
        // queues that may mix categories, because the user
        // assembled them). There is deliberately no mixed
        // "All songs" / mixed "Favourites" node any more.
        val all = app.repository.getAllSongsOnce()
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
            nodes += browsableNode(libraryNodeId(library.id), library.name)
        }
        return nodes
    }

    private suspend fun sectionChildren(
        category: ContentCategory,
    ): List<MediaItem> {
        val all = app.repository.getAllSongsOnce()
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
                app.repository.getAllSongsOnce(),
                ContentCategory.SONGS.name,
            )
        parentId == NODE_FAVOURITES ->
            favouriteSectionSongs(
                app.repository.getAllSongsOnce(),
                ContentCategory.SONGS.name,
            )
        parentId.startsWith(SECTION_ALL_PREFIX) -> {
            val category = categoryOf(parentId, SECTION_ALL_PREFIX)
            if (category == null) emptyList()
            else sectionSongs(app.repository.getAllSongsOnce(), category.name)
        }
        parentId.startsWith(SECTION_RECENT_PREFIX) -> {
            val category = categoryOf(parentId, SECTION_RECENT_PREFIX)
            if (category == null) emptyList()
            else recentSectionSongs(
                app.repository.getAllSongsOnce(), category.name,
            )
        }
        parentId.startsWith(SECTION_FAVOURITES_PREFIX) -> {
            val category = categoryOf(parentId, SECTION_FAVOURITES_PREFIX)
            if (category == null) emptyList()
            else favouriteSectionSongs(
                app.repository.getAllSongsOnce(), category.name,
            )
        }
        parentId.startsWith(LIBRARY_PREFIX) -> {
            val id = parentId.removePrefix(LIBRARY_PREFIX).toLongOrNull()
            if (id == null) emptyList()
            else app.libraryRepository.getLibrarySongsOnce(id)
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
            else -> songsOf(parentId).map { it.toMediaItem(parentId) }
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
            val id = mediaId.removePrefix(LIBRARY_PREFIX).toLongOrNull()
                ?: return null
            app.libraryRepository.getLibraryById(id)
                ?.let { browsableNode(mediaId, it.name) }
        }
        else -> mediaId.toLongOrNull()
            ?.let { app.repository.getSongById(it)?.toMediaItem() }
    }

    /**
     * Local voice/text search for the car, tagged "search".
     * [searchCarSongs] strips voice filler ("play", "chalao",
     * Urdu-script equivalents), honours a spoken section hint
     * ("play naat …" searches Naat only) and matches title/artist
     * tokens in any order, so a slightly misheard command still
     * finds the track. Results may span sections only when no
     * section was spoken; picking one still queues only its own
     * section (see resolveExternalQueue).
     */
    private suspend fun searchSongs(query: String): List<Song> =
        searchCarSongs(app.repository.getAllSongsOnce(), query)

    /**
     * Resolve a queue an external controller (Android Auto, a
     * headset app, voice search) asked for. Our own controller is
     * trusted as-is — the app already scopes its queues, and its
     * intentional playlists must survive. For anyone else:
     * - a single browsable node expands to that node's songs;
     * - a single song expands to its source list when tagged
     *   (section / section favourites / custom library), else to
     *   its own section's lazy queue — car Next then stays inside
     *   that section instead of repeating one track;
     * - a multi-track list is scoped to the start track's section
     *   unless tagged as a custom library, so a mixed list (old
     *   cached All node, search results) can never cross sections
     *   on Next/Previous. If the car strips the source tag, the
     *   strict section scope is the fallback.
     * Returns the queue and its start index.
     */
    private suspend fun resolveExternalQueue(
        mediaItems: List<MediaItem>,
        startIndex: Int,
    ): Pair<List<Song>, Int> {
        val all = app.repository.getAllSongsOnce()
        val byId = all.associateBy { it.id }
        val resolved = mediaItems.mapNotNull { item ->
            item.mediaId.toLongOrNull()?.let { byId[it] }
        }
        val source = mediaItems.firstNotNullOfOrNull { item ->
            item.mediaMetadata.extras?.getString(EXTRA_QUEUE_SOURCE)
        }
        val intentional = source?.startsWith(LIBRARY_PREFIX) == true
        if (resolved.size == 1 && mediaItems.size == 1) {
            val song = resolved.first()
            val sourceSongs = source?.let { songsOf(it) }.orEmpty()
            val queue = when {
                sourceSongs.any { it.id == song.id } ->
                    buildIntentionalListQueue(
                        sourceSongs, startSong = song, shuffle = false,
                    )
                else -> buildLazyQueue(all, startSong = song)
            }
            return queue to 0
        }
        if (resolved.isEmpty()) {
            // A browsable node sent as a single item, or nothing
            // resolvable: expand the node, else stay empty.
            val nodeSongs = mediaItems.firstOrNull()
                ?.let { songsOf(it.mediaId) }.orEmpty()
            return nodeSongs to 0
        }
        val scoped = scopeExternalQueue(resolved, startIndex, intentional)
        val startSong = resolved.getOrNull(startIndex)
        val newStart = scoped.indexOfFirst { it.id == startSong?.id }
            .takeIf { it >= 0 } ?: 0
        return scoped to newStart
    }

    @OptIn(UnstableApi::class)
    private inner class LibrarySessionCallback : MediaLibrarySession.Callback {
        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            if (customCommand.customAction == COMMAND_APPLY_EQ) {
                // The user just changed a setting: always retry a
                // previously failed bind.
                applyEqualizer(explicitRetry = true, smooth = true)
                return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
            }
            if (customCommand.customAction == COMMAND_SET_REPEAT_TARGET) {
                setRepeatTarget(
                    args.getInt(ARG_REPEAT_TARGET, 0),
                    args.getInt(
                        ARG_REPEAT_FALLBACK, Player.REPEAT_MODE_ALL,
                    ),
                )
                return Futures.immediateFuture(
                    SessionResult(
                        SessionResult.RESULT_SUCCESS, repeatStateBundle(),
                    ),
                )
            }
            if (customCommand.customAction == COMMAND_SET_REPEAT_FALLBACK) {
                applyRepeatAction(
                    repeatCounter.updateFallback(
                        args.getInt(
                            ARG_REPEAT_FALLBACK, Player.REPEAT_MODE_ALL,
                        ),
                    ),
                )
                return Futures.immediateFuture(
                    SessionResult(
                        SessionResult.RESULT_SUCCESS, repeatStateBundle(),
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
                        SessionResult.RESULT_SUCCESS, repeatStateBundle(),
                    ),
                )
            }
            if (customCommand.customAction == COMMAND_STOP_PODCAST) {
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
                // Saved track first when it exists; a deleted
                // track's position must not seek index 0.
                val position =
                    if (queue.firstOrNull()?.id == app.settings.lastSongId) {
                        app.settings.lastPositionMs
                    } else {
                        0L
                    }
                future.set(
                    MediaSession.MediaItemsWithStartPosition(
                        queue.map { it.toMediaItem() },
                        0,
                        position,
                    ),
                )
            }
            return future
        }

        /**
         * External add-to-queue: never insert another section into
         * a one-section playing queue. Our own controller already
         * guards this and is passed through untouched.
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
                val currentCategories = (0 until player.mediaItemCount)
                    .mapNotNull { index ->
                        player.getMediaItemAt(index).mediaId
                            .toLongOrNull()?.let { byId[it]?.category }
                    }
                    .toSet()
                val kept = mediaItems.filter { item ->
                    val song = item.mediaId.toLongOrNull()
                        ?.let { byId[it] } ?: return@filter false
                    currentCategories.isEmpty() ||
                        currentCategories.size > 1 ||
                        song.category in currentCategories
                }.mapNotNull { item ->
                    item.mediaId.toLongOrNull()?.let { byId[it] }
                        ?.toMediaItem()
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
                val (queue, newStart) =
                    resolveExternalQueue(mediaItems, startIndex)
                future.set(
                    MediaSession.MediaItemsWithStartPosition(
                        queue.map { it.toMediaItem() },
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
                // Results may span sections (the user asked by
                // name); picking one queues only its section via
                // onSetMediaItems, so playback never mixes.
                val all = searchSongs(query)
                    .map { it.toMediaItem(SEARCH_SOURCE) }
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
                    else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE),
                )
            }
            return future
        }
    }

    companion object {
        const val ACTION_AUTOPLAY_BT = "com.offerpk.musicdownloader.ACTION_AUTOPLAY_BT"
        private const val MAX_CONSECUTIVE_SKIPS = 3

        /** Custom command the notification's Stop button sends. */
        const val COMMAND_STOP_PODCAST = "com.offerpk.musicdownloader.STOP_PODCAST"
        const val COMMAND_APPLY_EQ = "com.offerpk.musicdownloader.APPLY_EQ"

        /** Delay between EQ ramp steps on a route/category change. */
        private const val EQ_RAMP_STEP_MS = 40L

        // Output device types counted as Bluetooth/car and wired
        // for automatic EQ. BLE/hearing-aid constants are inlined
        // ints, so naming them is safe on older Android too.
        private val BLUETOOTH_OUTPUT_TYPES = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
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

        /** Media id prefix for podcast items (see MediaItemMapper). */
        private const val PODCAST_PREFIX = "podcast:"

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
