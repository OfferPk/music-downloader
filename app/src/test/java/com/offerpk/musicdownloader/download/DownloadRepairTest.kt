package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.data.ContentCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Guards v2.80 Repair Center: every failure cause is diagnosed
 * from the friendly message and/or the raw log (English and Roman
 * Urdu), private/login/geo/removed/invalid links never get a
 * retry variant (no bypass, no wasted data), safe variants only
 * rewrite the same public link, and the Songs/Naat/Qawwali
 * category is always preserved.
 */
class DownloadRepairTest {

    private val watch = "https://www.youtube.com/watch?v=abc123XYZ09"

    private fun diagnose(
        url: String = watch,
        category: ContentCategory? = ContentCategory.NAAT,
        message: String? = null,
        details: String? = null,
        owner: String = "youtube",
    ) = DownloadRepair.diagnose(owner, url, category, message, details)

    @Test
    fun privateVideoGetsNoRetryVariant() {
        val d = diagnose(details = "ERROR: Private video. Sign in if you have been granted access")
        assertEquals(DownloadRepair.Cause.PRIVATE_OR_LOGIN, d.cause)
        assertFalse(d.retryable)
        assertTrue(d.variants.isEmpty())
    }

    @Test
    fun loginAndPaywallGetNoRetryVariant() {
        val login = diagnose(
            owner = "facebook",
            url = "https://www.facebook.com/watch/?v=123",
            message = "Is video ke liye login chahiye — sirf public videos download hoti hain.",
        )
        assertEquals(DownloadRepair.Cause.PRIVATE_OR_LOGIN, login.cause)
        assertTrue(login.variants.isEmpty())
        val paywall = diagnose(details = "This video is members-only, join this channel")
        assertEquals(DownloadRepair.Cause.PRIVATE_OR_LOGIN, paywall.cause)
        assertTrue(paywall.variants.isEmpty())
    }

    @Test
    fun geoBlockedGetsNoRetryVariant() {
        val d = diagnose(details = "The uploader has not made this video available in your country")
        assertEquals(DownloadRepair.Cause.GEO_RESTRICTED, d.cause)
        assertTrue(d.variants.isEmpty())
    }

    @Test
    fun removedVideoGetsNoRetryVariant() {
        val d = diagnose(details = "ERROR: Video unavailable. This video has been removed by the uploader")
        assertEquals(DownloadRepair.Cause.REMOVED, d.cause)
        assertTrue(d.variants.isEmpty())
    }

    @Test
    fun unreadableOrBlankLinkIsInvalidAndNotRetried() {
        val unsupported = diagnose(
            url = "https://example.com/some/page",
            details = "ERROR: Unsupported URL: https://example.com/some/page",
        )
        assertEquals(DownloadRepair.Cause.INVALID_LINK, unsupported.cause)
        assertTrue(unsupported.variants.isEmpty())
        val blank = diagnose(url = "  ", message = "Download failed")
        assertEquals(DownloadRepair.Cause.INVALID_LINK, blank.cause)
        assertTrue(blank.variants.isEmpty())
        // The Roman Urdu unreadable-link line mentions login but is
        // a link problem, not a private video.
        val unreadable = diagnose(
            message = "Yeh link parha nahi ja saka. Shayad login chahiye, ya yeh site supported nahi hai.",
        )
        assertEquals(DownloadRepair.Cause.INVALID_LINK, unreadable.cause)
    }

    @Test
    fun storageFullIsRetryableAfterFreeingSpace() {
        val d = diagnose(details = "OSError: [Errno 28] No space left on device")
        assertEquals(DownloadRepair.Cause.STORAGE_FULL, d.cause)
        assertTrue(d.retryable)
        val urdu = diagnose(message = "Download ke liye jagah kam hai. Kuch jagah khaali karke dobara try karein.")
        assertEquals(DownloadRepair.Cause.STORAGE_FULL, urdu.cause)
    }

    @Test
    fun formatUnavailableIsRetryable() {
        val d = diagnose(details = "ERROR: Requested format is not available. Use --list-formats")
        assertEquals(DownloadRepair.Cause.FORMAT_UNAVAILABLE, d.cause)
        assertTrue(d.retryable)
    }

    @Test
    fun rateLimitedIsRetryable() {
        val d = diagnose(details = "ERROR: HTTP Error 429: Too Many Requests")
        assertEquals(DownloadRepair.Cause.RATE_LIMITED, d.cause)
        assertTrue(d.retryable)
    }

    @Test
    fun networkFailureIsRetryable() {
        val d = diagnose(details = "ERROR: Unable to download webpage: The read operation timed out")
        assertEquals(DownloadRepair.Cause.NETWORK, d.cause)
        assertTrue(d.retryable)
        val urdu = diagnose(message = "Internet nahi hai — connect karke dobara try karein.")
        assertEquals(DownloadRepair.Cause.NETWORK, urdu.cause)
    }

    @Test
    fun unknownFailureStillOffersSafeRetry() {
        val d = diagnose(message = "Download nahi ho saka", details = "ERROR: something odd happened")
        assertEquals(DownloadRepair.Cause.UNKNOWN, d.cause)
        assertTrue(d.retryable)
        assertEquals(
            DownloadRepair.VariantKind.AS_IS,
            d.variants.first().kind,
        )
        assertEquals(watch, d.variants.first().url)
    }

    @Test
    fun categoryIsAlwaysPreserved() {
        for (category in ContentCategory.entries) {
            val d = diagnose(
                category = category,
                details = "connection timed out",
            )
            assertEquals(category, d.category)
        }
        assertNull(diagnose(category = null, details = "timeout").category)
    }

    @Test
    fun cleanedLinkStripsTrackingButKeepsIdentity() {
        val dirty = "https://www.youtube.com/watch?v=abc123XYZ09" +
            "&list=PLxyz&si=share123&utm_source=whatsapp&feature=share#t=42"
        assertEquals(
            "https://www.youtube.com/watch?v=abc123XYZ09&list=PLxyz",
            DownloadRepair.cleanedUrl(dirty),
        )
        val fb = "https://www.facebook.com/watch/?v=123&fbclid=zzz"
        assertEquals(
            "https://www.facebook.com/watch/?v=123",
            DownloadRepair.cleanedUrl(fb),
        )
        assertEquals(watch, DownloadRepair.cleanedUrl(watch))
    }

    @Test
    fun playlistLinkNarrowsToSingleVideo() {
        val playlist = "$watch&list=PLxyz&index=3"
        assertEquals(watch, DownloadRepair.singleVideoUrl(playlist))
        assertNull(DownloadRepair.singleVideoUrl(watch))
        assertNull(
            DownloadRepair.singleVideoUrl(
                "https://www.youtube.com/playlist?list=PLxyz",
            ),
        )
    }

    @Test
    fun shortAndShareLinksNormalizeToWatchForm() {
        assertEquals(
            watch,
            DownloadRepair.normalizedUrl("https://youtu.be/abc123XYZ09?si=x"),
        )
        assertEquals(
            watch,
            DownloadRepair.normalizedUrl(
                "https://www.youtube.com/shorts/abc123XYZ09",
            ),
        )
        assertEquals(
            watch,
            DownloadRepair.normalizedUrl(
                "https://m.youtube.com/watch?v=abc123XYZ09",
            ),
        )
        assertNull(DownloadRepair.normalizedUrl(watch))
        assertNull(
            DownloadRepair.normalizedUrl("https://www.tiktok.com/@a/video/1"),
        )
    }

    @Test
    fun variantsAreDedupedAndAllPointAtSameItem() {
        val url = "https://youtu.be/abc123XYZ09?si=share123"
        val d = diagnose(url = url, details = "connection reset by peer")
        val urls = d.variants.map { it.url }
        assertEquals(urls.size, urls.toSet().size)
        assertTrue(urls.contains(url))
        assertTrue(urls.contains(watch))
        assertTrue(urls.contains("https://youtu.be/abc123XYZ09"))
    }

    @Test
    fun plainWatchLinkOnlyOffersAsIs() {
        val d = diagnose(details = "network unreachable")
        assertEquals(1, d.variants.size)
        assertEquals(DownloadRepair.VariantKind.AS_IS, d.variants[0].kind)
    }
}
