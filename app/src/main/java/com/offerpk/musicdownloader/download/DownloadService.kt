package com.offerpk.musicdownloader.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.offerpk.musicdownloader.MainActivity
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.EXTRA_OPEN_DESTINATION
import com.offerpk.musicdownloader.data.NotificationDestination
import com.offerpk.musicdownloader.data.NotificationDestinationPolicy
import com.offerpk.musicdownloader.update.UpdateViewModel
import com.offerpk.musicdownloader.update.UpdaterLaneStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Keeps the app process alive while a download queue has work, so a
 * download survives leaving the app or swiping it away from recents
 * (before this, downloads lived only in the process and died with
 * it). One service watches both queues — [DownloadQueue] for
 * Songs / Naat / Qawwali and [PodcastDownloadManager] for podcast
 * episodes (v2.62) — and stops only when both are idle, so neither
 * queue can pull the foreground protection out from under the
 * other. The queues stay isolated: the notification carries a
 * separate Cancel action per queue, and cancelling podcasts never
 * touches a song download (or the reverse). Each Cancel stops
 * only the download running right now (v4.37) — queued and
 * retry-waiting jobs survive and start in their turn; the old
 * buttons cancelled the whole queue behind the running song.
 * When the song queue drains while the app is not in the
 * foreground, one coalesced summary notification reports the
 * session's done/failed counts (never after a cancel-everything
 * drain — see [DownloadSummaryPolicy]).
 *
 * Third lane (v4.38): the in-app updater transfer rides
 * this same service through [UpdateViewModel.laneStatus]
 * instead of living only in viewModelScope, where a
 * process kill stopped it. No separate service, no
 * WakeLock: the lane adds a notification line and a
 * generation-safe Cancel (stopping parks the kept .part
 * bytes, deletes nothing), and the service stops only
 * when songs, podcasts AND the updater are all idle.
 * The lane is only ever started from the foreground;
 * a background refusal parks the transfer in the
 * ViewModel, so this service never has to guess.
 *
 * Lifecycle (v4.39): stopping rechecks the current
 * lane flows and uses stopSelf(latestStartId), so a
 * stale idle emission or an older start can never
 * pull protection from a lane that just woke; the
 * updater lane re-arms this service on foreground
 * return like the queues; onTimeout consumes the
 * session summary and posts a paused note without
 * killing any transfer.
 *
 * Notification channel: the existing "downloads" (Download
 * Progress) channel is deliberately reused for podcast episodes
 * instead of adding a second channel. Audit (v2.62): it is the
 * same user-visible purpose (download progress, IMPORTANCE_LOW, no
 * sound), one foreground service can only post one foreground
 * notification anyway — two channels would still collapse into
 * this single notification — and it is already separate from the
 * Media Playback channel, so silencing download progress never
 * silences playback controls. A user who wants no download
 * notification turns this one channel off and both queues obey.
 *
 * Type dataSync: this is a user-started download of media files,
 * which is what dataSync is for. Android 14+ requires the matching
 * FOREGROUND_SERVICE_DATA_SYNC permission and the type in the
 * manifest; both are declared. The service is only ever started
 * from the foreground (a tap or a share), which Android 12+
 * requires. On Android 15 dataSync services get a 6-hour budget per
 * day — far longer than any download here. An episode only waiting
 * for Wi-Fi does not keep this service running (see
 * [PodcastForegroundPolicy]).
 *
 * The notification itself does not need POST_NOTIFICATIONS to keep
 * the service foreground; that permission (asked for on first use)
 * is what makes it visible in the drawer on Android 13+.
 */
/** Notification Cancel truth (v4.40): a Cancel
 *  action shows only for a lane with a download
 *  actually running — queued/retry-waiting songs
 *  and a queued-only podcast had a Cancel that
 *  did nothing. */
object NotificationCancelPolicy {
    fun songCancelShown(
        shownKind: DownloadQueue.ShownKind?,
    ): Boolean =
        shownKind == DownloadQueue.ShownKind.ACTIVE

    fun podcastCancelShown(activeId: String?): Boolean =
        activeId != null

    fun updaterCancelShown(hasLane: Boolean): Boolean =
        hasLane

    /**
     * Song cancel identity from the notification
     * intent (v4.43, Core 4): owner + pair +
     * generation the notification was posted for.
     * Missing/blank parts or generation 0 (a stale
     * pre-identity notification) yield null — the tap
     * is a no-op, never a cancel of whatever runs now.
     */
    fun songIdentity(
        owner: String?,
        url: String?,
        categoryName: String?,
        options: String?,
        generation: Long,
    ): DownloadQueue.ActiveIdentity? {
        if (owner.isNullOrBlank() || url.isNullOrBlank() ||
            generation <= 0L
        ) {
            return null
        }
        return DownloadQueue.ActiveIdentity(
            owner = owner,
            url = url,
            category = com.offerpk.musicdownloader.data
                .ContentCategory.entries
                .firstOrNull { it.name == categoryName },
            options = options,
            generation = generation,
        )
    }

    /**
     * Podcast cancel identity (v4.43): only the exact
     * episode the notification named, and only while
     * it is still the active one.
     */
    fun podcastCancelApplies(
        namedEpisodeId: String?,
        activeEpisodeId: String?,
    ): Boolean = !namedEpisodeId.isNullOrBlank() &&
        namedEpisodeId == activeEpisodeId
}

class DownloadService : Service() {

    // App language (v4.48 Core 7): a service gets its own
    // base context, so the Application wrap never reached
    // here — the download notification, its channels and
    // its Cancel actions spoke the phone language while
    // the app spoke the language the user chose. Wrap
    // exactly like MainActivity; Phone returns the base
    // untouched. Language wrap only — no download logic
    // changes.
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(
            com.offerpk.musicdownloader.data
                .AppLanguageContext.wrap(newBase),
        )
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observing = false
    private var lastNotificationKey: String? = null
    // Song queue was busy at the last emission (v4.37):
    // the busy -> idle edge is the drain the summary
    // reports. Starts false so a podcast-only service
    // start never summarises a session it did not see.
    private var songsWereActive = false
    // Latest start id (v4.39): stopSelf(startId) so
    // a stop decided for an older start can never
    // kill a service a newer start just re-armed.
    private var latestStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notif_downloads_channel),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.notif_download_progress)
        }
        val manager =
            getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(channel)
        // Completion summary (v4.37): its own channel at
        // default importance so finishing while the app
        // is away is noticeable, and silencing summaries
        // never silences download progress (or reverse).
        manager.createNotificationChannel(
            NotificationChannel(
                SUMMARY_CHANNEL_ID,
                getString(R.string.notif_summary_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description =
                    getString(R.string.notif_summary_channel_desc)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_CANCEL -> {
                // Exact job only (v4.43, Core 4): the
                // notification names owner + pair +
                // generation; a stale tap after the
                // next job started is a no-op. Queued
                // and retry-waiting songs survive.
                NotificationCancelPolicy.songIdentity(
                    owner = intent.getStringExtra(
                        EXTRA_CANCEL_OWNER,
                    ),
                    url = intent.getStringExtra(
                        EXTRA_CANCEL_URL,
                    ),
                    categoryName = intent.getStringExtra(
                        EXTRA_CANCEL_CATEGORY,
                    ),
                    options = intent.getStringExtra(
                        EXTRA_CANCEL_OPTIONS,
                    ),
                    generation = intent.getLongExtra(
                        EXTRA_CANCEL_GENERATION, 0L,
                    ),
                )?.let { identity ->
                    DownloadQueue.cancelActiveExact(identity)
                }
                refreshForeground()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_UPDATE -> {
                // Generation-safe (v4.38): only the exact
                // transfer this notification was posted
                // for can be cancelled by it.
                UpdateViewModel.requestLaneCancel(
                    intent.getIntExtra(EXTRA_UPDATE_GENERATION, -1),
                )
                refreshForeground()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_PODCAST -> {
                // Exact episode only (v4.43): the
                // notification names the episode id;
                // a stale tap never cancels the next
                // episode. Queued episodes survive.
                val namedId = intent.getStringExtra(
                    EXTRA_CANCEL_EPISODE_ID,
                )
                if (NotificationCancelPolicy
                        .podcastCancelApplies(
                            namedId,
                            PodcastDownloadManager.status
                                .value?.activeId,
                        )
                ) {
                    PodcastDownloadManager
                        .cancelActiveEpisodeExact(namedId!!)
                }
                refreshForeground()
                return START_NOT_STICKY
            }
        }
        // Must go foreground promptly after every
        // startForegroundService() call, even if already foreground.
        showNotification(
            DownloadQueue.status.value,
            PodcastDownloadManager.status.value,
            UpdateViewModel.laneStatus.value,
            force = true,
        )
        if (!observing) {
            observing = true
            scope.launch {
                combine(
                    DownloadQueue.status,
                    PodcastDownloadManager.status,
                    UpdateViewModel.laneStatus,
                ) { songs, podcast, updater ->
                    Triple(songs, podcast, updater)
                }
                    .collect { (songs, podcast, updater) ->
                        if (songs != null) {
                            songsWereActive = true
                        } else if (songsWereActive) {
                            songsWereActive = false
                            postSessionSummaryIfDue()
                        }
                        if (songs == null && podcast == null &&
                            updater == null
                        ) {
                            // Recheck the CURRENT flows
                            // before stopping (v4.39): this
                            // emission may already be stale
                            // — a lane that just started
                            // must not lose its service to
                            // an older idle reading.
                            stopIfStillIdle()
                        } else {
                            showNotification(
                                songs, podcast, updater,
                            )
                        }
                    }
            }
        }
        return START_NOT_STICKY
    }

    /**
     * Android 15 dataSync daily budget (v4.05): persist is
     * already continuous in both queues; stop cleanly so
     * the system does not kill us mid-notification. Jobs
     * resume from their saved state on next launch.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        // v4.39: consume the session summary either
        // way (it must never replay later) and tell
        // the user plainly that downloads paused —
        // transfers themselves are NOT killed here:
        // queue/updater jobs keep their saved state
        // and resume on next launch/foreground re-arm,
        // .part bytes untouched. Only the foreground
        // protection ends, as Android requires.
        postSessionSummaryIfDue()
        songsWereActive = false
        postPausedNotification()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf(startId)
    }

    /**
     * Stop only if every lane is STILL idle on a
     * fresh read (v4.39), and only for the latest
     * start: stopSelf(latestStartId) is a no-op when
     * a newer start has already re-armed the service.
     * If a lane woke in the race, refresh its
     * notification instead of stopping under it.
     */
    private fun stopIfStillIdle() {
        val songs = DownloadQueue.status.value
        val podcast = PodcastDownloadManager.status.value
        val updater = UpdateViewModel.laneStatus.value
        if (songs == null && podcast == null &&
            updater == null
        ) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(latestStartId)
        } else {
            showNotification(
                songs, podcast, updater, force = true,
            )
        }
    }

    /**
     * Paused note after an FGS timeout (v4.39),
     * reusing existing strings: downloads are paused
     * safely and continue by themselves — no new
     * string keys in this slice.
     */
    private fun postPausedNotification() {
        // Update lane paused (v4.45): land on update
        // settings, its own request code.
        val openApp = PendingIntent.getActivity(
            this,
            NotificationDestination.UPDATE_SETTINGS.requestCode,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(
                    EXTRA_OPEN_DESTINATION,
                    NotificationDestination.UPDATE_SETTINGS.name,
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE,
        )
        val text = getString(
            R.string.err_update_paused_continue,
        )
        val notification = NotificationCompat.Builder(
            this, SUMMARY_CHANNEL_ID,
        )
            .setSmallIcon(
                android.R.drawable.stat_sys_download_done,
            )
            .setContentTitle(
                getString(R.string.notif_downloads_channel),
            )
            .setContentText(text)
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(text),
            )
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp)
            .build()
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(PAUSED_NOTIFICATION_ID, notification)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /**
     * After a Cancel action: stay foreground for whichever queue
     * still has work, stop only when both are idle. The status
     * collector would do this too; doing it here keeps the
     * notification truthful even before the next emission.
     */
    private fun refreshForeground() {
        val songs = DownloadQueue.status.value
        val podcast = PodcastDownloadManager.status.value
        val updater = UpdateViewModel.laneStatus.value
        if (songs == null && podcast == null &&
            updater == null
        ) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(latestStartId)
        } else {
            showNotification(
                songs, podcast, updater, force = true,
            )
        }
    }

    private fun showNotification(
        songs: DownloadQueue.Status?,
        podcast: PodcastForegroundStatus?,
        updater: UpdaterLaneStatus?,
        force: Boolean = false,
    ) {
        // Key first (v4.39): progress callbacks fire
        // often; an unchanged key must not pay for
        // building a whole notification (strings,
        // PendingIntents) only to throw it away.
        val key = notificationKey(songs, podcast, updater)
        if (!force && key == lastNotificationKey) return
        lastNotificationKey = key
        val notification =
            buildNotification(songs, podcast, updater)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notificationKey(
        songs: DownloadQueue.Status?,
        podcast: PodcastForegroundStatus?,
        updater: UpdaterLaneStatus?,
    ): String {
        val songKey = if (songs == null) {
            "songs:idle"
        } else {
            val state = songs.state
            // v4.33: a waiting job's engine state is not
            // its own; only an active job keys on it.
            val active =
                songs.shownKind == DownloadQueue.ShownKind.ACTIVE
            val percent = if (active) {
                (state as? DownloadState.Downloading)
                    ?.percent?.toInt() ?: -1
            } else {
                -1
            }
            val title = if (active) {
                (state as? DownloadState.Downloading)?.title
                    ?: songs.label
            } else {
                songs.label
            }
            "songs:${songs.label}|$title|$percent|" +
                "${songs.queuedCount}|${songs.activeCount}|" +
                "${songs.retryWaitingCount}|${songs.shownKind}|" +
                // v4.43: a new active job (same title/
                // percent) must rebuild the notification
                // so its Cancel identity refreshes.
                "${songs.activeIdentity?.generation}|" +
                state::class.simpleName
        }
        val updaterKey = if (updater == null) {
            "updater:idle"
        } else {
            "updater:${updater?.generation}|" +
                "${updater.versionName}|" +
                "${updater.percent ?: -1}|" +
                "${updater.pausedMessage.orEmpty()}"
        }
        return songKey + "|" +
            PodcastForegroundPolicy.notificationKey(podcast) +
            "|" + updaterKey
    }

    private fun songLine(status: DownloadQueue.Status): String {
        // v4.33 notification truth: only an ACTIVE job
        // may say Downloading/percent. A job that is
        // merely queued, or waiting out its retry
        // backoff, says exactly that — the old line
        // claimed "Downloading…" (and counted the shown
        // job in its own queued count) while nothing
        // was moving at all.
        val state = status.state
        val title = when {
            status.shownKind != DownloadQueue.ShownKind.ACTIVE ->
                status.label
            state is DownloadState.Downloading -> state.title
            state is DownloadState.FetchingInfo ->
                getString(R.string.notif_preparing_download)
            else -> status.label
        }
        val percent = if (
            status.shownKind == DownloadQueue.ShownKind.ACTIVE
        ) {
            (state as? DownloadState.Downloading)?.percent ?: -1f
        } else {
            -1f
        }
        return buildString {
            append(title)
            append(" — ")
            when (status.shownKind) {
                DownloadQueue.ShownKind.ACTIVE ->
                    if (percent >= 0) {
                        append("${percent.toInt()}%")
                    } else {
                        append(
                            getString(R.string.notif_downloading),
                        )
                    }
                DownloadQueue.ShownKind.QUEUED -> append(
                    getString(R.string.download_queued_status),
                )
                DownloadQueue.ShownKind.RETRY_WAITING -> append(
                    getString(R.string.notif_waiting_to_retry),
                )
            }
            if (status.queuedCount > 0) {
                append(getString(R.string.notif_queued_count, status.queuedCount))
            }
            if (status.retryWaitingCount > 0) {
                append(
                    getString(
                        R.string.notif_retry_waiting_count,
                        status.retryWaitingCount,
                    ),
                )
            }
        }
    }

    private fun podcastLine(status: PodcastForegroundStatus): String =
        buildString {
            append(
                status.title.ifBlank {
                    getString(
                        if (status.isActive) {
                            R.string.notif_podcast_downloading
                        } else {
                            R.string.pc_status_queued
                        },
                    )
                },
            )
            append(" — ")
            when {
                // v4.40: queued-only says Queued,
                // never Downloading.
                !status.isActive -> append(
                    getString(R.string.pc_status_queued),
                )
                status.progressPercent >= 0 ->
                    append("${status.progressPercent}%")
                else -> append(
                    getString(
                        R.string.notif_podcast_downloading,
                    ),
                )
            }
            if (status.queuedCount > 0) {
                append(getString(R.string.notif_queued_count, status.queuedCount))
            }
            if (status.waitingWifiCount > 0) {
                append(
                    getString(
                        R.string.notif_waiting_wifi_count,
                        status.waitingWifiCount,
                    ),
                )
            }
        }

    /**
     * Updater lane line (v4.38): version, then the
     * truthful percent — or the gate/retry pause
     * wording, or plain Downloading while the total
     * is still unknown. Never an invented percent.
     */
    private fun updaterLine(status: UpdaterLaneStatus): String =
        buildString {
            append(
                if (status.versionName.isBlank()) {
                    getString(
                        R.string.update_downloading_title,
                    )
                } else {
                    getString(
                        R.string
                            .update_downloading_title_version,
                        status.versionName,
                    )
                },
            )
            append(" — ")
            val paused = status.pausedMessage
            when {
                !paused.isNullOrBlank() -> append(paused)
                status.percent != null ->
                    append("${status.percent}%")
                else -> append(
                    getString(R.string.notif_downloading),
                )
            }
        }

    private fun buildNotification(
        songs: DownloadQueue.Status?,
        podcast: PodcastForegroundStatus?,
        updater: UpdaterLaneStatus?,
    ): Notification {
        // More than one lane busy: one shared title,
        // each line carries its own truth (v4.38).
        val lanes = listOf(songs, podcast, updater)
            .count { it != null }
        val both = lanes > 1
        val title = when {
            both -> getString(R.string.notif_downloads_in_progress)
            updater != null && songs == null &&
                podcast == null ->
                if (updater.versionName.isBlank()) {
                    getString(
                        R.string.update_downloading_title,
                    )
                } else {
                    getString(
                        R.string
                            .update_downloading_title_version,
                        updater.versionName,
                    )
                }
            podcast != null -> podcast.title.ifBlank {
                getString(
                    if (podcast.isActive) {
                        R.string.notif_podcast_downloading
                    } else {
                        R.string.pc_status_queued
                    },
                )
            }
            // v4.33: a waiting-only queue titles itself
            // with the job label, never a stale engine
            // title, and never "Downloading".
            songs != null &&
                songs.shownKind !=
                DownloadQueue.ShownKind.ACTIVE -> songs.label
            songs != null -> when (val state = songs.state) {
                is DownloadState.Downloading -> state.title
                is DownloadState.FetchingInfo ->
                    getString(R.string.notif_preparing_download)
                else -> songs.label
            }
            else -> getString(R.string.notif_downloading)
        }
        val lines = listOfNotNull(
            songs?.let { songLine(it) },
            podcast?.let { podcastLine(it) },
            updater?.let { updaterLine(it) },
        )
        val text = lines.joinToString("\n")
            .ifBlank { getString(R.string.notif_downloading) }
        // One bar only when it can be truthful: a single queue with
        // a known percent. Both queues at once get an indeterminate
        // bar; each line above carries its own percent.
        // v4.33: a waiting-only song queue (queued/retry
        // backoff, nothing moving) gets NO bar at all —
        // a spinning indeterminate bar claimed progress.
        val songsWaitingOnly = songs != null &&
            songs.shownKind != DownloadQueue.ShownKind.ACTIVE
        val percent = when {
            both -> -1
            updater != null && songs == null &&
                podcast == null -> updater.percent ?: -1
            podcast != null -> podcast.progressPercent
            songs != null && !songsWaitingOnly ->
                (songs.state as? DownloadState.Downloading)
                    ?.percent?.toInt() ?: -1
            else -> -1
        }
        val podcastQueuedOnly = podcast != null &&
            !podcast.isActive
        val showProgress = !(
            (songsWaitingOnly || podcastQueuedOnly) &&
                lanes == 1
            )

        // Per-lane destination (v4.45): lone updater ->
        // update settings, lone podcast -> Podcast tab,
        // song queue (alone or mixed) -> downloads queue.
        // Distinct request code per destination, because
        // PendingIntent identity ignores extras.
        val destination = NotificationDestinationPolicy
            .forDownloadLanes(
                songsPresent = songs != null,
                podcastPresent = podcast != null,
                updaterPresent = updater != null,
            )
        val openApp = PendingIntent.getActivity(
            this,
            destination?.requestCode ?: 0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                destination?.let {
                    putExtra(EXTRA_OPEN_DESTINATION, it.name)
                }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setProgress(
                if (showProgress) 100 else 0,
                percent.coerceIn(0, 100),
                showProgress && percent < 0,
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(openApp)
        if (NotificationCancelPolicy.songCancelShown(
                songs?.shownKind,
            )
        ) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notif_cancel_current),
                PendingIntent.getService(
                    this,
                    1,
                    Intent(this, DownloadService::class.java)
                        .setAction(ACTION_CANCEL)
                        // v4.43: identity rides the intent
                        // and FLAG_UPDATE_CURRENT refreshes
                        // it, so the tap cancels only the
                        // job this notification describes.
                        .putExtra(
                            EXTRA_CANCEL_OWNER,
                            songs?.activeIdentity?.owner,
                        )
                        .putExtra(
                            EXTRA_CANCEL_URL,
                            songs?.activeIdentity?.url,
                        )
                        .putExtra(
                            EXTRA_CANCEL_CATEGORY,
                            songs?.activeIdentity
                                ?.category?.name,
                        )
                        .putExtra(
                            EXTRA_CANCEL_OPTIONS,
                            songs?.activeIdentity?.options,
                        )
                        .putExtra(
                            EXTRA_CANCEL_GENERATION,
                            songs?.activeIdentity
                                ?.generation ?: 0L,
                        ),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        if (NotificationCancelPolicy.podcastCancelShown(
                podcast?.activeId,
            )
        ) {
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notif_cancel_podcast_current),
                PendingIntent.getService(
                    this,
                    2,
                    Intent(this, DownloadService::class.java)
                        .setAction(ACTION_CANCEL_PODCAST)
                        .putExtra(
                            EXTRA_CANCEL_EPISODE_ID,
                            podcast?.activeId,
                        ),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        if (NotificationCancelPolicy.updaterCancelShown(
                updater != null,
            )
        ) {
            // Generation rides the intent (v4.38) and
            // FLAG_UPDATE_CURRENT refreshes it, so the
            // tap can only ever cancel the transfer
            // this notification describes.
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.notif_cancel_update),
                PendingIntent.getService(
                    this,
                    4,
                    Intent(this, DownloadService::class.java)
                        .setAction(ACTION_CANCEL_UPDATE)
                        .putExtra(
                            EXTRA_UPDATE_GENERATION,
                            updater?.generation,
                        ),
                    PendingIntent.FLAG_UPDATE_CURRENT or
                        PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
        return builder.build()
    }

    /**
     * Song queue drained (v4.37): consume the session
     * counts either way (so they never replay), and
     * post ONE coalesced summary — same notification
     * id every time, replaced not stacked — only when
     * [DownloadSummaryPolicy] says it is truthful and
     * useful. Tap opens the app.
     */
    private fun postSessionSummaryIfDue() {
        val counts = DownloadQueue.consumeSessionCounts()
        if (!DownloadSummaryPolicy.shouldPost(
                counts, AppForeground.isForeground,
            )
        ) {
            return
        }
        val text = buildString {
            append(
                getString(
                    R.string.notif_summary_done_failed,
                    counts.done, counts.failed,
                ),
            )
            if (counts.cancelled > 0) {
                append(
                    getString(
                        R.string.notif_summary_cancelled,
                        counts.cancelled,
                    ),
                )
            }
        }
        val openApp = PendingIntent.getActivity(
            this,
            NotificationDestination.DOWNLOADS_QUEUE.requestCode,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(
                    EXTRA_OPEN_DESTINATION,
                    NotificationDestination.DOWNLOADS_QUEUE.name,
                )
            },
            PendingIntent.FLAG_UPDATE_CURRENT or
                PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(
            this, SUMMARY_CHANNEL_ID,
        )
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(
                getString(R.string.notif_summary_title),
            )
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setContentIntent(openApp)
            .build()
        runCatching {
            getSystemService(NotificationManager::class.java)
                .notify(SUMMARY_NOTIFICATION_ID, notification)
        }
    }

    companion object {
        private const val CHANNEL_ID = "downloads"
        private const val SUMMARY_CHANNEL_ID = "download_summary"
        private const val NOTIFICATION_ID = 2001
        private const val SUMMARY_NOTIFICATION_ID = 2002
        private const val PAUSED_NOTIFICATION_ID = 2003
        private const val ACTION_CANCEL =
            "com.offerpk.musicdownloader.action.CANCEL_DOWNLOADS"
        private const val ACTION_CANCEL_PODCAST =
            "com.offerpk.musicdownloader.action.CANCEL_PODCAST_DOWNLOADS"
        private const val ACTION_CANCEL_UPDATE =
            "com.offerpk.musicdownloader.action.CANCEL_UPDATE_DOWNLOAD"
        private const val EXTRA_UPDATE_GENERATION =
            "update_generation"
        private const val EXTRA_CANCEL_OWNER =
            "cancel_owner"
        private const val EXTRA_CANCEL_URL = "cancel_url"
        private const val EXTRA_CANCEL_CATEGORY =
            "cancel_category"
        private const val EXTRA_CANCEL_OPTIONS =
            "cancel_options"
        private const val EXTRA_CANCEL_GENERATION =
            "cancel_generation"
        private const val EXTRA_CANCEL_EPISODE_ID =
            "cancel_episode_id"
    }
}
