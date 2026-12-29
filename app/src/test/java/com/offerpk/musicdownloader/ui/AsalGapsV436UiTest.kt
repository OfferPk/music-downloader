package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.R
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiTagPolicy
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.diagnostics.DiagnosticsEnginePolicy
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.playback.PlayIntentPolicy
import com.offerpk.musicdownloader.playback.QueueMoveToNextPolicy
import com.offerpk.musicdownloader.playback.TransportAvailabilityPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.36 UI/AI asal gaps: Try More status truth, FAILED
 * retry gate, status-based AI row labels, smart-playlist
 * search filtering, buffering + transport truth, queue
 * move-to-next, AI tag consistency, settings-search doors
 * and diagnostics auto-backup / engine-checking truth.
 * Pure logic only — Compose wiring sits over these rules.
 */
class AsalGapsV436UiTest {

    private fun song(
        id: Long,
        title: String = "Song $id",
        uploader: String = "Artist $id",
        category: String = "SONGS",
        isAiDownload: Boolean = false,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = title,
        uploader = uploader,
        durationSec = 180L,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        category = category,
        isAiDownload = isAiDownload,
    )

    private fun entry(
        videoId: String = "v1",
        status: AiSongStatus = AiSongStatus.FAILED,
        category: ContentCategory = ContentCategory.SONGS,
        attempts: Int = 3,
        addedAtMs: Long = 1000L,
    ) = AiSongEntry(
        videoId = videoId,
        title = "Title $videoId",
        artist = "Artist",
        category = category,
        day = "2026-12-28",
        status = status,
        attempts = attempts,
        addedAtMs = addedAtMs,
    )

    // ---- 1. Try More status truth ----

    @Test
    fun moreStatusAddedWaitingCheckingCarryRealCounts() {
        assertEquals(
            AiMoreStatusText(R.string.ai_more_added_count, listOf(5)),
            aiMoreStatusText("added_5_SONGS"),
        )
        assertEquals(
            AiMoreStatusText(R.string.ai_more_waiting_count, listOf(3)),
            aiMoreStatusText("waiting_3_NAAT"),
        )
        assertEquals(
            AiMoreStatusText(R.string.ai_more_checking_count, listOf(2)),
            aiMoreStatusText("checking_2_QAWWALI"),
        )
    }

    @Test
    fun moreStatusMixedCarriesAllThreeCounts() {
        assertEquals(
            AiMoreStatusText(
                R.string.ai_more_mixed_count, listOf(2, 2, 1),
            ),
            aiMoreStatusText("mixed_q2_w2_c1_SONGS"),
        )
    }

    @Test
    fun moreStatusAlreadyAndNoneAreNotTheSame() {
        assertEquals(
            R.string.ai_more_already_queued,
            aiMoreStatusText("already_queued_SONGS").res,
        )
        assertEquals(
            R.string.ai_more_none,
            aiMoreStatusText("no_candidates_SONGS").res,
        )
    }

    @Test
    fun moreStatusSearchFailureIsNotNoCandidates() {
        assertEquals(
            R.string.ai_reason_search,
            aiMoreStatusText("search_failed_SONGS").res,
        )
        assertEquals(
            R.string.ai_reason_partial,
            aiMoreStatusText("partial_4_of_5").res,
        )
    }

    @Test
    fun moreStatusGatesKeepTheirOwnWords() {
        assertEquals(
            R.string.ai_more_wifi,
            aiMoreStatusText("waiting_wifi").res,
        )
        assertEquals(
            R.string.ai_more_off, aiMoreStatusText("off").res,
        )
        assertEquals(
            R.string.ai_more_storage,
            aiMoreStatusText("low_storage").res,
        )
        assertEquals(
            R.string.ai_reason_engine,
            aiMoreStatusText("engine_not_ready").res,
        )
        assertEquals(
            R.string.ai_reason_save_failed,
            aiMoreStatusText("save_failed").res,
        )
    }

    @Test
    fun moreStatusUnknownAndZeroCountsStayHonest() {
        assertEquals(
            R.string.ai_reason_unknown,
            aiMoreStatusText("something_new").res,
        )
        // A zero count is not a real batch output; it must
        // never render as "0 more are downloading".
        assertEquals(
            R.string.ai_reason_unknown,
            aiMoreStatusText("added_0_SONGS").res,
        )
    }

    // ---- 1b. FAILED entries + row labels ----

    @Test
    fun failedEntriesAreSectionScopedAndDeduped() {
        val rows = AiFailedRetryPolicy.failedEntries(
            listOf(
                entry("a", addedAtMs = 10L),
                entry("b", category = ContentCategory.NAAT),
                entry(
                    "c", status = AiSongStatus.DOWNLOADED,
                ),
                entry("a", addedAtMs = 20L),
            ),
            ContentCategory.SONGS,
        )
        assertEquals(listOf("a"), rows.map { it.videoId })
        assertEquals(20L, rows.single().addedAtMs)
    }

    @Test
    fun removedVerdictNeverRetries() {
        val failed = entry("a")
        assertTrue(
            AiFailedRetryPolicy.mayRetry(failed, listOf(failed)),
        )
        val removed = entry(
            "a", status = AiSongStatus.REMOVED,
            addedAtMs = 2000L,
        )
        assertFalse(
            AiFailedRetryPolicy.mayRetry(
                failed, listOf(failed, removed),
            ),
        )
        val queued = entry(
            "a", status = AiSongStatus.QUEUED,
            addedAtMs = 2000L,
        )
        assertFalse(
            AiFailedRetryPolicy.mayRetry(
                failed, listOf(failed, queued),
            ),
        )
        assertFalse(
            AiFailedRetryPolicy.mayRetry(failed, emptyList()),
        )
    }

    @Test
    fun retryEntryIsFreshQueuedSameSongAndSection() {
        val retry = AiFailedRetryPolicy.retryEntry(
            entry("a", attempts = 3), "2026-12-29",
        )
        assertEquals(AiSongStatus.QUEUED, retry.status)
        assertEquals(1, retry.attempts)
        assertEquals("2026-12-29", retry.day)
        assertEquals(ContentCategory.SONGS, retry.category)
        assertEquals("", retry.removedReason)
    }

    @Test
    fun rowLabelFollowsStatusNotLibraryPresenceAlone() {
        assertEquals(
            AiRowLabel.QUEUED,
            aiRowLabel(AiSongStatus.QUEUED, inLibrary = false),
        )
        assertEquals(
            AiRowLabel.IN_LIBRARY,
            aiRowLabel(
                AiSongStatus.DOWNLOADED, inLibrary = true,
            ),
        )
        assertEquals(
            AiRowLabel.MISSING_FROM_LIBRARY,
            aiRowLabel(
                AiSongStatus.DOWNLOADED, inLibrary = false,
            ),
        )
        assertEquals(
            AiRowLabel.FAILED,
            aiRowLabel(AiSongStatus.FAILED, inLibrary = false),
        )
    }

    // ---- 2. Smart playlist search ----

    @Test
    fun smartSearchFiltersPreviewKeepingOrder() {
        val preview = listOf(
            song(1, title = "Dil Diyan Gallan"),
            song(2, title = "Tum Hi Ho"),
            song(3, title = "Dilbar"),
        )
        val filtered = LibraryListLogic.filterByQuery(
            preview, "dil", emptyMap(),
        )
        assertEquals(listOf(1L, 3L), filtered.map { it.id })
        assertEquals(
            preview,
            LibraryListLogic.filterByQuery(
                preview, "", emptyMap(),
            ),
        )
        assertTrue(
            LibraryListLogic.filterByQuery(
                preview, "zzzz", emptyMap(),
            ).isEmpty(),
        )
    }

    @Test
    fun smartSearchMatchesBadgeNumberInSection() {
        val preview = listOf(song(1), song(2), song(3))
        val numbers = mapOf(1L to 7, 2L to 8, 3L to 9)
        assertEquals(
            listOf(2L),
            LibraryListLogic.filterByQuery(
                preview, "8", numbers,
            ).map { it.id },
        )
    }

    // ---- 3. Buffering + transport truth ----

    @Test
    fun bufferingIsStateTwoOnly() {
        assertTrue(PlayIntentPolicy.isBuffering(2))
        assertFalse(PlayIntentPolicy.isBuffering(1))
        assertFalse(PlayIntentPolicy.isBuffering(3))
        assertFalse(PlayIntentPolicy.isBuffering(4))
        // Buffering with play intent still shows Pause, so
        // the tap pauses instead of doing nothing.
        assertTrue(PlayIntentPolicy.showsPause(true, 2))
    }

    @Test
    fun transportMiddleOfQueueHasBoth() {
        val a = TransportAvailabilityPolicy.availability(
            queueSize = 5, currentIndex = 2, repeatMode = 0,
            shuffleEnabled = false, positionMs = 0L,
        )
        assertTrue(a.hasNext)
        assertTrue(a.hasPrevious)
        assertTrue(a.previousEnabled)
        assertFalse(a.previousRestarts)
    }

    @Test
    fun transportLastTrackRepeatModesTellTruth() {
        fun at(repeat: Int) =
            TransportAvailabilityPolicy.availability(
                queueSize = 5, currentIndex = 4,
                repeatMode = repeat, shuffleEnabled = true,
                positionMs = 0L,
            )
        assertFalse(at(0).hasNext)
        // Repeat ONE invents no next item.
        assertFalse(at(1).hasNext)
        // Repeat ALL wraps to the first track.
        assertTrue(at(2).hasNext)
        assertTrue(at(0).hasPrevious)
    }

    @Test
    fun transportFirstTrackPreviousRestartNuance() {
        fun at(positionMs: Long, repeat: Int = 0) =
            TransportAvailabilityPolicy.availability(
                queueSize = 5, currentIndex = 0,
                repeatMode = repeat, shuffleEnabled = false,
                positionMs = positionMs,
            )
        // First track, position zero: Previous is dead.
        assertFalse(at(0L).hasPrevious)
        assertFalse(at(0L).previousEnabled)
        // Past zero it restarts the track: enabled.
        assertTrue(at(1_000L).previousRestarts)
        assertTrue(at(1_000L).previousEnabled)
        // Repeat ALL wraps to the last track instead.
        assertTrue(at(0L, repeat = 2).hasPrevious)
        assertFalse(at(0L, repeat = 2).previousRestarts)
    }

    @Test
    fun transportPastThreeSecondsPreviousRestarts() {
        val a = TransportAvailabilityPolicy.availability(
            queueSize = 5, currentIndex = 2, repeatMode = 0,
            shuffleEnabled = false, positionMs = 10_000L,
        )
        assertTrue(a.hasPrevious)
        assertTrue(a.previousRestarts)
        assertTrue(a.previousEnabled)
    }

    @Test
    fun transportEmptyOrStaleQueueHasNeither() {
        val empty = TransportAvailabilityPolicy.availability(
            queueSize = 0, currentIndex = 0, repeatMode = 2,
            shuffleEnabled = true, positionMs = 5_000L,
        )
        assertFalse(empty.hasNext)
        assertFalse(empty.previousEnabled)
        val stale = TransportAvailabilityPolicy.availability(
            queueSize = 3, currentIndex = 9, repeatMode = 2,
            shuffleEnabled = false, positionMs = 0L,
        )
        assertFalse(stale.hasNext)
        assertFalse(stale.hasPrevious)
    }

    @Test
    fun transportShuffleNeverCreatesOrRemovesItems() {
        fun at(shuffle: Boolean) =
            TransportAvailabilityPolicy.availability(
                queueSize = 1, currentIndex = 0,
                repeatMode = 0, shuffleEnabled = shuffle,
                positionMs = 0L,
            )
        assertEquals(at(false), at(true))
        assertFalse(at(true).hasNext)
        // One-track repeat ALL restarts through Next.
        assertTrue(
            TransportAvailabilityPolicy.availability(
                queueSize = 1, currentIndex = 0,
                repeatMode = 2, shuffleEnabled = true,
                positionMs = 0L,
            ).hasNext,
        )
    }

    // ---- 4. Queue move-to-next + AI tag ----

    @Test
    fun moveToNextOnlyWhenNotAlreadyNext() {
        assertTrue(
            QueueMoveToNextPolicy.canMoveToNext(5, 2, 10),
        )
        assertEquals(
            3, QueueMoveToNextPolicy.targetIndex(5, 2, 10),
        )
        // Already next: no move, menu item disabled.
        assertFalse(
            QueueMoveToNextPolicy.canMoveToNext(3, 2, 10),
        )
        assertNull(
            QueueMoveToNextPolicy.targetIndex(3, 2, 10),
        )
        // Current/history/out-of-range never move.
        assertFalse(
            QueueMoveToNextPolicy.canMoveToNext(2, 2, 10),
        )
        assertFalse(
            QueueMoveToNextPolicy.canMoveToNext(1, 2, 10),
        )
        assertFalse(
            QueueMoveToNextPolicy.canMoveToNext(10, 2, 10),
        )
    }

    @Test
    fun aiTagPolicyIsTheOneAnswerEverywhere() {
        val keys = AiTagPolicy.taggedKeys(
            listOf(
                entry(
                    "video1",
                    status = AiSongStatus.DOWNLOADED,
                ),
                entry(
                    "video2", status = AiSongStatus.FAILED,
                ),
            ),
        )
        assertTrue(
            AiTagPolicy.isAiDownload(song(1), keys),
        )
        // FAILED never landed, so it never tags a song.
        assertFalse(
            AiTagPolicy.isAiDownload(song(2), keys),
        )
        // The durable column counts on its own.
        assertTrue(
            AiTagPolicy.isAiDownload(
                song(3, isAiDownload = true), emptySet(),
            ),
        )
        // A tag never crosses sections.
        assertFalse(
            AiTagPolicy.isAiDownload(
                song(1, category = "NAAT"), keys,
            ),
        )
    }

    // ---- 5. Settings search + diagnostics ----

    @Test
    fun languageDoorFoundInEnglishRomanAndUrdu() {
        fun ids(query: String) =
            ToolsCatalog.search(query).map { it.id }
        assertTrue("language" in ids("language"))
        assertTrue("language" in ids("zuban"))
        assertTrue("language" in ids("زبان"))
        assertTrue("language" in ids("app language urdu"))
        val entry = ToolsCatalog.entries
            .first { it.id == "language" }
        assertEquals(
            DownloadAnchor.LANGUAGE,
            DownloadAnchors.forEntry(entry),
        )
    }

    @Test
    fun smartShuffleAndAutoResumeDoorsFound() {
        fun ids(query: String) =
            ToolsCatalog.search(query).map { it.id }
        assertTrue("smart_shuffle" in ids("smart shuffle"))
        assertTrue("smart_shuffle" in ids("seed"))
        assertTrue("smart_shuffle" in ids("ترتیب"))
        assertTrue("auto_resume" in ids("auto resume"))
        assertTrue("auto_resume" in ids("last queue"))
        assertTrue("auto_resume" in ids("بحال"))
    }

    @Test
    fun engineCheckingGraceExcludesScore() {
        val checking = DiagnosticsEnginePolicy.state(
            engineReady = false, elapsedMs = 5_000L,
        )
        assertEquals(
            DiagnosticsEnginePolicy.State.CHECKING, checking,
        )
        assertNull(
            DiagnosticsEnginePolicy.healthEngineReady(checking),
        )
        val notReady = DiagnosticsEnginePolicy.state(
            engineReady = false,
            elapsedMs = DiagnosticsEnginePolicy.GRACE_MS,
        )
        assertEquals(
            DiagnosticsEnginePolicy.State.NOT_READY, notReady,
        )
        assertEquals(
            false,
            DiagnosticsEnginePolicy.healthEngineReady(notReady),
        )
        assertEquals(
            DiagnosticsEnginePolicy.State.READY,
            DiagnosticsEnginePolicy.state(true, 0L),
        )
        assertEquals(
            true,
            DiagnosticsEnginePolicy.healthEngineReady(
                DiagnosticsEnginePolicy.State.READY,
            ),
        )
    }

    @Test
    fun autoBackupCodesAreAllowlistOnly() {
        assertEquals(
            DiagnosticsReport.AutoBackupFrequencyCode.DAILY,
            DiagnosticsReport.autoBackupFrequencyCode("DAILY"),
        )
        assertEquals(
            DiagnosticsReport.AutoBackupFrequencyCode.OFF,
            DiagnosticsReport.autoBackupFrequencyCode(
                "/storage/emulated/0/secret",
            ),
        )
        assertEquals(
            DiagnosticsReport.AutoBackupStatusCode
                .PERMISSION_LOST,
            DiagnosticsReport.autoBackupStatusCode(
                "PERMISSION_LOST",
            ),
        )
        assertEquals(
            DiagnosticsReport.AutoBackupStatusCode.NEVER,
            DiagnosticsReport.autoBackupStatusCode("junk"),
        )
    }

    @Test
    fun reportAutoBackupLineCarriesNoPath() {
        val report = DiagnosticsReport.build(
            DiagnosticsReport.Input(
                versionName = "4.36",
                versionCode = 239L,
                androidRelease = "14",
                androidSdk = 34,
                engineReady = false,
                engineChecking = true,
                autoBackup = DiagnosticsReport.AutoBackupLine(
                    frequency = DiagnosticsReport
                        .AutoBackupFrequencyCode.WEEKLY,
                    status = DiagnosticsReport
                        .AutoBackupStatusCode.SUCCESS,
                    folderChosen = true,
                    lastSuccessAtMs = 1_700_000_000_000L,
                    lastAttemptAtMs = 1_700_000_000_000L,
                ),
                ytdlpVersion = null,
                librarySongCount = 10,
                storage = emptyList(),
                deviceFreeBytes = null,
                deviceTotalBytes = null,
                queue = DiagnosticsReport.QueueCounts(),
                activeOwners = emptyList(),
                errors = emptyList(),
            ),
        )
        assertTrue(
            report.contains("Download engine ready: checking"),
        )
        assertTrue(report.contains("Auto backup: weekly"))
        assertTrue(report.contains("folder chosen"))
        assertFalse(report.contains("/storage/"))
        assertFalse(report.contains("content://"))
    }
}
