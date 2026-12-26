package com.offerpk.musicdownloader.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Download scheduler planning (v2.74): windows, quiet hours,
 * Wi-Fi/charging conditions, manual override and song/podcast
 * scope. Pure policy only — persistence and WorkManager wake
 * are exercised through the existing pending/episode stores.
 */
class DownloadSchedulerTest {

    private fun config(
        enabled: Boolean = true,
        start: Int = 22 * 60,
        end: Int = 6 * 60,
        quiet: Boolean = false,
        quietStart: Int = 23 * 60,
        quietEnd: Int = 7 * 60,
        wifi: Boolean = false,
        charging: Boolean = false,
        scope: ScheduleScope = ScheduleScope.BOTH,
    ) = ScheduleConfig(
        enabled = enabled,
        windowStartMinute = start,
        windowEndMinute = end,
        quietEnabled = quiet,
        quietStartMinute = quietStart,
        quietEndMinute = quietEnd,
        requireWifi = wifi,
        requireCharging = charging,
        scope = scope,
    )

    private fun evaluate(
        config: ScheduleConfig,
        minute: Int,
        kind: ScheduleKind = ScheduleKind.SONG,
        unmetered: Boolean = true,
        charging: Boolean = true,
        override: Boolean = false,
    ) = DownloadScheduler.evaluate(
        config, kind, minute, unmetered, charging, override,
    )

    @Test
    fun disabledAlwaysAllows() {
        val status = evaluate(config(enabled = false), 12 * 60)
        assertEquals(ScheduleDecision.ALLOW, status.decision)
        assertNull(status.reason)
    }

    @Test
    fun overnightWindowWrapsPastMidnight() {
        val c = config()
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(c, 22 * 60).decision,
        )
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(c, 23 * 60 + 59).decision,
        )
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(c, 0).decision,
        )
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(c, 5 * 60 + 59).decision,
        )
        // End is exclusive.
        val atEnd = evaluate(c, 6 * 60)
        assertEquals(ScheduleDecision.WAIT, atEnd.decision)
        assertEquals(
            ScheduleWaitReason.OUTSIDE_WINDOW, atEnd.reason,
        )
        assertEquals(
            ScheduleDecision.WAIT,
            evaluate(c, 12 * 60).decision,
        )
        assertEquals(
            ScheduleDecision.WAIT,
            evaluate(c, 21 * 60 + 59).decision,
        )
    }

    @Test
    fun sameDayWindowAndAllDayWindow() {
        val day = config(start = 9 * 60, end = 17 * 60)
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(day, 9 * 60).decision,
        )
        assertEquals(
            ScheduleDecision.WAIT,
            evaluate(day, 17 * 60).decision,
        )
        assertEquals(
            ScheduleDecision.WAIT,
            evaluate(day, 8 * 60 + 59).decision,
        )
        val allDay = config(start = 8 * 60, end = 8 * 60)
        for (minute in listOf(0, 8 * 60, 12 * 60, 23 * 60 + 59)) {
            assertEquals(
                ScheduleDecision.ALLOW,
                evaluate(allDay, minute).decision,
            )
        }
    }

    @Test
    fun quietHoursBlockInsideWindow() {
        val c = config(quiet = true)
        // 23:30 is inside the 22:00-06:00 window but quiet.
        val quiet = evaluate(c, 23 * 60 + 30)
        assertEquals(ScheduleDecision.WAIT, quiet.decision)
        assertEquals(ScheduleWaitReason.QUIET_HOURS, quiet.reason)
        // 22:30 is inside the window and before quiet hours.
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(c, 22 * 60 + 30).decision,
        )
        // Quiet off: the same minute is allowed.
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(config(quiet = false), 23 * 60 + 30).decision,
        )
    }

    @Test
    fun wifiAndChargingConditionsWait() {
        val wifi = config(wifi = true)
        val noWifi = evaluate(wifi, 23 * 60, unmetered = false)
        assertEquals(ScheduleDecision.WAIT, noWifi.decision)
        assertEquals(ScheduleWaitReason.WAITING_WIFI, noWifi.reason)
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(wifi, 23 * 60, unmetered = true).decision,
        )

        val charging = config(charging = true)
        val notCharging = evaluate(
            charging, 23 * 60, charging = false,
        )
        assertEquals(ScheduleDecision.WAIT, notCharging.decision)
        assertEquals(
            ScheduleWaitReason.WAITING_CHARGING,
            notCharging.reason,
        )
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(charging, 23 * 60, charging = true).decision,
        )

        // Both required: Wi-Fi is reported first.
        val both = config(wifi = true, charging = true)
        assertEquals(
            ScheduleWaitReason.WAITING_WIFI,
            evaluate(
                both, 23 * 60,
                unmetered = false, charging = false,
            ).reason,
        )
        assertEquals(
            ScheduleWaitReason.WAITING_CHARGING,
            evaluate(
                both, 23 * 60,
                unmetered = true, charging = false,
            ).reason,
        )
    }

    @Test
    fun manualOverrideBeatsEveryRule() {
        val c = config(
            quiet = true, wifi = true, charging = true,
        )
        val status = evaluate(
            c, 12 * 60,
            unmetered = false, charging = false, override = true,
        )
        assertEquals(ScheduleDecision.ALLOW, status.decision)
        assertNull(status.reason)
    }

    @Test
    fun scopeKeepsSongsAndPodcastsSeparate() {
        val songsOnly = config(scope = ScheduleScope.SONGS)
        assertEquals(
            ScheduleDecision.WAIT,
            evaluate(songsOnly, 12 * 60, ScheduleKind.SONG).decision,
        )
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(
                songsOnly, 12 * 60, ScheduleKind.PODCAST,
            ).decision,
        )
        val podcastsOnly = config(scope = ScheduleScope.PODCASTS)
        assertEquals(
            ScheduleDecision.ALLOW,
            evaluate(
                podcastsOnly, 12 * 60, ScheduleKind.SONG,
            ).decision,
        )
        assertEquals(
            ScheduleDecision.WAIT,
            evaluate(
                podcastsOnly, 12 * 60, ScheduleKind.PODCAST,
            ).decision,
        )
    }

    @Test
    fun minutesUntilWindowCountsAcrossMidnight() {
        val c = config()
        assertEquals(
            0,
            DownloadScheduler.minutesUntilTimeWindow(c, 23 * 60),
        )
        // 12:00 -> 22:00 is ten hours.
        assertEquals(
            600,
            DownloadScheduler.minutesUntilTimeWindow(c, 12 * 60),
        )
        // 06:00 (end, exclusive) -> 22:00 is sixteen hours.
        assertEquals(
            960,
            DownloadScheduler.minutesUntilTimeWindow(c, 6 * 60),
        )
        // One minute before the window.
        assertEquals(
            1,
            DownloadScheduler.minutesUntilTimeWindow(
                c, 21 * 60 + 59,
            ),
        )
    }

    @Test
    fun minutesUntilWindowRespectsQuietHours() {
        val c = config(quiet = true)
        // 22:30 allowed now.
        assertEquals(
            0,
            DownloadScheduler.minutesUntilTimeWindow(
                c, 22 * 60 + 30,
            ),
        )
        // 23:30 quiet until 07:00, but the window ends 06:00,
        // so the next opening is 22:00 the next day.
        assertEquals(
            22 * 60 + 30,
            DownloadScheduler.minutesUntilTimeWindow(
                c, 23 * 60 + 30,
            ),
        )
    }

    @Test
    fun quietCoveringWholeWindowNeverOpens() {
        val c = config(
            start = 22 * 60, end = 6 * 60,
            quiet = true, quietStart = 21 * 60, quietEnd = 7 * 60,
        )
        assertNull(
            DownloadScheduler.minutesUntilTimeWindow(c, 12 * 60),
        )
        val status = evaluate(c, 23 * 60)
        assertEquals(ScheduleDecision.WAIT, status.decision)
        assertNull(status.minutesUntilTimeWindow)
    }

    @Test
    fun sanitizeAndFormatAndParseMinutes() {
        assertEquals(0, DownloadScheduler.sanitizeMinute(1440))
        assertEquals(1439, DownloadScheduler.sanitizeMinute(-1))
        assertEquals(60, DownloadScheduler.sanitizeMinute(1500))
        assertEquals("00:00", DownloadScheduler.formatMinute(0))
        assertEquals("22:05", DownloadScheduler.formatMinute(1325))
        assertEquals("06:00", DownloadScheduler.formatMinute(1800))
        assertEquals(22 * 60, DownloadScheduler.parseMinute("22:00"))
        assertEquals(65, DownloadScheduler.parseMinute("1:05"))
        assertNull(DownloadScheduler.parseMinute("24:00"))
        assertNull(DownloadScheduler.parseMinute("12:60"))
        assertNull(DownloadScheduler.parseMinute("noon"))
        assertNull(DownloadScheduler.parseMinute(null))
    }

    @Test
    fun unknownScopeFallsBackToBoth() {
        assertEquals(
            ScheduleScope.BOTH,
            DownloadScheduler.parseScope("whatever"),
        )
        assertEquals(
            ScheduleScope.SONGS,
            DownloadScheduler.parseScope("SONGS"),
        )
        assertEquals(
            ScheduleScope.BOTH,
            DownloadScheduler.parseScope(null),
        )
    }

    @Test
    fun podcastPlannerWaitsForScheduleInPodcastQueueOnly() {
        val episode = PodcastEpisode(
            id = "ep1", url = "https://example.invalid/ep1",
            title = "Episode",
        )
        val held = PodcastEpisodePlanner.enqueue(
            listOf(episode), "ep1",
            wifiOnly = false, metered = false,
            scheduleBlocked = true,
        )
        assertEquals(
            PodcastDownloadStatus.WAITING_SCHEDULE,
            held.single().status,
        )
        // Blocked: nothing starts.
        assertNull(
            PodcastEpisodePlanner.nextToDownload(
                held, wifiOnly = false, metered = false,
                scheduleBlocked = true,
            ),
        )
        // Window open: the same episode is next, unchanged.
        val next = PodcastEpisodePlanner.nextToDownload(
            held, wifiOnly = false, metered = false,
            scheduleBlocked = false,
        )
        assertEquals("ep1", next?.id)
        // Restart restore keeps it waiting (not stuck, not lost).
        assertEquals(
            PodcastDownloadStatus.WAITING_SCHEDULE,
            PodcastEpisodePlanner.restoreAfterRestart(held)
                .single().status,
        )
        // Persistence round-trips the waiting status.
        val decoded = PodcastEpisodeStoreCodec.decode(
            PodcastEpisodeStoreCodec.encode(held),
        )
        assertEquals(
            PodcastDownloadStatus.WAITING_SCHEDULE,
            decoded.single().status,
        )
        // Cancel removes it from the queue, deleting nothing.
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            PodcastEpisodePlanner.dequeue(held, "ep1")
                .single().status,
        )
        assertEquals(
            PodcastDownloadStatus.NOT_DOWNLOADED,
            PodcastEpisodePlanner.cancelAllQueued(held)
                .single().status,
        )
    }

    @Test
    fun podcastManualOverrideStartsOnlyThatEpisode() {
        val first = PodcastEpisode(
            id = "ep1", url = "https://example.invalid/1",
            title = "One",
            status = PodcastDownloadStatus.WAITING_SCHEDULE,
        )
        val second = first.copy(
            id = "ep2", url = "https://example.invalid/2",
            title = "Two",
        )
        val next = PodcastEpisodePlanner.nextToDownload(
            listOf(first, second),
            wifiOnly = false, metered = false,
            scheduleBlocked = false, onlyId = "ep2",
        )
        assertEquals("ep2", next?.id)
        // Download Now Anyway (onlyId) beats the scheduler
        // for that one episode only (v3.81 persisted too).
        assertEquals(
            "ep2",
            PodcastEpisodePlanner.nextToDownload(
                listOf(first, second),
                wifiOnly = false, metered = false,
                scheduleBlocked = true, onlyId = "ep2",
            )?.id,
        )
        assertTrue(
            PodcastEpisodePlanner.nextToDownload(
                listOf(first, second),
                wifiOnly = false, metered = false,
                scheduleBlocked = true,
            ) == null,
        )
    }

    @Test
    fun scheduleWaitingEpisodeNeedsNoForegroundService() {
        val held = listOf(
            PodcastEpisode(
                id = "ep1", url = "https://example.invalid/1",
                title = "One",
                status = PodcastDownloadStatus.WAITING_SCHEDULE,
            ),
        )
        assertNull(
            PodcastForegroundPolicy.from(
                held, wifiBlocked = false, scheduleBlocked = true,
            ),
        )
    }
}
