package com.offerpk.musicdownloader.data

import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Byte-level safety of the mp3 tag writer (v2.69): the audio
 * segment must survive byte-for-byte, unknown frames (cover
 * art) must be preserved, and every failure must leave the
 * original file completely untouched.
 */
class MetadataTagWriterTest {

    @get:Rule val folder = TemporaryFolder()

    /** Fake MPEG audio: frame sync + recognisable payload. */
    private val audio: ByteArray =
        byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) +
            "AUDIO-BYTES-MUST-NOT-CHANGE".toByteArray(Charsets.US_ASCII) +
            ByteArray(64) { (it * 7 % 251).toByte() }

    private fun frame(id: String, payload: ByteArray): ByteArray {
        val out = ByteArray(10 + payload.size)
        id.toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        out[4] = (payload.size shr 24).toByte()
        out[5] = (payload.size shr 16).toByte()
        out[6] = (payload.size shr 8).toByte()
        out[7] = payload.size.toByte()
        payload.copyInto(out, 10)
        return out
    }

    private fun textPayload(value: String): ByteArray =
        byteArrayOf(3) + value.toByteArray(Charsets.UTF_8)

    private fun id3v23(vararg frames: ByteArray): ByteArray {
        val body = frames.fold(ByteArray(0)) { acc, f -> acc + f }
        val header = ByteArray(10)
        header[0] = 'I'.code.toByte()
        header[1] = 'D'.code.toByte()
        header[2] = '3'.code.toByte()
        header[3] = 3
        header[6] = ((body.size shr 21) and 0x7F).toByte()
        header[7] = ((body.size shr 14) and 0x7F).toByte()
        header[8] = ((body.size shr 7) and 0x7F).toByte()
        header[9] = (body.size and 0x7F).toByte()
        return header + body
    }

    private fun writeFile(name: String, bytes: ByteArray): File =
        folder.newFile(name).apply { writeBytes(bytes) }

    /** Audio segment of a tagged file, by its ID3 header size. */
    private fun audioSegment(file: File): ByteArray {
        val bytes = file.readBytes()
        if (bytes.size < 10 || bytes[0] != 'I'.code.toByte()) return bytes
        var size = 0
        for (i in 6 until 10) size = (size shl 7) or (bytes[i].toInt() and 0x7F)
        return bytes.copyOfRange(10 + size, bytes.size)
    }

    @Test fun writesTagAndPreservesAudioBytesExactly() {
        val cover = frame("APIC", byteArrayOf(0, 1, 2, 3, 4, 5))
        val original = id3v23(
            frame("TIT2", textPayload("Old Title")),
            frame("TALB", textPayload("Old Album")),
            cover,
        ) + audio
        val file = writeFile("song.mp3", original)

        val outcome = MetadataTagWriter.writeMp3Metadata(
            file,
            TrackMetadata(
                title = "Naya Naam",
                artist = "Naya Artist",
                album = "Naya Album",
                year = 2024,
                genre = "Qawwali",
            ),
        )
        assertEquals(TagWriteOutcome.WRITTEN, outcome)
        assertArrayEquals(audio, audioSegment(file))
        // Same name, no temp files left behind.
        assertEquals("song.mp3", file.name)
        assertEquals(
            listOf("song.mp3"),
            folder.root.listFiles().orEmpty().map { it.name },
        )
        val readBack = MetadataTagWriter.readMp3Metadata(file)
        assertEquals("Naya Naam", readBack?.title)
        assertEquals("Naya Artist", readBack?.artist)
        assertEquals("Naya Album", readBack?.album)
        assertEquals(2024, readBack?.year)
        assertEquals("Qawwali", readBack?.genre)
        // Cover art frame payload survived the rewrite.
        assertTrue(
            file.readBytes().toList().windowed(cover.size)
                .any { it == cover.toList() },
        )
    }

    @Test fun urduTextRoundTrips() {
        val file = writeFile("urdu.mp3", audio)
        val outcome = MetadataTagWriter.writeMp3Metadata(
            file,
            TrackMetadata(title = "محبت", artist = "گلوکار", genre = "نعت"),
        )
        assertEquals(TagWriteOutcome.WRITTEN, outcome)
        assertArrayEquals(audio, audioSegment(file))
        val readBack = MetadataTagWriter.readMp3Metadata(file)
        assertEquals("محبت", readBack?.title)
        assertEquals("گلوکار", readBack?.artist)
        assertEquals("نعت", readBack?.genre)
    }

    @Test fun clearingOptionalFieldsDropsTheirFrames() {
        val file = writeFile(
            "clear.mp3",
            id3v23(
                frame("TALB", textPayload("Album")),
                frame("TYER", textPayload("1999")),
                frame("TCON", textPayload("Pop")),
            ) + audio,
        )
        assertEquals(
            TagWriteOutcome.WRITTEN,
            MetadataTagWriter.writeMp3Metadata(
                file, TrackMetadata("T", "A"),
            ),
        )
        val readBack = MetadataTagWriter.readMp3Metadata(file)
        assertNull(readBack?.album)
        assertNull(readBack?.year)
        assertNull(readBack?.genre)
        assertArrayEquals(audio, audioSegment(file))
    }

    @Test fun taglessMp3GetsATagPrepended() {
        val file = writeFile("bare.mp3", audio)
        assertNull(MetadataTagWriter.readMp3Metadata(file))
        assertEquals(
            TagWriteOutcome.WRITTEN,
            MetadataTagWriter.writeMp3Metadata(
                file, TrackMetadata("T", "A", year = 2001),
            ),
        )
        assertArrayEquals(audio, audioSegment(file))
        assertEquals(2001, MetadataTagWriter.readMp3Metadata(file)?.year)
    }

    @Test fun nonMp3AndMissingFilesAreNeverOpened() {
        val m4a = writeFile("song.m4a", audio)
        val before = m4a.readBytes()
        assertEquals(
            TagWriteOutcome.UNSUPPORTED_FORMAT,
            MetadataTagWriter.writeMp3Metadata(
                m4a, TrackMetadata("T", "A"),
            ),
        )
        assertArrayEquals(before, m4a.readBytes())
        assertEquals(
            TagWriteOutcome.FILE_MISSING,
            MetadataTagWriter.writeMp3Metadata(
                File(folder.root, "gone.mp3"), TrackMetadata("T", "A"),
            ),
        )
    }

    @Test fun malformedTagFailsAndLeavesOriginalUntouched() {
        // Header claims a tag far past the end of the file.
        val header = id3v23(frame("TIT2", textPayload("X")))
        header[9] = 0x7F
        val original = header + audio
        val file = writeFile("broken.mp3", original)
        assertEquals(
            TagWriteOutcome.FAILED,
            MetadataTagWriter.writeMp3Metadata(
                file, TrackMetadata("T", "A"),
            ),
        )
        assertArrayEquals(original, file.readBytes())
        assertEquals(
            listOf("broken.mp3"),
            folder.root.listFiles().orEmpty().map { it.name },
        )
    }

    @Test fun unsupportedTagLayoutFailsAndLeavesOriginalUntouched() {
        // Unsynchronisation flag set: refuse rather than guess.
        val tag = id3v23(frame("TIT2", textPayload("X")))
        tag[5] = 0x80.toByte()
        val original = tag + audio
        val file = writeFile("unsync.mp3", original)
        assertEquals(
            TagWriteOutcome.FAILED,
            MetadataTagWriter.writeMp3Metadata(
                file, TrackMetadata("T", "A"),
            ),
        )
        assertArrayEquals(original, file.readBytes())
        assertFalse(folder.root.listFiles().orEmpty().any {
            it.name.startsWith(".metadata-")
        })
    }

    @Test fun notReallyAnMp3IsRefused() {
        val original = "plain text, no frame sync".toByteArray()
        val file = writeFile("fake.mp3", original)
        assertEquals(
            TagWriteOutcome.FAILED,
            MetadataTagWriter.writeMp3Metadata(
                file, TrackMetadata("T", "A"),
            ),
        )
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun readsYearFromTdrcDateFrame() {
        val file = writeFile(
            "date.mp3",
            id3v23(
                frame("TIT2", textPayload("T")),
                frame("TDRC", textPayload("2023-05-01")),
            ) + audio,
        )
        assertEquals(2023, MetadataTagWriter.readMp3Metadata(file)?.year)
    }
}
