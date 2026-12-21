package com.offerpk.musicdownloader.update

import org.junit.Assert.assertEquals
import org.junit.Test

/** v3.37: installer retry reuses the APK; pending survives to Ready. */
class UpdateRecoveryV337Test {

    @Test fun retryInstallsKeptApkInsteadOfRedownloading() {
        assertEquals(
            UpdateDownloadPolicy.RetryAction.INSTALL_KEPT,
            UpdateDownloadPolicy.retryAction(
                keptInstallFileExists = true,
                hasTrustedRelease = true,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.RetryAction.INSTALL_KEPT,
            UpdateDownloadPolicy.retryAction(
                keptInstallFileExists = true,
                hasTrustedRelease = false,
            ),
        )
    }

    @Test fun retryWithoutKeptApkDownloadsOrChecks() {
        assertEquals(
            UpdateDownloadPolicy.RetryAction.DOWNLOAD,
            UpdateDownloadPolicy.retryAction(false, true),
        )
        assertEquals(
            UpdateDownloadPolicy.RetryAction.CHECK,
            UpdateDownloadPolicy.retryAction(false, false),
        )
    }

    @Test fun pendingFinalApkIsReusedAfterProcessDeath() {
        assertEquals(
            UpdateDownloadPolicy.PendingResumeAction.REUSE_FINAL,
            UpdateDownloadPolicy.pendingResumeAction(
                installedVersionCode = 139,
                pendingVersionCode = 140,
                finalFileExists = true,
            ),
        )
        assertEquals(
            UpdateDownloadPolicy.PendingResumeAction.RESUME_PART,
            UpdateDownloadPolicy.pendingResumeAction(139, 140, false),
        )
    }

    @Test fun pendingAlreadyInstalledIsDropped() {
        assertEquals(
            UpdateDownloadPolicy.PendingResumeAction.DROP_INSTALLED,
            UpdateDownloadPolicy.pendingResumeAction(140, 140, true),
        )
        assertEquals(
            UpdateDownloadPolicy.PendingResumeAction.DROP_INSTALLED,
            UpdateDownloadPolicy.pendingResumeAction(141, 140, false),
        )
    }
}
