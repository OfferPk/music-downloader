package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.playback.AudioFxPolicy
import com.offerpk.musicdownloader.playback.EqOutputRoute
import com.offerpk.musicdownloader.playback.Surround8dPolicy
import java.io.File
import kotlin.math.PI
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.54 audio hotfix (Chief bug 2026-12-31): gana khud slow,
 * volume khud up/down, awaz kabhi left kabhi right. Wajah
 * saved 8D auto-pan + speed chip ka 2x -> 0.5x wrap tha,
 * dono Now Playing par sath chips, dono persisted.
 */
class AudioHotfixV454Test {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $path")
    }

    private fun mainSource(rel: String): String = source(
        "src/main/java/com/offerpk/musicdownloader/$rel",
    )

    @Test
    fun speedChipNeverWrapsIntoSlow() {
        assertEquals(1.25f, AudioFxPolicy.nextMusicSpeed(1f))
        assertEquals(1.5f, AudioFxPolicy.nextMusicSpeed(1.25f))
        assertEquals(2f, AudioFxPolicy.nextMusicSpeed(1.5f))
        // The bug: 2x used to wrap to 0.5x.
        assertEquals(1f, AudioFxPolicy.nextMusicSpeed(2f))
        // A saved slow speed escapes to 1x on the next tap.
        assertEquals(1f, AudioFxPolicy.nextMusicSpeed(0.5f))
        assertEquals(1f, AudioFxPolicy.nextMusicSpeed(0.75f))
        assertEquals(
            1.25f,
            AudioFxPolicy.nextMusicSpeed(Float.NaN),
        )
        // Deliberate slow speeds still exist for Equalizer.
        assertTrue(AudioFxPolicy.MUSIC_SPEEDS.contains(0.5f))
        assertTrue(AudioFxPolicy.MUSIC_SPEEDS.contains(0.75f))
    }

    @Test
    fun speakerPanDepthIsGentlerThanHeadphones() {
        assertEquals(
            0.35f,
            Surround8dPolicy.panDepth(EqOutputRoute.SPEAKER),
        )
        assertEquals(
            0.65f,
            Surround8dPolicy.panDepth(
                EqOutputRoute.BLUETOOTH_CAR,
            ),
        )
        assertEquals(
            Surround8dPolicy.PAN_DEPTH,
            Surround8dPolicy.panDepth(EqOutputRoute.WIRED),
        )
        // At the orbit extreme the speaker swing is far
        // smaller than the headphone swing.
        val speaker = Surround8dPolicy.panGains(
            PI / 2,
            Surround8dPolicy.panDepth(EqOutputRoute.SPEAKER),
        )
        val wired = Surround8dPolicy.panGains(
            PI / 2,
            Surround8dPolicy.panDepth(EqOutputRoute.WIRED),
        )
        // Phase +pi/2 is the right extreme: gentler depth
        // keeps more left and pushes less right.
        assertTrue(speaker.first > wired.first)
        assertTrue(speaker.second < wired.second)
        // Centre stays unity at any depth.
        val centre = Surround8dPolicy.panGains(0.0, 0.35f)
        assertEquals(1f, centre.first, 0.001f)
        assertEquals(1f, centre.second, 0.001f)
        // Corrupt depth falls back to the policy depth.
        val corrupt = Surround8dPolicy.panGains(
            PI / 2, Float.NaN,
        )
        assertEquals(wired.first, corrupt.first, 0.001f)
    }

    @Test
    fun originalSoundResetChipIsWired() {
        val nowPlaying = mainSource("ui/NowPlayingScreen.kt")
        assertTrue(
            nowPlaying.contains("onResetOriginalSound"),
        )
        assertTrue(
            nowPlaying.contains(
                "surround8dEnabled || categorySpeed != 1f",
            ),
        )
        assertTrue(
            nowPlaying.contains("audio_original_reset"),
        )
        val main = mainSource("MainActivity.kt")
        assertTrue(main.contains("onResetOriginalSound = {"))
        assertTrue(
            main.contains("playerViewModel.setSurround8d(false)"),
        )
        assertTrue(main.contains("playerViewModel.setSpeed(1f)"))
        val en = source("src/main/res/values/strings.xml")
        val ur = source("src/main/res/values-ur/strings.xml")
        assertTrue(en.contains("audio_original_reset"))
        assertTrue(ur.contains("audio_original_reset"))
        // The 8D-on note now says plainly that the sound
        // moves left and right by itself, both languages.
        assertTrue(en.contains("move left and right"))
        assertTrue(ur.contains("بائیں دائیں گھومے گی"))
    }

    @Test
    fun volumeNeverStepsByItself() {
        val service = mainSource("playback/PlaybackService.kt")
        // Collector gain glides slowly mid-song.
        assertTrue(
            service.contains(
                "applyLoudnessGainForCurrent(slowGlide = true)",
            ),
        )
        val gain = mainSource(
            "playback/LoudnessGainAudioProcessor.kt",
        )
        assertTrue(gain.contains("SLOW_RAMP_SECONDS"))
        assertTrue(gain.contains("slowGlide"))
        // Factory forwards both sink flags.
        assertTrue(gain.contains("setEnableFloatOutput"))
        assertTrue(
            gain.contains("setEnableAudioTrackPlaybackParams"),
        )
        // Route debounce + SCO is not a music route.
        assertTrue(service.contains("ROUTE_DEBOUNCE_MS"))
        assertTrue(service.contains("routeRefreshJob"))
        assertFalse(
            service.contains(
                "AudioDeviceInfo.TYPE_BLUETOOTH_SCO,",
            ),
        )
        // Speed lookup failure lands on neutral 1x.
        assertTrue(
            service.contains("player.setPlaybackSpeed(1f)"),
        )
        // 8D processor declines >8 channels untouched.
        val surround = mainSource(
            "playback/Surround8dAudioProcessor.kt",
        )
        assertTrue(surround.contains("MAX_CHANNELS"))
        assertTrue(
            surround.contains(
                "inputAudioFormat.channelCount > MAX_CHANNELS",
            ),
        )
    }
}
