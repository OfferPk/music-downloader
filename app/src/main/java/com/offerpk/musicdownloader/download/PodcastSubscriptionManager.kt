package com.offerpk.musicdownloader.download

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.offerpk.musicdownloader.MusicApp
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.podcastSubscriptionsToAdd
import com.offerpk.musicdownloader.search.SearchEngine
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Owner of podcast subscriptions (v2.84): the saved channel /
 * playlist list, manual "Check now", and the background check.
 *
 * Honest limits, also stated in the UI: no server, no push. The
 * background check is WorkManager periodic work roughly every
 * [PodcastSubscriptionPlanner.BACKGROUND_INTERVAL_HOURS] hours
 * with a network constraint; Android chooses the exact moment
 * and battery saver may defer it. A check only lists metadata
 * through yt-dlp (the same flat-playlist dump search uses) and
 * adds genuinely new episodes to the podcast list; auto-download
 * queues them in the existing podcast queue under its Wi-Fi /
 * budget / scheduler gates. Nothing here can touch the Songs /
 * Naat / Qawwali library, and played cleanup deletes only after
 * explicit confirmation, only played downloaded episode files.
 */
object PodcastSubscriptionManager {

    private var appContext: Context? = null
    private var searchEngine: SearchEngine? = null
    private var downloadEngine: DownloadEngine? = null
    private var initialised = false

    private val _subscriptions =
        MutableStateFlow<List<PodcastSubscription>>(emptyList())
    val subscriptions: StateFlow<List<PodcastSubscription>> =
        _subscriptions.asStateFlow()

    private val checkGuard =
        java.util.concurrent.atomic.AtomicBoolean(false)
    private val _checking = MutableStateFlow(false)
    val checking: StateFlow<Boolean> = _checking.asStateFlow()

    /** Which subscription is being checked, 1-based progress. */
    data class CheckProgress(
        val url: String,
        val title: String,
        val index: Int,
        val total: Int,
    )

    private val _checkProgress =
        MutableStateFlow<CheckProgress?>(null)
    val checkProgress: StateFlow<CheckProgress?> =
        _checkProgress.asStateFlow()

    @Synchronized
    fun init(
        context: Context,
        search: SearchEngine,
        engine: DownloadEngine,
    ) {
        if (initialised) return
        initialised = true
        val app = context.applicationContext
        appContext = app
        searchEngine = search
        downloadEngine = engine
        _subscriptions.value = PodcastSubscriptionStoreCodec.decode(
            prefs(app)?.getString(KEY_SUBSCRIPTIONS, null),
        )
        PodcastCheckWork.sync(app, _subscriptions.value.isNotEmpty())
    }

    private fun prefs(context: Context? = appContext) =
        context?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun save(list: List<PodcastSubscription>) {
        _subscriptions.value = list
        // commit(), not apply(): a toggle, failure time or
        // unsubscribe must survive an immediate process kill.
        prefs()?.edit()
            ?.putString(
                KEY_SUBSCRIPTIONS,
                PodcastSubscriptionStoreCodec.encode(list),
            )
            ?.commit()
        appContext?.let { PodcastCheckWork.sync(it, list.isNotEmpty()) }
    }

    /**
     * Subscribe to the pasted channel/playlist link. Returns
     * false (and changes nothing) when the link is not one.
     */
    fun subscribe(rawUrl: String): Boolean {
        val url = PodcastSubscriptionPlanner
            .normalizeSubscriptionUrl(rawUrl) ?: return false
        save(
            PodcastSubscriptionPlanner.subscribe(
                _subscriptions.value, url, System.currentTimeMillis(),
            ),
        )
        return true
    }

    /** Unsubscribe; episodes already added stay exactly as-is. */
    fun unsubscribe(url: String) {
        save(
            PodcastSubscriptionPlanner.unsubscribe(
                _subscriptions.value, url,
            ),
        )
    }

    fun setAutoDownload(url: String, enabled: Boolean) {
        save(_subscriptions.value.map { sub ->
            if (sub.url == url) sub.copy(autoDownload = enabled) else sub
        })
    }

    fun setAutoWifiOnly(url: String, enabled: Boolean) {
        save(_subscriptions.value.map { sub ->
            if (sub.url == url) sub.copy(autoWifiOnly = enabled) else sub
        })
    }

    /**
     * Check every subscription once, in order. Safe to call from
     * the UI (manual) and from the background worker; a second
     * call while one runs is a no-op. Failures are recorded per
     * subscription in plain words and never lose the baseline.
     */
    suspend fun checkNow() {
        checkUrls(_subscriptions.value.map { it.url })
    }

    /** Check exactly one subscription (its own card button). */
    suspend fun checkOneNow(url: String) {
        checkUrls(listOf(url))
    }

    private suspend fun checkUrls(urls: List<String>) {
        val search = searchEngine ?: return
        val engine = downloadEngine ?: return
        val wanted = urls.distinct()
        if (wanted.isEmpty()) return
        // Atomic guard (v3.15): manual tap + background worker
        // racing used to both pass the plain boolean check and
        // check/auto-download everything twice.
        if (!checkGuard.compareAndSet(false, true)) return
        _checking.value = true
        try {
            wanted.forEachIndexed { index, url ->
                // Fresh row each turn: unsubscribing or toggling
                // auto-download while an earlier check ran must
                // be honoured, never overwritten by a stale copy.
                val sub = _subscriptions.value
                    .firstOrNull { it.url == url }
                    ?: return@forEachIndexed
                _checkProgress.value = CheckProgress(
                    url = sub.url,
                    title = sub.title,
                    index = index + 1,
                    total = wanted.size,
                )
                // One subscription blowing up must never stop
                // the rest of the check or leave progress stuck.
                runCatching { checkOne(search, engine, sub) }
                    .onFailure { error ->
                        recordFailure(
                            sub, search.friendlyError(error),
                        )
                    }
            }
        } finally {
            _checkProgress.value = null
            _checking.value = false
            checkGuard.set(false)
            // A failure gets one bounded background retry after
            // an hour (network required), instead of silently
            // waiting for the next 12-hour periodic run.
            appContext?.let { context ->
                val now = System.currentTimeMillis()
                val summary = PodcastSubscriptionPlanner
                    .checkSummary(_subscriptions.value, now)
                if (summary.failed > 0) {
                    // Wake for the earliest backed-off retry,
                    // not a flat hour (v3.72): a feed that keeps
                    // failing backs off 1h/2h/4h/8h/12h.
                    val earliestRetry = _subscriptions.value
                        .filter { !it.lastError.isNullOrBlank() }
                        .minOfOrNull {
                            PodcastSubscriptionPlanner
                                .nextCheckMs(it, now)
                        } ?: now
                    val delayMs = (earliestRetry - now)
                        .coerceIn(
                            60L * 1000L,
                            PodcastSubscriptionPlanner
                                .FAILURE_BACKOFF_MAX_HOURS *
                                60L * 60L * 1000L,
                        )
                    PodcastCheckWork.scheduleRetry(context, delayMs)
                }
            }
        }
    }

    private suspend fun checkOne(
        search: SearchEngine,
        engine: DownloadEngine,
        sub: PodcastSubscription,
    ) {
        if (!engine.engineReady.value) {
            recordFailure(
                sub,
                engine.engineNotReadyMessage(),
            )
            return
        }
        val result = search.listSubscriptionEntries(
            sub.url, PodcastSubscriptionPlanner.FETCH_LIMIT,
        )
        result.onSuccess { entries ->
            // Removed while the network call ran: add nothing,
            // queue nothing, resurrect nothing.
            val current = _subscriptions.value
                .firstOrNull { it.url == sub.url } ?: return@onSuccess
            val fetched = entries.map { entry ->
                PodcastFeedEntry(
                    id = entry.videoId,
                    title = entry.title,
                    show = entry.artist
                        .takeIf { it != "Unknown artist" } ?: "",
                    durationMs = entry.durationSec * 1000L,
                )
            }
            val existingIds = PodcastDownloadManager.episodes.value
                .map { it.id }.toSet()
            // Apply onto the CURRENT row so toggles changed
            // during the check keep their new value, and the
            // auto-download decision below uses them too.
            val (updated, newEntries) =
                PodcastSubscriptionPlanner.applyCheck(
                    current, fetched, existingIds,
                    System.currentTimeMillis(),
                )
            save(_subscriptions.value.map {
                if (it.url == sub.url) updated else it
            })
            // New episodes join the podcast list (never the
            // library); auto-download queues them under the
            // subscription's Wi-Fi rule plus the global gates.
            for (entry in newEntries) {
                PodcastDownloadManager.upsertResolved(
                    PodcastEpisode(
                        id = entry.id,
                        url = "https://www.youtube.com/watch?v=${entry.id}",
                        title = entry.title,
                        show = entry.show.ifBlank { updated.title },
                        durationMs = entry.durationMs,
                        addedAtMs = System.currentTimeMillis(),
                    ),
                )
                when (
                    PodcastSubscriptionPlanner.autoDownloadDecision(
                        updated, metered = engine.isMetered(),
                    )
                ) {
                    PodcastAutoDownload.OFF -> Unit
                    PodcastAutoDownload.QUEUE ->
                        PodcastDownloadManager.queueEpisodeDownload(
                            entry.id,
                        )
                    PodcastAutoDownload.QUEUE_WIFI_ONLY ->
                        PodcastDownloadManager.queueEpisodeDownload(
                            entry.id, forceWifiOnly = true,
                        )
                }
            }
        }.onFailure { error ->
            recordFailure(sub, search.friendlyError(error))
        }
    }

    private fun recordFailure(
        sub: PodcastSubscription,
        message: String?,
    ) {
        val text = message?.takeIf { it.isNotBlank() } ?: return
        // Current row only: a removed subscription stays
        // removed, and toggles changed mid-check survive.
        if (_subscriptions.value.none { it.url == sub.url }) return
        save(_subscriptions.value.map {
            if (it.url == sub.url) {
                PodcastSubscriptionPlanner.applyCheckFailure(
                    it, text, System.currentTimeMillis(),
                )
            } else {
                it
            }
        })
    }

    /**
     * What a backup may carry about subscriptions (v3.72): the
     * canonical channel/playlist URL and the user's own two
     * toggles only. Show titles, seen episode ids, check times
     * and errors stay on this phone — a restored subscription
     * re-resolves its title and seeds a fresh baseline on its
     * first check, so nothing floods and no private title or
     * episode id ever leaves the device in a backup.
     */
    fun backupSnapshot(): List<BackupPodcastSubscription> =
        _subscriptions.value.map { sub ->
            BackupPodcastSubscription(
                url = sub.url,
                autoDownload = sub.autoDownload,
                autoWifiOnly = sub.autoWifiOnly,
                addedAtMs = sub.addedAtMs,
            )
        }

    /**
     * Merge subscriptions from a backup, add-only (v3.72): a
     * subscription already on this phone keeps its title,
     * toggles and seen baseline exactly; only genuinely new
     * ones are added, unchecked, so their first check seeds
     * instead of flooding. Nothing is ever removed or
     * overwritten. Returns how many were added.
     */
    fun restoreFromBackup(
        restored: List<BackupPodcastSubscription>,
    ): Int {
        val toAdd = podcastSubscriptionsToAdd(
            existingUrls = _subscriptions.value.map { it.url }.toSet(),
            backup = restored,
        )
        if (toAdd.isEmpty()) return 0
        save(
            _subscriptions.value + toAdd.map { sub ->
                PodcastSubscription(
                    url = sub.url,
                    autoDownload = sub.autoDownload,
                    autoWifiOnly = sub.autoWifiOnly,
                    addedAtMs = sub.addedAtMs,
                )
            },
        )
        return toAdd.size
    }

    /**
     * Delete played downloaded episode files — only with explicit
     * confirmation from the UI, only the candidates the planner
     * names. Episode entries, resume points and unplayed
     * downloads stay; library audio is never reachable here.
     */
    fun cleanupPlayed(confirmed: Boolean): Int {
        if (!confirmed) return 0
        val candidates = PodcastSubscriptionPlanner
            .playedCleanupCandidates(
                PodcastDownloadManager.episodes.value,
            )
        // Honest count (v3.15): only episodes whose file was
        // actually deleted, never every candidate.
        return candidates.count { episode ->
            PodcastDownloadManager.deleteDownloadedEpisode(
                episode.id, confirmed = true,
            )
        }
    }

    private const val PREFS = "podcast-subscriptions"
    private const val KEY_SUBSCRIPTIONS = "subscriptions"
}

/**
 * Background subscription check (v2.84). Periodic WorkManager
 * work, roughly every 12 hours with any network; Android picks
 * the exact moment and may defer it — the UI says so instead of
 * promising live alerts. Scheduled only while at least one
 * subscription exists, so an unused feature costs no wake-ups.
 */
class PodcastCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? MusicApp ?: return Result.success()
        PodcastSubscriptionManager.init(
            app, app.searchEngine, app.downloadEngine,
        )
        // The engine unpacks at process start; if it is not ready
        // yet, ask WorkManager to retry rather than recording a
        // false failure against every subscription.
        if (!app.downloadEngine.engineReady.value) return Result.retry()
        runCatching { PodcastSubscriptionManager.checkNow() }
        return Result.success()
    }
}

object PodcastCheckWork {

    private const val UNIQUE_WORK = "podcast-subscription-check"
    private const val RETRY_WORK = "podcast-subscription-retry"

    /**
     * One bounded retry after a failed check, at the backed-off
     * delay the planner computed (v3.72), network required.
     * KEEP: repeated failures never stack wake-ups.
     */
    fun scheduleRetry(
        context: Context,
        delayMs: Long = PodcastSubscriptionPlanner
            .FAILURE_RETRY_HOURS * 60L * 60L * 1000L,
    ) {
        val request = OneTimeWorkRequestBuilder<PodcastCheckWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            RETRY_WORK, ExistingWorkPolicy.KEEP, request,
        )
    }

    fun sync(context: Context, hasSubscriptions: Boolean) {
        val workManager = WorkManager.getInstance(context)
        if (!hasSubscriptions) {
            workManager.cancelUniqueWork(UNIQUE_WORK)
            workManager.cancelUniqueWork(RETRY_WORK)
            return
        }
        val request = PeriodicWorkRequestBuilder<PodcastCheckWorker>(
            PodcastSubscriptionPlanner.BACKGROUND_INTERVAL_HOURS,
            TimeUnit.HOURS,
        )
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.CONNECTED)
                    .build(),
            )
            .build()
        workManager.enqueueUniquePeriodicWork(
            UNIQUE_WORK,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }
}
