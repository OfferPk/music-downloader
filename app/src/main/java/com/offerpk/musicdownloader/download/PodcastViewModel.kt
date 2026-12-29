package com.offerpk.musicdownloader.download

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.PlaybackException
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.playback.PreviewTrack
import com.offerpk.musicdownloader.playback.StreamKind
import com.offerpk.musicdownloader.playback.StreamRecoveryPolicy
import com.offerpk.musicdownloader.playback.StreamRecoveryTracker
import com.offerpk.musicdownloader.search.SearchEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import kotlinx.coroutines.launch

sealed interface PodcastState {
    data object Idle : PodcastState
    data class Resolving(val url: String) : PodcastState
    data class Playing(val track: PreviewTrack) : PodcastState
    /**
     * Short plain-language [message] for the user; the raw yt-dlp log
     * (if any) rides in [details] and is shown only behind a
     * "Details" toggle — never dumped as the main message.
     */
    data class Error(val message: String, val details: String? = null) : PodcastState
}

/** A resolved podcast, waiting for MainActivity to hand it to the player. */
data class PodcastPlayRequest(val track: PreviewTrack, val startPositionMs: Long)

/**
 * The last podcast the user was listening to, saved on the phone
 * (SharedPreferences, written by PodcastScreen) so reopening the
 * tab can offer to resume where they left off. Only the link,
 * title, position and speed are kept — never any audio.
 */
data class SavedPodcast(
    val url: String,
    val title: String,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float,
) {
    /**
     * Worth offering a resume for: far enough in that starting
     * over would lose something, and not so close to the end that
     * it is effectively finished.
     */
    fun isResumable(): Boolean =
        url.isNotBlank() &&
            positionMs >= RESUME_MIN_POSITION_MS &&
            (durationMs <= 0 || positionMs < durationMs - RESUME_END_MARGIN_MS)

    companion object {
        /** Speeds offered on the podcast tab. */
        val SPEEDS = listOf(0.75f, 1f, 1.25f, 1.5f, 2f)

        /** Below this, a resume offer is pointless — just start over. */
        const val RESUME_MIN_POSITION_MS = 10_000L

        /** This close to the end counts as finished. */
        const val RESUME_END_MARGIN_MS = 10_000L
    }
}

/**
 * The single saved-podcast slot's storage (v4.41):
 * one owner for the prefs name/keys, shared by the
 * podcast screen and the playback service's periodic
 * save, so the two can never drift onto different
 * keys. Only link, title, position, duration and
 * speed — never audio, never a stream URL.
 */
object SavedPodcastStore {

    const val PREFS = "podcast-resume"
    private const val KEY_URL = "url"
    private const val KEY_TITLE = "title"
    private const val KEY_POSITION_MS = "position_ms"
    private const val KEY_DURATION_MS = "duration_ms"
    const val KEY_SPEED = "speed"

    fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun read(prefs: android.content.SharedPreferences):
        SavedPodcast? {
        val url = prefs.getString(KEY_URL, null)
            ?.takeIf { it.isNotBlank() } ?: return null
        return SavedPodcast(
            url = url,
            title = prefs.getString(KEY_TITLE, "") ?: "",
            positionMs = prefs.getLong(KEY_POSITION_MS, 0L),
            durationMs = prefs.getLong(KEY_DURATION_MS, 0L),
            // A corrupt/old saved speed snaps to a chip.
            speed = StreamRecoveryPolicy.sanitizeSpeed(
                prefs.getFloat(KEY_SPEED, 1f), SavedPodcast.SPEEDS,
            ),
        )
    }

    fun write(
        prefs: android.content.SharedPreferences,
        saved: SavedPodcast,
    ) {
        prefs.edit()
            .putString(KEY_URL, saved.url)
            .putString(KEY_TITLE, saved.title)
            .putLong(KEY_POSITION_MS, saved.positionMs)
            .putLong(KEY_DURATION_MS, saved.durationMs)
            .putFloat(KEY_SPEED, saved.speed)
            .apply()
    }

    fun clear(prefs: android.content.SharedPreferences) {
        // Speed survives start-over (v4.03); only the
        // resume point goes.
        prefs.edit()
            .remove(KEY_URL).remove(KEY_TITLE)
            .remove(KEY_POSITION_MS).remove(KEY_DURATION_MS)
            .apply()
    }
}

/**
 * Podcast: stream a YouTube video's audio in the background, without
 * downloading anything. The user pastes a link, the stream URL is
 * resolved on the device with yt-dlp (the same downloader the rest of
 * the app uses), and the audio plays through the existing foreground
 * playback service — it keeps playing with the screen off, in the
 * background, and across tab switches, until the user stops it.
 *
 * Stream URLs expire after a few hours (YouTube time-limits them), so
 * a long podcast can die mid-play with an HTTP 403 — possibly more
 * than once in one sitting. Each expiry incident is re-resolved and
 * playback resumes where it stopped (see StreamRecoveryTracker: a
 * new recovery needs real progress or time since the last, so a
 * dead stream can never spin a retry loop); anything else fails
 * with a plain error and a Play button — never a silent stop.
 *
 * A new link while one plays stops the old stream and starts the new
 * one (the player holds one item; handing it a new track replaces
 * the old one). Nothing is ever added to the Library and no episode
 * ever enters a Songs/Naat/Qawwali queue.
 *
 * Episode manager (v2.61, foreground downloads v2.62): episodes
 * the user adds are kept in [episodes] with per-episode resume
 * position and played/unplayed state. Downloading is explicit and
 * runs in [PodcastDownloadManager]'s app-scoped one-at-a-time
 * podcast queue (separate from the song download queue) under the
 * foreground download service, so it keeps progressing in the
 * background; it respects Download-only-on-Wi-Fi and saves only
 * into the podcast-only folder — never the library. This
 * ViewModel only delegates episode work to the manager, so
 * clearing it can never stop a download. A downloaded episode
 * plays from its local file; anything else streams as before.
 */
class PodcastViewModel(
    private val context: Context,
    private val searchEngine: SearchEngine,
    private val downloadEngine: DownloadEngine,
) : ViewModel() {
    private val _state = MutableStateFlow<PodcastState>(PodcastState.Idle)
    val state: StateFlow<PodcastState> = _state.asStateFlow()

    private val _playRequest = MutableStateFlow<PodcastPlayRequest?>(null)
    val playRequest: StateFlow<PodcastPlayRequest?> = _playRequest.asStateFlow()

    /** Engine readiness lives on the YouTube engine — YoutubeDL.init runs once. */
    val engineReady: StateFlow<Boolean> = downloadEngine.engineReady
    val ytdlpVersion: StateFlow<String?> = downloadEngine.ytdlpVersion

    private var resolveJob: Job? = null
    private var currentVideoId: String? = null
    private var currentTrack: PreviewTrack? = null

    // ---- Episode manager: owned by PodcastDownloadManager ----
    // (app-scoped, foreground-service backed since v2.62; this
    // ViewModel is a thin delegate so the queue outlives the UI.)

    init {
        PodcastDownloadManager.init(context, downloadEngine)
    }

    val episodes: StateFlow<List<PodcastEpisode>> =
        PodcastDownloadManager.episodes

    val episodeError: StateFlow<String?> =
        PodcastDownloadManager.episodeError

    fun clearEpisodeError() =
        PodcastDownloadManager.clearEpisodeError()

    fun addEpisode(rawUrl: String): String? =
        PodcastDownloadManager.addEpisode(rawUrl)

    fun addAndDownloadEpisode(rawUrl: String) =
        PodcastDownloadManager.addAndDownloadEpisode(rawUrl)

    fun queueEpisodeDownload(id: String) =
        PodcastDownloadManager.queueEpisodeDownload(id)

    /** True while the podcast scheduler window is closed. */
    fun scheduleBlockedNow(): Boolean =
        downloadEngine.scheduleStatus(ScheduleKind.PODCAST)
            .decision == ScheduleDecision.WAIT

    /** Why the podcast scheduler holds work (v4.24). */
    fun scheduleReasonNow(): ScheduleWaitReason? =
        downloadEngine.scheduleStatus(ScheduleKind.PODCAST)
            .reason

    /** Manual override: start this episode despite the scheduler. */
    fun downloadEpisodeNowAnyway(id: String) =
        PodcastDownloadManager.queueEpisodeDownload(
            id, manualOverride = true,
        )

    fun refreshEpisodeQueue() =
        PodcastDownloadManager.refreshEpisodeQueue()

    fun cancelEpisodeDownload(id: String) =
        PodcastDownloadManager.cancelEpisodeDownload(id)

    fun deleteDownloadedEpisode(id: String, confirmed: Boolean) =
        PodcastDownloadManager.deleteDownloadedEpisode(id, confirmed)

    fun setEpisodePlayed(id: String, played: Boolean) =
        PodcastDownloadManager.setEpisodePlayed(id, played)

    // ---- Subscriptions (v2.84): PodcastSubscriptionManager ----

    init {
        PodcastSubscriptionManager.init(context, searchEngine, downloadEngine)
    }

    val subscriptions: StateFlow<List<PodcastSubscription>> =
        PodcastSubscriptionManager.subscriptions

    val subscriptionChecking: StateFlow<Boolean> =
        PodcastSubscriptionManager.checking

    val subscriptionCheckProgress:
        StateFlow<PodcastSubscriptionManager.CheckProgress?> =
        PodcastSubscriptionManager.checkProgress

    /**
     * False when the pasted link is not a channel/playlist.
     * A good link checks only itself at once (baseline seed),
     * never every other subscription again.
     */
    fun subscribe(
        rawUrl: String,
    ): PodcastSubscribeOutcome {
        val outcome = PodcastSubscriptionManager
            .subscribeOutcome(rawUrl)
        if (outcome == PodcastSubscribeOutcome.ADDED ||
            outcome ==
            PodcastSubscribeOutcome.ALREADY_SUBSCRIBED
        ) {
            PodcastSubscriptionPlanner
                .normalizeSubscriptionUrl(rawUrl)
                ?.let { checkSubscriptionNow(it) }
        }
        return outcome
    }

    fun unsubscribe(url: String) =
        PodcastSubscriptionManager.unsubscribe(url)

    fun setSubscriptionAutoDownload(url: String, enabled: Boolean) =
        PodcastSubscriptionManager.setAutoDownload(url, enabled)

    fun setSubscriptionAutoWifiOnly(url: String, enabled: Boolean) =
        PodcastSubscriptionManager.setAutoWifiOnly(url, enabled)

    /**
     * Backlog prefetch trigger (v4.37): the toggle
     * turning on asks at once; the manager re-reads
     * the opt-in setting and every gate decides.
     */
    fun runBacklogPrefetch() =
        PodcastSubscriptionManager.runBacklogPrefetch()

    /** Manual check now (background checks run ~every 12 hours). */
    fun checkSubscriptionsNow() {
        viewModelScope.launch {
            PodcastSubscriptionManager.checkNow()
        }
    }

    /** Check exactly one subscription from its own card. */
    fun checkSubscriptionNow(url: String) {
        viewModelScope.launch {
            PodcastSubscriptionManager.checkOneNow(url)
        }
    }

    /** Played cleanup: only ever after explicit confirmation. */
    fun cleanupPlayedEpisodes(confirmed: Boolean): Int =
        PodcastSubscriptionManager.cleanupPlayed(confirmed)

    fun updateEpisodePosition(
        id: String,
        positionMs: Long,
        durationMs: Long,
        force: Boolean = false,
    ) = PodcastDownloadManager.updateEpisodePosition(
        id, positionMs, durationMs, force,
    )

    /**
     * Play an episode from its resume point: the downloaded file
     * when there is one (offline), otherwise the usual stream.
     * Either way it is a single podcast item — never a library
     * queue, so Songs/Naat/Qawwali stay untouched.
     */
    fun playEpisode(episode: PodcastEpisode) {
        val resumeMs = PodcastEpisodePlanner.resumePositionMs(episode)
        val file = episode.fileName
            ?.takeIf {
                episode.status == PodcastDownloadStatus.DOWNLOADED &&
                    PodcastEpisodePlanner.isSafePodcastFileName(it)
            }
            ?.let { File(downloadEngine.podcastDir, it) }
            ?.takeIf { it.isFile }
        if (file == null) {
            play(episode.url, resumeMs)
            return
        }
        resolveJob?.cancel()
        currentVideoId = episode.id
        val track = PreviewTrack(
            videoId = episode.id,
            title = episode.title.ifBlank { episode.id },
            artist = episode.show,
            thumbnailUrl = null,
            durationSec = episode.durationMs / 1000L,
            streamUrl = Uri.fromFile(file).toString(),
        )
        currentTrack = track
        recovery.reset()
        _state.value = PodcastState.Playing(track)
        _playRequest.value = PodcastPlayRequest(track, resumeMs)
    }

    /** Expired-URL recoveries for the current stream, once per incident. */
    private val recovery = StreamRecoveryTracker()

    /**
     * Resolve the link and ask the player to stream it.
     * [startPositionMs] resumes a saved podcast where the user
     * left off; 0 starts from the beginning.
     */
    fun play(rawUrl: String, startPositionMs: Long = 0L) {
        val url = rawUrl.trim()
        val videoId = extractYouTubeVideoId(url)
        if (videoId == null) {
            _state.value = PodcastState.Error(
context.getString(R.string.err_not_youtube_podcast_link),
            )
            return
        }
        if (!downloadEngine.engineReady.value) {
            _state.value = PodcastState.Error(
                downloadEngine.engineNotReadyMessage(),
            )
            return
        }
        resolveJob?.cancel()
        currentVideoId = videoId
        currentTrack = null
        recovery.reset()
        _state.value = PodcastState.Resolving(url)
        resolveJob = viewModelScope.launch {
            searchEngine.resolveTrack(videoId)
                .onSuccess { track ->
                    currentTrack = track
                    PodcastDownloadManager.upsertResolved(
                        PodcastEpisode(
                            id = track.videoId,
                            url = track.watchUrl,
                            title = track.title,
                            show = track.artist,
                            durationMs = track.durationSec * 1000L,
                            addedAtMs = System.currentTimeMillis(),
                        ),
                    )
                    _state.value = PodcastState.Playing(track)
                    _playRequest.value = PodcastPlayRequest(
                        track,
                        StreamRecoveryPolicy.clampSeek(
                            startPositionMs,
                            track.durationSec * 1000L,
                        ),
                    )
                }
                .onFailure { error ->
                    _state.value = PodcastState.Error(
                        message = friendlyError(error),
                        details = SecretScrub.scrub(error.message ?: "")
                            .take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
        }
    }

    fun clearPlayRequest() {
        _playRequest.value = null
    }

    /**
     * The player reported an error while a podcast was playing.
     * [positionMs] is where playback stopped. Only an expired /
     * invalid stream URL is retried, once per incident — any other
     * error (no internet, a removed video) fails plainly instead of
     * looping or silently pretending to still play. Called from
     * MainActivity, which watches the player's error flow.
     */
    fun onPlayerError(error: PlaybackException, positionMs: Long) {
        val track = currentTrack ?: return
        if (_state.value !is PodcastState.Playing) return
        // Any player error ends the "Playing" claim: recover an
        // expired URL, otherwise say plainly what happened. (Before,
        // a non-403 error returned silently and the tab kept showing
        // a playing podcast that had actually stopped.)
        if (!recovery.shouldRetry(
                error.errorCode, positionMs, System.currentTimeMillis(),
            )
        ) {
            _state.value = PodcastState.Error(
                StreamRecoveryPolicy.errorMessage(
                    error.errorCode, StreamKind.PODCAST,
                ).resolve(context),
            )
            return
        }
        val videoId = currentVideoId ?: return
        val resumeMs = StreamRecoveryPolicy.clampSeek(
            positionMs, track.durationSec * 1000L,
        )
        _state.value = PodcastState.Resolving(track.watchUrl)
        resolveJob?.cancel()
        resolveJob = viewModelScope.launch {
            searchEngine.resolveTrack(videoId)
                .onSuccess { newTrack ->
                    currentTrack = newTrack
                    _state.value = PodcastState.Playing(newTrack)
                    _playRequest.value = PodcastPlayRequest(
                        newTrack,
                        StreamRecoveryPolicy.clampSeek(
                            resumeMs, newTrack.durationSec * 1000L,
                        ),
                    )
                }
                .onFailure { err ->
                    _state.value = PodcastState.Error(
                        message = friendlyError(err),
                        details = SecretScrub.scrub(err.message ?: "")
                            .take(DETAILS_MAX_CHARS).takeIf { it.isNotBlank() },
                    )
                }
        }
    }

    /**
     * The stream stopped outside the app (Stop from the notification,
     * or the service going away) while this screen still thought it
     * was playing. Back to idle — the saved link + position stay, so
     * the tab can offer to resume instead of starting over.
     */
    fun onStoppedExternally() {
        resolveJob?.cancel()
        currentVideoId = null
        currentTrack = null
        recovery.reset()
        _state.value = PodcastState.Idle
    }

    /** Stop: back to idle. The saved resume point stays for next time. */
    fun clear() {
        resolveJob?.cancel()
        currentVideoId = null
        currentTrack = null
        recovery.reset()
        _playRequest.value = null
        _state.value = PodcastState.Idle
    }

    fun clearError() {
        if (_state.value is PodcastState.Error) _state.value = PodcastState.Idle
    }

    private fun friendlyError(error: Throwable): String {
        val raw = error.message ?: ""
        val lower = raw.lowercase()
        return context.getString(
            when {
                "age" in lower && ("confirm" in lower || "sign in" in lower) ->
                    R.string.err_age_restricted_play
                "private video" in lower -> R.string.err_video_private
                "video unavailable" in lower -> R.string.err_video_unavailable
                SearchEngine.NO_AUDIO_STREAM in lower ||
                    "no audio stream found" in lower ->
                    R.string.err_no_audio_stream_video
                "403" in raw || "410" in raw -> R.string.err_stream_link_expired
                "timed out" in lower || "timeout" in lower ->
                    R.string.err_timed_out_try_again
                "unknownhost" in lower || "unable to resolve host" in lower ||
                    "network is unreachable" in lower ->
                    R.string.err_no_internet_try_again
                "429" in raw -> R.string.err_yt_rate_limit
                "unable to download" in lower -> R.string.err_could_not_play_video
                raw.isBlank() -> R.string.err_could_not_play_video
                // Generic failure: one short line in the user's own
                // words. The raw yt-dlp log rides in Error.details,
                // behind a "Details" toggle — never as the message.
                else -> R.string.err_play_generic
            },
        )
    }

    companion object {
        /** Raw-log cap for Error.details (the "Details" view). */
        private const val DETAILS_MAX_CHARS = 1000
    }
}
