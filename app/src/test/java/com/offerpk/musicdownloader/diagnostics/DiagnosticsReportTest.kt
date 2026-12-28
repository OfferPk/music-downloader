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
    fun sanitizeRemovesBareDomainYouTubeLinks() {
        // v3.78: no scheme, so the https?:// rule missed these,
        // but the path still carried the video id.
        val cleaned = DiagnosticsReport.sanitize(
            "failed youtube.com/watch?v=dQw4w9WgXcQ and " +
                "youtu.be/dQw4w9WgXcQ?si=abc123 and " +
                "music.youtube.com/watch?v=dQw4w9WgXcQ",
        )
        assertFalse(cleaned.contains("dQw4w9WgXcQ"))
        assertFalse(cleaned.contains("youtube.com"))
        assertFalse(cleaned.contains("youtu.be"))
        assertTrue(cleaned.contains("[link removed]"))
        // A plain mention of the site, no path/id, is ordinary
        // words and survives.
        assertEquals(
            "youtube.com is down right now",
            DiagnosticsReport.sanitize(
                "youtube.com is down right now",
            ),
        )
    }

    @Test
    fun sanitizeRemovesExtractorLineVideoId() {
        // v3.78: yt-dlp "[youtube] <id>: ..." names the exact
        // video; the tag stays, the 11-char id goes.
        assertEquals(
            "[youtube] [id removed]: Downloading webpage",
            DiagnosticsReport.sanitize(
                "[youtube] dQw4w9WgXcQ: Downloading webpage",
            ),
        )
        // Ordinary words after the tag are not an id.
        assertEquals(
            "[youtube] Extracting webpage",
            DiagnosticsReport.sanitize(
                "[youtube] Extracting webpage",
            ),
        )
    }

    @Test
    fun sanitizeRemovesIpv4ButKeepsOrdinaryNumbers() {
        // v3.78: LAN/public address (with port) names the
        // user's network and goes.
        val cleaned = DiagnosticsReport.sanitize(
            "connect to 192.168.1.10:8080 failed, " +
                "host 10.0.0.5 unreachable",
        )
        assertFalse(cleaned.contains("192.168"))
        assertFalse(cleaned.contains("10.0.0.5"))
        assertTrue(cleaned.contains("[address removed]"))
        // Not addresses: dotted version, out-of-range octet,
        // decimal size and error code all survive.
        val kept = DiagnosticsReport.sanitize(
            "yt-dlp 2025.01.01 build 999.1.2.3 " +
                "size 3.5 MB HTTP Error 403",
        )
        assertTrue(kept.contains("2025.01.01"))
        assertTrue(kept.contains("999.1.2.3"))
        assertTrue(kept.contains("3.5 MB"))
        assertTrue(kept.contains("403"))
    }

    @Test
    fun sanitizeKeepsOrdinaryErrorTextUnchanged() {
        assertEquals(
            "Download failed after 3 retries in " +
                "12.5 seconds, error 403",
            DiagnosticsReport.sanitize(
                "Download failed after 3 retries in " +
                    "12.5 seconds, error 403",
            ),
        )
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

    @Test
    fun aiLastStatusAllowlistDropsPoison() {
        // Known stored shapes map to their code.
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.NONE,
            DiagnosticsReport.aiLastStatusCode(""),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.NONE,
            DiagnosticsReport.aiLastStatusCode(null),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.OFF,
            DiagnosticsReport.aiLastStatusCode("off"),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.WAITING_WIFI,
            DiagnosticsReport.aiLastStatusCode("waiting_wifi"),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.ADDED,
            DiagnosticsReport.aiLastStatusCode("added_3"),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.ADDED,
            DiagnosticsReport.aiLastStatusCode("added_3_NAAT"),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.MIXED,
            DiagnosticsReport.aiLastStatusCode(
                "mixed_q1_w2_c3_SONGS",
            ),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.SEARCH_FAILED,
            DiagnosticsReport.aiLastStatusCode(
                "search_failed_QAWWALI",
            ),
        )
        // Poison never survives as itself: only OTHER.
        val poison = "key=AIzaSySecret https://evil.example " +
            "My Private Song +92 300 1234567"
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.OTHER,
            DiagnosticsReport.aiLastStatusCode(poison),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.OTHER,
            DiagnosticsReport.aiLastStatusCode("added_9999"),
        )
        assertEquals(
            DiagnosticsReport.AiLastStatusCode.OTHER,
            DiagnosticsReport.aiLastStatusCode("off extra"),
        )
    }

    @Test
    fun radioCodecAndStateAllowlistsDropPoison() {
        assertEquals(
            DiagnosticsReport.RadioCodec.MP3,
            DiagnosticsReport.radioCodec("MP3"),
        )
        assertEquals(
            DiagnosticsReport.RadioCodec.AAC_PLUS,
            DiagnosticsReport.radioCodec("aac+"),
        )
        assertEquals(
            DiagnosticsReport.RadioCodec.OGG,
            DiagnosticsReport.radioCodec("vorbis"),
        )
        assertEquals(
            DiagnosticsReport.RadioCodec.UNKNOWN,
            DiagnosticsReport.radioCodec(
                "https://evil.example/stream?token=secret",
            ),
        )
        assertEquals(
            DiagnosticsReport.RadioCodec.UNKNOWN,
            DiagnosticsReport.radioCodec(null),
        )
        assertEquals(
            DiagnosticsReport.RadioPlaybackState.IDLE,
            DiagnosticsReport.radioPlaybackState(1),
        )
        assertEquals(
            DiagnosticsReport.RadioPlaybackState.BUFFERING,
            DiagnosticsReport.radioPlaybackState(2),
        )
        assertEquals(
            DiagnosticsReport.RadioPlaybackState.READY,
            DiagnosticsReport.radioPlaybackState(3),
        )
        assertEquals(
            DiagnosticsReport.RadioPlaybackState.ENDED,
            DiagnosticsReport.radioPlaybackState(4),
        )
        assertEquals(
            DiagnosticsReport.RadioPlaybackState.UNKNOWN,
            DiagnosticsReport.radioPlaybackState(99),
        )
    }

    @Test
    fun aiAndRadioLinesAreCountsOnlyAndClamped() {
        val report = DiagnosticsReport.build(
            input().copy(
                ai = DiagnosticsReport.AiCounts(
                    dailyEnabled = true,
                    keySaved = true,
                    keyState = DiagnosticsReport
                        .AiKeyState.SAVED,
                    todayCount = 3,
                    todayRemaining = 2,
                    queued = 4,
                    downloaded = 10,
                    removed = -5,
                    failed = 1,
                    indexCacheEntries = 7,
                    lastStatus = DiagnosticsReport
                        .aiLastStatusCode(
                            "poison https://evil.example",
                        ),
                ),
                radio = DiagnosticsReport.RadioCounts(
                    active = true,
                    state = DiagnosticsReport
                        .radioPlaybackState(3),
                    declaredBitrateKbps = 99_999,
                    codec = DiagnosticsReport.radioCodec(
                        "evil-codec-name",
                    ),
                    errorCode = 2001,
                    favourites = 6,
                    cacheEntries = 2,
                    cacheStations = 40,
                    cacheAgeDays = 3,
                ),
            ),
        )
        assertTrue(
            report.contains(
                "AI daily songs: on; key state: saved; " +
                    "today 3, remaining 2",
            ),
        )
        assertTrue(
            report.contains(
                "AI entries: queued 4, downloaded 10, " +
                    "removed 0, failed 1; index cache 7; " +
                    "last status other",
            ),
        )
        assertTrue(
            report.contains(
                "Radio: active yes; state ready; " +
                    "declared bitrate 1024 kbps; " +
                    "codec UNKNOWN; error code 2001",
            ),
        )
        assertTrue(
            report.contains(
                "Radio saved: favourites 6; " +
                    "cache entries 2, stations 40, " +
                    "newest age 3 day(s)",
            ),
        )
        assertFalse(report.contains("evil"))
        assertFalse(report.contains("99999"))
    }

    @Test
    fun radioInactiveAndUnknownAgeLines() {
        val report = DiagnosticsReport.build(
            input().copy(
                radio = DiagnosticsReport.RadioCounts(
                    active = false,
                    declaredBitrateKbps = -50,
                ),
            ),
        )
        assertTrue(
            report.contains(
                "Radio: active no; state unknown; " +
                    "declared bitrate 0 kbps; " +
                    "codec UNKNOWN; error code none",
            ),
        )
        assertTrue(report.contains("newest age unknown"))
        // No AI counts passed: no AI lines invented.
        assertFalse(report.contains("AI daily songs"))
    }
}
