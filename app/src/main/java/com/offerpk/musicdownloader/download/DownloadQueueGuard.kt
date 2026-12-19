package com.offerpk.musicdownloader.download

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
            if (!isTerminal(state)) {
                armed = true
                return false
            }
            return force || armed || state !== beforeStart
        }
    }

    /**
     * Whether removing a queued job may reset its engine's
     * shared state to Idle. Never while another job of the
     * same engine is active or queued: that Idle would be read
     * as the running download finishing (cancelled).
     */
    fun shouldResetEngineState(engineBusyWithOther: Boolean): Boolean =
        !engineBusyWithOther
}
