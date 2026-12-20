package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Queue history (v2.88): recently played one-section queues,
 * restored paused, deleted tracks skipped, sections never mixed.
 */
class QueueHistoryTest {

    private fun song(id: Long, category: String = "SONGS") = Song(
        id = id,
        videoId = "video$id",
        title = "Track $id",
        uploader = "Artist",
        durationSec = 180,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        category = category,
    )

    private fun entry(
        ids: List<Long>,
        category: String = "SONGS",
        currentIndex: Int = 0,
        positionMs: Long = 0L,
        savedAtMs: Long = NOW,
    ) = SavedPlaybackSession(
        queueIds = ids,
        currentIndex = currentIndex,
        positionMs = positionMs,
        repeatMode = PlaybackSessionPolicy.MODE_ALL,
        shuffleEnabled = true,
        category = category,
        savedAtMs = savedAtMs,
    )

    @Test fun recordPutsNewestQueueFirst() {
        val first = entry(listOf(1, 2))
        val second = entry(listOf(3, 4), category = "NAAT")
        val history = QueueHistoryPolicy.record(
            QueueHistoryPolicy.record(emptyList(), first),
            second,
        )
        assertEquals(listOf(second, first), history)
    }

    @Test fun sameQueuePlayedAgainMovesToFrontWithoutDuplicate() {
        val a = entry(listOf(1, 2, 3))
        val b = entry(listOf(4, 5), category = "QAWWALI")
        val aAgain = entry(
            listOf(1, 2, 3),
            currentIndex = 2,
            positionMs = 42_000,
            savedAtMs = NOW + 60_000,
        )
        val history = QueueHistoryPolicy.record(
            QueueHistoryPolicy.record(
                QueueHistoryPolicy.record(emptyList(), a),
                b,
            ),
            aAgain,
        )
        assertEquals(2, history.size)
        assertEquals(aAgain, history.first())
        assertEquals(b, history[1])
    }

    @Test fun sameIdsInAnotherSectionAreADifferentQueue() {
        val songs = entry(listOf(1, 2), category = "SONGS")
        val naat = entry(listOf(1, 2), category = "NAAT")
        val history = QueueHistoryPolicy.record(
            QueueHistoryPolicy.record(emptyList(), songs),
            naat,
        )
        assertEquals(2, history.size)
    }

    @Test fun historyIsCappedAtMaxEntries() {
        var history = emptyList<QueueHistoryEntry>()
        for (i in 1..QueueHistoryPolicy.MAX_ENTRIES + 3) {
            history = QueueHistoryPolicy.record(
                history,
                entry(listOf(i.toLong(), i.toLong() + 100)),
            )
        }
        assertEquals(QueueHistoryPolicy.MAX_ENTRIES, history.size)
        // The oldest queues fell off; the newest is first.
        assertEquals(
            (QueueHistoryPolicy.MAX_ENTRIES + 3).toLong(),
            history.first().queueIds.first(),
        )
    }

    @Test fun smallPositionDriftDoesNotRewriteHistory() {
        val a = entry(listOf(1, 2), positionMs = 10_000)
        val history = QueueHistoryPolicy.record(emptyList(), a)
        val drifted = entry(
            listOf(1, 2),
            positionMs = 10_000 +
                QueueHistoryPolicy.POSITION_UPDATE_MS - 1,
            savedAtMs = NOW + 5_000,
        )
        assertSame(
            history,
            QueueHistoryPolicy.record(history, drifted),
        )
        // A real position move, or a track change, does record.
        val moved = entry(
            listOf(1, 2),
            positionMs = 10_000 +
                QueueHistoryPolicy.POSITION_UPDATE_MS,
            savedAtMs = NOW + 20_000,
        )
        assertEquals(
            moved,
            QueueHistoryPolicy.record(history, moved).first(),
        )
        val nextTrack = entry(
            listOf(1, 2),
            currentIndex = 1,
            savedAtMs = NOW + 30_000,
        )
        assertEquals(
            nextTrack,
            QueueHistoryPolicy.record(history, nextTrack).first(),
        )
    }

    @Test fun invalidSnapshotsAreNeverRecorded() {
        val history = QueueHistoryPolicy.record(
            emptyList(),
            entry(listOf(1, 2)),
        )
        val invalid = listOf(
            entry(emptyList()),
            entry(listOf(1, 2), currentIndex = 5),
            entry(listOf(0, 2)),
            entry(listOf(1, 2), category = "MIXED"),
            entry(listOf(1, 2), savedAtMs = 0),
            entry(listOf(1, 2), positionMs = -1),
        )
        for (bad in invalid) {
            assertSame(
                history,
                QueueHistoryPolicy.record(history, bad),
            )
        }
    }

    @Test fun oversizedQueueIsWindowedAroundCurrentTrack() {
        val ids = (1L..2_500L).toList()
        val big = entry(ids, currentIndex = 2_000)
        val history = QueueHistoryPolicy.record(emptyList(), big)
        val kept = history.single()
        assertEquals(
            QueueHistoryPolicy.MAX_QUEUE_SIZE,
            kept.queueIds.size,
        )
        assertEquals(
            2_001L,
            kept.queueIds[kept.currentIndex],
        )
    }

    @Test fun encodeDecodeRoundTripsNewestFirst() {
        val history = listOf(
            entry(listOf(3, 4), category = "NAAT", currentIndex = 1),
            entry(listOf(1, 2)),
        )
        val decoded = QueueHistoryPolicy.decode(
            QueueHistoryPolicy.encode(history),
            nowMs = NOW,
        )
        assertEquals(history, decoded)
        assertEquals("", QueueHistoryPolicy.encode(emptyList()))
        assertTrue(
            QueueHistoryPolicy.decode("", NOW).isEmpty(),
        )
        assertTrue(
            QueueHistoryPolicy.decode(null, NOW).isEmpty(),
        )
    }

    @Test fun decodeDropsCorruptDuplicateAndExpiredLines() {
        val fresh = entry(listOf(1, 2))
        val expired = entry(
            listOf(5, 6),
            savedAtMs = NOW - QueueHistoryPolicy.MAX_AGE_MS - 1,
        )
        val raw = listOf(
            "not a session",
            PlaybackSessionPolicy.encode(fresh),
            PlaybackSessionPolicy.encode(fresh),
            PlaybackSessionPolicy.encode(expired),
            "",
        ).joinToString("\n")
        assertEquals(
            listOf(fresh),
            QueueHistoryPolicy.decode(raw, nowMs = NOW),
        )
        // A clock that moved backwards never punishes an entry.
        val future = entry(
            listOf(7, 8),
            savedAtMs = NOW + 86_400_000,
        )
        assertEquals(
            listOf(future),
            QueueHistoryPolicy.decode(
                PlaybackSessionPolicy.encode(future),
                nowMs = NOW,
            ),
        )
    }

    @Test fun restoreSkipsDeletedAndWrongSectionTracksPaused() {
        val library = listOf(
            song(1),
            song(2, category = "NAAT"), // moved section since
            song(3),
            song(4, category = "NAAT"),
        )
        // 99 was deleted from the library entirely.
        val plan = QueueHistoryPolicy.planRestore(
            entry(listOf(1, 2, 99, 3), currentIndex = 0),
            library = library,
            nowMs = NOW,
        )
        assertEquals(PlaybackRestoreStatus.RESTORED, plan.status)
        assertEquals(listOf(1L, 3L), plan.queue.map { it.id })
        assertEquals(setOf("SONGS"), plan.queue.map {
            it.category
        }.toSet())
        assertEquals(2, plan.skippedCount)
        assertFalse(plan.autoPlay)
    }

    @Test fun restoreWithCurrentTrackDeletedLandsOnNextSurviving() {
        val library = listOf(song(1), song(3))
        val plan = QueueHistoryPolicy.planRestore(
            entry(
                listOf(1, 2, 3),
                currentIndex = 1,
                positionMs = 90_000,
            ),
            library = library,
            nowMs = NOW,
        )
        assertEquals(PlaybackRestoreStatus.RESTORED, plan.status)
        assertEquals(3L, plan.queue[plan.startIndex].id)
        // The deleted track's position must not seek its successor.
        assertEquals(0L, plan.startPositionMs)
        assertFalse(plan.autoPlay)
    }

    @Test fun restoreAllDeletedIsEmptyAndNeverPlays() {
        val plan = QueueHistoryPolicy.planRestore(
            entry(listOf(8, 9), category = "QAWWALI"),
            library = listOf(song(1)),
            nowMs = NOW,
        )
        assertEquals(PlaybackRestoreStatus.EMPTY, plan.status)
        assertTrue(plan.queue.isEmpty())
        assertEquals(2, plan.skippedCount)
        assertFalse(plan.autoPlay)
    }

    @Test fun restoreSkipsTracksWhoseAudioFileIsGone() {
        val library = listOf(song(1), song(2), song(3))
        val plan = QueueHistoryPolicy.planRestore(
            entry(listOf(1, 2, 3)),
            library = library,
            isPlayable = { it.id != 2L },
            nowMs = NOW,
        )
        assertEquals(listOf(1L, 3L), plan.queue.map { it.id })
        assertEquals(1, plan.skippedCount)
    }

    @Test fun summarizeCountsSurvivorsAndSkipped() {
        val library = listOf(song(1), song(3), song(4, "NAAT"))
        val summary = QueueHistoryPolicy.summarize(
            entry(listOf(1, 2, 3), currentIndex = 1),
            library,
        )
        assertEquals(2, summary.survivingCount)
        assertEquals(1, summary.skippedCount)
        // Left on deleted track 2: the row names its successor.
        assertEquals("Track 3", summary.currentTitle)

        val dead = QueueHistoryPolicy.summarize(
            entry(listOf(8, 9)),
            library,
        )
        assertEquals(0, dead.survivingCount)
        assertEquals(2, dead.skippedCount)
        assertNull(dead.currentTitle)
    }

    @Test fun summarizeCountsOnlyPlayableSurvivors() {
        // Rows whose audio file is gone are skipped by restore,
        // so the summary must not count (or name) them (v3.34).
        val library = listOf(song(1), song(2), song(3))
        val summary = QueueHistoryPolicy.summarize(
            entry(listOf(1, 2, 3), currentIndex = 1),
            library,
        ) { it.id != 2L }
        assertEquals(2, summary.survivingCount)
        assertEquals(1, summary.skippedCount)
        assertEquals("Track 3", summary.currentTitle)

        val allMissing = QueueHistoryPolicy.summarize(
            entry(listOf(1, 2, 3)),
            library,
        ) { false }
        assertEquals(0, allMissing.survivingCount)
        assertNull(allMissing.currentTitle)
    }

    @Test fun removeDropsOnlyThatEntry() {
        val a = entry(listOf(1, 2))
        val b = entry(listOf(3, 4), category = "NAAT")
        assertEquals(
            listOf(b),
            QueueHistoryPolicy.remove(listOf(a, b), a),
        )
        assertEquals(
            listOf(a, b),
            QueueHistoryPolicy.remove(
                listOf(a, b),
                entry(listOf(9, 9)),
            ),
        )
    }

    private companion object {
        const val NOW = 1_800_000_000_000L
    }
}
