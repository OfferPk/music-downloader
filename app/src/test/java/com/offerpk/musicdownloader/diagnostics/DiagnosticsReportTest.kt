package com.offerpk.musicdownloader.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsReportTest {

    private fun input(
        errors: List<DiagnosticsReport.ErrorEntry> = emptyList(),
    ) = DiagnosticsReport.Input(
        versionName = "2.45",
        versionCode = 48L,
        androidRelease = "14",
        androidSdk = 34,
        engineReady = true,
        ytdlpVersion = "2025.01.01",
        librarySongCount = 12,
        storage = listOf(
            DiagnosticsReport.StorageLine("library", 12, 50_000_000L),
            DiagnosticsReport.StorageLine("cache", 3, 1_500_000L),
        ),
        deviceFreeBytes = 2_000_000_000L,
        deviceTotalBytes = 64_000_000_000L,
        queue = DiagnosticsReport.QueueCounts(
            active = 1, queued = 2, done = 3, failed = 1, cancelled = 0,
        ),
        activeOwners = listOf("youtube"),
        errors = errors,
    )

    @Test
    fun reportCarriesVersionStorageQueueAndErrors() {
        val report = DiagnosticsReport.build(
            input(
                listOf(
                    DiagnosticsReport.ErrorEntry(
                        "youtube",
                        "Download failed",
                        "HTTP Error 403: Forbidden",
                    ),
                ),
            ),
        )
        assertTrue(report.contains("App: 2.45 (48)"))
        assertTrue(report.contains("Android: 14 (SDK 34)"))
        assertTrue(report.contains("yt-dlp: 2025.01.01"))
        assertTrue(report.contains("Library songs: 12"))
        assertTrue(report.contains("library: 12 file(s), 50.0 MB"))
        assertTrue(report.contains("device free: 2.00 GB of 64.00 GB"))
        assertTrue(
            report.contains(
                "active 1, queued 2, done 3, failed 1, cancelled 0",
            ),
        )
        assertTrue(report.contains("Active engines: youtube"))
        assertTrue(report.contains("[youtube] Download failed"))
        assertTrue(report.contains("HTTP Error 403: Forbidden"))
    }

    @Test
    fun reportNeverCarriesLinksPathsEmailsOrTokens() {
        val report = DiagnosticsReport.build(
            input(
                listOf(
                    DiagnosticsReport.ErrorEntry(
                        owner = "someone@example.com",
                        message = "Failed for https://youtu.be/abc123 " +
                            "token=supersecretvalue",
                        details = "ERROR: /storage/emulated/0/Music/" +
                            "private song.mp3 ghp_0123456789abcdef " +
                            "Bearer abc.def.ghi mail me@example.com " +
                            "call +92 300 1234567",
                    ),
                ),
            ),
        )
        assertFalse(report.contains("youtu.be"))
        assertFalse(report.contains("supersecretvalue"))
        assertFalse(report.contains("/storage/emulated"))
        assertFalse(report.contains("private song"))
        assertFalse(report.contains("song.mp3"))
        assertFalse(report.contains("ghp_"))
        assertFalse(report.contains("abc.def.ghi"))
        assertFalse(report.contains("example.com"))
        assertFalse(report.contains("1234567"))
        assertTrue(report.contains("[link removed]"))
        assertTrue(report.contains("[path removed]"))
        assertTrue(report.contains("[token removed]"))
        assertTrue(report.contains("[other]"))
    }

    @Test
    fun sanitizeTruncatesAndCollapsesWhitespace() {
        val cleaned = DiagnosticsReport.sanitize(
            "line one\n\n   line   two " + "word ".repeat(100),
            maxChars = 40,
        )
        assertFalse(cleaned.contains("\n"))
        assertTrue(cleaned.startsWith("line one line two"))
        assertTrue(cleaned.length <= 41)
        assertTrue(cleaned.endsWith("…"))
    }

    @Test
    fun queueCountsReadsStatusNames() {
        val counts = DiagnosticsReport.queueCounts(
            listOf(
                "ACTIVE", "QUEUED", "QUEUED", "DONE",
                "FAILED", "CANCELLED", "SOMETHING_ELSE",
            ),
        )
        assertEquals(1, counts.active)
        assertEquals(2, counts.queued)
        assertEquals(1, counts.done)
        assertEquals(1, counts.failed)
        assertEquals(1, counts.cancelled)
    }

    @Test
    fun errorsAreCappedDedupedAndOwnersWhitelisted() {
        val many = (1..8).map {
            DiagnosticsReport.ErrorEntry("tiktok", "Error $it")
        } + DiagnosticsReport.ErrorEntry("tiktok", "Error 1") +
            DiagnosticsReport.ErrorEntry("stranger", "Odd failure")
        val cleaned = DiagnosticsReport.cleanErrors(many)
        assertEquals(DiagnosticsReport.MAX_ERRORS, cleaned.size)
        assertEquals(
            cleaned.size,
            cleaned.map { it.message }.distinct().size,
        )
        assertEquals(
            "other",
            DiagnosticsReport.safeOwner("stranger"),
        )
        assertEquals(
            "facebook",
            DiagnosticsReport.safeOwner(" Facebook "),
        )
    }

    @Test
    fun emptyStateAndByteFormatting() {
        val report = DiagnosticsReport.build(
            input().copy(
                storage = emptyList(),
                deviceFreeBytes = null,
                deviceTotalBytes = null,
                activeOwners = emptyList(),
                ytdlpVersion = "bad version!!",
            ),
        )
        assertTrue(report.contains("not scanned yet"))
        assertTrue(report.contains("Active engines: none"))
        assertTrue(report.contains("Last errors:\n- none"))
        assertFalse(report.contains("bad version"))
        assertEquals("0 B", DiagnosticsReport.formatBytes(-5L))
        assertEquals("999 B", DiagnosticsReport.formatBytes(999L))
        assertEquals("1.5 KB", DiagnosticsReport.formatBytes(1_500L))
        assertEquals("1.5 MB", DiagnosticsReport.formatBytes(1_500_000L))
    }
}
