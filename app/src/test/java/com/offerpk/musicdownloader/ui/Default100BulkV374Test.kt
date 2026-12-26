package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Default100Catalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Default 100 bulk hardening (v3.74): Stop during the slow
 * resolve must never queue after the stop, never inflate
 * failed with a stop-produced outcome, and the finished
 * summary counts survive save/restore exactly.
 */
class Default100BulkV374Test {

    private val entries = Default100Catalog.entries.take(4)

    @Test fun stopDuringResolveCountsNotCheckedNotFailed() =
        runBlocking {
            val resolving = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var captured: Default100BulkProgress? = null
            val job = launch {
                captured = Default100BatchController.run(
                    entries = entries,
                    action = { entry ->
                        if (entry == entries[1]) {
                            resolving.complete(Unit)
                            // Resolve ignores the stop and
                            // surfaces as a plain failure,
                            // like a swallowed search error.
                            withContext(NonCancellable) { release.await() }
                            Default100ActionResult.FAILED
                        } else {
                            Default100ActionResult.STARTED
                        }
                    },
                    onProgress = {},
                )
            }
            resolving.await()
            job.cancel()
            release.complete(Unit)
            job.join()
            val final = captured!!
            assertTrue(final.cancelled)
            assertEquals(1, final.done)
            assertEquals(1, final.started)
            assertEquals(0, final.failed)
            assertEquals(3, final.notChecked)
        }

    @Test fun queuedBeforeStopIsCountedAndKept() = runBlocking {
        val resolving = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var captured: Default100BulkProgress? = null
        val job = launch {
            captured = Default100BatchController.run(
                entries = entries,
                action = { entry ->
                    if (entry == entries[1]) {
                        resolving.complete(Unit)
                        withContext(NonCancellable) { release.await() }
                    }
                    Default100ActionResult.STARTED
                },
                onProgress = {},
            )
        }
        resolving.await()
        job.cancel()
        release.complete(Unit)
        job.join()
        val final = captured!!
        // The second entry reached the queue before the stop
        // landed: counted started, never deleted, and no
        // later entry started.
        assertTrue(final.cancelled)
        assertEquals(2, final.done)
        assertEquals(2, final.started)
        assertEquals(2, final.notChecked)
    }

    @Test fun ensureActiveBeforeEnqueueStopsQueueing() =
        runBlocking {
            // Mirrors default100Download: resolve, then
            // ensureActive, then enqueue. A stop during
            // resolve means enqueue is never reached.
            val resolving = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var enqueued = 0
            var captured: Default100BulkProgress? = null
            val job = launch {
                captured = Default100BatchController.run(
                    entries = entries,
                    action = {
                        resolving.complete(Unit)
                        withContext(NonCancellable) { release.await() }
                        currentCoroutineContext().ensureActive()
                        enqueued++
                        Default100ActionResult.STARTED
                    },
                    onProgress = {},
                )
            }
            resolving.await()
            job.cancel()
            release.complete(Unit)
            job.join()
            assertEquals(0, enqueued)
            assertTrue(captured!!.cancelled)
            assertEquals(0, captured!!.done)
            assertEquals(4, captured!!.notChecked)
        }

    @Test fun summarySavedListRoundTripsExactly() {
        val summary = Default100BulkProgress(
            total = 10, done = 7, started = 3, waiting = 1,
            already = 1, noMatch = 1, failed = 1,
            cancelled = true,
        )
        assertEquals(
            summary,
            Default100BatchController.progressFromSavedList(
                summary.toSavedList(),
            ),
        )
        val doneSummary = summary.copy(
            done = 10, started = 6, cancelled = false,
        )
        assertEquals(
            doneSummary,
            Default100BatchController.progressFromSavedList(
                doneSummary.toSavedList(),
            ),
        )
    }

    @Test fun corruptSavedSummaryReadsAsNone() {
        val restore =
            Default100BatchController::progressFromSavedList
        assertNull(restore(null))
        assertNull(restore(emptyList()))
        assertNull(restore(listOf(10, 7, 3)))
        // Outcomes do not add up to done.
        assertNull(restore(listOf(10, 7, 3, 1, 1, 1, 0, 1)))
        // Done past total.
        assertNull(restore(listOf(5, 7, 7, 0, 0, 0, 0, 0)))
        // Negative count.
        assertNull(restore(listOf(10, 7, 8, -1, 0, 0, 0, 1)))
        // Unfinished run is not a summary.
        assertNull(restore(listOf(10, 7, 7, 0, 0, 0, 0, 0)))
    }
}
