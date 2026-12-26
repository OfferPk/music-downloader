package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.67 TikTok short-link bug: Chief's vt links redirect to a
 * photo/slideshow post, yt-dlp said "Unsupported URL" and the app
 * blamed the link ("not a TikTok video"). These tests pin the
 * recognition, the bounded TikTok-only redirect walk, the
 * photo -> video conversion and the single retry.
 */
class TikTokLinkTest {

    // ---- recognition -------------------------------------------

    @Test
    fun chiefShortLinksRecognised() {
        assertEquals(
            "https://vt.tiktok.com/ZSGo6VhJb",
            extractTikTokUrl("https://vt.tiktok.com/ZSGo6VhJb/"),
        )
        assertEquals(
            "https://vt.tiktok.com/ZSGojCLRm",
            extractTikTokUrl(
                "song https://vt.tiktok.com/ZSGojCLRm/ shared",
            ),
        )
        assertTrue(TikTokLink.isShortLink("https://vt.tiktok.com/ZSGo6VhJb"))
        assertEquals(
            "https://vm.tiktok.com/ZMxyz789",
            extractTikTokUrl("https://vm.tiktok.com/ZMxyz789"),
        )
        assertEquals(
            "https://www.tiktok.com/t/ZSGo6VhJb",
            extractTikTokUrl("https://www.tiktok.com/t/ZSGo6VhJb/?_r=1"),
        )
        assertEquals(
            "https://www.tiktok.com/t/ZSGo6VhJb",
            extractTikTokUrl("https://tiktok.com/t/ZSGo6VhJb"),
        )
    }

    @Test
    fun directPhotoBecomesVideoSameUserAndId() {
        assertEquals(
            "https://www.tiktok.com/@user.name/video/7300000000000000000",
            extractTikTokUrl(
                "https://www.tiktok.com/@user.name/photo/7300000000000000000?lang=en",
            ),
        )
        assertEquals(
            "https://www.tiktok.com/@user/video/1234567890123456789",
            TikTokLink.canonicalPostUrl(
                "https://m.tiktok.com/@user/photo/1234567890123456789",
            ),
        )
        // Video form is unchanged apart from tracking removal.
        assertEquals(
            "https://www.tiktok.com/@user/video/1234567890123456789",
            extractTikTokUrl(
                "https://www.tiktok.com/@user/video/1234567890123456789?_r=1&_t=x",
            ),
        )
    }

    @Test
    fun nonPostAndLookAlikeHostsRejected() {
        assertNull(extractTikTokUrl("https://www.tiktok.com/@user.name"))
        assertNull(extractTikTokUrl("https://www.tiktok.com/music/song-123"))
        // Look-alike hosts that merely contain "tiktok.com".
        assertNull(
            extractTikTokUrl(
                "https://evil-tiktok.com/@user/video/1234567890123456789",
            ),
        )
        assertNull(
            extractTikTokUrl(
                "https://tiktok.com.evil.com/@user/video/1234567890123456789",
            ),
        )
        assertNull(
            extractTikTokUrl(
                "https://evil.com/tiktok.com/@user/video/1234567890123456789",
            ),
        )
        assertNull(extractTikTokUrl("https://vt.tiktok.com.evil.com/ZSGo6VhJb"))
        // Credentials or a strange port in the link: never a post.
        assertNull(
            extractTikTokUrl(
                "https://www.tiktok.com@evil.com/@user/video/1234567890123456789",
            ),
        )
        assertNull(
            TikTokLink.canonicalPostUrl(
                "https://www.tiktok.com:8443/@user/video/1234567890123456789",
            ),
        )
        assertTrue(TikTokLink.isTikTokHost("vt.tiktok.com"))
        assertTrue(!TikTokLink.isTikTokHost("evil-tiktok.com"))
        assertTrue(!TikTokLink.isTikTokHost("tiktok.com.evil.com"))
    }

    @Test
    fun batchAndPasteIntakeReadyForPhotoAndShort() {
        val photo = BatchLinkIntake.parse(
            "https://www.tiktok.com/@user/photo/7300000000000000000",
        )
        assertEquals(1, photo.readyCount(BatchPlatform.TIKTOK))
        assertEquals(
            "https://www.tiktok.com/@user/video/7300000000000000000",
            photo.readyItems.single().normalizedUrl,
        )
        val short = BatchLinkIntake.parse(
            "https://vt.tiktok.com/ZSGo6VhJb/",
        )
        assertEquals(1, short.readyCount(BatchPlatform.TIKTOK))
        assertEquals(
            "https://vt.tiktok.com/ZSGo6VhJb",
            short.readyItems.single().normalizedUrl,
        )
        val tForm = BatchLinkIntake.parse(
            "https://www.tiktok.com/t/ZSGojCLRm",
        )
        assertEquals(1, tForm.readyCount(BatchPlatform.TIKTOK))
        // A look-alike host is never queued as TikTok.
        val evil = BatchLinkIntake.parse(
            "https://evil-tiktok.com/@user/video/7300000000000000000",
        )
        assertEquals(0, evil.readyCount(BatchPlatform.TIKTOK))
    }

    // ---- bounded redirect walk ---------------------------------

    private fun redirect(location: String) =
        TikTokLink.RedirectResponse(302, location)

    @Test
    fun resolveShortToPhotoReturnsVideoForm() {
        var fetches = 0
        val outcome = TikTokLink.resolveShortLink(
            "https://vt.tiktok.com/ZSGo6VhJb",
        ) { url ->
            fetches++
            assertEquals("https://vt.tiktok.com/ZSGo6VhJb", url)
            redirect(
                "https://www.tiktok.com/@singer/photo/" +
                    "7300000000000000000?_r=1&_t=abc",
            )
        }
        assertEquals(
            TikTokLink.ResolveOutcome.Canonical(
                "https://www.tiktok.com/@singer/video/7300000000000000000",
            ),
            outcome,
        )
        // Post page itself is never fetched.
        assertEquals(1, fetches)
    }

    @Test
    fun resolveChainThroughTFormToVideo() {
        val hops = mapOf(
            "https://vm.tiktok.com/ZMxyz789" to
                redirect("https://www.tiktok.com/t/ZMxyz789"),
            "https://www.tiktok.com/t/ZMxyz789" to
                redirect("https://m.tiktok.com/@singer/video/7300000000000000000"),
        )
        val outcome = TikTokLink.resolveShortLink(
            "https://vm.tiktok.com/ZMxyz789",
        ) { hops[it] }
        assertEquals(
            TikTokLink.ResolveOutcome.Canonical(
                "https://www.tiktok.com/@singer/video/7300000000000000000",
            ),
            outcome,
        )
    }

    @Test
    fun resolveNetworkFailureAndNonPostFallBack() {
        // Request itself failed: yt-dlp gets the original link.
        assertEquals(
            TikTokLink.ResolveOutcome.Fallback,
            TikTokLink.resolveShortLink(
                "https://vt.tiktok.com/ZSGo6VhJb",
            ) { null },
        )
        // Short link answers 200 itself: no post named here.
        assertEquals(
            TikTokLink.ResolveOutcome.Fallback,
            TikTokLink.resolveShortLink(
                "https://vt.tiktok.com/ZSGo6VhJb",
            ) { TikTokLink.RedirectResponse(200, null) },
        )
        // Redirect to a profile page, then 200: still fallback,
        // never a fabricated post.
        val hops = mapOf(
            "https://vt.tiktok.com/ZSGo6VhJb" to
                redirect("https://www.tiktok.com/@singer"),
            "https://www.tiktok.com/@singer" to
                TikTokLink.RedirectResponse(200, null),
        )
        assertEquals(
            TikTokLink.ResolveOutcome.Fallback,
            TikTokLink.resolveShortLink(
                "https://vt.tiktok.com/ZSGo6VhJb",
            ) { hops[it] },
        )
        // Redirect with no Location: fallback, not a crash.
        assertEquals(
            TikTokLink.ResolveOutcome.Fallback,
            TikTokLink.resolveShortLink(
                "https://vt.tiktok.com/ZSGo6VhJb",
            ) { TikTokLink.RedirectResponse(302, null) },
        )
    }

    @Test
    fun resolveOffHostDowngradeAndCredentialsBlocked() {
        fun outcomeFor(location: String) =
            TikTokLink.resolveShortLink(
                "https://vt.tiktok.com/ZSGo6VhJb",
            ) { redirect(location) }
        assertEquals(
            TikTokLink.ResolveOutcome.Blocked,
            outcomeFor("https://evil.com/@singer/video/7300000000000000000"),
        )
        assertEquals(
            TikTokLink.ResolveOutcome.Blocked,
            outcomeFor(
                "https://tiktok.com.evil.com/@singer/video/7300000000000000000",
            ),
        )
        assertEquals(
            TikTokLink.ResolveOutcome.Blocked,
            outcomeFor("http://www.tiktok.com/@singer/video/7300000000000000000"),
        )
        assertEquals(
            TikTokLink.ResolveOutcome.Blocked,
            outcomeFor(
                "https://user:pass@www.tiktok.com/@singer/video/7300000000000000000",
            ),
        )
        assertEquals(
            TikTokLink.ResolveOutcome.Blocked,
            outcomeFor(
                "https://www.tiktok.com:8443/@singer/video/7300000000000000000",
            ),
        )
    }

    @Test
    fun resolveRedirectCapIsHard() {
        var fetches = 0
        val outcome = TikTokLink.resolveShortLink(
            "https://vt.tiktok.com/ZSGo6VhJb",
        ) {
            fetches++
            redirect("https://www.tiktok.com/t/HOP$fetches")
        }
        assertEquals(TikTokLink.ResolveOutcome.Blocked, outcome)
        // Initial link + MAX_REDIRECTS followed hops are fetched;
        // the hop past the cap is never requested.
        assertEquals(TikTokLink.MAX_REDIRECTS + 1, fetches)
        assertNull(
            TikTokLink.redirectTarget(
                "https://vt.tiktok.com/ZSGo6VhJb",
                "https://www.tiktok.com/t/ABC",
                redirectsSoFar = TikTokLink.MAX_REDIRECTS,
            ),
        )
    }

    @Test
    fun redirectTargetRelativeAndSubdomainOk() {
        assertEquals(
            "https://www.tiktok.com/@singer/video/7300000000000000000",
            TikTokLink.redirectTarget(
                "https://www.tiktok.com/t/ABC",
                "/@singer/video/7300000000000000000",
                redirectsSoFar = 1,
            ),
        )
    }

    // ---- one photo retry on Unsupported URL --------------------

    @Test
    fun unsupportedPhotoErrorRetriesOnceAsVideo() {
        val raw = "ERROR: Unsupported URL: " +
            "https://www.tiktok.com/@singer/photo/7300000000000000000?_r=1"
        assertEquals(
            "https://www.tiktok.com/@singer/video/7300000000000000000",
            TikTokLink.photoRetryUrl(raw, alreadyRetried = false),
        )
        // Exactly once: the same failure after the retry is final.
        assertNull(TikTokLink.photoRetryUrl(raw, alreadyRetried = true))
    }

    @Test
    fun unsupportedWithoutPhotoPostNeverRetries() {
        assertNull(
            TikTokLink.photoRetryUrl(
                "ERROR: Unsupported URL: https://vt.tiktok.com/ZSGo6VhJb",
                alreadyRetried = false,
            ),
        )
        assertNull(
            TikTokLink.photoRetryUrl(
                "ERROR: Unsupported URL: " +
                    "https://www.tiktok.com/@singer/video/7300000000000000000",
                alreadyRetried = false,
            ),
        )
        assertNull(
            TikTokLink.photoRetryUrl(
                "ERROR: Unsupported URL: " +
                    "https://evil.com/@singer/photo/7300000000000000000",
                alreadyRetried = false,
            ),
        )
        // A different cause naming a photo post is not this retry.
        assertNull(
            TikTokLink.photoRetryUrl(
                "ERROR: HTTP Error 403: Forbidden " +
                    "https://www.tiktok.com/@singer/photo/7300000000000000000",
                alreadyRetried = false,
            ),
        )
        assertTrue(
            TikTokLink.isUnsupportedUrlError("error: unsupported url: x"),
        )
        assertTrue(!TikTokLink.isUnsupportedUrlError("HTTP Error 403"))
    }
}
