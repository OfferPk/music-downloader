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
        // ENOSPC only earns STORAGE (v3.53); read-only is
        // SAVE_PATH below, still never client-retried.
        assertEquals(
            DownloadErrorKind.STORAGE,
            classifyDownloadError(
                "ERROR: unable to write data: [Errno 28] " +
                    "No space left on device",
            ),
        )
        assertFalse(
            shouldRetryDownload("No space left on device"),
        )
        assertEquals(
            DownloadErrorKind.SAVE_PATH,
            classifyDownloadError(
                "OSError: [Errno 30] Read-only file system",
            ),
        )
        assertFalse(
            shouldRetryDownload("Read-only file system"),
        )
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

    @Test fun weakSaveWordsNeverSayStorageFullSharedPath() {
        // v3.50: Facebook/TikTok shared mapping kept the
        // false storage-full message for weak save words
        // after v3.47 fixed YouTube.
        fun msg(raw: String) = friendlyDownloadErrorMessage(
            raw = raw,
            privateNeedle = "private",
            loginMessage = "login",
            unsupportedUrlMessage = "unsupported",
            unavailableMessage = "unavailable",
            rateLimitMessage = "rate",
            unableToDownloadMessage = "unable",
            blankMessage = "blank",
            fallbackMessage = "fallback",
            storageMessage = "storage",
            savePathMessage = "savepath",
            engineBrokenMessage = "engine",
        )
        assertEquals("savepath", msg("Permission denied"))
        assertEquals("savepath", msg("Unable to write file"))
        assertEquals("savepath", msg("File exists"))
        assertEquals(
            "storage", msg("No space left on device"),
        )
        // v3.53: read-only is save-path, not storage-full.
        assertEquals(
            "savepath", msg("Read-only file system"),
        )
    }

    @Test fun saveFolderRescueOnceOnlyForSaveKinds() {
        assertTrue(
            shouldRescueSaveFolder(
                DownloadErrorKind.STORAGE,
                rescueTried = false, hasRescueDir = true,
            ),
        )
        assertTrue(
            shouldRescueSaveFolder(
                DownloadErrorKind.SAVE_PATH,
                rescueTried = false, hasRescueDir = true,
            ),
        )
        assertFalse(
            shouldRescueSaveFolder(
                DownloadErrorKind.STORAGE,
                rescueTried = true, hasRescueDir = true,
            ),
        )
        assertFalse(
            shouldRescueSaveFolder(
                DownloadErrorKind.SAVE_PATH,
                rescueTried = false, hasRescueDir = false,
            ),
        )
        for (kind in listOf(
            DownloadErrorKind.NETWORK,
            DownloadErrorKind.BOT_CHECK,
            DownloadErrorKind.POSTPROCESSING,
            DownloadErrorKind.GENERIC,
        )) {
            assertFalse(
                shouldRescueSaveFolder(
                    kind,
                    rescueTried = false, hasRescueDir = true,
                ),
            )
        }
    }

    @Test fun facebookTiktokWeakSaveWordsNeverStorageFull() {
        // R1 pin: all three engines share this classify, so
        // weak save words are SAVE_PATH everywhere and only
        // a truly full disk earns STORAGE.
        assertEquals(
            DownloadErrorKind.SAVE_PATH,
            classifyDownloadError(
                "ERROR: unable to write file: Permission denied",
            ),
        )
        assertEquals(
            DownloadErrorKind.SAVE_PATH,
            classifyDownloadError(
                "ERROR: [Errno 13] Permission denied",
            ),
        )
        assertEquals(
            DownloadErrorKind.STORAGE,
            classifyDownloadError(
                "ERROR: [Errno 28] No space left on device",
            ),
        )
        assertEquals(
            DownloadErrorKind.STORAGE,
            classifyDownloadError("ERROR: ENOSPC writing file"),
        )
    }

    @Test fun summariseKeepsErrorLineOnLongFacebookTiktokLog() {
        // v3.47 regression, now through the shared builder
        // all three engines use: warnings first, the real
        // ERROR last — it must survive the cap, with the
        // evidence line on top and cookies scrubbed.
        val raw = ("WARNING: " + "x".repeat(200) + "\n")
            .repeat(10) +
            "Cookie: sessionid=secretvalue\n" +
            "ERROR: unable to write file: Permission denied"
        val details = buildErrorDetails(
            header = "yt-dlp=2026.01.01 client=facebook",
            evidence = "app=3.52 engine=facebook " +
                "saveDir=internal freeMB=1234 rescue=1 cat=NAAT",
            raw = raw,
        )
        assertTrue(details.contains("engine=facebook"))
        assertTrue(
            details.contains(
                "ERROR: unable to write file: Permission denied",
            ),
        )
        assertFalse(details.contains("secretvalue"))
    }
}
