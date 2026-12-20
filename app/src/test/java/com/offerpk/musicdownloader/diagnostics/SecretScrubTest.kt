package com.offerpk.musicdownloader.diagnostics

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.31 P4: cookie material never reaches logs/reports. */
class SecretScrubTest {

    @Test
    fun cookieHeadersAreRemoved() {
        val scrubbed = SecretScrub.scrub(
            "ERROR: failed\nCookie: SID=abc123; HSID=def456\n" +
                "Set-Cookie: sessionid=xyz789; Path=/\nretry later",
        )
        assertFalse(scrubbed.contains("abc123"))
        assertFalse(scrubbed.contains("xyz789"))
        assertTrue(scrubbed.contains("retry later"))
    }

    @Test
    fun sessionAssignmentsAndCookiesPathAreRemoved() {
        val scrubbed = SecretScrub.scrub(
            "yt-dlp --cookies /data/user/0/app/no_backup/" +
                "cookies/cookies.txt https://example.com " +
                "c_user=100012345678 xs=secretvalue",
        )
        assertFalse(scrubbed.contains("cookies.txt"))
        assertFalse(scrubbed.contains("100012345678"))
        assertFalse(scrubbed.contains("secretvalue"))
    }

    @Test
    fun netscapeLineIsRemoved() {
        val scrubbed = SecretScrub.scrub(
            "dump:\n.youtube.com\tTRUE\t/\tTRUE\t1899999999" +
                "\tLOGIN_INFO\tsecret-value\nend",
        )
        assertFalse(scrubbed.contains("secret-value"))
        assertTrue(scrubbed.contains("end"))
    }

    @Test
    fun ordinaryErrorTextSurvives() {
        val raw = "ERROR: [youtube] abc: Sign in to confirm " +
            "you're not a bot."
        assertTrue(SecretScrub.scrub(raw).contains("not a bot"))
    }

    @Test
    fun diagnosticsSanitizeAlsoScrubsCookies() {
        val cleaned = DiagnosticsReport.sanitize(
            "Cookie: SID=abc123secret https://youtu.be/abc",
        )
        assertFalse(cleaned.contains("abc123secret"))
        assertFalse(cleaned.contains("youtu.be"))
    }
}
