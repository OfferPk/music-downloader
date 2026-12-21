package com.offerpk.musicdownloader.download

import com.offerpk.musicdownloader.update.SignerIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.47: Chief's fresh install — preview played, gigabytes
 * free, yet every download said "storage is full". The
 * classification, selector, client chain and signer pin
 * behind that fault, pinned as pure policy.
 */
class DownloadSaveTruthV347Test {

    @Test fun ffmpegPermissionDeniedIsNotStorageFull() {
        val raw = "ERROR: Postprocessing: ffmpeg: " +
            "Permission denied"
        assertEquals(
            DownloadErrorKind.POSTPROCESSING,
            classifyDownloadError(raw),
        )
        // No client loop, but plain/native must still run:
        // native saves the song without ffmpeg at all.
        assertFalse(shouldRetryDownload(raw))
        assertTrue(shouldTryPlainFallback(raw))
    }

    @Test fun trulyFullDiskStillNamesStorage() {
        for (raw in listOf(
            "ERROR: unable to write data: [Errno 28] " +
                "No space left on device",
            "ERROR: Postprocessing: ffmpeg: " +
                "No space left on device",
            "OSError: [Errno 30] Read-only file system",
        )) {
            assertEquals(
                DownloadErrorKind.STORAGE,
                classifyDownloadError(raw),
            )
            assertFalse(shouldRetryDownload(raw))
            assertFalse(shouldTryPlainFallback(raw))
        }
    }

    @Test fun weakSaveWordsAreSavePathNotFullDisk() {
        for (raw in listOf(
            "OSError: [Errno 13] Permission denied: " +
                "'/storage/emulated/0/Android/data/x/song.part'",
            "ERROR: unable to write file",
            "FileExistsError: [Errno 17] File exists",
        )) {
            assertEquals(
                DownloadErrorKind.SAVE_PATH,
                classifyDownloadError(raw),
            )
            assertFalse(shouldRetryDownload(raw))
        }
        assertTrue(isWeakSaveFailure("permission denied"))
        assertFalse(isStrongStorageFailure("permission denied"))
        assertTrue(isStrongStorageFailure("no space left"))
    }

    @Test fun bareDigitsAreNotHttpStatus() {
        // 403/429 inside byte counts or ids must not reroute
        // an unrelated failure into the client loop.
        assertEquals(
            DownloadErrorKind.POSTPROCESSING,
            classifyDownloadError(
                "ERROR: Postprocessing: ffmpeg wrote " +
                    "403429 bytes then failed",
            ),
        )
        assertEquals(
            DownloadErrorKind.FORBIDDEN,
            classifyDownloadError(
                "ERROR: unable to download video data: " +
                    "HTTP Error 403: Forbidden",
            ),
        )
        assertEquals(
            DownloadErrorKind.RATE_LIMITED,
            classifyDownloadError(
                "HTTP Error 429: Too Many Requests",
            ),
        )
    }

    @Test fun cookiesWarningIsNotLoginWall() {
        assertFalse(
            classifyDownloadError(
                "WARNING: cookies file was not used",
            ) == DownloadErrorKind.LOGIN_REQUIRED,
        )
        assertEquals(
            DownloadErrorKind.LOGIN_REQUIRED,
            classifyDownloadError(
                "ERROR: Sign in to view this video. " +
                    "Use --cookies-from-browser",
            ),
        )
    }

    @Test fun infoAndDownloadShareOneSelector() {
        assertEquals(
            "bestaudio[ext=m4a]/bestaudio/best",
            DownloadFormatPolicy.selector(
                native = true, format = "mp3",
            ),
        )
        assertEquals(
            "bestaudio[ext=m4a]/bestaudio/best",
            DownloadFormatPolicy.selector(
                native = false, format = "m4a",
            ),
        )
        assertEquals(
            "bestaudio/best",
            DownloadFormatPolicy.selector(
                native = false, format = "mp3",
            ),
        )
    }

    @Test fun nativeWebmFileIsVisibleAudio() {
        for (ext in listOf(
            "mp3", "m4a", "aac", "opus", "ogg",
            "webm", "mp4", "flac", "wav", "WEBM",
        )) {
            assertTrue(
                ext,
                DownloadFormatPolicy.isAudioExtension(ext),
            )
        }
        assertFalse(
            DownloadFormatPolicy.isAudioExtension("part"),
        )
        assertFalse(
            DownloadFormatPolicy.isAudioExtension("jpg"),
        )
    }

    @Test fun clientChainHasNoDeadClients() {
        val clients = YoutubeClients.ORDERED
        assertFalse("tv_embedded" in clients)
        assertFalse("android_music" in clients)
        // No-PO-token / no-JS-runtime clients lead; yt-dlp's
        // own default stays as the final rescue.
        assertEquals("visionos", clients.first())
        assertTrue("web_embedded" in clients)
        assertTrue("android_vr" in clients)
        assertEquals(null, clients.last())
        // PO-token / JS-runtime wording moves the chain on.
        assertTrue(
            YoutubeClients.isClientRelatedError(
                "WARNING: mweb formats require a GVS " +
                    "PO Token which was not provided",
            ),
        )
        assertTrue(
            YoutubeClients.isClientRelatedError(
                "No supported JavaScript runtime could " +
                    "be found",
            ),
        )
        assertTrue(
            YoutubeClients.isClientRelatedError(
                "Skipping unsupported client \"visionos\"",
            ),
        )
    }

    @Test fun detailsKeepTheErrorLine() {
        val raw = buildString {
            repeat(60) {
                append("WARNING: SABR formats skipped\n")
            }
            append("ERROR: Postprocessing: ffmpeg: ")
            append("Permission denied")
        }
        val details = summariseErrorDetails(raw, 1000)
        assertTrue(details.length <= 1000)
        assertTrue(details.contains("ERROR: Postprocessing"))
        assertTrue(details.contains("Permission denied"))
        assertEquals(
            "short error",
            summariseErrorDetails("  short error  "),
        )
    }

    @Test fun signerPinIsThePublishedIdentity() {
        assertTrue(
            SignerIdentity.matchesPinned(
                setOf(SignerIdentity.PINNED_CERT_SHA256),
            ),
        )
        assertTrue(
            SignerIdentity.matchesPinned(
                setOf(
                    SignerIdentity.PINNED_CERT_SHA256
                        .uppercase(),
                ),
            ),
        )
        assertFalse(
            SignerIdentity.matchesPinned(
                setOf("0".repeat(64)),
            ),
        )
        assertFalse(SignerIdentity.matchesPinned(emptySet()))
        assertEquals(
            "facb0ba6",
            SignerIdentity.short(
                SignerIdentity.PINNED_CERT_SHA256,
            ),
        )
    }
}
