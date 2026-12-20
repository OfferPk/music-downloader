package com.offerpk.musicdownloader.playback

import org.junit.Assert.assertEquals
import org.junit.Test

class NowPlayingActionsTest {

    @Test
    fun forwardSkipsTenSeconds() {
        assertEquals(40_000L, SeekSkipPolicy.forward(30_000L, 180_000L))
    }

    @Test
    fun backSkipsTenSeconds() {
        assertEquals(20_000L, SeekSkipPolicy.back(30_000L, 180_000L))
    }

    @Test
    fun backNearStartLandsOnZero() {
        assertEquals(0L, SeekSkipPolicy.back(4_000L, 180_000L))
        assertEquals(0L, SeekSkipPolicy.back(0L, 180_000L))
    }

    @Test
    fun forwardNearEndLandsOnEnd() {
        assertEquals(180_000L, SeekSkipPolicy.forward(175_000L, 180_000L))
        assertEquals(180_000L, SeekSkipPolicy.forward(180_000L, 180_000L))
    }

    @Test
    fun unknownDurationClampsOnlyAtZero() {
        assertEquals(40_000L, SeekSkipPolicy.forward(30_000L, 0L))
        assertEquals(0L, SeekSkipPolicy.back(3_000L, -1L))
    }

    @Test
    fun negativePositionIsTreatedAsZero() {
        assertEquals(10_000L, SeekSkipPolicy.forward(-5_000L, 180_000L))
    }

    @Test
    fun queueSaveIsCurrentPlusUpcomingInOrder() {
        assertEquals(
            listOf(3L, 4L, 5L),
            QueuePlaylistPlanner.songIds(listOf(1L, 2L, 3L, 4L, 5L), 2),
        )
    }

    @Test
    fun queueSaveFromStartKeepsWholeQueue() {
        assertEquals(
            listOf(1L, 2L),
            QueuePlaylistPlanner.songIds(listOf(1L, 2L), 0),
        )
    }

    @Test
    fun queueSaveDedupesRepeatsAtFirstPlace() {
        assertEquals(
            listOf(2L, 3L, 4L),
            QueuePlaylistPlanner.songIds(listOf(1L, 2L, 3L, 2L, 4L, 3L), 1),
        )
    }

    @Test
    fun queueSaveEmptyOrBadIndexSavesNothing() {
        assertEquals(emptyList<Long>(), QueuePlaylistPlanner.songIds(emptyList(), 0))
        assertEquals(emptyList<Long>(), QueuePlaylistPlanner.songIds(listOf(1L), 1))
        assertEquals(emptyList<Long>(), QueuePlaylistPlanner.songIds(listOf(1L), -1))
    }

    @Test
    fun queueSaveDropsInvalidIds() {
        assertEquals(
            listOf(2L),
            QueuePlaylistPlanner.songIds(listOf(0L, -3L, 2L), 0),
        )
    }
}
