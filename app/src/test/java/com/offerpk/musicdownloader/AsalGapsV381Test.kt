package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import com.offerpk.musicdownloader.data.BackupSong
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.diagnostics.DiagnosticsReport
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.download.PodcastEpisodeStoreCodec
import com.offerpk.musicdownloader.download.PodcastFetchPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV381Test {

    private fun episode(
        id: String,
        status: PodcastDownloadStatus =
            PodcastDownloadStatus.QUEUED,
        source: String = "https://youtube.com/@show/videos",
        autoQueued: Boolean = false,
        override: Boolean = false,
        wifi: Boolean = false,
    ) = PodcastEpisode(
        id = id,
        url = "https://youtube.com/watch?v=$id",
        title = id,
        status = status,
        sourceSubscriptionUrl = source,
        autoQueued = autoQueued,
        scheduleOverride = override,
        autoWifiOnly = wifi,
    )

    @Test fun overridePersistsAndBeatsSchedulerOnly() {
        val queued = PodcastEpisodePlanner.enqueue(
            listOf(
                episode(
                    "a",
                    PodcastDownloadStatus.NOT_DOWNLOADED,
                ),
                episode("b"),
            ),
            id = "a",
            wifiOnly = false,
            metered = false,
            scheduleBlocked = true,
            scheduleOverride = true,
        )
        val restored = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(queued),
        )
        assertTrue(restored.first { it.id == "a" }.scheduleOverride)
        // Scheduler blocked: only the override episode may start.
        assertEquals(
            "a",
            PodcastEpisodePlanner.nextToDownload(
                restored, wifiOnly = false, metered = false,
                scheduleBlocked = true,
            )?.id,
        )
        // Wi-Fi gate still holds for everyone.
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                restored, wifiOnly = true, metered = true,
                scheduleBlocked = true,
            ),
        )
    }

    @Test fun oldSaveDecodesWithDefaultFlags() {
        val old = listOf(
            "x", "https://youtube.com/watch?v=x", "X", "",
            "0", "0", "false", "QUEUED", "", "0", "0",
            "true", "https://youtube.com/@s/videos",
        ).joinToString("\t") {
            java.net.URLEncoder.encode(it, "UTF-8")
        }
        val decoded = PodcastEpisodeStoreCodec.decode(old).single()
        assertEquals(false, decoded.scheduleOverride)
        assertEquals(false, decoded.autoQueued)
        assertEquals(true, decoded.autoWifiOnly)
    }

    @Test fun wifiToggleOffClearsWaitingAndAutoOffKeepsManual() {
        val episodes = listOf(
            episode(
                "auto",
                PodcastDownloadStatus.WAITING_WIFI,
                autoQueued = true, wifi = true,
            ),
            episode(
                "manual",
                PodcastDownloadStatus.WAITING_WIFI,
                wifi = true,
            ),
        )
        val cleared = PodcastEpisodePlanner.clearAutoWifiOnly(
            episodes, "https://youtube.com/@show/videos",
        )
        assertTrue(
            cleared.all {
                it.status == PodcastDownloadStatus.QUEUED &&
                    !it.autoWifiOnly
            },
        )
        val dequeued = PodcastEpisodePlanner.dequeueAutoQueued(
            episodes, "https://youtube.com/@show/videos",
        )
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            dequeued.first { it.id == "auto" }.status,
        )
        assertEquals(
            PodcastDownloadStatus.WAITING_WIFI,
            dequeued.first { it.id == "manual" }.status,
        )
    }

    @Test fun wifiToggleOnFlagsDownloadingToo() {
        val applied = PodcastEpisodePlanner.applyAutoWifiOnly(
            listOf(
                episode(
                    "live",
                    PodcastDownloadStatus.DOWNLOADING,
                ),
            ),
            "https://youtube.com/@show/videos",
            metered = true,
        )
        assertTrue(applied.single().autoWifiOnly)
        assertTrue(
            PodcastEpisodePlanner.shouldPauseForMetered(
                applied.single(),
                globalWifiOnly = false,
                metered = true,
            ),
        )
    }

    @Test fun playlistLastTwentyChannelFirstTwenty() {
        val items = (1..25).toList()
        assertEquals(
            (25 downTo 6).toList(),
            PodcastFetchPolicy.capAndOrder(
                "https://youtube.com/playlist?list=PLx",
                items, 20,
            ),
        )
        assertEquals(
            (1..20).toList(),
            PodcastFetchPolicy.capAndOrder(
                "https://youtube.com/@show/videos",
                items, 20,
            ),
        )
        assertTrue(
            PodcastFetchPolicy.isPlaylistUrl(
                "https://youtube.com/watch?v=a&list=PLx",
            ),
        )
    }

    @Test fun diagnosticsGeneratedAtSortAndFutureClamp() {
        val input = DiagnosticsReport.Input(
            versionName = "3.81",
            versionCode = 184L,
            androidRelease = "14",
            androidSdk = 34,
            engineReady = true,
            ytdlpVersion = null,
            librarySongCount = 1,
            storage = emptyList(),
            deviceFreeBytes = null,
            deviceTotalBytes = null,
            queue = DiagnosticsReport.QueueCounts(),
            activeOwners = emptyList(),
            errors = listOf(
                DiagnosticsReport.ErrorEntry(
                    "youtube", "old", null, 1_000L, 1,
                ),
                DiagnosticsReport.ErrorEntry(
                    "youtube", "new", null,
                    9_999_999_999_999L, 1,
                ),
            ),
            generatedAtMs = 1_767_000_000_000L,
            generatedZoneId = "Asia/Karachi",
        )
        val report = DiagnosticsReport.build(input)
        assertTrue(report.contains("Generated: "))
        assertTrue(report.contains("Asia/Karachi"))
        assertTrue(
            report.indexOf("new") < report.indexOf("old"),
        )
        val cleaned = DiagnosticsReport.cleanErrors(
            input.errors, nowMs = input.generatedAtMs,
        )
        assertEquals(
            input.generatedAtMs,
            cleaned.first().timestampMs,
        )
    }

    @Test fun backupSameVideoIdTwoCategoriesSurvive() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1L,
            songs = listOf(
                BackupSong(
                    videoId = "same", title = "Song", uploader = "", isFavourite = false,
                    category = ContentCategory.SONGS.name,
                ),
                BackupSong(
                    videoId = "same", title = "Naat", uploader = "", isFavourite = false,
                    category = ContentCategory.NAAT.name,
                ),
                BackupSong(
                    videoId = "same", title = "Dupe", uploader = "", isFavourite = false,
                    category = ContentCategory.SONGS.name,
                ),
            ),
            libraries = emptyList(),
            settings = BackupSettings(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(2, parsed.songs.size)
        assertEquals(
            setOf("SONGS", "NAAT"),
            parsed.songs.map { it.category }.toSet(),
        )
    }
}
