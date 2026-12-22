package com.offerpk.musicdownloader.update

import com.offerpk.musicdownloader.update.InstallHotfixPolicy.InstallRoute
import com.offerpk.musicdownloader.update.InstallHotfixPolicy.WatchdogAction
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v3.55: Chief phone — v3.54 downloaded, Update tapped,
 * "Installing" stuck, never installed. Default route
 * was still the v3.50 ACTION_VIEW handoff; it died
 * silently after startActivity succeeded and nothing
 * timed out. Watchdog: foreground silence past the
 * bound falls back once, then fails honestly.
 */
class InstallWatchdogV355Test {

    @Test fun viewSilenceForegroundFallsBackOnce() {
        assertEquals(
            WatchdogAction.WAIT,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 11_999L,
                appForeground = true, fallbackUsed = false,
            ),
        )
        assertEquals(
            WatchdogAction.FALLBACK_TO_SESSION,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 12_000L,
                appForeground = true, fallbackUsed = false,
            ),
        )
        assertEquals(
            WatchdogAction.FAIL,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 60_000L,
                appForeground = true, fallbackUsed = true,
            ),
        )
    }

    @Test fun backgroundedInstallerAlwaysWaits() {
        for (route in InstallRoute.entries) {
            assertEquals(
                WatchdogAction.WAIT,
                InstallHotfixPolicy.watchdogAction(
                    route, 3_600_000L,
                    appForeground = false,
                    fallbackUsed = false,
                ),
            )
        }
    }

    @Test fun sessionSilenceFailsHonestly() {
        assertEquals(
            WatchdogAction.WAIT,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.SESSION, 44_999L,
                appForeground = true, fallbackUsed = true,
            ),
        )
        assertEquals(
            WatchdogAction.FAIL,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.SESSION, 45_000L,
                appForeground = true, fallbackUsed = true,
            ),
        )
    }

    @Test fun returnWithoutInstallFallsBackOnce() {
        assertEquals(
            WatchdogAction.FALLBACK_TO_SESSION,
            InstallHotfixPolicy.returnAction(
                InstallRoute.VIEW_INTENT, false,
            ),
        )
        assertEquals(
            WatchdogAction.FAIL,
            InstallHotfixPolicy.returnAction(
                InstallRoute.VIEW_INTENT, true,
            ),
        )
        assertEquals(
            WatchdogAction.FAIL,
            InstallHotfixPolicy.returnAction(
                InstallRoute.SESSION, true,
            ),
        )
    }

    @Test fun defaultRouteStillV350ViewIntent() {
        assertEquals(
            InstallRoute.VIEW_INTENT,
            InstallHotfixPolicy.defaultRoute(),
        )
    }
}
