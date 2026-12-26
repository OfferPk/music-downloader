package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Podcast background due gate (v3.74): the worker used to
 * check every subscription, defeating the cadence and the
 * failure backoff. Background now checks only what is due;
 * manual Check now still checks all on the user's tap, and
 * the failed-retry delay keeps the KEEP chain armed.
 */
class PodcastDueBackoffV374Test {

    private val hour = 60L * 60L * 1000L
    private val now = 1_700_000_000_000L
    private val planner = PodcastSubscriptionPlanner

    private fun sub(
        url: String,
        lastCheckedMs: Long = 0L,
        lastError: String? = null,
        lastFailureMs: Long = 0L,
        streak: Int = 0,
    ) = PodcastSubscription(
        url = url,
        lastCheckedMs = lastCheckedMs,
        lastError = lastError,
        lastAttemptMs = lastFailureMs,
        lastFailureMs = lastFailureMs,
        consecutiveFailures = streak,
    )

    @Test fun healthyInsideCadenceIsNotDue() {
        assertFalse(
            planner.isDueForBackground(
                sub("a", lastCheckedMs = now - hour), now,
            ),
        )
        assertTrue(
            planner.isDueForBackground(
                sub("a", lastCheckedMs = now - 12 * hour), now,
            ),
        )
        // Never checked: due now.
        assertTrue(planner.isDueForBackground(sub("a"), now))
    }

    @Test fun failedInsideBackoffIsNotDue() {
        // Streak 3 backs off 4h; one hour in, still waiting.
        val backingOff = sub(
            "a", lastError = "down",
            lastFailureMs = now - hour, streak = 3,
        )
        assertFalse(planner.isDueForBackground(backingOff, now))
        // Retry time arrived: due.
        val retryArrived = sub(
            "a", lastError = "down",
            lastFailureMs = now - 4 * hour, streak = 3,
        )
        assertTrue(planner.isDueForBackground(retryArrived, now))
        // Old save: error but no failure time — due, never
        // parked on a guess.
        assertTrue(
            planner.isDueForBackground(
                sub("a", lastError = "down"), now,
            ),
        )
    }

    @Test fun dueListFiltersAndDedupesInOrder() {
        val due = planner.dueForBackground(
            listOf(
                sub("healthy", lastCheckedMs = now - hour),
                sub("never"),
                sub(
                    "backing-off", lastError = "down",
                    lastFailureMs = now, streak = 2,
                ),
                sub("never"),
                sub("", lastCheckedMs = 0L),
                sub("old", lastCheckedMs = now - 13 * hour),
            ),
            now,
        )
        assertEquals(listOf("never", "old"), due.map { it.url })
    }

    @Test fun failedRetryDelayArmsEarliestWake() {
        // Nothing failed: no wake to arm.
        assertNull(
            planner.failedRetryDelayMs(
                listOf(sub("a", lastCheckedMs = now)), now,
            ),
        )
        // Earliest backed-off retry wins.
        assertEquals(
            2 * hour,
            planner.failedRetryDelayMs(
                listOf(
                    sub(
                        "a", lastError = "down",
                        lastFailureMs = now, streak = 3,
                    ),
                    sub(
                        "b", lastError = "down",
                        lastFailureMs = now, streak = 2,
                    ),
                ),
                now,
            ),
        )
        // Already due (KEEP-kept early wake, manual check
        // pushed it later): near wake, chain not dropped.
        assertEquals(
            60L * 1000L,
            planner.failedRetryDelayMs(
                listOf(
                    sub(
                        "a", lastError = "down",
                        lastFailureMs = now - 5 * hour,
                        streak = 1,
                    ),
                ),
                now,
            ),
        )
        // Long streak caps at the 12h cadence.
        assertEquals(
            12 * hour,
            planner.failedRetryDelayMs(
                listOf(
                    sub(
                        "a", lastError = "down",
                        lastFailureMs = now, streak = 9,
                    ),
                ),
                now,
            ),
        )
    }
}
