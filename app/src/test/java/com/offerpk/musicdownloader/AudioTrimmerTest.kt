package com.offerpk.musicdownloader

import com.offerpk.musicdownloader.download.AudioTrimmer
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
        assertEquals("01:05.250", AudioTrimmer.formatTimestamp(65_250))
    }

    // --- PCM encoding conversion (float decoder output etc.) ---

    private fun shortsOf(bytes: ByteArray): List<Int> =
        (0 until bytes.size / 2).map { i ->
            val v = (bytes[i * 2].toInt() and 0xFF) or
                ((bytes[i * 2 + 1].toInt() and 0xFF) shl 8)
            if (v and 0x8000 != 0) v - 0x10000 else v
        }

    private fun floatPcm(vararg samples: Float): ByteArray {
        val out = ByteArray(samples.size * 4)
        samples.forEachIndexed { i, f ->
            val bits = f.toRawBits()
            for (b in 0 until 4) {
                out[i * 4 + b] = ((bits shr (8 * b)) and 0xFF).toByte()
            }
        }
        return out
    }

    @Test
    fun floatPcmConvertsTo16BitClamped() {
        val converted = AudioTrimmer.convertPcmTo16Bit(
            floatPcm(0f, 1f, -1f, 0.25f, -0.25f, 2f, -2f, Float.NaN),
            AudioTrimmer.PCM_ENCODING_FLOAT,
        )!!
        assertEquals(
            listOf(0, 32_767, -32_767, 8_192, -8_192, 32_767, -32_767, 0),
            shortsOf(converted),
        )
    }

    @Test
    fun eightBitPcmIsUnsignedCentredOn128() {
        val converted = AudioTrimmer.convertPcmTo16Bit(
            byteArrayOf(0, 128.toByte(), 255.toByte()),
            AudioTrimmer.PCM_ENCODING_8BIT,
        )!!
        assertEquals(listOf(-32_768, 0, 32_512), shortsOf(converted))
    }

    @Test
    fun twentyFourBitPackedPcmConverts() {
        // 0x7FFFFF (max), 0x800000 (min), 0x000100, little-endian.
        val input = byteArrayOf(
            0xFF.toByte(), 0xFF.toByte(), 0x7F,
            0x00, 0x00, 0x80.toByte(),
            0x00, 0x01, 0x00,
        )
        val converted = AudioTrimmer.convertPcmTo16Bit(
            input, AudioTrimmer.PCM_ENCODING_24BIT_PACKED,
        )!!
        assertEquals(listOf(32_767, -32_768, 1), shortsOf(converted))
    }

    @Test
    fun thirtyTwoBitPcmConverts() {
        fun intPcm(v: Int) = ByteArray(4) { b ->
            ((v shr (8 * b)) and 0xFF).toByte()
        }
        val input = intPcm(Int.MAX_VALUE) + intPcm(Int.MIN_VALUE) +
            intPcm(0x0001_0000)
        val converted = AudioTrimmer.convertPcmTo16Bit(
            input, AudioTrimmer.PCM_ENCODING_32BIT,
        )!!
        assertEquals(listOf(32_767, -32_768, 1), shortsOf(converted))
    }

    @Test
    fun sixteenBitPassesThroughAndDropsPartialSample() {
        val input = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x05)
        val converted = AudioTrimmer.convertPcmTo16Bit(
            input, AudioTrimmer.PCM_ENCODING_16BIT,
        )!!
        assertEquals(listOf(0x0201, 0x0403), shortsOf(converted))
    }

    @Test
    fun unknownPcmEncodingFailsCleanly() {
        assertNull(AudioTrimmer.pcmSampleBytes(999))
        assertNull(
            AudioTrimmer.convertPcmTo16Bit(byteArrayOf(1, 2, 3, 4), 999),
        )
        assertEquals(4, AudioTrimmer.pcmSampleBytes(AudioTrimmer.PCM_ENCODING_FLOAT))
        assertEquals(2, AudioTrimmer.pcmSampleBytes(AudioTrimmer.PCM_ENCODING_16BIT))
    }
}
