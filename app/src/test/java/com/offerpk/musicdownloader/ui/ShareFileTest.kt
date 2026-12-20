package com.offerpk.musicdownloader.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShareFileTest {

    // --- Where the share uri comes from ---

    @Test
    fun publishedPublicPathSharesAsFile() {
        // The normal library case that used to crash: the stored
        // path is the public Music/MusicDownloader/<category> copy.
        assertEquals(
            ShareFile.Source.FILE,
            ShareFile.sourceFor(
                "/storage/emulated/0/Music/MusicDownloader/Naat/" +
                    "abc123XYZ_-.mp3",
                fileExists = true,
            ),
        )
    }

    @Test
    fun privatePathSharesAsFile() {
        assertEquals(
            ShareFile.Source.FILE,
            ShareFile.sourceFor(
                "/storage/emulated/0/Android/data/" +
                    "com.offerpk.musicdownloader/files/Music/" +
                    "MusicDownloader/Songs/abc123XYZ_-.mp3",
                fileExists = true,
            ),
        )
    }

    @Test
    fun contentUriImportSharesAsIs() {
        // Import fallback stored a MediaStore uri string; it must
        // not be treated as a (nonexistent) filesystem path.
        assertEquals(
            ShareFile.Source.CONTENT_URI,
            ShareFile.sourceFor(
                "content://media/external/audio/media/1234",
                fileExists = false,
            ),
        )
        assertTrue(
            ShareFile.isContentUri("CONTENT://media/external/audio/1"),
        )
    }

    @Test
    fun missingOrBlankIsMissing() {
        assertEquals(
            ShareFile.Source.MISSING,
            ShareFile.sourceFor("/music/gone.mp3", fileExists = false),
        )
        assertEquals(
            ShareFile.Source.MISSING,
            ShareFile.sourceFor("", fileExists = true),
        )
        assertEquals(
            ShareFile.Source.MISSING,
            ShareFile.sourceFor("   ", fileExists = true),
        )
        assertFalse(ShareFile.isContentUri("/music/song.mp3"))
    }

    // --- Real mime type instead of bare audio-star ---

    @Test
    fun mimeTypeByExtension() {
        assertEquals("audio/mpeg", ShareFile.mimeTypeFor("song.mp3"))
        assertEquals("audio/mpeg", ShareFile.mimeTypeFor("SONG.MP3"))
        assertEquals("audio/mp4", ShareFile.mimeTypeFor("song.m4a"))
        assertEquals("audio/aac", ShareFile.mimeTypeFor("song.aac"))
        assertEquals("audio/ogg", ShareFile.mimeTypeFor("song.opus"))
        assertEquals("audio/x-wav", ShareFile.mimeTypeFor("clip.wav"))
        assertEquals("audio/flac", ShareFile.mimeTypeFor("song.flac"))
        assertEquals(
            "audio/mpeg",
            ShareFile.mimeTypeFor("/Music/MusicDownloader/Songs/a.mp3"),
        )
    }

    @Test
    fun mimeTypeUnknownFallsBack() {
        assertEquals("audio/*", ShareFile.mimeTypeFor("song.xyz"))
        assertEquals("audio/*", ShareFile.mimeTypeFor("noextension"))
        assertEquals(
            "audio/*",
            ShareFile.mimeTypeFor("content://media/external/audio/9"),
        )
    }
}
