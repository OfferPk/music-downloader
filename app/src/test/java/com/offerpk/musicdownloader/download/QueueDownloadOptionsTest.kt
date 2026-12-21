package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QueueDownloadOptionsTest {

    @Test
    fun youtubeSnapshotRoundTripsEveryQuality() {
        for (quality in QueueDownloadOptions.Quality.entries) {
            val snap = QueueDownloadOptions.snapshot(
                QueueDownloadOptions.Source.YOUTUBE,
                quality.settingValue,
            )
            assertEquals(
                snap,
                QueueDownloadOptions.decodeSnapshot(snap.encode()),
            )
            assertEquals(quality, snap.quality)
        }
        // Unknown setting value falls back to the app default,
        // never to an invented quality.
        assertEquals(
            QueueDownloadOptions.Quality.MP3_320,
            QueueDownloadOptions.snapshot(
                QueueDownloadOptions.Source.YOUTUBE, "bogus",
            ).quality,
        )
        assertEquals(
            QueueDownloadOptions.Quality.MP3_320,
            QueueDownloadOptions.snapshot(
                QueueDownloadOptions.Source.YOUTUBE, null,
            ).quality,
        )
    }

    @Test
    fun queueLabelMatchesOwnerAndSnapshot() {
        fun label(owner: String, encoded: String) =
            QueueDownloadOptions.queueLabel(owner, encoded)
        assertEquals(
            QueueDownloadOptions.QueueLabel.YOUTUBE_MP3_128,
            label("youtube", "yt:mp3_128"),
        )
        assertEquals(
            QueueDownloadOptions.QueueLabel.YOUTUBE_MP3_320,
            label("youtube", "yt:mp3_320"),
        )
        assertEquals(
            QueueDownloadOptions.QueueLabel.YOUTUBE_M4A_BEST,
            label("youtube", "yt:m4a_best"),
        )
        assertEquals(
            QueueDownloadOptions.QueueLabel.SHARED_MP3_320,
            label("youtube", "shared:mp3_320"),
        )
        assertEquals(
            QueueDownloadOptions.QueueLabel.TIKTOK_MP3_128,
            label("tiktok", "tt:mp3_128"),
        )
        // Owner/source mismatch never gets a label.
        assertNull(label("tiktok", "yt:mp3_320"))
        assertNull(label("youtube", "tt:mp3_128"))
        assertNull(label("facebook", "yt:mp3_320"))
    }

    @Test
    fun corruptOrMissingSnapshotGetsNoLabel() {
        for (bad in listOf(
            null, "", "yt", "yt:", "yt:bogus", "bogus:mp3_128",
            "yt:mp3_128:extra", "tt:mp3_320", "tt:m4a_best",
            "AUDIO:BEST",
        )) {
            assertNull(QueueDownloadOptions.decodeSnapshot(bad))
            assertNull(
                QueueDownloadOptions.queueLabel("youtube", bad),
            )
            assertNull(
                QueueDownloadOptions.queueLabel("tiktok", bad),
            )
        }
    }

    @Test
    fun snapshotCarriesRealFormatBitrateAndLabel() {
        val mp3 = QueueDownloadOptions.snapshot(
            QueueDownloadOptions.Source.YOUTUBE, "mp3_128",
        )
        assertEquals("mp3", mp3.quality.audioFormat)
        assertEquals("128K", mp3.quality.bitrate)
        assertEquals("128k MP3", mp3.quality.libraryLabel)
        val m4a = QueueDownloadOptions.snapshot(
            QueueDownloadOptions.Source.YOUTUBE, "m4a_best",
        )
        assertEquals("m4a", m4a.quality.audioFormat)
        assertEquals("0", m4a.quality.bitrate)
        assertEquals("M4A", m4a.quality.libraryLabel)
        // TikTok is fixed at its honest 128K extraction.
        val tt = QueueDownloadOptions.tiktokSnapshot()
        assertEquals("tt:mp3_128", tt.encode())
        assertEquals("128K", tt.quality.bitrate)
    }
}
