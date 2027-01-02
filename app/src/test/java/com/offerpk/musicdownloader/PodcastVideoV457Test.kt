package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.ui.PodcastVideoPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v4.57 slice A: Dekho progress, resume, seek, speed. */
class PodcastVideoV457Test {

    private fun episode(
        positionMs: Long = 0L,
        durationMs: Long = 3_600_000L,
        played: Boolean = false,
    ) = PodcastEpisode(
        id = "abc12345678",
        url = "https://www.youtube.com/watch?v=abc12345678",
        title = "Show",
        durationMs = durationMs,
        positionMs = positionMs,
        played = played,
    )

    private fun source(rel: String): String {
        val candidates = listOf(
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.first { it.isFile }.readText()
    }

    @Test fun progressThrottleFiveSeconds() {
        assertTrue(
            PodcastVideoPolicy.shouldEmitProgress(null, 600, 3600),
        )
        assertFalse(
            PodcastVideoPolicy.shouldEmitProgress(600, 604, 3600),
        )
        assertTrue(
            PodcastVideoPolicy.shouldEmitProgress(600, 605, 3600),
        )
        // Seek back far also saves.
        assertTrue(
            PodcastVideoPolicy.shouldEmitProgress(600, 100, 3600),
        )
    }

    @Test fun progressZeroTickNeverErasesResume() {
        assertFalse(
            PodcastVideoPolicy.shouldEmitProgress(null, 0, 3600),
        )
        assertFalse(
            PodcastVideoPolicy.shouldEmitProgress(600, 0, 3600),
        )
        // A forced flush (pause/close/seek) always emits.
        assertTrue(
            PodcastVideoPolicy.shouldEmitProgress(
                600, 603, 3600, force = true,
            ),
        )
    }

    @Test fun progressNearEndEmitsAtOnce() {
        assertTrue(
            PodcastVideoPolicy.shouldEmitProgress(3590, 3591, 3600),
        )
        assertTrue(PodcastVideoPolicy.isNearEnd(3591, 3600))
        assertFalse(PodcastVideoPolicy.isNearEnd(3500, 3600))
        assertFalse(PodcastVideoPolicy.isNearEnd(0, 3600))
        assertFalse(PodcastVideoPolicy.isNearEnd(100, 0))
    }

    @Test fun shortClipNotFinishedAtStart() {
        // 9s clip: margin is 1s, not the full 10s.
        assertFalse(PodcastVideoPolicy.isNearEnd(1, 9))
        assertTrue(PodcastVideoPolicy.isNearEnd(8, 9))
        assertFalse(PodcastEpisodePlanner.isFinished(1_000, 9_000))
        assertTrue(PodcastEpisodePlanner.isFinished(8_500, 9_000))
        // Long podcast keeps the exact old 10s margin.
        assertEquals(
            10_000L,
            PodcastEpisodePlanner.finishedMarginMs(3_600_000L),
        )
        assertFalse(
            PodcastEpisodePlanner.isFinished(3_589_000, 3_600_000),
        )
        assertTrue(
            PodcastEpisodePlanner.isFinished(3_591_000, 3_600_000),
        )
    }

    @Test fun plannerMarksPlayedNearEndFromVideo() {
        var episodes = listOf(episode(positionMs = 600_000))
        episodes = PodcastEpisodePlanner.updatePosition(
            episodes, "abc12345678",
            positionMs = 3_595_000, durationMs = 3_600_000,
        )
        assertTrue(episodes.single().played)
        assertEquals(0L, episodes.single().positionMs)
        // Watching again from the middle unplays it.
        episodes = PodcastEpisodePlanner.updatePosition(
            episodes, "abc12345678",
            positionMs = 300_000, durationMs = 3_600_000,
        )
        assertFalse(episodes.single().played)
        assertEquals(300_000L, episodes.single().positionMs)
    }

    @Test fun resolveStartExplicitLinkWins() {
        assertEquals(
            90L,
            PodcastVideoPolicy.resolveStartSeconds(
                explicitSec = 90,
                liveAudioMs = 600_000,
                episodeResumeMs = 500_000,
                savedResumeMs = 400_000,
            ),
        )
    }

    @Test fun resolveStartLiveAudioThenEpisodeThenSaved() {
        assertEquals(
            600L,
            PodcastVideoPolicy.resolveStartSeconds(
                null, 600_000, 500_000, 400_000,
            ),
        )
        assertEquals(
            500L,
            PodcastVideoPolicy.resolveStartSeconds(
                null, null, 500_000, 400_000,
            ),
        )
        // Pasted link with no episode row uses saved resume.
        assertEquals(
            400L,
            PodcastVideoPolicy.resolveStartSeconds(
                null, null, null, 400_000,
            ),
        )
        assertEquals(
            0L,
            PodcastVideoPolicy.resolveStartSeconds(
                null, null, null, null,
            ),
        )
    }

    @Test fun resolveStartPlayedEpisodeBeatsStaleSaved() {
        // Episode resume 0 (played) is authoritative: a
        // stale saved slot must not resurrect the place.
        assertEquals(
            0L,
            PodcastVideoPolicy.resolveStartSeconds(
                null, null, 0L, 400_000,
            ),
        )
    }

    @Test fun singleWriterGuards() {
        assertFalse(PodcastVideoPolicy.videoMayWrite(true))
        assertTrue(PodcastVideoPolicy.videoMayWrite(false))
        assertFalse(PodcastVideoPolicy.audioMayWrite(true))
        assertTrue(PodcastVideoPolicy.audioMayWrite(false))
    }

    @Test fun seekClamp() {
        assertEquals(
            0L, PodcastVideoPolicy.clampSeekSeconds(-30, 3600),
        )
        assertEquals(
            3600L,
            PodcastVideoPolicy.clampSeekSeconds(9999, 3600),
        )
        assertEquals(
            120L, PodcastVideoPolicy.clampSeekSeconds(120, 0),
        )
    }

    @Test fun speedInitSanitize() {
        assertEquals(1.5f, PodcastVideoPolicy.sanitizeSpeed(1.5f))
        assertEquals(1.25f, PodcastVideoPolicy.sanitizeSpeed(1.3f))
        assertEquals(1f, PodcastVideoPolicy.sanitizeSpeed(Float.NaN))
        assertEquals(
            1f,
            PodcastVideoPolicy.sanitizeSpeed(
                Float.POSITIVE_INFINITY,
            ),
        )
        assertEquals(2f, PodcastVideoPolicy.sanitizeSpeed(99f))
        assertEquals(0.75f, PodcastVideoPolicy.sanitizeSpeed(0.1f))
    }

    @Test fun embedHtmlCarriesSpeedAndSeekTo() {
        val html = PodcastVideoPolicy.embedHtml(
            "abc123XYZ", 45, 1.5f,
        )
        assertTrue(html.contains("start:45"))
        assertTrue(html.contains("setPlaybackRate(1.5)"))
        assertTrue(html.contains("cmdSeekTo"))
        // Corrupt speed snaps to 1x in the embed too.
        assertTrue(
            PodcastVideoPolicy.embedHtml(
                "abc123XYZ", 0, Float.NaN,
            ).contains("setPlaybackRate(1.0)"),
        )
    }

    @Test fun episodeDisplayProgressAndRemaining() {
        val ep = episode(positionMs = 900_000)
        assertEquals(
            0.25f,
            PodcastEpisodePlanner.progressFraction(ep)!!,
            0.001f,
        )
        assertEquals(
            25, PodcastEpisodePlanner.progressPercent(ep),
        )
        assertEquals(
            2_700_000L, PodcastEpisodePlanner.remainingMs(ep),
        )
    }

    @Test fun episodeDisplayUnknownDurationNoFakeNumbers() {
        val ep = episode(positionMs = 900_000, durationMs = 0)
        assertNull(PodcastEpisodePlanner.progressFraction(ep))
        assertNull(PodcastEpisodePlanner.progressPercent(ep))
        assertNull(PodcastEpisodePlanner.remainingMs(ep))
    }

    @Test fun episodeDisplayPlayedIsFullAndNothingLeft() {
        val ep = episode(positionMs = 0, played = true)
        assertEquals(
            1f,
            PodcastEpisodePlanner.progressFraction(ep)!!,
            0.001f,
        )
        assertEquals(
            100, PodcastEpisodePlanner.progressPercent(ep),
        )
        assertEquals(0L, PodcastEpisodePlanner.remainingMs(ep))
        // Position beyond duration clamps, never over 100%.
        val over = episode(positionMs = 9_999_000)
        assertEquals(
            100, PodcastEpisodePlanner.progressPercent(over),
        )
        assertEquals(0L, PodcastEpisodePlanner.remainingMs(over))
    }

    @Test fun wiringProgressResumeSeekRetry() {
        val video = source("ui/PodcastVideo.kt")
        val screen = source("ui/PodcastScreen.kt")
        // Throttled onProgress out of the card.
        assertTrue(video.contains("onProgress"))
        assertTrue(video.contains("shouldEmitProgress"))
        assertTrue(video.contains("SeekBarPolicy.thumbValue("))
        assertTrue(video.contains("sliderPosition"))
        assertTrue(video.contains("v457_video_retry"))
        assertTrue(video.contains("sanitizeSpeed(initialSpeed)"))
        // Into the existing episode store via ViewModel.
        assertTrue(screen.contains("saveVideoProgress"))
        assertTrue(
            screen.contains("viewModel.updateEpisodePosition("),
        )
        // Resume card Watch from there + pasted resume.
        assertTrue(
            screen.contains("v457_video_watch_from_there"),
        )
        assertTrue(screen.contains("resolveStartSeconds"))
        // Single writer both ways.
        assertTrue(screen.contains("audioMayWrite"))
        assertTrue(screen.contains("videoMayWrite"))
        // Episode card display only.
        assertTrue(screen.contains("progressFraction(episode)"))
        assertTrue(screen.contains("v457_episode_remaining"))
        assertTrue(screen.contains("LinearProgressIndicator"))
    }
}
