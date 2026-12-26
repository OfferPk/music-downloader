package com.offerpk.musicdownloader.update

import com.offerpk.musicdownloader.update.InstallHotfixPolicy.InstallRoute
import com.offerpk.musicdownloader.update.InstallHotfixPolicy.OwnSession
import com.offerpk.musicdownloader.update.InstallHotfixPolicy.WatchdogAction
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * v3.77: Chief phone — full install, then update
 * stuck on Installing (Cancel on screen). Leftover
 * own PackageInstaller sessions queue ahead of the
 * new install; and an appeared installer with our
 * app foreground for minutes waited forever.
 */
class InstallStuckV377Test {

    @Test fun staleOwnSessionsAbandonedActiveKept() {
        val sessions = listOf(
            OwnSession(1, "com.offerpk.musicdownloader", false),
            OwnSession(2, "com.offerpk.musicdownloader", true),
            OwnSession(3, "com.other.app", false),
            OwnSession(4, null, false),
        )
        assertEquals(
            listOf(1),
            InstallHotfixPolicy.staleSessionsToAbandon(
                sessions, "com.offerpk.musicdownloader",
            ),
        )
        assertEquals(
            emptyList<Int>(),
            InstallHotfixPolicy.staleSessionsToAbandon(
                emptyList(), "com.offerpk.musicdownloader",
            ),
        )
    }

    @Test fun appearedBackgroundWaitsForegroundBoundFails() {
        // Installer on top (we are background): wait
        // inside the absolute bound.
        assertEquals(
            WatchdogAction.WAIT,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 300_000L,
                appForeground = false,
                fallbackUsed = false,
                installerAppeared = true,
            ),
        )
        // Foreground but inside the bound: still wait.
        assertEquals(
            WatchdogAction.WAIT,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT, 60_000L,
                appForeground = true,
                fallbackUsed = false,
                installerAppeared = true,
            ),
        )
        // Foreground past the bound, no result: fail
        // honestly to Retry, never stack a second.
        for (route in InstallRoute.entries) {
            assertEquals(
                WatchdogAction.FAIL,
                InstallHotfixPolicy.watchdogAction(
                    route,
                    InstallHotfixPolicy
                        .APPEARED_FOREGROUND_FAIL_MS,
                    appForeground = true,
                    fallbackUsed = false,
                    installerAppeared = true,
                ),
            )
        }
    }

    @Test fun absoluteBoundAndReconcileAge() {
        assertEquals(
            WatchdogAction.FAIL,
            InstallHotfixPolicy.watchdogAction(
                InstallRoute.VIEW_INTENT,
                InstallHotfixPolicy.APPEARED_ABSOLUTE_FAIL_MS,
                appForeground = false,
                fallbackUsed = false,
                installerAppeared = true,
            ),
        )
        assertEquals(
            true,
            InstallHotfixPolicy.attemptStillInstalling(
                1_000L, 1_000L + 60_000L,
            ),
        )
        assertEquals(
            false,
            InstallHotfixPolicy.attemptStillInstalling(
                1_000L,
                1_000L +
                    InstallHotfixPolicy.APPEARED_ABSOLUTE_FAIL_MS,
            ),
        )
        assertEquals(
            false,
            InstallHotfixPolicy.attemptStillInstalling(0L, 5_000L),
        )
    }

    @Test fun defaultRouteStillV350ViewIntent() {
        assertEquals(
            InstallRoute.VIEW_INTENT,
            InstallHotfixPolicy.defaultRoute(),
        )
    }
}
