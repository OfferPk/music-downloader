package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Test

class LrcParserTest {
    @Test fun parsesSyncedLines() {
        val lines = LrcParser.parse("[00:01.50]First\n[00:05.00]Second\nplain")
        assertEquals(2, lines.size)
        assertEquals(1500L, lines[0].timeMs)
        assertEquals("Second", lines[1].text)
    }
    @Test fun activeIndexTracksPosition() {
        val lines = LrcParser.parse("[00:01.00]A\n[00:10.00]B")
        assertEquals(-1, LrcParser.activeIndex(lines, 500))
        assertEquals(0, LrcParser.activeIndex(lines, 1500))
        assertEquals(1, LrcParser.activeIndex(lines, 20_000))
    }
    @Test fun multipleTimestampsOneLine() {
        val lines = LrcParser.parse("[00:01.00][00:20.00]Chorus")
        assertEquals(2, lines.size)
    }
}
