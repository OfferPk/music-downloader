package com.offerpk.musicdownloader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Seek-bar maths (v3.51): unknown duration never pins the end. */
class SeekBarPolicyTest {

    @Test
    fun unknownDurationThumbStaysAtStart() {
        // Chief's screenshot: 0:10 elapsed, thumb at the end.
        assertEquals(
            0f,
            SeekBarPolicy.thumbValue(null, 10_000L, 0L),
            0f,
        )
        assertEquals(
            0f,
            SeekBarPolicy.thumbValue(5_000f, 10_000L, 0L),
            0f,
        )
        assertEquals(1f, SeekBarPolicy.rangeEnd(0L), 0f)
        assertFalse(SeekBarPolicy.seekEnabled(0L))
        assertNull(SeekBarPolicy.remainingMs(10_000L, 0L))
    }

    @Test
    fun knownDurationThumbFollowsPosition() {
        assertEquals(
            10_000f,
            SeekBarPolicy.thumbValue(null, 10_000L, 180_000L),
            0f,
        )
        assertEquals(
            180_000f,
            SeekBarPolicy.rangeEnd(180_000L),
            0f,
        )
        assertTrue(SeekBarPolicy.seekEnabled(180_000L))
    }

    @Test
    fun thumbAndDragClampInsideTrack() {
        assertEquals(
            180_000f,
            SeekBarPolicy.thumbValue(null, 999_000L, 180_000L),
            0f,
        )
        assertEquals(
            0f,
            SeekBarPolicy.thumbValue(-5f, 10_000L, 180_000L),
            0f,
        )
        assertEquals(
            180_000L,
            SeekBarPolicy.dragTargetMs(999_000f, 180_000L),
        )
        assertEquals(0L, SeekBarPolicy.dragTargetMs(-1f, 180_000L))
        assertEquals(0L, SeekBarPolicy.dragTargetMs(5_000f, 0L))
    }

    @Test
    fun dragPositionWinsOverPlaybackPosition() {
        assertEquals(
            60_000f,
            SeekBarPolicy.thumbValue(60_000f, 10_000L, 180_000L),
            0f,
        )
    }

    @Test
    fun remainingTimeNeverNegative() {
        assertEquals(
            170_000L,
            SeekBarPolicy.remainingMs(10_000L, 180_000L),
        )
        assertEquals(0L, SeekBarPolicy.remainingMs(999_000L, 180_000L))
        assertEquals(
            180_000L,
            SeekBarPolicy.remainingMs(-5_000L, 180_000L),
        )
    }
}
