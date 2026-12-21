package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.91: download failures name the real cause and retry. */
class DownloadErrorKindTest {

    @Test fun botCheckIsNotBlamedOnConnection() {
        val raw = "ERROR: [youtube] abc: Sign in to confirm " +
            "you're not a bot. This helps protect our community."
        assertEquals(
            DownloadErrorKind.BOT_CHECK, classifyDownloadError(raw),
        )
        assertTrue(shouldRetryDownload(raw))
    }

    @Test fun forbiddenFormatAndPostprocessingRetry() {
        assertEquals(
            DownloadErrorKind.FORBIDDEN,
            classifyDownloadError(
                "ERROR: unable to download video data: " +
                    "HTTP Error 403: Forbidden",
            ),
        )
        assertEquals(
            DownloadErrorKind.FORMAT_UNAVAILABLE,
            classifyDownloadError(
                "ERROR: [youtube] abc: Requested format is " +
                    "not available. Use --list-formats",
            ),
        )
        assertEquals(
            DownloadErrorKind.POSTPROCESSING,
            classifyDownloadError(
                "ERROR: Postprocessing: Conversion failed!",
            ),
        )
        // v3.47: postprocessing skips the client loop (same
        // ffmpeg everywhere) but still reaches plain/native.
        assertFalse(
            shouldRetryDownload("ERROR: Postprocessing: " +
                "ffmpeg exited with code 1"),
        )
        assertTrue(
            shouldTryPlainFallback("ERROR: Postprocessing: " +
                "ffmpeg exited with code 1"),
        )
    }

    @Test fun onlyRealNetworkWordsAreNetwork() {
        assertEquals(
            DownloadErrorKind.NETWORK,
            classifyDownloadError(
                "ERROR: Unable to download webpage: " +
                    "The read operation timed out",
            ),
        )
        assertFalse(
            shouldRetryDownload("Connection reset by peer"),
        )
        // Unknown failure: generic, never "network".
        assertEquals(
            DownloadErrorKind.GENERIC,
            classifyDownloadError("ERROR: something odd happened"),
        )
    }

    @Test fun permanentCausesStopAtOnce() {
        assertEquals(
            DownloadErrorKind.PRIVATE_VIDEO,
            classifyDownloadError("ERROR: Private video"),
        )
        assertFalse(shouldRetryDownload("ERROR: Private video"))
        assertFalse(
            shouldRetryDownload(
                "ERROR: This video is age-restricted. " +
                    "Sign in to confirm your age",
            ),
        )
        assertFalse(
            shouldRetryDownload("HTTP Error 429: Too Many Requests"),
        )
        assertFalse(shouldRetryDownload(""))
    }

    @Test fun storageFailureIsNamedAndNeverRetried() {
        // Babar, twice: preview played, net fine, download
        // "could not finish". A full disk must say so.
        for (raw in listOf(
            "ERROR: unable to write data: [Errno 28] " +
                "No space left on device",
            "OSError: [Errno 30] Read-only file system",
        )) {
            assertEquals(
                DownloadErrorKind.STORAGE,
                classifyDownloadError(raw),
            )
            assertFalse(shouldRetryDownload(raw))
        }
        assertTrue(
            isStorageFailure("no space left on device"),
        )
        assertFalse(isStorageFailure("connection reset"))
    }

    @Test fun brokenEngineIsNamedAndNeverClientRetried() {
        // v3.36: a damaged yt-dlp bundle used to be retried
        // through every player client and fallback, failing
        // identically, then blamed on the connection.
        for (raw in listOf(
            "java.lang.NoClassDefFoundError: " +
                "org/apache/commons/compress/ExtraFieldUtils",
            "ModuleNotFoundError: No module named yt_dlp",
        )) {
            assertEquals(
                DownloadErrorKind.ENGINE_BROKEN,
                classifyDownloadError(raw),
            )
            assertFalse(shouldRetryDownload(raw))
        }
        // A conversion failure is still postprocessing.
        assertEquals(
            DownloadErrorKind.POSTPROCESSING,
            classifyDownloadError(
                "ERROR: Postprocessing: ffmpeg exited with code 1",
            ),
        )
    }

    @Test fun blankErrorIsGenericNeverNetwork() {
        assertEquals(
            DownloadErrorKind.GENERIC, classifyDownloadError(""),
        )
        assertFalse(shouldRetryDownload(""))
    }
}
