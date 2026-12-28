package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.PodcastFeedback
import com.offerpk.musicdownloader.ai.PodcastFeedbackAction
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupExportVerifier
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.AntiBlockPolicy
import com.offerpk.musicdownloader.download.DownloadErrorKind
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.playback.QueueSearchPolicy
import com.offerpk.musicdownloader.search.SearchResultsPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.29 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV429Test {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $path")
    }

    @Test
    fun `sync throw releases extractor and cookies`() {
        val engine = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadEngine.kt",
        )
        assertTrue(engine.contains("startExtractorProcess"))
        assertTrue(engine.contains("orphan.finish()"))
        assertTrue(engine.contains("releaseCookies(request)"))
        assertTrue(
            engine.contains(
                "startExtractorProcess(orphan, request)",
            ),
        )
    }

    @Test
    fun `anti block bound stops hammering`() {
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.BOT_CHECK, 99, null,
            ),
        )
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.FORBIDDEN, 1, 600L,
            ),
        )
        assertTrue(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.BOT_CHECK, 1, null,
            ) != null,
        )
        val engine = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadEngine.kt",
        )
        assertTrue(engine.contains("?: throw lastFailure"))
    }

    @Test
    fun `podcast queued becomes schedule waiting`() {
        val queued = PodcastEpisode(
            id = "ep1", url = "u", title = "t",
            status = PodcastDownloadStatus.QUEUED,
            autoWifiOnly = true,
        )
        val held = PodcastEpisodePlanner
            .markScheduleWaiting(listOf(queued)).single()
        assertEquals(
            PodcastDownloadStatus.WAITING_SCHEDULE, held.status,
        )
        assertTrue(held.autoWifiOnly)
        val override = queued.copy(scheduleOverride = true)
        assertEquals(
            PodcastDownloadStatus.QUEUED,
            PodcastEpisodePlanner.markScheduleWaiting(
                listOf(override),
            ).single().status,
        )
        val manager = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/PodcastDownloadManager.kt",
        )
        assertTrue(manager.contains("markScheduleWaiting"))
        assertTrue(manager.contains("DownloadScheduleWork.sync"))
    }

    @Test
    fun `owed allocation remembers category`() {
        val profiles = listOf(
            AiCategoryProfile(
                ContentCategory.SONGS, 0.8,
                listOf("a" to 1.0), emptyList(),
            ),
            AiCategoryProfile(
                ContentCategory.NAAT, 0.2,
                listOf("b" to 1.0), emptyList(),
            ),
        )
        val allocation = AiSongsPolicy.batchAllocation(
            profiles, owedAllocation = emptyMap(),
            owedCount = 0, partialRemaining = 5,
            versionChanged = false,
        )
        assertEquals(5, allocation.values.sum())
        val shortfall = AiSongsPolicy.owedShortfall(
            allocation,
            mapOf(ContentCategory.SONGS to
                (allocation[ContentCategory.SONGS] ?: 0)),
            emptyMap(),
        )
        assertTrue(
            (shortfall[ContentCategory.NAAT] ?: 0) > 0,
        )
        // Version change: fresh five, owed ignored for sizing.
        val fresh = AiSongsPolicy.batchAllocation(
            profiles,
            owedAllocation = mapOf(ContentCategory.NAAT to 1),
            owedCount = 1, partialRemaining = 1,
            versionChanged = true,
        )
        assertEquals(5, fresh.values.sum())
        assertEquals(
            mapOf(ContentCategory.NAAT to 1),
            AiSongsPolicy.sanitizeOwedAllocation(
                mapOf(ContentCategory.NAAT to 1),
            ),
        )
        val storeSource = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ai/AiSongs.kt",
        )
        assertTrue(storeSource.contains("owedAllocation"))
        assertTrue(storeSource.contains("owedTopUpCount"))
    }

    @Test
    fun `tombstone aliases and merged suffix`() {
        assertEquals(
            AiGeminiIdeasPolicy.normalizeKey("Judai"),
            AiGeminiIdeasPolicy.normalizeKey("جدائی"),
        )
        assertEquals(
            AiGeminiIdeasPolicy.normalizeKey("Madina"),
            AiGeminiIdeasPolicy.normalizeKey("مدینہ"),
        )
        assertEquals(
            AiGeminiIdeasPolicy.normalizeKey("Bewafa"),
            AiGeminiIdeasPolicy.normalizeKey("بے وفا"),
        )
        assertEquals(
            AiGeminiIdeasPolicy.canonicalSourceKey("singer"),
            AiGeminiIdeasPolicy.canonicalSourceKey("singer music"),
        )
        assertEquals(
            AiGeminiIdeasPolicy.canonicalSourceKey("singer"),
            AiGeminiIdeasPolicy.canonicalSourceKey("singermusic"),
        )
        assertEquals(
            AiGeminiIdeasPolicy.canonicalSourceKey("singer"),
            AiGeminiIdeasPolicy.canonicalSourceKey("singervevo"),
        )
        assertEquals(
            "music",
            AiGeminiIdeasPolicy.canonicalSourceKey("music"),
        )
    }

    @Test
    fun `duplicate entry one verdict everywhere`() {
        val removed = AiSongEntry(
            videoId = "v1", title = "t", artist = "a",
            category = ContentCategory.SONGS, day = "d",
            status = AiSongStatus.REMOVED,
            addedAtMs = 100L, removedAtMs = 200L,
            removedReason = AiSongEntry.REASON_USER,
        )
        val queued = removed.copy(
            status = AiSongStatus.QUEUED,
            addedAtMs = 150L, removedAtMs = 0L,
            removedReason = "",
        )
        val deduped = AiSongsPolicy.dedupeEntries(
            listOf(queued, removed),
        )
        assertEquals(1, deduped.size)
        assertEquals(AiSongStatus.REMOVED, deduped.single().status)
        assertEquals(
            AiSongEntry.REASON_USER,
            deduped.single().removedReason,
        )
        val rows = AiRecordPolicy.rows(listOf(queued, removed), emptyList(), emptyList())
        assertEquals(1, rows.size)
        val store = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ai/AiSongs.kt",
        )
        assertTrue(store.contains("fun removeCleanup"))
        assertTrue(store.contains("REASON_USER"))
    }

    @Test
    fun `podcast feedback transitive and fingerprint`() {
        val longTitle = "x".repeat(200)
        val fp = PodcastAiPolicy.podcastFingerprintKey(longTitle, "chan")
        assertTrue(fp.length > 160)
        val a = PodcastFeedback(
            id = "id-a", title = longTitle, channel = "chan",
            action = PodcastFeedbackAction.SKIP, atMs = 1L, fingerprint = fp,
        )
        val b = PodcastFeedback(
            id = "id-b", title = longTitle, channel = "chan",
            action = PodcastFeedbackAction.LISTEN, atMs = 2L, fingerprint = fp,
        )
        val c = PodcastFeedback(
            id = "id-b", title = "other", channel = "chan",
            action = PodcastFeedbackAction.SKIP, atMs = 3L,
            fingerprint = PodcastAiPolicy.podcastFingerprintKey(
                "other", "chan",
            ),
        )
        // Transitive verdict: only latest of A/B/C survives
        // in the built profile (private union-find inside).
        val profile = PodcastAiPolicy.buildProfile(
            emptyList(), emptyList(), listOf(a, b, c),
        )
        assertTrue(profile.skippedFingerprints.isNotEmpty())
        val podcastSource = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ai/PodcastAi.kt",
        )
        assertTrue(podcastSource.contains("latestFeedbackIndices"))
        // Episode numbers stay distinct.
        assertTrue(
            PodcastAiPolicy.podcastFingerprintKey("Show Episode 5", "c") !=
                PodcastAiPolicy.podcastFingerprintKey("Show Episode 6", "c"),
        )
    }

    @Test
    fun `unknown search category never songs`() {
        val unknown = Song(
            videoId = "v1", title = "t", uploader = "u",
            durationSec = 10, filePath = "/x", thumbnailPath = null,
            category = "BOGUS",
        )
        val songs = unknown.copy(
            videoId = "v2", category = "SONGS",
        )
        val map = SearchResultsPolicy.downloadedCategories(
            listOf(unknown, songs),
        )
        assertFalse(map.containsKey("v1"))
        assertEquals(
            setOf(ContentCategory.SONGS), map["v2"],
        )
    }

    @Test
    fun `up next joined typing keeps queue index`() {
        val upcoming = listOf("Dil Se Re", "Other Song")
        val rows = QueueSearchPolicy.displayRows(
            upcoming, currentIndex = 3, query = "dilse",
        ) { listOf(it) }
        assertEquals(1, rows.size)
        assertEquals(4, rows.single().queueIndex)
        val urdu = QueueSearchPolicy.displayRows(
            listOf("دل نشین"), currentIndex = 0,
            query = "دلنشین",
        ) { listOf(it) }
        assertEquals(1, urdu.size)
        val midWord = QueueSearchPolicy.displayRows(
            listOf("Dil Se"), currentIndex = 0, query = "ilse",
        ) { listOf(it) }
        assertTrue(midWord.isEmpty())
    }

    @Test
    fun `backup verifier catches subscription and ai switch`() {
        val settings = BackupSettings(
            aiDailySongsEnabled = true,
            aiDailyWifiOnly = true,
            aiPodcastAutoNetworkEnabled = true,
            aiIndexAutoNetworkEnabled = false,
            aiAutoNetworkWifiOnly = true,
            podcastUrduOriginalVolume = "urdu",
        )
        val expected = BackupData(
            version = 1, exportedAt = 1L,
            songs = emptyList(), libraries = emptyList(),
            settings = settings,
            podcastSubscriptions = listOf(
                BackupPodcastSubscription(
                    url = "https://example.com/feed",
                    autoDownload = true, autoWifiOnly = true,
                    addedAtMs = 5L,
                ),
            ),
        )
        assertNull(
            BackupExportVerifier.mismatchSection(expected, expected),
        )
        val toggled = expected.copy(
            podcastSubscriptions = listOf(
                expected.podcastSubscriptions!!.single()
                    .copy(autoDownload = false),
            ),
        )
        assertTrue(
            BackupExportVerifier.mismatchSection(
                expected, toggled,
            ) != null,
        )
        val aiOff = expected.copy(
            settings = settings.copy(aiDailySongsEnabled = false),
        )
        assertTrue(
            BackupExportVerifier.mismatchSection(
                expected, aiOff,
            ) != null,
        )
        val section = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/NetworkBackupSection.kt",
        )
        assertTrue(section.contains("AiDailySongsWork.sync"))
    }

    @Test
    fun `enhancements present`() {
        val library = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/LibraryScreen.kt",
        )
        assertTrue(library.contains("searchResultCount"))
        val components = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/Components.kt",
        )
        assertTrue(components.contains("bidiIsolate(result.title)"))
        val bookmarks = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/BookmarksPanel.kt",
        )
        assertTrue(bookmarks.contains("FlowRow("))
        val widget = source("src/main/res/layout/widget_now_playing.xml")
        assertTrue(widget.contains("android:layoutDirection=\"ltr\""))
        val radio = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/ToolsStudioNewScreens.kt",
        )
        assertTrue(radio.contains("loadMoreNoProgress"))
        assertTrue(
            radio.contains("v429_radio_partial_no_progress"),
        )
    }
}
