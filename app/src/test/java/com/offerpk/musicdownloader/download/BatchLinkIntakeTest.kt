package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BatchLinkIntakeTest {

    @Test
    fun mixedTextExtractsAllPlatformsWithCounts() {
        val result = BatchLinkIntake.parse(
            """
            Suno ye gaana https://youtu.be/dQw4w9WgXcQ?si=abc123 boht acha
            FB wala: https://www.facebook.com/reel/789?mibextid=xyz
            TikTok bhi https://www.tiktok.com/@user/video/7300000000000000000?_r=1&_t=abc
            """.trimIndent(),
        )
        assertEquals(3, result.readyItems.size)
        assertEquals(1, result.readyCount(BatchPlatform.YOUTUBE))
        assertEquals(1, result.readyCount(BatchPlatform.FACEBOOK))
        assertEquals(1, result.readyCount(BatchPlatform.TIKTOK))
        assertEquals(
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            result.readyItems[0].normalizedUrl,
        )
        assertEquals(
            "https://www.facebook.com/reel/789",
            result.readyItems[1].normalizedUrl,
        )
        assertEquals(
            "https://www.tiktok.com/@user/video/7300000000000000000",
            result.readyItems[2].normalizedUrl,
        )
    }

    @Test
    fun trackingParamsNormalizeAndDuplicatesRemoved() {
        val result = BatchLinkIntake.parse(
            """
            https://www.youtube.com/watch?v=dQw4w9WgXcQ&utm_source=share&feature=share
            https://youtu.be/dQw4w9WgXcQ?si=other
            https://www.youtube.com/shorts/dQw4w9WgXcQ
            https://example.com/song.mp3?utm_campaign=x&id=7&fbclid=zzz
            https://EXAMPLE.com/song.mp3?id=7&gclid=yyy
            """.trimIndent(),
        )
        assertEquals(2, result.readyItems.size)
        assertEquals(3, result.duplicateCount)
        assertEquals(
            "https://example.com/song.mp3?id=7",
            result.readyItems[1].normalizedUrl,
        )
        assertTrue(
            result.items.filter {
                it.status == BatchLinkStatus.DUPLICATE
            }.all { it.reason == BatchLinkReason.DUPLICATE },
        )
    }

    @Test
    fun bareDomainsAndMarkdownLinksWork() {
        val result = BatchLinkIntake.parse(
            "ye lo [gaana](https://youtu.be/dQw4w9WgXcQ) aur " +
                "www.tiktok.com/@u/video/123456789 aur " +
                "<https://fb.watch/abcXYZ>.",
        )
        assertEquals(3, result.readyItems.size)
        assertEquals(1, result.readyCount(BatchPlatform.YOUTUBE))
        assertEquals(1, result.readyCount(BatchPlatform.TIKTOK))
        assertEquals(1, result.readyCount(BatchPlatform.FACEBOOK))
    }

    @Test
    fun unsupportedHostsAndNonVideoLinksMarkedNotQueued() {
        val result = BatchLinkIntake.parse(
            """
            https://open.spotify.com/track/abc123
            https://x.com/user/status/123
            https://www.youtube.com/@SomeChannel
            https://www.tiktok.com/@onlyprofile
            https://www.facebook.com/profile.php?id=42
            https://www.instagram.com/some.profile/
            """.trimIndent(),
        )
        assertEquals(0, result.readyItems.size)
        assertEquals(6, result.unsupportedCount)
        assertTrue(result.items.all { it.normalizedUrl == null })
        assertEquals(
            BatchLinkReason.UNSUPPORTED_HOST, result.items[0].reason,
        )
        assertEquals(
            BatchLinkReason.NOT_A_VIDEO_LINK, result.items[2].reason,
        )
    }

    @Test
    fun privateLookingLinksMarkedNotQueued() {
        val result = BatchLinkIntake.parse(
            """
            https://www.youtube.com/playlist?list=WL
            https://www.youtube.com/playlist?list=LL
            https://www.facebook.com/groups/123456789/permalink/987/
            https://user:secretpass@example.com/song.mp3
            https://example.com/song.mp3?access_token=abc123
            http://192.168.1.10:8080/song.mp3
            http://localhost/song.mp3
            """.trimIndent(),
        )
        assertEquals(0, result.readyItems.size)
        assertEquals(7, result.privateLookingCount)
        assertEquals(
            BatchLinkReason.PRIVATE_PLAYLIST, result.items[0].reason,
        )
        assertEquals(
            BatchLinkReason.CREDENTIALS_IN_LINK, result.items[3].reason,
        )
        assertEquals(
            BatchLinkReason.LOCAL_OR_PRIVATE_HOST, result.items[5].reason,
        )
        // Nothing private is carried as a queueable URL.
        assertTrue(result.items.all { it.normalizedUrl == null })
    }

    @Test
    fun playlistLinkReadyAndFlagged() {
        val result = BatchLinkIntake.parse(
            "https://www.youtube.com/playlist?list=PLabc123&utm_source=x",
        )
        assertEquals(1, result.readyItems.size)
        assertTrue(result.readyItems[0].isPlaylist)
        assertEquals(
            "https://www.youtube.com/playlist?list=PLabc123",
            result.readyItems[0].normalizedUrl,
        )
    }

    @Test
    fun categoryChoicePreservedForWholeBatch() {
        val text = "https://youtu.be/dQw4w9WgXcQ\n" +
            "https://www.facebook.com/reel/789"
        val naat = BatchLinkIntake.parse(text, ContentCategory.NAAT)
        assertEquals(ContentCategory.NAAT, naat.category)
        assertTrue(
            naat.readyItems.all { it.category == ContentCategory.NAAT },
        )
        // Explicit Songs is preserved too (not collapsed to Auto).
        val songs = BatchLinkIntake.parse(text, ContentCategory.SONGS)
        assertEquals(ContentCategory.SONGS, songs.category)
        assertTrue(
            songs.readyItems.all { it.category == ContentCategory.SONGS },
        )
        // Auto stays null per link.
        val auto = BatchLinkIntake.parse(text)
        assertNull(auto.category)
        assertTrue(auto.readyItems.all { it.category == null })
    }

    @Test
    fun titleHintFromOwnLineOnly() {
        val result = BatchLinkIntake.parse(
            "Naat Sharif https://youtu.be/dQw4w9WgXcQ\n" +
                "Qawwali night https://youtu.be/abcdefghijk",
        )
        assertEquals("Naat Sharif", result.readyItems[0].titleHint)
        assertEquals("Qawwali night", result.readyItems[1].titleHint)
    }

    @Test
    fun instagramAndWebStillSupported() {
        val result = BatchLinkIntake.parse(
            "https://www.instagram.com/reel/ABC123/?igshid=xyz\n" +
                "https://example.com/audio/track.mp3#frag",
        )
        assertEquals(2, result.readyItems.size)
        assertEquals(1, result.readyCount(BatchPlatform.INSTAGRAM))
        assertEquals(1, result.readyCount(BatchPlatform.WEB))
        assertEquals(
            "https://example.com/audio/track.mp3",
            result.readyItems[1].normalizedUrl,
        )
    }

    @Test
    fun emptyAndLinkFreeTextGiveNothing() {
        assertEquals(0, BatchLinkIntake.parse("").items.size)
        assertEquals(
            0,
            BatchLinkIntake.parse("koi link nahi, sirf baatein").items.size,
        )
    }

    @Test
    fun giantPasteIsCapped() {
        val text = (1..250).joinToString("\n") {
            "https://example.com/song$it.mp3"
        }
        val result = BatchLinkIntake.parse(text)
        assertEquals(BatchLinkIntake.MAX_LINKS, result.items.size)
        assertEquals(50, result.truncatedCount)
    }

    @Test
    fun normalizeWebUrlSortsParamsAndDropsDefaultPort() {
        assertEquals(
            "https://example.com/a?a=1&b=2",
            BatchLinkIntake.normalizeWebUrl(
                "https://EXAMPLE.com:443/a/?b=2&utm_medium=x&a=1",
            ),
        )
        assertNull(BatchLinkIntake.normalizeWebUrl("https://nodot/a"))
    }
}
