package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiSongEntry
import com.offerpk.musicdownloader.ai.AiSongStatus
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.PodcastProfile
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.data.backupPlaylistKeyClaimable
import com.offerpk.musicdownloader.download.AntiBlockPolicy
import com.offerpk.musicdownloader.download.DownloadErrorKind
import com.offerpk.musicdownloader.download.DownloadIntegrity
import com.offerpk.musicdownloader.playback.VoiceCommand
import com.offerpk.musicdownloader.playback.VoiceCommandParser
import com.offerpk.musicdownloader.playback.VoiceParseResult
import com.offerpk.musicdownloader.podcast.CaptionCue
import com.offerpk.musicdownloader.podcast.PodcastCaptions
import com.offerpk.musicdownloader.update.UpdateLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.14 asal gaps: names stay home, spelling cannot bypass. */
class AsalGapsV414Test {

    // Core 1: artist/channel names never reach Gemini.
    @Test fun geminiSummaryHasCountsNotArtistNames() {
        val summary = AiSongsPolicy.summaryForGemini(
            listOf(
                AiCategoryProfile(
                    category = ContentCategory.SONGS,
                    weight = 10.0,
                    artists = listOf("Unique Singer Name" to 9.0),
                    genres = listOf("punjabi" to 5.0),
                    moods = listOf("sad" to 7.0),
                ),
            ),
        )
        assertFalse(summary.contains("Unique Singer Name"))
        assertTrue(summary.contains("1 artists"))
        assertTrue(summary.contains("sad"))
    }

    @Test fun podcastSummaryHasCountsNotChannelNames() {
        val summary = PodcastProfile(
            topics = listOf("business" to 3.0),
            channels = listOf("Unique Channel Name" to 4.0),
            preferredMinutes = 30,
            listenedCount = 5,
            completedCount = 4,
            skippedCount = 1,
        ).summaryForGemini()
        assertFalse(summary.contains("Unique Channel Name"))
        assertTrue(summary.contains("Favourite channels: 1"))
    }

    // Core 2: Urdu/Arabic spelling variants share one key.
    @Test fun tombstoneFoldsUrduArabicSpelling() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "میری زندگی ہے تو", "کوئی گلوکار", 240,
            ContentCategory.NAAT,
        )
        // Arabic ي/ك/ه forms + airaab of the same title.
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "ميري زندگي هے تو", "کوئي گلوکار", 241,
                listOf(stone), ContentCategory.NAAT,
            ),
        )
        assertFalse(
            AiGeminiIdeasPolicy.isTombstoned(
                "کوئی اور نعت", "کوئی گلوکار", 241,
                listOf(stone), ContentCategory.NAAT,
            ),
        )
    }

    @Test fun tombstoneStripsArtistSuffix() {
        val stone = AiGeminiIdeasPolicy.tombstoneFor(
            "Dil Diyan Gallan", "Atif Aslam", 240,
            ContentCategory.SONGS,
        )
        assertTrue(
            AiGeminiIdeasPolicy.isTombstoned(
                "Dil Diyan Gallan - Atif Aslam", "Atif Aslam",
                240, listOf(stone), ContentCategory.SONGS,
            ),
        )
    }

    // Core 3: playlist claim never crosses sections.
    @Test fun backupPlaylistClaimExactOrLiftedOnly() {
        assertTrue(backupPlaylistKeyClaimable("NAAT", "NAAT", null))
        assertTrue(backupPlaylistKeyClaimable("QAWWALI", null, null))
        assertTrue(backupPlaylistKeyClaimable("SONGS", "NAAT", null))
        assertTrue(backupPlaylistKeyClaimable("SONGS", "NAAT", true))
        assertFalse(backupPlaylistKeyClaimable("SONGS", "NAAT", false))
        assertFalse(
            backupPlaylistKeyClaimable("QAWWALI", "NAAT", null),
        )
        assertFalse(
            backupPlaylistKeyClaimable("NAAT", "QAWWALI", true),
        )
    }

    // Core 5: Retry-After beyond cap is never early-retried.
    @Test fun retryAfterBeyondCapFailsHonestly() {
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 1,
                retryAfterSec = 3_600L,
            ),
        )
        assertEquals(
            42_000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 1,
                retryAfterSec = 42L,
            ),
        )
        assertNull(
            DownloadIntegrity.queueRetryDelayMs(
                "failed",
                "HTTP Error 429: Retry-After: 3600",
                1,
            ),
        )
        assertEquals(
            60_000L,
            DownloadIntegrity.queueRetryDelayMs(
                "failed",
                "HTTP Error 429: Retry-After: 60",
                1,
            ),
        )
    }

    // Core 6: only the appended entry rolls back / fails.
    @Test fun appendedEntryIdentityKeepsOlderHistory() {
        val older = AiSongEntry(
            videoId = "v1", title = "Song", artist = "Artist",
            category = ContentCategory.SONGS, day = "2026-12-20",
            status = AiSongStatus.REMOVED, addedAtMs = 1L,
        )
        val fresh = older.copy(
            day = "2026-12-28",
            status = AiSongStatus.QUEUED, addedAtMs = 2L,
        )
        val entries = listOf(older, fresh)
        assertEquals(
            listOf(older),
            AiSongsPolicy.removeAppendedEntry(entries, fresh),
        )
        val failed = AiSongsPolicy.failAppendedEntry(entries, fresh)
        assertEquals(AiSongStatus.REMOVED, failed[0].status)
        assertEquals(AiSongStatus.FAILED, failed[1].status)
    }

    // Core 9: transient verify failure is not proven bad.
    @Test fun unverifiableApkIsNotBad() {
        val signerUnreadable = UpdateLogic.apkVerdict(
            archivePackage = "com.offerpk.musicdownloader",
            archiveVersionCode = 217,
            expectedPackage = "com.offerpk.musicdownloader",
            installedVersionCode = 216,
            signerMatches = null,
        )
        assertTrue(
            signerUnreadable is UpdateLogic.ApkVerdict.Unverifiable,
        )
        val hashUnreadable = UpdateLogic.apkVerdict(
            archivePackage = "com.offerpk.musicdownloader",
            archiveVersionCode = 217,
            expectedPackage = "com.offerpk.musicdownloader",
            installedVersionCode = 216,
            signerMatches = true,
            expectedSha256 = "a".repeat(64),
            actualSha256 = null,
        )
        assertTrue(
            hashUnreadable is UpdateLogic.ApkVerdict.Unverifiable,
        )
        val provenBad = UpdateLogic.apkVerdict(
            archivePackage = "com.offerpk.musicdownloader",
            archiveVersionCode = 217,
            expectedPackage = "com.offerpk.musicdownloader",
            installedVersionCode = 216,
            signerMatches = false,
        )
        assertTrue(provenBad is UpdateLogic.ApkVerdict.Bad)
    }

    // Enh 4: rolling-caption dedupe still exact, bounded.
    @Test fun captionDedupeRollingStillWorks() {
        val cues = listOf(
            CaptionCue(0, 2_000, "hello world this is"),
            CaptionCue(2_000, 4_000, "hello world this is a test."),
            CaptionCue(4_000, 6_000, "a test. Next sentence here."),
        )
        val sentences = PodcastCaptions.toSentences(cues)
        assertEquals(2, sentences.size)
        assertEquals("hello world this is a test.", sentences[0].text)
    }

    @Test fun captionDedupeHugeInputBounded() {
        val cues = (0 until 20_000).map { i ->
            CaptionCue(
                i * 1_000L, i * 1_000L + 900,
                "word$i alpha beta gamma delta epsilon zeta",
            )
        }
        val sentences = PodcastCaptions.toSentences(cues)
        assertTrue(sentences.isNotEmpty())
        assertTrue(
            sentences.size <= PodcastCaptions.MAX_SENTENCES,
        )
    }

    // Enh 5: aap-form voice commands parse too.
    @Test fun voiceAapFormsParse() {
        fun command(raw: String): VoiceCommand {
            val result = VoiceCommandParser.parse(raw)
            assertTrue("$raw -> $result", result is VoiceParseResult.Command)
            return (result as VoiceParseResult.Command).command
        }
        assertEquals(VoiceCommand.Play, command("chalayein"))
        assertEquals(VoiceCommand.Play, command("gana chalayein"))
        assertEquals(VoiceCommand.Pause, command("rokein"))
    }
}
