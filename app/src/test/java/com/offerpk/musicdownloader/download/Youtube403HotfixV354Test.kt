package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.54: Chief's phone — storage fixed, Preview played,
 * Download answered "YouTube refused this download
 * (403)". The fallback order, refusal detection and
 * last-attempt rules behind the hotfix, pinned pure.
 */
class Youtube403HotfixV354Test {

    @Test fun fallbackOrderIsChiefsNamedOrder() {
        // Proven visionos first (v3.50 success path),
        // then default/android_vr, tv/tv_embedded,
        // ios, mweb — exactly Chief's order.
        assertEquals(
            listOf(
                "visionos", null, "android_vr", "tv",
                "tv_embedded", "ios", "mweb",
            ),
            YoutubeClients.DOWNLOAD_ORDERED,
        )
        // Search/preview chain unchanged.
        assertEquals("visionos", YoutubeClients.ORDERED.first())
        assertFalse("tv_embedded" in YoutubeClients.ORDERED)
    }

    @Test fun forbiddenAndSignatureRefusalsRetry() {
        for (raw in listOf(
            "ERROR: unable to download video data: " +
                "HTTP Error 403: Forbidden",
            "ERROR: Signature extraction failed",
            "WARNING: nsig extraction failed",
            "ERROR: This client requires a PO token",
        )) {
            assertTrue(
                YoutubeClients.isForbiddenOrSignatureError(raw),
            )
            assertTrue(shouldRetryDownload(raw))
        }
        // Bare digits in byte counts are not a refusal.
        assertFalse(
            YoutubeClients.isForbiddenOrSignatureError(
                "ffmpeg wrote 403429 bytes",
            ),
        )
    }

    @Test fun onlyLastAttemptClearsCacheAndForcesM4a() {
        val last = YoutubeClients.DOWNLOAD_ORDERED.lastIndex
        for (index in 0 until last) {
            val options = YoutubeClients.attemptOptions(
                index, "HTTP Error 403: Forbidden",
            )
            assertFalse(options.clearPlayerCache)
            assertFalse(options.forceM4aSelector)
            assertFalse(options.noCheckCertificates)
        }
        val final = YoutubeClients.attemptOptions(
            last, "HTTP Error 403: Forbidden",
        )
        assertTrue(final.clearPlayerCache)
        assertTrue(final.forceM4aSelector)
        // 403 alone never relaxes certificate checking.
        assertFalse(final.noCheckCertificates)
        assertEquals(
            "bestaudio[ext=m4a]/bestaudio/best",
            DownloadFormatPolicy.selector(
                native = final.forceM4aSelector,
                format = "mp3",
            ),
        )
    }

    @Test fun noCheckCertificatesOnlyOnCertEvidence() {
        // v4.07: certificate checking is never relaxed
        // automatically, even on cert evidence (MITM signal).
        val last = YoutubeClients.DOWNLOAD_ORDERED.lastIndex
        assertFalse(
            YoutubeClients.attemptOptions(
                last,
                "SSL: CERTIFICATE_VERIFY_FAILED",
            ).noCheckCertificates,
        )
        assertFalse(
            YoutubeClients.attemptOptions(
                last, null,
            ).noCheckCertificates,
        )
    }

    @Test fun unsupportedTvEmbeddedMovesChainOn() {
        val raw = "WARNING: Skipping unsupported client " +
            "\"tv_embedded\""
        assertTrue(YoutubeClients.isClientRelatedError(raw))
        assertTrue(shouldRetryDownload(raw))
    }

    @Test fun repairLabelNames403NotNetworkOrStorage() {
        val d = DownloadRepair.diagnose(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abc123XYZ09",
            category = null,
            message = "YouTube refused this download (403).",
            details = "ERROR: unable to download video " +
                "data: HTTP Error 403: Forbidden",
        )
        assertEquals(DownloadRepair.Cause.FORBIDDEN, d.cause)
        assertTrue(d.retryable)
    }

    @Test fun staleStorageLineWithoutProofIsUnknown() {
        // Chief's old Failed entry: the false storage
        // line persisted with no details. It must not
        // keep diagnosing Storage full or Network.
        val d = DownloadRepair.diagnose(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abc123XYZ09",
            category = null,
            message = "Phone storage is full or " +
                "unavailable, so the song could not " +
                "be saved.",
            details = null,
        )
        assertEquals(DownloadRepair.Cause.UNKNOWN, d.cause)
        assertTrue(d.retryable)
        // Proven full disk still names storage.
        val proven = DownloadRepair.diagnose(
            owner = "youtube",
            url = "https://www.youtube.com/watch?v=abc123XYZ09",
            category = null,
            message = "Phone storage is full",
            details = "storage freeBytes=1048576",
        )
        assertEquals(
            DownloadRepair.Cause.STORAGE_FULL, proven.cause,
        )
    }

    @Test fun queueAutoRetryCovers403() {
        // Manual retry worked on Chief's phone; the
        // queue must retry a 403 itself even when the
        // log mentions cookies or extraction failure.
        assertTrue(
            DownloadIntegrity.isRetryableError(
                "YouTube refused this download (403).",
                "HTTP Error 403: Forbidden; " +
                    "signature extraction failed; " +
                    "use --cookies",
            ),
        )
    }

    @Test fun cookieMaterialNeverReachesDetails() {
        val details = buildErrorDetails(
            header = "yt-dlp version: 2026.01.01\n" +
                "client: mweb",
            evidence = "app=3.54 engine=youtube",
            raw = "ERROR: HTTP Error 403: Forbidden " +
                "--cookies /data/private/cookies.txt " +
                "SAPISID=secretvalue123456",
            maxChars = 1000,
        )
        assertFalse(details.contains("secretvalue"))
        assertFalse(details.contains("cookies.txt"))
        assertTrue(details.contains("403"))
    }
}
