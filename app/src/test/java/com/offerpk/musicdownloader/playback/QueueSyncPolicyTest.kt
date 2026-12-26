package com.offerpk.musicdownloader.playback

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Queue sync (v3.76): external timeline edits rebuild the
 * shown queue, our own already-shown edits and streams
 * skip, stale refresh results discard (fresh refresh only
 * when the shown queue still does not match), successful
 * reorders announce their Up Next position, and the
 * queue-remaining header counts honestly.
 */
class QueueSyncPolicyTest {

    @Test fun numericIdsKeepOrderAndDuplicatesDropStreams() {
        assertEquals(
            listOf(3L, 1L, 3L),
            QueueSyncPolicy.numericIds(
                listOf("3", "preview:abc", "1", "radio:x", "3"),
            ),
        )
        assertEquals(
            emptyList<Long>(),
            QueueSyncPolicy.numericIds(listOf("podcast:abc")),
        )
    }

    @Test fun timelineRefreshOnlyWhenLiveIdsDifferFromShown() {
        val shown = listOf(1L, 2L, 3L)
        // Same ids, same order: our own move/insert/remove
        // already updated the shown queue — skip.
        assertFalse(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("1", "2", "3"), shown,
            ),
        )
        // External reorder / insert / remove / replace.
        assertTrue(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("1", "3", "2"), shown,
            ),
        )
        assertTrue(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("1", "2", "3", "4"), shown,
            ),
        )
        assertTrue(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("1", "3"), shown,
            ),
        )
        assertTrue(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("9", "2", "3"), shown,
            ),
        )
        // Duplicate occurrence added externally.
        assertTrue(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("1", "2", "3", "3"), shown,
            ),
        )
    }

    @Test fun streamTimelineNeverRefreshesQueue() {
        val shown = listOf(1L, 2L)
        // Preview/podcast/radio have no library queue; their
        // state is left alone even while a queue is shown.
        assertFalse(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("preview:abc"), shown,
            ),
        )
        assertFalse(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("podcast:abc"), shown,
            ),
        )
        assertFalse(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                listOf("radio:station-1"), shown,
            ),
        )
    }

    @Test fun emptiedTimelineRefreshesOnlyWhileQueueShown() {
        assertTrue(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                emptyList(), listOf(1L),
            ),
        )
        assertFalse(
            QueueSyncPolicy.shouldRefreshOnTimeline(
                emptyList(), emptyList(),
            ),
        )
    }

    @Test fun staleGenerationDiscards() {
        assertFalse(QueueSyncPolicy.isStaleGeneration(4L, 4L))
        assertTrue(QueueSyncPolicy.isStaleGeneration(3L, 4L))
        assertTrue(QueueSyncPolicy.isStaleGeneration(5L, 4L))
    }

    @Test fun freshRefreshOnlyWhenShownStillDiffersFromLive() {
        val captured = listOf(1L, 2L, 3L)
        // External reorder while the lookup ran, shown queue
        // still old: fresh refresh.
        assertTrue(
            QueueSyncPolicy.needsFreshRefresh(
                captured, listOf("1", "3", "2"), captured,
            ),
        )
        // Our own edit/new queue already updated the shown
        // queue to match the live timeline: no fresh refresh,
        // the screen is already truthful.
        assertFalse(
            QueueSyncPolicy.needsFreshRefresh(
                captured, listOf("1", "3", "2"), listOf(1L, 3L, 2L),
            ),
        )
        // Live ids never moved from the capture: the result
        // was not stale by ids, nothing fresh to fetch.
        assertFalse(
            QueueSyncPolicy.needsFreshRefresh(
                captured, listOf("1", "2", "3"), listOf(9L),
            ),
        )
        // A stream replaced the queue: skip, stream state
        // owns the screen.
        assertFalse(
            QueueSyncPolicy.needsFreshRefresh(
                captured, listOf("preview:abc"), captured,
            ),
        )
        // Queue cleared externally while a queue is shown:
        // fresh refresh clears it; already cleared: quiet.
        assertTrue(
            QueueSyncPolicy.needsFreshRefresh(
                captured, emptyList(), captured,
            ),
        )
        assertFalse(
            QueueSyncPolicy.needsFreshRefresh(
                captured, emptyList(), emptyList(),
            ),
        )
    }

    @Test fun moveAnnouncementCountsUpNextOneBased() {
        // Queue of 8, playing index 2: Up Next is 3..7 (5 rows).
        assertEquals(
            QueueSyncPolicy.MoveAnnouncement(position = 1, total = 5),
            QueueSyncPolicy.moveAnnouncement(
                success = true,
                fromQueueIndex = 5,
                toQueueIndex = 3,
                currentIndex = 2,
                upcomingSize = 5,
            ),
        )
        assertEquals(
            QueueSyncPolicy.MoveAnnouncement(position = 5, total = 5),
            QueueSyncPolicy.moveAnnouncement(
                success = true,
                fromQueueIndex = 3,
                toQueueIndex = 7,
                currentIndex = 2,
                upcomingSize = 5,
            ),
        )
        assertEquals(
            QueueSyncPolicy.MoveAnnouncement(position = 3, total = 5),
            QueueSyncPolicy.moveAnnouncement(
                success = true,
                fromQueueIndex = 4,
                toQueueIndex = 5,
                currentIndex = 2,
                upcomingSize = 5,
            ),
        )
    }

    @Test fun refusedNoMoveAndOutOfRangeAnnounceNothing() {
        fun announce(
            success: Boolean,
            from: Int,
            to: Int,
            current: Int = 2,
            upcoming: Int = 5,
        ) = QueueSyncPolicy.moveAnnouncement(
            success, from, to, current, upcoming,
        )
        assertNull(announce(success = false, from = 4, to = 5))
        assertNull(announce(success = true, from = 4, to = 4))
        // Into the playing track / history, or from there.
        assertNull(announce(success = true, from = 3, to = 2))
        assertNull(announce(success = true, from = 2, to = 3))
        assertNull(announce(success = true, from = 1, to = 3))
        // Past the queue end.
        assertNull(announce(success = true, from = 7, to = 8))
        // Nothing upcoming / no current track.
        assertNull(
            announce(success = true, from = 3, to = 4, upcoming = 0),
        )
        assertNull(
            announce(success = true, from = 0, to = 1, current = -1),
        )
    }

    @Test fun remainingCountsCurrentRemainderPlusUpcoming() {
        // 30s into a 90s track, then 60s + 120s upcoming.
        assertEquals(
            QueueSyncPolicy.Remaining(240L, approximate = false),
            QueueSyncPolicy.remaining(
                currentPositionMs = 30_000L,
                currentDurationMs = 90_000L,
                upcomingDurationSec = listOf(60L, 120L),
                playbackSpeed = 1f,
                repeatOne = false,
            ),
        )
        // Position past the end: current contributes nothing,
        // upcoming still counts, still exact.
        assertEquals(
            QueueSyncPolicy.Remaining(60L, approximate = false),
            QueueSyncPolicy.remaining(
                currentPositionMs = 95_000L,
                currentDurationMs = 90_000L,
                upcomingDurationSec = listOf(60L),
                playbackSpeed = 1f,
                repeatOne = false,
            ),
        )
    }

    @Test fun remainingDividesBySpeedIncludingUpcoming() {
        // (60s current remainder + 180s upcoming) at 1.5x.
        assertEquals(
            QueueSyncPolicy.Remaining(160L, approximate = false),
            QueueSyncPolicy.remaining(
                currentPositionMs = 30_000L,
                currentDurationMs = 90_000L,
                upcomingDurationSec = listOf(180L),
                playbackSpeed = 1.5f,
                repeatOne = false,
            ),
        )
        // Upcoming alone at 2x halves too — it will play at
        // that speed.
        assertEquals(
            QueueSyncPolicy.Remaining(60L, approximate = false),
            QueueSyncPolicy.remaining(
                currentPositionMs = 90_000L,
                currentDurationMs = 90_000L,
                upcomingDurationSec = listOf(120L),
                playbackSpeed = 2f,
                repeatOne = false,
            ),
        )
        // Ceil: 61s at 2x is 31s left, never a false 30/0.
        assertEquals(
            QueueSyncPolicy.Remaining(31L, approximate = false),
            QueueSyncPolicy.remaining(
                currentPositionMs = 0L,
                currentDurationMs = 61_000L,
                upcomingDurationSec = emptyList(),
                playbackSpeed = 2f,
                repeatOne = false,
            ),
        )
        // Corrupt speeds read as 1x.
        for (speed in listOf(Float.NaN, 0f, -1f, Float.POSITIVE_INFINITY)) {
            assertEquals(
                QueueSyncPolicy.Remaining(60L, approximate = false),
                QueueSyncPolicy.remaining(
                    currentPositionMs = 0L,
                    currentDurationMs = 60_000L,
                    upcomingDurationSec = emptyList(),
                    playbackSpeed = speed,
                    repeatOne = false,
                ),
            )
        }
    }

    @Test fun remainingUnknownDurationsAreApproximate() {
        // One upcoming duration unknown: left out, "~" shown.
        assertEquals(
            QueueSyncPolicy.Remaining(120L, approximate = true),
            QueueSyncPolicy.remaining(
                currentPositionMs = 30_000L,
                currentDurationMs = 90_000L,
                upcomingDurationSec = listOf(60L, 0L),
                playbackSpeed = 1f,
                repeatOne = false,
            ),
        )
        // Current duration unknown: upcoming still counts.
        assertEquals(
            QueueSyncPolicy.Remaining(60L, approximate = true),
            QueueSyncPolicy.remaining(
                currentPositionMs = 30_000L,
                currentDurationMs = 0L,
                upcomingDurationSec = listOf(60L, -5L),
                playbackSpeed = 1f,
                repeatOne = false,
            ),
        )
        // Nothing known at all: hide instead of "~0s".
        assertNull(
            QueueSyncPolicy.remaining(
                currentPositionMs = 30_000L,
                currentDurationMs = 0L,
                upcomingDurationSec = listOf(0L, 0L),
                playbackSpeed = 1f,
                repeatOne = false,
            ),
        )
        // Known zero left and nothing upcoming: hide.
        assertNull(
            QueueSyncPolicy.remaining(
                currentPositionMs = 90_000L,
                currentDurationMs = 90_000L,
                upcomingDurationSec = emptyList(),
                playbackSpeed = 1f,
                repeatOne = false,
            ),
        )
    }

    @Test fun remainingHiddenUnderRepeatOne() {
        assertNull(
            QueueSyncPolicy.remaining(
                currentPositionMs = 30_000L,
                currentDurationMs = 90_000L,
                upcomingDurationSec = listOf(60L),
                playbackSpeed = 1f,
                repeatOne = true,
            ),
        )
    }

    // ---- wiring guards (source, like the string tests) ----

    private fun sourceFile(relative: String): File {
        var dir: File? = File(".").absoluteFile
        repeat(10) {
            val base = dir ?: return@repeat
            for (candidate in listOf(
                File(base, relative),
                File(base, "app/$relative"),
            )) {
                if (candidate.isFile) return candidate
            }
            dir = base.parentFile
        }
        error("source file not found: $relative")
    }

    private fun source(relative: String): String =
        sourceFile(relative).readText()

    @Test fun crossfadeSecondarySharesSessionBeforeMediaItem() {
        val service = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "playback/PlaybackService.kt",
        )
        val share = service.indexOf(
            "AudioFxPolicy.secondaryEqSessionId(player.audioSessionId)",
        )
        val setItem = service.indexOf(
            "secondary.setMediaItem(nextItem, nextStart)",
        )
        assertTrue("secondary session share present", share >= 0)
        assertTrue(
            "session shared before setMediaItem",
            setItem > share,
        )
        assertTrue(
            service.contains(
                "runCatching { secondary.setAudioSessionId(sessionId) }",
            ),
        )
    }

    @Test fun queueSyncWiringPresent() {
        val controller = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "playback/PlayerController.kt",
        )
        assertTrue(controller.contains("val queueUpdating"))
        assertTrue(
            controller.contains("scheduleQueueSyncFromTimeline(c)"),
        )
        assertTrue(
            controller.contains("QueueSyncPolicy.needsFreshRefresh"),
        )
        assertTrue(
            controller.contains("QueueSyncPolicy.isStaleGeneration"),
        )
        // A stale run never spawns the fresh refresh itself:
        // the newer run is that fresh refresh, and spawning
        // from both would let pending runs invalidate each
        // other forever.
        assertTrue(controller.contains("if (!stale &&"))
        assertTrue(controller.contains("_queueUpdating.value = true"))
        val viewModel = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/PlayerViewModel.kt",
        )
        assertTrue(
            viewModel.contains(
                "val queueUpdating: StateFlow<Boolean> = " +
                    "controller.queueUpdating",
            ),
        )
    }

    @Test fun nowPlayingAnnouncesAndShowsUpdating() {
        val screen = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/NowPlayingScreen.kt",
        )
        assertTrue(screen.contains("LinearProgressIndicator("))
        assertTrue(screen.contains("R.string.queue_updating"))
        assertTrue(screen.contains("R.string.queue_moved_position"))
        assertTrue(screen.contains("R.string.queue_remaining"))
        assertTrue(
            screen.contains("R.string.queue_remaining_approx"),
        )
        // Updating, refused, playlist and moved lines are
        // all polite live regions.
        assertTrue(
            screen.split("liveRegion = LiveRegionMode.Polite")
                .size - 1 >= 4,
        )
        // Arrows (2) + custom actions (2) + drag drop helper
        // (1) all announce through the one policy path, plus
        // its definition.
        assertTrue(
            screen.split("announceQueueMove(").size - 1 >= 6,
        )
        // Drag end and cancel both announce the final spot.
        assertTrue(
            screen.split("announceDragDrop()").size - 1 >= 3,
        )
    }

    @Test fun newStringsExistInEnglishAndUrdu() {
        val en = source("src/main/res/values/strings.xml")
        val ur = source("src/main/res/values-ur/strings.xml")
        for (key in listOf(
            "queue_updating",
            "queue_moved_position",
            "queue_remaining",
            "queue_remaining_approx",
            "eq_preset_classical",
        )) {
            assertTrue("$key in EN", en.contains("name=\"$key\""))
            assertTrue("$key in UR", ur.contains("name=\"$key\""))
        }
        val eqScreen = source(
            "src/main/java/com/offerpk/musicdownloader/" +
                "ui/EqualizerScreen.kt",
        )
        assertTrue(
            eqScreen.contains(
                "\"Classical\" -> R.string.eq_preset_classical",
            ),
        )
    }
}
