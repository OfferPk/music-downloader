package com.offerpk.musicdownloader.download

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Pure queue-safety decisions (v2.96), split out of
 * [DownloadQueue] and the engines so each rule is unit-tested
 * without Android:
 *
 * 1. Foreground protection: the service stays foreground while
 *    any job is active, queued or waiting out auto-retry
 *    backoff. An idle worker leaving must never drop it while
 *    another worker still downloads.
 * 2. Terminal guard: engines share one state flow per source,
 *    so a leftover Done/Error/Idle from the previous task of
 *    the same engine must not finish the next task before it
 *    starts (the second same-source download looked instantly
 *    complete while really running orphaned).
 * 3. Queued-cancel isolation: removing a still-queued job only
 *    resets the shared engine state when no other job of that
 *    engine is running or queued — an unconditional Idle was
 *    read by the queue as the running download being cancelled.
 * 4. Reset race (v2.98): dismissing a Done/Error/held dialog
 *    must clear only the exact state the user saw. The old
 *    check-then-write reset could overwrite a brand-new
 *    download's FetchingInfo/Downloading with Idle, which the
 *    queue read as that download being cancelled while yt-dlp
 *    kept running orphaned.
 * 5. Cancel gate (v2.98): Facebook/TikTok start yt-dlp from a
 *    background getInfo callback and only then store the job.
 *    A cancel landing in between saw no job to cancel, and the
 *    download then ran orphaned past its own cancellation.
 *    Registering the job and invalidating on cancel now share
 *    one lock, so either the cancel sees the job or the
 *    registration is refused and the caller cancels it itself.
 */
object DownloadQueueGuard {

    /** True while the foreground service must stay up. */
    fun keepForeground(
        active: Int,
        queued: Int,
        retryWaiting: Int,
    ): Boolean = active > 0 || queued > 0 || retryWaiting > 0

    /** States that end a queue task. */
    fun isTerminal(state: DownloadState): Boolean =
        state is DownloadState.Done ||
            state is DownloadState.Error ||
            state is DownloadState.Idle

    /**
     * Gate-held states (v4.34): an engine that parks
     * its just-started job back to held (playlist
     * pre-fetch gate recheck) ends the queue task as
     * an eject — no history row, no .part sweep, the
     * job waits in the waiting slot / held store.
     */
    fun isGateHeld(state: DownloadState): Boolean =
        state is DownloadState.QueuedForWifi ||
            state is DownloadState.QueuedForBudget ||
            state is DownloadState.QueuedForSchedule

    /**
     * Watches one task's engine state from just before it
     * starts. A terminal state is accepted only after the task
     * has shown a non-terminal state of its own (arming), or
     * when it is a brand-new terminal instance that cannot be
     * the leftover from before the start (a synchronous error
     * inside start()). [force] accepts a terminal state
     * unconditionally — used when start() itself threw and the
     * queue cancelled the task, whose Idle is the singleton
     * that may equal the pre-start state.
     */
    class TerminalWatcher(private val beforeStart: DownloadState) {
        private var armed: Boolean = !isTerminal(beforeStart)

        fun accept(state: DownloadState, force: Boolean = false): Boolean {
            if (isGateHeld(state)) {
                // Only a NEW held state parks this task;
                // the held state that was already showing
                // before start belongs to another job.
                return state !== beforeStart
            }
            if (!isTerminal(state)) {
                armed = true
                return false
            }
            return force || armed || state !== beforeStart
        }
    }

    /**
     * Queue stall watchdog (v4.24): a Preparing /
     * FetchingInfo / Downloading state whose progress
     * signature does not change for [STALL_TIMEOUT_MS]
     * is stuck, however alive its process claims to be.
     * Held/duplicate states wait for the user's own tap
     * and never stall. Any signature change re-arms the
     * full window, so a slow-but-moving download is
     * never cut.
     */
    class StallWatcher(
        private val timeoutMs: Long = STALL_TIMEOUT_MS,
    ) {
        private var signature: String? = null
        private var sinceMs: Long = 0L

        /** True once [state] has not moved for the cap. */
        fun observe(state: DownloadState, nowMs: Long): Boolean {
            val next = signatureOf(state)
            if (next == null) {
                signature = null
                return false
            }
            if (next != signature) {
                signature = next
                sinceMs = nowMs
                return false
            }
            return timeoutMs > 0L && nowMs - sinceMs >= timeoutMs
        }

        private fun signatureOf(state: DownloadState): String? =
            when (state) {
                DownloadState.Preparing -> "preparing"
                is DownloadState.FetchingInfo ->
                    "fetching|${state.url}"
                // v4.28: status text (ETA/speed) is not
                // progress; frozen bytes must stall out.
                is DownloadState.Downloading ->
                    "downloading|${state.percent}|" +
                        "${state.downloadedBytes}|" +
                        "${state.videoId}"
                else -> null
            }
    }

    /** No progress/state change for this long = stuck. */
    const val STALL_TIMEOUT_MS: Long = 20L * 60L * 1000L

    /**
     * Whether removing a queued job may reset its engine's
     * shared state to Idle. Never while another job of the
     * same engine is active or queued: that Idle would be read
     * as the running download finishing (cancelled).
     */
    fun shouldResetEngineState(engineBusyWithOther: Boolean): Boolean =
        !engineBusyWithOther

    /**
     * Async duplicate-check publish rule (v4.12): the
     * result may touch shared engine state only when no
     * job of this engine is busy AND no cancel landed
     * while the check ran (epoch unchanged). Publishing
     * Duplicate over a live download let a dismiss Idle
     * be read as that download cancelled.
     */
    fun duplicateCheckMayPublish(
        engineBusy: Boolean,
        epochAtStart: Int,
        epochNow: Int,
    ): Boolean = !engineBusy && epochAtStart == epochNow

    /** Queued placeholder may publish only when idle. */
    fun queuedPlaceholderMayPublish(engineBusy: Boolean): Boolean =
        !engineBusy

    /** Coroutine generation tag for finish work (v4.13). */
    class GenerationElement(val generation: Int) :
        kotlin.coroutines.AbstractCoroutineContextElement(Key) {
        companion object Key :
            kotlin.coroutines.CoroutineContext.Key<GenerationElement>
    }

    /**
     * A stale finish exception must never terminal the
     * next job on the shared state flow.
     */
    fun exceptionMayPublish(
        generation: Int?,
        currentGeneration: Int,
        state: DownloadState,
    ): Boolean = generation != null &&
        generation == currentGeneration &&
        !isTerminal(state)

    /**
     * Clear a dismissible state (Done/Error/Duplicate) to
     * Idle, but only the exact state observed: if another
     * thread already replaced it — a new download starting, a
     * gate holding a fresh link — that newer state wins and
     * nothing is cleared. A running download
     * (Downloading/FetchingInfo) is never cleared: the queue
     * reads Idle as "finished". Returns true when cleared.
     */
    fun resetStateIfUnchanged(
        flow: MutableStateFlow<DownloadState>,
    ): Boolean {
        val current = flow.value
        if (current is DownloadState.Downloading ||
            current is DownloadState.FetchingInfo ||
            // v4.44: a gate-waiting job is never cleared
            // by a dismiss/reset — that silently deleted
            // the held download (and skipped the held
            // overflow drain). Only the exact Cancel
            // (WaitingSlot.cancelJob) ends it.
            WaitingSlot.isWaiting(current)
        ) {
            return false
        }
        return flow.compareAndSet(current, DownloadState.Idle)
    }

    /**
     * Generation counter whose increments and job registration
     * are atomic against each other. [begin] starts a download
     * attempt, [invalidateAndTake] is the cancel side: it bumps
     * the generation and takes the registered job in the same
     * locked step, so a job registering concurrently either
     * lands before the cancel (and is taken and cancelled by
     * it) or after (and [registerIfCurrent] refuses it, so the
     * starter cancels it itself). No window leaves a running
     * yt-dlp process nobody can cancel.
     */
    class CancelGate {
        private val lock = Any()

        @Volatile
        private var generation = 0

        /** Start a new attempt; returns its generation. */
        fun begin(): Int = synchronized(lock) { ++generation }

        /** True while [gen] is still the live attempt. */
        fun isCurrent(gen: Int): Boolean = gen == generation

        fun currentGeneration(): Int = generation

        /**
         * Store [job] via [assign] only if [gen] is still
         * current. False means a cancel already landed: the
         * caller must cancel [job] itself.
         */
        fun <T> registerIfCurrent(
            gen: Int,
            job: T,
            assign: (T) -> Unit,
        ): Boolean = synchronized(lock) {
            if (gen != generation) {
                false
            } else {
                assign(job)
                true
            }
        }

        /**
         * Cancel side: invalidate the live attempt and take
         * its registered job (via [take], which also clears
         * the caller's reference) atomically. The caller
         * cancels the returned job outside the lock.
         */
        fun <T> invalidateAndTake(take: () -> T): T =
            synchronized(lock) {
                generation++
                take()
            }
    }
}
