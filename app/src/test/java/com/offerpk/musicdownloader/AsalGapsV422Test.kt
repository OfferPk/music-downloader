package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiRecordEvent
import com.offerpk.musicdownloader.ai.AiRecordPolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastFeedback
import com.offerpk.musicdownloader.ai.PodcastFeedbackAction
import com.offerpk.musicdownloader.data.BackupBookmark
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupExportSnapshot
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.Song
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioCategory
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.search.formatDiscoverCacheSize
import com.offerpk.musicdownloader.ui.LibrarySearchText
import com.offerpk.musicdownloader.ui.formatSpokenDurationMillis
import com.offerpk.musicdownloader.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.22 asal gaps. */
class AsalGapsV422Test {

    @Test fun heldCrossPairHalvesStayTwoAsks() {
        val jobs = listOf(
            DownloadQueueUx.PendingJob(
                "youtube", "https://x/1", ContentCategory.NAAT, null,
            ),
            DownloadQueueUx.PendingJob(
                "youtube", "https://x/1", null, "video:720",
            ),
        )
        val decoded = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodeHeld(jobs),
        )
        assertEquals(2, decoded.size)
        assertTrue(decoded.any {
            it.category == ContentCategory.NAAT &&
                it.options == null
        })
        assertTrue(decoded.any {
            it.category == null && it.options == "video:720"
        })
    }

    @Test fun tombstoneVariantFormsMatchDeleted() {
        val base = AiGeminiIdeasPolicy.tombstoneTitleKey(
            "Dil", "Singer",
        )
        listOf(
            "Dil (Sped Up)", "Dil (Slowed Down)",
            "Dil feat. Other", "Dil (Piano Version)",
            "Dil (Remastered 2024)", "Dil (Radio Edit)",
        ).forEach { title ->
            assertEquals(
                title, base,
                AiGeminiIdeasPolicy.tombstoneTitleKey(
                    title, "Singer",
                ).replace(Regex("\\b2024\\b"), "").trim(),
            )
        }
        assertTrue(
            AiGeminiIdeasPolicy.hasTombstoneNoise("Dil Sped Up"),
        )
    }

    @Test fun explicitUnkeepIsNegative() {
        assertTrue(
            AiRecordPolicy.signalWeight(
                AiRecordEvent(
                    videoId = "v", kept = true,
                    keptChoice = false,
                ),
            ) < 0.0,
        )
    }

    @Test fun backupDuplicateMergeKeepsLoserFields() {
        val rich = BackupSong(
            videoId = "v1", title = "Dil", uploader = "S",
            isFavourite = false, category = "SONGS",
            album = "A", genre = "G", dateAddedMs = 5000L,
            playCount = 2,
        )
        val poor = BackupSong(
            videoId = "v1", title = "Dil", uploader = "S",
            isFavourite = true, category = "SONGS",
            dateAddedMs = 1000L, playCount = 7,
            djBpm = 90f, djEnergy = 0.5f,
            djConfidence = 0.9f, djAnalyzedAt = 4000L,
            bookmarks = listOf(
                BackupBookmark(positionMs = 1000L, title = "B"),
            ),
        )
        val out = BackupExportSnapshot.sanitize(
            BackupData(1, 1L, listOf(rich, poor), emptyList()),
        ).songs.single()
        assertEquals(1000L, out.dateAddedMs)
        assertEquals(90f, out.djBpm)
        assertEquals(1, out.bookmarks.size)
        assertTrue(out.isFavourite)
        assertEquals(7, out.playCount)
    }

    @Test fun podcastLatestVerdictWins() {
        val skip = PodcastFeedback(
            "e1", "Ep", "Chan",
            PodcastFeedbackAction.SKIP, 1L,
        )
        val listen = skip.copy(
            action = PodcastFeedbackAction.LISTEN, atMs = 2L,
        )
        val after = PodcastAiPolicy.feedbackWith(
            listOf(skip), listen,
        )
        assertEquals(1, after.size)
        assertEquals(
            PodcastFeedbackAction.LISTEN, after.single().action,
        )
        val back = PodcastAiPolicy.feedbackWith(after, skip)
        assertEquals(
            PodcastFeedbackAction.SKIP, back.single().action,
        )
    }

    @Test fun radioArabicVariantsMatch() {
        fun station(tags: String) = RadioStation(
            uuid = "u", name = "FM", country = "", tags = tags,
            language = "", streamUrl = "https://x",
            favicon = null, bitrate = 64, codec = "MP3",
            votes = 0,
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("اسلامي"), RadioCategory.ISLAMIC,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("قران"), RadioCategory.ISLAMIC,
            ),
        )
        assertTrue(
            RadioBrowser.matchesCategory(
                station("پنجابي"), RadioCategory.PUNJABI,
            ),
        )
        assertFalse(
            RadioBrowser.matchesCategory(
                station("اسلامي"), RadioCategory.HINDI,
            ),
        )
        assertTrue(
            RadioBrowser.categoryFilters(RadioCategory.URDU)
                .contains("language" to "اردو"),
        )
    }

    @Test fun searchAliasExactRanksFirst() {
        fun song(id: Long, title: String) = Song(
            id = id, videoId = "v$id", title = title,
            uploader = "Artist", durationSec = 200,
            filePath = "/tmp/$id.mp3", thumbnailPath = null,
            category = "SONGS", dateAdded = id,
        )
        assertEquals(
            5,
            LibrarySearchText.relevance(
                song(1, "دل"), listOf("dil"),
            ),
        )
        assertTrue(
            LibrarySearchText.relevance(
                song(1, "دل"), listOf("dil"),
            ) > LibrarySearchText.relevance(
                song(2, "Dilbar"), listOf("dil"),
            ),
        )
        assertEquals(
            3,
            LibrarySearchText.relevance(
                song(3, "Gallan Diyan"),
                listOf("diyan", "gallan"),
            ),
        )
    }

    @Test fun spokenAndUrduUnits() {
        assertEquals(
            "1 minute 23 seconds",
            formatSpokenDurationMillis(83_000L, urdu = false),
        )
        assertEquals(
            "1 منٹ 23 سیکنڈ",
            formatSpokenDurationMillis(83_000L, urdu = true),
        )
        assertTrue(
            UpdateLogic.progressLabel(
                1024L * 1024L, 2L * 1024L * 1024L,
                urdu = true,
            ).contains("ایم بی"),
        )
        assertTrue(
            formatDiscoverCacheSize(
                2L * 1024L * 1024L, urdu = true,
            ).contains("ایم بی"),
        )
    }
}
