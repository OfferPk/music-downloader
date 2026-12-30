package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.data.SettingsResetGroup
import com.offerpk.musicdownloader.data.SettingsResetPolicy
import com.offerpk.musicdownloader.download.PodcastDownloadStatus
import com.offerpk.musicdownloader.download.PodcastEpisode
import com.offerpk.musicdownloader.download.PodcastEpisodePlanner
import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioHealPolicy
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.ui.RadioPlaybackPolicy
import com.offerpk.musicdownloader.ui.RadioPlaybackUiState
import com.offerpk.musicdownloader.ui.SleepCombinedPolicy
import com.offerpk.musicdownloader.ui.SleepTimerPolicy
import com.offerpk.musicdownloader.ui.SleepTimerRestoreDecision
import com.offerpk.musicdownloader.ui.restoreDecision
import com.offerpk.musicdownloader.update.UpdateState
import com.offerpk.musicdownloader.update.UpdaterLanePolicy
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v4.38 Slice B asal gaps: radio favourite heal in the
 * service (Core 2), updater foreground lane (Core 3),
 * combined sleep (Core 4), podcast move-to-front
 * planner (Core 7), radio buffering truth
 * (Enhancement 1). Pure decisions + wiring guards.
 */
class AsalGapsV438SliceBTest {

    private fun source(path: String): String {
        val candidates = listOf(
            File(path),
            File("app/$path"),
            File("../app/$path"),
        )
        return candidates.firstOrNull { it.exists() }
            ?.readText() ?: error("missing source $path")
    }

    private fun station(
        uuid: String,
        url: String,
        name: String = "Station",
    ) = RadioStation(
        uuid = uuid, name = name, country = "PK",
        tags = "", language = "urdu", streamUrl = url,
        favicon = null, bitrate = 64, codec = "MP3",
        votes = 1,
    )

    // ---- Core 2: radio heal policy ----

    @Test
    fun healFavouriteMatchedByUuidOrDeadUrlOnly() {
        val favourite = station(
            "abc", "https://example.com/dead",
        )
        val other = station(
            "xyz", "https://example.com/other",
        )
        val favourites = listOf(other, favourite)
        assertEquals(
            favourite,
            RadioHealPolicy.favouriteForError(
                favourites, "radio:abc",
                "https://example.com/dead",
            ),
        )
        // Same stream saved under a different uuid:
        // the dead URL still names the favourite.
        assertEquals(
            favourite,
            RadioHealPolicy.favouriteForError(
                favourites, "radio:played-uuid",
                "https://example.com/dead",
            ),
        )
        // Browse/recent station: never heals.
        assertNull(
            RadioHealPolicy.favouriteForError(
                favourites, "radio:browse",
                "https://example.com/browse",
            ),
        )
        // Not radio at all: never heals.
        assertNull(
            RadioHealPolicy.favouriteForError(
                favourites, "42",
                "https://example.com/dead",
            ),
        )
        // Uuid-less favourite cannot be fetched.
        assertNull(
            RadioHealPolicy.favouriteForError(
                listOf(
                    station("", "https://example.com/dead"),
                ),
                "radio:url-1",
                "https://example.com/dead",
            ),
        )
    }

    @Test
    fun healApplyRevalidatesItemUriAndPlayIntent() {
        val healed = station(
            "abc", "https://example.com/live",
        )
        assertEquals(
            RadioHealPolicy.ApplyAction.PLAY_HEALED,
            RadioHealPolicy.applyAction(
                "radio:abc", "https://example.com/dead",
                "radio:abc", "https://example.com/dead",
                healed, playWhenReady = true,
            ),
        )
        // Paused during the fetch: healed in place,
        // never force-played.
        assertEquals(
            RadioHealPolicy.ApplyAction.STAY_PAUSED_HEALED,
            RadioHealPolicy.applyAction(
                "radio:abc", "https://example.com/dead",
                "radio:abc", "https://example.com/dead",
                healed, playWhenReady = false,
            ),
        )
        // Station switched during the fetch: the
        // player is never hijacked.
        assertEquals(
            RadioHealPolicy.ApplyAction.MERGE_ONLY,
            RadioHealPolicy.applyAction(
                "radio:abc", "https://example.com/dead",
                "radio:xyz", "https://example.com/other",
                healed, playWhenReady = true,
            ),
        )
        // Directory still lists the dead URL: no loop.
        assertEquals(
            RadioHealPolicy.ApplyAction.MERGE_ONLY,
            RadioHealPolicy.applyAction(
                "radio:abc", "https://example.com/dead",
                "radio:abc", "https://example.com/dead",
                station("abc", "https://example.com/dead"),
                playWhenReady = true,
            ),
        )
        assertEquals(
            RadioHealPolicy.ApplyAction.MERGE_ONLY,
            RadioHealPolicy.applyAction(
                "radio:abc", "https://example.com/dead",
                "radio:abc", "https://example.com/dead",
                null, playWhenReady = true,
            ),
        )
    }

    @Test
    fun healOneAttemptPerDeadUrlBounded() {
        val favourite = station(
            "abc", "https://example.com/dead",
        )
        // Dead-stream codes heal; network loss does not
        // burn the attempt.
        for (code in listOf(2003, 2004, 2005)) {
            assertTrue(
                RadioBrowser.shouldHealFavourite(
                    favourite, true, emptySet(), code,
                ),
            )
        }
        for (code in listOf(2001, 2002, 1000)) {
            assertFalse(
                RadioBrowser.shouldHealFavourite(
                    favourite, true, emptySet(), code,
                ),
            )
        }
        var attempted = emptySet<String>()
        repeat(30) { i ->
            attempted = RadioBrowser.rememberHealAttempt(
                attempted, "uuid-$i|https://x/$i",
            )
        }
        // v4.52 Core 10: cap is 200 hashed keys now;
        // old URL keys migrate, URL never stored.
        assertEquals(30, attempted.size)
        assertTrue(
            "uuid-0|" + RadioBrowser.sha256Hex(
                "https://x/0",
            ) in attempted,
        )
        assertTrue(
            "uuid-29|" + RadioBrowser.sha256Hex(
                "https://x/29",
            ) in attempted,
        )
        assertTrue(attempted.none { "https://" in it })
    }

    @Test
    fun healedStationKeepsFavouriteIdentity() {
        val favourite = station(
            "abc", "https://example.com/dead", "My FM",
        )
        val healed = station(
            "abc", "https://example.com/live", "Directory",
        ).copy(bitrate = 128, codec = "AAC")
        val merged = RadioHealPolicy.healedStation(
            favourite, healed,
        )
        assertEquals("My FM", merged.name)
        assertEquals("https://example.com/live", merged.streamUrl)
        assertEquals(128, merged.bitrate)
        assertEquals("AAC", merged.codec)
    }

    @Test
    fun healWiringServiceOwnsScreenDoesNot() {
        val service = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "playback/PlaybackService.kt",
        )
        assertTrue(service.contains("maybeHealRadioStation"))
        assertTrue(service.contains("RadioHealPolicy"))
        assertTrue(service.contains("replaceMediaItem"))
        assertTrue(
            service.contains("EXTRA_RADIO_HEALED_STREAM_URL"),
        )
        val screen = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/ToolsStudioNewScreens.kt",
        )
        assertFalse(screen.contains("shouldHealFavourite"))
        assertFalse(screen.contains("fetchByUuid"))
    }

    // ---- Enhancement 1: buffering truth ----

    @Test
    fun radioBufferingTruth() {
        // Paused while buffering reads Paused.
        assertEquals(
            RadioPlaybackUiState.PAUSED,
            RadioPlaybackPolicy.state(
                true, RadioPlaybackPolicy.STATE_BUFFERING,
                isPlaying = false, hasError = false,
                everReady = true,
            ),
        )
        // First connect reads Connecting (LOADING).
        assertEquals(
            RadioPlaybackUiState.LOADING,
            RadioPlaybackPolicy.state(
                true, RadioPlaybackPolicy.STATE_BUFFERING,
                isPlaying = true, hasError = false,
                everReady = false,
            ),
        )
        // Rebuffer after READY reads Buffering.
        assertEquals(
            RadioPlaybackUiState.BUFFERING,
            RadioPlaybackPolicy.state(
                true, RadioPlaybackPolicy.STATE_BUFFERING,
                isPlaying = true, hasError = false,
                everReady = true,
            ),
        )
        // Error still wins over every buffering face.
        assertEquals(
            RadioPlaybackUiState.FAILED,
            RadioPlaybackPolicy.state(
                true, RadioPlaybackPolicy.STATE_BUFFERING,
                isPlaying = true, hasError = true,
                everReady = true,
            ),
        )
    }

    // ---- Core 3: updater lane policy ----

    @Test
    fun updaterLaneStatusAndCancelGeneration() {
        val downloading = UpdateState.Downloading(
            percent = 42, doneBytes = 42L,
            totalBytes = 100L, versionName = "4.38",
        )
        val status = UpdaterLanePolicy.statusFor(
            downloading, generation = 7,
        )
        assertEquals(7, status?.generation)
        assertEquals(42, status?.percent)
        assertEquals("4.38", status?.versionName)
        assertNull(
            UpdaterLanePolicy.statusFor(
                UpdateState.Idle, generation = 7,
            ),
        )
        assertNull(
            UpdaterLanePolicy.statusFor(
                UpdateState.UpToDate, generation = 7,
            ),
        )
        // Cancel applies only to its own generation,
        // only while really downloading.
        assertTrue(
            UpdaterLanePolicy.cancelApplies(
                7, 7, downloading,
            ),
        )
        assertFalse(
            UpdaterLanePolicy.cancelApplies(
                6, 7, downloading,
            ),
        )
        assertFalse(
            UpdaterLanePolicy.cancelApplies(
                7, 7, UpdateState.Idle,
            ),
        )
    }

    @Test
    fun updaterLaneForegroundOnlyStartAndPark() {
        assertEquals(
            UpdaterLanePolicy.StartDecision
                .START_LANE_AND_TRANSFER,
            UpdaterLanePolicy.startDecision(
                appForeground = true,
            ),
        )
        assertEquals(
            UpdaterLanePolicy.StartDecision
                .PARK_UNTIL_FOREGROUND,
            UpdaterLanePolicy.startDecision(
                appForeground = false,
            ),
        )
        assertEquals(
            UpdaterLanePolicy.ParkAction.FAIL_WITH_RETRY,
            UpdaterLanePolicy.parkAction(
                manualOverride = true,
            ),
        )
        assertEquals(
            UpdaterLanePolicy.ParkAction.PARK_QUIETLY,
            UpdaterLanePolicy.parkAction(
                manualOverride = false,
            ),
        )
    }

    @Test
    fun updaterLaneWiring() {
        val service = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/DownloadService.kt",
        )
        assertTrue(service.contains("UpdateViewModel.laneStatus"))
        assertTrue(service.contains("ACTION_CANCEL_UPDATE"))
        assertTrue(service.contains("requestLaneCancel"))
        assertTrue(
            service.contains("R.string.notif_cancel_update"),
        )
        val vm = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "update/UpdateViewModel.kt",
        )
        assertTrue(vm.contains("startForegroundService"))
        assertTrue(vm.contains("PARK_UNTIL_FOREGROUND"))
        assertTrue(vm.contains("foregroundParkedRelease"))
        assertTrue(vm.contains("cancelFromNotification"))
    }

    // ---- Core 4: combined sleep ----

    @Test
    fun combinedSleepExpiryTruth() {
        assertEquals(
            SleepCombinedPolicy.ExpiryAction
                .HAND_TO_END_OF_TRACK,
            SleepCombinedPolicy.expiryAction(
                finishTrack = true, hasLibraryTrack = true,
            ),
        )
        // Radio/podcast/preview pause at expiry.
        assertEquals(
            SleepCombinedPolicy.ExpiryAction.PAUSE,
            SleepCombinedPolicy.expiryAction(
                finishTrack = true, hasLibraryTrack = false,
            ),
        )
        assertEquals(
            SleepCombinedPolicy.ExpiryAction.PAUSE,
            SleepCombinedPolicy.expiryAction(
                finishTrack = false, hasLibraryTrack = true,
            ),
        )
        // No duration fade when the track will finish;
        // fade when expiry really pauses.
        assertFalse(
            SleepCombinedPolicy.fadeDuringDuration(
                finishTrack = true, hasLibraryTrack = true,
            ),
        )
        assertTrue(
            SleepCombinedPolicy.fadeDuringDuration(
                finishTrack = true, hasLibraryTrack = false,
            ),
        )
        assertTrue(
            SleepCombinedPolicy.fadeDuringDuration(
                finishTrack = false, hasLibraryTrack = true,
            ),
        )
    }

    @Test
    fun combinedSleepToggleAndExtend() {
        assertEquals(
            SleepCombinedPolicy.ToggleAction.SET_COMBINED_FLAG,
            SleepCombinedPolicy.toggleAction(
                hasDuration = true,
                endOfTrackWatcherActive = false,
                enabled = true,
            ),
        )
        assertEquals(
            SleepCombinedPolicy.ToggleAction
                .ARM_END_OF_TRACK_ALONE,
            SleepCombinedPolicy.toggleAction(
                hasDuration = false,
                endOfTrackWatcherActive = false,
                enabled = true,
            ),
        )
        assertEquals(
            SleepCombinedPolicy.ToggleAction
                .CANCEL_END_OF_TRACK_ALONE,
            SleepCombinedPolicy.toggleAction(
                hasDuration = false,
                endOfTrackWatcherActive = true,
                enabled = false,
            ),
        )
        assertEquals(
            SleepCombinedPolicy.ToggleAction.NONE,
            SleepCombinedPolicy.toggleAction(
                hasDuration = false,
                endOfTrackWatcherActive = false,
                enabled = false,
            ),
        )
        // Combined extends; watcher alone does not.
        assertTrue(
            SleepCombinedPolicy.extendAllowed(
                hasDuration = true,
                endOfTrackWatcherActive = false,
            ),
        )
        assertFalse(
            SleepCombinedPolicy.extendAllowed(
                hasDuration = false,
                endOfTrackWatcherActive = true,
            ),
        )
        assertFalse(
            SleepCombinedPolicy.extendAllowed(
                hasDuration = true,
                endOfTrackWatcherActive = true,
            ),
        )
    }

    @Test
    fun combinedSleepFlagPersistsWithDeadline() {
        val now = 1_000_000L
        assertEquals(
            SleepTimerRestoreDecision.Rearm(
                20L * 60_000L, 30L * 60_000L,
                finishTrack = true,
            ),
            SleepTimerPolicy.restoreDecision(
                deadlineMs = now + 20L * 60_000L,
                totalMs = 30L * 60_000L,
                nowMs = now,
                finishTrack = true,
            ),
        )
        // Orphaned flag with no timer clears.
        assertEquals(
            SleepTimerRestoreDecision.Clear,
            SleepTimerPolicy.restoreDecision(
                0L, 0L, now, finishTrack = true,
            ),
        )
        // Expired combined timer clears, never pauses.
        assertEquals(
            SleepTimerRestoreDecision.Clear,
            SleepTimerPolicy.restoreDecision(
                deadlineMs = now - 1L,
                totalMs = 30L * 60_000L,
                nowMs = now,
                finishTrack = true,
            ),
        )
    }

    @Test
    fun sleepFlagResetGroupDeadlineNever() {
        assertTrue(
            "sleep_timer_finish_track_v1" in
                SettingsResetPolicy.keysFor(
                    SettingsResetGroup.PLAYBACK,
                ),
        )
        assertTrue(
            "sleep_timer_deadline_ms_v1" in
                SettingsResetPolicy.neverKeys,
        )
        assertTrue(
            "sleep_timer_total_ms_v1" in
                SettingsResetPolicy.neverKeys,
        )
        assertTrue(
            SettingsResetPolicy.allKeys
                .intersect(SettingsResetPolicy.neverKeys)
                .isEmpty(),
        )
    }

    // ---- Core 7: podcast move-to-front ----

    private fun episode(
        id: String,
        status: PodcastDownloadStatus,
        autoWifiOnly: Boolean = false,
        scheduleOverride: Boolean = false,
        autoQueued: Boolean = false,
    ) = PodcastEpisode(
        id = id, url = "https://example.com/$id",
        title = id, status = status,
        autoWifiOnly = autoWifiOnly,
        scheduleOverride = scheduleOverride,
        autoQueued = autoQueued,
    )

    @Test
    fun podcastMoveQueuedToFrontOrderAndGates() {
        val done = episode(
            "done", PodcastDownloadStatus.DOWNLOADED,
        )
        val first = episode(
            "first", PodcastDownloadStatus.QUEUED,
        )
        val held = episode(
            "held", PodcastDownloadStatus.WAITING_WIFI,
            autoWifiOnly = true, autoQueued = true,
        )
        val episodes = listOf(done, first, held)
        val moved = PodcastEpisodePlanner
            .moveQueuedToFront(episodes, "held")
        // First waiting now; downloaded row unmoved;
        // status and gate flags byte-identical.
        assertEquals(
            listOf("done", "held", "first"),
            moved.map { it.id },
        )
        assertEquals(held, moved[1])
        // nextToDownload reaches it first on Wi-Fi…
        assertEquals(
            "held",
            PodcastEpisodePlanner.nextToDownload(
                moved, wifiOnly = false, metered = false,
            )?.id,
        )
        // …but its Wi-Fi-only gate still holds on
        // metered data: the next eligible episode is
        // reached instead, nothing bypassed.
        assertEquals(
            "first",
            PodcastEpisodePlanner.nextToDownload(
                moved, wifiOnly = false, metered = true,
            )?.id,
        )
    }

    @Test
    fun podcastMoveQueuedToFrontNoOps() {
        val first = episode(
            "first", PodcastDownloadStatus.QUEUED,
        )
        val second = episode(
            "second", PodcastDownloadStatus.QUEUED,
        )
        val downloading = episode(
            "now", PodcastDownloadStatus.DOWNLOADING,
        )
        val failed = episode(
            "bad", PodcastDownloadStatus.FAILED,
        )
        val episodes = listOf(downloading, first, second, failed)
        // Already first waiting: same instance.
        assertSame(
            episodes,
            PodcastEpisodePlanner.moveQueuedToFront(
                episodes, "first",
            ),
        )
        // Downloading / failed / unknown: unchanged.
        assertSame(
            episodes,
            PodcastEpisodePlanner.moveQueuedToFront(
                episodes, "now",
            ),
        )
        assertSame(
            episodes,
            PodcastEpisodePlanner.moveQueuedToFront(
                episodes, "bad",
            ),
        )
        assertSame(
            episodes,
            PodcastEpisodePlanner.moveQueuedToFront(
                episodes, "missing",
            ),
        )
        // Second moves ahead of first, behind nothing
        // else; the downloading episode keeps its place.
        assertEquals(
            listOf("now", "second", "first", "bad"),
            PodcastEpisodePlanner.moveQueuedToFront(
                episodes, "second",
            ).map { it.id },
        )
    }

    @Test
    fun podcastMoveManagerApiWiring() {
        val manager = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "download/PodcastDownloadManager.kt",
        )
        assertTrue(
            manager.contains("fun moveQueuedEpisodeToFront"),
        )
        assertTrue(manager.contains("moveQueuedToFront"))
    }

    // ---- Strings parity for Slice B keys ----

    @Test
    fun sliceBStringsInBothLocales() {
        val en = source("src/main/res/values/strings.xml")
        val ur = source("src/main/res/values-ur/strings.xml")
        for (key in listOf(
            "radio_buffering",
            "sleep_finish_track",
            "sleep_finish_track_desc",
            "sleep_combined_label",
            "notif_cancel_update",
            "err_update_foreground_parked",
        )) {
            assertTrue(key, en.contains("name=\"$key\""))
            assertTrue(key, ur.contains("name=\"$key\""))
        }
    }
}
