package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.playback.RadioBrowser
import com.offerpk.musicdownloader.playback.RadioNowPlaying
import com.offerpk.musicdownloader.playback.RadioNowPlayingPolicy
import com.offerpk.musicdownloader.playback.RadioStation
import com.offerpk.musicdownloader.ui.SleepTimerPolicy
import com.offerpk.musicdownloader.ui.SleepTimerRestoreDecision
import com.offerpk.musicdownloader.ui.deadlineMs
import com.offerpk.musicdownloader.ui.extendedRemainingMs
import com.offerpk.musicdownloader.ui.formatMmSs
import com.offerpk.musicdownloader.ui.minutesForRemaining
import com.offerpk.musicdownloader.ui.restoreDecision
import com.offerpk.musicdownloader.ui.totalMsForMinutes
import com.offerpk.musicdownloader.ui.visibleRecentStations
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * v4.34 playback gaps: sleep-timer extend + persistence,
 * radio recent stations, and radio ICY now-playing.
 * Pure decisions only — no player, no network.
 */
class AsalGapsV434PlaybackTest {

    private fun station(
        uuid: String,
        name: String = "Station $uuid",
        url: String = "https://example.com/$uuid.mp3",
    ) = RadioStation(
        uuid = uuid,
        name = name,
        country = "Pakistan",
        tags = "urdu",
        language = "urdu",
        streamUrl = url,
        favicon = null,
        bitrate = 128,
        codec = "MP3",
        votes = 0,
    )

    private fun mainSource(path: String): String {
        val candidates = listOf(
            File("src/main/java/com/offerpk/musicdownloader/$path"),
            File("app/src/main/java/com/offerpk/musicdownloader/$path"),
            File("../app/src/main/java/com/offerpk/musicdownloader/$path"),
        )
        return candidates.first { it.exists() }.readText()
    }

    // ---- Sleep timer: extend ----

    @Test
    fun extendAddsMinutesToRemaining() {
        assertEquals(
            25L * 60_000L,
            SleepTimerPolicy.extendedRemainingMs(15L * 60_000L, 10),
        )
        // Partial minute remaining keeps its seconds.
        assertEquals(
            90_000L + 600_000L,
            SleepTimerPolicy.extendedRemainingMs(90_000L, 10),
        )
    }

    @Test
    fun extendCapsAt1440Minutes() {
        assertEquals(
            1440L * 60_000L,
            SleepTimerPolicy.extendedRemainingMs(
                1435L * 60_000L, 10,
            ),
        )
        // Already at the cap: nothing to extend.
        assertNull(
            SleepTimerPolicy.extendedRemainingMs(
                1440L * 60_000L, 10,
            ),
        )
    }

    @Test
    fun extendRejectsInvalidInput() {
        assertNull(SleepTimerPolicy.extendedRemainingMs(0L, 10))
        assertNull(SleepTimerPolicy.extendedRemainingMs(-5L, 10))
        assertNull(
            SleepTimerPolicy.extendedRemainingMs(60_000L, 0),
        )
        assertNull(
            SleepTimerPolicy.extendedRemainingMs(60_000L, -10),
        )
    }

    @Test
    fun totalMsForMinutesBounds() {
        assertEquals(60_000L, SleepTimerPolicy.totalMsForMinutes(1))
        assertEquals(
            1440L * 60_000L,
            SleepTimerPolicy.totalMsForMinutes(1440),
        )
        assertNull(SleepTimerPolicy.totalMsForMinutes(0))
        assertNull(SleepTimerPolicy.totalMsForMinutes(1441))
    }

    // ---- Sleep timer: persistence / restart ----

    @Test
    fun restoreRearmsWhileDeadlineAhead() {
        val now = 1_000_000L
        val decision = SleepTimerPolicy.restoreDecision(
            deadlineMs = now + 20L * 60_000L,
            totalMs = 30L * 60_000L,
            nowMs = now,
        )
        assertEquals(
            SleepTimerRestoreDecision.Rearm(
                20L * 60_000L, 30L * 60_000L,
            ),
            decision,
        )
    }

    @Test
    fun restoreExpiredClearsSilently() {
        val now = 1_000_000L
        // Expired while the process was gone: clear, and
        // the decision carries no pause of new playback.
        assertEquals(
            SleepTimerRestoreDecision.Clear,
            SleepTimerPolicy.restoreDecision(
                deadlineMs = now - 1L,
                totalMs = 30L * 60_000L,
                nowMs = now,
            ),
        )
        assertEquals(
            SleepTimerRestoreDecision.Clear,
            SleepTimerPolicy.restoreDecision(
                deadlineMs = now,
                totalMs = 30L * 60_000L,
                nowMs = now,
            ),
        )
    }

    @Test
    fun restoreClockJumpNeverExceedsTotal() {
        val now = 1_000_000L
        // Clock moved backwards: deadline is far ahead, but
        // the remainder is clamped to the armed total.
        val decision = SleepTimerPolicy.restoreDecision(
            deadlineMs = now + 10L * 60L * 60_000L,
            totalMs = 30L * 60_000L,
            nowMs = now,
        )
        assertEquals(
            SleepTimerRestoreDecision.Rearm(
                30L * 60_000L, 30L * 60_000L,
            ),
            decision,
        )
    }

    @Test
    fun restoreNoneAndCorrupt() {
        assertEquals(
            SleepTimerRestoreDecision.None,
            SleepTimerPolicy.restoreDecision(0L, 0L, 123L),
        )
        // Half a timer is corrupt, not a re-arm.
        assertEquals(
            SleepTimerRestoreDecision.Clear,
            SleepTimerPolicy.restoreDecision(999_999L, 0L, 123L),
        )
        assertEquals(
            SleepTimerRestoreDecision.Clear,
            SleepTimerPolicy.restoreDecision(0L, 60_000L, 123L),
        )
        // Total past the cap is corrupt.
        assertEquals(
            SleepTimerRestoreDecision.Clear,
            SleepTimerPolicy.restoreDecision(
                999_999_999L, 1441L * 60_000L, 123L,
            ),
        )
    }

    @Test
    fun deadlineAndMinutesAndMmSs() {
        assertEquals(
            1_060_000L,
            SleepTimerPolicy.deadlineMs(1_000_000L, 60_000L),
        )
        assertEquals(1, SleepTimerPolicy.minutesForRemaining(1L))
        assertEquals(
            15, SleepTimerPolicy.minutesForRemaining(14L * 60_000L + 1L),
        )
        assertEquals(
            1440,
            SleepTimerPolicy.minutesForRemaining(99L * 60L * 60_000L),
        )
        assertEquals("00:00", SleepTimerPolicy.formatMmSs(0L))
        assertEquals("01:00", SleepTimerPolicy.formatMmSs(59_500L))
        assertEquals(
            "24:30", SleepTimerPolicy.formatMmSs(24L * 60_000L + 30_000L),
        )
        assertEquals(
            "90:00", SleepTimerPolicy.formatMmSs(90L * 60_000L),
        )
    }

    @Test
    fun sleepAndRecentKeysNeverInBackup() {
        val settings = mainSource("data/SettingsStore.kt")
        assertTrue(settings.contains("\"radio_recent_v1\""))
        assertTrue(settings.contains("sleep_timer_deadline_ms_v1"))
        assertTrue(settings.contains("sleep_timer_total_ms_v1"))
        val backup = mainSource("data/BackupExport.kt")
        assertFalse(backup.contains("radioRecentRaw"))
        assertFalse(backup.contains("radio_recent_v1"))
        assertFalse(backup.contains("sleepTimerDeadlineMs"))
        assertFalse(backup.contains("sleep_timer_deadline"))
    }

    // ---- Radio recent stations ----

    @Test
    fun recordRecentMovesToFrontAndDedupes() {
        val a = station("a")
        val b = station("b")
        val c = station("c")
        val recent = RadioBrowser.recordRecent(
            listOf(a, b, c), b,
        )
        assertEquals(listOf("b", "a", "c"), recent.map { it.uuid })
    }

    @Test
    fun recordRecentDedupesSameUrlDifferentUuid() {
        val old = station("old", url = "https://example.com/x.mp3")
        val fresh = station("new", url = "https://example.com/x.mp3")
        val other = station("other")
        val recent = RadioBrowser.recordRecent(
            listOf(old, other), fresh,
        )
        assertEquals(listOf("new", "other"), recent.map { it.uuid })
        assertTrue(RadioBrowser.isSameStation(old, fresh))
    }

    @Test
    fun recentCapsAt12TrimmedBeforeEncode() {
        val many = (1..20).map { station("s$it") }
        assertEquals(12, RadioBrowser.trimRecent(many).size)
        assertEquals(
            (1..12).map { "s$it" },
            RadioBrowser.trimRecent(many).map { it.uuid },
        )
        // Encode trims first: a longer list stored through
        // the codec reads back at the cap, newest first.
        val decoded = RadioBrowser.decodeRecent(
            RadioBrowser.encodeRecent(many),
        )
        assertEquals(12, decoded.size)
        assertEquals("s1", decoded.first().uuid)
        // Recording past the cap drops the oldest.
        val recorded = RadioBrowser.recordRecent(
            RadioBrowser.trimRecent(many), station("fresh"),
        )
        assertEquals(12, recorded.size)
        assertEquals("fresh", recorded.first().uuid)
        assertEquals("s11", recorded.last().uuid)
    }

    @Test
    fun recentCodecRoundTripAndMalformed() {
        val recent = listOf(station("a"), station("b"))
        assertEquals(
            listOf("a", "b"),
            RadioBrowser.decodeRecent(
                RadioBrowser.encodeRecent(recent),
            ).map { it.uuid },
        )
        assertTrue(RadioBrowser.decodeRecent("").isEmpty())
        assertTrue(RadioBrowser.decodeRecent("not json").isEmpty())
        assertTrue(RadioBrowser.decodeRecent("[{\"x\":1}]").isEmpty())
    }

    @Test
    fun visibleRecentDedupesAndExcludingWorks() {
        val a = station("a")
        val aCopy = station("a2", url = a.streamUrl)
        val b = station("b")
        assertEquals(
            listOf("a", "b"),
            RadioBrowser.visibleRecent(
                listOf(a, aCopy, b, a),
            ).map { it.uuid },
        )
        // Sections below Recent drop stations shown there.
        assertEquals(
            listOf("b"),
            RadioBrowser.excludingStations(
                listOf(aCopy, b), listOf(a),
            ).map { it.uuid },
        )
    }

    @Test
    fun visibleRecentStationsFollowsSearchScope() {
        val urdu = station("u", name = "Urdu FM")
        val news = station("n", name = "News FM").copy(
            tags = "news", language = "english",
        )
        assertEquals(
            listOf("u", "n"),
            visibleRecentStations(
                listOf(urdu, news), "",
            ).map { it.uuid },
        )
        assertEquals(
            listOf("n"),
            visibleRecentStations(
                listOf(urdu, news), "news",
            ).map { it.uuid },
        )
    }

    // ---- Radio ICY now-playing ----

    @Test
    fun icyCleanSanitizesControlAndBidi() {
        assertEquals(
            "Artist - Song",
            RadioNowPlayingPolicy.cleanTitle(
                "  Artist\u0001 - \u202ESong\u2069  ", "FM 93",
            ),
        )
        assertEquals(
            "Song",
            RadioNowPlayingPolicy.cleanTitle(
                "\uFFFD - Song -", "FM 93",
            ),
        )
    }

    @Test
    fun icyCleanDropsBlankAndStationRepeat() {
        assertNull(RadioNowPlayingPolicy.cleanTitle(null, "FM 93"))
        assertNull(RadioNowPlayingPolicy.cleanTitle("   ", "FM 93"))
        assertNull(
            RadioNowPlayingPolicy.cleanTitle("fm 93", "FM 93"),
        )
        // Bidi-wrapped station name from media metadata.
        assertNull(
            RadioNowPlayingPolicy.cleanTitle(
                "ریڈیو", "\u2068ریڈیو\u2069",
            ),
        )
    }

    @Test
    fun icyCleanCapsLongTitle() {
        val cleaned = RadioNowPlayingPolicy.cleanTitle(
            "x".repeat(300), "FM 93",
        )
        assertTrue(cleaned != null)
        assertTrue(
            cleaned!!.length <=
                RadioNowPlayingPolicy.MAX_TITLE_CHARS,
        )
        assertTrue(cleaned.endsWith("…"))
    }

    @Test
    fun icyOnTitleBindsMediaIdAndDedupes() {
        val first = RadioNowPlayingPolicy.onTitle(
            current = null,
            mediaId = "radio:abc",
            rawTitle = "Artist - Song",
            stationName = "FM 93",
        )
        assertEquals(
            RadioNowPlaying("radio:abc", "Artist - Song"), first,
        )
        // Same title again: same instance, no churn.
        assertSame(
            first,
            RadioNowPlayingPolicy.onTitle(
                first, "radio:abc", "Artist - Song", "FM 93",
            ),
        )
        // A new title for the same station replaces it.
        assertEquals(
            "Next Song",
            RadioNowPlayingPolicy.onTitle(
                first, "radio:abc", "Next Song", "FM 93",
            )?.title,
        )
        // Non-radio items never earn an ICY title.
        assertNull(
            RadioNowPlayingPolicy.onTitle(
                null, "42", "Artist - Song", null,
            ),
        )
        assertNull(
            RadioNowPlayingPolicy.onTitle(
                null, null, "Artist - Song", null,
            ),
        )
        // Unusable title clears rather than going stale.
        assertNull(
            RadioNowPlayingPolicy.onTitle(
                first, "radio:abc", "  ", "FM 93",
            ),
        )
    }

    @Test
    fun icyShouldClearOnChangeStopAndError() {
        val current = RadioNowPlaying("radio:abc", "Song")
        assertFalse(
            RadioNowPlayingPolicy.shouldClear(
                current, "radio:abc", hasError = false,
            ),
        )
        assertTrue(
            RadioNowPlayingPolicy.shouldClear(
                current, "radio:other", hasError = false,
            ),
        )
        assertTrue(
            RadioNowPlayingPolicy.shouldClear(
                current, null, hasError = false,
            ),
        )
        assertTrue(
            RadioNowPlayingPolicy.shouldClear(
                current, "radio:abc", hasError = true,
            ),
        )
        assertFalse(
            RadioNowPlayingPolicy.shouldClear(
                null, null, hasError = true,
            ),
        )
    }

    @Test
    fun icyParsedOnlyFromIcyInfoAndItemNeverReplaced() {
        val service = mainSource("playback/PlaybackService.kt")
        assertTrue(service.contains("override fun onMetadata"))
        assertTrue(service.contains("entry is IcyInfo"))
        assertTrue(service.contains("entry.title"))
        // Notification keeps the station name: the media
        // item is never replaced for an ICY title. The
        // only replaceMediaItem in the service is the
        // v4.38 favourite heal (dead URL -> healed URL,
        // same station), guarded by RadioHealPolicy.
        assertTrue(service.contains("RadioHealPolicy"))
        assertEquals(
            1,
            service.split("replaceMediaItem").size - 1,
        )
        val controller = mainSource("playback/PlayerController.kt")
        assertFalse(controller.contains("replaceMediaItem"))
        // Merged extras: repeat publish carries the title.
        assertTrue(service.contains("EXTRA_RADIO_NOW_PLAYING_TITLE"))
        assertTrue(service.contains("EXTRA_REPEAT_TARGET"))
    }
}
