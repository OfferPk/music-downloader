package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.download.FacebookDownloadOptions.Mode
import com.offerpk.musicdownloader.download.FacebookDownloadOptions.VideoQuality
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Facebook audio-only + quality (v3.13): H.264-first format
 * strings at every height cap, remembered-choice parsing
 * that falls back safely, honest audio quality, and a
 * namespaced library identity.
 */
class FacebookDownloadOptionsTest {

    @Test fun bestKeepsH264FirstNoCap() {
        val format =
            FacebookDownloadOptions.mergedFormat(VideoQuality.BEST)
        assertTrue(format.startsWith("bv*[vcodec^=avc1][ext=mp4]"))
        assertFalse(format.contains("height"))
        assertTrue(format.endsWith("/best"))
    }

    @Test fun capsLimitHeightInEveryFallback() {
        val format720 =
            FacebookDownloadOptions.mergedFormat(VideoQuality.P720)
        assertTrue(
            format720.startsWith(
                "bv*[vcodec^=avc1][height<=720][ext=mp4]+ba[ext=m4a]/",
            ),
        )
        assertTrue(format720.contains("b[height<=720][ext=mp4]"))
        // Last resort only: a video with one tall format
        // still downloads instead of failing outright.
        assertTrue(format720.endsWith("/best[height<=720]/best"))

        val format480 =
            FacebookDownloadOptions.mergedFormat(VideoQuality.P480)
        assertTrue(format480.contains("[height<=480]"))
        assertFalse(format480.contains("720"))
    }

    @Test fun progressiveRetryHonoursCap() {
        assertEquals(
            "b[vcodec^=avc1][ext=mp4]/b[ext=mp4]/best/best",
            FacebookDownloadOptions.progressiveFormat(
                VideoQuality.BEST,
            ),
        )
        val capped = FacebookDownloadOptions.progressiveFormat(
            VideoQuality.P480,
        )
        assertTrue(capped.startsWith("b[vcodec^=avc1][height<=480]"))
        assertTrue(capped.endsWith("/best[height<=480]/best"))
    }

    @Test fun audioFormatDownloadsNoVideo() {
        assertEquals(
            "bestaudio/best",
            FacebookDownloadOptions.AUDIO_FORMAT,
        )
        // Honest: source quality, no invented 320k.
        assertEquals(
            "128k MP3",
            FacebookDownloadOptions.AUDIO_QUALITY_LABEL,
        )
        assertEquals("128K", FacebookDownloadOptions.AUDIO_BITRATE)
    }

    @Test fun rememberedChoiceParsesSafely() {
        assertEquals(
            Mode.AUDIO,
            FacebookDownloadOptions.modeFromName("AUDIO"),
        )
        assertEquals(
            Mode.VIDEO,
            FacebookDownloadOptions.modeFromName(null),
        )
        assertEquals(
            Mode.VIDEO,
            FacebookDownloadOptions.modeFromName("junk"),
        )
        assertEquals(
            VideoQuality.P720,
            FacebookDownloadOptions.qualityFromName("P720"),
        )
        assertEquals(
            VideoQuality.BEST,
            FacebookDownloadOptions.qualityFromName(null),
        )
        assertEquals(
            VideoQuality.BEST,
            FacebookDownloadOptions.qualityFromName("P1080"),
        )
    }

    @Test fun snapshotRoundTripsEveryChoice() {
        for (mode in Mode.entries) {
            for (quality in VideoQuality.entries) {
                val snap = FacebookDownloadOptions
                    .snapshot(mode, quality)
                assertEquals(
                    snap,
                    FacebookDownloadOptions
                        .decodeSnapshot(snap.encode()),
                )
            }
        }
        assertEquals(
            "AUDIO:P480",
            FacebookDownloadOptions
                .snapshot(Mode.AUDIO, VideoQuality.P480)
                .encode(),
        )
    }

    @Test fun malformedSnapshotIsNullNeverGuessed() {
        for (bad in listOf(
            null, "", "AUDIO", "AUDIO:", ":P720",
            "audio:P720", "AUDIO:P1080", "AUDIO:P720:extra",
            "VIDEO|P720",
        )) {
            assertEquals(
                null,
                FacebookDownloadOptions.decodeSnapshot(bad),
            )
        }
    }

    @Test fun queueLabelShowsSavedChoiceOnly() {
        val q = FacebookDownloadOptions.QueueLabel.entries
        assertEquals(4, q.size)
        assertEquals(
            FacebookDownloadOptions.QueueLabel.AUDIO,
            FacebookDownloadOptions.queueLabel(
                "facebook", "AUDIO:P480",
            ),
        )
        assertEquals(
            FacebookDownloadOptions.QueueLabel.VIDEO_BEST,
            FacebookDownloadOptions.queueLabel(
                "facebook", "VIDEO:BEST",
            ),
        )
        assertEquals(
            FacebookDownloadOptions.QueueLabel.VIDEO_720,
            FacebookDownloadOptions.queueLabel(
                "facebook", "VIDEO:P720",
            ),
        )
        assertEquals(
            FacebookDownloadOptions.QueueLabel.VIDEO_480,
            FacebookDownloadOptions.queueLabel(
                "facebook", "VIDEO:P480",
            ),
        )
        // Never guessed: other owners, missing or malformed.
        for ((owner, options) in listOf(
            "youtube" to "AUDIO:P480",
            "tiktok" to "VIDEO:P720",
            "facebook" to null,
            "facebook" to "",
            "facebook" to "junk",
            "facebook" to "AUDIO:P1080",
        )) {
            assertEquals(
                null,
                FacebookDownloadOptions.queueLabel(owner, options),
            )
        }
    }

    @Test fun libraryIdentityIsNamespaced() {
        assertEquals(
            "fb-10154383743583686",
            FacebookDownloadOptions.libraryVideoId(
                "10154383743583686",
            ),
        )
    }
}
