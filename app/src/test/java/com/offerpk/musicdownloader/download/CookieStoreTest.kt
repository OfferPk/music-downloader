package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.31 P4: cookies.txt validation + platform isolation. */
class CookieStoreTest {

    private val now = 1_800_000_000L
    private val future = now + 86_400L
    private val past = now - 86_400L

    private fun line(
        domain: String,
        expiry: Long,
        name: String = "SID",
    ): String =
        "$domain\tTRUE\t/\tTRUE\t$expiry\t$name\tsecret-value"

    @Test
    fun parsesCountsPerPlatformAndExpiry() {
        val text = listOf(
            "# Netscape HTTP Cookie File",
            line(".youtube.com", future, "LOGIN_INFO"),
            line(".google.com", future, "SID"),
            line(".tiktok.com", future, "sessionid"),
            line(".facebook.com", past, "c_user"),
            line(".example.com", future, "other"),
            "#HttpOnly_.youtube.com\tTRUE\t/\tTRUE\t$future" +
                "\t__Secure-1PSID\tsecret-value",
        ).joinToString("\n")
        val summary = CookieStore.parse(text, now)!!
        assertEquals(6, summary.total)
        assertEquals(1, summary.expired)
        assertEquals(3, summary.liveByPlatform[CookiePlatform.YOUTUBE])
        assertEquals(1, summary.liveByPlatform[CookiePlatform.TIKTOK])
        // Facebook cookie is expired: no live coverage.
        assertFalse(summary.covers(CookiePlatform.FACEBOOK))
        assertTrue(summary.covers(CookiePlatform.YOUTUBE))
        assertEquals(future, summary.soonestExpirySec)
        // The summary can never carry a cookie value.
        assertFalse(summary.toString().contains("secret-value"))
    }

    @Test
    fun sessionCookiesCountAsLive() {
        val summary = CookieStore.parse(
            line(".tiktok.com", 0L, "sessionid"), now,
        )!!
        assertTrue(summary.covers(CookiePlatform.TIKTOK))
        assertEquals(0, summary.expired)
    }

    @Test
    fun malformedFilesAreRejected() {
        assertNull(CookieStore.parse("", now))
        assertNull(CookieStore.parse("just some text\nmore text", now))
        assertNull(
            CookieStore.parse(
                ".youtube.com TRUE / TRUE $future SID value",
                now,
            ),
        )
        assertNull(
            CookieStore.parse(
                line(".youtube.com", future) + "\n" +
                    "bad\nbad2\nbad3",
                now,
            ),
        )
        // Binary junk is not a cookies file.
        assertNull(
            CookieStore.parse(
                line(".youtube.com", future) + "\u0001\u0002",
                now,
            ),
        )
    }

    @Test
    fun platformDomainIsolation() {
        assertTrue(
            CookiePlatform.YOUTUBE.ownsDomain(".youtube.com"),
        )
        assertTrue(
            CookiePlatform.YOUTUBE.ownsDomain("accounts.google.com"),
        )
        assertFalse(
            CookiePlatform.YOUTUBE.ownsDomain(".facebook.com"),
        )
        assertFalse(
            CookiePlatform.FACEBOOK.ownsDomain(".youtube.com"),
        )
        // Lookalike domains never match.
        assertFalse(
            CookiePlatform.YOUTUBE.ownsDomain("notyoutube.com"),
        )
        assertFalse(
            CookiePlatform.YOUTUBE.ownsDomain(
                "youtube.com.evil.example",
            ),
        )
        assertFalse(
            CookiePlatform.TIKTOK.ownsDomain("faketiktok.com"),
        )
    }

    @Test
    fun platformForUrl() {
        assertEquals(
            CookiePlatform.YOUTUBE,
            CookiePlatform.forUrl(
                "https://www.youtube.com/watch?v=abc",
            ),
        )
        assertEquals(
            CookiePlatform.YOUTUBE,
            CookiePlatform.forUrl("https://youtu.be/abc"),
        )
        assertEquals(
            CookiePlatform.TIKTOK,
            CookiePlatform.forUrl(
                "https://www.tiktok.com/@x/video/123",
            ),
        )
        assertEquals(
            CookiePlatform.FACEBOOK,
            CookiePlatform.forUrl("https://fb.watch/abc/"),
        )
        assertNull(
            CookiePlatform.forUrl("https://example.com/feed.xml"),
        )
        assertNull(CookiePlatform.forUrl("ytsearch5:song"))
    }
}
