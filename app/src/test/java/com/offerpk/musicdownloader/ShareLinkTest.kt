package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.extractFacebookUrl
import com.offerpk.musicdownloader.download.extractTikTokUrl
import com.offerpk.musicdownloader.download.extractYouTubeUrl
import com.offerpk.musicdownloader.download.extractYouTubeVideoId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareLinkTest {

    @Test
    fun youtubeWatchShortShortsEmbedLive() {
        val id = "dQw4w9WgXcQ"
        assertEquals(id, extractYouTubeVideoId("https://www.youtube.com/watch?v=$id&t=10"))
        assertEquals(id, extractYouTubeVideoId("https://youtu.be/$id?si=abc"))
        assertEquals(id, extractYouTubeVideoId("https://www.youtube.com/shorts/$id"))
        assertEquals(id, extractYouTubeVideoId("https://www.youtube.com/embed/$id"))
        assertEquals(id, extractYouTubeVideoId("https://www.youtube.com/live/$id"))
        assertEquals(
            "https://www.youtube.com/watch?v=$id",
            extractYouTubeUrl("Song title\nhttps://youtu.be/$id."),
        )
        assertEquals(
            "https://www.youtube.com/watch?v=$id",
            extractYouTubeUrl("https://www.youtube.com/live/$id"),
        )
    }

    @Test
    fun youtubeNullCases() {
        assertNull(extractYouTubeVideoId("no link here"))
        assertNull(extractYouTubeUrl("https://example.com/watch?v=dQw4w9WgXcQ"))
        assertNull(extractYouTubeVideoId("https://www.youtube.com/feed/subscriptions"))
    }

    @Test
    fun facebookForms() {
        assertEquals(
            "https://www.facebook.com/watch/?v=123456",
            extractFacebookUrl("https://www.facebook.com/watch/?v=123456&ref=share"),
        )
        assertEquals(
            "https://www.facebook.com/reel/789",
            extractFacebookUrl("look https://m.facebook.com/reel/789,"),
        )
        assertEquals(
            "https://www.facebook.com/SomePage/videos/456",
            extractFacebookUrl("https://www.facebook.com/SomePage/videos/456/"),
        )
        assertEquals(
            "https://fb.watch/abcXYZ",
            extractFacebookUrl("https://fb.watch/abcXYZ/"),
        )
        assertNull(extractFacebookUrl("https://www.facebook.com/profile.php?id=1"))
    }

    @Test
    fun tiktokForms() {
        assertEquals(
            "https://www.tiktok.com/@user.name/video/7300000000000000000",
            extractTikTokUrl("https://www.tiktok.com/@user.name/video/7300000000000000000?lang=en"),
        )
        assertEquals(
            "https://vt.tiktok.com/ZSabc123",
            extractTikTokUrl("caption https://vt.tiktok.com/ZSabc123/"),
        )
        assertEquals(
            "https://vm.tiktok.com/ZMxyz789",
            extractTikTokUrl("https://vm.tiktok.com/ZMxyz789"),
        )
        assertNull(extractTikTokUrl("https://www.tiktok.com/@user.name"))
    }
}
