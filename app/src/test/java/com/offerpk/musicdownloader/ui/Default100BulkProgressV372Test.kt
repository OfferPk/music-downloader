package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.data.Default100Catalog
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Default 100 bulk progress (v3.72): before this there was no
 * bulk action at all — one tap per entry. The controller runs
 * the same per-entry action in list order, counts every
 * outcome, and stops cleanly on cancel.
 */
class Default100BulkProgressV372Test {

    private val entries = Default100Catalog.entries.take(5)

    @Test fun eligibleSkipsInLibraryAndDuplicates() {
        val visible = entries + entries.first()
        val eligible = Default100BatchController.eligible(
            visible,
            inLibraryIds = setOf(entries[1].id),
        )
        assertEquals(
            entries.filterIndexed { index, _ -> index != 1 },
            eligible,
        )
    }

    @Test fun progressCountsEveryOutcomeInOrder() = runBlocking {
        val outcomes = listOf(
            Default100ActionResult.STARTED,
            Default100ActionResult.WAITING,
            Default100ActionResult.ALREADY,
            Default100ActionResult.NO_MATCH,
            Default100ActionResult.FAILED,
        )
        val seen = mutableListOf<Default100BulkProgress>()
        val order = mutableListOf<String>()
        var index = 0
        val final = Default100BatchController.run(
            entries = entries,
            action = { entry ->
                order += entry.id
                outcomes[index++]
            },
            onProgress = { seen += it },
        )
        assertEquals(entries.map { it.id }, order)
        // Emitted before the first entry and after each one.
        assertEquals(entries.size + 1, seen.size)
        assertEquals(0, seen.first().done)
        assertEquals(5, final.done)
        assertEquals(5, final.total)
        assertEquals(1, final.started)
        assertEquals(1, final.waiting)
        assertEquals(1, final.already)
        assertEquals(1, final.noMatch)
        assertEquals(1, final.failed)
        assertFalse(final.cancelled)
        assertTrue(final.finished)
        assertEquals(1f, final.fraction, 0.001f)
        // Deterministic: done never goes backwards.
        assertEquals(
            seen.map { it.done },
            seen.map { it.done }.sorted(),
        )
    }

    @Test fun throwingActionCountsFailedAndRunContinues() =
        runBlocking {
            var calls = 0
            val final = Default100BatchController.run(
                entries = entries.take(3),
                action = {
                    calls++
                    if (calls == 2) error("boom")
                    Default100ActionResult.STARTED
                },
                onProgress = {},
            )
            assertEquals(3, final.done)
            assertEquals(2, final.started)
            assertEquals(1, final.failed)
            assertTrue(final.finished)
        }

    @Test fun cancelStopsNewEntriesAndReportsHonestly() =
        runBlocking {
            val secondStarted = CompletableDeferred<Unit>()
            val seen = mutableListOf<Default100BulkProgress>()
            var captured: Default100BulkProgress? = null
            val job = launch {
                captured = Default100BatchController.run(
                    entries = entries,
                    action = { entry ->
                        if (entry == entries[1]) {
                            secondStarted.complete(Unit)
                            delay(60_000)
                        }
                        Default100ActionResult.STARTED
                    },
                    onProgress = { seen += it },
                )
            }
            secondStarted.await()
            job.cancel()
            job.join()
            val final = captured!!
            assertTrue(final.cancelled)
            assertTrue(final.finished)
            // Only the first entry finished; the stopped one is
            // not counted and nothing after it ever started.
            assertEquals(1, final.done)
            assertEquals(1, final.started)
            assertEquals(final, seen.last())
        }

    @Test fun emptyRunIsFinishedAtOnce() = runBlocking {
        val seen = mutableListOf<Default100BulkProgress>()
        val final = Default100BatchController.run(
            entries = emptyList(),
            action = { Default100ActionResult.STARTED },
            onProgress = { seen += it },
        )
        assertEquals(0, final.total)
        assertTrue(final.finished)
        assertEquals(1f, final.fraction, 0.001f)
        assertEquals(1, seen.size)
    }
}
