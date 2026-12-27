package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.TrashPolicy
import com.offerpk.musicdownloader.diagnostics.SecretScrub
import com.offerpk.musicdownloader.download.AntiBlockPolicy
import com.offerpk.musicdownloader.download.DownloadErrorKind
import com.offerpk.musicdownloader.download.LowStoragePolicy
import com.offerpk.musicdownloader.download.SavedPodcast
import com.offerpk.musicdownloader.playback.BidiTitle
import com.offerpk.musicdownloader.playback.externalAddKeptIndices
import com.offerpk.musicdownloader.ui.radioSubTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AsalGapsV403Test {
    @Test fun externalBatchEmptyQueueFirstSectionWins() {
        assertEquals(
            listOf(0, 3),
            externalAddKeptIndices(
                emptyList(),
                listOf("SONGS", "NAAT", "QAWWALI", "SONGS", "PODCAST"),
            ),
        )
    }
    @Test fun externalBatchCorruptCurrentFirstStrictSets() {
        assertEquals(
            listOf(1),
            externalAddKeptIndices(
                listOf(null, "PODCAST"),
                listOf("junk", "NAAT", "SONGS"),
            ),
        )
    }
    @Test fun externalBatchMixedIntentionalPreserved() {
        assertEquals(
            listOf(0, 1),
            externalAddKeptIndices(
                listOf("SONGS", "NAAT"),
                listOf("QAWWALI", "SONGS"),
            ),
        )
    }
    @Test fun jitterBoundedAndRetryAfterFloor() {
        val d = AntiBlockPolicy.retryDelayMs(
            DownloadErrorKind.NETWORK, 1, jitterFraction = 1.0,
        )!!
        assertTrue(d in 3000..3750)
        assertEquals(
            20000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.NETWORK, 1,
                retryAfterSec = 20, jitterFraction = 1.0,
            ),
        )
        assertEquals(2, AntiBlockPolicy.maxRetries(DownloadErrorKind.NETWORK))
        assertTrue(
            AntiBlockPolicy.queueRetryDelayMs(3, 1.0) in 15000..18750,
        )
    }
    @Test fun lowStorageWarnOnlyKnownBulk() {
        assertTrue(LowStoragePolicy.shouldWarn(149L * 1024 * 1024, 2))
        assertFalse(LowStoragePolicy.shouldWarn(150L * 1024 * 1024, 2))
        assertFalse(LowStoragePolicy.shouldWarn(-1L, 10))
        assertFalse(LowStoragePolicy.shouldWarn(0L, 1))
    }
    @Test fun podcastSpeedsIncludeSlow() {
        assertTrue(0.75f in SavedPodcast.SPEEDS)
    }
    @Test fun secretScrubPaths() {
        val out = SecretScrub.scrub(
            "fail /storage/emulated/0/Music/Dil/track.mp3 " +
                "\\\\server\\share\\user\\a.mp3 " +
                "primary:Music/user/track.mp3 " +
                "file:///storage/a.mp3 version 4.03 failed",
        )
        assertFalse(out.contains("track.mp3"))
        assertFalse(out.contains("server"))
        assertFalse(out.contains("primary:"))
        assertTrue(out.contains("version 4.03 failed"))
    }
    @Test fun bidiWrapAndCap() {
        assertEquals("Hello", BidiTitle.wrap("Hello"))
        assertTrue(BidiTitle.wrap("نعت 123").startsWith("\u2068"))
        val capped = BidiTitle.cap("a".repeat(50) + "😀bc", 51)
        assertFalse(capped.contains("😀"))
        assertTrue(capped.endsWith("…"))
    }
    @Test fun trashUniqueSize() {
        assertEquals(
            30L,
            TrashPolicy.uniqueSizeBytes(listOf("a", "a", "b")) {
                if (it == "a") 10L else 20L
            },
        )
    }
    @Test fun radioSubTagsLocalizedDeduped() {
        assertEquals(
            listOf("صوفی", "غزل"),
            radioSubTags("sufi,ghazal,sufi,rock", urdu = true),
        )
        assertEquals(
            listOf("Custom"),
            radioSubTags("Custom", urdu = false),
        )
    }
}
