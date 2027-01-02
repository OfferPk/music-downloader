package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ui.PodcastVideoPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PodcastVideoV456Test {
    @Test fun watchLinkId() {
        assertEquals(
            "abc123XYZ_-",
            PodcastVideoPolicy.videoIdFromLink(
                "https://www.youtube.com/watch?v=abc123XYZ_-&t=90",
            ),
        )
    }
    @Test fun shortAndLiveLinks() {
        assertEquals(
            "abc123XYZ",
            PodcastVideoPolicy.videoIdFromLink(
                "https://youtu.be/abc123XYZ?si=x",
            ),
        )
        assertEquals(
            "live12345",
            PodcastVideoPolicy.videoIdFromLink(
                "https://www.youtube.com/live/live12345",
            ),
        )
    }
    @Test fun badLinkNull() {
        assertNull(
            PodcastVideoPolicy.videoIdFromLink(
                "https://example.com/watch?v=abc123XYZ",
            ),
        )
        assertNull(PodcastVideoPolicy.videoIdFromLink("hello world"))
        assertNull(PodcastVideoPolicy.videoIdFromLink(null))
    }
    @Test fun startSecondsForms() {
        assertEquals(90L, PodcastVideoPolicy.startSecondsFromLink(
            "https://youtu.be/abc123XYZ?t=90"))
        assertEquals(90L, PodcastVideoPolicy.startSecondsFromLink(
            "https://youtu.be/abc123XYZ?t=1m30s"))
        assertEquals(3723L, PodcastVideoPolicy.startSecondsFromLink(
            "https://youtu.be/abc123XYZ?t=1h2m3s"))
        assertEquals(0L, PodcastVideoPolicy.startSecondsFromLink(
            "https://youtu.be/abc123XYZ"))
    }
    @Test fun embedHtmlOfficialAndSafe() {
        val html = PodcastVideoPolicy.embedHtml("abc123XYZ", 45)
        assertTrue(html.contains("youtube.com/iframe_api"))
        assertTrue(html.contains("videoId:'abc123XYZ'"))
        assertTrue(html.contains("start:45"))
        assertEquals("", PodcastVideoPolicy.embedHtml(
            "bad id;evil", 0))
    }
    @Test fun speedSanitize() {
        assertEquals(1.25f, PodcastVideoPolicy.sanitizeSpeed(1.3f))
        assertEquals(1f, PodcastVideoPolicy.sanitizeSpeed(0.9f))
    }
}
