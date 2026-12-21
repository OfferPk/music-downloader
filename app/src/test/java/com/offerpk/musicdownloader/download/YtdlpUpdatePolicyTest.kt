package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class YtdlpUpdatePolicyTest {

    private val hour = 60L * 60L * 1000L
    private val day = 24L * hour
    private val now = 1_800_000_000_000L

    @Test
    fun neverUpdated_isDue() {
        assertTrue(YtdlpUpdatePolicy.autoUpdateDue(now, 0L, 0L))
    }

    @Test
    fun successWithinDay_notDue() {
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(now, now - hour, 0L),
        )
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, now - day + 1L, 0L,
            ),
        )
    }

    @Test
    fun successOlderThanDay_isDue() {
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(now, now - day, 0L),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, now - 7L * day, 0L,
            ),
        )
    }

    @Test
    fun failureDoesNotBlockForADay() {
        // The v3.06 bug: a failed attempt consumed the whole
        // 24 hours. Now only the short backoff applies, even
        // when no update has ever succeeded.
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(now, 0L, now - 1L),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, 0L, now - hour,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, now - 2L * day, now - 2L * hour,
            ),
        )
    }

    @Test
    fun recentFailureBacksOffEvenWhenSuccessIsOld() {
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, now - 3L * day, now - 30L * 60L * 1000L,
            ),
        )
    }

    @Test
    fun futureTimestampsDoNotLockUpdatesOut() {
        // Clock moved backwards after stamping: due again
        // rather than locked out past the interval.
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(now, now + day, 0L),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(now, 0L, now + hour),
        )
    }

    @Test
    fun failureBackoffGrowsAndCaps() {
        // v3.31: 1h, 2h, then capped at 4h.
        assertEquals(hour, YtdlpUpdatePolicy.failureBackoffMs(1))
        assertEquals(
            2L * hour, YtdlpUpdatePolicy.failureBackoffMs(2),
        )
        assertEquals(
            4L * hour, YtdlpUpdatePolicy.failureBackoffMs(3),
        )
        assertEquals(
            4L * hour, YtdlpUpdatePolicy.failureBackoffMs(99),
        )
        // Three failures in a row: not due at 2h, due at 4h.
        assertFalse(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, 0L, now - 2L * hour, failureCount = 3,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.autoUpdateDue(
                now, 0L, now - 4L * hour, failureCount = 3,
            ),
        )
    }

    @Test
    fun manualTapIgnoresClocksButNotARunningUpdate() {
        // canStart takes no clock at all: a manual tap is
        // gated only by an update already running.
        assertTrue(YtdlpUpdatePolicy.canStart(false))
        assertFalse(YtdlpUpdatePolicy.canStart(true))
    }

    // --- v3.48: own-task guard (the dead-code fix) ---

    @Test
    fun ownTaskOnly_updateAllowed() {
        // T01: downloadOne runs inside its own ACTIVE task.
        assertTrue(
            YtdlpUpdatePolicy.canStartForOwnTask(
                alreadyRunning = false,
                activeDownloads = 1,
                ownTaskActive = true,
            ),
        )
    }

    @Test
    fun otherDownloadActive_updateDenied() {
        // T02: never replace under another task's process.
        assertFalse(
            YtdlpUpdatePolicy.canStartForOwnTask(
                alreadyRunning = false,
                activeDownloads = 2,
                ownTaskActive = true,
            ),
        )
        assertFalse(
            YtdlpUpdatePolicy.canStartForOwnTask(
                alreadyRunning = false,
                activeDownloads = 1,
                ownTaskActive = false,
            ),
        )
    }

    @Test
    fun noActiveAndClamp_updateAllowed() {
        // T03 + T06: zero active, and a wrong own-flag can
        // never make a negative count block the update.
        assertTrue(
            YtdlpUpdatePolicy.canStartForOwnTask(
                false, 0, ownTaskActive = false,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.canStartForOwnTask(
                false, 0, ownTaskActive = true,
            ),
        )
    }

    @Test
    fun alreadyRunning_updateDeniedForOwnTask() {
        // T04/T05: double-tap / second update never starts.
        assertFalse(
            YtdlpUpdatePolicy.canStartForOwnTask(
                alreadyRunning = true,
                activeDownloads = 1,
                ownTaskActive = true,
            ),
        )
    }

    // --- v3.48: pre-download freshness ---

    @Test
    fun neverUpdated_needsUpdateEvenAfterFailure() {
        // T08/T09 regression: a failure stamp (not an input
        // here at all) must not close the path — only a
        // success does. Fresh-looking version or not, a
        // never-updated extractor refreshes first.
        assertTrue(
            YtdlpUpdatePolicy.needsUpdateBeforeDownload(
                lastSuccessMs = 0L,
                version = "2026.12.20",
                nowMs = now,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.needsUpdateBeforeDownload(
                lastSuccessMs = 0L,
                version = null,
                nowMs = now,
            ),
        )
    }

    @Test
    fun recentSuccess_noUpdateLoopEvenIfStaleOrUnknown() {
        // T24: updated within a day = newest offered; do
        // not force an update before every download.
        assertFalse(
            YtdlpUpdatePolicy.needsUpdateBeforeDownload(
                lastSuccessMs = now - hour,
                version = "2020.01.01",
                nowMs = now,
            ),
        )
        assertFalse(
            YtdlpUpdatePolicy.needsUpdateBeforeDownload(
                lastSuccessMs = now - hour,
                version = null,
                nowMs = now,
            ),
        )
    }

    @Test
    fun oldSuccessFreshVersion_noPreDownloadUpdate() {
        // T10: version date itself is fresh.
        val versionDay = YtdlpUpdatePolicy
            .parseVersionEpochDay("2026.12.01")!!
        val at = (versionDay + 10) * day
        assertFalse(
            YtdlpUpdatePolicy.needsUpdateBeforeDownload(
                lastSuccessMs = at - 7 * day,
                version = "2026.12.01",
                nowMs = at,
            ),
        )
    }

    @Test
    fun oldSuccessStaleOrUnknownVersion_needsUpdate() {
        // T14/T15 at the needs level.
        val versionDay = YtdlpUpdatePolicy
            .parseVersionEpochDay("2026.12.01")!!
        val at = (versionDay + 31) * day
        assertTrue(
            YtdlpUpdatePolicy.needsUpdateBeforeDownload(
                lastSuccessMs = at - 7 * day,
                version = "2026.12.01",
                nowMs = at,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.needsUpdateBeforeDownload(
                lastSuccessMs = at - 7 * day,
                version = null,
                nowMs = at,
            ),
        )
    }

    @Test
    fun clockBackwardsPastSuccess_needsUpdateOnce() {
        assertTrue(
            YtdlpUpdatePolicy.needsUpdateBeforeDownload(
                lastSuccessMs = now + day,
                version = "2026.12.20",
                nowMs = now,
            ),
        )
    }

    // --- v3.48: version staleness ---

    @Test
    fun versionExactly30Days_fresh31_stale() {
        // T13/T14 boundary.
        val versionDay = YtdlpUpdatePolicy
            .parseVersionEpochDay("2026.11.21")!!
        assertFalse(
            YtdlpUpdatePolicy.isVersionStale(
                "2026.11.21", (versionDay + 30) * day,
            ),
        )
        assertTrue(
            YtdlpUpdatePolicy.isVersionStale(
                "2026.11.21", (versionDay + 31) * day,
            ),
        )
    }

    @Test
    fun unknownVersion_isStaleNeverCrash() {
        // T15.
        assertTrue(YtdlpUpdatePolicy.isVersionStale(null, now))
        assertTrue(YtdlpUpdatePolicy.isVersionStale("", now))
        assertTrue(
            YtdlpUpdatePolicy.isVersionStale("garbage", now),
        )
        assertTrue(
            YtdlpUpdatePolicy.isVersionStale(
                "2026.13.40", now,
            ),
        )
    }

    @Test
    fun futureVersion_notStaleNoLoop() {
        // T16: phone clock behind the build date.
        val versionDay = YtdlpUpdatePolicy
            .parseVersionEpochDay("2026.12.21")!!
        assertFalse(
            YtdlpUpdatePolicy.isVersionStale(
                "2026.12.21", (versionDay - 5) * day,
            ),
        )
    }

    @Test
    fun versionFormats_parseOrUnknown() {
        // T17: suffix builds parse; junk is unknown.
        val plain = YtdlpUpdatePolicy
            .parseVersionEpochDay("2025.01.01")
        assertEquals(
            plain,
            YtdlpUpdatePolicy
                .parseVersionEpochDay("2025.01.01.123"),
        )
        assertEquals(
            plain,
            YtdlpUpdatePolicy
                .parseVersionEpochDay(" 2025.1.1-nightly "),
        )
        assertEquals(
            null,
            YtdlpUpdatePolicy
                .parseVersionEpochDay("2025-01-01"),
        )
        // Known epoch anchor: 1970-01-01 is out of range,
        // 2025-01-01 is epoch day 20089.
        assertEquals(20089L, plain)
    }

    // --- v3.48: error details header ---

    @Test
    fun errorHeader_carriesVersionAndClient() {
        // T21 (header half; ERROR line rides below it).
        assertEquals(
            "yt-dlp version: 2026.12.20\n" +
                "client: visionos",
            YtdlpUpdatePolicy.errorDetailsHeader(
                "2026.12.20", "visionos",
            ),
        )
        assertEquals(
            "yt-dlp version: 2026.12.20\nclient: default",
            YtdlpUpdatePolicy.errorDetailsHeader(
                "2026.12.20", null,
            ),
        )
    }

    @Test
    fun errorHeader_missingPartsSayUnknownAndSanitise() {
        // T22: no blank, no crash, no private material —
        // only version/client characters survive.
        assertEquals(
            "yt-dlp version: unknown\nclient: default",
            YtdlpUpdatePolicy.errorDetailsHeader(null, null),
        )
        val header = YtdlpUpdatePolicy.errorDetailsHeader(
            "2026.12.20\nCookie: secret",
            "visionos; rm -rf",
        )
        assertFalse(header.contains("secret"))
        assertFalse(header.contains("Cookie"))
        assertFalse(header.contains(";"))
    }
}
