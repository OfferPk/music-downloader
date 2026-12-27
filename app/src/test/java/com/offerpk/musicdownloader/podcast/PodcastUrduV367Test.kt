package com.offerpk.musicdownloader.podcast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import com.offerpk.musicdownloader.data.BackupData
import com.offerpk.musicdownloader.data.BackupFormat
import com.offerpk.musicdownloader.data.BackupSettings
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Podcast Urdu (v3.67 Hissa 5): caption parsing, rolling dedupe,
 * sentence timing, track choice and sync/fallback policy.
 */
class PodcastUrduV367Test {

    private val manualVtt = """
        WEBVTT

        00:00:01.000 --> 00:00:04.000
        Welcome to the show. Today we talk

        00:00:04.000 --> 00:00:07.500
        about building a small business.

        00:00:08.000 --> 00:00:10.000
        [Music]

        00:00:10.500 --> 00:00:13.000
        Let us begin!
    """.trimIndent()

    @Test
    fun manualCaptionsParseAndJoinSentences() {
        val sentences = PodcastCaptions.sentencesFrom(manualVtt)
        assertEquals(3, sentences.size)
        assertEquals("Welcome to the show.", sentences[0].text)
        assertEquals(
            "Today we talk about building a small business.",
            sentences[1].text,
        )
        assertEquals("Let us begin!", sentences[2].text)
        // [Music] is not speech and never becomes a sentence.
        assertTrue(sentences.none { "Music" in it.text })
        // Times are ordered and never overlap.
        assertTrue(sentences[0].startMs < sentences[1].startMs)
        assertTrue(sentences[0].endMs <= sentences[1].startMs)
        assertEquals(10_500L, sentences[2].startMs)
    }

    @Test
    fun rollingAutoCaptionsDedupeWords() {
        // YouTube auto style: each cue repeats the tail.
        val rolling = """
            WEBVTT

            00:00:00.000 --> 00:00:02.000
            hello and welcome

            00:00:02.000 --> 00:00:04.000
            hello and welcome to the podcast

            00:00:04.000 --> 00:00:06.000
            welcome to the podcast today we discuss

            00:00:06.000 --> 00:00:08.000
            today we discuss money and time.
        """.trimIndent()
        val sentences = PodcastCaptions.sentencesFrom(rolling)
        assertEquals(1, sentences.size)
        assertEquals(
            "hello and welcome to the podcast today we " +
                "discuss money and time.",
            sentences[0].text,
        )
        assertEquals(0L, sentences[0].startMs)
        assertTrue(sentences[0].endMs in 6_000L..8_000L)
    }

    @Test
    fun pureRepeatCueAddsNothing() {
        val vtt = """
            WEBVTT

            00:00:00.000 --> 00:00:02.000
            same words here.

            00:00:02.000 --> 00:00:04.000
            same words here.
        """.trimIndent()
        val sentences = PodcastCaptions.sentencesFrom(vtt)
        assertEquals(1, sentences.size)
        assertEquals("same words here.", sentences[0].text)
    }

    @Test
    fun longSilenceAndLongRunSplitSentences() {
        val gap = """
            WEBVTT

            00:00:00.000 --> 00:00:02.000
            first part without stop

            00:00:09.000 --> 00:00:11.000
            second part after silence.
        """.trimIndent()
        assertEquals(2, PodcastCaptions.sentencesFrom(gap).size)

        val longWords = (1..40).joinToString(" ") { "word$it" }
        val longVtt = "WEBVTT\n\n00:00:00.000 --> 00:00:20.000\n" +
            longWords + "\n"
        val sentences = PodcastCaptions.sentencesFrom(longVtt)
        assertTrue(sentences.size >= 2)
        assertTrue(
            sentences.all {
                it.text.split(' ').size <=
                    PodcastCaptions.MAX_SENTENCE_WORDS
            },
        )
    }

    @Test
    fun srtAndTaggedCuesParse() {
        val srt = """
            1
            00:00:01,000 --> 00:00:03,000
            <c>Hello</c> &amp; welcome.

            2
            00:00:03,500 --> 00:00:05,000
            Second line here.
        """.trimIndent()
        val sentences = PodcastCaptions.sentencesFrom(srt)
        assertEquals(2, sentences.size)
        assertEquals("Hello & welcome.", sentences[0].text)
    }

    @Test
    fun emptyAndBrokenCaptionsGiveNoSentences() {
        assertTrue(PodcastCaptions.sentencesFrom("").isEmpty())
        assertTrue(
            PodcastCaptions.sentencesFrom("WEBVTT\n\nno cues").isEmpty(),
        )
    }

    @Test
    fun captionAttemptsManualFirstNeverAutoTranslated() {
        val attempts = PodcastUrduPolicy.CAPTION_ATTEMPTS
        // Manual Urdu, original Urdu auto (v4.16: before
        // manual English), manual English, English auto.
        assertTrue(attempts[0].manual && attempts[0].alreadyUrdu)
        assertFalse(attempts[1].manual)
        assertEquals("ur-orig", attempts[1].subLangs)
        assertTrue(attempts[1].alreadyUrdu)
        assertTrue(attempts[2].manual && !attempts[2].alreadyUrdu)
        assertFalse(attempts[3].manual)
        // Auto attempts ask only for original-language
        // tracks, never YouTube's auto-translated Urdu
        // (plain "ur" auto).
        assertTrue("en-orig" in attempts[3].subLangs)
        assertTrue(
            attempts.none {
                !it.manual && it.subLangs == "ur"
            },
        )
        // Every attempt is skip-download with exactly one flag kind.
        attempts.forEach { attempt ->
            val args = PodcastUrduPolicy.captionArgs(attempt, "out")
            assertTrue(args.any { it.first == "--skip-download" })
            assertEquals(
                1,
                args.count {
                    it.first == "--write-subs" ||
                        it.first == "--write-auto-subs"
                },
            )
            assertTrue(
                args.any {
                    it.first == "--sub-langs" &&
                        it.second == attempt.subLangs
                },
            )
        }
    }

    @Test
    fun modelDownloadsOnlyOnPressAndWifi() {
        assertTrue(
            PodcastUrduPolicy.mayDownloadModel(
                userPressedDownload = true,
                unmeteredConnection = true,
            ),
        )
        assertFalse(
            PodcastUrduPolicy.mayDownloadModel(
                userPressedDownload = true,
                unmeteredConnection = false,
            ),
        )
        assertFalse(
            PodcastUrduPolicy.mayDownloadModel(
                userPressedDownload = false,
                unmeteredConnection = true,
            ),
        )
    }

    private val syncSentences = listOf(
        CaptionSentence(0L, 4_000L, "One."),
        CaptionSentence(4_000L, 9_000L, "Two."),
        CaptionSentence(9_000L, 15_000L, "Three."),
    )

    @Test
    fun sentenceIndexFollowsClock() {
        assertEquals(
            -1,
            PodcastUrduPolicy.sentenceIndexAt(syncSentences, -5L),
        )
        assertEquals(
            0,
            PodcastUrduPolicy.sentenceIndexAt(syncSentences, 0L),
        )
        assertEquals(
            1,
            PodcastUrduPolicy.sentenceIndexAt(syncSentences, 4_500L),
        )
        assertEquals(
            2,
            PodcastUrduPolicy.sentenceIndexAt(syncSentences, 60_000L),
        )
        assertEquals(
            -1,
            PodcastUrduPolicy.sentenceIndexAt(emptyList(), 0L),
        )
    }

    @Test
    fun shouldSpeakOnlyInsideWindowWhilePlaying() {
        // Inside window, playing, not already speaking: speak.
        assertTrue(
            PodcastUrduPolicy.shouldSpeak(
                syncSentences, 1, 4_100L,
                isPlaying = true, speakingIndex = -1,
            ),
        )
        // Paused: never speak.
        assertFalse(
            PodcastUrduPolicy.shouldSpeak(
                syncSentences, 1, 4_100L,
                isPlaying = false, speakingIndex = -1,
            ),
        )
        // Already speaking this sentence: do not restart it.
        assertFalse(
            PodcastUrduPolicy.shouldSpeak(
                syncSentences, 1, 4_100L,
                isPlaying = true, speakingIndex = 1,
            ),
        )
        // Window fully passed: skip, never read late.
        assertFalse(
            PodcastUrduPolicy.shouldSpeak(
                syncSentences, 0, 9_500L,
                isPlaying = true, speakingIndex = -1,
            ),
        )
    }

    @Test
    fun seekJumpDetectionRespectsSpeed() {
        // Normal 1s of playback at 1x: not a seek.
        assertFalse(
            PodcastUrduPolicy.isSeekJump(10_000L, 11_000L, 1_000L, 1f),
        )
        // Normal 1s at 2x: still not a seek.
        assertFalse(
            PodcastUrduPolicy.isSeekJump(10_000L, 12_000L, 1_000L, 2f),
        )
        // +30s jump button: a seek.
        assertTrue(
            PodcastUrduPolicy.isSeekJump(10_000L, 40_000L, 1_000L, 1f),
        )
        // First tick has no baseline.
        assertFalse(
            PodcastUrduPolicy.isSeekJump(-1L, 40_000L, 1_000L, 1f),
        )
    }

    @Test
    fun speechRateFollowsSpeedAndFitsWindow() {
        val short = CaptionSentence(0L, 2_000L, "Hi.")
        val longUrdu = "یہ ایک بہت لمبا جملہ ہے جو وقت میں پورا ہونا چاہیے"
        val rateSlow = PodcastUrduPolicy.speechRate(short, "ہاں", 1f)
        val rateFast =
            PodcastUrduPolicy.speechRate(short, longUrdu, 1f)
        assertTrue(rateFast > rateSlow)
        // Speed choice carries through, clamped to intelligible.
        val rate2x = PodcastUrduPolicy.speechRate(short, "ہاں", 2f)
        assertTrue(rate2x > rateSlow)
        assertTrue(rate2x <= 2.2f)
        assertTrue(rateSlow >= 0.6f)
    }

    @Test
    fun originalVolumeDuckedOnlyWhenUrduTrulySpeaks() {
        assertEquals(
            0f,
            PodcastUrduPolicy.originalVolumeFor(
                PodcastLanguage.URDU,
                PodcastOriginalVolume.MUTED,
                PodcastUrduPolicy.Fallback.NONE,
            ),
            0.001f,
        )
        assertEquals(
            0.12f,
            PodcastUrduPolicy.originalVolumeFor(
                PodcastLanguage.URDU,
                PodcastOriginalVolume.LOW,
                PodcastUrduPolicy.Fallback.NONE,
            ),
            0.001f,
        )
        // Every fallback restores the original voice in full.
        PodcastUrduPolicy.Fallback.entries
            .filter { it != PodcastUrduPolicy.Fallback.NONE }
            .forEach { fallback ->
                assertEquals(
                    1f,
                    PodcastUrduPolicy.originalVolumeFor(
                        PodcastLanguage.URDU,
                        PodcastOriginalVolume.MUTED,
                        fallback,
                    ),
                    0.001f,
                )
            }
        assertEquals(
            1f,
            PodcastUrduPolicy.originalVolumeFor(
                PodcastLanguage.ORIGINAL,
                PodcastOriginalVolume.MUTED,
                PodcastUrduPolicy.Fallback.NONE,
            ),
            0.001f,
        )
    }

    @Test
    fun storedChoicesRoundTripAndDefaultSafely() {
        assertEquals(
            PodcastLanguage.URDU,
            PodcastLanguage.fromStored("urdu"),
        )
        assertEquals(
            PodcastLanguage.ORIGINAL,
            PodcastLanguage.fromStored(null),
        )
        assertEquals(
            PodcastLanguage.ORIGINAL,
            PodcastLanguage.fromStored("bogus"),
        )
        assertEquals(
            PodcastOriginalVolume.LOW,
            PodcastOriginalVolume.fromStored("low"),
        )
        assertEquals(
            PodcastOriginalVolume.MUTED,
            PodcastOriginalVolume.fromStored(null),
        )
    }

    @Test
    fun urduScriptDetection() {
        assertTrue(
            PodcastUrduController.containsUrduScript("یہ اردو ہے"),
        )
        assertFalse(
            PodcastUrduController.containsUrduScript("This is English"),
        )
    }

    @Test
    fun podcastLanguageChoiceSurvivesBackupRoundTrip() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1L,
            songs = emptyList(),
            libraries = emptyList(),
            settings = BackupSettings(
                podcastLanguage = "urdu",
                podcastUrduOriginalVolume = "low",
            ),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        assertEquals("urdu", parsed.settings?.podcastLanguage)
        assertEquals(
            "low",
            parsed.settings?.podcastUrduOriginalVolume,
        )
    }

    @Test
    fun oldBackupWithoutPodcastLanguageLeavesChoiceAlone() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1L,
            songs = emptyList(),
            libraries = emptyList(),
            settings = BackupSettings(),
        )
        val parsed = BackupFormat.parse(BackupFormat.toJson(data))
        // Absent = null = restore must not touch the phone choice.
        assertNull(parsed.settings?.podcastLanguage)
        assertNull(parsed.settings?.podcastUrduOriginalVolume)
        // A hand-edited bogus value is dropped, never applied.
        val bogus = BackupFormat.parseSettings(
            org.json.JSONObject(
                """{"podcastLanguage":"xx","podcastUrduOriginalVolume":"loud"}""",
            ),
        )
        assertNull(bogus.podcastLanguage)
        assertNull(bogus.podcastUrduOriginalVolume)
    }
}
