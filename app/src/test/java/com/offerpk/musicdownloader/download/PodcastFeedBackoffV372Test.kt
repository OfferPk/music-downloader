package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Podcast feed backoff (v3.72, Gemini enhancement 2): a failing
 * feed used to retry every hour forever. Now the retry backs
 * off 1h/2h/4h/8h and caps at the normal 12h cadence, a success
 * resets the streak, and old saves keep their old retry time.
 */
class PodcastFeedBackoffV372Test {

    private val hour = 60L * 60L * 1000L
    private val now = 1_700_000_000_000L

    private fun failed(streak: Int) = PodcastSubscription(
        url = "https://www.youtube.com/@SomeShow/videos",
        lastError = "Could not reach the channel",
        lastAttemptMs = now,
        lastFailureMs = now,
        consecutiveFailures = streak,
    )

    @Test fun backoffDoublesAndCapsAtCadence() {
        val planner = PodcastSubscriptionPlanner
        assertEquals(1L, planner.failureBackoffHours(0))
        assertEquals(1L, planner.failureBackoffHours(1))
        assertEquals(2L, planner.failureBackoffHours(2))
        assertEquals(4L, planner.failureBackoffHours(3))
        assertEquals(8L, planner.failureBackoffHours(4))
        assertEquals(12L, planner.failureBackoffHours(5))
        assertEquals(12L, planner.failureBackoffHours(10))
        assertEquals(12L, planner.failureBackoffHours(999))
    }

    @Test fun nextCheckUsesBackedOffDelay() {
        assertEquals(
            now + hour,
            PodcastSubscriptionPlanner.nextCheckMs(failed(1), now),
        )
        assertEquals(
            now + 4 * hour,
            PodcastSubscriptionPlanner.nextCheckMs(failed(3), now),
        )
        assertEquals(
            now + 12 * hour,
            PodcastSubscriptionPlanner.nextCheckMs(failed(9), now),
        )
        // Old save: error recorded, no streak field yet — the
        // retry time is exactly the pre-backoff one hour.
        assertEquals(
            now + hour,
            PodcastSubscriptionPlanner.nextCheckMs(failed(0), now),
        )
    }

    @Test fun failureIncrementsAndSuccessResetsStreak() {
        val once = PodcastSubscriptionPlanner.applyCheckFailure(
            failed(2), "still down", now + hour,
        )
        assertEquals(3, once.consecutiveFailures)
        val capped = PodcastSubscriptionPlanner.applyCheckFailure(
            failed(PodcastSubscriptionPlanner.FAILURE_STREAK_CAP),
            "still down",
            now + hour,
        )
        assertEquals(
            PodcastSubscriptionPlanner.FAILURE_STREAK_CAP,
            capped.consecutiveFailures,
        )
        val (recovered, _) = PodcastSubscriptionPlanner.applyCheck(
            once,
            fetched = listOf(
                PodcastFeedEntry(id = "ep1", title = "Episode"),
            ),
            existingEpisodeIds = emptySet(),
            nowMs = now + 2 * hour,
        )
        assertEquals(0, recovered.consecutiveFailures)
        assertNull(recovered.lastError)
    }

    @Test fun codecRoundTripsStreakAndReadsOldSaves() {
        val encoded = PodcastSubscriptionStoreCodec.encode(
            listOf(failed(4)),
        )
        val decoded = PodcastSubscriptionStoreCodec.decode(encoded)
        assertEquals(4, decoded.single().consecutiveFailures)
        // An 11-field save from before v3.72: no streak column.
        val oldLine = encoded.split("\t").take(11)
            .joinToString("\t")
        val old = PodcastSubscriptionStoreCodec.decode(oldLine)
        assertEquals(0, old.single().consecutiveFailures)
        assertEquals(
            now + hour,
            PodcastSubscriptionPlanner.nextCheckMs(
                old.single(), now,
            ),
        )
    }
}
