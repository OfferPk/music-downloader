package com.offerpk.musicdownloader.update

import com.offerpk.musicdownloader.update.InstallHotfixPolicy.InstallRoute
import com.offerpk.musicdownloader.update.InstallHotfixPolicy.WatchdogAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * v3.57: Chief phone — v3.56 downloaded, update
 * tapped, "Installing" dialog stuck with the app's
 * own Installing dialog behind it. The v3.55
 * watchdog ignored that an installer had already
 * appeared: a brief resume between installer stages
 * (or the resume handler, or the receiver) could
 * auto-launch a second installer over the live
 * first one, and two installs of the same package
 * stacked and stuck. Single-flight: once an
 * installer has appeared, nothing auto-launches
 * again for that attempt.
 */
class InstallSingleFlightV357Test {

    @Test fun appearedInstallerNeverStacksSecond() {
        for (route in InstallRoute.entries) {
            for (fallbackUsed in listOf(false, true)) {
                // Even foreground, even long past every
                // bound: wait, never fall back, never
                // fail under a possibly-live installer.
                assertEquals(
                    WatchdogAction.WAIT,
                    InstallHotfixPolicy.watchdogAction(
                        route, 3_600_000L,
                        appForeground = true,
                        fallbackUsed = fallbackUsed,
                        installerAppeared = true,
                    ),
                )
            }
        }
    }

    @Test fun neverAppearedViewStillFallsBackOnce() {
        // The v3.54 dead handoff keeps its rescue:
        // installer never appeared + foreground
        // silence past the bound = session fallback.
        assertEquals(
            WatchdogAction.FALLBACK_TO_SESSION,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 12_000L,
                appForeground = true,
                fallbackUsed = false,
                installerAppeared = false,
            ),
        )
    }

    @Test fun neverAppearedSessionFailsToRetry() {
        assertEquals(
            WatchdogAction.FAIL,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.SESSION, 45_000L,
                appForeground = true,
                fallbackUsed = true,
                installerAppeared = false,
            ),
        )
    }

    @Test fun resumeNeverAutoLaunches() {
        for (route in InstallRoute.entries) {
            for (fallbackUsed in listOf(false, true)) {
                assertEquals(
                    WatchdogAction.FAIL,
                    InstallHotfixPolicy.returnAction(
                        route, fallbackUsed,
                    ),
                )
            }
        }
    }

    @Test fun receiverNeverAutoLaunches() {
        assertFalse(
            InstallHotfixPolicy.receiverAutoLaunchesInstaller(),
        )
    }

    @Test fun defaultRouteStillV350ViewIntent() {
        assertEquals(
            InstallRoute.VIEW_INTENT,
            InstallHotfixPolicy.defaultRoute(),
        )
    }
}
