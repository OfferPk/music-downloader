package com.offerpk.musicdownloader.download

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.PowerManager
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
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.data.restrictiveBackupByUrl
import com.offerpk.musicdownloader.data.restrictiveBackupSubscription
import com.offerpk.musicdownloader.data.restrictiveMergedAutoRules
import com.offerpk.musicdownloader.data.podcastSubscriptionsToAdd
import com.offerpk.musicdownloader.search.SearchEngine
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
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
        PodcastDownloadManager.onAutoSlotFreed = {
            promoteCapHeld()
            // A freed slot is also a backlog-prefetch
            // trigger (v4.37); the planner + caps decide.
            runBacklogPrefetch()
        }
        PodcastDownloadManager.onEpisodeFinished = {
            // Finishing an episode may earn the show its
            // next oldest unplayed one (v4.37, opt-in).
            runBacklogPrefetch()
        }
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
        val outcome = subscribeOutcome(rawUrl)
        return outcome !=
            PodcastSubscribeOutcome.INVALID_LINK &&
            outcome != PodcastSubscribeOutcome.CAP_REACHED
    }

    /**
     * Subscribe with the honest outcome (v4.36): at the
     * 500-show cap a new show is refused and the list is
     * saved exactly as it was — nothing deleted.
     */
    fun subscribeOutcome(
        rawUrl: String,
    ): PodcastSubscribeOutcome {
        val result = PodcastSubscriptionPlanner
            .subscribeOutcome(
                _subscriptions.value, rawUrl,
                System.currentTimeMillis(),
            )
        if (result.outcome ==
            PodcastSubscribeOutcome.ADDED
        ) {
            save(result.subscriptions)
        }
        return result.outcome
    }

    /**
     * Unsubscribe (v3.76): follow ends and that show's queued
     * auto episodes leave the queue; rows, partials and
     * downloaded episodes stay exactly as-is.
     *
     * v3.85: the dequeue also clears that show's stale
     * cap-held markers, and the freed auto slots promote
     * other subscriptions' cap-held episodes at once
     * instead of waiting for the next download to finish.
     * Promotion re-checks every subscription's auto toggle
     * and Wi-Fi rule, so nothing from the removed show can
     * queue here.
     */
    fun unsubscribe(url: String) {
        save(
            PodcastSubscriptionPlanner.unsubscribe(
                _subscriptions.value, url,
            ),
        )
        PodcastDownloadManager.dequeueSubscription(url)
        promoteCapHeld()
    }

    fun setAutoDownload(url: String, enabled: Boolean) {
        save(_subscriptions.value.map { sub ->
            if (sub.url == url) sub.copy(autoDownload = enabled) else sub
        })
        if (!enabled) {
            // Auto off (v3.85): queued auto work leaves, its
            // cap-held markers clear as stale, and other
            // shows' held episodes promote into the room.
            PodcastDownloadManager.dequeueAutoQueued(url)
            promoteCapHeld()
            // Auto off does not cancel an opted-in
            // backlog prefetch (v4.37): it re-queues by
            // its own Wi-Fi-only rule, or not at all.
            runBacklogPrefetch()
        }
    }

    fun setAutoWifiOnly(url: String, enabled: Boolean) {
        save(_subscriptions.value.map { sub ->
            if (sub.url == url) sub.copy(autoWifiOnly = enabled) else sub
        })
        // Retroactive (v3.76): already-queued episodes of this
        // show take the rule at once, not just future ones.
        if (enabled) {
            PodcastDownloadManager.applyAutoWifiOnly(url)
        } else {
            PodcastDownloadManager.clearAutoWifiOnly(url)
        }
    }

    /**
     * Charging-only toggle (v4.58 slice C): queued
     * auto episodes of this show take the rule at
     * once (manual work exempt, running episode
     * never stopped); turning it off clears the
     * flag and the queue runs.
     */
    fun setAutoChargingOnly(url: String, enabled: Boolean) {
        save(_subscriptions.value.map { sub ->
            if (sub.url == url) {
                sub.copy(autoChargingOnly = enabled)
            } else {
                sub
            }
        })
        if (enabled) {
            PodcastDownloadManager.applyAutoChargingOnly(url)
        } else {
            PodcastDownloadManager.clearAutoChargingOnly(url)
        }
    }

    /**
     * Per-show auto queue choice (v4.58 slice C):
     * 1, 3 or 5. Lowering it NEVER cancels queued
     * work — the planner simply queues no more
     * until the active count drains below the
     * choice. Raising it promotes cap-held work
     * into the new room at once.
     */
    fun setAutoMaxQueue(url: String, choice: Int) {
        val normalized = PodcastSubscriptionPlanner
            .normalizedAutoMaxQueue(choice)
        val before = _subscriptions.value
            .firstOrNull { it.url == url } ?: return
        if (before.autoMaxQueue == normalized) return
        save(_subscriptions.value.map { sub ->
            if (sub.url == url) {
                sub.copy(autoMaxQueue = normalized)
            } else {
                sub
            }
        })
        if (normalized > before.autoMaxQueue) {
            promoteCapHeld()
            runBacklogPrefetch()
        }
    }

    /**
     * Manual "Check now" (v3.74): the user's own tap checks
     * every subscription once, in order, even one inside
     * its backoff — the user asked. A second call while one
     * runs is a no-op. Failures are recorded per
     * subscription in plain words and never lose the
     * baseline.
     */
    suspend fun checkNow() {
        checkUrls(_subscriptions.value.map { it.url })
    }

    /**
     * Background check (v3.74): only subscriptions whose
     * honest next-check time has arrived. A healthy feed
     * inside its 12h cadence and a failed feed inside its
     * backed-off retry window are NOT checked, so the
     * worker enforces backoff instead of defeating it.
     * When nothing is due but a failed feed is still
     * backing off, the retry wake is re-armed here: with
     * KEEP an earlier wake can fire before the (later)
     * backed-off time, and the chain must not drop until
     * the next periodic run.
     */
    suspend fun checkDueNow() {
        val now = System.currentTimeMillis()
        val due = PodcastSubscriptionPlanner.dueForBackground(
            _subscriptions.value, now,
        )
        if (due.isEmpty()) {
            scheduleFailedRetry()
            return
        }
        // Background check defers on budget/schedule
        // (v4.52 Enh 2): a feed listing nobody tapped
        // for must not spend against a paused budget
        // or outside the download window. Deferred,
        // never recorded: no last-check stamp, no
        // failure streak, no backoff change — the
        // next periodic/retry run inside the gates
        // checks the same due shows. Manual Check now
        // / per-show check never come through here and
        // stay exempt, exactly like the Wi-Fi rule
        // below. budgetStatus (not the warn path) so
        // no toast fires from the background.
        val gateEngine = downloadEngine
        if (gateEngine != null &&
            PodcastSubscriptionPlanner
                .backgroundFeedCheckDeferred(
                    budgetPaused = gateEngine
                        .budgetStatus().decision ==
                        BudgetDecision.PAUSE,
                    scheduleBlocked = gateEngine
                        .scheduleStatus(ScheduleKind.PODCAST)
                        .decision == ScheduleDecision.WAIT,
                )
        ) {
            scheduleFailedRetry()
            return
        }
        // Background check honours Wi-Fi-only (v3.81): a
        // metered listing is deferred, never recorded as a
        // failure, so backoff streak does not grow. Manual
        // Check now is the user's tap and stays exempt.
        val eng = downloadEngine
        val allowed = if (eng != null) {
            due.filter {
                PodcastSubscriptionPlanner
                    .backgroundCheckAllowed(
                        autoDownload = it.autoDownload,
                        autoWifiOnly = it.autoWifiOnly,
                        metered = eng.isMetered(),
                        globalWifiOnly = eng.wifiOnlyEnabled(),
                    )
            }
        } else {
            due
        }
        // Deferred Wi-Fi wake (v4.39 enhancement
        // candidate): due shows held only by the Wi-Fi
        // rule used to wait for the next 12-hour periodic
        // run even if Wi-Fi arrived minutes later. One
        // UNMETERED one-time wake (KEEP, never stacked)
        // re-runs this same due check when an unmetered
        // network appears; every gate is re-read there,
        // so captive Wi-Fi defers again honestly and the
        // periodic run remains the backstop.
        if (PodcastWifiWakePolicy.shouldArm(
                dueCount = due.size,
                allowedCount = allowed.size,
            )
        ) {
            scheduleWifiWake()
        }
        if (allowed.isEmpty()) {
            scheduleFailedRetry()
            return
        }
        checkUrls(allowed.map { it.url })
    }

    /**
     * Re-arm the one bounded retry wake for the earliest
     * failed feed (v3.74), if any. KEEP means repeated
     * calls never stack wake-ups; calling this on every
     * check exit (manual, background, nothing-due) is what
     * keeps the chain alive across KEEP-kept early wakes.
     */
    private fun scheduleFailedRetry() {
        val context = appContext ?: return
        val delayMs = PodcastSubscriptionPlanner
            .failedRetryDelayMs(
                _subscriptions.value,
                System.currentTimeMillis(),
            ) ?: return
        PodcastCheckWork.scheduleRetry(context, delayMs)
    }

    /** Arm the one deferred Wi-Fi wake (v4.39). */
    private fun scheduleWifiWake() {
        val context = appContext ?: return
        runCatching { PodcastCheckWork.scheduleWifiWake(context) }
    }

    /** Check exactly one subscription (its own card button). */
    suspend fun checkOneNow(url: String) {
        checkUrls(listOf(url))
    }

    private suspend fun checkUrls(urls: List<String>) {
        val search = searchEngine
        val engine = downloadEngine
        if (search == null || engine == null) {
            // Not initialised: still keep the retry chain
            // armed for any failed feed on record (v3.74).
            scheduleFailedRetry()
            return
        }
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
                try {
                    checkOne(search, engine, sub)
                } catch (e: CancellationException) {
                    // v4.40: cancellation is not a feed
                    // failure — no streak, no lie.
                    throw e
                } catch (e: Exception) {
                    recordFailure(
                        sub, search.friendlyError(e),
                    )
                }
            }
            // Podcast check is a backlog-prefetch trigger
            // (v4.37): fresh episodes are listed, cap-held
            // promoted inside each check, and only then
            // may the oldest unplayed backlog queue.
            runBacklogPrefetch()
        } finally {
            _checkProgress.value = null
            _checking.value = false
            checkGuard.set(false)
            // A failure gets one bounded background retry at
            // its backed-off time (network required), instead
            // of silently waiting for the next 12-hour
            // periodic run. Runs on every check exit so the
            // KEEP retry chain never drops (v3.74).
            scheduleFailedRetry()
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
                    // v4.61 C: cleaned feed
                    // description for local topic/
                    // guest search, phone only.
                    description = entry.description,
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
            // v3.80 flood guard: at most 3 newest auto-queue
            // per check, 10 auto active in total; the rest
            // stay listed, manual tap never capped.
            val episodesNow =
                PodcastDownloadManager.episodes.value
            val autoActive = PodcastSubscriptionPlanner
                .autoActiveCount(episodesNow)
            val autoQueue = PodcastSubscriptionPlanner
                .autoQueueIds(
                    newEntries.map { it.id }, autoActive,
                    perShowAutoActive =
                    PodcastSubscriptionPlanner
                        .autoActiveCountForShow(
                            episodesNow, updated.url,
                        ),
                    autoMaxQueue = updated.autoMaxQueue,
                )
            for (entry in newEntries) {
                PodcastDownloadManager.upsertResolved(
                    PodcastEpisode(
                        id = entry.id,
                        url = "https://www.youtube.com/watch?v=${entry.id}",
                        title = entry.title,
                        show = entry.show.ifBlank { updated.title },
                        durationMs = entry.durationMs,
                        sourceSubscriptionUrl = updated.url,
                        addedAtMs = System.currentTimeMillis(),
                        description = entry.description,
                    ),
                )
                when (
                    if (entry.id in autoQueue) {
                        PodcastSubscriptionPlanner
                            .autoDownloadDecision(
                                updated,
                                metered = engine.isMetered(),
                            )
                    } else {
                        PodcastAutoDownload.OFF
                    }
                ) {
                    PodcastAutoDownload.OFF -> Unit
                    PodcastAutoDownload.QUEUE ->
                        PodcastDownloadManager.queueEpisodeDownload(
                            entry.id, autoQueued = true,
                            forceChargingOnly =
                            updated.autoChargingOnly,
                        )
                    PodcastAutoDownload.QUEUE_WIFI_ONLY ->
                        PodcastDownloadManager.queueEpisodeDownload(
                            entry.id, forceWifiOnly = true,
                            autoQueued = true,
                            forceChargingOnly =
                            updated.autoChargingOnly,
                        )
                }
            }
            // Description backfill (v4.61 C): an
            // already-listed episode from before this
            // version has no description; when this
            // check's listing carries one, fill it in
            // place. Upsert merge preserves status,
            // file, resume, played and category, and
            // nothing is queued or deleted here.
            val newIds = newEntries.map { it.id }.toSet()
            val episodesAfterNew =
                PodcastDownloadManager.episodes.value
            for (entry in fetched) {
                if (entry.id in newIds ||
                    entry.description.isBlank()
                ) {
                    continue
                }
                val existing = episodesAfterNew
                    .firstOrNull { it.id == entry.id }
                    ?: continue
                if (existing.description.isNotBlank()) {
                    continue
                }
                PodcastDownloadManager.upsertResolved(
                    PodcastEpisode(
                        id = entry.id,
                        url = "https://www.youtube.com/watch?v=${entry.id}",
                        title = entry.title,
                        show = entry.show
                            .ifBlank { updated.title },
                        durationMs = entry.durationMs,
                        description = entry.description,
                    ),
                )
            }
            // Cap-held (v3.84): auto wanted these but the
            // flood cap held them; mark so a freed slot
            // promotes them instead of forgetting them.
            if (updated.autoDownload) {
                PodcastDownloadManager.markCapHeld(
                    newEntries.map { it.id }
                        .filter { it !in autoQueue }
                        .toSet(),
                )
            }
            promoteCapHeld()
        }.onFailure { error ->
            if (error is CancellationException) {
                throw error
            }
            recordFailure(sub, search.friendlyError(error))
        }
    }

    /** Backlog-prefetch opt-in, read fresh (v4.37). */
    fun backlogPrefetchEnabled(): Boolean =
        appContext?.let {
            SettingsStore(it).podcastBacklogPrefetchEnabled
        } ?: false

    /**
     * Battery-saver queue-gate (v4.38): saver on and not
     * charging = no new prefetch queues. Read fresh each
     * trigger; an unreadable state never blocks (the
     * opt-in + Wi-Fi gates still hold). Manual and
     * auto-download paths never consult this.
     */
    fun prefetchBatteryAllows(): Boolean {
        val context = appContext ?: return true
        val saverOn = runCatching {
            (context.getSystemService(Context.POWER_SERVICE)
                as? PowerManager)?.isPowerSaveMode
        }.getOrNull() ?: false
        if (!saverOn) return true
        val intent = runCatching {
            context.registerReceiver(
                null,
                IntentFilter(Intent.ACTION_BATTERY_CHANGED),
            )
        }.getOrNull()
        // v4.52 Core 9: shared truth — FULL unplugged
        // is not charging (ChargingPolicy).
        val charging = ChargingPolicy.isCharging(
            plugged = intent?.getIntExtra(
                BatteryManager.EXTRA_PLUGGED, 0,
            ) ?: 0,
            status = intent?.getIntExtra(
                BatteryManager.EXTRA_STATUS, -1,
            ) ?: -1,
        )
        return PodcastPrefetchBatteryPolicy.mayQueuePrefetch(
            batterySaverOn = true, charging = charging,
        )
    }

    /**
     * Interest weights for auto-queue ordering
     * (v4.47 Core 9), read from the phone-only
     * no-backup ledger. Read-only here: seeding,
     * accrual and legacy migration belong to the
     * playback/ViewModel wiring, so until that runs
     * there is no ledger and ordering is age-only.
     * The weights never leave this ordering decision.
     */
    private fun interestWeights(
        episodes: List<PodcastEpisode>,
        nowMs: Long,
    ): Map<PodcastCategory, Double> {
        val context = appContext ?: return emptyMap()
        return runCatching {
            PodcastInterestLedgerStore(context)
                .weightsIfPresent(episodes, nowMs)
        }.getOrNull() ?: emptyMap()
    }

    /**
     * Backlog prefetch (v4.37): opt-in, default off.
     * Queues each followed show's oldest unplayed,
     * not-yet-downloaded episode — one per show, flood
     * caps shared with auto-download — always
     * Wi-Fi-only forced (whatever the per-show auto
     * Wi-Fi setting says) and autoQueued, so the
     * budget / scheduler / 500 MiB storage gates in
     * the queue path all hold. Podcast queue only;
     * no other category is reachable from here.
     * Triggers: podcast check, a freed auto slot, an
     * episode finishing, and the toggle turning on.
     */
    fun runBacklogPrefetch() {
        if (downloadEngine == null) return
        // v4.38 battery-saver gate: queue nothing new
        // while saver is on and unplugged; already-queued
        // episodes are never cancelled or deleted.
        if (!prefetchBatteryAllows()) return
        val episodes = PodcastDownloadManager.episodes.value
        val nowMs = System.currentTimeMillis()
        val enabled = backlogPrefetchEnabled()
        val ids = PodcastSubscriptionPlanner
            .backlogPrefetchIds(
                episodes = episodes,
                subscriptions = _subscriptions.value,
                enabled = enabled,
                existingAutoActive = PodcastSubscriptionPlanner
                    .autoActiveCount(episodes),
                interestWeights = if (enabled) {
                    interestWeights(episodes, nowMs)
                } else {
                    emptyMap()
                },
                nowMs = nowMs,
            )
        val subsByUrl = _subscriptions.value
            .associateBy { it.url }
        for (id in ids) {
            val episode = episodes.firstOrNull { it.id == id }
            PodcastDownloadManager.queueEpisodeDownload(
                id, forceWifiOnly = true, autoQueued = true,
                // v4.58 slice C: prefetch is auto work,
                // so the show's charging rule gates
                // its start exactly like auto-download.
                forceChargingOnly = episode
                    ?.sourceSubscriptionUrl
                    ?.let { subsByUrl[it]?.autoChargingOnly }
                    ?: false,
            )
        }
    }

    /**
     * Cap-held promotion (v3.84): a freed auto slot queues
     * the newest cap-held episodes whose subscription still
     * wants auto-download, under that subscription's Wi-Fi
     * rule and every global gate. Stale markers (auto off,
     * unsubscribed) are cleared, never queued.
     *
     * v4.37: a prefetch-only show (auto-download off,
     * backlog prefetch on) is NOT stale — its held
     * episode promotes Wi-Fi-only forced, exactly like
     * a prefetch queue, instead of losing the promise.
     */
    fun promoteCapHeld() {
        val engine = downloadEngine ?: return
        val episodes = PodcastDownloadManager.episodes.value
        val held = episodes.filter { it.capHeld }
        if (held.isEmpty()) return
        val prefetch = backlogPrefetchEnabled()
        val subsByUrl = _subscriptions.value.associateBy { it.url }
        val stale = held.filter { episode ->
            PodcastSubscriptionPlanner.capHeldStale(
                subsByUrl[episode.sourceSubscriptionUrl],
                prefetch,
            )
        }.map { it.id }.toSet()
        if (stale.isNotEmpty()) {
            PodcastDownloadManager.clearCapHeld(stale)
        }
        val currentEpisodes =
            PodcastDownloadManager.episodes.value
        val nowMs = System.currentTimeMillis()
        val ids = PodcastSubscriptionPlanner
            .capHeldPromotionIds(
                currentEpisodes,
                PodcastSubscriptionPlanner.autoActiveCount(
                    currentEpisodes,
                ),
                interestWeights =
                interestWeights(currentEpisodes, nowMs),
                nowMs = nowMs,
                subscriptions = _subscriptions.value,
            )
        for (id in ids) {
            val episode = PodcastDownloadManager.episodes.value
                .firstOrNull { it.id == id } ?: continue
            val sub = subsByUrl[episode.sourceSubscriptionUrl]
                ?: continue
            if (!sub.autoDownload) {
                // Prefetch-only promotion (v4.37):
                // Wi-Fi-only forced, auto gates apply.
                // v4.38: the battery-saver gate holds
                // here too — it is still a prefetch queue,
                // not auto-download; the held marker stays
                // for a later trigger, nothing is cleared.
                if (prefetch && prefetchBatteryAllows()) {
                    PodcastDownloadManager
                        .queueEpisodeDownload(
                            id, forceWifiOnly = true,
                            autoQueued = true,
                            forceChargingOnly =
                            sub.autoChargingOnly,
                        )
                }
                continue
            }
            when (
                PodcastSubscriptionPlanner.autoDownloadDecision(
                    sub, metered = engine.isMetered(),
                )
            ) {
                PodcastAutoDownload.OFF -> Unit
                PodcastAutoDownload.QUEUE ->
                    PodcastDownloadManager.queueEpisodeDownload(
                        id, autoQueued = true,
                        forceChargingOnly =
                        sub.autoChargingOnly,
                    )
                PodcastAutoDownload.QUEUE_WIFI_ONLY ->
                    PodcastDownloadManager.queueEpisodeDownload(
                        id, forceWifiOnly = true,
                        autoQueued = true,
                        forceChargingOnly =
                        sub.autoChargingOnly,
                    )
            }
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
                autoChargingOnly = sub.autoChargingOnly,
                autoMaxQueue = sub.autoMaxQueue,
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
        val current = _subscriptions.value
        val toAdd = podcastSubscriptionsToAdd(
            existingUrls = current.map { it.url }.toSet(),
            backup = restored,
        )
        // v4.27 restrictive merge: an existing subscription
        // keeps its title/seen/check state, but a backup
        // that is MORE restrictive wins on toggles —
        // auto-download off in the backup turns it off
        // here, and Wi-Fi-only on in the backup turns it
        // on here. A backup can never loosen either.
        // v4.28: strict rows only; duplicates merge
        // most-restrictive (auto AND, wifi OR), never
        // last-duplicate-wins loosening. Shared with the
        // preview/summary count (v4.42) so the number
        // shown is the merge that really runs.
        val backupByUrl = restrictiveBackupByUrl(restored)
        var restricted = 0
        val mergedExisting = current.map { existing ->
            val incoming = backupByUrl[existing.url]
                ?: return@map existing
            // v4.58 slice C: charging OR, queue
            // choice minimum — never loosened.
            val rules = restrictiveMergedAutoRules(
                BackupPodcastSubscription(
                    url = existing.url,
                    autoDownload = existing.autoDownload,
                    autoWifiOnly = existing.autoWifiOnly,
                    autoChargingOnly =
                        existing.autoChargingOnly,
                    autoMaxQueue = existing.autoMaxQueue,
                ),
                incoming,
            )
            val merged = existing.copy(
                autoDownload = rules.autoDownload,
                autoWifiOnly = rules.autoWifiOnly,
                autoChargingOnly = rules.autoChargingOnly,
                autoMaxQueue = rules.autoMaxQueue,
            )
            if (merged != existing) restricted++
            merged
        }
        if (toAdd.isEmpty() && restricted == 0) return 0
        save(
            mergedExisting + toAdd.map { sub ->
                PodcastSubscription(
                    url = sub.url,
                    autoDownload = sub.autoDownload,
                    autoWifiOnly = restrictiveBackupSubscription(sub).autoWifiOnly,
                    addedAtMs = sub.addedAtMs,
                    autoChargingOnly = sub.autoChargingOnly,
                    autoMaxQueue = PodcastSubscriptionPlanner
                        .normalizedAutoMaxQueue(
                            sub.autoMaxQueue,
                        ),
                )
            },
        )
        // v4.40: restrictions live-apply to work
        // already queued, exactly like the manual
        // toggles — auto-off dequeues auto episodes
        // (manual kept), Wi-Fi-on flags the rest.
        val changes = PodcastRestorePolicy.changes(
            current, mergedExisting,
        )
        for (url in changes.autoTurnedOff) {
            PodcastDownloadManager.dequeueAutoQueued(url)
        }
        for (url in changes.wifiTurnedOn) {
            PodcastDownloadManager.applyAutoWifiOnly(url)
        }
        for (url in changes.chargingTurnedOn) {
            PodcastDownloadManager
                .applyAutoChargingOnly(url)
        }
        // A lowered queue choice live-applies by
        // doing nothing: queued work is never
        // cancelled, the planner queues no more.
        if (changes.autoTurnedOff.isNotEmpty()) {
            promoteCapHeld()
            runBacklogPrefetch()
        }
        return toAdd.size
    }

    /**
     * Undo-restore toggle put-back (v4.43): set one
     * existing show's toggles back to what they were
     * before a restore tightened them. False when the
     * show is no longer subscribed — undo never
     * re-subscribes and never unsubscribes. Live
     * effects mirror the manual toggles: auto off
     * dequeues auto work, Wi-Fi-only on flags queued
     * episodes, Wi-Fi-only off clears that flag.
     */
    fun restoreToggleUndo(
        url: String,
        autoDownload: Boolean,
        autoWifiOnly: Boolean,
        autoChargingOnly: Boolean = false,
        autoMaxQueue: Int =
            PodcastSubscriptionPlanner.AUTO_MAX_QUEUE_DEFAULT,
    ): Boolean {
        val current = _subscriptions.value
            .firstOrNull { it.url == url } ?: return false
        val normalizedMax = PodcastSubscriptionPlanner
            .normalizedAutoMaxQueue(autoMaxQueue)
        if (current.autoDownload == autoDownload &&
            current.autoWifiOnly == autoWifiOnly &&
            current.autoChargingOnly == autoChargingOnly &&
            current.autoMaxQueue == normalizedMax
        ) {
            return true
        }
        save(_subscriptions.value.map { sub ->
            if (sub.url == url) {
                sub.copy(
                    autoDownload = autoDownload,
                    autoWifiOnly = autoWifiOnly,
                    autoChargingOnly = autoChargingOnly,
                    autoMaxQueue = normalizedMax,
                )
            } else {
                sub
            }
        })
        if (!autoDownload) {
            PodcastDownloadManager.dequeueAutoQueued(url)
            promoteCapHeld()
            runBacklogPrefetch()
        }
        if (autoWifiOnly) {
            PodcastDownloadManager.applyAutoWifiOnly(url)
        } else {
            PodcastDownloadManager.clearAutoWifiOnly(url)
        }
        // v4.58 slice C live effects mirror the
        // manual toggles; a queue choice put back
        // lower never cancels queued work, higher
        // promotes into the room.
        if (autoChargingOnly) {
            PodcastDownloadManager.applyAutoChargingOnly(url)
        } else {
            PodcastDownloadManager.clearAutoChargingOnly(url)
        }
        if (normalizedMax > current.autoMaxQueue) {
            promoteCapHeld()
            runBacklogPrefetch()
        }
        return true
    }

    /**
     * Delete played downloaded episode files — only with explicit
     * confirmation from the UI, only the candidates the planner
     * names. Episode entries, resume points and unplayed
     * downloads stay; library audio is never reachable here.
     */
    fun cleanupPlayed(
        confirmed: Boolean,
        selectedIds: Set<String>? = null,
    ): Int {
        if (!confirmed) return 0
        // v4.58 slice C: the review dialog confirms
        // a ticked selection; it is revalidated
        // against the CURRENT episode list here, so
        // only still-played downloaded files the
        // user ticked are deleted. Null keeps the
        // legacy whole-candidate behaviour for
        // callers with no review list.
        val candidates = if (selectedIds == null) {
            PodcastSubscriptionPlanner
                .playedCleanupCandidates(
                    PodcastDownloadManager.episodes.value,
                )
        } else {
            PodcastSubscriptionPlanner
                .playedCleanupSelection(
                    PodcastDownloadManager.episodes.value,
                    selectedIds,
                )
        }
        // Honest count (v3.15): only episodes whose file was
        // actually deleted, never every candidate.
        return candidates.count { episode ->
            PodcastDownloadManager.deleteDownloadedEpisode(
                episode.id, confirmed = true,
                // Played-cleanup is its own path
                // (v4.50 Core 5): no user-deleted
                // marker is set here.
                userDeleted = false,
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
object PodcastCheckRetryPolicy {
    const val MAX_RETRIES = 3
    fun shouldRetry(runAttemptCount: Int): Boolean =
        runAttemptCount < MAX_RETRIES
}

/**
 * Deferred Wi-Fi wake decision (v4.39 enhancement
 * candidate): arm only when at least one due show was
 * actually held back by the Wi-Fi rule. Nothing due or
 * everything allowed arms nothing, so the wake can
 * never become a polling loop.
 */
object PodcastWifiWakePolicy {
    fun shouldArm(dueCount: Int, allowedCount: Int): Boolean =
        dueCount > 0 && allowedCount < dueCount
}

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
        if (!app.downloadEngine.engineReady.value) {
            // v4.21: bounded retries; a permanently broken
            // engine init must not retry forever. The periodic
            // check remains the backstop.
            return if (PodcastCheckRetryPolicy.shouldRetry(
                    runAttemptCount,
                )
            ) Result.retry() else Result.success()
        }
        // Due only (v3.74): background work enforces the
        // cadence/backoff; checking everything here used to
        // re-hit healthy feeds early and burn a failing
        // feed's streak faster than its backoff allows.
        // Manual Check now still checks all, on the tap.
        try {
            PodcastSubscriptionManager.checkDueNow()
        } catch (e: CancellationException) {
            // v4.40: worker cancellation propagates.
            throw e
        } catch (_: Exception) {
            // Recorded per subscription already.
        }
        return Result.success()
    }
}

object PodcastCheckWork {

    private const val UNIQUE_WORK = "podcast-subscription-check"
    private const val RETRY_WORK = "podcast-subscription-retry"
    private const val WIFI_WAKE_WORK =
        "podcast-subscription-wifi-wake"

    /**
     * One bounded retry after a failed check, at the backed-off
     * delay the planner computed (v3.72), network required.
     * KEEP: repeated failures never stack wake-ups. A
     * KEEP-kept wake may fire before a later backed-off
     * retry time; that run checks only what is due and
     * re-arms this wake, so the chain never drops.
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

    /**
     * One deferred wake for Wi-Fi-deferred due shows
     * (v4.39 enhancement candidate): UNMETERED one-time
     * work, KEEP so repeated deferrals never stack
     * wake-ups. WorkManager holds it at no battery cost
     * until an unmetered network appears, then the same
     * worker re-runs the due check and every Wi-Fi /
     * backoff gate is re-read — captive Wi-Fi defers
     * again and the 12-hour periodic run stays the
     * backstop. Manual Check now is untouched.
     */
    fun scheduleWifiWake(context: Context) {
        val request = OneTimeWorkRequestBuilder<PodcastCheckWorker>()
            .setConstraints(
                Constraints.Builder()
                    .setRequiredNetworkType(NetworkType.UNMETERED)
                    .build(),
            )
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(
            WIFI_WAKE_WORK, ExistingWorkPolicy.KEEP, request,
        )
    }

    fun sync(context: Context, hasSubscriptions: Boolean) {
        val workManager = WorkManager.getInstance(context)
        if (!hasSubscriptions) {
            workManager.cancelUniqueWork(UNIQUE_WORK)
            workManager.cancelUniqueWork(RETRY_WORK)
            workManager.cancelUniqueWork(WIFI_WAKE_WORK)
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
