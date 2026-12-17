package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.AudioTrimmer
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioTrimmerTest {

    @Test
    fun aacBitRateByChannels() {
        assertEquals(96_000, AudioTrimmer.aacBitRate(1))
        assertEquals(160_000, AudioTrimmer.aacBitRate(2))
        assertEquals(192_000, AudioTrimmer.aacBitRate(6))
    }

    @Test
    fun clipMimeTypeByExtension() {
        assertEquals("audio/mp4", AudioTrimmer.clipMimeType("Song (Clip).m4a"))
        assertEquals("audio/mp4", AudioTrimmer.clipMimeType("Song (Clip).M4A"))
        assertEquals("audio/wav", AudioTrimmer.clipMimeType("Song (Clip).wav"))
        assertEquals("audio/*", AudioTrimmer.clipMimeType("Song (Clip).mp3"))
    }

    @Test
    fun uniqueClipFileNeverReusesAnExistingName() {
        val dir = Files.createTempDirectory("trimmer-test").toFile()
        try {
            val first = AudioTrimmer.uniqueClipFile(dir, "Song (Clip)", "m4a")
            assertEquals("Song (Clip).m4a", first.name)
            first.writeBytes(byteArrayOf(1))
            val second = AudioTrimmer.uniqueClipFile(dir, "Song (Clip)", "m4a")
            assertEquals("Song (Clip) (2).m4a", second.name)
            second.writeBytes(byteArrayOf(1))
            val third = AudioTrimmer.uniqueClipFile(dir, "Song (Clip)", "m4a")
            assertEquals("Song (Clip) (3).m4a", third.name)
            // The WAV fallback name is independent of the M4A names.
            val wav = AudioTrimmer.uniqueClipFile(dir, "Song (Clip)", "wav")
            assertEquals("Song (Clip).wav", wav.name)
        } finally {
            dir.listFiles()?.forEach { it.delete() }
            dir.delete()
        }
    }

    @Test
    fun wavHeaderAndTimestampStayIntact() {
        val header = AudioTrimmer.wavHeader(44_100, 2, 176_400)
        assertEquals(44, header.size)
        assertEquals("RIFF", String(header.copyOfRange(0, 4)))
        assertEquals("WAVE", String(header.copyOfRange(8, 12)))
        assertTrue(File("x").name == "x")
        assertEquals("01:05.250", AudioTrimmer.formatTimestamp(65_250))
    }
}
