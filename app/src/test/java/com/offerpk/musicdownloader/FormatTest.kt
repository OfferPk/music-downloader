package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.ui.formatDuration
import com.offerpk.musicdownloader.ui.formatDurationMillis
import com.offerpk.musicdownloader.ui.formatFileSize
import com.offerpk.musicdownloader.ui.formatTotalDuration
import com.offerpk.musicdownloader.ui.formatViews
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {

    @Test
    fun duration() {
        assertEquals("0:00", formatDuration(0))
        assertEquals("3:45", formatDuration(225))
        assertEquals("1:02:05", formatDuration(3725))
        assertEquals("0:00", formatDuration(-5))
        assertEquals("1:30", formatDurationMillis(90_500))
    }

    @Test
    fun totalDuration() {
        assertEquals("0s", formatTotalDuration(0))
        assertEquals("45s", formatTotalDuration(45))
        assertEquals("45m", formatTotalDuration(45 * 60 + 30))
        assertEquals("2h 5m", formatTotalDuration(2 * 3600 + 5 * 60))
        assertEquals("0s", formatTotalDuration(-10))
    }

    @Test
    fun fileSize() {
        assertEquals("512 B", formatFileSize(512))
        assertEquals("1.0 KB", formatFileSize(1024))
        assertEquals("12.4 MB", formatFileSize(13_000_000))
    }

    @Test
    fun views() {
        assertEquals("999", formatViews(999))
        assertEquals("850K", formatViews(850_000))
        assertEquals("1.4M", formatViews(1_400_000))
        assertEquals("350M", formatViews(350_000_000))
        assertEquals("0", formatViews(-1))
    }
}
