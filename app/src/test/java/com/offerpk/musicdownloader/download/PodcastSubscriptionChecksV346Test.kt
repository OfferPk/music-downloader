package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastSubscriptionChecksV346Test {

    private val hour = 60L * 60L * 1000L
    private val now = 100L * hour

    private fun sub(
        url: String = "u1",
        checked: Long = 0L,
        attempt: Long = 0L,
        failure: Long = 0L,
        error: String? = null,
    ) = PodcastSubscription(
        url = url,
        lastCheckedMs = checked,
        lastAttemptMs = attempt,
        lastFailureMs = failure,
        lastError = error,
        seenIds = listOf("old"),
    )

    @Test
    fun neverCheckedIsDueNow() {
        val s = sub()
        assertEquals(0L, PodcastSubscriptionPlanner.nextCheckMs(s, now))
        assertEquals(
            PodcastSubscriptionPlanner.CheckStatus.NEVER,
            PodcastSubscriptionPlanner.checkStatus(s, now),
        )
    }

    @Test
    fun successSchedulesTwelveHours() {
        val s = sub(checked = now, attempt = now)
        assertEquals(
            now + 12 * hour,
            PodcastSubscriptionPlanner.nextCheckMs(s, now),
        )
        assertEquals(
            PodcastSubscriptionPlanner.CheckStatus.SCHEDULED,
            PodcastSubscriptionPlanner.checkStatus(s, now),
        )
        assertEquals(
            PodcastSubscriptionPlanner.CheckStatus.DUE,
            PodcastSubscriptionPlanner.checkStatus(
                s, now + 12 * hour,
            ),
        )
    }

    @Test
    fun failureRetriesAfterOneHourNotTwelve() {
        val s = sub(
            checked = now - 20 * hour,
            attempt = now,
            failure = now,
            error = "No internet",
        )
        assertEquals(
            now + hour,
            PodcastSubscriptionPlanner.nextCheckMs(s, now),
        )
        assertEquals(
            PodcastSubscriptionPlanner.CheckStatus.FAILED,
            PodcastSubscriptionPlanner.checkStatus(s, now),
        )
    }

    @Test
    fun oldFailureWithoutTimesIsDueNow() {
        val s = sub(checked = now - hour, error = "old save")
        assertEquals(0L, PodcastSubscriptionPlanner.nextCheckMs(s, now))
    }

    @Test
    fun clockMovedBackwardsNeverParksCheck() {
        val future = sub(checked = now + 30 * 24 * hour)
        assertEquals(
            now,
            PodcastSubscriptionPlanner.nextCheckMs(future, now),
        )
        assertTrue(
            PodcastSubscriptionPlanner.checkDue(
                now + hour, now,
            ),
        )
        val failedFuture = sub(
            attempt = now + hour,
            failure = now + hour,
            error = "x",
        )
        assertEquals(
            now,
            PodcastSubscriptionPlanner.nextCheckMs(
                failedFuture, now,
            ),
        )
    }

    @Test
    fun failureRecordsAttemptAndKeepsBaseline() {
        val failed = PodcastSubscriptionPlanner.applyCheckFailure(
            sub(checked = now - hour), "No internet", now,
        )
        assertEquals(now - hour, failed.lastCheckedMs)
        assertEquals(now, failed.lastAttemptMs)
        assertEquals(now, failed.lastFailureMs)
        assertEquals(listOf("old"), failed.seenIds)
    }

    @Test
    fun successClearsFailureTimes() {
        val failed = sub(
            checked = now - hour, attempt = now,
            failure = now, error = "x",
        )
        val (updated, _) = PodcastSubscriptionPlanner.applyCheck(
            failed,
            listOf(PodcastFeedEntry("old", "Ep")),
            emptySet(),
            now + hour,
        )
        assertNull(updated.lastError)
        assertEquals(now + hour, updated.lastAttemptMs)
        assertEquals(0L, updated.lastFailureMs)
    }

    @Test
    fun summaryCountsEachTruthOnce() {
        val summary = PodcastSubscriptionPlanner.checkSummary(
            listOf(
                sub("never"),
                sub(
                    "failed", checked = now - hour,
                    attempt = now, failure = now, error = "x",
                ),
                sub("due", checked = now - 12 * hour),
                sub("later", checked = now),
                sub("later", checked = now),
                sub(""),
            ),
            now,
        )
        assertEquals(4, summary.total)
        assertEquals(1, summary.never)
        assertEquals(1, summary.failed)
        // never + due are due; failed retries in an hour.
        assertEquals(2, summary.due)
        assertEquals(2, summary.scheduled)
        assertEquals(now + hour, summary.nextCheckMs)
    }

    @Test
    fun summaryWithNothingDueNamesEarliest() {
        val summary = PodcastSubscriptionPlanner.checkSummary(
            listOf(
                sub("a", checked = now),
                sub("b", checked = now - 6 * hour),
            ),
            now,
        )
        assertEquals(0, summary.due)
        assertEquals(now + 6 * hour, summary.nextCheckMs)
    }

    @Test
    fun codecRoundTripsNewTimesAndReadsOldSave() {
        val s = sub(
            checked = now, attempt = now + 1,
            failure = now + 2, error = "x",
        )
        assertEquals(
            listOf(s),
            PodcastSubscriptionStoreCodec.decode(
                PodcastSubscriptionStoreCodec.encode(listOf(s)),
            ),
        )
        val oldLine = listOf(
            "u", "Title", "true", "false", "5000", "2",
            "No internet", "id1", "1000",
        ).joinToString("\t")
        val old = PodcastSubscriptionStoreCodec.decode(oldLine)
        assertEquals(1, old.size)
        assertEquals(0L, old[0].lastAttemptMs)
        assertEquals(0L, old[0].lastFailureMs)
        assertEquals("No internet", old[0].lastError)
    }

    @Test
    fun codecClampsNegativeTimes() {
        val s = sub(attempt = -5, failure = -9)
        val decoded = PodcastSubscriptionStoreCodec.decode(
            PodcastSubscriptionStoreCodec.encode(listOf(s)),
        )
        assertEquals(0L, decoded[0].lastAttemptMs)
        assertEquals(0L, decoded[0].lastFailureMs)
    }

    @Test
    fun diagnosticsCountsClampToTotal() {
        val counts = DiagnosticsReport.queueCounts(
            emptyList(),
            subscriptionTotal = 2,
            subscriptionFailed = 9,
            subscriptionDue = -1,
            subscriptionNever = 1,
        )
        assertEquals(2, counts.subscriptionTotal)
        assertEquals(2, counts.subscriptionFailed)
        assertEquals(0, counts.subscriptionDue)
        assertEquals(1, counts.subscriptionNever)
        assertFalse(counts.subscriptionFailed > counts.subscriptionTotal)
    }
}
