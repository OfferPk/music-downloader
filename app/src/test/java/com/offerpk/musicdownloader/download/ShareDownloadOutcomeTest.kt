package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareDownloadOutcomeTest {

    @Test
    fun everyOutcomeHasItsOwnMessage() {
        val keys = ShareDownloadOutcome.entries.map { it.messageKey }
        assertEquals(keys.size, keys.distinct().size)
        assertTrue(keys.all { it.startsWith("share_") })
    }

    @Test
    fun waitingOutcomesNeverClaimQueued() {
        // The v3.16 fault: held/paused links toasted "started".
        val notQueued = listOf(
            ShareDownloadOutcome.WAITING_WIFI,
            ShareDownloadOutcome.WAITING_BUDGET,
            ShareDownloadOutcome.WAITING_SCHEDULE,
            ShareDownloadOutcome.HELD_SAVED,
            ShareDownloadOutcome.CHECKING_DUPLICATE,
            ShareDownloadOutcome.PAUSED_NOT_SAVED,
            ShareDownloadOutcome.NOT_STARTED,
        )
        assertTrue(
            notQueued.none {
                it.messageKey ==
                    ShareDownloadOutcome.QUEUED.messageKey
            },
        )
    }

    @Test
    fun pausedNotSavedIsDistinctFromWaitingBudget() {
        // One link is saved and will start; the other is lost
        // unless shared again. They must never share a message.
        assertTrue(
            ShareDownloadOutcome.PAUSED_NOT_SAVED.messageKey !=
                ShareDownloadOutcome.WAITING_BUDGET.messageKey,
        )
    }

    @Test
    fun startGateAllowsOnlyFirstTap() {
        val gate = ShareStartGate()
        assertTrue(gate.tryBegin())
        assertFalse(gate.tryBegin())
        assertFalse(gate.tryBegin())
    }

    @Test
    fun queueDedupeMatchesPairIdentity() {
        val existing = listOf(
            listOf("youtube", "https://youtu.be/abc", null, null),
            listOf("tiktok", "https://vt.tiktok.com/xyz", null, null),
        )
        assertTrue(
            QueueDedupe.isAlreadyQueued(
                existing, "youtube", "https://youtu.be/abc",
            ),
        )
        // Same URL in another engine is a different job.
        assertFalse(
            QueueDedupe.isAlreadyQueued(
                existing, "facebook", "https://youtu.be/abc",
            ),
        )
        assertFalse(
            QueueDedupe.isAlreadyQueued(
                existing, "youtube", "https://youtu.be/other",
            ),
        )
        // Blank URLs never dedupe (legacy tasks).
        assertFalse(
            QueueDedupe.isAlreadyQueued(
                listOf(listOf("youtube", "", null, null)), "youtube", "",
            ),
        )
    }
}
