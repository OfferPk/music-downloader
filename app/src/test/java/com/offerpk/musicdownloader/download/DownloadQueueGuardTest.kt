package com.offerpk.musicdownloader.download

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadQueueGuardTest {

    // --- Foreground protection (idle worker) ---

    @Test
    fun foregroundStaysWhileAnotherWorkerDownloads() {
        // One worker went idle and left; the other still runs.
        assertTrue(
            DownloadQueueGuard.keepForeground(
                active = 1, queued = 0, retryWaiting = 0,
            ),
        )
    }

    @Test
    fun foregroundStaysThroughRetryBackoff() {
        assertTrue(
            DownloadQueueGuard.keepForeground(
                active = 0, queued = 0, retryWaiting = 1,
            ),
        )
        assertTrue(
            DownloadQueueGuard.keepForeground(
                active = 0, queued = 2, retryWaiting = 0,
            ),
        )
    }

    @Test
    fun foregroundDropsOnlyWhenTrulyIdle() {
        assertFalse(
            DownloadQueueGuard.keepForeground(
                active = 0, queued = 0, retryWaiting = 0,
            ),
        )
    }

    // --- Terminal guard (same-source second download) ---

    @Test
    fun leftoverDoneDoesNotFinishNextTask() {
        val leftover = DownloadState.Done("first song")
        val watcher = DownloadQueueGuard.TerminalWatcher(leftover)
        // The shared state still shows the previous task's Done
        // when the next task starts: not its finish.
        assertFalse(watcher.accept(leftover))
        // It starts for real, then finishes: accepted.
        assertFalse(
            watcher.accept(DownloadState.FetchingInfo("u2")),
        )
        assertTrue(watcher.accept(DownloadState.Done("second")))
    }

    @Test
    fun leftoverErrorAndIdleDoNotFinishNextTask() {
        val error = DownloadState.Error("boom")
        val w1 = DownloadQueueGuard.TerminalWatcher(error)
        assertFalse(w1.accept(error))
        assertFalse(
            w1.accept(
                DownloadState.Downloading("t", 5f, 10L, "s"),
            ),
        )
        assertTrue(w1.accept(DownloadState.Idle))

        val w2 = DownloadQueueGuard.TerminalWatcher(
            DownloadState.Idle,
        )
        assertFalse(w2.accept(DownloadState.Idle))
        assertFalse(
            w2.accept(DownloadState.FetchingInfo("u")),
        )
        assertTrue(w2.accept(DownloadState.Error("later")))
    }

    @Test
    fun synchronousTerminalInsideStartIsAccepted() {
        // start() itself set a brand-new Error before any
        // non-terminal state: that is this task failing, not a
        // leftover.
        val watcher = DownloadQueueGuard.TerminalWatcher(
            DownloadState.Done("old"),
        )
        assertTrue(watcher.accept(DownloadState.Error("now")))
    }

    @Test
    fun nonTerminalBeforeStartArmsWatcher() {
        // Enqueue already set Downloading(queued): the first
        // terminal after that is genuine, including a cancel.
        val watcher = DownloadQueueGuard.TerminalWatcher(
            DownloadState.Downloading("queued", -1f, 0L, "s"),
        )
        assertTrue(watcher.accept(DownloadState.Idle))
    }

    @Test
    fun forcedTerminalAfterStartFailureIsAccepted() {
        // start() threw; the queue cancelled, whose Idle may be
        // the same singleton as before the start.
        val watcher = DownloadQueueGuard.TerminalWatcher(
            DownloadState.Idle,
        )
        assertTrue(
            watcher.accept(DownloadState.Idle, force = true),
        )
    }

    // --- Queued-cancel isolation ---

    @Test
    fun queuedCancelNeverResetsBusyEngine() {
        assertFalse(
            DownloadQueueGuard.shouldResetEngineState(
                engineBusyWithOther = true,
            ),
        )
    }

    @Test
    fun queuedCancelResetsIdleEngine() {
        assertTrue(
            DownloadQueueGuard.shouldResetEngineState(
                engineBusyWithOther = false,
            ),
        )
    }
}
