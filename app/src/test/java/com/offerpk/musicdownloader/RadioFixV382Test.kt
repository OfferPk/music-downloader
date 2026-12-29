package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.playback.radioMediaId
import com.offerpk.musicdownloader.ui.RadioListLogic
import com.offerpk.musicdownloader.ui.RadioPlaybackPolicy
import com.offerpk.musicdownloader.ui.RadioPlaybackUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RadioFixV382Test {

    private fun station(uuid: String, url: String, name: String) =
        RadioStation(
            uuid = uuid, name = name, country = "Pakistan",
            tags = "", language = "Urdu", streamUrl = url,
            favicon = null, bitrate = 64, codec = "MP3",
            votes = 0,
        )

    @Test fun blankUuidCityVariantsGetDistinctMediaIds() {
        val karachi = station("", "https://x.example/khi", "FM93 Karachi")
        val lahore = station("", "https://x.example/lhr", "FM93 Lahore")
        assertNotEquals(
            karachi.radioMediaId(),
            lahore.radioMediaId(),
        )
        assertFalse(
            RadioListLogic.isSameStation(karachi, lahore),
        )
        assertEquals(
            2,
            RadioListLogic.dedupe(listOf(karachi, lahore)).size,
        )
    }

    @Test fun playbackStateTruth() {
        assertEquals(
            RadioPlaybackUiState.NONE,
            RadioPlaybackPolicy.state(false, 2, false, false),
        )
        // v4.38 buffering truth: BUFFERING without
        // play intent is a paused station, not an
        // endless "Connecting…".
        assertEquals(
            RadioPlaybackUiState.PAUSED,
            RadioPlaybackPolicy.state(true, 2, false, false),
        )
        assertEquals(
            RadioPlaybackUiState.LOADING,
            RadioPlaybackPolicy.state(true, 2, true, false),
        )
        assertEquals(
            RadioPlaybackUiState.PLAYING,
            RadioPlaybackPolicy.state(true, 3, true, false),
        )
        assertEquals(
            RadioPlaybackUiState.FAILED,
            RadioPlaybackPolicy.state(true, 3, false, true),
        )
        assertEquals(
            RadioPlaybackUiState.FAILED,
            RadioPlaybackPolicy.state(true, 4, false, false),
        )
    }

    @Test fun cacheFreshWindow() {
        val now = 10_000_000L
        assertTrue(
            RadioPlaybackPolicy.cacheIsFresh(now - 60_000L, now),
        )
        assertFalse(
            RadioPlaybackPolicy.cacheIsFresh(
                now - RadioPlaybackPolicy.CACHE_FRESH_MS - 1L,
                now,
            ),
        )
        assertFalse(RadioPlaybackPolicy.cacheIsFresh(0L, now))
        assertFalse(
            RadioPlaybackPolicy.cacheIsFresh(now + 1L, now),
        )
    }

    @Test fun identityFallsBackToStreamUrl() {
        assertEquals(
            "https://x.example/a",
            RadioBrowser.identity(
                station("", "https://x.example/a", "A"),
            ),
        )
    }
}
