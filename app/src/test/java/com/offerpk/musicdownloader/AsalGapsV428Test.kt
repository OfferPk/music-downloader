package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.data.BackupPodcastSubscription
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.podcastSubscriptionsOverflow
import com.offerpk.musicdownloader.data.podcastSubscriptionsToAdd
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueGuard
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadState
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.search.SearchResult
import com.offerpk.musicdownloader.ui.LibraryBrowseDimension
import com.offerpk.musicdownloader.ui.LibraryBrowseGroup
import com.offerpk.musicdownloader.ui.LibraryBrowseLogic
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.SeekBarPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.28 asal gaps: Core 10 + 5 enhancements. */
class AsalGapsV428Test {

    @Test fun freshBatchBlockSettings() {
        assertEquals(
            "off",
            AiSongsPolicy.freshBatchBlock(false, false, false),
        )
        assertEquals(
            "waiting_wifi",
            AiSongsPolicy.freshBatchBlock(true, true, true),
        )
        assertEquals(
            null,
            AiSongsPolicy.freshBatchBlock(true, true, false),
        )
    }

    @Test fun generationAndEntryPresence() {
        assertTrue(AiSongsPolicy.generationIntact(7L, 7L))
        assertFalse(AiSongsPolicy.generationIntact(7L, 8L))
        assertEquals(
            101L,
            AiSongsPolicy.nextLearningGeneration(100L, 100L),
        )
        val e = AiSongEntry(
            videoId = "a", title = "T", artist = "A",
            category = ContentCategory.NAAT,
            day = "2026-12-28",
        )
        assertTrue(
            AiSongsPolicy.entryPresentAfterSave(listOf(e), e),
        )
        assertFalse(
            AiSongsPolicy.entryPresentAfterSave(emptyList(), e),
        )
        // Other category never counts as present.
        assertFalse(
            AiSongsPolicy.entryPresentAfterSave(
                listOf(e.copy(category = ContentCategory.SONGS)),
                e,
            ),
        )
    }

    @Test fun stallIgnoresStatusText() {
        val w = DownloadQueueGuard.StallWatcher(1_000L)
        fun st(status: String, bytes: Long) =
            DownloadState.Downloading(
                "T", 10f, bytes, status, "v1",
            )
        assertFalse(w.observe(st("ETA 5m", 100L), 0L))
        assertFalse(w.observe(st("ETA 4m", 100L), 500L))
        assertTrue(w.observe(st("ETA 3m", 100L), 1_000L))
        assertFalse(w.observe(st("ETA 3m", 200L), 1_500L))
    }

    @Test fun failedPairVariantNotHidden() {
        val active = DownloadQueueUx.Job(
            "youtube", "https://y/1",
            DownloadQueue.JobStatus.ACTIVE,
            ContentCategory.SONGS, "MP3:320",
        )
        val failedNaat = DownloadQueueUx.Job(
            "youtube", "https://y/1",
            DownloadQueue.JobStatus.FAILED,
            ContentCategory.NAAT, "MP3:320",
        )
        val groups = DownloadQueueUx.failedGroups(
            listOf(active, failedNaat),
        )
        assertEquals(
            listOf(failedNaat), groups["youtube"],
        )
    }

    @Test fun searchCompactAllTokensAndJoined() {
        // 7th word must verify.
        assertFalse(
            LibrarySearchText.matchesText(
                "Dil Se Dil Se Dil Se",
                "dil se dil se dil se qawwali",
            ),
        )
        assertTrue(
            LibrarySearchText.matchesText("Dil Se", "dilse"),
        )
        assertTrue(
            LibrarySearchText.matchesText("دل نشین", "دلنشین"),
        )
    }

    @Test fun podcastTotalCap() {
        val existing = (1..400).map {
            "https://www.youtube.com/@show$it"
        }.toSet()
        val backup = (401..905).map {
            BackupPodcastSubscription(
                url = "https://www.youtube.com/@show$it",
            )
        }
        assertEquals(
            405, podcastSubscriptionsOverflow(existing, backup),
        )
        assertEquals(
            100, podcastSubscriptionsToAdd(existing, backup).size,
        )
    }

    @Test fun moodAliasesAndVeto() {
        assertTrue("sad" in AiSongsPolicy.moodsIn("Gham bhara"))
        assertTrue("sad" in AiSongsPolicy.moodsIn("اداسی"))
        assertTrue(
            "romantic" in AiSongsPolicy.moodsIn("Khushi"),
        )
        assertTrue("party" in AiSongsPolicy.moodsIn("Mehndi"))
        assertTrue("chill" in AiSongsPolicy.moodsIn("Aaram"))
        assertTrue("classic" in AiSongsPolicy.moodsIn("Purana"))
        val profile = AiCategoryProfile(
            category = ContentCategory.SONGS,
            weight = 1.0,
            artists = emptyList(),
            genres = emptyList(),
            moods = listOf("sad" to 1.0),
            dislikedMoods = setOf("sad"),
        )
        val ranked = AiSongsPolicy.rankCandidates(
            listOf(
                SearchResult(
                    "v1", "Sad Song", "Singer", 240L, null,
                ),
            ),
            profile, emptySet(),
        )
        assertTrue(ranked.isEmpty())
    }

    @Test fun radioUrduVocabAndFolding() {
        val classical = RadioStation(
            uuid = "1", name = "کلاسک ریڈیو", country = "",
            tags = "کلاسک", language = "",
            streamUrl = "https://x/1", favicon = null,
            bitrate = 0, codec = "", votes = 0,
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                classical, RadioCategory.CLASSICAL,
            ),
        )
        val islamic = RadioStation(
            uuid = "2", name = "اِسلامی ریڈیو", country = "",
            tags = "اِسلامی", language = "",
            streamUrl = "https://x/2", favicon = null,
            bitrate = 0, codec = "", votes = 0,
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                islamic, RadioCategory.ISLAMIC,
            ),
        )
    }

    @Test fun browseUnknownSearchable() {
        val unknown = LibraryBrowseGroup(
            key = "", label = "", songCount = 3,
            favouriteCount = 0, totalDurationSec = 100L,
        )
        assertEquals(
            listOf(unknown),
            LibraryBrowseLogic.filterGroups(
                listOf(unknown), "unknown",
            ),
        )
        assertEquals(
            listOf(unknown),
            LibraryBrowseLogic.filterGroups(
                listOf(unknown), "نامعلوم",
            ),
        )
        assertEquals(
            LibraryBrowseDimension.ARTIST,
            LibraryBrowseDimension.ARTIST,
        )
    }

    @Test fun seekAccessibilityQuantize() {
        assertEquals(
            70_000L,
            SeekBarPolicy.accessibilityTargetMs(
                300_000f, 60_000L, 600_000L,
            ),
        )
        assertEquals(
            50_000L,
            SeekBarPolicy.accessibilityTargetMs(
                0f + 1f, 60_000L, 600_000L,
            ).let {
                SeekBarPolicy.accessibilityTargetMs(
                    10_000f, 60_000L, 600_000L,
                )
            },
        )
        assertEquals(
            600_000L,
            SeekBarPolicy.accessibilityTargetMs(
                600_000f, 60_000L, 600_000L,
            ),
        )
        assertEquals(
            0L,
            SeekBarPolicy.accessibilityTargetMs(
                5f, 0L, 0L,
            ),
        )
    }
}
