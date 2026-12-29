package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ai.AiAutoNetworkDecision
import com.offerpk.musicdownloader.ai.AiAutoNetworkKind
import com.offerpk.musicdownloader.ai.AiIndexPolicy
import com.offerpk.musicdownloader.ai.AiNetworkPolicy
import com.offerpk.musicdownloader.data.SettingsResetGroup
import com.offerpk.musicdownloader.data.SettingsResetPolicy
import com.offerpk.musicdownloader.data.SettingsResetResyncPolicy
import com.offerpk.musicdownloader.download.PodcastWifiWakePolicy
import com.offerpk.musicdownloader.podcast.PodcastUrduPolicy
import com.offerpk.musicdownloader.ui.AiAutoNetworkPolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.39 slice B asal gaps, Core 5-7 + one enhancement
 * candidate: captive Wi-Fi AI/Urdu gate, settings
 * reset/undo worker resync, AI index 6-hour TTL +
 * single-flight, podcast deferred Wi-Fi wake.
 * Pure policies + source anchors; no real user data,
 * no key/taste/tombstone anywhere near backup.
 */
class AsalGapsV439SliceBTest {

    private fun source(rel: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$rel"),
            File("app/src/main/java/com/offerpk/musicdownloader/$rel"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$rel"),
        )
        return candidates.firstOrNull { it.exists() }?.readText()
            ?: error("missing source $rel")
    }

    // ---- Core 5: captive Wi-Fi gate ----

    @Test fun captiveWifiIsNotValidatedUnmetered() {
        // Captive: NOT_METERED (metered=false) but the
        // internet is unvalidated -> never counts.
        assertFalse(
            AiNetworkPolicy.validatedUnmetered(
                validatedInternet = false, metered = false,
            ),
        )
        // Real Wi-Fi: validated + unmetered counts.
        assertTrue(
            AiNetworkPolicy.validatedUnmetered(
                validatedInternet = true, metered = false,
            ),
        )
        // Mobile data: validated but metered, no.
        assertFalse(
            AiNetworkPolicy.validatedUnmetered(
                validatedInternet = true, metered = true,
            ),
        )
        assertFalse(
            AiNetworkPolicy.validatedUnmetered(
                validatedInternet = false, metered = true,
            ),
        )
        // The two truths stay exact complements.
        for (validated in listOf(true, false)) {
            for (metered in listOf(true, false)) {
                assertEquals(
                    !AiNetworkPolicy.meteredOrUnknown(
                        validated, metered,
                    ),
                    AiNetworkPolicy.validatedUnmetered(
                        validated, metered,
                    ),
                )
            }
        }
    }

    @Test fun autoGateWaitsOnCaptiveManualExempt() {
        // Wi-Fi gate on + captive (metered-or-unknown):
        // automatic Podcast AI and index both wait.
        for (kind in AiAutoNetworkKind.entries) {
            assertEquals(
                AiAutoNetworkDecision.WAITING_WIFI,
                AiNetworkPolicy.decide(
                    kind = kind,
                    podcastAutoEnabled = true,
                    indexAutoEnabled = true,
                    wifiOnly = true,
                    metered = AiNetworkPolicy.meteredOrUnknown(
                        validatedInternet = false,
                        metered = false,
                    ),
                ),
            )
            // Manual tap is the user's own choice: exempt.
            assertEquals(
                AiAutoNetworkDecision.MANUAL,
                AiNetworkPolicy.decide(
                    kind = kind,
                    podcastAutoEnabled = false,
                    indexAutoEnabled = false,
                    wifiOnly = true,
                    metered = true,
                    manual = true,
                ),
            )
        }
        // UI auto policy: enabled + Wi-Fi gate + captive
        // (unmetered=false after the validated check).
        assertFalse(
            AiAutoNetworkPolicy.mayAutoNetwork(
                enabled = true, wifiOnly = true,
                unmetered = false,
            ),
        )
        assertTrue(
            AiAutoNetworkPolicy.mayAutoNetwork(
                enabled = true, wifiOnly = true,
                unmetered = true,
            ),
        )
    }

    @Test fun urduModelNeedsValidatedWifiNotCaptive() {
        // Pressed + captive: no 30 MB into a sign-in page.
        assertFalse(
            PodcastUrduPolicy.mayDownloadModel(
                userPressedDownload = true,
                unmeteredConnection =
                AiNetworkPolicy.validatedUnmetered(
                    validatedInternet = false,
                    metered = false,
                ),
            ),
        )
        // Pressed + real Wi-Fi: yes. Unpressed: never.
        assertTrue(
            PodcastUrduPolicy.mayDownloadModel(
                userPressedDownload = true,
                unmeteredConnection =
                AiNetworkPolicy.validatedUnmetered(
                    validatedInternet = true,
                    metered = false,
                ),
            ),
        )
        assertFalse(
            PodcastUrduPolicy.mayDownloadModel(
                userPressedDownload = false,
                unmeteredConnection = true,
            ),
        )
    }

    @Test fun bothCallersUseSharedValidatedTruth() {
        val privacy = source("ui/AiPrivacySettings.kt")
        assertTrue(
            privacy.contains(
                "AiNetworkPolicy.isValidatedUnmetered",
            ),
        )
        // No private NOT_METERED-only reading left.
        assertFalse(privacy.contains("NET_CAPABILITY_NOT_METERED"))
        val urdu = source("podcast/PodcastUrduController.kt")
        assertTrue(
            urdu.contains(
                "AiNetworkPolicy.isValidatedUnmetered",
            ),
        )
        assertFalse(urdu.contains("NET_CAPABILITY_NOT_METERED"))
        assertFalse(urdu.contains("ConnectivityManager"))
    }

    // ---- Core 6: reset/undo resync, both directions ----

    @Test fun aiGroupAlwaysResyncsWorker() {
        // Reset direction: switches back to defaults
        // (daily on) -> sync re-arms a cancelled worker.
        // Undo direction: back to off -> same sync call
        // cancels. The plan is unconditional for AI
        // because sync reads the resulting values itself.
        for (prefetch in listOf(true, false)) {
            val plan = SettingsResetResyncPolicy.plan(
                SettingsResetGroup.AI,
                podcastPrefetchEnabled = prefetch,
            )
            assertTrue(plan.syncAiWorker)
            assertFalse(plan.runPodcastPrefetch)
        }
    }

    @Test fun podcastGroupRunsPrefetchOnlyWhenResultingOn() {
        // Undo back to opt-in on: run the toggle trigger.
        assertTrue(
            SettingsResetResyncPolicy.plan(
                SettingsResetGroup.PODCAST_UI,
                podcastPrefetchEnabled = true,
            ).runPodcastPrefetch,
        )
        // Reset to default off: queue nothing new, and
        // already-queued episodes are never cancelled.
        val off = SettingsResetResyncPolicy.plan(
            SettingsResetGroup.PODCAST_UI,
            podcastPrefetchEnabled = false,
        )
        assertFalse(off.runPodcastPrefetch)
        assertFalse(off.syncAiWorker)
    }

    @Test fun otherGroupsResyncNothing() {
        for (group in listOf(
            SettingsResetGroup.DOWNLOADS_NETWORK,
            SettingsResetGroup.PLAYBACK,
        )) {
            val plan = SettingsResetResyncPolicy.plan(
                group, podcastPrefetchEnabled = true,
            )
            assertFalse(plan.syncAiWorker)
            assertFalse(plan.runPodcastPrefetch)
        }
    }

    @Test fun resyncWiredAfterResetAndUndoOnly() {
        val screen = source("ui/DownloadScreen.kt")
        assertTrue(
            screen.contains("SettingsResetResyncPolicy.plan"),
        )
        assertTrue(
            screen.contains(
                "AiDailySongsWork.sync(\n" +
                    "                    resetContext, " +
                    "updateExisting = true,",
            ),
        )
        assertTrue(
            screen.contains(
                "PodcastSubscriptionManager.runBacklogPrefetch()",
            ),
        )
        // The plan reads resulting settings, not snapshot.
        assertTrue(
            screen.contains(
                "settings.podcastBacklogPrefetchEnabled",
            ),
        )
        // Allow-list / snapshot privacy untouched: the
        // AI and podcast keys are still exactly the
        // resettable ones, key/taste/tombstone absent.
        assertTrue(
            SettingsResetPolicy.keysFor(SettingsResetGroup.AI)
                .contains("ai_daily_songs_enabled"),
        )
        assertTrue(
            SettingsResetPolicy.keysFor(
                SettingsResetGroup.PODCAST_UI,
            ).contains("podcast_backlog_prefetch_enabled"),
        )
        assertTrue(
            SettingsResetPolicy.allKeys.none {
                it.contains("key", ignoreCase = true) ||
                    it.contains("taste", ignoreCase = true) ||
                    it.contains("tombstone", ignoreCase = true)
            },
        )
    }

    // ---- Core 7: AI index TTL + single-flight ----

    @Test fun autoCacheFreshWithinSixHoursOnly() {
        val ttl = AiIndexPolicy.AUTO_CACHE_TTL_MS
        assertEquals(6L * 60L * 60L * 1000L, ttl)
        val now = 1_000_000_000_000L
        assertTrue(
            AiIndexPolicy.autoCacheFresh(now - 1, now, false),
        )
        assertTrue(
            AiIndexPolicy.autoCacheFresh(
                now - ttl + 1, now, false,
            ),
        )
        // Exactly six hours old is stale, and older too.
        assertFalse(
            AiIndexPolicy.autoCacheFresh(now - ttl, now, false),
        )
        assertFalse(
            AiIndexPolicy.autoCacheFresh(
                now - ttl - 1, now, false,
            ),
        )
    }

    @Test fun manualBypassesAndClockSkewIsSafe() {
        val now = 1_000_000_000_000L
        // Manual refresh never serves TTL, however fresh.
        assertFalse(
            AiIndexPolicy.autoCacheFresh(now, now, manual = true),
        )
        // Future mtime (clock set back / restored file):
        // stale, one refetch rewrites it; never pinned.
        assertFalse(
            AiIndexPolicy.autoCacheFresh(
                now + 60_000L, now, manual = false,
            ),
        )
        assertFalse(
            AiIndexPolicy.autoCacheFresh(
                now + AiIndexPolicy.AUTO_CACHE_TTL_MS * 365,
                now, manual = false,
            ),
        )
        // Absent cache: mtime 0 / negative is stale.
        assertFalse(
            AiIndexPolicy.autoCacheFresh(0L, now, false),
        )
        assertFalse(
            AiIndexPolicy.autoCacheFresh(-5L, now, false),
        )
    }

    @Test fun fetchIsSingleFlightWithTtlInsideLock() {
        val index = source("ai/AiIndex.kt")
        assertTrue(index.contains("fetchMutex.withLock"))
        assertTrue(index.contains("private val fetchMutex = Mutex()"))
        // TTL check reads the cache file mtime, inside
        // the lock (after withLock in the function), so a
        // second automatic caller sees the fresh mtime.
        val lockAt = index.indexOf("fetchMutex.withLock")
        val ttlAt = index.indexOf("autoCacheFresh(", lockAt)
        assertTrue(lockAt >= 0 && ttlAt > lockAt)
        assertTrue(index.contains("cacheFile.lastModified()"))
        // Empty cache is never pinned fresh.
        assertTrue(index.contains("hit.isNotEmpty()"))
        // Metadata only: the fetch sends an Accept header
        // and nothing else — no key, taste or tombstone.
        val fetch = index.substring(
            lockAt, index.indexOf("companion object", lockAt),
        )
        assertTrue(
            fetch.contains("\"Accept\", \"application/json\""),
        )
        assertFalse(fetch.contains("Authorization"))
        assertFalse(fetch.contains("apiKey", ignoreCase = true))
        assertFalse(fetch.contains("tombstone", ignoreCase = true))
    }

    // ---- Enhancement candidate: deferred Wi-Fi wake ----

    @Test fun wifiWakeArmsOnlyWhenSomethingDeferred() {
        assertTrue(PodcastWifiWakePolicy.shouldArm(3, 0))
        assertTrue(PodcastWifiWakePolicy.shouldArm(3, 2))
        assertFalse(PodcastWifiWakePolicy.shouldArm(3, 3))
        assertFalse(PodcastWifiWakePolicy.shouldArm(0, 0))
        assertFalse(PodcastWifiWakePolicy.shouldArm(0, 1))
    }

    @Test fun wifiWakeIsUnmeteredOneTimeKeep() {
        val manager =
            source("download/PodcastSubscriptionManager.kt")
        assertTrue(manager.contains("fun scheduleWifiWake"))
        assertTrue(manager.contains("NetworkType.UNMETERED"))
        assertTrue(
            manager.contains(
                "WIFI_WAKE_WORK, ExistingWorkPolicy.KEEP",
            ),
        )
        // No subscriptions left: the wake is cancelled
        // with the periodic and retry work.
        assertTrue(
            manager.contains(
                "workManager.cancelUniqueWork(WIFI_WAKE_WORK)",
            ),
        )
        // Armed from the due check's deferral, not from
        // manual Check now.
        assertTrue(
            manager.contains("PodcastWifiWakePolicy.shouldArm"),
        )
    }
}
