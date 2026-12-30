package com.offerpk.musicdownloader.download

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadIntegrityTest {

    private fun probe(
        durationMs: Long? = 180_000L,
        hasAudio: Boolean? = true,
        hasVideo: Boolean? = false,
        readable: Boolean = true,
        title: String? = null,
        artist: String? = null,
    ) = DownloadIntegrity.Probe(
        readable = readable,
        durationMs = durationMs,
        hasAudio = hasAudio,
        hasVideo = hasVideo,
        title = title,
        artist = artist,
        bitrateBps = 128_000L,
    )

    private fun evaluate(
        exists: Boolean = true,
        isFile: Boolean = true,
        sizeBytes: Long = 2_880_000L,
        extension: String = "mp3",
        probe: DownloadIntegrity.Probe? = probe(),
        expectedDurationSec: Long = 180L,
        isVideo: Boolean = false,
    ) = DownloadIntegrity.evaluate(
        exists, isFile, sizeBytes, extension, probe,
        expectedDurationSec, isVideo,
    )

    @Test
    fun goodSongPassesEvenWithoutEmbeddedMetadata() {
        val result = evaluate(probe = probe(title = null, artist = null))
        assertTrue(result.ok)
        assertEquals(DownloadIntegrity.Reason.OK, result.reason)
        assertEquals(180L, result.durationSec)
    }

    @Test
    fun missingEmptyAndTinyFilesFail() {
        assertEquals(
            DownloadIntegrity.Reason.MISSING,
            evaluate(exists = false, isFile = false, sizeBytes = 0).reason,
        )
        assertEquals(
            DownloadIntegrity.Reason.EMPTY,
            evaluate(sizeBytes = 0).reason,
        )
        assertEquals(
            DownloadIntegrity.Reason.TOO_SMALL,
            evaluate(sizeBytes = 1024).reason,
        )
        assertEquals(
            DownloadIntegrity.Reason.TOO_SMALL,
            evaluate(
                sizeBytes = 16 * 1024, extension = "mp4", isVideo = true,
                probe = probe(hasVideo = true),
            ).reason,
        )
    }

    @Test
    fun unreadableStrictContainerFails() {
        val broken = probe(durationMs = null, readable = false)
        assertFalse(evaluate(probe = broken).ok)
        assertEquals(
            DownloadIntegrity.Reason.UNREADABLE,
            evaluate(probe = broken).reason,
        )
        // Readable container but no duration is just as unplayable.
        assertEquals(
            DownloadIntegrity.Reason.UNREADABLE,
            evaluate(probe = probe(durationMs = 0)).reason,
        )
    }

    @Test
    fun unreadableLenientContainerUsesSizePlausibility() {
        val broken = probe(durationMs = null, readable = false)
        // Opus the probe cannot read, but size fits the duration.
        assertTrue(
            evaluate(
                extension = "opus", probe = broken,
                sizeBytes = 180L * 16_000L,
            ).ok,
        )
        // Far too small for the reported duration: truncated.
        assertFalse(
            evaluate(
                extension = "opus", probe = broken,
                sizeBytes = 180L * 1_000L,
            ).ok,
        )
    }

    @Test
    fun trackKindIsChecked() {
        assertEquals(
            DownloadIntegrity.Reason.NO_AUDIO,
            evaluate(probe = probe(hasAudio = false)).reason,
        )
        assertEquals(
            DownloadIntegrity.Reason.NO_VIDEO,
            evaluate(
                extension = "mp4", isVideo = true,
                probe = probe(hasAudio = true, hasVideo = false),
            ).reason,
        )
        // A silent video is still playable and must pass.
        assertTrue(
            evaluate(
                extension = "mp4", isVideo = true,
                probe = probe(hasAudio = false, hasVideo = true),
            ).ok,
        )
        // Unknown track flags never fail a file on their own.
        assertTrue(
            evaluate(probe = probe(hasAudio = null, hasVideo = null)).ok,
        )
    }

    @Test
    fun drasticallyShorterThanSourceIsTruncated() {
        // 30s on disk for a 180s song.
        assertEquals(
            DownloadIntegrity.Reason.TRUNCATED,
            evaluate(probe = probe(durationMs = 30_000)).reason,
        )
        // Slightly short (metadata rounding) still passes.
        assertTrue(evaluate(probe = probe(durationMs = 170_000)).ok)
        // Short sources are never truncation-checked.
        assertTrue(
            evaluate(
                probe = probe(durationMs = 3_000),
                expectedDurationSec = 15,
                sizeBytes = 64 * 1024,
            ).ok,
        )
        // Unknown source duration: duration on disk decides.
        assertTrue(
            evaluate(
                probe = probe(durationMs = 45_000),
                expectedDurationSec = 0,
            ).ok,
        )
    }

    @Test
    fun partFilePatternsNeverMatchFinishedSongs() {
        assertTrue(DownloadIntegrity.isPartFile("song.mp3.part"))
        assertTrue(DownloadIntegrity.isPartFile("song.part-Frag0"))
        assertTrue(DownloadIntegrity.isPartFile("song.mp3.ytdl"))
        assertTrue(DownloadIntegrity.isPartFile("video.temp.mp4"))
        assertTrue(DownloadIntegrity.isPartFile("song.mp3.aria2"))
        // Real user audio whose title merely contains ".part".
        assertFalse(DownloadIntegrity.isPartFile("my.part.song.mp3"))
        assertFalse(DownloadIntegrity.isPartFile("party-anthem.mp3"))
        assertFalse(DownloadIntegrity.isPartFile("song.mp3"))
        assertFalse(DownloadIntegrity.isPartFile("video-123.mp4"))
        assertFalse(DownloadIntegrity.isPartFile("cover.jpg"))
    }

    @Test
    fun sweepKeepsFreshPartialsForResumeAndNeverTouchesSongs() {
        val now = 1_000_000_000_000L
        val day = 24L * 60L * 60L * 1000L
        // App-start sweep: cutoff is now - 7 days.
        val startCutoff = now - DownloadIntegrity.STALE_PART_MAX_AGE_MS
        // Fresh partial survives so a restored download can resume.
        assertFalse(
            DownloadIntegrity.shouldSweep(
                "song.mp3.part", now - day, now, startCutoff,
            ),
        )
        // Week-old partial is swept.
        assertTrue(
            DownloadIntegrity.shouldSweep(
                "song.mp3.part", now - 8 * day, now, startCutoff,
            ),
        )
        // Cancel sweep: cutoff is now, partial goes at once.
        assertTrue(
            DownloadIntegrity.shouldSweep(
                "song.mp3.part", now - 1000, now, now,
            ),
        )
        // Quarantined files are kept a week, then swept — even
        // during a cancel sweep.
        assertFalse(
            DownloadIntegrity.shouldSweep(
                "song.mp3.corrupt-123", now - day, now, now,
            ),
        )
        assertTrue(
            DownloadIntegrity.shouldSweep(
                "song.mp3.corrupt-123", now - 8 * day, now, startCutoff,
            ),
        )
        // Finished user audio is never swept, however old.
        assertFalse(
            DownloadIntegrity.shouldSweep(
                "song.mp3", now - 365 * day, now, now,
            ),
        )
        assertFalse(
            DownloadIntegrity.shouldSweep(
                "my.part.song.mp3", now - 365 * day, now, now,
            ),
        )
    }

    @Test
    fun retryableClassification() {
        assertTrue(
            DownloadIntegrity.isRetryableError(
                "The downloaded song was incomplete or could not be played",
                "integrity=TRUNCATED",
            ),
        )
        assertTrue(
            DownloadIntegrity.isRetryableError(
                "Download failed. Check your connection and try again.",
                "HTTP Error 503",
            ),
        )
        assertFalse(
            DownloadIntegrity.isRetryableError(
                "This TikTok needs login — only public videos download.",
                null,
            ),
        )
        assertFalse(
            DownloadIntegrity.isRetryableError(
                "That link is not a TikTok video.",
                "Unsupported URL",
            ),
        )
        assertFalse(
            DownloadIntegrity.isRetryableError(
                "Download nahi ho saka",
                "Private video. Sign in if you've been granted access",
            ),
        )
        // Localized (Urdu) permanent failures stay non-retryable
        // even with no raw details to match on.
        assertFalse(
            DownloadIntegrity.isRetryableError(
                "Is video ke liye login chahiye — sirf public videos " +
                    "download hoti hain.",
                null,
            ),
        )
        assertFalse(
            DownloadIntegrity.isRetryableError(
                "Yeh video private hai, is liye yahan nahi khul sakti.",
                null,
            ),
        )
        assertTrue(
            DownloadIntegrity.isRetryableError(
                "Download nahi ho saka. Apna connection check karke " +
                    "dobara try karein.",
                null,
            ),
        )
    }

    @Test
    fun quarantineRenamesAndPreservesBytes() {
        val dir = Files.createTempDirectory("integrity-test").toFile()
        try {
            val file = File(dir, "song.mp3").apply {
                writeBytes(ByteArray(2048) { 7 })
            }
            val quarantined = DownloadIntegrity.quarantine(file, nowMs = 42)
            assertTrue(quarantined != null)
            assertEquals("song.mp3.corrupt-42", quarantined!!.name)
            assertTrue(quarantined.isFile)
            assertEquals(2048L, quarantined.length())
            assertFalse(file.exists())
            // A second corrupt download of the same name does not
            // overwrite the first quarantined copy.
            val again = File(dir, "song.mp3").apply { writeBytes(ByteArray(10)) }
            val second = DownloadIntegrity.quarantine(again, nowMs = 42)
            assertEquals("song.mp3.corrupt-42-1", second!!.name)
            assertEquals(2048L, quarantined.length())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancelSweepOnlyTouchesThisTasksPartials() {
        // v3.36: cancelling one song used to delete every
        // partial in the folder, including an earlier failed
        // song's kept resume bytes.
        val now = 1_000_000_000_000L
        val taskStart = now - 60_000L
        // v4.50 Core 3: exact output identity required.
        val mine = setOf(
            DownloadIntegrity.OutputIdentity.prefix("song"),
        )
        // This task's own partial: goes.
        assertTrue(
            DownloadIntegrity.shouldSweepOnCancel(
                "song.mp3.part", now - 1_000L, now, taskStart,
                identities = mine,
            ),
        )
        // Another song's kept partial from before: survives.
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "other.mp3.part", taskStart - 1_000L, now,
                taskStart, identities = mine,
            ),
        )
        // Finished user audio: never, whenever touched.
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "song.mp3", now, now, taskStart,
            ),
        )
        // Fresh quarantine still kept a week on cancel.
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "song.mp3.corrupt-123", now - 1_000L, now,
                taskStart,
            ),
        )
    }

    @Test
    fun storageAndBrokenEngineAreNotAutoRetried() {
        // v3.36: the queue requeued both three times against
        // the same full disk / broken engine.
        assertFalse(
            DownloadIntegrity.isRetryableError(
                "Phone storage is full",
                "ERROR: [Errno 28] No space left on device",
            ),
        )
        assertFalse(
            DownloadIntegrity.isRetryableError(
                "The downloader engine is damaged",
                "java.lang.NoClassDefFoundError: ExtraFieldUtils",
            ),
        )
        // A genuine network drop still auto-retries.
        assertTrue(
            DownloadIntegrity.isRetryableError(
                "The connection dropped",
                "Connection reset by peer",
            ),
        )
    }
}
