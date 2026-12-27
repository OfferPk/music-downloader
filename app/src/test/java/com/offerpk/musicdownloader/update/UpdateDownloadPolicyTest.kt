package com.offerpk.musicdownloader.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.21: the 56%-stuck update resumes, and names its cause. */
class UpdateDownloadPolicyTest {

    private val total = 74_809_061L // v3.18 APK, Babar's stuck one
    private val at56 = 40L * 1024L * 1024L

    @Test fun rangeHonouredAppendsFromWhereItStopped() {
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.APPEND,
            UpdateDownloadPolicy.resumeAction(at56, total, 206, at56),
        )
    }

    @Test fun serverIgnoringRangeRestartsCleanly() {
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.RESTART,
            UpdateDownloadPolicy.resumeAction(at56, total, 200, null),
        )
    }

    @Test fun wrongRangeStartNeverAppends() {
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.RESTART,
            UpdateDownloadPolicy.resumeAction(at56, total, 206, 0L),
        )
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.RESTART,
            UpdateDownloadPolicy.resumeAction(at56, total, 206, null),
        )
    }

    @Test fun completePartNeedsNoDownload() {
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.COMPLETE,
            UpdateDownloadPolicy.resumeAction(total, total, 416, null),
        )
    }

    @Test fun oversizedPartIsADifferentAsset() {
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.RESTART,
            UpdateDownloadPolicy.resumeAction(total + 1, total, 200, null),
        )
    }

    @Test fun oversizedPart416RestartsInsteadOfTrapping() {
        // v3.24: this used to be RETRY — the same impossible
        // Range resent until attempts ran out.
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.RESTART,
            UpdateDownloadPolicy.resumeAction(total + 1, total, 416, null),
        )
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.RESTART,
            UpdateDownloadPolicy.resumeAction(total + 1, total, 206, 0L),
        )
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.FAIL_SERVER,
            UpdateDownloadPolicy.resumeAction(total + 1, total, 404, null),
        )
    }

    @Test fun rangeInvalid416RestartsFromZero() {
        assertEquals(
            UpdateDownloadPolicy.ResumeAction.RESTART,
            UpdateDownloadPolicy.resumeAction(at56, total, 416, null),
        )
    }

    @Test fun restartBodyOnlyUsableOn200() {
        val restart = UpdateDownloadPolicy.ResumeAction.RESTART
        assertFalse(
            UpdateDownloadPolicy.restartNeedsFreshRequest(restart, 200),
        )
        assertTrue(
            UpdateDownloadPolicy.restartNeedsFreshRequest(restart, 206),
        )
        assertTrue(
            UpdateDownloadPolicy.restartNeedsFreshRequest(restart, 416),
        )
        assertFalse(
            UpdateDownloadPolicy.restartNeedsFreshRequest(
                UpdateDownloadPolicy.ResumeAction.APPEND, 206,
            ),
        )
    }

    @Test fun writesNeverPassPublishedSize() {
        assertEquals(
            100,
            UpdateDownloadPolicy.bytesToWrite(total - 100, total, 100),
        )
        assertEquals(
            100,
            UpdateDownloadPolicy.bytesToWrite(total - 100, total, 4096),
        )
        assertEquals(
            0,
            UpdateDownloadPolicy.bytesToWrite(total, total, 4096),
        )
        assertEquals(
            0,
            UpdateDownloadPolicy.bytesToWrite(total + 5, total, 4096),
        )
        assertEquals(
            4096,
            UpdateDownloadPolicy.bytesToWrite(0L, 0L, 4096),
        )
        assertEquals(
            0,
            UpdateDownloadPolicy.bytesToWrite(0L, total, 0),
        )
    }

    @Test fun transientStatusesRetryRefusalsFail() {
        for (code in listOf(408, 429, 500, 502, 503)) {
            assertEquals(
                UpdateDownloadPolicy.ResumeAction.RETRY,
                UpdateDownloadPolicy.resumeAction(at56, total, code, null),
            )
        }
        for (code in listOf(400, 403, 404, 410)) {
            assertEquals(
                UpdateDownloadPolicy.ResumeAction.FAIL_SERVER,
                UpdateDownloadPolicy.resumeAction(at56, total, code, null),
            )
        }
    }

    @Test fun contentRangeParsing() {
        assertEquals(
            41943040L,
            UpdateDownloadPolicy.contentRangeStart(
                "bytes 41943040-74809060/74809061",
            ),
        )
        assertNull(UpdateDownloadPolicy.contentRangeStart(null))
        assertNull(UpdateDownloadPolicy.contentRangeStart("bytes */123"))
    }

    @Test fun spaceCheckDemandsMargin() {
        val remaining = total - at56
        assertTrue(
            UpdateDownloadPolicy.hasSpaceFor(
                remaining + UpdateDownloadPolicy.SPACE_MARGIN_BYTES,
                remaining,
            ),
        )
        assertFalse(
            UpdateDownloadPolicy.hasSpaceFor(remaining, remaining),
        )
        assertFalse(UpdateDownloadPolicy.hasSpaceFor(0L, remaining))
    }

    @Test fun storageIsNeverBlamedOnConnection() {
        assertEquals(
            UpdateDownloadPolicy.FailureKind.STORAGE,
            UpdateDownloadPolicy.classifyFailure(
                null, "write failed: ENOSPC (No space left on device)",
            ),
        )
        // v3.53: permission is save-path, never storage.
        assertEquals(
            UpdateDownloadPolicy.FailureKind.SAVE_PATH,
            UpdateDownloadPolicy.classifyFailure(
                null, "open failed: EACCES (Permission denied)",
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.FailureKind.NETWORK,
            UpdateDownloadPolicy.classifyFailure(
                null, "Connection reset by peer",
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.FailureKind.SERVER,
            UpdateDownloadPolicy.classifyFailure(503, null),
        )
    }

    @Test fun backoffGrows() {
        assertTrue(
            UpdateDownloadPolicy.backoffMs(1) <
                UpdateDownloadPolicy.backoffMs(2),
        )
        assertTrue(
            UpdateDownloadPolicy.backoffMs(2) <
                UpdateDownloadPolicy.backoffMs(3),
        )
    }

    @Test fun completePartNeedsNoFreeSpaceMargin() {
        // v3.36: finishing a complete .part is a rename;
        // demanding 8 MB margin blocked it on a full disk.
        assertTrue(UpdateDownloadPolicy.hasSpaceFor(0L, 0L))
        assertFalse(UpdateDownloadPolicy.hasSpaceFor(0L, 1L))
    }

    @Test fun permanentRefusalStopsAtOnce() {
        for (code in listOf(400, 403, 404, 410, 301, 308)) {
            assertTrue(
                "$code",
                UpdateDownloadPolicy.isPermanentServerRefusal(code),
            )
        }
        for (code in listOf(200, 206, 408, 429, 500, 503)) {
            assertFalse(
                "$code",
                UpdateDownloadPolicy.isPermanentServerRefusal(code),
            )
        }
    }

    @Test fun wrongAssetBodyNeverMatches() {
        // A 200 error page / different file must not
        // truncate the kept .part (v3.36).
        assertFalse(
            UpdateDownloadPolicy.bodyMatchesAsset(
                200, 12_345L, at56, total, null,
            ),
        )
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                200, total, at56, total, null,
            ),
        )
        // v4.09: unknown-length 200 must not truncate
        // kept resume bytes; from zero it may write.
        assertFalse(
            UpdateDownloadPolicy.bodyMatchesAsset(
                200, -1L, at56, total, null,
            ),
        )
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                200, -1L, 0L, total, null,
            ),
        )
    }

    @Test fun wrongRangeTotalNeverAppends() {
        val header = "bytes $at56-${total - 1}/${total + 999}"
        assertFalse(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, total - at56, at56, total, header,
            ),
        )
        val good = "bytes $at56-${total - 1}/$total"
        assertTrue(
            UpdateDownloadPolicy.bodyMatchesAsset(
                206, total - at56, at56, total, good,
            ),
        )
        assertEquals(
            total - 1,
            UpdateDownloadPolicy.contentRangeEnd(good),
        )
        assertEquals(
            total,
            UpdateDownloadPolicy.contentRangeTotal(good),
        )
        assertNull(
            UpdateDownloadPolicy.contentRangeTotal("bytes */123"),
        )
    }
}
