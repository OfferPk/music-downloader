package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiOnlyGateTest {

    @Test
    fun holdsOnMeteredWhenWifiOnlyOn() {
        assertTrue(
            WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = true,
                metered = true,
                ignoreGate = false,
            ),
        )
    }

    @Test
    fun startsOnUnmeteredWifi() {
        assertFalse(
            WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = true,
                metered = false,
                ignoreGate = false,
            ),
        )
    }

    @Test
    fun startsWhenWifiOnlyOff() {
        assertFalse(
            WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = false,
                metered = true,
                ignoreGate = false,
            ),
        )
    }

    @Test
    fun downloadNowAnywayBeatsGate() {
        assertFalse(
            WifiOnlyGate.shouldHold(
                wifiOnlyEnabled = true,
                metered = true,
                ignoreGate = true,
            ),
        )
    }

    @Test
    fun sharedAudioRoutingByUrl() {
        assertTrue(
            WifiOnlyGate.isSharedAudioUrl(
                "https://www.instagram.com/reel/abc/",
            ),
        )
        assertTrue(
            WifiOnlyGate.isSharedAudioUrl(
                "https://example.com/song.mp3",
            ),
        )
        assertFalse(
            WifiOnlyGate.isSharedAudioUrl(
                "https://www.youtube.com/watch?v=abc",
            ),
        )
        assertFalse(
            WifiOnlyGate.isSharedAudioUrl(
                "https://youtu.be/abc",
            ),
        )
    }

    @Test
    fun sharedSourceLabelKeepsLibraryPrefix() {
        assertEquals(
            "Instagram",
            WifiOnlyGate.sharedSourceLabel(
                "https://www.instagram.com/reel/abc/",
            ),
        )
        assertEquals(
            "Web link",
            WifiOnlyGate.sharedSourceLabel(
                "https://example.com/song.mp3",
            ),
        )
    }
}
