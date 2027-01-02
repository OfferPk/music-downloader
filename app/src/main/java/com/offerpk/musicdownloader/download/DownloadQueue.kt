package com.offerpk.musicdownloader.download

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.SettingsStore
import com.offerpk.musicdownloader.diagnostics.ErrorHistoryStore
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one shared download queue for all three engines (YouTube,
 * Facebook, TikTok). One download runs at a time; the rest wait in
 * line in the order they were asked for. Before this, each engine
 * ran on its own — three yt-dlp processes could run at once, and a
 * second call into the same engine orphaned the first job so it
 * could not even be cancelled.
 *
 * A task is finished when its engine's state reaches Done, Error or
 * Idle (cancelled). The engines set FetchingInfo synchronously when
 * a task starts, so a leftover Done/Error from the previous task is
 * never mistaken for this task finishing.
 *
 * While the queue is non-empty, [DownloadService] runs as a
 * foreground service so Android does not kill the process (and the
 * download with it) when the user leaves the app.
 */
object DownloadQueue {

    class Task(
        /** Which engine owns this task: "youtube", "facebook", "tiktok". */
        val owner: String,
        /** Short label for the notification before the title is known. */
        val label: String,
        val state: StateFlow<DownloadState>,
        /** Folders whose leftover .part files are cleaned on cancel/fail. */
        val cleanupDirs: List<File>,
        /**
         * Starts the download; must set FetchingInfo
         * synchronously. Receives this task (v4.34) so
         * the engine reads the gate grant from the task
         * itself at start time — an explicit tap that
         * upgraded the queued copy, or a grant that
         * expired while queued, is honoured exactly.
         * Throwing [GateBlockedException] before any
         * network work ejects the job back to held:
         * no CANCELLED history, no .part sweep.
         */
        val start: (Task) -> Unit,
        /** Cancels the running download and puts the state back to Idle. */
        val cancelActive: () -> Unit,
        /** Called when a still-queued task is removed by a cancel. */
        val onRemovedFromQueue: () -> Unit,
        /** Source URL, for the queue screen, retry and persistence. */
        val url: String = "",
        /**
         * Explicit Songs/Naat/Qawwali choice (share-sheet chip), so
         * retry and process-death restore keep the same routing.
         * Null = auto-classify as before.
         */
        val category: ContentCategory? = null,
        /** Per-job options snapshot (v3.38), opaque here. */
        val options: String? = null,
        /**
         * v4.32: explicit Download Now Anyway grant for
         * this job only. Var so an explicit tap on an
         * already-queued gated copy can upgrade it in
         * place instead of enqueueing a duplicate.
         * Automatic drain/Wi-Fi release never sets it.
         */
        var gateOverride: Boolean = false,
        var gateOverrideAtMs: Long = 0L,
        /**
         * v4.40: per-job Wi-Fi-only (automatic AI
         * pick). Var so an AI submit for an already
         * queued manual copy can tighten it in place.
         * A live explicit grant still exempts it.
         */
        var wifiOnly: Boolean = false,
        /**
         * v4.43: AI entry that queued this job, if
         * any. Var so an AI submit for an already
         * queued copy can tag it in place. Remove /
         * AI-off cancel exactly this origin; Wi-Fi
         * tightening touches exactly these jobs.
         */
        var aiOrigin: AiJobOrigin? = null,
        /**
         * v4.43: the user also asked for this job by
         * hand. A manual ask is untouchable by AI
         * Remove / AI-off / Wi-Fi tightening.
         */
        var manualAsk: Boolean = false,
        /**
         * v4.37: when this job's auto-retry backoff
         * timer fires (epoch ms), 0 when not waiting.
         * Display truth for the queue card countdown.
         * v4.45: persisted in the pending mirror with
         * [retryCount], so process death during the
         * backoff re-arms the same timer instead of
         * starting at once or losing the retry.
         */
        var retryAtMs: Long = 0L,
        /**
         * v4.45: auto retries already spent in this
         * failure run. Rides task, snapshot and the
         * pending mirror so the cap stays 3 in total
         * across process death; a fresh manual enqueue
         * carries 0 and earns a fresh budget.
         */
        var retryCount: Int = 0,
        /**
         * v4.57: known title at submit time (a
         * Search result's title), display state
         * only. Var so a re-submit that knows the
         * title can fill a queued copy that did
         * not ([markHeldLabel]); first known
         * wins, never cleared. It rides the task
         * so a gate eject / Wi-Fi park / pending
         * mirror keeps the same title the waiting
         * and held cards show. Never identity:
         * pairKey and every cancel/dedupe rule
         * ignore it.
         */
        var heldLabel: String? = null,
        /**
         * v4.43 cancel identity: assigned once at
         * enqueue; the same pair re-queued later is a
         * new generation, so a stale Cancel tap can
         * never cancel it.
         */
        var generation: Long = 0L,
        /**
         * Start-time gate recheck (v4.34): asked when
         * this job's turn comes, NOT at submit — gates
         * that closed while it queued (Wi-Fi dropped,
         * window ended, budget filled) block the start.
         * Returns the blocking gate or null. The queue
         * skips this entirely for a live explicit grant
         * (never ejected) and calls it for an expired
         * grant (gated again, job kept). Runs outside
         * the queue lock; a throw fails closed as a
         * Wi-Fi block so data is never spent on a guess.
         * Null = legacy job, no recheck.
         */
        val gateCheck: ((Task) -> DownloadGatePolicy.Block?)? =
            null,
        /**
         * Eject-to-held home (v4.34): called outside the
         * lock when [gateCheck] blocks this job, or
         * [start] throws [GateBlockedException]. The
         * engine parks the job in its waiting slot or
         * the held store with THIS task's own category
         * and options, and with no grant carried (an
         * expired grant never lands in the held line).
         * Eject is not cancel: no history row, no .part
         * sweep, the job is never dropped. If this
         * throws, the queue puts the job back at the
         * front of pending and retries later.
         */
        val onGateBlocked:
            ((Task, DownloadGatePolicy.Block) -> Unit)? = null,
        /**
         * Active Wi-Fi park (v4.39): Wi-Fi Only is on
         * and the connection went metered under this
         * RUNNING job. The engine stops its transfer
         * and publishes QueuedForWifi with THIS task's
         * exact url/category/options; the worker reads
         * that gate-held state as an eject — no history
         * row, no .part sweep, auto-resume on unmetered
         * through the waiting release. Returns false
         * when this task is no longer the engine's
         * running job (finished/cancelled in the race),
         * so a stale park can never stop the next job.
         * Null = legacy job, never parked.
         */
        val parkActiveForWifi: ((Task) -> Boolean)? = null,
    ) {
        /**
         * Exact output identities this task writes
         * (v4.50 Core 3), registered by the engine as
         * soon as the output id is known and before
         * its transfer starts — one per song, so a
         * playlist registers each entry as it begins
         * (a later entry's kept .part from an earlier
         * failure is never swept by cancelling an
         * earlier entry). The cancel sweep deletes a
         * partial only when its name matches one of
         * these; an empty set proves nothing and
         * sweeps no partial at all. Guarded by its
         * own lock: engines register from their
         * download thread, the queue reads at cancel.
         */
        private val outputIdentities =
            mutableSetOf<DownloadIntegrity.OutputIdentity>()

        fun registerOutputIdentity(
            identity: DownloadIntegrity.OutputIdentity,
        ) {
            synchronized(outputIdentities) {
                outputIdentities += identity
            }
        }

        fun outputIdentitySnapshot():
            Set<DownloadIntegrity.OutputIdentity> =
            synchronized(outputIdentities) {
                outputIdentities.toSet()
            }
    }

    /**
     * Thrown by a task's start hook when the gate
     * recheck blocks at the last moment (v4.34): the
     * queue ejects the job to held instead of recording
     * a cancel/failure. No network work may happen
     * before this throw — that is the point.
     */
    class GateBlockedException(
        val block: DownloadGatePolicy.Block,
    ) : Exception("gate blocked: $block")

    enum class JobStatus { ACTIVE, QUEUED, DONE, FAILED, CANCELLED }

    data class Snapshot(
        val owner: String,
        val label: String,
        val url: String,
        val status: JobStatus,
        val state: DownloadState,
        val category: ContentCategory? = null,
        /** Per-job options snapshot (v3.38), opaque here. */
        val options: String? = null,
        /** v4.32: explicit grant, for mirror + retry. */
        val gateOverride: Boolean = false,
        val gateOverrideAtMs: Long = 0L,
        /**
         * v4.36: this QUEUED card is really an
         * auto-retry backoff wait, not a place in
         * line — move-to-front must not offer itself
         * on it, and its label can say so honestly.
         */
        val retryWaiting: Boolean = false,
        /** v4.37: auto-retry fire time, 0 = unknown. */
        val retryAtMs: Long = 0L,
        /** v4.45: auto retries spent, for the mirror. */
        val retryCount: Int = 0,
        /** v4.40: per-job Wi-Fi-only, mirror + retry. */
        val wifiOnly: Boolean = false,
        /** v4.43: AI origin + manual ask, mirror + retry. */
        val aiOrigin: AiJobOrigin? = null,
        val manualAsk: Boolean = false,
        /** v4.43: terminal time for history rows. */
        val finishedAtMs: Long = 0L,
        /** v4.43: enqueue generation, cancel identity. */
        val generation: Long = 0L,
        /**
         * v4.57: known title, for the pending
         * mirror and a failed row's retry.
         * Display state only, never identity.
         */
        val heldLabel: String? = null,
    )

    /**
     * Active-job cancel identity (v4.43, Core 4):
     * owner + pair (url/category/options) + enqueue
     * generation. A queue-card or notification Cancel
     * names exactly this job; a stale/double tap after
     * the next job (even the same pair re-queued)
     * started is a no-op, never its cancel.
     */
    data class ActiveIdentity(
        val owner: String,
        val url: String,
        val category: ContentCategory?,
        val options: String?,
        val generation: Long,
    ) {
        fun matches(
            owner: String,
            url: String,
            category: ContentCategory?,
            options: String?,
            generation: Long,
        ): Boolean = generation > 0L &&
            this.owner == owner && this.url == url &&
            this.category == category &&
            this.options == options &&
            this.generation == generation
    }

    /**
     * Attempt-specific history truth (v4.44): a
     * terminal row records THIS attempt only when
     * owner + pair + enqueue generation all match.
     * An older attempt's row for the same pair must
     * never hide a new attempt's failure (the old
     * pair-only check did exactly that after an
     * auto-retry/manual re-queue).
     */
    fun alreadyRecordedForAttempt(
        rows: List<Snapshot>,
        owner: String,
        url: String,
        category: ContentCategory?,
        options: String?,
        generation: Long,
    ): Boolean = generation > 0L && rows.any {
        it.owner == owner && it.url == url &&
            it.category == category &&
            it.options == options &&
            it.generation == generation &&
            it.status != JobStatus.ACTIVE &&
            it.status != JobStatus.QUEUED
    }

    /** Which kind of job the notification is showing. */
    enum class ShownKind { ACTIVE, QUEUED, RETRY_WAITING }

    /**
     * Notification truth (v4.33): [queuedCount] and
     * [retryWaitingCount] count the jobs BEHIND the
     * shown one — the shown job never counts itself —
     * and [shownKind] says whether anything is actually
     * downloading or the queue is only waiting, so the
     * notification never claims "Downloading" over a
     * retry backoff. [state] is only meaningful when
     * [shownKind] is ACTIVE; a waiting job's engine
     * state belongs to some other (finished) job.
     */
    data class Status(
        val label: String,
        val state: DownloadState,
        val queuedCount: Int,
        val activeCount: Int = 0,
        val retryWaitingCount: Int = 0,
        val shownKind: ShownKind = ShownKind.ACTIVE,
        /** v4.43: shown ACTIVE job's cancel identity. */
        val activeIdentity: ActiveIdentity? = null,
    )

    /** Separate active/queued/retry counts, shown excluded. */
    data class StatusCounts(
        val activeCount: Int,
        val queuedCount: Int,
        val retryWaitingCount: Int,
        val shownKind: ShownKind,
    )

    /**
     * Pure count rule (v4.33): the shown job is the
     * first active, else first queued, else first
     * retry-waiting; queued/retry counts exclude the
     * shown job itself. Null when truly idle.
     */
    fun statusCounts(
        active: Int,
        pending: Int,
        retryWaiting: Int,
    ): StatusCounts? {
        val a = active.coerceAtLeast(0)
        val p = pending.coerceAtLeast(0)
        val r = retryWaiting.coerceAtLeast(0)
        return when {
            a > 0 -> StatusCounts(a, p, r, ShownKind.ACTIVE)
            p > 0 -> StatusCounts(
                0, p - 1, r, ShownKind.QUEUED,
            )
            r > 0 -> StatusCounts(
                0, 0, r - 1, ShownKind.RETRY_WAITING,
            )
            else -> null
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Any()
    private val pending = ArrayDeque<Task>()
    private val activeTasks = mutableListOf<Task>()
    private var workers = 0
    /** Max parallel downloads (distinct engines), set from Settings. */
    var maxConcurrent: Int = 2
        set(value) {
            field = value
            // v4.12: raising the cap wakes queued jobs now,
            // not at the next enqueue.
            refreshWorkers()
        }

    /** Spawn workers up to the cap while jobs wait. */
    fun refreshWorkers() {
        synchronized(lock) {
            if (pending.isEmpty()) return
            val wanted = maxConcurrent.coerceIn(1, 3)
            while (workers < wanted) {
                workers++
                runner = scope.launch { runLoop() }
            }
        }
    }
    /** Auto-retry failed jobs up to 3 times with backoff. */
    var autoRetry: Boolean = false

    /**
     * v4.27: a backoff retry may requeue only if the user
     * did not cancel it AND auto-retry is still on when
     * the wait ends. Turning the toggle off during the
     * wait stops that retry; the failed row stays in
     * history for a manual retry.
     */
    fun retryMayRequeue(
        autoRetryEnabled: Boolean,
        cancelled: Boolean,
    ): Boolean = autoRetryEnabled && !cancelled
    // Pair identity (v3.44): auto-retry budget and cancelled
    // backoffs belong to owner+url+category+options, so one
    // variant's success/failure/cancel never spends or
    // cancels the other variant of the same link.
    private val retryCounts = mutableMapOf<List<String?>, Int>()

    private fun pairKey(task: Task): List<String?> = listOf(
        task.owner, task.url, task.category?.name, task.options,
    )
    private var runner: Job? = null
    /** App context for recording failures into diagnostics history. */
    @Volatile
    private var appContext: Context? = null

    private val _status = MutableStateFlow<Status?>(null)

    /** Null when nothing is downloading or queued. The service watches this. */
    val status: StateFlow<Status?> = _status.asStateFlow()

    /**
     * Jobs in auto-retry backoff (v2.95): failed, waiting out
     * their delay before requeueing. They stay visible as
     * QUEUED snapshots so the pending mirror persists them —
     * process death during the backoff used to lose the retry
     * (and the failed link with it).
     */
    private val retryWaiting = mutableListOf<Task>()
    /** Pair keys whose backoff retry the user cancelled. */
    private val retryCancelled = mutableSetOf<List<String?>>()
    private val retryTokens =
        mutableMapOf<List<String?>, Long>()
    private var nextRetryToken = 0L
    private var nextTaskGeneration = 0L

    /**
     * Backoff runs beside the worker (v4.13), never
     * holding it: another engine's queued job starts
     * while this one waits out Retry-After.
     */
    private fun scheduleRetry(
        task: Task,
        delayMs: Long,
        count: Int,
    ) {
        val token = synchronized(lock) {
            task.retryAtMs =
                System.currentTimeMillis() + delayMs
            // v4.45: spent count on the task itself,
            // so the mirror line written from its
            // snapshot carries both backoff truths.
            task.retryCount = count
            retryWaiting.add(task)
            val next = ++nextRetryToken
            retryTokens[pairKey(task)] = next
            next
        }
        publishStatus()
        scope.launch {
            delay(delayMs)
            synchronized(lock) {
                if (retryTokens[pairKey(task)] != token) {
                    return@launch
                }
                retryTokens.remove(pairKey(task))
                if (task !in retryWaiting) return@launch
                retryWaiting.remove(task)
                task.retryAtMs = 0L
                val cancelled =
                    retryCancelled.remove(pairKey(task))
                if (retryMayRequeue(autoRetry, cancelled)) {
                    // v4.44: the retry is a NEW attempt —
                    // fresh generation, so a stale Cancel
                    // tap / old history row from the failed
                    // attempt can never act on it.
                    task.generation = ++nextTaskGeneration
                    pending.addLast(task)
                } else {
                    // Cancelled or toggle turned off during
                    // backoff: clear the budget so a later
                    // manual retry starts fresh (v4.27).
                    retryCounts.remove(pairKey(task))
                }
            }
            publishStatus()
            refreshWorkers()
        }
    }

    /** Settings for failed-history persistence (v2.95). */
    @Volatile
    private var settings: SettingsStore? = null
    private var lastPersistedFailed: String? = null
    // v4.25: last failed-row snapshot; progress publishes
    // with unchanged failed rows skip the full encode.
    private var lastFailedJobs:
        List<DownloadQueueUx.FailedJob>? = null
    private var lastEncodeDropped = 0
    private var persistenceInitialized = false

    private val _failedDroppedCount = MutableStateFlow(0)

    /** Oldest failed rows removed by the cap (v4.24). */
    val failedDroppedCount: StateFlow<Int> =
        _failedDroppedCount.asStateFlow()

    /**
     * Restore persisted failed jobs into history (v2.95) so
     * they can be retried after a restart, and mirror future
     * failed-history changes back to prefs. Safe to call once
     * at app start; a second call never duplicates rows.
     */
    fun initPersistence(settings: SettingsStore) {
        // Second call must not recount the same trim.
        if (persistenceInitialized) return
        persistenceInitialized = true
        this.settings = settings
        synchronized(lock) {
            _failedDroppedCount.value =
                settings.failedDroppedCount
        }
        val restored = DownloadQueueUx.decodeFailed(
            settings.failedDownloads,
        )
        synchronized(lock) {
            // Pair identity (v3.44): a restored Naat/Audio row
            // is not a duplicate of a Songs/Video row for the
            // same link already in history.
            val known = history.map {
                listOf(it.owner, it.url, it.category?.name, it.options)
            }.toMutableSet()
            // v4.26: known grows as rows restore, so a
            // persisted file with duplicate FAILED pairs
            // restores one row per pair, not duplicates.
            restored.filter {
                known.add(
                    listOf(
                        it.owner, it.url,
                        it.category?.name, it.options,
                    ),
                )
            }
                .forEach { job ->
                    history.add(
                        Snapshot(
                            job.owner,
                            job.label.ifBlank { job.owner },
                            job.url,
                            JobStatus.FAILED,
                            DownloadState.Error(job.message),
                            job.category,
                            job.options,
                            job.gateOverride,
                            job.gateOverrideAtMs,
                            wifiOnly = job.wifiOnly,
                            aiOrigin = job.aiOrigin,
                            manualAsk = job.manualAsk,
                            finishedAtMs = job.finishedAtMs,
                        ),
                    )
                }
            recordFailedDroppedLocked(trimHistoryLocked())
        }
        publishStatus()
    }

    /**
     * Restore a saved backoff job as failed history
     * only (v4.45 Core 3): auto-retry is off now (or
     * the saved backoff truth is corrupt), so the job
     * must not start by itself — but the link is never
     * lost; it stays manually retryable, exactly like
     * a failure restored from failed history. A pair
     * already live or already in history is not
     * duplicated. Returns true when a row was added.
     */
    fun restoreRetryAsFailed(
        job: DownloadQueueUx.PendingJob,
        message: String,
    ): Boolean {
        val added = synchronized(lock) {
            val pair = listOf(
                job.owner, job.url,
                job.category?.name, job.options,
            )
            val known = (activeTasks + pending +
                retryWaiting).any { pairKey(it) == pair } ||
                history.any {
                    listOf(
                        it.owner, it.url,
                        it.category?.name, it.options,
                    ) == pair
                }
            if (known) {
                false
            } else {
                history.add(
                    0,
                    Snapshot(
                        job.owner,
                        HeldJobLabel.clean(job.heldLabel)
                            ?: job.owner,
                        job.url,
                        JobStatus.FAILED,
                        DownloadState.Error(message),
                        job.category, job.options,
                        job.gateOverride,
                        job.gateOverrideAtMs,
                        wifiOnly = job.wifiOnly,
                        aiOrigin = job.aiOrigin,
                        manualAsk = job.manualAsk,
                        finishedAtMs =
                            System.currentTimeMillis(),
                        heldLabel =
                            HeldJobLabel.clean(
                                job.heldLabel,
                            ),
                    ),
                )
                recordFailedDroppedLocked(
                    trimHistoryLocked(),
                )
                true
            }
        }
        if (added) publishStatus()
        return added
    }

    private val _snapshots = MutableStateFlow<List<Snapshot>>(emptyList())
    /** Active + queued + finished jobs, for the Downloads screen. */
    val snapshots: StateFlow<List<Snapshot>> = _snapshots.asStateFlow()
    private val history = mutableListOf<Snapshot>()

    /**
     * History retention (v4.24): failed links are the
     * retryable record, so done/cancelled rows evict
     * first and the cap is 500, not 50 — a failed batch
     * no longer silently loses its oldest links.
     * Caller holds [lock].
     */
    /** Returns how many FAILED rows the cap removed. */
    private fun trimHistoryLocked(): Int {
        var droppedFailed = 0
        while (history.size > MAX_HISTORY) {
            val evict = history.indexOfLast {
                it.status != JobStatus.FAILED
            }.takeIf { it >= 0 } ?: history.lastIndex
            if (history[evict].status == JobStatus.FAILED) {
                droppedFailed++
            }
            history.removeAt(evict)
        }
        return droppedFailed
    }

    /** Caller holds [lock]. */
    private fun recordFailedDroppedLocked(dropped: Int) {
        if (dropped <= 0) return
        val next = _failedDroppedCount.value + dropped
        _failedDroppedCount.value = next
        settings?.failedDroppedCount = next
    }

    /** User saw the dropped-failed notice (v4.24). */
    fun dismissFailedDroppedNotice() {
        synchronized(lock) {
            _failedDroppedCount.value = 0
            settings?.failedDroppedCount = 0
        }
    }

    fun clearCompleted() {
        synchronized(lock) { history.removeAll { it.status == JobStatus.DONE } }
        publishStatus()
    }

    /**
     * Clear failed history only (one [owner]'s group, or all when
     * null). Active/queued jobs and their persisted pending lines
     * are untouched; cancelled/completed rows stay. Returns how
     * many rows were removed.
     */
    fun clearFailed(owner: String? = null): Int {
        val removed = synchronized(lock) {
            val before = history.size
            history.removeAll {
                it.status == JobStatus.FAILED &&
                    (owner == null || it.owner == owner)
            }
            // A cleared failure must not resurrect (v3.44): a
            // job in auto-retry backoff for the cleared owner
            // stops retrying too. Other owners' backoffs and
            // every active/queued job are untouched.
            val waiting = retryWaiting.filter {
                owner == null || it.owner == owner
            }
            waiting.forEach {
                retryWaiting.remove(it)
                retryCancelled.add(pairKey(it))
                retryCounts.remove(pairKey(it))
            }
            // Backoff stopped for good: spend marks
            // (v4.43), outside the lock below would
            // race the publish — spend is async anyway.
            spendAiTagMarks(waiting)
            before - history.size
        }
        if (owner == null) dismissFailedDroppedNotice()
        publishStatus() // v4.17 backoff-only clear too
        return removed
    }

    /**
     * Cancel only [owner]'s running download (v3.44, queue
     * screen active card). The old path called [cancel],
     * which also dropped that owner's queued and
     * retry-backoff jobs — tapping cancel on the running
     * song silently threw away every job behind it. Queued
     * jobs stay and start next as before. Returns false
     * when the owner has no running job in the queue.
     */
    fun cancelActive(owner: String): Boolean {
        val task = synchronized(lock) {
            activeTasks.firstOrNull { it.owner == owner }
        } ?: return false
        runCatching { task.cancelActive() }
        markAiUserCancelledTasks(listOf(task))
        publishStatus()
        return true
    }

    /** Cancel identity of a live task (v4.43). */
    fun identityOf(task: Task): ActiveIdentity =
        ActiveIdentity(
            task.owner, task.url, task.category,
            task.options, task.generation,
        )

    /**
     * Cancel ONLY the active job [identity] names
     * (v4.43, Core 4): owner + pair + generation must
     * all match a running task. A stale queue-card or
     * notification tap, a double tap, or the same pair
     * re-queued as a new generation is a no-op —
     * the next job is never cancelled by it.
     */
    fun cancelActiveExact(identity: ActiveIdentity): Boolean {
        val task = synchronized(lock) {
            activeTasks.firstOrNull {
                identity.matches(
                    it.owner, it.url, it.category,
                    it.options, it.generation,
                )
            }
        } ?: return false
        runCatching { task.cancelActive() }
        markAiUserCancelledTasks(listOf(task))
        publishStatus()
        return true
    }

    /**
     * Cancel only the downloads running right now,
     * across every engine (v4.37, the notification's
     * Cancel action). Queued jobs and auto-retry
     * backoff jobs survive and start in their turn —
     * the old notification button called [cancelAll]
     * and silently threw away everything behind the
     * running song. Nothing running = nothing
     * cancelled; the queued jobs still survive.
     * Returns how many running downloads were told
     * to cancel.
     */
    fun cancelActiveAll(): Int {
        val toCancel = synchronized(lock) {
            activeTasks.toList()
        }
        toCancel.forEach {
            runCatching { it.cancelActive() }
        }
        markAiUserCancelledTasks(toCancel)
        if (toCancel.isNotEmpty()) publishStatus()
        return toCancel.size
    }

    // ---- Session summary counts (v4.37) ----
    // Terminal outcomes since the queue last drained,
    // for the one coalesced completion notification.
    // Guarded by [lock]; consumed (and reset) by the
    // foreground service when the queue goes idle.
    private var sessionDone = 0
    private var sessionFailed = 0
    private var sessionCancelled = 0
    // Pairs counted failed this session: an auto-retry
    // that later succeeds must not leave the summary
    // claiming "1 done, 1 failed" for one song, and
    // repeated failed attempts of one pair count once.
    private val sessionFailedPairs =
        mutableSetOf<List<String?>>()

    /** Caller holds [lock]. */
    private fun recordSessionOutcomeLocked(
        status: JobStatus,
        pair: List<String?>,
    ) {
        when (status) {
            JobStatus.DONE -> {
                if (sessionFailedPairs.remove(pair)) {
                    sessionFailed--
                }
                sessionDone++
            }
            JobStatus.FAILED -> {
                if (sessionFailedPairs.add(pair)) {
                    sessionFailed++
                }
            }
            JobStatus.CANCELLED -> sessionCancelled++
            else -> Unit
        }
    }

    /**
     * Take the session counts and reset them (v4.37):
     * the next drain reports only its own session,
     * never a replay of the last one.
     */
    fun consumeSessionCounts():
        DownloadSummaryPolicy.SessionCounts =
        synchronized(lock) {
            val counts = DownloadSummaryPolicy.SessionCounts(
                done = sessionDone,
                failed = sessionFailed,
                cancelled = sessionCancelled,
            )
            sessionDone = 0
            sessionFailed = 0
            sessionCancelled = 0
            sessionFailedPairs.clear()
            counts
        }

    /**
     * Add failed-history rows that did not run as
     * their own queue task (v4.37: playlist entries
     * that failed inside the playlist task). Each row
     * keeps its own owner/url/category/options/label
     * so the queue screen can retry exactly that
     * song; a same-pair older FAILED row is replaced,
     * never duplicated. The history cap and its
     * dropped-count notice apply exactly as for task
     * failures, and rows persist through the normal
     * failed-history mirror. Session summary counts
     * are untouched: the playlist task itself is the
     * session outcome. Returns rows added.
     */
    fun addFailedHistoryRows(rows: List<Snapshot>): Int {
        val valid = rows.filter {
            it.status == JobStatus.FAILED &&
                it.url.isNotBlank() &&
                DownloadQueueUx.isKnownOwner(it.owner)
        }
        if (valid.isEmpty()) return 0
        synchronized(lock) {
            for (row in valid) {
                history.removeAll {
                    it.status == JobStatus.FAILED &&
                        it.owner == row.owner &&
                        it.url == row.url &&
                        it.category == row.category &&
                        it.options == row.options
                }
            }
            // Newest first, caller order preserved.
            history.addAll(0, valid)
            recordFailedDroppedLocked(trimHistoryLocked())
        }
        // Playlist-entry failures are terminal for
        // their pair (v4.43 mark spend).
        spendAiTagMarkPairs(
            valid.mapNotNull { row ->
                val id = youtubeVideoIdFromUrl(row.url)
                val category = row.category?.name
                if (id != null && category != null) {
                    id to category
                } else {
                    null
                }
            }.toSet(),
        )
        publishStatus()
        return valid.size
    }

    /**
     * Drop the history rows a retry is about to re-enqueue, so the
     * same failed/cancelled job cannot be retried twice from a
     * stale row. Matches owner+URL; active/queued jobs never match.
     */
    fun removeHistoryForRetry(jobs: List<Snapshot>): Int {
        if (jobs.isEmpty()) return 0
        // Pair identity (v3.39): retrying the Naat/Audio copy
        // of a link must not drop the Songs/Video failed row
        // of the same link from history.
        val keys = jobs.map {
            listOf(it.owner, it.url, it.category?.name, it.options)
        }.toSet()
        val removed = synchronized(lock) {
            val before = history.size
            history.removeAll {
                (it.status == JobStatus.FAILED ||
                    it.status == JobStatus.CANCELLED) &&
                    listOf(
                        it.owner, it.url,
                        it.category?.name, it.options,
                    ) in keys
            }
            before - history.size
        }
        if (removed > 0) publishStatus()
        return removed
    }

    /**
     * Remove one queued job by owner + URL (queue screen
     * Cancel/Pause). Owner-scoped (v2.96): the same URL can be
     * queued in two engines, and cancelling one engine's queued
     * job must never touch the other's — or the running job
     * that shares its engine state (see onRemovedFromQueue).
     */
    fun removeQueued(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
    ): Boolean {
        var removed: Task? = null
        synchronized(lock) {
            // Pair-exact (v3.99): cancelling the Naat card
            // never removes the Songs variant of the link.
            val task = pending.firstOrNull {
                it.owner == owner && it.url == url &&
                    it.category == category &&
                    it.options == options
            }
            if (task != null) { pending.remove(task); removed = task }
            if (removed == null) {
                // A job in auto-retry backoff is queued too
                // (v2.95): cancelling it stops the retry; the
                // failed row stays in history for manual retry.
                val waiting = retryWaiting.firstOrNull {
                    it.owner == owner && it.url == url &&
                        it.category == category &&
                        it.options == options
                }
                if (waiting != null) {
                    retryWaiting.remove(waiting)
                    retryCancelled.add(pairKey(waiting))
                    removed = waiting
                }
            }
        }
        // Callbacks run outside the lock and isolated: one
        // throwing callback must not skip the status publish.
        removed?.let { runCatching { it.onRemovedFromQueue() } }
        // Cancelled queued job spends its AI-tag mark
        // (v4.43) — no terminal history row exists here.
        removed?.let { spendAiTagMarks(listOf(it)) }
        // v4.45: a user-cancelled AI job fails its
        // entry terminally; it must not come back.
        removed?.let {
            markAiUserCancelledTasks(listOf(it))
        }
        publishStatus()
        return removed != null
    }

    /**
     * Move one queued job to the front of the line
     * (v4.36, queue screen): pair-exact — the Naat
     * card never moves the Songs variant of the same
     * link — and pending only. A job in auto-retry
     * backoff is NOT in line (its wait is a timer,
     * not a place), so it cannot move and returns
     * false; the running download is never touched
     * or interrupted, the moved job simply starts
     * next when its engine is free and its gates
     * pass at start time exactly as before. Already
     * at the front is a true no-op.
     */
    fun moveQueuedToFront(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
    ): Boolean {
        val moved = synchronized(lock) {
            val index = pending.indexOfFirst {
                it.owner == owner && it.url == url &&
                    it.category == category &&
                    it.options == options
            }
            when {
                index < 0 -> false
                index == 0 -> true
                else -> {
                    pending.addFirst(pending.removeAt(index))
                    true
                }
            }
        }
        if (moved) {
            publishStatus()
            refreshWorkers()
        }
        return moved
    }

    /**
     * Returns false when the same owner+URL is already active,
     * queued or in retry backoff (v3.16): re-sharing or
     * double-tapping a link used to queue a second identical
     * download behind the first.
     */
    fun enqueue(context: Context, task: Task): Boolean {
        appContext = context.applicationContext
        synchronized(lock) {
            val existing = (activeTasks + pending + retryWaiting)
                .map { pairKey(it) }
            if (QueueDedupe.isAlreadyQueued(
                    existing, task.owner, task.url,
                    task.category?.name, task.options,
                )
            ) {
                return false
            }
            // v3.98: a fresh manual enqueue earns a fresh
            // auto-retry budget. Auto-retry itself requeues via
            // pending.addLast directly, never through here, so
            // its count keeps climbing within one failure run.
            // v4.45: a restored backoff job carries its
            // spent count on the task; seed it instead of
            // clearing, so the cap stays 3 in total.
            if (task.retryCount > 0) {
                retryCounts[pairKey(task)] = task.retryCount
            } else {
                retryCounts.remove(pairKey(task))
            }
            // v4.11: the old cancel mark must not poison
            // this fresh manual job's auto-retry either.
            retryCancelled.remove(pairKey(task))
            // v4.43: fresh generation per enqueue.
            task.generation = ++nextTaskGeneration
            // v4.45: a restored backoff job re-enters
            // as visible retry-waiting (cancellable,
            // countdown truthful, mirror re-written),
            // never as an immediate start. The timer
            // fire re-checks auto-retry (toggle off =
            // failed history only) and the start-time
            // gate recheck runs when its turn comes.
            val retryWaitMs = task.retryAtMs -
                System.currentTimeMillis()
            if (retryWaitMs > 0L) {
                scheduleRetry(
                    task, retryWaitMs, task.retryCount,
                )
            } else {
                task.retryAtMs = 0L
                pending.addLast(task)
                val wanted = maxConcurrent.coerceIn(1, 3)
                while (workers < wanted) {
                    workers++
                    runner = scope.launch { runLoop() }
                }
            }
        }
        publishStatus()
        startService(context)
        return true
    }

    /** True while this exact pair is active or queued (v3.99). */
    fun isQueued(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
    ): Boolean =
        synchronized(lock) {
            QueueDedupe.isAlreadyQueued(
                (activeTasks + pending + retryWaiting)
                    .map { pairKey(it) },
                owner, url, category?.name, options,
            )
        }

    /**
     * Upgrade an already live pair to an explicit grant
     * (v4.32): the user tapped Download Now Anyway for a
     * job that was already queued gated, so the queued
     * copy itself gains the bypass (and its mirror line
     * gains the v3 grant) instead of a duplicate job.
     * Only an explicit caller may invoke this — drain
     * and Wi-Fi release never do. Returns true when a
     * live copy was upgraded.
     */
    fun upgradeGateOverride(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        atMs: Long = System.currentTimeMillis(),
    ): Boolean = synchronized(lock) {
        val task = (activeTasks + pending + retryWaiting)
            .firstOrNull {
                it.owner == owner && it.url == url &&
                    it.category == category &&
                    it.options == options
            } ?: return@synchronized false
        task.gateOverride = true
        task.gateOverrideAtMs = atMs
        true
    }.also { if (it) publishStatus() }

    /**
     * Tighten an already live pair to per-job
     * Wi-Fi-only (v4.40): an automatic AI submit for
     * a link already queued manually must not leave
     * the queued copy free to spend mobile data.
     * Only ever sets the flag, never clears it.
     */
    fun markWifiOnly(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
    ): Boolean = synchronized(lock) {
        val task = (activeTasks + pending + retryWaiting)
            .firstOrNull {
                it.owner == owner && it.url == url &&
                    it.category == category &&
                    it.options == options
            } ?: return@synchronized false
        task.wifiOnly = true
        true
    }.also { if (it) publishStatus() }

    /**
     * Tag an already live pair with its AI origin
     * (v4.43): an AI submit for a copy already queued
     * (manual or restored) records which AI entry it
     * also satisfies, so Remove can find it — while
     * [markManualAsk] still protects a manual copy.
     * First origin wins; never clears.
     */
    fun markAiOrigin(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        origin: AiJobOrigin,
    ): Boolean = synchronized(lock) {
        val task = (activeTasks + pending + retryWaiting)
            .firstOrNull {
                it.owner == owner && it.url == url &&
                    it.category == category &&
                    it.options == options
            } ?: return@synchronized false
        if (task.aiOrigin == null) task.aiOrigin = origin
        true
    }.also { if (it) publishStatus() }

    /**
     * Record the user's own ask on an already live
     * pair (v4.43): from now on AI Remove / AI-off /
     * Wi-Fi tightening must not touch this job.
     */
    fun markManualAsk(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
    ): Boolean = synchronized(lock) {
        val task = (activeTasks + pending + retryWaiting)
            .firstOrNull {
                it.owner == owner && it.url == url &&
                    it.category == category &&
                    it.options == options
            } ?: return@synchronized false
        task.manualAsk = true
        true
    }.also { if (it) publishStatus() }

    /**
     * Carry spent auto retries into an already live
     * pair (v4.45): a restored backoff submit that
     * finds its pair queued must not reset the cap.
     * Only ever raises the count, never lowers it.
     */
    fun markRetryCount(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        count: Int,
    ): Boolean = synchronized(lock) {
        val task = (activeTasks + pending + retryWaiting)
            .firstOrNull {
                it.owner == owner && it.url == url &&
                    it.category == category &&
                    it.options == options
            } ?: return@synchronized false
        if (count > task.retryCount) {
            task.retryCount = count
            retryCounts[pairKey(task)] = count
        }
        true
    }.also { if (it) publishStatus() }

    /**
     * Fill a known title into an already live pair
     * (v4.57): a Search re-submit of a job queued
     * from a plain link names the song, so its
     * waiting/held card can too. First known title
     * wins; a blank label changes nothing, and the
     * label never creates, splits or cancels a job.
     */
    fun markHeldLabel(
        owner: String,
        url: String,
        category: ContentCategory? = null,
        options: String? = null,
        heldLabel: String?,
    ): Boolean {
        val clean = HeldJobLabel.clean(heldLabel)
            ?: return false
        return synchronized(lock) {
            val task = (activeTasks + pending +
                retryWaiting).firstOrNull {
                it.owner == owner && it.url == url &&
                    it.category == category &&
                    it.options == options
            } ?: return@synchronized false
            if (task.heldLabel == null) {
                task.heldLabel = clean
            }
            true
        }.also { if (it) publishStatus() }
    }

    /**
     * Cancel exactly the job(s) one AI entry queued
     * (v4.43; active since v4.50 Core 4): pending,
     * auto-retry backoff AND the running task whose
     * persisted AI origin matches and which carry no
     * manual ask. Remove/delete used to leave the
     * running copy to finish and land the deleted
     * song. A manual copy of the same song and
     * another category's copy stay untouched, and
     * no user-cancel verdict is recorded here — the
     * REMOVED/tombstone verdict already stands.
     * Returns how many jobs were cancelled.
     */
    fun cancelAiQueued(origin: AiJobOrigin): Int =
        cancelAiQueuedMatching(
            includeActive = true,
        ) { it.aiOrigin == origin }

    /**
     * AI-off (v4.43): cancel every queued AI job.
     * The running download stays untouched, exactly
     * as the AI-off wording promises.
     */
    fun cancelAllAiQueued(): Int =
        cancelAiQueuedMatching(
            includeActive = false,
        ) { it.aiOrigin != null }

    private fun cancelAiQueuedMatching(
        includeActive: Boolean,
        match: (Task) -> Boolean,
    ): Int {
        val removed = mutableListOf<Task>()
        val toCancelActive: List<Task>
        synchronized(lock) {
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val task = iterator.next()
                if (match(task) && !task.manualAsk) {
                    removed.add(task)
                    iterator.remove()
                }
            }
            val waiting = retryWaiting.filter {
                match(it) && !it.manualAsk
            }
            waiting.forEach {
                retryWaiting.remove(it)
                retryCancelled.add(pairKey(it))
                removed.add(it)
            }
            // Snapshot only — the engine callback runs
            // outside the lock, like cancelAll.
            toCancelActive = if (includeActive) {
                activeTasks.filter {
                    match(it) && !it.manualAsk
                }
            } else {
                emptyList()
            }
        }
        removed.forEach {
            runCatching { it.onRemovedFromQueue() }
        }
        toCancelActive.forEach {
            runCatching { it.cancelActive() }
        }
        val cancelled = removed + toCancelActive
        if (cancelled.isNotEmpty()) {
            spendAiTagMarks(cancelled)
            publishStatus()
        }
        return cancelled.size
    }

    /**
     * Wi-Fi-only turned ON (v4.43): every live AI job
     * (queued, backoff, running) that was queued
     * while the rule was off takes the per-job
     * Wi-Fi-only flag now, retroactively. Manual
     * copies are untouched, and a live Download Now
     * Anyway grant is preserved exactly — the flag
     * lands under it and applies when it expires.
     * Queued jobs then park at their start-time gate
     * recheck; a running job parks through the
     * active-park confirm. Returns jobs tightened.
     */
    fun tightenAiWifiOnly(): Int {
        val tightened = synchronized(lock) {
            var count = 0
            (activeTasks + pending + retryWaiting)
                .forEach { task ->
                    if (task.aiOrigin != null &&
                        !task.manualAsk && !task.wifiOnly
                    ) {
                        task.wifiOnly = true
                        count++
                    }
                }
            count
        }
        if (tightened > 0) publishStatus()
        return tightened
    }

    /**
     * Spend pending AI-tag marks for jobs that ended
     * failed/cancelled (v4.43): exact (videoId,
     * category) pairs only, off the caller's thread.
     * A mark whose download died must not tag a later
     * manual download of the same pair.
     */
    internal fun spendAiTagMarks(tasks: Collection<Task>) {
        spendAiTagMarkPairs(
            tasks.filter { it.owner == "youtube" }
                .mapNotNull { task ->
                    val id = youtubeVideoIdFromUrl(task.url)
                    val category = task.category?.name
                    if (id != null && category != null) {
                        id to category
                    } else {
                        null
                    }
                }.toSet(),
        )
    }

    internal fun spendAiTagMarkPairs(
        pairs: Set<Pair<String, String>>,
    ) {
        if (pairs.isEmpty()) return
        val ctx = appContext ?: return
        val atMs = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            runCatching {
                com.offerpk.musicdownloader.data
                    .PendingAiTagMarksStore(ctx)
                    .spend(pairs, atMs)
            }
        }
    }

    /**
     * User terminal cancel of AI queue jobs
     * (v4.45, Core 7): fail exactly those AI
     * entries (aiOrigin present, no manual ask)
     * so AI never re-queues a pick the user
     * cancelled — queued, held, waiting and
     * active alike. No tombstone, no taste
     * penalty. The AI-off bulk cancel and AI
     * Remove paths never call this; they keep
     * their own verdicts. Off the caller's
     * thread, like the mark spend above.
     */
    internal fun markAiUserCancelled(
        origins: Collection<AiJobOrigin>,
        // Held/waiting cancels can arrive after a
        // restart before any enqueue set appContext;
        // the engine passes its own context then.
        context: Context? = null,
    ) {
        val clean = origins.toSet()
        if (clean.isEmpty()) return
        val ctx = context?.applicationContext
            ?: appContext ?: return
        scope.launch(Dispatchers.IO) {
            runCatching {
                com.offerpk.musicdownloader.ai
                    .AiSongsStore(ctx)
                    .markUserCancelled(clean)
            }
        }
    }

    /** Eligible origins of user-cancelled tasks. */
    internal fun markAiUserCancelledTasks(
        tasks: Collection<Task>,
    ) {
        markAiUserCancelled(
            tasks.mapNotNull { task ->
                com.offerpk.musicdownloader.ai
                    .AiSongsPolicy.userCancelOrigin(
                        task.aiOrigin, task.manualAsk,
                    )
            },
        )
    }

    /** Any running job carrying its own Wi-Fi rule. */
    fun hasActiveWifiOnlyJob(): Boolean =
        synchronized(lock) {
            activeTasks.any {
                it.wifiOnly && !gateOverrideLive(it)
            }
        }

    /**
     * Downloads running right now (all engines). The data saver
     * splits the global speed cap across this many downloads.
     */
    fun activeCount(): Int = synchronized(lock) { activeTasks.size }

    /** True while [owner] has a running or queued download. */
    fun isBusy(owner: String): Boolean = synchronized(lock) {
        activeTasks.any { it.owner == owner } ||
            pending.any { it.owner == owner } ||
            retryWaiting.any { it.owner == owner }
    }

    /**
     * Cancel [owner]'s running download and drop its queued ones.
     * Returns false when the owner had nothing in the queue.
     */
    fun cancel(owner: String): Boolean {
        val removed = mutableListOf<Task>()
        var toCancel: Task? = null
        synchronized(lock) {
            val iterator = pending.iterator()
            while (iterator.hasNext()) {
                val task = iterator.next()
                if (task.owner == owner) {
                    removed.add(task)
                    iterator.remove()
                }
            }
            toCancel = activeTasks.firstOrNull { it.owner == owner }
            val waiting = retryWaiting.filter { it.owner == owner }
            waiting.forEach {
                retryWaiting.remove(it)
                retryCancelled.add(pairKey(it))
                removed.add(it)
            }
        }
        removed.forEach {
            runCatching { it.onRemovedFromQueue() }
        }
        spendAiTagMarks(removed)
        toCancel?.let { runCatching { it.cancelActive() } }
        markAiUserCancelledTasks(
            removed + listOfNotNull(toCancel),
        )
        publishStatus()
        return removed.isNotEmpty() || toCancel != null
    }

    /**
     * Cancel everything, queued included. No longer
     * the notification button (v4.37: that is
     * [cancelActiveAll], current only); kept for
     * explicit whole-queue cancels.
     */
    fun cancelAll() {
        val removed: List<Task>
        val toCancel: List<Task>
        synchronized(lock) {
            removed = pending.toList() + retryWaiting.toList()
            retryWaiting.forEach {
                retryCancelled.add(pairKey(it))
            }
            retryWaiting.clear()
            pending.clear()
            // Snapshot only — no engine callback runs under
            // the lock (v2.98). The extra active tasks used to
            // be cancelled inside synchronized(lock): their
            // callbacks flip engine state to Idle, which wakes
            // queue workers that immediately need this lock,
            // and one throwing callback would have aborted
            // cancelAll with pending already cleared — queued
            // jobs dropped, the rest never cancelled, removed
            // jobs never notified.
            toCancel = activeTasks.toList()
        }
        removed.forEach {
            runCatching { it.onRemovedFromQueue() }
        }
        spendAiTagMarks(removed)
        toCancel.forEach {
            runCatching { it.cancelActive() }
        }
        markAiUserCancelledTasks(removed + toCancel)
        publishStatus()
    }

    /**
     * Cancel every QUEUED job only (v4.34, queue screen
     * "Cancel all queued"): pending plus auto-retry
     * backoff jobs leave, the running download is never
     * touched, and nothing is deleted — history rows,
     * finished files and kept .part resume bytes all
     * stay exactly as they were. Callbacks run outside
     * the lock, each isolated. Returns how many queued
     * jobs were removed.
     */
    fun cancelQueued(): Int {
        val removed: List<Task>
        synchronized(lock) {
            removed = pending.toList() + retryWaiting.toList()
            retryWaiting.forEach {
                retryCancelled.add(pairKey(it))
            }
            retryWaiting.clear()
            pending.clear()
        }
        removed.forEach {
            runCatching { it.onRemovedFromQueue() }
        }
        spendAiTagMarks(removed)
        markAiUserCancelledTasks(removed)
        publishStatus()
        return removed.size
    }

    /** Queued + retry-backoff jobs, for the confirm count. */
    fun queuedCount(): Int = synchronized(lock) {
        pending.size + retryWaiting.size
    }

    /**
     * Foreground-service re-arm decision (v4.34): when
     * the app comes back to the foreground, the service
     * must come up again if either queue still has work
     * — Android may have stopped it while the app was
     * away, leaving a running download unprotected.
     */
    fun shouldRearmForeground(
        songQueueActive: Boolean,
        podcastQueueActive: Boolean,
        // v4.39: the updater lane rides the same
        // service; an updater-only transfer whose
        // service Android stopped must re-arm too,
        // exactly like a song/podcast queue.
        updaterLaneActive: Boolean = false,
    ): Boolean = songQueueActive || podcastQueueActive ||
        updaterLaneActive

    /**
     * Park every RUNNING job for Wi-Fi (v4.39), after
     * the engine's flap-confirm recheck said Wi-Fi
     * Only + metered still hold. A job with a live
     * explicit grant is exempt and keeps running on
     * metered data, as the user ordered. Each park
     * callback is revalidated against the live active
     * list right before it runs and isolated: one
     * engine refusing/throwing never parks or stops
     * another engine's job. Queued jobs are untouched
     * here — their start-time gate recheck already
     * holds them. Returns how many jobs parked.
     */
    fun parkActiveForWifi(
        globalWifiOnly: Boolean = true,
    ): Int {
        val candidates = synchronized(lock) {
            activeTasks.filter {
                it.parkActiveForWifi != null &&
                    // v4.40: park only a job the rule
                    // covers — global Wi-Fi Only, or
                    // this job's own AI Wi-Fi flag.
                    (globalWifiOnly || it.wifiOnly) &&
                    !gateOverrideLive(it)
            }
        }
        var parked = 0
        for (task in candidates) {
            val stillActive = synchronized(lock) {
                task in activeTasks &&
                    (globalWifiOnly || task.wifiOnly) &&
                    !gateOverrideLive(task)
            }
            if (!stillActive) continue
            val didPark = runCatching {
                task.parkActiveForWifi?.invoke(task) == true
            }.getOrDefault(false)
            if (didPark) parked++
        }
        if (parked > 0) publishStatus()
        return parked
    }

    /**
     * True while this task's explicit grant is live
     * right now (v4.34): read from the task at start
     * time, expiry included.
     */
    fun gateOverrideLive(
        task: Task,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean = DownloadQueueUx.effectiveGateOverride(
        task.gateOverride, task.gateOverrideAtMs, nowMs,
    )

    /**
     * Pick the next task to run (v4.34 gate recheck):
     * pending is scanned in queue order outside the
     * lock; gate-blocked non-override jobs eject back
     * to held through their own callback, and the first
     * eligible job whose engine is free is claimed.
     * A live grant is never ejected; an expired grant
     * is gated again and its job kept. Callbacks never
     * run under the lock, a throwing gate check fails
     * closed, and a throwing eject callback puts that
     * job back at the front of pending — the worker
     * never sticks and no job is ever lost here.
     */
    private suspend fun selectNextTask(): Task? {
        val candidates: List<Task>
        val busyOwners: Set<String>
        synchronized(lock) {
            if (activeTasks.size >=
                maxConcurrent.coerceIn(1, 3)
            ) {
                // No slot: no scan, no eject. A running
                // download is never killed; only the
                // next start rechecks its gates.
                return null
            }
            candidates = pending.toList()
            busyOwners = activeTasks.map { it.owner }.toSet()
        }
        if (candidates.isEmpty()) return null
        val nowMs = System.currentTimeMillis()
        // Evaluate lazily in queue order and stop at the
        // first claimable job: jobs behind it recheck at
        // their own start, and a long queue never pays
        // a full gate evaluation per scan.
        val evaluated = mutableListOf<
            QueueGateSelection.Candidate>()
        for (task in candidates) {
            val block = when {
                task.gateCheck == null -> null
                gateOverrideLive(task, nowMs) -> null
                else -> try {
                    task.gateCheck.invoke(task)
                } catch (e: kotlinx.coroutines
                    .CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Fail closed: held is recoverable,
                    // spent mobile data is not.
                    DownloadGatePolicy.Block.WIFI
                }
            }
            evaluated.add(
                QueueGateSelection.Candidate(
                    owner = task.owner,
                    block = block,
                    ejectable = task.onGateBlocked != null,
                ),
            )
            if (block == null && task.owner !in busyOwners) {
                break
            }
        }
        val selection = QueueGateSelection.select(
            evaluated, busyOwners, slotAvailable = true,
        )
        val ejectTasks = mutableListOf<Pair<Task,
            DownloadGatePolicy.Block>>()
        var claimed: Task? = null
        synchronized(lock) {
            // Revalidate under the lock: a job cancelled
            // or upgraded to a live grant while gates
            // were evaluated outside it must not eject.
            selection.ejectIndices.forEach { index ->
                val task = candidates[index]
                val block = evaluated[index].block
                if (block != null && task in pending &&
                    !gateOverrideLive(task)
                ) {
                    pending.remove(task)
                    ejectTasks.add(task to block)
                }
            }
            val claimIndex = selection.claimIndex
            if (claimIndex != null) {
                val task = candidates[claimIndex]
                if (task in pending &&
                    activeTasks.size <
                    maxConcurrent.coerceIn(1, 3) &&
                    activeTasks.none { it.owner == task.owner }
                ) {
                    pending.remove(task)
                    activeTasks.add(task)
                    claimed = task
                }
            }
        }
        var ejectFailed = false
        ejectTasks.forEach { (task, block) ->
            val parked = runCatching {
                task.onGateBlocked?.invoke(task, block)
            }.isSuccess && task.onGateBlocked != null
            if (!parked) {
                // Never lose the job: back to the front
                // of pending, retried on a later scan.
                synchronized(lock) {
                    if (task !in pending &&
                        task !in activeTasks &&
                        task !in retryWaiting
                    ) {
                        pending.addFirst(task)
                    }
                }
                ejectFailed = true
            }
        }
        if (ejectTasks.isNotEmpty()) publishStatus()
        if (claimed == null && ejectFailed) {
            // Bounded retry pace: a persistently failing
            // held-save must not spin the worker.
            delay(500)
        }
        return claimed
    }

    private suspend fun runLoop() {
        while (true) {
            // v4.34: gate recheck at start time. Pending
            // is scanned in order, blocked non-override
            // jobs eject back to held, the first eligible
            // job (one active per engine, up to
            // maxConcurrent engines; v4.06 lowering the
            // cap takes effect for the next task) runs.
            val task = selectNextTask()
            if (task == null) {
                // v3.98: pending-check and workers-- in ONE lock.
                // Split locks let an enqueue slip between them:
                // it saw workers>=wanted, started no worker, and
                // this worker then exited — job stranded forever.
                val moreWaiting = synchronized(lock) {
                    if (pending.isEmpty()) workers--
                    pending.isNotEmpty()
                }
                if (moreWaiting) {
                    delay(500)
                    continue
                }
                break
            }
            // Per-task containment (v4.10): a Throwable
            // anywhere in this task's handling must not
            // kill the worker, leak the workers count, or
            // leave the owner busy forever. Cancellation
            // still propagates after cleanup.
            var retryScheduled = false
            var terminalDone = false
            try {
                publishStatus()
                // When this task started writing (v3.36): a
                // cancel may only sweep partials touched from
                // here on, never another song's kept resume.
                val taskStartMs = System.currentTimeMillis()
                // Terminal guard (v2.96): engines share one state flow,
                // so a leftover Done/Error/Idle from the previous task
                // of the same engine must not finish this task before
                // it even starts (the second same-source download used
                // to look instantly complete while really running
                // orphaned). The watcher only accepts a terminal state
                // after this task has shown a non-terminal state, or a
                // brand-new terminal instance.
                val watcher = DownloadQueueGuard.TerminalWatcher(
                    task.state.value,
                )
                var startFailed = false
                var startFailure: DownloadState.Error? = null
                var gateBlocked: DownloadGatePolicy.Block? =
                    null
                try {
                    task.start(task)
                } catch (e: GateBlockedException) {
                    // v4.34 last-moment gate recheck: the
                    // gate closed between claim and start
                    // (or the grant expired). Eject to
                    // held below — not a cancel, so no
                    // CANCELLED history and no .part
                    // sweep, and cancelActive never runs.
                    gateBlocked = e.block
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    // v4.24: an Error (missing class/native
                    // lib) is a failed download with a
                    // retryable history row, not a silent
                    // Cancelled row or a dead worker.
                    startFailed = true
                    startFailure = DownloadState.Error(
                        appContext?.getString(
                            R.string.err_download_generic,
                        ) ?: "Download could not finish — " +
                            "try again, or try another " +
                            "song. Details has the " +
                            "technical reason.",
                        "queue start failure: " +
                            e.javaClass.simpleName,
                    )
                    // Isolated: a throwing cancel must not kill
                    // this worker and strand the queue.
                    runCatching { task.cancelActive() }
                }
                val ejectedBlock = gateBlocked
                if (ejectedBlock != null) {
                    synchronized(lock) {
                        activeTasks.remove(task)
                    }
                    val parked = task.onGateBlocked != null &&
                        runCatching {
                            task.onGateBlocked.invoke(
                                task, ejectedBlock,
                            )
                        }.isSuccess
                    if (!parked) {
                        // No held home / callback failed:
                        // the job goes back to the front
                        // of pending, never dropped, at a
                        // bounded retry pace.
                        synchronized(lock) {
                            if (task !in pending &&
                                task !in activeTasks &&
                                task !in retryWaiting
                            ) {
                                pending.addFirst(task)
                            }
                        }
                        publishStatus()
                        delay(500)
                    } else {
                        publishStatus()
                    }
                    continue
                }
                // Stall watchdog (v4.24): poll the shared
                // state; a progress signature unchanged for
                // the cap ends this job as a retryable
                // Error (.part kept by the failed path
                // below) instead of holding its engine —
                // and every job behind it — forever.
                val stallWatcher =
                    DownloadQueueGuard.StallWatcher()
                var lastPublished: DownloadState? = null
                var terminal: DownloadState? = startFailure
                var watchdogFired = false
                while (terminal == null) {
                    val state = task.state.value
                    if (state != lastPublished) {
                        lastPublished = state
                        publishStatus()
                    }
                    when {
                        watcher.accept(
                            state, force = startFailed,
                        ) -> terminal = state
                        stallWatcher.observe(
                            state,
                            System.currentTimeMillis(),
                        ) -> {
                            watchdogFired = true
                            runCatching { task.cancelActive() }
                            terminal = DownloadState.Error(
                                appContext?.getString(
                                    R.string
                                        .download_stalled_retry,
                                ) ?: "The download stopped " +
                                    "moving, so it was paused " +
                                    "safely. Your downloaded " +
                                    "part is kept; please tap " +
                                    "Retry to continue it.",
                                "queue-watchdog: no " +
                                    "progress, timeout; " +
                                    ".part kept",
                            )
                        }
                        else -> delay(500)
                    }
                }
                val terminalState: DownloadState = terminal!!
                terminalDone =
                    terminalState is DownloadState.Done
                if (DownloadQueueGuard.isGateHeld(terminalState)) {
                    // v4.34 eject finish: the engine parked
                    // this job back to held (playlist
                    // pre-fetch recheck). Not a cancel and
                    // not a failure — no history row, no
                    // .part sweep, no auto-retry. The
                    // finally below frees the engine.
                    publishStatus()
                    continue
                }
                synchronized(lock) {
                    if (terminalState is DownloadState.Done ||
                        terminalState is DownloadState.Error
                    ) {
                        // v3.54 success clears the same job's
                        // older Failed entry; v4.26 a fresh
                        // failure replaces it too, so auto-
                        // retry cannot pile duplicate FAILED
                        // rows for one pair against the cap.
                        // A different category/options row
                        // stays (pair identity).
                        history.removeAll {
                            it.status == JobStatus.FAILED &&
                                it.owner == task.owner &&
                                it.url == task.url &&
                                it.category == task.category &&
                                it.options == task.options
                        }
                    }
                    history.add(
                        0,
                        Snapshot(
                            task.owner, task.label, task.url,
                            when (terminalState) {
                                is DownloadState.Done -> JobStatus.DONE
                                is DownloadState.Error -> JobStatus.FAILED
                                else -> JobStatus.CANCELLED
                            },
                            terminalState,
                            task.category,
                            task.options,
                            task.gateOverride,
                            task.gateOverrideAtMs,
                            wifiOnly = task.wifiOnly,
                            aiOrigin = task.aiOrigin,
                            manualAsk = task.manualAsk,
                            finishedAtMs =
                                System.currentTimeMillis(),
                            // v4.44: attempt identity on
                            // the history row itself.
                            generation = task.generation,
                            heldLabel = task.heldLabel,
                        ),
                    )
                    recordFailedDroppedLocked(
                        trimHistoryLocked(),
                    )
                    recordSessionOutcomeLocked(
                        pair = pairKey(task),
                        status = when (terminalState) {
                            is DownloadState.Done ->
                                JobStatus.DONE
                            is DownloadState.Error ->
                                JobStatus.FAILED
                            else -> JobStatus.CANCELLED
                        },
                    )
                }
                publishStatus()
                if (terminalState is DownloadState.Error) {
                    // Persistent diagnostics history (v2.46): record the
                    // failure so it survives process death. The store
                    // scrubs links/paths/tokens before storage and caps
                    // the history; recording runs off the main thread and
                    // must never break the queue.
                    val ctx = appContext
                    if (ctx != null) {
                        scope.launch(Dispatchers.IO) {
                            runCatching {
                                ErrorHistoryStore.record(
                                    ctx,
                                    task.owner,
                                    terminalState.message,
                                    terminalState.details,
                                )
                            }
                        }
                    }
                }
                if (terminalState is DownloadState.Done && task.url.isNotBlank()) {
                    // A success clears the auto-retry budget, so a much
                    // later failure of the same link retries afresh.
                    synchronized(lock) { retryCounts.remove(pairKey(task)) }
                }
                if (terminalState !is DownloadState.Done) {
                    // The short wait lets the killed yt-dlp process
                    // actually stop writing before anything is swept or
                    // the next download starts in the same folder.
                    delay(PART_CLEANUP_DELAY_MS)
                    val now = System.currentTimeMillis()
                    withContext(Dispatchers.IO) {
                        if (terminalState is DownloadState.Idle) {
                            // Cancelled by the user: remove THIS
                            // task's half-written .part files now
                            // (v3.36 — other songs' kept resume
                            // bytes in the same folders survive;
                            // v4.50 — by exact registered output
                            // identity, never time-window alone).
                            sweepCancelPartFiles(
                                task.cleanupDirs, taskStartMs, now,
                                otherActive = synchronized(lock) {
                                    activeTasks.any { it !== task }
                                },
                                identities = task
                                    .outputIdentitySnapshot(),
                            )
                        } else {
                            // Failed: KEEP the .part files. A retry (auto
                            // or manual) or a process-death restore
                            // resumes them via yt-dlp --continue instead
                            // of starting from zero. Only week-old
                            // quarantined corrupt files are swept here.
                            sweepPartFiles(task.cleanupDirs, partCutoffMs = 0L, nowMs = now)
                        }
                    }
                }
                synchronized(lock) { activeTasks.remove(task) }
                // Auto-retry: requeue failed jobs, max 3, backoff.
                // Permanent failures (private/login/unsupported) are not
                // retried — they would only loop; network and integrity
                // failures resume the kept .part on the next attempt.
                if (terminalState is DownloadState.Error && autoRetry &&
                    task.url.isNotBlank() && !watchdogFired &&
                    startFailure == null
                ) {
                    // v4.10: kind-classified decision; 429
                    // honours Retry-After, bot-check /
                    // postprocessing / save-path never loop.
                    val count = synchronized(lock) {
                        (retryCounts[pairKey(task)] ?: 0) + 1
                    }
                    val retryDelayMs = DownloadIntegrity
                        .queueRetryDelayMs(
                            terminalState.message, terminalState.details,
                            count,
                            kotlin.random.Random.nextDouble(),
                        )
                    if (retryDelayMs != null) {
                        synchronized(lock) {
                            retryCounts[pairKey(task)] = count
                        }
                        // Visible + persisted during backoff,
                        // cancellable, and beside the worker
                        // (v4.13): this worker is free now.
                        scheduleRetry(task, retryDelayMs, count)
                        retryScheduled = true
                    }
                }
                // Terminal mark spend (v4.43): a failed
                // job with no auto-retry coming, or a
                // cancelled job, spends its pending
                // AI-tag mark. A job entering backoff
                // keeps its mark — the retry may land.
                if ((terminalState is DownloadState.Error &&
                        !retryScheduled) ||
                    terminalState is DownloadState.Idle
                ) {
                    spendAiTagMarks(listOf(task))
                }
                publishStatus()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Contained (v4.24): record the failure so
                // the link stays retryable, unless this
                // task already has its terminal row.
                runCatching { task.cancelActive() }
                synchronized(lock) {
                    // v4.44: attempt-specific — an old
                    // row for this pair does not record
                    // this attempt's failure.
                    val alreadyRecorded =
                        alreadyRecordedForAttempt(
                            history, task.owner, task.url,
                            task.category, task.options,
                            task.generation,
                        )
                    if (!alreadyRecorded) {
                        history.add(
                            0,
                            Snapshot(
                                task.owner, task.label,
                                task.url, JobStatus.FAILED,
                                DownloadState.Error(
                                    appContext?.getString(
                                        R.string
                                            .err_download_generic,
                                    ) ?: "Download could " +
                                        "not finish — try " +
                                        "again, or try " +
                                        "another song. " +
                                        "Details has the " +
                                        "technical reason.",
                                    "queue handling failure: " +
                                        e.javaClass.simpleName,
                                ),
                                task.category, task.options,
                                task.gateOverride,
                                task.gateOverrideAtMs,
                                wifiOnly = task.wifiOnly,
                                aiOrigin = task.aiOrigin,
                                manualAsk = task.manualAsk,
                                finishedAtMs =
                                    System.currentTimeMillis(),
                                generation = task.generation,
                                heldLabel = task.heldLabel,
                            ),
                        )
                        recordFailedDroppedLocked(
                            trimHistoryLocked(),
                        )
                        recordSessionOutcomeLocked(
                            JobStatus.FAILED, pairKey(task),
                        )
                    }
                }
                if (!terminalDone) {
                    spendAiTagMarks(listOf(task))
                }
            } finally {
                synchronized(lock) {
                    activeTasks.remove(task)
                    if (!retryScheduled) {
                        retryWaiting.remove(task)
                    }
                }
                publishStatus()
            }
        }
        // Foreground protection (v2.96): an idle worker leaving
        // must not null the status while another worker is still
        // downloading (or a job waits in retry backoff) — the
        // service reads null as "stop foreground", which left
        // the running download unprotected. publishStatus only
        // reports null when nothing is active, queued or waiting.
        publishStatus()
    }

    private fun publishStatus() {
        // v4.33 race fix: the snapshot list, the counts
        // and BOTH flow assignments happen inside the
        // one lock. Before, counts were read in one lock,
        // snapshots built in a second, and the flows
        // assigned outside any lock — two engines
        // publishing at once could interleave so an older
        // list/status landed after a newer one (a finished
        // job flashing back, or the foreground service
        // reading null over live work).
        synchronized(lock) {
            _snapshots.value = activeTasks.map {
                Snapshot(
                    it.owner, it.label, it.url, JobStatus.ACTIVE,
                    it.state.value, it.category, it.options,
                    it.gateOverride, it.gateOverrideAtMs,
                    wifiOnly = it.wifiOnly,
                    aiOrigin = it.aiOrigin,
                    manualAsk = it.manualAsk,
                    generation = it.generation,
                    retryCount = it.retryCount,
                    heldLabel = it.heldLabel,
                )
            } + pending.map {
                // v4.11: engine state is shared — a queued
                // card must never wear the running song's
                // title. Its own label is the truth.
                Snapshot(
                    it.owner, it.label, it.url, JobStatus.QUEUED,
                    DownloadState.Idle, it.category, it.options,
                    it.gateOverride, it.gateOverrideAtMs,
                    wifiOnly = it.wifiOnly,
                    aiOrigin = it.aiOrigin,
                    manualAsk = it.manualAsk,
                    generation = it.generation,
                    retryCount = it.retryCount,
                    heldLabel = it.heldLabel,
                )
            } + retryWaiting.map {
                Snapshot(
                    it.owner, it.label, it.url, JobStatus.QUEUED,
                    DownloadState.Idle, it.category, it.options,
                    it.gateOverride, it.gateOverrideAtMs,
                    retryWaiting = true,
                    retryAtMs = it.retryAtMs,
                    retryCount = it.retryCount,
                    wifiOnly = it.wifiOnly,
                    aiOrigin = it.aiOrigin,
                    manualAsk = it.manualAsk,
                    generation = it.generation,
                    heldLabel = it.heldLabel,
                )
            } + history.toList()
            // Null only when truly idle (v2.96): a job in
            // auto-retry backoff is still queue work, so
            // the foreground service stays up through the
            // wait instead of dropping and re-raising (or
            // being killed) between attempts.
            val shown = activeTasks.firstOrNull()
                ?: pending.firstOrNull()
                ?: retryWaiting.firstOrNull()
            val counts = statusCounts(
                active = activeTasks.size,
                pending = pending.size,
                retryWaiting = retryWaiting.size,
            )
            _status.value = if (
                shown != null && counts != null &&
                DownloadQueueGuard.keepForeground(
                    active = activeTasks.size,
                    queued = pending.size,
                    retryWaiting = retryWaiting.size,
                )
            ) {
                Status(
                    label = shown.label,
                    state = shown.state.value,
                    queuedCount = counts.queuedCount,
                    activeCount = counts.activeCount,
                    retryWaitingCount =
                        counts.retryWaitingCount,
                    shownKind = counts.shownKind,
                    // v4.43: the notification Cancel
                    // names this exact active job.
                    activeIdentity =
                        if (counts.shownKind ==
                            ShownKind.ACTIVE
                        ) {
                            identityOf(shown)
                        } else {
                            null
                        },
                )
            } else {
                null
            }
        }
        persistFailedHistory()
    }

    /**
     * Mirror failed history to prefs (v2.95) whenever it
     * changes, so failed links survive process death and stay
     * retryable. Only FAILED rows persist; done jobs are in
     * the library and cancelled ones were the user's choice.
     */
    private fun persistFailedHistory() {
        val store = settings ?: return
        // v4.00: encode, compare, claim and write under the
        // same lock. Publishing from several engines at once
        // could otherwise write an older encoded list after a
        // newer one and resurrect/lose a failed row.
        synchronized(lock) {
            val failedJobs = history
                .filter { it.status == JobStatus.FAILED }
                .map {
                    DownloadQueueUx.FailedJob(
                        owner = it.owner,
                        url = it.url,
                        category = it.category,
                        message = (it.state as?
                            DownloadState.Error)?.message ?: "",
                        options = it.options,
                        // v4.57: a known Search title
                        // is the failed row's honest
                        // name after restart; without
                        // one the generic label stays.
                        label = HeldJobLabel.clean(
                            it.heldLabel,
                        ) ?: it.label,
                        gateOverride = it.gateOverride,
                        gateOverrideAtMs = it.gateOverrideAtMs,
                        wifiOnly = it.wifiOnly,
                        aiOrigin = it.aiOrigin,
                        manualAsk = it.manualAsk,
                        finishedAtMs = it.finishedAtMs,
                    )
                }
            if (failedJobs == lastFailedJobs) return
            lastFailedJobs = failedJobs
            val report = DownloadQueueUx
                .encodeFailedWithReport(failedJobs)
            // Encode-cap loss counted once per increase,
            // never double-counted on every publish.
            if (report.dropped > lastEncodeDropped) {
                recordFailedDroppedLocked(
                    report.dropped - lastEncodeDropped,
                )
            }
            lastEncodeDropped = report.dropped
            if (report.text != lastPersistedFailed) {
                store.failedDownloads = report.text
                lastPersistedFailed = report.text
            }
        }
    }

    private fun startService(context: Context) {
        try {
            val intent = Intent(context, DownloadService::class.java)
            ContextCompat.startForegroundService(context, intent)
        } catch (_: Exception) {
            // Android 12+ refuses to start a foreground service from
            // the background. Downloads are started from the screen or
            // a share, so this should not happen; if it does, the
            // download still runs in the process, just unprotected.
        }
    }

    /**
     * Sweep leftover partial/quarantine files in [dirs].
     *
     * At app start (default [maxAgeMs]) only partials older than
     * [DownloadIntegrity.STALE_PART_MAX_AGE_MS] go: a fresher .part
     * belongs to a download the restore path is about to re-enqueue,
     * and yt-dlp --continue resumes it instead of restarting from
     * zero. After an explicit cancel outside the queue, callers
     * pass maxAgeMs = 0 to remove partials at once. Quarantined
     * corrupt files are only swept once a week old either way, and
     * finished songs/videos never match — see
     * [DownloadIntegrity.shouldSweep].
     */
    fun cleanStalePartFiles(
        dirs: List<File>,
        maxAgeMs: Long = DownloadIntegrity.STALE_PART_MAX_AGE_MS,
    ) {
        val now = System.currentTimeMillis()
        val cutoff = now - maxAgeMs
        scope.launch(Dispatchers.IO) {
            sweepPartFiles(dirs, partCutoffMs = cutoff, nowMs = now)
            // A process that was still flushing when the first sweep
            // ran may leave a file behind; sweep once more with the
            // same cutoff, so nothing a new download is writing
            // (newer timestamp) is ever touched.
            delay(PART_CLEANUP_DELAY_MS)
            sweepPartFiles(dirs, partCutoffMs = cutoff, nowMs = now)
        }
    }

    /**
     * Explicit-cancel sweep for a download running outside
     * the queue (v3.36): only partials modified since
     * [sinceMs] (that download's own start) go. The old
     * maxAgeMs = 0 sweep removed every partial in the
     * folders, including kept resume bytes of earlier
     * failed songs, even when nothing was running.
     * v4.50 Core 3: [identities] must also prove each
     * partial is this download's own output; empty
     * identities sweep no partial (zero deletion).
     */
    fun cleanPartFilesSince(
        dirs: List<File>,
        sinceMs: Long,
        identities: Set<DownloadIntegrity.OutputIdentity> =
            emptySet(),
    ) {
        if (sinceMs <= 0L) return
        val now = System.currentTimeMillis()
        scope.launch(Dispatchers.IO) {
            delay(PART_CLEANUP_DELAY_MS)
            sweepCancelPartFiles(
                dirs, sinceMs, now, identities = identities,
            )
        }
    }

    private fun sweepCancelPartFiles(
        dirs: List<File>,
        taskStartMs: Long,
        nowMs: Long,
        otherActive: Boolean = false,
        identities: Set<DownloadIntegrity.OutputIdentity> =
            emptySet(),
    ) {
        dirs.distinctBy { it.absolutePath }.forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (file.isFile &&
                    DownloadIntegrity.shouldSweepOnCancel(
                        file.name, file.lastModified(),
                        nowMs, taskStartMs, otherActive,
                        identities,
                    )
                ) {
                    file.delete()
                }
            }
        }
    }

    private fun sweepPartFiles(
        dirs: List<File>,
        partCutoffMs: Long,
        nowMs: Long,
    ) {
        dirs.distinctBy { it.absolutePath }.forEach { dir ->
            dir.listFiles()?.forEach { file ->
                if (file.isFile &&
                    DownloadIntegrity.shouldSweep(
                        file.name, file.lastModified(), nowMs, partCutoffMs,
                    )
                ) {
                    file.delete()
                }
            }
        }
    }

    /** yt-dlp partials only; a finished song never matches. */
    internal fun isPartFile(name: String): Boolean =
        DownloadIntegrity.isPartFile(name)

    private const val PART_CLEANUP_DELAY_MS = 700L
    private const val MAX_HISTORY = 500
}
