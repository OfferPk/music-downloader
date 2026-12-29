package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastHistoryItem
import com.offerpk.musicdownloader.ai.PodcastProfile
import com.offerpk.musicdownloader.data.ExactCategoryCopyPolicy
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.DownloadQueueGuard
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.queueDragStep
import com.offerpk.musicdownloader.ui.RowActionPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.13 asal gaps: exact sections, truthful state, respectful Urdu. */
class AsalGapsV413Test {

    private fun song(id: Long, category: String) = Song(
        id = id,
        videoId = "samevideo01",
        title = "Pattern title",
        uploader = "Pattern artist",
        durationSec = 240L,
        filePath = "/pattern/$category.m4a",
        thumbnailPath = null,
        category = category,
    )

    private fun source(relative: String): String {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) return candidate.readText()
            }
            dir = base.parentFile
        }
        error("source not found: $relative")
    }

    @Test fun exactCategoryCopyNeverCrossesSection() {
        val copies = listOf(song(1, "SONGS"), song(2, "NAAT"))
        assertEquals(2L, ExactCategoryCopyPolicy.exactCopy(copies, "NAAT")?.id)
        assertNull(ExactCategoryCopyPolicy.duplicateCopy(copies, "QAWWALI"))
        assertEquals(
            2L,
            ExactCategoryCopyPolicy.duplicateCopy(
                listOf(song(2, "NAAT")), null,
            )?.id,
        )
        assertTrue(
            ExactCategoryCopyPolicy.hasOtherLiveCategory(copies, "SONGS"),
        )
        assertFalse(
            ExactCategoryCopyPolicy.playlistOwned(copies, "QAWWALI") { true },
        )
        assertFalse(
            ExactCategoryCopyPolicy.playlistOwned(copies, "NAAT") { false },
        )
        assertTrue(
            ExactCategoryCopyPolicy.playlistOwned(copies, "NAAT") {
                it.id == 2L
            },
        )
    }

    @Test fun aiBatchClaimAndPlaceholderGenerationGuards() {
        assertTrue(AiSongsPolicy.claimInBatch(AiSongsPolicy.QueueTruth.QUEUED))
        assertTrue(AiSongsPolicy.claimInBatch(AiSongsPolicy.QueueTruth.ALREADY))
        assertFalse(
            AiSongsPolicy.claimInBatch(AiSongsPolicy.QueueTruth.NOT_ADDED),
        )
        assertFalse(DownloadQueueGuard.queuedPlaceholderMayPublish(true))
        assertTrue(DownloadQueueGuard.queuedPlaceholderMayPublish(false))
        val live = DownloadState.Downloading("Pattern", 10f, 1L, "x")
        assertTrue(DownloadQueueGuard.exceptionMayPublish(7, 7, live))
        assertFalse(DownloadQueueGuard.exceptionMayPublish(6, 7, live))
        assertFalse(DownloadQueueGuard.exceptionMayPublish(null, 7, live))
        assertFalse(
            DownloadQueueGuard.exceptionMayPublish(
                7, 7, DownloadState.Done("Pattern"),
            ),
        )
    }

    @Test fun radioFavouritesCanonicalEmptyAndLegacy() {
        assertEquals(
            "[]",
            RadioBrowser.encodeStations(RadioBrowser.decodeStations("")),
        )
        assertEquals(
            emptyList<Any>(),
            RadioBrowser.decodeStations("not-json"),
        )
        val backup = source(
            "src/main/java/com/offerpk/musicdownloader/data/BackupExport.kt",
        )
        assertTrue(backup.contains("encodeStations"))
        assertTrue(backup.contains("decodeStations"))
    }

    @Test fun podcastOfflineSkipAndDislikeTruth() {
        val profile = PodcastProfile(
            topics = emptyList(),
            channels = emptyList(),
            preferredMinutes = 60,
            listenedCount = 0,
            completedCount = 0,
            skippedCount = 1,
            dislikedChannels = listOf("Disliked Channel" to -4.0),
            skippedEpisodes = listOf(
                "History Podcast Episode One" to "Skipped Channel",
            ),
        )
        fun item(id: String, title: String, channel: String) =
            PodcastHistoryItem(
                id = id,
                title = title,
                channel = channel,
                durationMs = 3_600_000L,
                positionMs = 0L,
                played = false,
            )
        val pick = PodcastAiPolicy.offlineFallback(
            listOf(
                item(
                    "new-id",
                    "History Podcast Episode One",
                    "Skipped Channel",
                ),
                item(
                    "disliked",
                    "History Podcast Episode Two",
                    "Disliked Channel",
                ),
                item(
                    "unknown",
                    "History Podcast Episode Three",
                    "Unknown Channel",
                ),
            ),
            profile,
            seenIds = emptySet(),
        )
        assertEquals("unknown", pick?.id)
        val ui = source(
            "src/main/java/com/offerpk/musicdownloader/ui/AiUi.kt",
        )
        assertTrue(ui.contains("if (!store.save(state).ok)"))
        assertTrue(ui.contains("pc_ai_save_failed"))
    }

    @Test fun queueDragUsesDraggedRowHeight() {
        // A tall two-line row needs its own half-height;
        // a short neighbour's height must not swap early.
        val tall = queueDragStep(
            draggingIndex = 3,
            offsetPx = 70f,
            rowHeightPx = 160,
            firstMovableIndex = 2,
            lastMovableIndex = 5,
        )
        assertEquals(3, tall.newIndex)
        val past = queueDragStep(
            draggingIndex = 3,
            offsetPx = 81f,
            rowHeightPx = 160,
            firstMovableIndex = 2,
            lastMovableIndex = 5,
        )
        assertEquals(4, past.newIndex)
        val screen = source(
            "src/main/java/com/offerpk/musicdownloader/ui/NowPlayingScreen.kt",
        )
        assertTrue(screen.contains("queueRowHeightsPx[queueIndex]"))
        assertFalse(screen.contains("queueRowHeightPx"))
        assertTrue(screen.contains("rememberSaveable(song.id)"))
    }

    @Test fun narrowRemoveAndDraftSourceGuards() {
        assertFalse(RowActionPolicy.removeInline(360))
        assertFalse(RowActionPolicy.removeInline(399))
        assertTrue(RowActionPolicy.removeInline(400))
        val components = source(
            "src/main/java/com/offerpk/musicdownloader/ui/Components.kt",
        )
        assertTrue(components.contains("library_remove_from_library"))
        assertTrue(components.contains("onLongClickLabel = rowSelectLabel"))
        assertTrue(components.contains("a11y_search_row_preview"))
        val lyrics = source(
            "src/main/java/com/offerpk/musicdownloader/ui/LyricsSheet.kt",
        )
        assertTrue(lyrics.contains("followPaused"))
        assertTrue(lyrics.contains("lyrics_follow"))
        assertTrue(lyrics.contains("stateDescription"))
        assertTrue(lyrics.contains("rememberSaveable(song.id)"))
        val detail = source(
            "src/main/java/com/offerpk/musicdownloader/ui/LibraryDetailScreen.kt",
        )
        assertTrue(detail.contains("rememberSaveable(library.id)"))
        assertTrue(detail.contains("renameText = library.name"))
    }

    @Test fun retryBackoffAndCookieLeaseSourceGuards() {
        val queue = source(
            "src/main/java/com/offerpk/musicdownloader/download/DownloadQueue.kt",
        )
        assertTrue(queue.contains("scheduleRetry(task, retryDelayMs, count)"))
        assertTrue(queue.contains("retryTokens"))
        assertFalse(queue.contains("delay(retryDelayMs)"))
        val cookies = source(
            "src/main/java/com/offerpk/musicdownloader/download/CookieStore.kt",
        )
        assertTrue(cookies.contains("liveLease", ignoreCase = true))
        val tombstone = source(
            "src/main/java/com/offerpk/musicdownloader/ai/AiGeminiIdeas.kt",
        )
        assertTrue(tombstone.contains("listOf(stone, stone.copy(category = to))"))
    }
}
