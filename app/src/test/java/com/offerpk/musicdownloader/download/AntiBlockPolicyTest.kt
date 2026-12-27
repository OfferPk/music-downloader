package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.31 P4: anti-block retry/update/cookie-hint rules. */
class AntiBlockPolicyTest {

    @Test
    fun blockKindsRetryWithGrowingBoundedBackoff() {
        assertEquals(
            2_000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.BOT_CHECK, 1,
            ),
        )
        assertEquals(
            4_000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.BOT_CHECK, 2,
            ),
        )
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.BOT_CHECK, 3,
            ),
        )
        assertEquals(
            3_000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.NETWORK, 1,
            ),
        )
        // v4.03: transient network gets a second retry.
        assertEquals(
            6_000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.NETWORK, 2,
            ),
        )
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.NETWORK, 3,
            ),
        )
    }

    @Test
    fun rateLimitRetriesOnceAndHonoursRetryAfterCapped() {
        assertEquals(
            20_000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 1,
            ),
        )
        assertEquals(
            42_000L,
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 1,
                retryAfterSec = 42L,
            ),
        )
        // v4.14: a server asking for an hour is honoured
        // by not retrying early at the cap.
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 1,
                retryAfterSec = 3_600L,
            ),
        )
        assertNull(
            AntiBlockPolicy.retryDelayMs(
                DownloadErrorKind.RATE_LIMITED, 2,
            ),
        )
    }

    @Test
    fun sameAnswerKindsNeverRetry() {
        for (kind in listOf(
            DownloadErrorKind.LOGIN_REQUIRED,
            DownloadErrorKind.AGE_RESTRICTED,
            DownloadErrorKind.PRIVATE_VIDEO,
            DownloadErrorKind.PLAYLIST_PRIVATE,
            DownloadErrorKind.VIDEO_UNAVAILABLE,
            DownloadErrorKind.STORAGE,
            DownloadErrorKind.POSTPROCESSING,
        )) {
            assertEquals(0, AntiBlockPolicy.maxRetries(kind))
            assertNull(AntiBlockPolicy.retryDelayMs(kind, 1))
        }
    }

    @Test
    fun retryAfterParsing() {
        assertEquals(
            42L,
            AntiBlockPolicy.parseRetryAfterSec(
                "HTTP Error 429: Retry-After: 42",
            ),
        )
        assertEquals(
            90L,
            AntiBlockPolicy.parseRetryAfterSec(
                "please retry after 90 seconds",
            ),
        )
        assertNull(
            AntiBlockPolicy.parseRetryAfterSec("no hint here"),
        )
        // v4.15: absurd waits saturate at one day (honest
        // fail), never ignored into an early retry.
        assertEquals(
            86_400L,
            AntiBlockPolicy.parseRetryAfterSec(
                "Retry-After: 999999999",
            ),
        )
    }

    @Test
    fun updateFirstOnlyForBlockKindsWithStaleYtdlp() {
        val now = 1_800_000_000_000L
        val hour = 60L * 60L * 1000L
        assertTrue(
            AntiBlockPolicy.shouldUpdateYtdlpFirst(
                DownloadErrorKind.BOT_CHECK, now, 0L,
            ),
        )
        assertTrue(
            AntiBlockPolicy.shouldUpdateYtdlpFirst(
                DownloadErrorKind.FORBIDDEN, now, now - 7 * hour,
            ),
        )
        // Fresh yt-dlp: updating again wastes data.
        assertFalse(
            AntiBlockPolicy.shouldUpdateYtdlpFirst(
                DownloadErrorKind.BOT_CHECK, now, now - hour,
            ),
        )
        // Not a block kind: never.
        assertFalse(
            AntiBlockPolicy.shouldUpdateYtdlpFirst(
                DownloadErrorKind.NETWORK, now, 0L,
            ),
        )
        assertFalse(
            AntiBlockPolicy.shouldUpdateYtdlpFirst(
                DownloadErrorKind.LOGIN_REQUIRED, now, 0L,
            ),
        )
        // Clock moved backwards counts as stale.
        assertTrue(
            AntiBlockPolicy.shouldUpdateYtdlpFirst(
                DownloadErrorKind.FORMAT_UNAVAILABLE,
                now, now + hour,
            ),
        )
    }

    @Test
    fun cookieHintOnlyWhenItCouldHelpAndNoneImported() {
        assertTrue(
            AntiBlockPolicy.cookieHintApplies(
                DownloadErrorKind.LOGIN_REQUIRED, false,
            ),
        )
        assertTrue(
            AntiBlockPolicy.cookieHintApplies(
                DownloadErrorKind.BOT_CHECK, false,
            ),
        )
        assertFalse(
            AntiBlockPolicy.cookieHintApplies(
                DownloadErrorKind.LOGIN_REQUIRED, true,
            ),
        )
        assertFalse(
            AntiBlockPolicy.cookieHintApplies(
                DownloadErrorKind.NETWORK, false,
            ),
        )
        assertFalse(
            AntiBlockPolicy.cookieHintApplies(
                DownloadErrorKind.STORAGE, false,
            ),
        )
    }

    @Test
    fun searchTriesNextClientOnBlockButNotOnLogin() {
        assertTrue(
            AntiBlockPolicy.shouldTryNextClient(
                "Sign in to confirm you're not a bot",
            ),
        )
        assertTrue(
            AntiBlockPolicy.shouldTryNextClient(
                "HTTP Error 403: Forbidden",
            ),
        )
        assertTrue(
            AntiBlockPolicy.shouldTryNextClient(
                "Requested format is not available",
            ),
        )
        assertFalse(
            AntiBlockPolicy.shouldTryNextClient(
                "Login required. Use --cookies-from-browser",
            ),
        )
        assertFalse(AntiBlockPolicy.shouldTryNextClient(""))
        assertFalse(
            AntiBlockPolicy.shouldTryNextClient(
                "Video unavailable",
            ),
        )
    }

    @Test
    fun loginWallClassifiesAsLoginRequired() {
        assertEquals(
            DownloadErrorKind.LOGIN_REQUIRED,
            classifyDownloadError(
                "ERROR: [tiktok] 123: Login required, " +
                    "use --cookies-from-browser",
            ),
        )
        assertFalse(
            shouldRetryDownload(
                "ERROR: Login required for this video",
            ),
        )
        // Bot-check wording still wins its own kind.
        assertEquals(
            DownloadErrorKind.BOT_CHECK,
            classifyDownloadError(
                "Sign in to confirm you're not a bot",
            ),
        )
    }
}
