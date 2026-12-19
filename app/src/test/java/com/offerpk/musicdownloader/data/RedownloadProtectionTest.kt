package com.offerpk.musicdownloader.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RedownloadProtectionTest {

    private fun existing() = Song(
        id = 42L,
        videoId = "abc123XYZ09",
        title = "Purana Title",
        uploader = "Purana Artist",
        durationSec = 200L,
        filePath = "/music/Songs/abc123XYZ09.mp3",
        thumbnailPath = "/music/abc123XYZ09.jpg",
        isFavourite = true,
        dateAdded = 1_000L,
        lastPositionMs = 55_000L,
        qualityLabel = "128k MP3",
        favoritedAt = 2_000L,
        sourceHash = "oldhash",
        category = "NAAT",
        playCount = 17,
        lastPlayedAt = 3_000L,
        customArtworkPath = "/private/covers/42.jpg",
        album = "Mera Album",
        releaseYear = 1999,
        genre = "Naat",
        loudnessLufs = -14.0,
        loudnessPeakDbfs = -1.0,
        loudnessMeasuredAt = 4_000L,
        loudnessFileSize = 5_000L,
        loudnessFileModifiedAt = 6_000L,
    )

    private fun fresh(
        title: String = "Naya Title",
        uploader: String = "Naya Artist",
        durationSec: Long = 201L,
        thumbnailPath: String? = "/music/abc123XYZ09.webp",
        qualityLabel: String? = "320k MP3",
        category: String = "NAAT",
    ) = RedownloadProtection.Downloaded(
        videoId = "abc123XYZ09",
        title = title,
        uploader = uploader,
        durationSec = durationSec,
        filePath = "/public/MusicDownloader/Naat/abc123XYZ09.mp3",
        thumbnailPath = thumbnailPath,
        qualityLabel = qualityLabel,
        sourceHash = "newhash",
        category = category,
    )

    @Test
    fun `re-download keeps identity and every user-built field`() {
        val merged = RedownloadProtection.merge(existing(), fresh(), now = 9_999L)
        assertEquals(42L, merged.id)
        assertEquals(true, merged.isFavourite)
        assertEquals(2_000L, merged.favoritedAt)
        assertEquals(1_000L, merged.dateAdded)
        assertEquals(55_000L, merged.lastPositionMs)
        assertEquals(17, merged.playCount)
        assertEquals(3_000L, merged.lastPlayedAt)
        assertEquals("/private/covers/42.jpg", merged.customArtworkPath)
        assertEquals("Mera Album", merged.album)
        assertEquals(1999, merged.releaseYear)
        assertEquals("Naat", merged.genre)
    }

    @Test
    fun `re-download takes the fresh file facts`() {
        val merged = RedownloadProtection.merge(existing(), fresh(), now = 9_999L)
        assertEquals(
            "/public/MusicDownloader/Naat/abc123XYZ09.mp3",
            merged.filePath,
        )
        assertEquals(201L, merged.durationSec)
        assertEquals("/music/abc123XYZ09.webp", merged.thumbnailPath)
        assertEquals("320k MP3", merged.qualityLabel)
        assertEquals("newhash", merged.sourceHash)
        assertEquals("NAAT", merged.category)
    }

    @Test
    fun `user-edited title and artist survive a re-download`() {
        val merged = RedownloadProtection.merge(existing(), fresh(), now = 9_999L)
        assertEquals("Purana Title", merged.title)
        assertEquals("Purana Artist", merged.uploader)
    }

    @Test
    fun `unedited title and artist refresh from the fresh download`() {
        val plain = existing().copy(album = null, releaseYear = null, genre = null)
        val merged = RedownloadProtection.merge(plain, fresh(), now = 9_999L)
        assertEquals("Naya Title", merged.title)
        assertEquals("Naya Artist", merged.uploader)
    }

    @Test
    fun `missing fresh thumbnail never erases the saved cover`() {
        val merged = RedownloadProtection.merge(
            existing(),
            fresh(thumbnailPath = null),
            now = 9_999L,
        )
        assertEquals("/music/abc123XYZ09.jpg", merged.thumbnailPath)
    }

    @Test
    fun `unknown fresh duration and quality keep the old values`() {
        val merged = RedownloadProtection.merge(
            existing(),
            fresh(durationSec = 0L, qualityLabel = null),
            now = 9_999L,
        )
        assertEquals(200L, merged.durationSec)
        assertEquals("128k MP3", merged.qualityLabel)
    }

    @Test
    fun `loudness measurement is cleared for the replaced file`() {
        val merged = RedownloadProtection.merge(existing(), fresh(), now = 9_999L)
        assertNull(merged.loudnessLufs)
        assertNull(merged.loudnessPeakDbfs)
        assertNull(merged.loudnessMeasuredAt)
        assertNull(merged.loudnessFileSize)
        assertNull(merged.loudnessFileModifiedAt)
    }

    @Test
    fun `explicit category choice still applies on re-download`() {
        val merged = RedownloadProtection.merge(
            existing(),
            fresh(category = "SONGS"),
            now = 9_999L,
        )
        assertEquals("SONGS", merged.category)
        assertEquals(17, merged.playCount)
    }

    @Test
    fun `first download creates a plain new row`() {
        val merged = RedownloadProtection.merge(null, fresh(), now = 9_999L)
        assertEquals(0L, merged.id)
        assertEquals("Naya Title", merged.title)
        assertEquals(9_999L, merged.dateAdded)
        assertEquals(false, merged.isFavourite)
        assertEquals(0, merged.playCount)
        assertNull(merged.customArtworkPath)
    }
}
