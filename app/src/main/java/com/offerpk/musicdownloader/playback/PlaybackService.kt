package com.offerpk.musicdownloader.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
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
import com.offerpk.musicdownloader.R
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
 *
 * Android Auto: this is a MediaLibraryService, so the car shows the
 * library itself (All songs / Favourites / one node per custom library)
 * and plays from it. The browse tree serves the same local songs the
 * phone UI plays — playback stays fully offline, nothing is streamed.
 * No car or emulator is available here, so this is verified by a
 * successful build + code review; the real-car check is the user's.
 */
class PlaybackService : MediaLibraryService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var player: ExoPlayer
    private var mediaLibrarySession: MediaLibrarySession? = null
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var eqSessionId: Int = 0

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
        applyEqualizer()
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
     * session. Rebinds when the session changes; hardware without
     * effects simply leaves them off (never a crash).
     */
    private fun applyEqualizer() {
        try {
            val sessionId = player.audioSessionId
            if (sessionId == 0) return
            if (sessionId != eqSessionId) {
                equalizer?.release(); bassBoost?.release()
                equalizer = Equalizer(0, sessionId)
                bassBoost = BassBoost(0, sessionId)
                eqSessionId = sessionId
            }
            val settings = app.settings
            val eq = equalizer ?: return
            eq.enabled = settings.eqEnabled
            if (settings.eqEnabled) {
                val levels = EqualizerPresets.levelsFor(
                    settings.eqPreset, settings.eqCustomBands,
                )
                val range = eq.bandLevelRange
                for (band in 0 until minOf(eq.numberOfBands.toInt(), levels.size)) {
                    eq.setBandLevel(
                        band.toShort(),
                        levels[band].coerceIn(range[0].toInt(), range[1].toInt())
                            .toShort(),
                    )
                }
            }
            bassBoost?.let { bass ->
                bass.enabled = settings.eqEnabled && settings.bassBoost > 0
                if (bass.enabled && bass.strengthSupported) {
                    bass.setStrength(settings.bassBoost.toShort())
                }
            }
        } catch (_: Exception) {
            // No hardware effects on this phone: playback continues plain.
            equalizer = null; bassBoost = null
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
        runCatching { equalizer?.release(); bassBoost?.release() }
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

    private suspend fun buildDefaultQueue() =
        buildLazyQueue(app.repository.getAllSongsOnce())

    /** Car connected: start the lazy queue by itself (favourites first). */
    private suspend fun autoplayOnBluetooth() {
        if (!app.settings.bluetoothAutoplay) return
        if (player.isPlaying) return
        val queue = buildDefaultQueue()
        if (queue.isEmpty()) return
        val lastId = app.settings.lastSongId
        val foundIndex = queue.indexOfFirst { it.id == lastId }
        // Saved song deleted since: start index 0 from the beginning.
        // (Checking the fallback index would always pass — it is 0,
        // never negative — and would seek the wrong song.)
        val startIndex = if (foundIndex >= 0) foundIndex else 0
        val startPosition =
            if (foundIndex >= 0) app.settings.lastPositionMs else 0L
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
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) consecutiveErrors = 0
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
    // Root -> All songs / Favourites / one node per custom library.
    // Song items are the same local MediaItems as the phone UI (their
    // media id is the numeric song id, so the resume logic keeps working).

    private fun browsableNode(id: String, title: String): MediaItem =
        MediaItem.Builder()
            .setMediaId(id)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(title)
                    .setIsBrowsable(true)
                    .build(),
            )
            .build()

    private fun rootItem(): MediaItem =
        browsableNode(ROOT_ID, getString(R.string.app_name))

    private suspend fun rootChildren(): List<MediaItem> {
        val nodes = mutableListOf(
            browsableNode(NODE_ALL, getString(R.string.library_all)),
            browsableNode(NODE_FAVOURITES, getString(R.string.library_favourites)),
        )
        app.libraryRepository.getLibrariesOnce().forEach { library ->
            nodes += browsableNode(libraryNodeId(library.id), library.name)
        }
        return nodes
    }

    private suspend fun childrenOf(parentId: String): List<MediaItem> =
        when {
            parentId == ROOT_ID -> rootChildren()
            parentId == NODE_ALL ->
                app.repository.getAllSongsOnce().map { it.toMediaItem() }
            parentId == NODE_FAVOURITES ->
                app.repository.getAllSongsOnce()
                    .filter { it.isFavourite }.map { it.toMediaItem() }
            parentId.startsWith(LIBRARY_PREFIX) -> {
                val id = parentId.removePrefix(LIBRARY_PREFIX).toLongOrNull()
                if (id == null) emptyList()
                else app.libraryRepository.getLibrarySongsOnce(id).map { it.toMediaItem() }
            }
            else -> emptyList()
        }

    private suspend fun itemById(mediaId: String): MediaItem? =
        when {
            mediaId == ROOT_ID -> rootItem()
            mediaId == NODE_ALL ->
                browsableNode(NODE_ALL, getString(R.string.library_all))
            mediaId == NODE_FAVOURITES ->
                browsableNode(NODE_FAVOURITES, getString(R.string.library_favourites))
            mediaId.startsWith(LIBRARY_PREFIX) -> {
                val id = mediaId.removePrefix(LIBRARY_PREFIX).toLongOrNull()
                    ?: return null
                app.libraryRepository.getLibraryById(id)
                    ?.let { browsableNode(mediaId, it.name) }
            }
            else -> mediaId.toLongOrNull()
                ?.let { app.repository.getSongById(it)?.toMediaItem() }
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
                applyEqualizer()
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
                val foundIndex = queue.indexOfFirst { it.id == lastId }
                // Saved song deleted since: resume at index 0 from the
                // beginning, not at the deleted song's old position.
                val index = if (foundIndex >= 0) foundIndex else 0
                val position =
                    if (foundIndex >= 0) app.settings.lastPositionMs else 0L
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
                val from = (page.toLong() * pageSize.toLong())
                    .coerceAtMost(all.size.toLong()).toInt()
                val to = (from + pageSize).coerceAtMost(all.size)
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
        private const val NODE_ALL = "all"
        private const val NODE_FAVOURITES = "favourites"
        private const val LIBRARY_PREFIX = "library:"
        private fun libraryNodeId(libraryId: Long) = "$LIBRARY_PREFIX$libraryId"
    }
}
