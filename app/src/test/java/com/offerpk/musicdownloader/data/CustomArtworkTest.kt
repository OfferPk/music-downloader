package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomArtworkTest {

    @Test
    fun customWinsAndMissingCustomFallsBackToOriginal() {
        assertEquals(
            "/app/custom_artwork/song-1-2-a.jpg",
            CustomArtwork.select(
                "/app/custom_artwork/song-1-2-a.jpg", "/music/abc.jpg",
            ) { true },
        )
        assertEquals(
            "/music/abc.jpg",
            CustomArtwork.select(
                "/app/custom_artwork/song-1-2-a.jpg", "/music/abc.jpg",
            ) { false },
        )
        assertEquals("/music/abc.jpg", CustomArtwork.select("  ", "/music/abc.jpg"))
        assertNull(CustomArtwork.select(null, null))
        assertNull(CustomArtwork.select("", " "))
    }

    @Test
    fun playlistCustomWinsElseMemberCollageCappedAtFour() {
        val members = listOf("a.jpg", "b.jpg", "a.jpg", "c.jpg", "d.jpg", "e.jpg")
        assertEquals(
            listOf("custom.jpg"),
            CustomArtwork.selectPlaylist("custom.jpg", members) { true },
        )
        assertEquals(
            listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg"),
            CustomArtwork.selectPlaylist("gone.jpg", members) { false },
        )
        assertEquals(
            listOf("a.jpg", "b.jpg", "c.jpg", "d.jpg"),
            CustomArtwork.selectPlaylist(null, members),
        )
    }

    @Test
    fun centerSquareCropLandscapePortraitAndSquare() {
        assertEquals(
            CustomArtwork.CropRect(500, 0, 1000),
            CustomArtwork.centerSquare(2000, 1000),
        )
        assertEquals(
            CustomArtwork.CropRect(0, 500, 1000),
            CustomArtwork.centerSquare(1000, 2000),
        )
        assertEquals(
            CustomArtwork.CropRect(0, 0, 800),
            CustomArtwork.centerSquare(800, 800),
        )
        assertNull(CustomArtwork.centerSquare(0, 800))
        assertNull(CustomArtwork.centerSquare(800, -1))
    }

    @Test
    fun imageSafetyLimits() {
        assertTrue(
            CustomArtwork.isAcceptableImage("image/jpeg", 5_000_000, 4000, 3000),
        )
        assertTrue(CustomArtwork.isAcceptableImage(null, null, 512, 512))
        // Too large a file, too many pixels, absurd dimensions,
        // tiny images, non-images and SVG are all refused.
        assertFalse(
            CustomArtwork.isAcceptableImage(
                "image/jpeg", CustomArtwork.MAX_INPUT_BYTES + 1, 1000, 1000,
            ),
        )
        assertFalse(
            CustomArtwork.isAcceptableImage("image/png", 1000, 9000, 9000),
        )
        assertFalse(
            CustomArtwork.isAcceptableImage("image/png", 1000, 20000, 100),
        )
        assertFalse(CustomArtwork.isAcceptableImage("image/png", 1000, 8, 8))
        assertFalse(
            CustomArtwork.isAcceptableImage("audio/mpeg", 1000, 1000, 1000),
        )
        assertFalse(
            CustomArtwork.isAcceptableImage("image/svg+xml", 1000, 1000, 1000),
        )
        assertFalse(CustomArtwork.isAcceptableImage("image/jpeg", 0, 1000, 1000))
    }

    @Test
    fun cacheKeyStableAndChangesWithFileIdentity() {
        val key = CustomArtwork.cacheKey("/x/song-1-2-a.jpg", 100L, 200L)
        assertEquals(key, CustomArtwork.cacheKey("/x/song-1-2-a.jpg", 100L, 200L))
        assertTrue(key != CustomArtwork.cacheKey("/x/song-1-3-b.jpg", 100L, 200L))
        assertTrue(key != CustomArtwork.cacheKey("/x/song-1-2-a.jpg", 101L, 200L))
        assertTrue(key != CustomArtwork.cacheKey("/x/song-1-2-a.jpg", 100L, 201L))
    }

    @Test
    fun managedNamesAndPathsOnly() {
        val name = CustomArtwork.fileName(
            CustomArtwork.Owner.SONG, 42L, 123L, "AbC-123!",
        )
        assertEquals("song-42-123-abc123.jpg", name)
        assertTrue(CustomArtwork.isManagedFileName(name, CustomArtwork.Owner.SONG))
        assertFalse(
            CustomArtwork.isManagedFileName(name, CustomArtwork.Owner.PLAYLIST),
        )
        assertTrue(
            CustomArtwork.isManagedPath("/data/files/custom_artwork/$name"),
        )
        // Audio, original thumbnails and user images never match.
        assertFalse(CustomArtwork.isManagedPath("/music/song-42-123-abc123.mp3"))
        assertFalse(CustomArtwork.isManagedPath("/music/cover.jpg"))
        assertFalse(
            CustomArtwork.isManagedPath("/data/files/other/$name"),
        )
        assertFalse(CustomArtwork.isManagedPath(null))
        assertFalse(CustomArtwork.deleteManaged("/music/cover.jpg"))
    }

    @Test
    fun backupMetadataIsBareFileNameOnly() {
        assertEquals(
            "song-42-123-abc123.jpg",
            CustomArtwork.backupFileName(
                "/data/files/custom_artwork/song-42-123-abc123.jpg",
                CustomArtwork.Owner.SONG,
            ),
        )
        assertNull(
            CustomArtwork.sanitizedBackupFileName(
                "../song-42-123-abc123.jpg", CustomArtwork.Owner.SONG,
            ),
        )
        assertNull(
            CustomArtwork.sanitizedBackupFileName(
                "/data/files/custom_artwork/song-42-123-abc123.jpg",
                CustomArtwork.Owner.SONG,
            ),
        )
        assertNull(
            CustomArtwork.sanitizedBackupFileName(
                "playlist-42-123-abc123.jpg", CustomArtwork.Owner.SONG,
            ),
        )
        assertNull(
            CustomArtwork.backupFileName("/music/cover.jpg", CustomArtwork.Owner.SONG),
        )
    }

    @Test
    fun backupRoundTripCarriesArtworkMetadataWithoutBytes() {
        val data = BackupData(
            version = BackupFormat.VERSION,
            exportedAt = 1L,
            songs = listOf(
                BackupSong(
                    videoId = "abcdefghijk",
                    title = "T",
                    uploader = "U",
                    isFavourite = false,
                    customArtworkFileName = "song-42-123-abc123.jpg",
                ),
            ),
            libraries = listOf(
                BackupLibrary(
                    name = "Driving",
                    songVideoIds = listOf("abcdefghijk"),
                    customArtworkFileName = "playlist-7-123-def456.jpg",
                ),
            ),
        )
        val json = BackupFormat.toJson(data)
        assertTrue(json.contains("song-42-123-abc123.jpg"))
        assertTrue(json.contains("playlist-7-123-def456.jpg"))
        assertFalse(json.contains("/data/files"))
        assertFalse(json.contains("base64"))
        val parsed = BackupFormat.parse(json)
        assertEquals(
            "song-42-123-abc123.jpg",
            parsed.songs.single().customArtworkFileName,
        )
        assertEquals(
            "playlist-7-123-def456.jpg",
            parsed.libraries.single().customArtworkFileName,
        )
    }

    @Test
    fun hostileBackupArtworkNamesAreDropped() {
        val json = """
            {"version":2,"exportedAt":1,
             "songs":[{"videoId":"abcdefghijk","title":"T","uploader":"U",
               "favourite":false,
               "customArtworkFileName":"../../etc/passwd"}],
             "libraries":[{"name":"L","songVideoIds":[],
               "customArtworkFileName":"song-1-2-a.jpg"}]}
        """.trimIndent()
        val parsed = BackupFormat.parse(json)
        assertNull(parsed.songs.single().customArtworkFileName)
        assertNull(parsed.libraries.single().customArtworkFileName)
    }
}
