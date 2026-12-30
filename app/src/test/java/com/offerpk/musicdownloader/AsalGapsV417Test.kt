package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.CookieStore
import com.offerpk.musicdownloader.download.DownloadDataSaver
import com.offerpk.musicdownloader.download.DownloadIntegrity
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.DownloadScheduler
import com.offerpk.musicdownloader.playback.AiOutcomeKind
import com.offerpk.musicdownloader.playback.AiOutcomePolicy
import com.offerpk.musicdownloader.playback.AiTransitionKind
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.17 asal gaps. */
class AsalGapsV417Test {

    @Test fun cancelSweepKeepsParallelPart() {
        val now = 1_000_000L
        // v4.50 Core 3: exact output identity required.
        val mine = setOf(
            DownloadIntegrity.OutputIdentity.prefix("mine"),
        )
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "other.mp3.part", now - 1_000L, now,
                now - 60_000L, otherActive = true,
                identities = mine,
            ),
        )
        assertTrue(
            DownloadIntegrity.shouldSweepOnCancel(
                "mine.mp3.part", now - 1_000L, now,
                now - 60_000L, otherActive = false,
                identities = mine,
            ),
        )
    }

    @Test fun schedulerWakeDoesNotLoop() {
        assertNull(
            DownloadScheduler.wakeDelaySeconds(0, false, false),
        )
        // v4.21: captive/unvalidated Wi-Fi rechecks in
        // 15 minutes, never a 5-second WorkManager loop.
        assertEquals(
            900L,
            DownloadScheduler.wakeDelaySeconds(0, true, false),
        )
        assertEquals(
            30 * 60L + 5L,
            DownloadScheduler.wakeDelaySeconds(30, false, false),
        )
        assertNull(
            DownloadScheduler.wakeDelaySeconds(null, true, true),
        )
    }

    @Test fun dataSaverFirstTickIsBaseline() {
        assertEquals(
            0L, DownloadDataSaver.progressDelta(null, 40_000_000L),
        )
        assertEquals(
            100_000L,
            DownloadDataSaver.progressDelta(
                40_000_000L, 40_100_000L,
            ),
        )
    }

    @Test fun cookieCrlfBomImports() {
        val line = ".youtube.com\tTRUE\t/\tTRUE\t" +
            "9999999999\tSID\tvalue"
        val text = "\uFEFF# Netscape HTTP Cookie File\r\n" +
            line + "\r\n"
        val summary = CookieStore.parse(text, 1_000L)
        assertEquals(1, summary?.total)
        assertTrue(
            CookieStore.storedImportText(text, 1_000L)
                ?.contains("SID") == true,
        )
    }

    @Test fun seekToEndIsNotFullListen() {
        val outcome = AiOutcomePolicy.outcome(
            AiTransitionKind.ENDED,
            previousSongId = 7L,
            newSongId = 8L,
            internalAdvance = false,
            segmentPercent = 10,
        )
        assertEquals(AiOutcomeKind.FULL, outcome?.kind)
        assertEquals(10, outcome?.percent)
        assertFalse(AiOutcomePolicy.fullPlayCounts(10))
        assertTrue(AiOutcomePolicy.fullPlayCounts(80))
        assertTrue(AiOutcomePolicy.fullPlayCounts(-1))
    }

    @Test fun failedLabelRoundTripsAndLegacyDecodes() {
        val job = DownloadQueueUx.FailedJob(
            owner = "youtube",
            url = "https://youtu.be/abc",
            category = ContentCategory.NAAT,
            message = "net",
            label = "Meri Naat | khaas",
        )
        val decoded = DownloadQueueUx.decodeFailed(
            DownloadQueueUx.encodeFailed(listOf(job)),
        )
        assertEquals("Meri Naat / khaas", decoded[0].label)
        assertEquals(ContentCategory.NAAT, decoded[0].category)
        val legacy = DownloadQueueUx.decodeFailed(
            "youtube|NAAT|net|https://youtu.be/abc",
        )
        assertEquals(1, legacy.size)
        assertEquals("", legacy[0].label)
    }

    @Test fun futureUpdateStampStillChecks() {
        assertTrue(
            UpdateDownloadPolicy.autoCheckDue(
                1_000L, 9_999_999L, 6 * 60 * 60_000L,
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.autoCheckDue(
                10_000L, 9_000L, 6 * 60 * 60_000L,
            ),
        )
    }
}
