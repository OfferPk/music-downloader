package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Default100Entry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Default 100 bulk download progress (v3.72).
 *
 * Before this, Default 100 had no bulk action at all: one tap
 * per entry, one busy entry at a time, so queueing a whole
 * group meant up to 100 separate taps with no overall progress.
 * This controller runs the SAME per-entry download the card
 * button uses (same search certainty rule, same Wi-Fi / budget
 * / schedule gates, Songs category only) one entry at a time,
 * in list order, and reports a deterministic done/total after
 * every entry. It never touches the download engine directly
 * and never bundles audio: entries are metadata until the
 * user's own download lands them in the Library.
 *
 * Sequential on purpose: the per-entry action resolves a search
 * match, so parallelising would hammer the network and race
 * the queue gates. Cancelling stops starting new entries;
 * downloads already accepted into the queue keep their normal
 * life there (the UI says exactly that).
 */
data class Default100BulkProgress(
    /** Entries the user asked for (already-in-library excluded). */
    val total: Int,
    /** Entries whose action has finished, any outcome. */
    val done: Int = 0,
    val started: Int = 0,
    val waiting: Int = 0,
    val already: Int = 0,
    val noMatch: Int = 0,
    val failed: Int = 0,
    /** True when the user stopped it before the last entry. */
    val cancelled: Boolean = false,
) {
    /** 0f..1f for the progress bar; an empty run reads complete. */
    val fraction: Float
        get() = if (total <= 0) {
            1f
        } else {
            (done.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }

    val finished: Boolean
        get() = cancelled || done >= total

    /**
     * Entries never checked (v3.73): after Stop this is the
     * exact cancelled remainder, including an entry stopped
     * mid-check (it was never counted as an outcome). A
     * download already accepted into the queue before Stop
     * is counted under started/waiting, never here, and
     * keeps its normal queue life — nothing is deleted.
     */
    val notChecked: Int
        get() = (total - done).coerceAtLeast(0)

    /** Outcome counts; always equals [done] by construction. */
    val outcomeSum: Int
        get() = started + waiting + already + noMatch + failed

    /**
     * Flat saveable form (v3.74) so the finished summary
     * survives rotation / process recreation via
     * rememberSaveable; counts only, no entry data.
     */
    fun toSavedList(): List<Int> = listOf(
        total, done, started, waiting, already, noMatch,
        failed, if (cancelled) 1 else 0,
    )

    internal fun record(result: Default100ActionResult):
        Default100BulkProgress = copy(
        done = done + 1,
        started = started +
            if (result == Default100ActionResult.STARTED) 1 else 0,
        waiting = waiting +
            if (result == Default100ActionResult.WAITING) 1 else 0,
        already = already +
            if (result == Default100ActionResult.ALREADY) 1 else 0,
        noMatch = noMatch +
            if (result == Default100ActionResult.NO_MATCH) 1 else 0,
        failed = failed +
            if (result == Default100ActionResult.FAILED) 1 else 0,
    )
}

object Default100BatchController {

    /**
     * Restore a summary saved by
     * [Default100BulkProgress.toSavedList]. Anything
     * malformed or internally inconsistent (negative,
     * outcomes past done, done past total) reads as no
     * summary instead of showing invented counts.
     */
    fun progressFromSavedList(
        saved: List<Int>?,
    ): Default100BulkProgress? {
        if (saved == null || saved.size != 8) return null
        val progress = Default100BulkProgress(
            total = saved[0],
            done = saved[1],
            started = saved[2],
            waiting = saved[3],
            already = saved[4],
            noMatch = saved[5],
            failed = saved[6],
            cancelled = saved[7] != 0,
        )
        val counts = saved.take(7)
        if (counts.any { it < 0 }) return null
        if (progress.done > progress.total) return null
        if (progress.outcomeSum != progress.done) return null
        if (!progress.finished) return null
        return progress
    }

    /**
     * Entries a bulk run may act on: shown entries with no
     * downloaded copy in the Library yet, in list order,
     * de-duplicated by id. Hidden entries are not shown, so
     * they are never bulk-downloaded behind the user's back.
     */
    fun eligible(
        visible: List<Default100Entry>,
        inLibraryIds: Set<String>,
    ): List<Default100Entry> = visible
        .filter { it.id !in inLibraryIds }
        .distinctBy { it.id }

    /**
     * Run [action] over [entries] in order, emitting progress
     * before the first entry and after every finished one, so
     * the bar moves deterministically and dismisses itself when
     * [Default100BulkProgress.finished]. A throwing action
     * counts as FAILED for that entry and the run continues;
     * coroutine cancellation stops the run cleanly and the
     * returned progress says so instead of throwing into the UI.
     */
    suspend fun run(
        entries: List<Default100Entry>,
        action: suspend (Default100Entry) -> Default100ActionResult,
        onProgress: (Default100BulkProgress) -> Unit,
    ): Default100BulkProgress {
        var progress = Default100BulkProgress(total = entries.size)
        onProgress(progress)
        for (entry in entries) {
            try {
                currentCoroutineContext().ensureActive()
            } catch (cancelled: CancellationException) {
                progress = progress.copy(cancelled = true)
                onProgress(progress)
                return progress
            }
            val result = try {
                action(entry)
            } catch (cancelled: CancellationException) {
                // Stopped mid-entry: that entry was not counted,
                // and nothing new starts after this.
                progress = progress.copy(cancelled = true)
                onProgress(progress)
                return progress
            } catch (error: Exception) {
                Default100ActionResult.FAILED
            }
            // Stop pressed while this entry was resolving
            // (v3.74): an outcome that already reached the
            // queue (started/waiting/already) is counted
            // honestly and keeps its queue life; a no-match
            // or failure produced by the stop itself was
            // never really checked, so it stays in
            // notChecked instead of inflating failed.
            val stopped = try {
                currentCoroutineContext().ensureActive()
                false
            } catch (cancelled: CancellationException) {
                true
            }
            progress = when {
                !stopped -> progress.record(result)
                result == Default100ActionResult.NO_MATCH ||
                    result == Default100ActionResult.FAILED ->
                    progress.copy(cancelled = true)
                else -> progress.record(result)
                    .copy(cancelled = true)
            }
            onProgress(progress)
            if (stopped) return progress
        }
        return progress
    }
}

/**
 * TalkBack progress throttle (v3.74): bulk progress is a polite
 * live region, but announcing every entry (up to 100) drowns
 * the screen reader. Announce in buckets of five, plus the
 * first and the finished count; the visible text always shows
 * the exact count.
 */
object Default100ProgressAnnounce {
    const val BUCKET = 5

    fun announcedDone(done: Int, total: Int): Int {
        if (total <= 0 || done <= 0) return 0
        if (done >= total) return total
        return (done / BUCKET) * BUCKET
    }
}

/**
 * Bulk run holder outside composition (v3.75): the job and
 * its progress live here, not in remember/rememberCoroutineScope,
 * so rotating the phone or switching tabs no longer cancels
 * the run and loses the summary. Only Stop cancels; a new
 * collector (recreated screen) sees the same progress.
 * Downloads already queued keep their normal queue life.
 */
class Default100BulkHolder(
    private val scope: CoroutineScope = CoroutineScope(
        SupervisorJob() + Dispatchers.Main.immediate,
    ),
) {
    private val _progress =
        MutableStateFlow<Default100BulkProgress?>(null)
    val progress: StateFlow<Default100BulkProgress?> =
        _progress.asStateFlow()

    private val _stopping = MutableStateFlow(false)
    val stopping: StateFlow<Boolean> = _stopping.asStateFlow()

    private var job: Job? = null

    val running: Boolean
        get() = job?.isActive == true ||
            _progress.value?.let { !it.finished } == true

    /** Start a run; false when one is already running/stopping. */
    fun start(
        entries: List<Default100Entry>,
        action: suspend (Default100Entry) -> Default100ActionResult,
    ): Boolean {
        if (running || _stopping.value || entries.isEmpty()) {
            return false
        }
        _progress.value = Default100BulkProgress(total = entries.size)
        job = scope.launch {
            try {
                val final = Default100BatchController.run(
                    entries = entries,
                    action = action,
                    onProgress = { _progress.value = it },
                )
                _progress.value = final
            } finally {
                _stopping.value = false
            }
        }
        return true
    }

    /** Stop starting new entries; queued downloads stay. */
    fun stop() {
        if (job?.isActive == true) {
            _stopping.value = true
            job?.cancel()
        }
    }

    /** Clear a finished summary (new single action / new run). */
    fun clearFinished() {
        if (!running) _progress.value = null
    }
}

/** Process-wide bulk session: one run, whichever screen shows it. */
object Default100BulkSession {
    val holder = Default100BulkHolder()
}
