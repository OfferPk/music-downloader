package com.offerpk.musicdownloader.ui

import com.offerpk.musicdownloader.download.PodcastEpisode
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.62 slice C: podcast sleep 15/30/45/60 + qist
 * khatam fade, driving bare Play/Pause -15 +30 Agli,
 * local position mehfooz. Duplicate audit: general
 * sleep and podcast jumps already shipped; the gaps
 * were no sleep controls on the Podcast tab, no fade
 * for a stream end-of-episode, jump landing points
 * not saved at once, and no driving row. Categories
 * never mix, nothing deleted, history/position never
 * leave the phone.
 */
class PodcastSleepDrivingV462SliceCTest {

    private fun episode(id: String, played: Boolean = false) =
        PodcastEpisode(
            id = id,
            url = "https://www.youtube.com/watch?v=$id",
            title = "Episode $id",
            played = played,
        )

    @Test
    fun sleepChoicesAreExactly15_30_45_60() {
        assertEquals(
            listOf(15, 30, 45, 60),
            PodcastSleepDrivingPolicy.SLEEP_MINUTES,
        )
        assertEquals(
            -15_000L,
            PodcastSleepDrivingPolicy.DRIVING_BACK_MS,
        )
        assertEquals(
            30_000L,
            PodcastSleepDrivingPolicy.DRIVING_FORWARD_MS,
        )
    }

    @Test
    fun drivingRowFits360dpWithBareButtons() {
        // 360dp screen - screen/card padding = ~296dp.
        val widths = PodcastSleepDrivingPolicy
            .drivingWidths(296)
        assertEquals(296, widths.totalDp)
        assertTrue(widths.backDp >= 56)
        assertTrue(widths.forwardDp >= 56)
        assertTrue(widths.nextDp >= 64)
        assertTrue(widths.playPauseDp > widths.backDp)
        assertTrue(
            PodcastSleepDrivingPolicy
                .DRIVING_BUTTON_HEIGHT_DP >= 72,
        )
        // Narrower still never overflows.
        assertEquals(
            240,
            PodcastSleepDrivingPolicy.drivingWidths(240)
                .totalDp,
        )
    }

    @Test
    fun nextEpisodePrefersUnplayedAfterCurrent() {
        val episodes = listOf(
            episode("a"), episode("b", played = true),
            episode("c"), episode("d"),
        )
        assertEquals(
            "c",
            PodcastSleepDrivingPolicy
                .nextEpisode(episodes, "a")?.id,
        )
        // Only played ones after: next in order.
        assertEquals(
            "b",
            PodcastSleepDrivingPolicy.nextEpisode(
                listOf(
                    episode("a"),
                    episode("b", played = true),
                ),
                "a",
            )?.id,
        )
        // Last current: first unplayed elsewhere.
        assertEquals(
            "a",
            PodcastSleepDrivingPolicy
                .nextEpisode(episodes, "d")?.id,
        )
        // Nothing else: null disables Agli.
        assertNull(
            PodcastSleepDrivingPolicy.nextEpisode(
                listOf(episode("a")), "a",
            ),
        )
        assertNull(
            PodcastSleepDrivingPolicy
                .nextEpisode(emptyList(), "a"),
        )
        // Unknown current (pasted link): first unplayed.
        assertEquals(
            "c",
            PodcastSleepDrivingPolicy.nextEpisode(
                listOf(
                    episode("b", played = true),
                    episode("c"),
                ),
                "zzz",
            )?.id,
        )
    }

    @Test
    fun jumpTargetClampsInsideEpisode() {
        assertEquals(
            0L,
            PodcastSleepDrivingPolicy
                .jumpTargetMs(10_000L, -15_000L, 600_000L),
        )
        assertEquals(
            600_000L,
            PodcastSleepDrivingPolicy
                .jumpTargetMs(590_000L, 30_000L, 600_000L),
        )
        assertEquals(
            130_000L,
            PodcastSleepDrivingPolicy
                .jumpTargetMs(100_000L, 30_000L, 600_000L),
        )
        // Unknown duration: never negative.
        assertEquals(
            0L,
            PodcastSleepDrivingPolicy
                .jumpTargetMs(5_000L, -15_000L, 0L),
        )
    }

    @Test
    fun endOfEpisodeFadesThenPausesOnlyArmed() {
        val policy = PodcastSleepDrivingPolicy
        assertEquals(
            PodcastSleepDrivingPolicy.EndDecision.CONTINUE,
            policy.endOfEpisodeDecision(
                "a", "a",
                playbackEnded = false,
                seenPlaying = true,
            ),
        )
        assertEquals(
            PodcastSleepDrivingPolicy.EndDecision
                .PAUSE_AND_FINISH,
            policy.endOfEpisodeDecision(
                "a", "a",
                playbackEnded = true,
                seenPlaying = true,
            ),
        )
        // Agli replaced it: never pause the new episode.
        assertEquals(
            PodcastSleepDrivingPolicy.EndDecision
                .FINISH_WITHOUT_PAUSE,
            policy.endOfEpisodeDecision(
                "a", "b",
                playbackEnded = false,
                seenPlaying = true,
            ),
        )
        // Stopped: clear without pause.
        assertEquals(
            PodcastSleepDrivingPolicy.EndDecision
                .FINISH_WITHOUT_PAUSE,
            policy.endOfEpisodeDecision(
                "a", null,
                playbackEnded = false,
                seenPlaying = true,
            ),
        )
        // Ended before ever playing: no pause claim.
        assertEquals(
            PodcastSleepDrivingPolicy.EndDecision.CONTINUE,
            policy.endOfEpisodeDecision(
                "a", "a",
                playbackEnded = true,
                seenPlaying = false,
            ),
        )
        assertEquals(
            20_000L,
            policy.remainingMs(580_000L, 600_000L),
        )
        assertNull(policy.remainingMs(10_000L, 0L))
    }

    @Test
    fun wiringAndStringsEnUrParity() {
        fun read(path: String) = File(path).readText()
        val screen = read(
            "src/main/java/com/offerpk/musicdownloader" +
                "/ui/PodcastScreen.kt",
        )
        val vm = read(
            "src/main/java/com/offerpk/musicdownloader" +
                "/ui/PlayerViewModel.kt",
        )
        assertTrue(screen.contains("v462c_podcast_sleep"))
        assertTrue(screen.contains("v462c_driving_mode"))
        assertTrue(screen.contains("DRIVING_BACK_MS"))
        assertTrue(screen.contains("DRIVING_FORWARD_MS"))
        assertTrue(screen.contains("onNextEpisode"))
        // Jump + Agli persist position at once.
        assertTrue(screen.contains("persistPosition("))
        assertTrue(screen.contains("force = true"))
        // Stream end-of-episode fade wired in the VM.
        assertTrue(vm.contains("armedPodcastId"))
        assertTrue(vm.contains("endOfEpisodeDecision"))
        // No library/category mixing, no deletion.
        assertTrue(!screen.contains("deleteEpisode(it)"))
        val en = read("src/main/res/values/strings.xml")
        val ur = read("src/main/res/values-ur/strings.xml")
        listOf(
            "v462c_podcast_sleep",
            "v462c_sleep_end_episode",
            "v462c_sleep_off",
            "v462c_driving_mode",
            "v462c_next_episode",
            "v462c_no_next_episode",
        ).forEach { key ->
            assertTrue(key, en.contains("name=\"$key\""))
            assertTrue(key, ur.contains("name=\"$key\""))
        }
        assertTrue(ur.contains("اگلی"))
        assertTrue(ur.contains("قسط ختم ہونے پر"))
    }
}
