package com.offerpk.musicdownloader.update

import com.offerpk.musicdownloader.update.InstallHotfixPolicy.InstallRoute
import com.offerpk.musicdownloader.update.InstallHotfixPolicy.WatchdogAction
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v3.92 urgent installer hotfix (Chief v3.80 phone). */
class InstallerHotfixV392Test {

    @Test fun briefReturnAfterLongInstallDoesNotFail() {
        // Installer on top 4 minutes, user back in app
        // for 5 seconds: still installing, WAIT.
        assertEquals(
            WatchdogAction.WAIT,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 240_000L,
                appForeground = true,
                fallbackUsed = false,
                installerAppeared = true,
                foregroundContinuousMs = 5_000L,
            ),
        )
        // Continuous foreground past bound: honest FAIL.
        assertEquals(
            WatchdogAction.FAIL,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 400_000L,
                appForeground = true,
                fallbackUsed = false,
                installerAppeared = true,
                foregroundContinuousMs =
                    InstallHotfixPolicy
                        .APPEARED_FOREGROUND_FAIL_MS,
            ),
        )
        // Absolute bound is 15 minutes now.
        assertEquals(
            900_000L,
            InstallHotfixPolicy.APPEARED_ABSOLUTE_FAIL_MS,
        )
        assertEquals(
            WatchdogAction.WAIT,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 700_000L,
                appForeground = false,
                fallbackUsed = false,
                installerAppeared = true,
                foregroundContinuousMs = 0L,
            ),
        )
    }

    @Test fun retryWaitsWhileInstallMayBeLive() {
        val now = 1_000_000L
        assertTrue(
            InstallHotfixPolicy.retryMustWait(
                now - 60_000L, now,
                installerAppeared = true,
                definitiveFailure = false,
            ),
        )
        // Receiver said failure: Retry may launch.
        assertFalse(
            InstallHotfixPolicy.retryMustWait(
                now - 60_000L, now,
                installerAppeared = true,
                definitiveFailure = true,
            ),
        )
        // Past absolute bound: Retry may launch.
        assertFalse(
            InstallHotfixPolicy.retryMustWait(
                now - 901_000L, now,
                installerAppeared = true,
                definitiveFailure = false,
            ),
        )
        assertFalse(
            InstallHotfixPolicy.retryMustWait(
                0L, now,
                installerAppeared = true,
                definitiveFailure = false,
            ),
        )
    }

    @Test fun installSpaceTruth() {
        assertTrue(
            InstallHotfixPolicy.installSpaceOk(
                50_000_000L, 47_729_589L,
            ),
        )
        assertFalse(
            InstallHotfixPolicy.installSpaceOk(
                10_000_000L, 47_729_589L,
            ),
        )
        assertTrue(
            InstallHotfixPolicy.installSpaceOk(0L, 0L),
        )
    }

    @Test fun keptApkInFilesDirWiring() {
        fun find(relative: String): File {
            var dir: File? = File(".").absoluteFile
            repeat(10) {
                val base = dir ?: return@repeat
                for (c in listOf(
                    File(base, relative),
                    File(base, "app/$relative"),
                )) {
                    if (c.isFile) return c
                }
                dir = base.parentFile
            }
            error("not found $relative")
        }
        val vm = find(
            "src/main/java/com/offerpk/musicdownloader/" +
                "update/UpdateViewModel.kt",
        ).readText()
        assertTrue(
            vm.contains(
                "File(context.filesDir, \"updates\")",
            ),
        )
        // Resume handler never fails the attempt.
        val resume = vm.substringAfter("fun onAppResumed()")
            .substringBefore("Fallback only")
        assertFalse(resume.contains("installFailed"))
        // Manual route + landed poll + space check.
        assertTrue(vm.contains("fun manualInstall()"))
        assertTrue(vm.contains("installSpaceOk"))
        assertTrue(
            vm.contains("installedVersionCode"),
        )
        // Proven ACTION_VIEW route stays default.
        assertEquals(
            InstallRoute.VIEW_INTENT,
            InstallHotfixPolicy.defaultRoute(),
        )
    }
}
