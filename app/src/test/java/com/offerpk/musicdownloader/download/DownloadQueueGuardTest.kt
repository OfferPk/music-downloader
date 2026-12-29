package com.offerpk.musicdownloader.download

import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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

    // --- Reset race (v2.98) ---

    @Test
    fun resetClearsDismissedDoneButNeverWaiting() {
        val done = MutableStateFlow<DownloadState>(
            DownloadState.Done("song"),
        )
        assertTrue(DownloadQueueGuard.resetStateIfUnchanged(done))
        assertEquals(DownloadState.Idle, done.value)

        // v4.44: a gate-waiting job is never cleared by
        // reset/dismiss — only its exact Cancel ends it.
        val held = MutableStateFlow<DownloadState>(
            DownloadState.QueuedForWifi("https://example.com/a"),
        )
        assertFalse(DownloadQueueGuard.resetStateIfUnchanged(held))
        assertTrue(held.value is DownloadState.QueuedForWifi)
    }

    @Test
    fun resetNeverClearsRunningDownload() {
        val fetching = MutableStateFlow<DownloadState>(
            DownloadState.FetchingInfo("https://example.com/a"),
        )
        assertFalse(
            DownloadQueueGuard.resetStateIfUnchanged(fetching),
        )
        assertTrue(fetching.value is DownloadState.FetchingInfo)

        val downloading = MutableStateFlow<DownloadState>(
            DownloadState.Downloading("t", 5f, 10L, "s"),
        )
        assertFalse(
            DownloadQueueGuard.resetStateIfUnchanged(downloading),
        )
        assertTrue(
            downloading.value is DownloadState.Downloading,
        )
    }

    @Test
    fun resetDoesNotOverwriteNewerState() {
        // The user dismissed Done, but a new download already
        // replaced the state: the newer state must win. The
        // compare-and-set is on the exact observed instance,
        // so a state swapped in after the read is untouched;
        // here the swap is modelled by the running state the
        // reset must refuse, and by an equal-type held state
        // for a different link staying until its own dismiss.
        val flow = MutableStateFlow<DownloadState>(
            DownloadState.Done("old"),
        )
        flow.value = DownloadState.FetchingInfo("new link")
        assertFalse(DownloadQueueGuard.resetStateIfUnchanged(flow))
        assertEquals(
            DownloadState.FetchingInfo("new link"),
            flow.value,
        )
    }

    // --- Cancel gate (v2.98) ---

    @Test
    fun cancelGateRegistersJobWhileCurrent() {
        val gate = DownloadQueueGuard.CancelGate()
        val gen = gate.begin()
        var stored: String? = null
        assertTrue(
            gate.registerIfCurrent(gen, "job") { stored = it },
        )
        assertEquals("job", stored)
        assertTrue(gate.isCurrent(gen))
    }

    @Test
    fun cancelGateRefusesJobAfterCancel() {
        // Cancel landed between getInfo success and the job
        // being stored: registration is refused so the
        // starter cancels the job itself — no orphan.
        val gate = DownloadQueueGuard.CancelGate()
        val gen = gate.begin()
        var stored: String? = null
        val taken = gate.invalidateAndTake { stored }
        assertNull(taken)
        assertFalse(gate.isCurrent(gen))
        assertFalse(
            gate.registerIfCurrent(gen, "job") { stored = it },
        )
        assertNull(stored)
    }

    @Test
    fun cancelGateTakeReturnsRegisteredJobOnce() {
        val gate = DownloadQueueGuard.CancelGate()
        val gen = gate.begin()
        var stored: String? = null
        gate.registerIfCurrent(gen, "job") { stored = it }
        val taken = gate.invalidateAndTake {
            val t = stored
            stored = null
            t
        }
        assertEquals("job", taken)
        assertNull(stored)
        // A second cancel takes nothing and the old attempt
        // stays stale; a fresh attempt gets a new generation.
        assertNull(gate.invalidateAndTake { stored })
        val next = gate.begin()
        assertTrue(gate.isCurrent(next))
        assertFalse(gate.isCurrent(gen))
    }

    @Test
    fun cancelGateNewAttemptSupersedesOld() {
        val gate = DownloadQueueGuard.CancelGate()
        val first = gate.begin()
        val second = gate.begin()
        var stored: String? = null
        assertFalse(
            gate.registerIfCurrent(first, "old") { stored = it },
        )
        assertTrue(
            gate.registerIfCurrent(second, "new") { stored = it },
        )
        assertEquals("new", stored)
    }
}
