package com.offerpk.musicdownloader.data

import com.offerpk.musicdownloader.download.DownloadQueue
import com.offerpk.musicdownloader.download.DownloadQueueUx
import java.io.ByteArrayInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * v3.75 asal gaps (backup/queue): bounded read, privacy
 * switches round-trip, strict tails, queue remaining truth.
 */
class BackupV375Test {

    @Test fun boundedReadStopsPastCap() {
        val ok = BoundedTextReader.read(
            ByteArrayInputStream("hello".toByteArray()), 5,
        )
        assertEquals("hello", ok)
        try {
            BoundedTextReader.read(
                ByteArrayInputStream(ByteArray(100) { 97 }), 10,
            )
            fail("oversize stream must throw")
        } catch (expected: BoundedTextReader.TooLargeException) {
            assertEquals(10L, expected.maxBytes)
        }
        assertEquals(3L, BoundedTextReader.utf8Length("abc"))
        assertEquals(2L, BoundedTextReader.utf8Length("é"))
        assertEquals(4L, BoundedTextReader.utf8Length("😀"))
    }

    @Test fun privacySwitchesRoundTripAndOldBackupLeavesAlone() {
        val data = BackupData(
            version = 2,
            exportedAt = 1L,
            songs = emptyList(),
            libraries = emptyList(),
            settings = BackupSettings(
                aiPodcastAutoNetworkEnabled = false,
                aiIndexAutoNetworkEnabled = false,
                aiAutoNetworkWifiOnly = false,
            ),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals(false, parsed.settings?.aiPodcastAutoNetworkEnabled)
        assertEquals(false, parsed.settings?.aiIndexAutoNetworkEnabled)
        assertEquals(false, parsed.settings?.aiAutoNetworkWifiOnly)
        // Fields list carries them for preview/undo counting.
        val names = backupSettingsFields(parsed.settings!!)
            .map { it.first }
        assertTrue("aiPodcastAutoNetworkEnabled" in names)
        assertTrue("aiIndexAutoNetworkEnabled" in names)
        assertTrue("aiAutoNetworkWifiOnly" in names)
        // Old backup without the keys: null = leave phone alone.
        val old = BackupFormat.parse(
            """{"version":2,"songs":[],"libraries":[],
               "settings":{"aiDailySongsEnabled":true}}""",
        )
        assertNull(old.settings?.aiPodcastAutoNetworkEnabled)
        assertNull(old.settings?.aiIndexAutoNetworkEnabled)
        assertNull(old.settings?.aiAutoNetworkWifiOnly)
        // Wrong type never coerces.
        val wrong = BackupFormat.parse(
            """{"version":2,"songs":[],"libraries":[],
               "settings":{"aiPodcastAutoNetworkEnabled":"false"}}""",
        )
        assertNull(wrong.settings?.aiPodcastAutoNetworkEnabled)
    }

    @Test fun strictTailsClampAndDrop() {
        val json = """{"version":2,"songs":[
            {"videoId":"abc12345678","title":"Ok","durationSec":240,
             "skipStartMs":999999999,"skipEndMs":1e308,
             "skipUpdatedAt":99999999999999,
             "djAnalyzedAt":99999999999999,
             "lyrics":{"syncedLrc":123,"plainLyrics":"words"}}],
            "libraries":[],
            "settings":{"carAutoPlaylistName":"${"n".repeat(300)}"}}"""
        val parsed = BackupFormat.parse(json)
        val song = parsed.songs.single()
        assertEquals(240_000L, song.skipStartMs)
        assertEquals(240_000L, song.skipEndMs)
        assertEquals(
            BackupImportPolicy.MAX_TIMESTAMP_MS, song.skipUpdatedAt,
        )
        assertEquals(
            BackupImportPolicy.MAX_TIMESTAMP_MS, song.djAnalyzedAt,
        )
        // Numeric lyrics dropped, real plain lyrics kept.
        assertNull(song.lyrics?.syncedLrc)
        assertEquals("words", song.lyrics?.plainLyrics)
        // Over-long playlist name drops instead of truncating.
        assertNull(parsed.settings?.carAutoPlaylistName)
    }

    @Test fun queueRemainingIgnoresUnknownSizeBytes() {
        val summary = DownloadQueueUx.summarize(
            listOf(
                DownloadQueueUx.Job(
                    owner = "youtube", url = "a",
                    status = DownloadQueue.JobStatus.ACTIVE,
                    percent = 50f, downloadedBytes = 100L,
                ),
                DownloadQueueUx.Job(
                    owner = "youtube", url = "b",
                    status = DownloadQueue.JobStatus.ACTIVE,
                    percent = -1f, downloadedBytes = 10_000L,
                ),
            ),
        )
        assertEquals(10_100L, summary.downloadedBytes)
        assertEquals(200L, summary.estimatedTotalBytes)
        // Remaining is 100, not max(0, 200 - 10100) = 0.
        assertEquals(100L, summary.estimatedRemainingBytes)
        assertEquals(1, summary.unknownSizeCount)
    }

    @Test fun queueBytesSaturateNeverWrap() {
        assertEquals(
            Long.MAX_VALUE,
            DownloadQueueUx.saturatingAdd(
                Long.MAX_VALUE - 5, 100,
            ),
        )
        assertEquals(12L, DownloadQueueUx.saturatingAdd(5, 7))
        assertEquals(5L, DownloadQueueUx.saturatingAdd(5, -3))
        assertFalse(
            DownloadQueueUx.summarize(
                listOf(
                    DownloadQueueUx.Job(
                        owner = "youtube", url = "a",
                        status = DownloadQueue.JobStatus.ACTIVE,
                        percent = 50f,
                        downloadedBytes = Long.MAX_VALUE / 2,
                    ),
                    DownloadQueueUx.Job(
                        owner = "youtube", url = "b",
                        status = DownloadQueue.JobStatus.ACTIVE,
                        percent = 50f,
                        downloadedBytes = Long.MAX_VALUE / 2,
                    ),
                ),
            ).downloadedBytes < 0,
        )
    }
}
