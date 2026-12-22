package com.offerpk.musicdownloader.update

import android.app.PendingIntent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.53 install hotfix + Chief's order: the route that
 * installed v3.50 on his phone (downloaded APK handed
 * to the system installer, ACTION_VIEW + FileProvider)
 * stays the DEFAULT. The PackageInstaller session is
 * fallback only when that default launch fails, with
 * FLAG_MUTABLE on API 31-35 so its result can return.
 */
class InstallHotfixV353Test {

    @Test fun defaultRouteIsV350ProvenViewIntent() {
        assertEquals(
            InstallHotfixPolicy.InstallRoute.VIEW_INTENT,
            InstallHotfixPolicy.defaultRoute(),
        )
    }

    @Test fun sessionFallbackOnlyWhenDefaultLaunchFails() {
        assertTrue(
            InstallHotfixPolicy.shouldFallbackToSession(
                viewLaunchFailed = true,
                keptFileExists = true,
            ),
        )
        assertFalse(
            InstallHotfixPolicy.shouldFallbackToSession(
                viewLaunchFailed = false,
                keptFileExists = true,
            ),
        )
        assertFalse(
            InstallHotfixPolicy.shouldFallbackToSession(
                viewLaunchFailed = true,
                keptFileExists = false,
            ),
        )
    }

    @Test fun pendingIntentMutableOnApi31To35() {
        for (sdk in 31..35) {
            val flags =
                InstallHotfixPolicy.pendingIntentFlags(sdk)
            assertTrue(
                "sdk $sdk mutable",
                flags and PendingIntent.FLAG_MUTABLE != 0,
            )
            assertTrue(
                "sdk $sdk update-current",
                flags and PendingIntent.FLAG_UPDATE_CURRENT != 0,
            )
            assertEquals(
                "sdk $sdk not immutable",
                0,
                flags and PendingIntent.FLAG_IMMUTABLE,
            )
        }
        val old = InstallHotfixPolicy.pendingIntentFlags(30)
        assertEquals(0, old and PendingIntent.FLAG_MUTABLE)
    }
}
