package com.offerpk.musicdownloader

import android.speech.tts.TextToSpeech
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.StorageAnalyzer
import com.offerpk.musicdownloader.data.StorageOverviewKind
import com.offerpk.musicdownloader.data.StorageTrackInput
import com.offerpk.musicdownloader.download.CategoryCopyGuard
import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.QueueAnnouncementPolicy
import com.offerpk.musicdownloader.playback.QueueSearchPolicy
import com.offerpk.musicdownloader.podcast.PodcastCaptions
import com.offerpk.musicdownloader.podcast.PodcastUrduSpeaker
import com.offerpk.musicdownloader.ui.RadioListLogic
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AsalGapsV400Test {

    private fun job(
        category: ContentCategory?,
        status: DownloadQueue.JobStatus =
            DownloadQueue.JobStatus.FAILED,
        url: String = "https://youtu.be/abc",
        options: String? = null,
    ) = DownloadQueueUx.Job(
        owner = "youtube",
        url = url,
        status = status,
        category = category,
        options = options,
    )

    @Test fun heldSameLinkCategoriesRestoreSeparately() {
        val jobs = listOf(
            DownloadQueueUx.PendingJob(
                "youtube", "https://youtu.be/abc",
                ContentCategory.SONGS, "audio",
            ),
            DownloadQueueUx.PendingJob(
                "youtube", "https://youtu.be/abc",
                ContentCategory.NAAT, "audio",
            ),
            DownloadQueueUx.PendingJob(
                "youtube", "https://youtu.be/abc",
                ContentCategory.QAWWALI, "audio",
            ),
        )
        val restored = DownloadQueueUx.decodePending(
            DownloadQueueUx.encodeHeld(jobs),
        )
        assertEquals(jobs.toSet(), restored.toSet())
        assertEquals(3, restored.size)
    }

    @Test fun failedByCategoryKeepsPairRowsSeparate() {
        val grouped = DownloadQueueUx.failedByCategory(
            listOf(
                job(ContentCategory.SONGS),
                job(ContentCategory.NAAT),
                job(null, url = "https://youtu.be/auto"),
            ),
        )
        assertEquals(1, grouped[ContentCategory.SONGS]?.size)
        assertEquals(1, grouped[ContentCategory.NAAT]?.size)
        assertEquals(1, grouped[null]?.size)
        // v4.28: busy Songs pair does not hide the
        // failed Naat pair of the same link.
        val busy = DownloadQueueUx.failedByCategory(
            listOf(
                job(ContentCategory.NAAT),
                job(
                    ContentCategory.SONGS,
                    DownloadQueue.JobStatus.ACTIVE,
                ),
            ),
        )
        assertEquals(1, busy[ContentCategory.NAAT]?.size)
    }

    @Test fun announcementDiffSilentInitialAndCoalesces() {
        val activeSongs = job(
            ContentCategory.SONGS,
            DownloadQueue.JobStatus.ACTIVE,
            url = "https://youtu.be/one",
        )
        val activeNaat = job(
            ContentCategory.NAAT,
            DownloadQueue.JobStatus.ACTIVE,
            url = "https://youtu.be/two",
        )
        val restored = listOf(
            job(
                ContentCategory.SONGS,
                DownloadQueue.JobStatus.DONE,
                url = "https://youtu.be/old",
            ),
        )
        assertTrue(
            QueueAnnouncementPolicy.diff(null, restored).isEmpty,
        )
        val event = QueueAnnouncementPolicy.diff(
            listOf(activeSongs, activeNaat),
            listOf(
                activeSongs.copy(
                    status = DownloadQueue.JobStatus.DONE,
                ),
                activeNaat.copy(
                    status = DownloadQueue.JobStatus.FAILED,
                ),
            ),
        )
        assertEquals(1, event.doneByCategory[ContentCategory.SONGS])
        assertEquals(1, event.failedByCategory[ContentCategory.NAAT])
        // Progress-only change never speaks.
        val progress = QueueAnnouncementPolicy.diff(
            listOf(activeSongs.copy(percent = 10f)),
            listOf(activeSongs.copy(percent = 90f)),
        )
        assertTrue(progress.isEmpty)
    }

    @Test fun urduCaptionPunctuationSplitsSentences() {
        val raw = """
            WEBVTT

            00:00:00.000 --> 00:00:02.000
            یہ پہلا جملہ ہے۔ کیا یہ دوسرا ہے؟

            00:00:02.000 --> 00:00:04.000
            یہ تیسرا جملہ ہے۔
        """.trimIndent()
        val sentences = PodcastCaptions.sentencesFrom(raw)
        assertEquals(3, sentences.size)
        assertTrue(sentences[0].text.endsWith("۔"))
        assertTrue(sentences[1].text.endsWith("؟"))
    }

    @Test fun radioDisplayTitleSanitizesAndKeepsUrdu() {
        assertEquals(
            "FM 93 لاہور",
            RadioListLogic.displayTitle(
                "FM\u0000 93 لاہور", "Fallback",
            ),
        )
        assertEquals(
            "Fallback FM",
            RadioListLogic.displayTitle(
                "\uFFFD\uFFFD\uFFFD", "Fallback FM",
            ),
        )
        assertEquals(
            "Fallback FM",
            RadioListLogic.displayTitle("", "Fallback FM"),
        )
    }

    @Test fun safeMoveStorageGuardProtectsBothFiles() {
        val dir = Files.createTempDirectory("v400-move").toFile()
        try {
            val source = File(dir, "source.mp3")
                .apply { writeBytes(ByteArray(100) { 1 }) }
            val target = File(dir, "target.mp3")
                .apply { writeBytes(ByteArray(10) { 2 }) }
            val blocked = CategoryCopyGuard.safeMove(
                source, target,
            ) { 50L }
            assertEquals(source, blocked)
            assertEquals(100L, source.length())
            assertEquals(10L, target.length())
            assertTrue(
                dir.listFiles().orEmpty().none {
                    ".moving-" in it.name
                },
            )
            // Unknown free space proceeds through verified copy.
            val moved = CategoryCopyGuard.safeMove(
                source, target,
            ) { -1L }
            assertEquals(target, moved)
            assertFalse(source.exists())
            assertEquals(100L, target.length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun storageOverviewIncludesPodcastAndCacheOnly() {
        val report = StorageAnalyzer.analyze(
            listOf(
                StorageTrackInput(
                    1, "Song", ContentCategory.SONGS,
                    "/tmp/s.mp3", 100L, 1L,
                ),
                StorageTrackInput(
                    2, "Naat", ContentCategory.NAAT,
                    "/tmp/n.mp3", 100L, 1L,
                ),
                StorageTrackInput(
                    3, "Unknown", ContentCategory.QAWWALI,
                    "/tmp/q.mp3", null, 1L,
                ),
            ),
            nowMs = 2L,
        )
        val segments = StorageAnalyzer.overviewSegments(
            report, podcastBytes = 100L, cacheBytes = 100L,
        )
        assertEquals(
            listOf(
                StorageOverviewKind.SONGS,
                StorageOverviewKind.NAAT,
                StorageOverviewKind.QAWWALI,
                StorageOverviewKind.UNKNOWN,
                StorageOverviewKind.PODCAST,
                StorageOverviewKind.CACHE,
            ),
            segments.map { it.kind },
        )
        assertEquals(0L, segments[2].bytes)
        assertEquals(
            1.0f,
            segments.sumOf { it.fraction.toDouble() }.toFloat(),
            0.001f,
        )
        val empty = StorageAnalyzer.overviewSegments(
            StorageAnalyzer.analyze(emptyList(), 2L), 0L, 0L,
        )
        assertTrue(empty.all { it.fraction == 0f })
    }

    @Test fun dragBoundaryPolicyUsesRealQueueIndex() {
        // First upcoming: down only. Last upcoming: up only.
        assertFalse(QueueSearchPolicy.canMoveUp(1, 0))
        assertTrue(QueueSearchPolicy.canMoveDown(1, 0, 3))
        assertTrue(QueueSearchPolicy.canMoveUp(3, 0))
        assertFalse(QueueSearchPolicy.canMoveDown(3, 0, 3))
        assertTrue(QueueSearchPolicy.canMoveUp(2, 0))
        assertTrue(QueueSearchPolicy.canMoveDown(2, 0, 3))
    }

    @Test fun backupSettingsTamperRejectsLegacyUnverified() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1L,
            songs = emptyList(),
            libraries = emptyList(),
            settings = BackupSettings(wifiOnlyDownloads = true),
        )
        val json = BackupFormat.toJson(data)
        assertTrue(BackupFormat.parse(json).integrityVerified)
        try {
            val tampered = org.json.JSONObject(json)
            tampered.getJSONObject("settings")
                .put("wifiOnlyDownloads", false)
            BackupFormat.parse(tampered.toString())
            fail("tampered settings must reject")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("corrupt"))
        }
        val legacy = org.json.JSONObject(json)
            .also { it.remove("integritySha256") }.toString()
        assertFalse(BackupFormat.parse(legacy).integrityVerified)
    }

    @Test fun ttsLanguageResultClassification() {
        assertTrue(
            PodcastUrduSpeaker.languageAvailable(
                TextToSpeech.LANG_AVAILABLE,
            ),
        )
        assertTrue(
            PodcastUrduSpeaker.languageAvailable(
                TextToSpeech.LANG_COUNTRY_AVAILABLE,
            ),
        )
        assertTrue(
            PodcastUrduSpeaker.languageAvailable(
                TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE,
            ),
        )
        assertFalse(
            PodcastUrduSpeaker.languageAvailable(
                TextToSpeech.LANG_MISSING_DATA,
            ),
        )
        assertFalse(
            PodcastUrduSpeaker.languageAvailable(
                TextToSpeech.LANG_NOT_SUPPORTED,
            ),
        )
        assertFalse(
            PodcastUrduSpeaker.languageAvailable(TextToSpeech.ERROR),
        )
    }
}
