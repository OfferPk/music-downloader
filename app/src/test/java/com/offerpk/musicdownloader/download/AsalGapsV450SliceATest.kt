package com.offerpk.musicdownloader.download

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.50 Slice A asal gaps: updater budget-park
 * boundary wake, usage first tick, cancel sweep
 * exact identity, PendingPublish asal naam + cap.
 */
class AsalGapsV450SliceATest {

    // ---- Core 1: updater budget-park boundary wake ----

    @Test fun updaterParkReasonFromGateTruths() {
        assertEquals(
            GateWakePolicy.UpdaterParkReason.WIFI,
            GateWakePolicy.updaterParkReason(
                wifiBlocked = true, budgetPaused = false,
            ),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.BUDGET,
            GateWakePolicy.updaterParkReason(
                wifiBlocked = false, budgetPaused = true,
            ),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.BOTH,
            GateWakePolicy.updaterParkReason(
                wifiBlocked = true, budgetPaused = true,
            ),
        )
        // Gate opened in the race: legacy both-wakes.
        assertEquals(
            GateWakePolicy.UpdaterParkReason.UNKNOWN,
            GateWakePolicy.updaterParkReason(
                wifiBlocked = false, budgetPaused = false,
            ),
        )
    }

    @Test fun updaterParkReasonCodecLegacySafe() {
        for (reason in GateWakePolicy.UpdaterParkReason.entries) {
            assertEquals(
                reason,
                GateWakePolicy.UpdaterParkReason.decode(
                    reason.encode(),
                ),
            )
        }
        // Park saved before the reason key existed.
        assertEquals(
            GateWakePolicy.UpdaterParkReason.UNKNOWN,
            GateWakePolicy.UpdaterParkReason.decode(null),
        )
        assertEquals(
            GateWakePolicy.UpdaterParkReason.UNKNOWN,
            GateWakePolicy.UpdaterParkReason.decode("junk"),
        )
    }

    @Test fun budgetOnlyParkArmsBoundaryNotWifiLoop() {
        val budget = GateWakePolicy.UpdaterParkReason.BUDGET
        // No UNMETERED wake: on validated Wi-Fi its
        // 60-second backstop looped into a still-PAUSE
        // budget. The boundary wake arms instead.
        assertFalse(
            GateWakePolicy.updaterWifiWakeNeeded(
                gateParked = true,
                hasPendingRecord = true,
                reason = budget,
            ),
        )
        assertTrue(
            GateWakePolicy.updaterBudgetWakeNeeded(
                gateParked = true,
                hasPendingRecord = true,
                reason = budget,
            ),
        )
        // Daily-full boundary: tonight's midnight + 5s.
        val tz = TimeZone.getTimeZone("Asia/Karachi")
        val now = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 30, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        assertEquals(
            12L * 60L * 60L * 1000L +
                GateWakePolicy.BOUNDARY_LANDING_MS,
            GateWakePolicy.budgetBoundaryDelayMs(
                nowMs = now, timeZone = tz,
                dailyFull = true, monthlyFull = false,
            ),
        )
        // Monthly-full wins: month-start, never a
        // daily wake into a still-PAUSE budget.
        assertEquals(
            36L * 60L * 60L * 1000L +
                GateWakePolicy.BOUNDARY_LANDING_MS,
            GateWakePolicy.budgetBoundaryDelayMs(
                nowMs = now, timeZone = tz,
                dailyFull = true, monthlyFull = true,
            ),
        )
    }

    @Test fun budgetParkRearmsWifiWhenLiveTruthChanges() {
        val budget = GateWakePolicy.UpdaterParkReason.BUDGET
        // Budget settings raised/removed: gate open,
        // bounded backstop resumes and clears the park.
        assertTrue(
            GateWakePolicy.updaterWifiWakeNeeded(
                gateParked = true,
                hasPendingRecord = true,
                reason = budget,
                wifiBlockedNow = false,
                budgetPausedNow = false,
            ),
        )
        // Wi-Fi gate closed since the park: Wi-Fi
        // arrival is a real release step again.
        assertTrue(
            GateWakePolicy.updaterWifiWakeNeeded(
                gateParked = true,
                hasPendingRecord = true,
                reason = budget,
                wifiBlockedNow = true,
                budgetPausedNow = true,
            ),
        )
        // Still budget-only and still paused: no loop.
        assertFalse(
            GateWakePolicy.updaterWifiWakeNeeded(
                gateParked = true,
                hasPendingRecord = true,
                reason = budget,
                wifiBlockedNow = false,
                budgetPausedNow = true,
            ),
        )
    }

    @Test fun wifiAndBothAndLegacyParksArmWifiWake() {
        for (reason in listOf(
            GateWakePolicy.UpdaterParkReason.WIFI,
            GateWakePolicy.UpdaterParkReason.BOTH,
            GateWakePolicy.UpdaterParkReason.UNKNOWN,
        )) {
            assertTrue(
                GateWakePolicy.updaterWifiWakeNeeded(
                    gateParked = true,
                    hasPendingRecord = true,
                    reason = reason,
                ),
            )
        }
        // Both/legacy also arm the boundary wake; a
        // proven Wi-Fi-only park does not.
        assertTrue(
            GateWakePolicy.updaterBudgetWakeNeeded(
                true, true,
                GateWakePolicy.UpdaterParkReason.BOTH,
            ),
        )
        assertTrue(
            GateWakePolicy.updaterBudgetWakeNeeded(
                true, true,
                GateWakePolicy.UpdaterParkReason.UNKNOWN,
            ),
        )
        assertFalse(
            GateWakePolicy.updaterBudgetWakeNeeded(
                true, true,
                GateWakePolicy.UpdaterParkReason.WIFI,
            ),
        )
    }

    @Test fun laterOrCancelDisarmsBothUpdaterWakes() {
        // Later/Cancel clear the park flag (and its
        // reason): neither wake may arm, whatever the
        // reason was. No pending record disarms too.
        for (reason in GateWakePolicy.UpdaterParkReason.entries) {
            assertFalse(
                GateWakePolicy.updaterWifiWakeNeeded(
                    gateParked = false,
                    hasPendingRecord = true,
                    reason = reason,
                ),
            )
            assertFalse(
                GateWakePolicy.updaterBudgetWakeNeeded(
                    gateParked = false,
                    hasPendingRecord = true,
                    reason = reason,
                ),
            )
            assertFalse(
                GateWakePolicy.updaterWifiWakeNeeded(
                    gateParked = true,
                    hasPendingRecord = false,
                    reason = reason,
                ),
            )
            assertFalse(
                GateWakePolicy.updaterBudgetWakeNeeded(
                    gateParked = true,
                    hasPendingRecord = false,
                    reason = reason,
                ),
            )
        }
    }

    // ---- Core 2: usage ledger first tick ----

    @Test fun freshFirstTickCountsWhole() {
        assertEquals(
            400_000L,
            DownloadDataSaver.seededFirstTickDelta(
                seedBytes = 0L, currentBytes = 400_000L,
            ),
        )
        assertEquals(
            0L,
            DownloadDataSaver.seededFirstTickDelta(
                seedBytes = 0L, currentBytes = 0L,
            ),
        )
    }

    @Test fun resumedFirstTickCountsOnlyBeyondKept() {
        // Kept .part 3 MB, first cumulative tick
        // 3.4 MB: only the new 0.4 MB counts.
        assertEquals(
            400_000L,
            DownloadDataSaver.seededFirstTickDelta(
                seedBytes = 3_000_000L,
                currentBytes = 3_400_000L,
            ),
        )
        // Tick at/below the seed: nothing new, and
        // never the drop-rule recount of kept bytes.
        assertEquals(
            0L,
            DownloadDataSaver.seededFirstTickDelta(
                seedBytes = 3_000_000L,
                currentBytes = 3_000_000L,
            ),
        )
        assertEquals(
            0L,
            DownloadDataSaver.seededFirstTickDelta(
                seedBytes = 3_000_000L,
                currentBytes = 1_000_000L,
            ),
        )
    }

    @Test fun finalFlushSeededTailNoDoubleCount() {
        // Seeded resume, no tick: tail beyond the
        // kept seed counts exactly once.
        assertEquals(
            500_000L,
            DownloadDataSaver.finalFlushDelta(
                lastBytes = 3_000_000L,
                finalBytes = 3_500_000L,
                countSeededTail = true,
            ),
        )
        // Fresh seed, no tick: already-complete file
        // spent no data — counts nothing.
        assertEquals(
            0L,
            DownloadDataSaver.finalFlushDelta(
                lastBytes = 0L,
                finalBytes = 3_500_000L,
                countSeededTail = false,
            ),
        )
        // After a tick (last past the seed) the plain
        // tail rule applies: seeded bytes never
        // double-count.
        assertEquals(
            100_000L,
            DownloadDataSaver.finalFlushDelta(
                lastBytes = 3_400_000L,
                finalBytes = 3_500_000L,
                countSeededTail = false,
            ),
        )
        // Legacy unseeded tracker: unchanged baseline.
        assertEquals(
            0L,
            DownloadDataSaver.finalFlushDelta(
                lastBytes = null, finalBytes = 3_500_000L,
            ),
        )
        // Merge shrink adds nothing.
        assertEquals(
            0L,
            DownloadDataSaver.finalFlushDelta(
                lastBytes = 3_500_000L,
                finalBytes = 3_400_000L,
                countSeededTail = true,
            ),
        )
    }

    @Test fun keptSeedOnlyOwnIdentityPartials() {
        val mine = DownloadIntegrity.OutputIdentity
            .prefix("abc123XYZ09")
        val files = listOf(
            // Own kept partial: the seed.
            "abc123XYZ09.mp3.part" to 3_000_000L,
            // Another failed job's kept partial: never.
            "otherSong99.mp3.part" to 9_000_000L,
            // Control file is not downloaded bytes.
            "abc123XYZ09.mp3.ytdl" to 500L,
            // Finished file is not a resume seed.
            "abc123XYZ09.mp3" to 4_000_000L,
        )
        assertEquals(
            3_000_000L,
            DownloadIntegrity.keptPartialSeedBytes(
                files, mine,
            ),
        )
        // No identity: fresh seed.
        assertEquals(
            0L,
            DownloadIntegrity.keptPartialSeedBytes(
                files, null,
            ),
        )
        // Merged streams seed by the largest single
        // stream partial (progress is per stream).
        val merged = listOf(
            "Title-123456789.mp4.part" to 8_000_000L,
            "Title-123456789.m4a.part" to 1_000_000L,
        )
        assertEquals(
            8_000_000L,
            DownloadIntegrity.keptPartialSeedBytes(
                merged,
                DownloadIntegrity.OutputIdentity
                    .suffixId("123456789"),
            ),
        )
        // Fragments of one stream sum.
        val frags = listOf(
            "abc123XYZ09.mp3.part-Frag0" to 1_000_000L,
            "abc123XYZ09.mp3.part-Frag1" to 2_000_000L,
        )
        assertEquals(
            3_000_000L,
            DownloadIntegrity.keptPartialSeedBytes(
                frags, mine,
            ),
        )
    }

    // ---- Core 3: cancel sweep exact identity ----

    @Test fun cancelSweepPreservesOtherFailedPartInWindow() {
        val now = 1_000_000_000_000L
        val start = now - 60_000L
        val mine = setOf(
            DownloadIntegrity.OutputIdentity
                .prefix("abc123XYZ09"),
        )
        // Another failed job's kept .part touched
        // inside this task's window: survives.
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "otherSong99.mp3.part", now - 1_000L,
                now, start, identities = mine,
            ),
        )
        // The cancelled job's own partial: cleaned.
        assertTrue(
            DownloadIntegrity.shouldSweepOnCancel(
                "abc123XYZ09.mp3.part", now - 1_000L,
                now, start, identities = mine,
            ),
        )
        assertTrue(
            DownloadIntegrity.shouldSweepOnCancel(
                "abc123XYZ09.jpg.part", now - 1_000L,
                now, start, identities = mine,
            ),
        )
        // Identity unproven (none registered): keep.
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "abc123XYZ09.mp3.part", now - 1_000L,
                now, start,
            ),
        )
        // Own identity but untouched this task (kept
        // from an earlier failure): keep for resume.
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "abc123XYZ09.mp3.part", start - 1_000L,
                now, start, identities = mine,
            ),
        )
    }

    @Test fun cancelSweepSuffixIdentityBoundaries() {
        val now = 1_000_000_000_000L
        val start = now - 60_000L
        val mine = setOf(
            DownloadIntegrity.OutputIdentity
                .suffixId("123456789"),
        )
        assertTrue(
            DownloadIntegrity.shouldSweepOnCancel(
                "My Title-123456789.mp4.part",
                now - 1_000L, now, start,
                identities = mine,
            ),
        )
        // Format-segment partial of a merged stream.
        assertTrue(
            DownloadIntegrity.shouldSweepOnCancel(
                "My Title-123456789.f137.mp4.part",
                now - 1_000L, now, start,
                identities = mine,
            ),
        )
        // A longer id containing this one: not mine.
        assertFalse(
            DownloadIntegrity.shouldSweepOnCancel(
                "My Title-9123456789.mp4.part",
                now - 1_000L, now, start,
                identities = mine,
            ),
        )
        // Prefix boundary: "song" never matches
        // "song2..." and a short token proves nothing.
        assertFalse(
            DownloadIntegrity.OutputIdentity
                .prefix("song")
                .matchesPartial("song2.mp3.part"),
        )
        assertFalse(
            DownloadIntegrity.OutputIdentity
                .prefix("ab")
                .matchesPartial("ab.mp3.part"),
        )
        // Finished audio never matches, identity or not.
        assertFalse(
            DownloadIntegrity.OutputIdentity
                .prefix("abc123XYZ09")
                .matchesPartial("abc123XYZ09.mp3"),
        )
    }

    // ---- Enh 4: PendingPublish naam + cap ----

    @Test fun pendingPublishNameRoundTrips() {
        val entry = PendingPublish.Entry(
            privatePath = "/p/Songs/abc123XYZ09.mp3",
            isVideo = false,
            categoryFolder = "Songs",
            engine = "youtube",
            atMs = 123L,
            displayName = "Mera Gaana [abc123XYZ09].mp3",
            title = "Mera Gaana",
            artist = "Fankaar",
        )
        assertEquals(
            listOf(entry),
            PendingPublish.decode(
                PendingPublish.encode(listOf(entry)),
            ),
        )
        // Tab/newline in a title sanitises instead of
        // losing the whole record.
        val messy = entry.copy(title = "A\tB\nC")
        val decoded = PendingPublish.decode(
            PendingPublish.encode(listOf(messy)),
        )
        assertEquals(1, decoded.size)
        assertEquals("A B C", decoded[0].title)
        assertEquals(entry.displayName, decoded[0].displayName)
    }

    @Test fun pendingPublishLegacyRowDecodesUnnamed() {
        val legacy = "/p/Songs/abc.mp3\t0\tSongs\tyoutube\t99"
        val decoded = PendingPublish.decode(legacy)
        assertEquals(1, decoded.size)
        assertNull(decoded[0].displayName)
        assertNull(decoded[0].title)
        assertNull(decoded[0].artist)
        assertEquals("Songs", decoded[0].categoryFolder)
    }

    @Test fun pendingPublishCapRetainsAndCountsOverflow() {
        val entries = (1..25).map { i ->
            PendingPublish.Entry(
                privatePath = "/p/$i.mp3",
                isVideo = false,
                categoryFolder = "Songs",
                engine = "youtube",
                atMs = i.toLong(),
                displayName = "Gaana $i.mp3",
                title = "Gaana $i",
            )
        }
        // Nothing silently evicted past the batch.
        val decoded = PendingPublish.decode(
            PendingPublish.encode(entries),
        )
        assertEquals(25, decoded.size)
        assertEquals(entries, decoded)
        assertEquals(5, PendingPublish.overflowCountFor(25))
        assertEquals(
            0,
            PendingPublish.overflowCountFor(
                PendingPublish.RECONCILE_BATCH,
            ),
        )
        assertEquals(0, PendingPublish.overflowCountFor(0))
        // A reconcile pass clearing its batch keeps
        // the retained overflow whole.
        val batch = entries.take(
            PendingPublish.RECONCILE_BATCH,
        )
        val merged = PendingPublish.mergeAfterReconcile(
            current = entries,
            clearedPaths = batch
                .map { it.privatePath }.toSet(),
            failed = emptyList(),
            snapshot = batch,
        )
        assertEquals(entries.drop(20), merged)
    }
}
