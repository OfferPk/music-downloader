package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.podcastSubscriptionsToAdd
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.download.PodcastSubscription
import com.offerpk.musicdownloader.download.PodcastSubscriptionPlanner
import com.offerpk.musicdownloader.playback.AutoDjHistory
import com.offerpk.musicdownloader.playback.AutoDjHistoryPolicy
import com.offerpk.musicdownloader.playback.AutoDjMode
import com.offerpk.musicdownloader.playback.AutoDjPolicy
import com.offerpk.musicdownloader.playback.AutoDjSource
import com.offerpk.musicdownloader.playback.AutoDjTrack
import com.offerpk.musicdownloader.playback.PlaybackSessionPolicy
import com.offerpk.musicdownloader.playback.SavedPlaybackSession
import com.offerpk.musicdownloader.playback.VolumeRampPolicy
import com.offerpk.musicdownloader.ui.Default100BulkProgress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.73 Resilience-Plus: every Gemini item audited against
 * shipped code; these tests pin the real gaps only.
 */
class ResiliencePlusV373Test {

    private fun track(
        id: Long,
        artist: String,
        category: ContentCategory = ContentCategory.SONGS,
        bpm: Float? = 100f,
    ) = AutoDjTrack(
        id = id,
        category = category,
        bpm = bpm,
        energy = 0.5f,
        artist = artist,
    )

    // ---- AutoDJ history ----

    @Test fun historySeedsColdStartDiversity() {
        val pool = listOf(
            track(1, "Alpha"), track(2, "Alpha"),
            track(3, "Beta"), track(4, "Alpha"),
        )
        val history = mapOf(
            ContentCategory.SONGS to AutoDjHistory(
                ContentCategory.SONGS, "alpha", 2, 100L,
            ),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS,
            AutoDjMode.MATCH_CURRENT, seedId = 1,
            history = history,
        )
        // Opener Alpha would be third in a row: Beta leads.
        assertEquals("Beta", plan.tracks.first().artist)
        assertEquals(4, plan.tracks.size)
    }

    @Test fun historyFromOtherCategoryNeverSpeaks() {
        val pool = listOf(
            track(1, "Alpha"), track(2, "Beta"),
        )
        val history = mapOf(
            ContentCategory.NAAT to AutoDjHistory(
                ContentCategory.NAAT, "alpha", 2, 100L,
            ),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS,
            AutoDjMode.MATCH_CURRENT, seedId = 1,
            history = history,
        )
        assertEquals(1L, plan.tracks.first().id)
    }

    @Test fun historyRecordRunAndBlankBreaks() {
        var map = AutoDjHistoryPolicy.record(
            emptyMap(), ContentCategory.SONGS, " Alpha ", 10L,
        )
        map = AutoDjHistoryPolicy.record(
            map, ContentCategory.SONGS, "alpha", 20L,
        )
        assertEquals(2, map[ContentCategory.SONGS]?.runCount)
        map = AutoDjHistoryPolicy.record(
            map, ContentCategory.NAAT, "Beta", 30L,
        )
        map = AutoDjHistoryPolicy.record(
            map, ContentCategory.SONGS, "  ", 40L,
        )
        assertNull(map[ContentCategory.SONGS])
        assertEquals(1, map[ContentCategory.NAAT]?.runCount)
    }

    @Test fun historyEncodeDecodeRoundTripAndCorrupt() {
        val map = mapOf(
            ContentCategory.SONGS to AutoDjHistory(
                ContentCategory.SONGS, "a|b%c", 2, 123L,
            ),
        )
        assertEquals(
            map,
            AutoDjHistoryPolicy.decode(
                AutoDjHistoryPolicy.encode(map),
            ),
        )
        assertTrue(
            AutoDjHistoryPolicy.decode("garbage").isEmpty(),
        )
        assertTrue(
            AutoDjHistoryPolicy.decode(
                "v1\nSONGS|x|y|alpha\nNAAT|2|5|beta",
            ).keys == setOf(ContentCategory.NAAT),
        )
    }

    @Test fun historyUnknownSegmentSeam() {
        val pool = listOf(
            track(1, "Alpha", bpm = null),
            track(2, "Beta", bpm = null),
        )
        val history = mapOf(
            ContentCategory.SONGS to AutoDjHistory(
                ContentCategory.SONGS, "alpha", 2, 100L,
            ),
        )
        val plan = AutoDjPolicy.plan(
            pool, AutoDjSource.SONGS,
            AutoDjMode.LONG_DRIVE, history = history,
        )
        assertEquals("Beta", plan.tracks.first().artist)
    }

    // ---- Bulk cancellation accounting ----

    @Test fun bulkNotCheckedAndOutcomeSum() {
        val progress = Default100BulkProgress(
            total = 100, done = 42, started = 30,
            waiting = 5, already = 3, noMatch = 2,
            failed = 2, cancelled = true,
        )
        assertEquals(58, progress.notChecked)
        assertEquals(progress.done, progress.outcomeSum)
        assertTrue(progress.finished)
    }

    @Test fun bulkNotCheckedNeverNegative() {
        assertEquals(
            0,
            Default100BulkProgress(total = 2, done = 5)
                .notChecked,
        )
    }

    // ---- Podcast backoff badge ----

    private fun failedSub(streak: Int, failureMs: Long) =
        PodcastSubscription(
            url = "https://www.youtube.com/@show/videos",
            lastError = "network",
            lastAttemptMs = failureMs,
            lastFailureMs = failureMs,
            consecutiveFailures = streak,
        )

    @Test fun backoffBadgeWhileWaiting() {
        val now = 1_000_000L
        val state = PodcastSubscriptionPlanner.backoffState(
            failedSub(3, now), now,
        )
        assertTrue(state.backingOff)
        assertEquals(3, state.streak)
        assertEquals(4L, state.delayHours)
        assertTrue(state.retryAtMs > now)
    }

    @Test fun backoffBadgeOffWhenDueOrHealthy() {
        val now = 100L * 60 * 60 * 1000
        assertFalse(
            PodcastSubscriptionPlanner.backoffState(
                failedSub(1, 0L), now,
            ).backingOff,
        )
        assertFalse(
            PodcastSubscriptionPlanner.backoffState(
                PodcastSubscription(
                    url = "https://www.youtube.com/@s/videos",
                    lastCheckedMs = now,
                ),
                now,
            ).backingOff,
        )
    }

    @Test fun backoffDelayCapsAtTwelve() {
        assertEquals(
            12L,
            PodcastSubscriptionPlanner
                .failureBackoffHours(10),
        )
        assertEquals(
            1L,
            PodcastSubscriptionPlanner
                .failureBackoffHours(0),
        )
    }

    // ---- Crossfade interrupt ----

    @Test fun interruptSnapsToCrossfadeBase() {
        assertEquals(
            0.9f,
            VolumeRampPolicy.interruptTarget(0.9f, 0.2f, true),
        )
    }

    @Test fun interruptSnapsToRampTargetWithoutFade() {
        assertEquals(
            0.2f,
            VolumeRampPolicy.interruptTarget(null, 0.2f, true),
        )
    }

    @Test fun noInterruptKeepsGlide() {
        assertNull(
            VolumeRampPolicy.interruptTarget(0.9f, 0.2f, false),
        )
        assertNull(
            VolumeRampPolicy.interruptTarget(null, null, true),
        )
    }

    @Test fun interruptTargetClampsAndNaN() {
        assertEquals(
            1f,
            VolumeRampPolicy.interruptTarget(2f, null, true),
        )
        assertEquals(
            0f,
            VolumeRampPolicy.interruptTarget(
                Float.NaN, null, true,
            ),
        )
    }

    // ---- Allocation guards ----

    private fun profile(
        category: ContentCategory,
        weight: Double,
    ) = AiCategoryProfile(
        category, weight, emptyList(), emptyList(),
    )

    @Test fun allocationIgnoresNonFiniteWeights() {
        val result = AiSongsPolicy.allocation(
            listOf(
                profile(ContentCategory.SONGS, Double.NaN),
                profile(
                    ContentCategory.NAAT,
                    Double.POSITIVE_INFINITY,
                ),
                profile(ContentCategory.QAWWALI, -5.0),
            ),
            total = 5,
        )
        assertEquals(
            mapOf(ContentCategory.SONGS to 5), result,
        )
    }

    @Test fun allocationMergesDuplicateCategories() {
        val result = AiSongsPolicy.allocation(
            listOf(
                profile(ContentCategory.SONGS, 1.0),
                profile(ContentCategory.SONGS, 1.0),
                profile(ContentCategory.NAAT, 2.0),
            ),
            total = 4,
        )
        assertEquals(4, result.values.sum())
        assertEquals(2, result[ContentCategory.SONGS])
        assertEquals(2, result[ContentCategory.NAAT])
    }

    @Test fun allocationZeroOrNegativeTotal() {
        assertTrue(
            AiSongsPolicy.allocation(
                listOf(profile(ContentCategory.SONGS, 1.0)),
                total = 0,
            ).isEmpty(),
        )
        assertTrue(
            AiSongsPolicy.allocation(
                emptyList(), total = -3,
            ).isEmpty(),
        )
    }

    @Test fun allocationSumAlwaysTotal() {
        val result = AiSongsPolicy.allocation(
            listOf(
                profile(ContentCategory.SONGS, 1.0),
                profile(ContentCategory.NAAT, 1.0),
                profile(ContentCategory.QAWWALI, 1.0),
            ),
            total = 5,
        )
        assertEquals(5, result.values.sum())
    }

    // ---- Diagnostics ----

    private fun reportInput(
        cacheBytes: Long? = null,
        cacheLimit: Long = 0L,
        db: String? = null,
        recovery: String? = null,
    ) = DiagnosticsReport.Input(
        versionName = "3.73",
        versionCode = 176L,
        androidRelease = "14",
        androidSdk = 34,
        engineReady = true,
        ytdlpVersion = null,
        librarySongCount = 3,
        storage = listOf(
            DiagnosticsReport.StorageLine(
                "My Private Title", 1, 10L,
            ),
        ),
        deviceFreeBytes = null,
        deviceTotalBytes = null,
        queue = DiagnosticsReport.QueueCounts(),
        activeOwners = emptyList(),
        errors = emptyList(),
        cacheBytes = cacheBytes,
        cacheLimitBytes = cacheLimit,
        dbIntegrity = db,
        snapshotRecoveryCode = recovery,
        snapshotRecoveryAtMs = 1_700_000_000_000L,
    )

    @Test fun reportCacheHealthLine() {
        val report = DiagnosticsReport.build(
            reportInput(
                cacheBytes = 128_000_000L,
                cacheLimit = 256_000_000L,
            ),
        )
        assertTrue(report.contains("cache health:"))
        assertTrue(report.contains("(50%)"))
        assertTrue(report.contains("headroom"))
    }

    @Test fun reportCacheOverLimitAndUnknown() {
        val over = DiagnosticsReport.build(
            reportInput(cacheBytes = 300L, cacheLimit = 100L),
        )
        assertTrue(over.contains("over limit"))
        val unknown = DiagnosticsReport.build(
            reportInput(cacheBytes = 300L, cacheLimit = 0L),
        )
        assertTrue(unknown.contains("limit unknown"))
        assertFalse(unknown.contains("(0%)"))
    }

    @Test fun reportBucketWhitelistAndDbAndRecovery() {
        val report = DiagnosticsReport.build(
            reportInput(
                db = "ok",
                recovery = "backup_recovered_blank",
            ),
        )
        assertFalse(report.contains("My Private Title"))
        assertTrue(report.contains("- other:"))
        assertTrue(report.contains("Library database: ok"))
        assertTrue(
            report.contains(
                "Last queue recovery: backup_recovered_blank",
            ),
        )
        val bad = DiagnosticsReport.build(
            reportInput(db = "title leak", recovery = "x@y"),
        )
        assertFalse(bad.contains("Library database:"))
        assertFalse(bad.contains("Last queue recovery:"))
    }

    @Test fun sanitizeDestinationAndTitle() {
        val out = DiagnosticsReport.sanitize(
            "Failed\nDestination: Meri Pasand private song.mp3",
        )
        assertFalse(out.contains("Meri Pasand"))
        val titled = DiagnosticsReport.sanitize(
            "error title=Secret Song Name, code 403",
        )
        assertFalse(titled.contains("Secret Song"))
        assertTrue(titled.contains("403"))
    }

    @Test fun sanitizeDottedKeyShapes() {
        val fake = "AQ." + "a".repeat(20)
        assertFalse(
            DiagnosticsReport.sanitize("key $fake end")
                .contains(fake),
        )
        val jwt = "eyJ" + "a".repeat(10) + "." +
            "b".repeat(10) + "." + "c".repeat(10)
        assertFalse(
            DiagnosticsReport.sanitize(jwt).contains(jwt),
        )
        val header = DiagnosticsReport.sanitize(
            "x-goog-api-key: fakekeyvalue123",
        )
        assertFalse(header.contains("fakekeyvalue123"))
    }

    // ---- Snapshot recovery choice ----

    private fun snapshotRaw(): String =
        PlaybackSessionPolicy.encode(
            SavedPlaybackSession(
                queueIds = listOf(1L, 2L),
                currentIndex = 0,
                positionMs = 0L,
                repeatMode = 2,
                shuffleEnabled = true,
                category = "SONGS",
                savedAtMs = 1_000L,
            ),
        )

    @Test fun snapshotChoicePrimaryIntact() {
        val raw = snapshotRaw()
        val choice = PlaybackSessionPolicy.chooseSnapshot(
            raw,
            PlaybackSessionPolicy.snapshotChecksum(raw),
            "", "",
        )
        assertEquals(
            PlaybackSessionPolicy.SnapshotSource.PRIMARY,
            choice.source,
        )
        assertNull(choice.recoveryCode)
    }

    @Test fun snapshotChoiceBackupOnChecksumMismatch() {
        val raw = snapshotRaw()
        val choice = PlaybackSessionPolicy.chooseSnapshot(
            raw, "deadbeef",
            raw,
            PlaybackSessionPolicy.snapshotChecksum(raw),
        )
        assertEquals(
            PlaybackSessionPolicy.SnapshotSource.BACKUP,
            choice.source,
        )
        assertEquals(
            "backup_recovered_checksum_mismatch",
            choice.recoveryCode,
        )
        assertEquals(raw, choice.raw)
    }

    @Test fun snapshotChoiceBlankAndUnusable() {
        val raw = snapshotRaw()
        val blank = PlaybackSessionPolicy.chooseSnapshot(
            "", "",
            raw,
            PlaybackSessionPolicy.snapshotChecksum(raw),
        )
        assertEquals(
            "backup_recovered_blank", blank.recoveryCode,
        )
        val none = PlaybackSessionPolicy.chooseSnapshot(
            "junk", "", "", "",
        )
        assertEquals(
            PlaybackSessionPolicy.SnapshotSource.NONE,
            none.source,
        )
        assertEquals(
            "snapshot_unusable_undecodable",
            none.recoveryCode,
        )
        val empty = PlaybackSessionPolicy.chooseSnapshot(
            "", "", "", "",
        )
        assertNull(empty.recoveryCode)
    }

    @Test fun snapshotChoiceLegacyIntact() {
        val raw = snapshotRaw()
        val choice = PlaybackSessionPolicy.chooseSnapshot(
            raw, null, "", "",
        )
        assertEquals(
            PlaybackSessionPolicy.SnapshotPrimaryState
                .LEGACY_INTACT,
            choice.primaryState,
        )
        assertNull(choice.recoveryCode)
    }

    @Test fun recoveryCodeCarriesNoPrivateData() {
        val raw = snapshotRaw()
        val code = PlaybackSessionPolicy.chooseSnapshot(
            "", "", raw,
            PlaybackSessionPolicy.snapshotChecksum(raw),
        ).recoveryCode.orEmpty()
        assertFalse(code.contains("SONGS"))
        assertFalse(code.contains(raw))
    }

    // ---- Podcast backup sanitizer ----

    @Test fun backupRejectsControlCharacters() {
        val rows = listOf(
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@show/videos\njunk",
            ),
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@good/videos",
            ),
        )
        val added = podcastSubscriptionsToAdd(emptySet(), rows)
        assertEquals(1, added.size)
        assertTrue(added.first().url.contains("@good"))
    }

    @Test fun backupRejectsOverlongUrl() {
        val rows = listOf(
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@" +
                    "a".repeat(3000),
            ),
        )
        assertTrue(
            podcastSubscriptionsToAdd(emptySet(), rows)
                .isEmpty(),
        )
    }

    @Test fun backupNulRejected() {
        val rows = listOf(
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@show/videos\u0000",
            ),
        )
        assertTrue(
            podcastSubscriptionsToAdd(emptySet(), rows)
                .isEmpty(),
        )
    }
}
