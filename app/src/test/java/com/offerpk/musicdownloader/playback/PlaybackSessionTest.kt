package com.offerpk.musicdownloader.playback

import com.offerpk.musicdownloader.data.Song
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Playback session restore planning (v2.57): the last one-section
 * queue, current track, position, repeat and shuffle come back
 * after process death / force-stop / reboot — paused, never
 * auto-playing — while deleted, moved or re-sectioned tracks are
 * skipped, a mixed queue is never saved or restored as mixed, and
 * a stale session expires.
 */
class PlaybackSessionTest {

    private fun song(
        id: Long,
        category: String = "SONGS",
        durationSec: Long = 180,
    ) = Song(
        id = id,
        videoId = "video$id",
        title = "Track $id",
        uploader = "Artist",
        durationSec = durationSec,
        filePath = "/tmp/$id.mp3",
        thumbnailPath = null,
        category = category,
    )

    private val now = 1_700_000_000_000L

    private fun savedRaw(
        ids: List<Long>,
        currentIndex: Int = 0,
        positionMs: Long = 0L,
        repeatMode: Int = PlaybackSessionPolicy.MODE_ALL,
        shuffleEnabled: Boolean = true,
        category: String = "SONGS",
        savedAtMs: Long = now,
    ): String = PlaybackSessionPolicy.encode(
        SavedPlaybackSession(
            queueIds = ids,
            currentIndex = currentIndex,
            positionMs = positionMs,
            repeatMode = repeatMode,
            shuffleEnabled = shuffleEnabled,
            category = category,
            savedAtMs = savedAtMs,
        ),
    )

    private fun plan(
        raw: String?,
        library: List<Song>,
        missing: Set<Long> = emptySet(),
        nowMs: Long = now,
    ): PlaybackRestorePlan = PlaybackSessionPolicy.planRestore(
        raw = raw,
        library = library,
        isPlayable = { it.id !in missing },
        nowMs = nowMs,
    )

    // ---- building a snapshot ----

    @Test fun buildOneSectionQueue() {
        val session = PlaybackSessionPolicy.build(
            entries = listOf(
                SessionQueueEntry(1, "NAAT"),
                SessionQueueEntry(2, "NAAT"),
            ),
            currentIndex = 1,
            positionMs = 45_000L,
            repeatMode = PlaybackSessionPolicy.MODE_ONE,
            shuffleEnabled = false,
            savedAtMs = now,
        )
        assertEquals(listOf(1L, 2L), session?.queueIds)
        assertEquals(1, session?.currentIndex)
        assertEquals(45_000L, session?.positionMs)
        assertEquals(PlaybackSessionPolicy.MODE_ONE, session?.repeatMode)
        assertEquals(false, session?.shuffleEnabled)
        assertEquals("NAAT", session?.category)
    }

    @Test fun buildMixedQueueIsNeverSaved() {
        // An intentional custom-library queue may mix sections while
        // playing, but it must never come back as a restored queue.
        assertNull(
            PlaybackSessionPolicy.build(
                entries = listOf(
                    SessionQueueEntry(1, "SONGS"),
                    SessionQueueEntry(2, "NAAT"),
                ),
                currentIndex = 0,
                positionMs = 0L,
                repeatMode = PlaybackSessionPolicy.MODE_ALL,
                shuffleEnabled = true,
                savedAtMs = now,
            ),
        )
    }

    @Test fun buildUnknownOrInvalidSectionIsNeverSaved() {
        assertNull(
            PlaybackSessionPolicy.build(
                listOf(SessionQueueEntry(1, null)),
                0, 0L, PlaybackSessionPolicy.MODE_ALL, true, now,
            ),
        )
        assertNull(
            PlaybackSessionPolicy.build(
                listOf(SessionQueueEntry(1, "PODCAST")),
                0, 0L, PlaybackSessionPolicy.MODE_ALL, true, now,
            ),
        )
        assertNull(
            PlaybackSessionPolicy.build(
                emptyList(),
                0, 0L, PlaybackSessionPolicy.MODE_ALL, true, now,
            ),
        )
        assertNull(
            PlaybackSessionPolicy.build(
                listOf(SessionQueueEntry(1, "SONGS")),
                5, 0L, PlaybackSessionPolicy.MODE_ALL, true, now,
            ),
        )
    }

    @Test fun buildCapsHugeQueueAroundCurrentTrack() {
        val size = PlaybackSessionPolicy.MAX_QUEUE_SIZE + 100
        val entries = (1..size).map {
            SessionQueueEntry(it.toLong(), "QAWWALI")
        }
        val session = PlaybackSessionPolicy.build(
            entries,
            currentIndex = size - 1,
            positionMs = 1_000L,
            repeatMode = PlaybackSessionPolicy.MODE_OFF,
            shuffleEnabled = true,
            savedAtMs = now,
        )
        assertEquals(
            PlaybackSessionPolicy.MAX_QUEUE_SIZE,
            session?.queueIds?.size,
        )
        // The current track survives the window, at the end.
        assertEquals(size.toLong(), session?.queueIds?.last())
        assertEquals(
            PlaybackSessionPolicy.MAX_QUEUE_SIZE - 1,
            session?.currentIndex,
        )
    }

    @Test fun encodeDecodeRoundTripKeepsDuplicates() {
        val raw = savedRaw(
            ids = listOf(7, 7, 9),
            currentIndex = 1,
            positionMs = 12_345L,
            repeatMode = PlaybackSessionPolicy.MODE_OFF,
            shuffleEnabled = false,
            category = "QAWWALI",
        )
        val decoded = PlaybackSessionPolicy.decode(raw)
        assertEquals(listOf(7L, 7L, 9L), decoded?.queueIds)
        assertEquals(1, decoded?.currentIndex)
        assertEquals(12_345L, decoded?.positionMs)
        assertEquals(PlaybackSessionPolicy.MODE_OFF, decoded?.repeatMode)
        assertEquals(false, decoded?.shuffleEnabled)
        assertEquals("QAWWALI", decoded?.category)
        assertEquals(now, decoded?.savedAtMs)
    }

    @Test fun decodeRejectsMalformedText() {
        assertNull(PlaybackSessionPolicy.decode(null))
        assertNull(PlaybackSessionPolicy.decode(""))
        assertNull(PlaybackSessionPolicy.decode("hello"))
        assertNull(PlaybackSessionPolicy.decode("2|$now|SONGS|0|0|2|1|1"))
        assertNull(PlaybackSessionPolicy.decode("1|$now|SONGS|9|0|2|1|1"))
        assertNull(PlaybackSessionPolicy.decode("1|$now|SONGS|0|-5|2|1|1"))
        assertNull(PlaybackSessionPolicy.decode("1|$now|SONGS|0|0|2|yes|1"))
        assertNull(PlaybackSessionPolicy.decode("1|$now|SONGS|0|0|2|1|"))
        assertNull(PlaybackSessionPolicy.decode("1|$now|SONGS|0|0|2|1|0"))
        assertNull(PlaybackSessionPolicy.decode("1|0|SONGS|0|0|2|1|1"))
    }

    // ---- planning a restore ----

    @Test fun restoreExactQueueCurrentPositionRepeatShufflePaused() {
        val library = listOf(song(1), song(2), song(3), song(4))
        val result = plan(
            savedRaw(
                ids = listOf(3, 1, 4),
                currentIndex = 1,
                positionMs = 61_000L,
                repeatMode = PlaybackSessionPolicy.MODE_ONE,
                shuffleEnabled = false,
            ),
            library,
        )
        assertEquals(PlaybackRestoreStatus.RESTORED, result.status)
        assertEquals(listOf(3L, 1L, 4L), result.queue.map { it.id })
        assertEquals(1, result.startIndex)
        assertEquals(1L, result.queue[result.startIndex].id)
        assertEquals(61_000L, result.startPositionMs)
        assertEquals(PlaybackSessionPolicy.MODE_ONE, result.repeatMode)
        assertFalse(result.shuffleEnabled)
        assertEquals("SONGS", result.category)
        assertEquals(0, result.skippedCount)
        // Restoring must never start the music by itself.
        assertFalse(result.autoPlay)
    }

    @Test fun restoreNaatSessionStaysNaatOnly() {
        val library = listOf(
            song(1, "SONGS"),
            song(2, "NAAT"),
            song(3, "NAAT"),
            song(4, "QAWWALI"),
        )
        val result = plan(
            savedRaw(listOf(3, 2), currentIndex = 0, category = "NAAT"),
            library,
        )
        assertEquals(listOf(3L, 2L), result.queue.map { it.id })
        assertEquals(setOf("NAAT"), result.queue.map { it.category }.toSet())
    }

    @Test fun mixedSavedQueueNeverRestoresAsMixed() {
        // Even a hand-edited/corrupt snapshot naming another
        // section's track restores only the saved section.
        val library = listOf(
            song(1, "SONGS"),
            song(2, "NAAT"),
            song(3, "SONGS"),
        )
        val result = plan(
            savedRaw(listOf(1, 2, 3), currentIndex = 0),
            library,
        )
        assertEquals(listOf(1L, 3L), result.queue.map { it.id })
        assertEquals(setOf("SONGS"), result.queue.map { it.category }.toSet())
        assertEquals(1, result.skippedCount)
    }

    @Test fun deletedCurrentTrackSkipsToNextAtZero() {
        val library = listOf(song(1), song(3))
        val result = plan(
            savedRaw(listOf(1, 2, 3), currentIndex = 1, positionMs = 90_000L),
            library,
        )
        assertEquals(listOf(1L, 3L), result.queue.map { it.id })
        assertEquals(3L, result.queue[result.startIndex].id)
        // The deleted track's position must not seek its replacement.
        assertEquals(0L, result.startPositionMs)
        assertEquals(1, result.skippedCount)
    }

    @Test fun deletedLastCurrentTrackFallsBackToPrevious() {
        val library = listOf(song(1), song(2))
        val result = plan(
            savedRaw(listOf(1, 2, 3), currentIndex = 2, positionMs = 90_000L),
            library,
        )
        assertEquals(2L, result.queue[result.startIndex].id)
        assertEquals(0L, result.startPositionMs)
    }

    @Test fun missingFileTrackIsSkippedLikeDeleted() {
        // File deleted/moved outside the app: the row remains but
        // the track can never play, so it leaves the restored queue.
        val library = listOf(song(1), song(2), song(3))
        val result = plan(
            savedRaw(listOf(1, 2, 3), currentIndex = 2, positionMs = 5_000L),
            library,
            missing = setOf(2L),
        )
        assertEquals(listOf(1L, 3L), result.queue.map { it.id })
        assertEquals(1, result.startIndex)
        assertEquals(5_000L, result.startPositionMs)
        assertEquals(1, result.skippedCount)
    }

    @Test fun sectionChangedTrackIsSkipped() {
        // Auto-sort moved track 2 to Naat after the save: restoring
        // the Songs queue must not smuggle it back in.
        val library = listOf(song(1), song(2, "NAAT"), song(3))
        val result = plan(
            savedRaw(listOf(1, 2, 3), currentIndex = 0),
            library,
        )
        assertEquals(listOf(1L, 3L), result.queue.map { it.id })
    }

    @Test fun allTracksGoneIsEmptyNotRestored() {
        val result = plan(
            savedRaw(listOf(1, 2), currentIndex = 0),
            library = emptyList(),
        )
        assertEquals(PlaybackRestoreStatus.EMPTY, result.status)
        assertTrue(result.queue.isEmpty())
        assertEquals(2, result.skippedCount)
        assertFalse(result.autoPlay)
    }

    @Test fun noSessionAndCorruptAreDistinct() {
        val library = listOf(song(1))
        assertEquals(
            PlaybackRestoreStatus.NO_SESSION,
            plan(null, library).status,
        )
        assertEquals(
            PlaybackRestoreStatus.NO_SESSION,
            plan("  ", library).status,
        )
        assertEquals(
            PlaybackRestoreStatus.CORRUPT,
            plan("not-a-session", library).status,
        )
    }

    @Test fun staleSessionExpiresAfterSevenDays() {
        val library = listOf(song(1))
        val raw = savedRaw(listOf(1), savedAtMs = now)
        val atLimit = plan(
            raw,
            library,
            nowMs = now + PlaybackSessionPolicy.MAX_AGE_MS,
        )
        assertEquals(PlaybackRestoreStatus.RESTORED, atLimit.status)
        val pastLimit = plan(
            raw,
            library,
            nowMs = now + PlaybackSessionPolicy.MAX_AGE_MS + 1L,
        )
        assertEquals(PlaybackRestoreStatus.EXPIRED, pastLimit.status)
        assertTrue(pastLimit.queue.isEmpty())
        assertFalse(pastLimit.autoPlay)
    }

    @Test fun futureSavedTimeIsTreatedAsFresh() {
        // Phone clock moved backwards: do not punish the session.
        val result = plan(
            savedRaw(listOf(1), savedAtMs = now + 86_400_000L),
            listOf(song(1)),
            nowMs = now,
        )
        assertEquals(PlaybackRestoreStatus.RESTORED, result.status)
    }

    @Test fun finishedTrackAdvancesByRepeatMode() {
        val library = listOf(song(1), song(2))
        val endedMs = 180_000L
        val repeatOff = plan(
            savedRaw(
                listOf(1, 2),
                currentIndex = 0,
                positionMs = endedMs,
                repeatMode = PlaybackSessionPolicy.MODE_OFF,
            ),
            library,
        )
        assertEquals(2L, repeatOff.queue[repeatOff.startIndex].id)
        assertEquals(0L, repeatOff.startPositionMs)

        val repeatOne = plan(
            savedRaw(
                listOf(1, 2),
                currentIndex = 0,
                positionMs = endedMs,
                repeatMode = PlaybackSessionPolicy.MODE_ONE,
            ),
            library,
        )
        assertEquals(1L, repeatOne.queue[repeatOne.startIndex].id)
        assertEquals(0L, repeatOne.startPositionMs)

        val repeatAllWrap = plan(
            savedRaw(
                listOf(1, 2),
                currentIndex = 1,
                positionMs = endedMs,
                repeatMode = PlaybackSessionPolicy.MODE_ALL,
            ),
            library,
        )
        assertEquals(1L, repeatAllWrap.queue[repeatAllWrap.startIndex].id)
        assertEquals(0L, repeatAllWrap.startPositionMs)

        val repeatOffAtEnd = plan(
            savedRaw(
                listOf(1, 2),
                currentIndex = 1,
                positionMs = endedMs,
                repeatMode = PlaybackSessionPolicy.MODE_OFF,
            ),
            library,
        )
        // Rewound, so pressing play replays instead of doing nothing.
        assertEquals(2L, repeatOffAtEnd.queue[repeatOffAtEnd.startIndex].id)
        assertEquals(0L, repeatOffAtEnd.startPositionMs)
    }

    @Test fun unknownDurationKeepsSavedPosition() {
        val result = plan(
            savedRaw(listOf(1), positionMs = 999_000L),
            listOf(song(1, durationSec = 0)),
        )
        assertEquals(999_000L, result.startPositionMs)
    }

    @Test fun invalidRepeatModeSanitizesToRepeatAll() {
        assertEquals(
            PlaybackSessionPolicy.MODE_ALL,
            PlaybackSessionPolicy.sanitizeRepeatMode(99),
        )
        val result = plan(
            savedRaw(listOf(1), repeatMode = 99),
            listOf(song(1)),
        )
        assertEquals(PlaybackSessionPolicy.MODE_ALL, result.repeatMode)
    }

    @Test fun duplicateCurrentOccurrenceIsKept() {
        val result = plan(
            savedRaw(listOf(7, 7, 9), currentIndex = 1, positionMs = 3_000L),
            listOf(song(7), song(9)),
        )
        assertEquals(listOf(7L, 7L, 9L), result.queue.map { it.id })
        assertEquals(1, result.startIndex)
        assertEquals(3_000L, result.startPositionMs)
    }
}
