package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiAggregatePolicy
import com.offerpk.musicdownloader.ai.AiCategoryProfile
import com.offerpk.musicdownloader.ai.AiGeminiIdeasPolicy
import com.offerpk.musicdownloader.ai.AiIndexEntry
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiMutedSource
import com.offerpk.musicdownloader.ai.AiSongsPolicy
import com.offerpk.musicdownloader.ai.PodcastAiPolicy
import com.offerpk.musicdownloader.ai.PodcastFeedback
import com.offerpk.musicdownloader.ai.PodcastFeedbackAction
import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.AntiBlockPolicy
import com.offerpk.musicdownloader.download.DownloadErrorKind
import com.offerpk.musicdownloader.download.DownloadQueueUx
import com.offerpk.musicdownloader.download.PendingPublish
import com.offerpk.musicdownloader.download.SaveFolderPolicy
import com.offerpk.musicdownloader.playback.VoiceCommand
import com.offerpk.musicdownloader.playback.VoiceCommandParser
import com.offerpk.musicdownloader.playback.VoiceParseResult
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.ui.playAllLabelRes
import com.offerpk.musicdownloader.update.UpdateDownloadPolicy
import com.offerpk.musicdownloader.update.UpdateLogic
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.15 asal gaps: names stay home, kept bytes stay kept. */
class AsalGapsV415Test {

    // Core 1: free-text genre cannot smuggle a name out.
    @Test fun genreNameNeverReachesGemini() {
        val summary = AiSongsPolicy.summaryForGemini(
            listOf(
                AiCategoryProfile(
                    category = ContentCategory.SONGS,
                    weight = 10.0,
                    artists = listOf("Unique Singer" to 9.0),
                    genres = listOf(
                        "Unique Singer Special" to 8.0,
                        "Punjabi Pop" to 5.0,
                    ),
                    moods = listOf("sad" to 7.0),
                ),
            ),
        )
        assertFalse(summary.contains("Unique"))
        assertTrue(summary.contains("punjabi"))
        assertEquals(
            listOf("sufi"),
            AiAggregatePolicy.cleanGenres(
                listOf("Sufi by Unique Singer"), 3,
            ),
        )
        assertTrue(
            AiAggregatePolicy.cleanGenres(
                listOf("Unique Singer Special"), 3,
            ).isEmpty(),
        )
    }

    // Core 2: AiIndex tombstone folds Urdu/Arabic + noise.
    @Test fun aiIndexDeletedFoldsSpellingAndNoise() {
        val entry = AiIndexEntry(
            name = "ميري زندگي هے تو (Official)",
            artist = "کوئي گلوکار",
            source = "x",
            category = ContentCategory.NAAT,
            score = 1,
            date = "",
        )
        val deleted = setOf(
            AiIndexEntry.keyOf(
                "میری زندگی ہے تو", "کوئی گلوکار",
                ContentCategory.NAAT,
            ),
        )
        assertTrue(AiIndexPolicy.isDeleted(entry, deleted))
        // Previous-format tombstone still blocks.
        val previous = setOf(
            AiIndexEntry.previousKeyOf(
                entry.name, entry.artist, entry.category,
            ),
        )
        assertTrue(AiIndexPolicy.isDeleted(entry, previous))
        // Other category never matches.
        val other = entry.copy(category = ContentCategory.SONGS)
        assertFalse(AiIndexPolicy.isDeleted(other, deleted))
    }

    // Core 3: source guard — sweep needs a live job.
    @Test fun cancelSweepNeedsActiveJob() {
        val root = File(
            "src/main/java/com/offerpk/musicdownloader/download",
        )
        for (name in listOf(
            "DownloadEngine.kt",
            "FacebookVideoEngine.kt",
            "TikTokAudioEngine.kt",
        )) {
            val text = File(root, name).readText()
            assertTrue(name, text.contains("isActive == true"))
        }
    }

    // Core 4: exact bytes + unreadable archive = keep.
    @Test fun exactBytesUnreadableArchiveUnverifiable() {
        val sha = "a".repeat(64)
        val verdict = UpdateLogic.apkVerdict(
            archivePackage = null,
            archiveVersionCode = null,
            expectedPackage = "com.offerpk.musicdownloader",
            installedVersionCode = 217,
            signerMatches = null,
            expectedSizeBytes = 100L,
            actualSizeBytes = 100L,
            expectedSha256 = sha,
            actualSha256 = sha,
            expectedVersionCode = 218,
        )
        assertTrue(
            verdict is UpdateLogic.ApkVerdict.Unverifiable,
        )
        val bad = UpdateLogic.apkVerdict(
            archivePackage = null,
            archiveVersionCode = null,
            expectedPackage = "com.offerpk.musicdownloader",
            installedVersionCode = 217,
            signerMatches = null,
            expectedSizeBytes = 100L,
            actualSizeBytes = 99L,
            expectedSha256 = sha,
            actualSha256 = "b".repeat(64),
            expectedVersionCode = 218,
        )
        assertTrue(bad is UpdateLogic.ApkVerdict.Bad)
    }

    // Core 5: unknown explicit category fails closed.
    @Test fun pendingUnknownCategoryFailsClosed() {
        assertTrue(
            DownloadQueueUx.decodePending(
                "youtube|FUTURE_CAT|https://youtu.be/x",
            ).isEmpty(),
        )
        assertTrue(
            DownloadQueueUx.decodePending(
                "v2|youtube|FUTURE_CAT|opt|https://youtu.be/x",
            ).isEmpty(),
        )
        // Known and legacy lines still restore.
        assertEquals(
            ContentCategory.NAAT,
            DownloadQueueUx.decodePending(
                "youtube|NAAT|https://youtu.be/x",
            ).single().category,
        )
        assertEquals(
            1,
            DownloadQueueUx.decodePending(
                "youtube|https://youtu.be/x|extra",
            ).size,
        )
        // Line-breaking url never persists as two jobs.
        val encoded = DownloadQueueUx.encodePending(
            listOf(
                DownloadQueueUx.PendingJob(
                    "youtube", "https://x/\nbad",
                    ContentCategory.SONGS,
                ),
            ),
        )
        assertEquals("", encoded)
    }

    // Core 6: Retry-After units/date/max/overflow.
    @Test fun retryAfterUnitsDateAndMax() {
        assertEquals(
            120L,
            AntiBlockPolicy.parseRetryAfterSec(
                "retry after 2 minutes",
            ),
        )
        assertEquals(
            300L,
            AntiBlockPolicy.parseRetryAfterSec(
                "Retry-After: 30; retry after 5 minutes",
            ),
        )
        val now = java.text.SimpleDateFormat(
            "EEE, dd MMM yyyy HH:mm:ss zzz",
            java.util.Locale.US,
        ).apply {
            timeZone = java.util.TimeZone.getTimeZone("GMT")
        }.parse("Wed, 01 Jan 2025 00:00:00 GMT")!!.time
        assertEquals(
            120L,
            AntiBlockPolicy.parseRetryAfterSec(
                "Retry-After: Wed, 01 Jan 2025 00:02:00 GMT",
                nowMs = now,
            ),
        )
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 1,
                retryAfterSec = Long.MAX_VALUE / 2,
            ),
        )
        assertEquals(
            86_400_000L,
            UpdateDownloadPolicy.parseRetryAfterMs(
                "999999999999", 0L,
            ),
        )
        assertTrue(
            UpdateDownloadPolicy.retryAfterTooLong(
                UpdateDownloadPolicy.parseRetryAfterMs(
                    "999999999999", 0L,
                ),
            ),
        )
    }

    // Core 7: probe never touches an existing file.
    @Test fun writeProbePreservesExistingFile() {
        val dir = java.nio.file.Files.createTempDirectory(
            "probe-test",
        ).toFile()
        try {
            val existing = File(dir, ".write-probe")
            existing.writeText("keep me")
            assertTrue(SaveFolderPolicy.isWritableDir(dir))
            assertEquals("keep me", existing.readText())
            assertEquals(
                listOf(".write-probe"),
                dir.listFiles()!!.map { it.name },
            )
        } finally {
            dir.deleteRecursively()
        }
    }

    // Core 8: reconcile merge keeps mid-pass records.
    @Test fun pendingPublishMergeKeepsNewEntries() {
        fun entry(path: String) = PendingPublish.Entry(
            path, false, "Songs", "youtube", 1L,
        )
        val merged = PendingPublish.mergeAfterReconcile(
            current = listOf(entry("/a"), entry("/new")),
            clearedPaths = setOf("/a"),
            failed = listOf(entry("/b")),
        )
        assertEquals(
            setOf("/new", "/b"),
            merged.map { it.privatePath }.toSet(),
        )
    }

    // Core 9: SKIP and per-category mutes survive caps.
    @Test fun negativeMemorySurvivesCaps() {
        val feedback = listOf(
            PodcastFeedback(
                "skip1", "Skip Episode", "C",
                PodcastFeedbackAction.SKIP, 1L,
            ),
        ) + (1..50).map {
            PodcastFeedback(
                "listen$it", "Listen Episode $it", "C",
                PodcastFeedbackAction.LISTEN, 1L + it,
            )
        }
        val kept = PodcastAiPolicy.retainFeedback(feedback, 10)
        assertTrue(kept.any { it.id == "skip1" })
        assertEquals(10, kept.size)

        val muted = (1..10).map {
            AiMutedSource(
                "song$it", 3, atMs = it.toLong(),
                category = ContentCategory.SONGS,
            )
        } + AiMutedSource(
            "naat-old", 3, atMs = 1L,
            category = ContentCategory.NAAT,
        )
        val keptMuted = AiGeminiIdeasPolicy.retainMuted(muted, 4)
        // v4.26: naat canonicalises to نعت in source keys.
        assertTrue(
            keptMuted.any { it.sourceKey == "نعت old" },
        )
    }

    // Core 10 + Enh 1: ur-orig attempt, plain ur never.
    @Test fun urduOriginalAutoCaptionsAttempt() {
        val attempts = PodcastUrduPolicy.CAPTION_ATTEMPTS
        val urOrig = attempts.first {
            it.subLangs == "ur-orig"
        }
        assertTrue(urOrig.alreadyUrdu)
        assertFalse(urOrig.manual)
        assertTrue(
            attempts.none {
                !it.manual && it.subLangs == "ur"
            },
        )
        assertEquals(
            "captions.ur-orig.vtt",
            PodcastUrduPolicy.chooseCaptionFileName(
                listOf(
                    "captions.ur.vtt",
                    "captions.ur-orig.vtt",
                ),
                urOrig,
            ),
        )
        // Attempt folder cleanup is wired (source guard).
        val fetcher = File(
            "src/main/java/com/offerpk/musicdownloader/" +
                "podcast/PodcastCaptionFetcher.kt",
        ).readText()
        assertTrue(fetcher.contains("deleteRecursively()"))
        assertTrue(fetcher.contains("writeMarkerAtomic"))
        assertTrue(fetcher.contains("client-\$clientIndex"))
    }

    // Enh 2: Urdu-script aap-form voice commands parse.
    @Test fun voiceScriptAapFormsParse() {
        assertEquals(
            VoiceParseResult.Command(VoiceCommand.Play),
            VoiceCommandParser.parse("چلائیں"),
        )
        assertEquals(
            VoiceParseResult.Command(VoiceCommand.Pause),
            VoiceCommandParser.parse("روکیں"),
        )
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.FavouriteCurrent,
            ),
            VoiceCommandParser.parse("پسندیدہ کریں"),
        )
        assertEquals(
            VoiceParseResult.Command(
                VoiceCommand.OpenSection(ContentCategory.NAAT),
            ),
            VoiceCommandParser.parse("نعت کھولیں"),
        )
    }

    // Enh 3/5: roles, live empty, seek actions wired.
    @Test fun talkBackResidualsWired() {
        val ui = File(
            "src/main/java/com/offerpk/musicdownloader/ui",
        )
        val components = File(ui, "Components.kt").readText()
        assertTrue(
            components.split("role = Role.Button").size >= 5,
        )
        val library = File(ui, "LibraryScreen.kt").readText()
        // v4.35: Smart/Libraries search added a fourth
        // live empty-state announcement.
        assertEquals(
            4,
            library.split("live = true").size - 1,
        )
        for (name in listOf(
            "NowPlayingScreen.kt", "PreviewScreen.kt",
        )) {
            val text = File(ui, name).readText()
            assertTrue(name, text.contains("seekBackLabel"))
            assertTrue(
                name,
                text.contains("SeekSkipPolicy.back"),
            )
        }
    }

    // Enh 4: play-all label tells the shuffle truth.
    @Test fun playAllLabelShuffleTruth() {
        assertEquals(
            R.string.library_play_all,
            playAllLabelRes(false),
        )
        assertEquals(
            R.string.library_play_all_shuffle,
            playAllLabelRes(true),
        )
    }
}
