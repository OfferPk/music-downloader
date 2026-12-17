package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.ContentCategory
import com.offerpk.musicdownloader.download.ShareSource
import com.offerpk.musicdownloader.download.extractFacebookUrl
import com.offerpk.musicdownloader.download.extractFirstUrl
import com.offerpk.musicdownloader.download.extractInstagramUrl
import com.offerpk.musicdownloader.download.extractSharedDownload
import com.offerpk.musicdownloader.download.extractTikTokUrl
import com.offerpk.musicdownloader.download.extractYouTubeUrl
import com.offerpk.musicdownloader.download.extractYouTubeVideoId
import com.offerpk.musicdownloader.download.preselectedShareCategory
import com.offerpk.musicdownloader.download.shareTitleHint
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

    @Test
    fun instagramForms() {
        assertEquals(
            "https://www.instagram.com/reel/Cabc123_-X/",
            extractInstagramUrl(
                "Check this reel! https://www.instagram.com/reel/Cabc123_-X/?igsh=xyz",
            ),
        )
        assertEquals(
            "https://www.instagram.com/p/Cxyz789/",
            extractInstagramUrl("https://www.instagram.com/p/Cxyz789/?utm_source=share"),
        )
        assertEquals(
            "https://www.instagram.com/reel/Cabc123/",
            extractInstagramUrl("https://www.instagram.com/reels/Cabc123/"),
        )
        assertNull(extractInstagramUrl("https://www.instagram.com/some.user/"))
    }

    @Test
    fun messyShareStrings() {
        val tiktok = extractSharedDownload(
            "Punjabi song #music #fyp\nhttps://vt.tiktok.com/ZSabc123/\nShared via TikTok",
        )
        assertEquals(ShareSource.TIKTOK, tiktok?.source)
        assertEquals("https://vt.tiktok.com/ZSabc123", tiktok?.url)
        val youtube = extractSharedDownload(
            "Song Name - Artist (Official Video)\nhttps://youtu.be/dQw4w9WgXcQ?si=abc",
        )
        assertEquals(ShareSource.YOUTUBE, youtube?.source)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ", youtube?.url)
        val instagram = extractSharedDownload(
            "Watch this reel by @some.user\nhttps://www.instagram.com/reel/Cabc123/?igsh=MWxyz",
        )
        assertEquals(ShareSource.INSTAGRAM, instagram?.source)
        val web = extractSharedDownload("Some video page\nhttps://example.com/videos/123.")
        assertEquals(ShareSource.WEB, web?.source)
        assertEquals("https://example.com/videos/123", web?.url)
        val first = extractSharedDownload(
            "https://vt.tiktok.com/ZSabc123/ and https://youtu.be/dQw4w9WgXcQ",
        )
        assertEquals(ShareSource.TIKTOK, first?.source)
    }

    @Test
    fun shareCategoryPreselection() {
        // Caption keyword pre-selects Naat / Qawwali.
        assertEquals(
            ContentCategory.NAAT,
            extractSharedDownload(
                "Naat Sharif - Owais Raza Qadri\nhttps://youtu.be/dQw4w9WgXcQ",
            )?.let { preselectedShareCategory(it) },
        )
        assertEquals(
            ContentCategory.QAWWALI,
            extractSharedDownload(
                "Nusrat Fateh Ali Khan Qawwali\nhttps://vt.tiktok.com/ZSabc123/",
            )?.let { preselectedShareCategory(it) },
        )
        // Subject counts too (YouTube shares put the title there).
        assertEquals(
            ContentCategory.NAAT,
            extractSharedDownload(
                "https://youtu.be/dQw4w9WgXcQ",
                subject = "Beautiful Hamd 2024",
            )?.let { preselectedShareCategory(it) },
        )
        // Bare link and plain songs stay Songs.
        assertEquals(
            ContentCategory.SONGS,
            extractSharedDownload("https://youtu.be/dQw4w9WgXcQ")
                ?.let { preselectedShareCategory(it) },
        )
        assertEquals(
            ContentCategory.SONGS,
            extractSharedDownload(
                "Tum Hi Ho - Arijit Singh\nhttps://youtu.be/dQw4w9WgXcQ",
            )?.let { preselectedShareCategory(it) },
        )
        // A keyword inside the URL slug alone must not pre-select.
        assertEquals(
            ContentCategory.SONGS,
            extractSharedDownload("https://example.com/naat-sharif/video")
                ?.let { preselectedShareCategory(it) },
        )
        assertEquals(
            "Naat Sharif",
            shareTitleHint("Naat Sharif https://youtu.be/dQw4w9WgXcQ"),
        )
    }

    @Test
    fun malformedShareStrings() {
        assertNull(extractSharedDownload(""))
        assertNull(extractSharedDownload("just some text, no link"))
        assertNull(extractSharedDownload("https://nodot/path"))
        assertNull(extractFirstUrl("www.example.com/no-scheme"))
        assertEquals("https://example.com/a", extractFirstUrl("(see https://example.com/a)"))
    }
}
