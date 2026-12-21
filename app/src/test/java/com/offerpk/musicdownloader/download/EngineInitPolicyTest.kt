package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.36: a failed engine start retries/repairs itself and
 * names its real cause instead of "still starting" forever
 * or blaming the phone's architecture for every failure.
 */
class EngineInitPolicyTest {

    @Test fun storageFailureIsNamedStorage() {
        assertEquals(
            EngineInitPolicy.FailureKind.STORAGE,
            EngineInitPolicy.classifyInitFailure(
                "java.io.IOException: No space left on device",
            ),
        )
        assertEquals(
            EngineInitPolicy.FailureKind.STORAGE,
            EngineInitPolicy.classifyInitFailure(
                "open failed: ENOSPC",
            ),
        )
    }

    @Test fun corruptExtractionIsNamedCorrupt() {
        for (raw in listOf(
            "java.util.zip.ZipException: invalid zip file",
            "Failed to extract python bundle",
            "java.lang.NoClassDefFoundError: " +
                "org/apache/commons/compress/ExtraFieldUtils",
            "ModuleNotFoundError: No module named yt_dlp",
            "Permission denied",
        )) {
            assertEquals(
                raw,
                EngineInitPolicy.FailureKind.CORRUPT_EXTRACTION,
                EngineInitPolicy.classifyInitFailure(raw),
            )
        }
    }

    @Test fun wrongArchitectureIsNamedArch() {
        assertEquals(
            EngineInitPolicy.FailureKind.UNSUPPORTED_ARCH,
            EngineInitPolicy.classifyInitFailure(
                "Cannot run program: Exec format error",
            ),
        )
    }

    @Test fun unknownAndBlankAreTransient() {
        assertEquals(
            EngineInitPolicy.FailureKind.TRANSIENT,
            EngineInitPolicy.classifyInitFailure("odd failure"),
        )
        assertEquals(
            EngineInitPolicy.FailureKind.TRANSIENT,
            EngineInitPolicy.classifyInitFailure(null),
        )
        assertEquals(
            EngineInitPolicy.FailureKind.TRANSIENT,
            EngineInitPolicy.classifyInitFailure(""),
        )
    }

    @Test fun corruptAndTransientRetryBounded() {
        val corrupt =
            EngineInitPolicy.FailureKind.CORRUPT_EXTRACTION
        val transient = EngineInitPolicy.FailureKind.TRANSIENT
        assertTrue(EngineInitPolicy.shouldRetryInit(1, corrupt))
        assertTrue(EngineInitPolicy.shouldRetryInit(2, corrupt))
        assertFalse(
            EngineInitPolicy.shouldRetryInit(
                EngineInitPolicy.MAX_ATTEMPTS, corrupt,
            ),
        )
        assertTrue(
            EngineInitPolicy.shouldRetryInit(1, transient),
        )
        assertFalse(
            EngineInitPolicy.shouldRetryInit(
                EngineInitPolicy.MAX_ATTEMPTS, transient,
            ),
        )
    }

    @Test fun storageAndArchNeverBlindRetry() {
        assertFalse(
            EngineInitPolicy.shouldRetryInit(
                1, EngineInitPolicy.FailureKind.STORAGE,
            ),
        )
        assertFalse(
            EngineInitPolicy.shouldRetryInit(
                1,
                EngineInitPolicy.FailureKind.UNSUPPORTED_ARCH,
            ),
        )
    }

    @Test fun backoffGrows() {
        assertTrue(
            EngineInitPolicy.retryBackoffMs(1) <
                EngineInitPolicy.retryBackoffMs(2),
        )
    }

    @Test fun brokenEngineWordsAreRecognised() {
        for (raw in listOf(
            "java.lang.NoClassDefFoundError: " +
                "org/apache/commons/compress/ExtraFieldUtils",
            "ModuleNotFoundError: No module named yt_dlp",
            "cannot execute binary file: Exec format error",
            "/data/.../python: No such file or directory",
            "ffmpeg: No such file or directory",
        )) {
            assertTrue(raw, EngineInitPolicy.isEngineBrokenError(raw))
        }
    }

    @Test fun ordinaryFailuresAreNotEngineBroken() {
        for (raw in listOf(
            "ERROR: Private video",
            "ERROR: Postprocessing: ffmpeg exited with code 1",
            "ERROR: unable to download video data: " +
                "HTTP Error 403: Forbidden",
            "Connection reset by peer",
            "ERROR: Failed to extract any player response",
            "integrity=MISSING videoId=abc",
            "",
        )) {
            assertFalse(
                raw, EngineInitPolicy.isEngineBrokenError(raw),
            )
        }
        assertFalse(EngineInitPolicy.isEngineBrokenError(null))
    }
}
