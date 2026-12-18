package com.offerpk.musicdownloader.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadHealthTest {

    private fun healthy() = DownloadHealth.Input(
        engineReady = true,
        network = DownloadHealth.NetworkState.UNMETERED,
        deviceFreeBytes = 20_000_000_000L,
        deviceTotalBytes = 64_000_000_000L,
        cacheBytes = 10_000_000L,
        cacheLimitBytes = 256L * 1024L * 1024L,
        leftoverCount = 0,
        leftoverBytes = 0L,
        activeJobs = 1,
        queuedJobs = 2,
        failedJobs = 0,
        recentErrorEntries = 0,
        recentErrorOccurrences = 0,
    )

    private fun codes(result: DownloadHealth.Result) =
        result.issues.map { it.code }

    @Test
    fun healthySignalsScoreFullWithNoIssues() {
        val result = DownloadHealth.evaluate(healthy())
        assertEquals(100, result.earned)
        assertEquals(100, result.maxKnown)
        assertEquals(100, result.percent)
        assertEquals(DownloadHealth.Grade.EXCELLENT, result.grade)
        assertEquals(4, result.knownChecks)
        assertTrue(result.issues.isEmpty())
    }

    @Test
    fun unknownSignalsAreExcludedNotGuessed() {
        val result = DownloadHealth.evaluate(
            healthy().copy(
                engineReady = null,
                network = DownloadHealth.NetworkState.UNKNOWN,
                deviceFreeBytes = null,
                deviceTotalBytes = null,
                cacheBytes = null,
                leftoverCount = null,
                leftoverBytes = null,
            ),
        )
        // Only the queue check is known: 30/30, never a fake 30/100.
        assertEquals(30, result.earned)
        assertEquals(30, result.maxKnown)
        assertEquals(100, result.percent)
        assertEquals(1, result.knownChecks)
        assertEquals(
            listOf(null, null, null, 30),
            result.sections.map { it.score },
        )
    }

    @Test
    fun nothingKnownHasNoScore() {
        val result = DownloadHealth.evaluate(
            healthy().copy(
                engineReady = null,
                network = DownloadHealth.NetworkState.UNKNOWN,
                deviceFreeBytes = null,
                deviceTotalBytes = null,
                // Queue is always countable in the app, so force the
                // unknown path through the grade helper instead.
            ),
        )
        assertEquals(1, result.knownChecks)
        assertEquals(
            DownloadHealth.Grade.UNKNOWN,
            DownloadHealth.gradeFor(null),
        )
    }

    @Test
    fun engineNotReadyAndOfflineAreCriticalAndSortedFirst() {
        val result = DownloadHealth.evaluate(
            healthy().copy(
                engineReady = false,
                network = DownloadHealth.NetworkState.OFFLINE,
                queuedJobs = 20,
            ),
        )
        assertEquals(0, result.sections[0].score)
        assertEquals(0, result.sections[1].score)
        assertEquals(
            DownloadHealth.IssueCode.NETWORK_OFFLINE,
            result.issues.first().code,
        )
        assertTrue(
            codes(result).contains(
                DownloadHealth.IssueCode.ENGINE_NOT_READY,
            ),
        )
        // Backlog is info, so it sorts after the critical issues.
        assertEquals(
            DownloadHealth.IssueCode.QUEUE_BACKLOG,
            result.issues.last().code,
        )
    }

    @Test
    fun meteredAndLimitedNetworkDeductLessThanOffline() {
        val metered = DownloadHealth.evaluate(
            healthy().copy(
                network = DownloadHealth.NetworkState.METERED,
            ),
        )
        assertEquals(15, metered.sections[1].score)
        assertEquals(
            listOf(DownloadHealth.IssueCode.NETWORK_METERED),
            codes(metered),
        )
        val limited = DownloadHealth.evaluate(
            healthy().copy(
                network = DownloadHealth.NetworkState.LIMITED,
            ),
        )
        assertEquals(10, limited.sections[1].score)
        assertEquals(
            listOf(DownloadHealth.IssueCode.NETWORK_LIMITED),
            codes(limited),
        )
    }

    @Test
    fun storageThresholdsUseFreeBytesAndRatio() {
        fun storage(free: Long, total: Long) =
            DownloadHealth.evaluate(
                healthy().copy(
                    deviceFreeBytes = free,
                    deviceTotalBytes = total,
                ),
            )
        val critical = storage(400_000_000L, 64_000_000_000L)
        assertEquals(0, critical.sections[2].score)
        assertEquals(
            listOf(DownloadHealth.IssueCode.STORAGE_CRITICAL),
            codes(critical),
        )
        // Plenty of bytes but under 2% of a huge device is critical.
        assertEquals(
            0,
            storage(1_000_000_000L, 128_000_000_000L)
                .sections[2].score,
        )
        val low = storage(1_500_000_000L, 32_000_000_000L)
        assertEquals(8, low.sections[2].score)
        assertEquals(
            listOf(DownloadHealth.IssueCode.STORAGE_LOW),
            codes(low),
        )
        val tight = storage(4_000_000_000L, 64_000_000_000L)
        assertEquals(16, tight.sections[2].score)
        assertEquals(
            listOf(DownloadHealth.IssueCode.STORAGE_TIGHT),
            codes(tight),
        )
        // Free larger than total is clamped, never over 100%.
        assertEquals(
            25,
            storage(200_000_000_000L, 64_000_000_000L)
                .sections[2].score,
        )
        // A zero/negative total is unknown, not a zero score.
        assertNull(storage(1_000L, 0L).sections[2].score)
    }

    @Test
    fun cacheAndLeftoversDeductCappedAndNeverBelowZero() {
        val result = DownloadHealth.evaluate(
            healthy().copy(
                deviceFreeBytes = 100_000_000L,
                cacheBytes = 900_000_000L,
                leftoverCount = 40,
                leftoverBytes = 50_000_000L,
            ),
        )
        assertEquals(0, result.sections[2].score)
        assertTrue(
            codes(result).contains(
                DownloadHealth.IssueCode.CACHE_OVER_LIMIT,
            ),
        )
        val leftover = result.issues.first {
            it.code == DownloadHealth.IssueCode.LEFTOVER_FILES
        }
        assertEquals(5, leftover.deduction)
        assertEquals(40, leftover.detailCount)
        // Cache exactly at the limit is fine.
        val atLimit = DownloadHealth.evaluate(
            healthy().copy(cacheBytes = healthy().cacheLimitBytes),
        )
        assertTrue(atLimit.issues.isEmpty())
    }

    @Test
    fun queueFailuresBacklogAndRepeatsAreCapped() {
        val result = DownloadHealth.evaluate(
            healthy().copy(
                queuedJobs = 11,
                failedJobs = 10,
                recentErrorEntries = 20,
                recentErrorOccurrences = 200,
            ),
        )
        // 18 (failed cap) + 5 (backlog) + 7 (repeats cap) = 30.
        assertEquals(0, result.sections[3].score)
        val failed = result.issues.first {
            it.code == DownloadHealth.IssueCode.QUEUE_FAILED
        }
        assertEquals(18, failed.deduction)
        assertEquals(DownloadHealth.Severity.CRITICAL, failed.severity)
        val oneFailed = DownloadHealth.evaluate(
            healthy().copy(failedJobs = 1),
        )
        assertEquals(24, oneFailed.sections[3].score)
        assertEquals(
            DownloadHealth.Severity.WARNING,
            oneFailed.issues.single().severity,
        )
        // Active work and a small queue never deduct.
        val busy = DownloadHealth.evaluate(
            healthy().copy(activeJobs = 3, queuedJobs = 10),
        )
        assertTrue(busy.issues.isEmpty())
    }

    @Test
    fun repeatedErrorsNeedRealRepetition() {
        val few = DownloadHealth.evaluate(
            healthy().copy(
                recentErrorEntries = 2,
                recentErrorOccurrences = 2,
            ),
        )
        assertTrue(few.issues.isEmpty())
        val repeated = DownloadHealth.evaluate(
            healthy().copy(
                recentErrorEntries = 1,
                recentErrorOccurrences = 5,
            ),
        )
        assertEquals(
            listOf(DownloadHealth.IssueCode.REPEATED_ERRORS),
            codes(repeated),
        )
        assertEquals(5, repeated.issues.single().detailCount)
    }

    @Test
    fun negativeCountsAreSanitized() {
        val result = DownloadHealth.evaluate(
            healthy().copy(
                queuedJobs = -5,
                failedJobs = -1,
                recentErrorEntries = -2,
                recentErrorOccurrences = -9,
                leftoverCount = -3,
                cacheBytes = -100L,
            ),
        )
        assertEquals(100, result.percent)
        assertTrue(result.issues.isEmpty())
    }

    @Test
    fun gradeBoundaries() {
        assertEquals(
            DownloadHealth.Grade.EXCELLENT,
            DownloadHealth.gradeFor(90),
        )
        assertEquals(
            DownloadHealth.Grade.GOOD,
            DownloadHealth.gradeFor(89),
        )
        assertEquals(
            DownloadHealth.Grade.GOOD,
            DownloadHealth.gradeFor(75),
        )
        assertEquals(
            DownloadHealth.Grade.FAIR,
            DownloadHealth.gradeFor(55),
        )
        assertEquals(
            DownloadHealth.Grade.POOR,
            DownloadHealth.gradeFor(35),
        )
        assertEquals(
            DownloadHealth.Grade.CRITICAL,
            DownloadHealth.gradeFor(34),
        )
    }

    @Test
    fun reportLinesCarryCodesAndCountsOnly() {
        val result = DownloadHealth.evaluate(
            healthy().copy(
                network = DownloadHealth.NetworkState.METERED,
                failedJobs = 2,
            ),
        )
        val lines = DownloadHealth.reportLines(result)
        val text = lines.joinToString("\n")
        assertTrue(text.contains("Download health: 78% (78/100"))
        assertTrue(text.contains("health network: 15/25"))
        assertTrue(text.contains("NETWORK_METERED (-10)"))
        assertTrue(text.contains("QUEUE_FAILED (-12)"))
        assertFalse(text.contains("http"))
        assertFalse(text.contains("/storage"))
        assertFalse(text.contains(".mp3"))
        val unknown = DownloadHealth.reportLines(
            DownloadHealth.evaluate(
                healthy().copy(
                    engineReady = null,
                    network = DownloadHealth.NetworkState.UNKNOWN,
                    deviceFreeBytes = null,
                    deviceTotalBytes = null,
                ),
            ),
        ).joinToString("\n")
        assertTrue(unknown.contains("health engine: unknown"))
        assertTrue(unknown.contains("1/4 checks known"))
    }
}
